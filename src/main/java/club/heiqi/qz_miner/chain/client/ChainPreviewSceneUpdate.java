package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** 构建线程向渲染线程交付的一致场景事务；只有确认提交后才可推进下一事务。 */
public final class ChainPreviewSceneUpdate {

    private final long lifecycleEpoch;
    private final int generation;
    private final long baseRevision;
    private final long sceneRevision;
    private final int targetSequence;
    private final long visualRevision;
    private final List<Page> pages;
    private final int visibleTargetCount;
    private final int culledTargetCount;
    private final int maxAppearOrder;

    public ChainPreviewSceneUpdate(
            long lifecycleEpoch, int generation, long baseRevision, long sceneRevision,
            int targetSequence, long visualRevision, List<Page> pages,
            int visibleTargetCount, int culledTargetCount, int maxAppearOrder) {
        this.lifecycleEpoch = lifecycleEpoch;
        this.generation = generation;
        this.baseRevision = baseRevision;
        this.sceneRevision = sceneRevision;
        this.targetSequence = targetSequence;
        this.visualRevision = visualRevision;
        this.pages = Collections.unmodifiableList(new ArrayList<Page>(pages));
        this.visibleTargetCount = visibleTargetCount;
        this.culledTargetCount = culledTargetCount;
        this.maxAppearOrder = maxAppearOrder;
    }

    public long getLifecycleEpoch() {
        return lifecycleEpoch;
    }

    public int getGeneration() {
        return generation;
    }

    public long getBaseRevision() {
        return baseRevision;
    }

    public long getSceneRevision() {
        return sceneRevision;
    }

    public int getTargetSequence() {
        return targetSequence;
    }

    public long getVisualRevision() {
        return visualRevision;
    }

    public List<Page> getPages() {
        return pages;
    }

    public int getVisibleTargetCount() {
        return visibleTargetCount;
    }

    public int getCulledTargetCount() {
        return culledTargetCount;
    }

    public int getMaxAppearOrder() {
        return maxAppearOrder;
    }

    /** 空网格表示删除该页；非空页替换旧资源，未涉及的页保持原样。 */
    public static final class Page {

        private final int id;
        private final ChainPreviewMesh mesh;
        private final boolean topologyChanged;

        public Page(int id, ChainPreviewMesh mesh) {
            this(id, mesh, true);
        }

        public Page(int id, ChainPreviewMesh mesh, boolean topologyChanged) {
            if (id < 0 || mesh == null) {
                throw new IllegalArgumentException("page");
            }
            this.id = id;
            this.mesh = mesh;
            this.topologyChanged = topologyChanged;
        }

        public int getId() {
            return id;
        }

        public ChainPreviewMesh getMesh() {
            return mesh;
        }

        public boolean isTopologyChanged() {
            return topologyChanged;
        }
    }
}
