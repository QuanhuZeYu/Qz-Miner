package club.heiqi.qz_miner.chain.client.render;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Iterator;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;
import club.heiqi.qz_miner.chain.client.ChainPreviewSceneUpdate;

/**
 * 渲染线程持有的一致页场景。只有所有 back 页就绪后才一起提交页表和 metadata。
 * 页表采用固定深度的路径复制，只重建脏页路径；提交是根引用替换，不复制整张场景。
 * GPU 准备和废页回收共用帧预算，旧 front 在准备期间保持不变。
 */
public final class ChainPreviewScene {

    private static final int PAGE_ID_TOP_BIT = 30;
    private static final int MAX_PAGE_OPERATIONS_PER_FRAME = 4;
    private static final long FRAME_BUDGET_NANOS = 2_000_000L;

    private Node front;
    private ChainPreviewSceneUpdate metadata;
    private Pending pending;
    private final Deque<Iterator<Page>> retired = new ArrayDeque<Iterator<Page>>();

    /** 废页先回收完再接下一事务，资源峰值不会随待提交次数增长。 */
    public boolean canAcceptUpdate() {
        return pending == null && retired.isEmpty();
    }

    /** @return 事务基线可接续时为 true；调用方对拒绝的交付请求同代重播。 */
    public boolean accept(ChainPreviewSceneUpdate update) {
        if (update == null || !canAcceptUpdate()) {
            return false;
        }
        boolean replacement = update.getBaseRevision() == 0L;
        if (!replacement && (metadata == null
                || update.getLifecycleEpoch() != metadata.getLifecycleEpoch()
                || update.getGeneration() != metadata.getGeneration()
                || update.getBaseRevision() != metadata.getSceneRevision())) {
            return false;
        }
        pending = new Pending(update, replacement ? null : front, replacement);
        return true;
    }

    /**
     * 每帧只在此处推进上传；返回值表示已原子提交、可向 CPU cache 确认的事务。
     * 单页是最小协作单位，即使首个操作已超时，也不会在本帧继续下一页。
     */
    public ChainPreviewSceneUpdate advance(ChainPreviewRenderBackend backend, ChainPreviewScaleCounters counters) {
        return advance(backend, counters, null);
    }

    /** 活跃帧逐页复核 CPU 身份；worker 作废 epoch 后不能提交已经准备好的旧 back。 */
    public ChainPreviewSceneUpdate advance(
            ChainPreviewRenderBackend backend, ChainPreviewScaleCounters counters, BooleanSupplier stillCurrent) {
        long started = System.nanoTime();
        int operations = 0;
        while (operations < MAX_PAGE_OPERATIONS_PER_FRAME
                && (operations == 0 || System.nanoTime() - started < FRAME_BUDGET_NANOS)) {
            if (!retired.isEmpty()) {
                Iterator<Page> batch = retired.peekFirst();
                if (!batch.hasNext()) {
                    retired.removeFirst();
                    continue;
                }
                backend.releasePage(batch.next().resource);
                operations++;
                continue;
            }
            Pending work = pending;
            if (work == null) {
                return null;
            }
            if (stillCurrent != null && !stillCurrent.getAsBoolean()) {
                cancelPending();
                return null;
            }
            if (work.nextPage >= work.update.getPages().size()) {
                return commit(work);
            }
            ChainPreviewSceneUpdate.Page change = work.update.getPages().get(work.nextPage);
            Page previous = lookup(work.root, change.getId(), PAGE_ID_TOP_BIT);
            ChainPreviewMesh mesh = change.getMesh();
            ChainPreviewRenderBackend.PageResource resource = null;
            if (!mesh.isEmpty()) {
                resource = backend.preparePage(
                    mesh, previous == null ? null : previous.resource, change.isTopologyChanged());
                if (resource == null) {
                    return null;
                }
            }
            if (previous != null && previous.resource != resource) {
                work.obsolete.add(previous);
            }
            Page next = mesh.isEmpty() ? null : new Page(change.getId(), mesh, resource);
            if (next != null && (previous == null || previous.resource != resource)) {
                work.created.add(next);
                if (counters != null) {
                    if (change.isTopologyChanged() || previous == null) {
                        counters.recordTopologyUpload();
                    } else if (backend.usesCpuColors()) {
                        counters.recordColorUpload();
                    }
                }
            }
            work.root = replace(work.root, change.getId(), PAGE_ID_TOP_BIT, next);
            work.nextPage++;
            operations++;
        }
        Pending work = pending;
        if (work != null && work.nextPage == work.update.getPages().size()) {
            if (stillCurrent != null && !stillCurrent.getAsBoolean()) {
                cancelPending();
                return null;
            }
            return commit(work);
        }
        return null;
    }

    private ChainPreviewSceneUpdate commit(Pending work) {
        if (work.replacement && front != null) {
            retired.addLast(new PageIterator(front));
        } else if (!work.obsolete.isEmpty()) {
            retired.addLast(work.obsolete.iterator());
        }
        front = work.root;
        metadata = work.update;
        pending = null;
        return metadata;
    }

    /** 放弃尚未提交的 back 页，front 不变；回收仍遵循后续帧预算。 */
    public void cancelPending() {
        if (pending == null) {
            return;
        }
        if (!pending.created.isEmpty()) {
            retired.addLast(pending.created.iterator());
        }
        pending = null;
    }

    public boolean hasPending() {
        return pending != null;
    }

    public long getPendingEpoch() {
        return pending == null ? -1L : pending.update.getLifecycleEpoch();
    }

    public int getPendingGeneration() {
        return pending == null ? -1 : pending.update.getGeneration();
    }

    public ChainPreviewSceneUpdate getMetadata() {
        return metadata;
    }

    public boolean isEmpty() {
        return front == null;
    }

    /** 每个 pass 单独遍历同一个 front，遍历期间不会切页或上传。 */
    public Iterable<Page> pages() {
        final Node snapshot = front;
        return () -> new PageIterator(snapshot);
    }

    /** 清空可见场景，GPU 资源留给有预算的回收；新预览会等待回收完成。 */
    public void clear() {
        cancelPending();
        if (front != null) {
            retired.addLast(new PageIterator(front));
        }
        front = null;
        metadata = null;
    }

    /** 后端已统一释放全部资源后丢弃引用，不重复删除失效句柄。 */
    public void resetAfterBackendDispose() {
        front = null;
        metadata = null;
        pending = null;
        retired.clear();
    }

    public static final class Page {

        private final int id;
        private final ChainPreviewMesh mesh;
        private final ChainPreviewRenderBackend.PageResource resource;

        private Page(int id, ChainPreviewMesh mesh, ChainPreviewRenderBackend.PageResource resource) {
            this.id = id;
            this.mesh = mesh;
            this.resource = resource;
        }

        public int getId() {
            return id;
        }

        public ChainPreviewMesh getMesh() {
            return mesh;
        }

        public ChainPreviewRenderBackend.PageResource getResource() {
            return resource;
        }
    }

    private static Page lookup(Node node, int id, int bit) {
        if (node == null) {
            return null;
        }
        if (bit < 0) {
            return node.page;
        }
        return lookup((id & (1 << bit)) == 0 ? node.left : node.right, id, bit - 1);
    }

    private static Node replace(Node node, int id, int bit, Page page) {
        if (bit < 0) {
            return page == null ? null : new Node(null, null, page);
        }
        Node left = node == null ? null : node.left;
        Node right = node == null ? null : node.right;
        if ((id & (1 << bit)) == 0) {
            left = replace(left, id, bit - 1, page);
        } else {
            right = replace(right, id, bit - 1, page);
        }
        return left == null && right == null ? null : new Node(left, right, null);
    }

    private static final class Node {

        private final Node left;
        private final Node right;
        private final Page page;

        private Node(Node left, Node right, Page page) {
            this.left = left;
            this.right = right;
            this.page = page;
        }
    }

    private static final class Pending {

        private final ChainPreviewSceneUpdate update;
        private final boolean replacement;
        private final List<Page> created = new ArrayList<Page>();
        private final List<Page> obsolete = new ArrayList<Page>();
        private Node root;
        private int nextPage;

        private Pending(ChainPreviewSceneUpdate update, Node root, boolean replacement) {
            this.update = update;
            this.root = root;
            this.replacement = replacement;
        }
    }

    private static final class PageIterator implements Iterator<Page> {

        private final Deque<Node> stack = new ArrayDeque<Node>();
        private Page next;

        private PageIterator(Node root) {
            if (root != null) {
                stack.push(root);
            }
            advance();
        }

        private void advance() {
            next = null;
            while (!stack.isEmpty()) {
                Node node = stack.pop();
                if (node.page != null) {
                    next = node.page;
                    return;
                }
                if (node.right != null) {
                    stack.push(node.right);
                }
                if (node.left != null) {
                    stack.push(node.left);
                }
            }
        }

        @Override
        public boolean hasNext() {
            return next != null;
        }

        @Override
        public Page next() {
            if (next == null) {
                throw new NoSuchElementException();
            }
            Page result = next;
            advance();
            return result;
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }
    }
}
