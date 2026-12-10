package club.heiqi.qz_miner.chain.client;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.BlockPos;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.GridEdge;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.GridPoint;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.LineSegment;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.LodResetSignal;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.MeshVertexKey;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.VisualParameters;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.WorkGate;
import club.heiqi.qz_miner.chain.planner.ChainTarget;

/**
 * 单代生产拓扑：目标邻域只更新可见段，变化再沿边贡献、端点与同位属性传播。
 * 这里不持有全场景 mesh，也不把邻域当作独立场景调用参考 builder。
 */
final class ChainPreviewTopology {

    /** 按单代首次图元键预留槽位；LOD 隐藏不释放归属，也不把别的图元迁入该槽。 */
    static final int PAGE_PRIMITIVE_CAPACITY = 128;
    static final int PAGE_SPATIAL_SPAN = 32;

    private final Set<BlockPos> lodMemory;
    private final LodResetSignal lodReset;
    private Data data = new Data();
    private Update activeUpdate;
    private volatile boolean disposeRequested;
    private volatile boolean disposed;

    ChainPreviewTopology(Set<BlockPos> lodMemory, LodResetSignal lodReset) {
        this.lodMemory = lodMemory;
        this.lodReset = lodReset;
    }

    boolean append(ChainTarget target, int semanticClass, long sequence) {
        checkLive();
        if (activeUpdate != null && !activeUpdate.complete) {
            throw new IllegalStateException("Streaming update is not complete");
        }
        if (sequence < 0 || sequence <= data.lastSequence) {
            throw new IllegalArgumentException("Target sequence must increase");
        }
        data.lastSequence = sequence;
        if (target == null) {
            return false;
        }
        BlockPos position = new BlockPos(target.getX(), target.getY(), target.getZ());
        if (data.targets.containsKey(position)) {
            return false;
        }
        if (data.orderedTargets.size() >= ChainPreviewMeshBuilder.MAX_RENDER_TARGETS
                || sequence >= ChainPreviewMesh.APPEAR_ORDER_UNDEFINED) {
            data.truncated = true;
            return false;
        }
        TargetEntry entry = new TargetEntry(position,
            ChainPreviewMeshBuilder.normalizeStreamingSemanticClass(semanticClass), sequence);
        data.targets.put(position, entry);
        data.orderedTargets.add(entry);
        return true;
    }

    Update beginUpdate(VisualParameters visuals, boolean cpuColorsRequired) {
        checkLive();
        if (activeUpdate != null && !activeUpdate.complete) {
            throw new IllegalStateException("Streaming update is not complete");
        }
        activeUpdate = new Update(this, visuals, cpuColorsRequired,
            data.orderedTargets.size(), data.lastSequence);
        return activeUpdate;
    }

    void dispose() {
        disposeRequested = true;
    }

    void disposeAtSafePoint() {
        disposeRequested = true;
        // 构建线程只断开有界代数据的根引用，不在取消安全点逐个拆解几何。
        data = null;
        if (activeUpdate != null) {
            activeUpdate.release();
            activeUpdate = null;
        }
        disposed = true;
    }

    boolean isDisposed() {
        return disposeRequested || disposed;
    }

    int getTargetCount() {
        return data == null ? 0 : data.orderedTargets.size();
    }

    private void checkLive() {
        if (disposeRequested || disposed) {
            disposeAtSafePoint();
            throw new GenerationDisposedException();
        }
    }

    /** 仅表示本代已收到释放请求，不代替拓扑顺序或事务完整性的违约异常。 */
    static final class GenerationDisposedException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        private GenerationDisposedException() {
            super("Streaming generation disposed", null, false, false);
        }
    }

    private void markNeighborhood(TargetEntry target) {
        data.dirtyTargets.add(target);
        for (int[] offset : ChainPreviewMeshBuilder.NEIGHBOR_OFFSETS) {
            BlockPos position = target.position.offset(offset[0], offset[1], offset[2]);
            TargetEntry neighbor = position == null ? null : data.targets.get(position);
            if (neighbor != null) {
                data.dirtyTargets.add(neighbor);
            }
        }
    }

    private void refreshTarget(TargetEntry target) {
        LineSegment[] next = target.included
            ? ChainPreviewMeshBuilder.buildVisibleSegments(target.position, data.occupancy)
            : ChainPreviewMeshBuilder.NO_SEGMENTS;
        LineSegment[] previous = target.segments;
        if (Arrays.equals(previous, next)) {
            return;
        }
        if (previous.length > 0) {
            data.visibleTargets--;
        }
        if (next.length > 0) {
            data.visibleTargets++;
        }
        data.visibleSegments += next.length - previous.length;
        for (LineSegment segment : previous) {
            if (!contains(next, segment)) {
                removeContribution(GridEdge.from(target.position, segment, (int) target.sequence), target);
            }
        }
        for (int ordinal = 0; ordinal < next.length; ordinal++) {
            GridEdge edge = GridEdge.from(target.position, next[ordinal], (int) target.sequence);
            addContribution(edge, target, ordinal);
        }
        target.segments = next;
    }

    private static boolean contains(LineSegment[] segments, LineSegment wanted) {
        for (LineSegment segment : segments) {
            if (segment.equals(wanted)) {
                return true;
            }
        }
        return false;
    }

    private void addContribution(GridEdge edge, TargetEntry target, int ordinal) {
        EdgeRecord record = data.edges.get(edge);
        if (record == null) {
            record = new EdgeRecord(edge);
            data.edges.put(edge, record);
            point(edge.start).incident.put(edge, record);
            point(edge.end).incident.put(edge, record);
        }
        EdgeContribution previous = record.contributors.get(Long.valueOf(target.sequence));
        if (previous != null && previous.ordinal == ordinal) {
            return;
        }
        if (previous == null) {
            data.edgeContributionCount++;
        }
        record.contributors.put(Long.valueOf(target.sequence), new EdgeContribution(target, ordinal));
        touchEdge(edge);
    }

    private void removeContribution(GridEdge edge, TargetEntry target) {
        EdgeRecord record = data.edges.get(edge);
        if (record == null || record.contributors.remove(Long.valueOf(target.sequence)) == null) {
            return;
        }
        data.edgeContributionCount--;
        if (record.contributors.isEmpty()) {
            data.edges.remove(edge);
            data.points.get(edge.start).incident.remove(edge);
            data.points.get(edge.end).incident.remove(edge);
        }
        touchEdge(edge);
    }

    private PointRecord point(GridPoint position) {
        PointRecord record = data.points.get(position);
        if (record == null) {
            record = new PointRecord(position);
            data.points.put(position, record);
        }
        return record;
    }

    private void touchEdge(GridEdge edge) {
        data.dirtyEdges.add(edge);
        data.dirtyPoints.add(edge.start);
        data.dirtyPoints.add(edge.end);
    }

    private void refreshPoint(GridPoint position, Update update) {
        PointRecord point = data.points.get(position);
        int mask = 0;
        TargetEntry owner = null;
        if (point != null) {
            for (EdgeRecord edge : point.incident.values()) {
                int direction = edge.edge.start.equals(position)
                    ? ChainPreviewMeshBuilder.positiveDirection(edge.edge.axis)
                    : ChainPreviewMeshBuilder.negativeDirection(edge.edge.axis);
                mask |= direction;
                TargetEntry candidate = edge.first().target;
                if (owner == null || candidate.sequence < owner.sequence) {
                    owner = candidate;
                }
                // 接头形态改变会改变所有相接管段的缩进，不能止步于目标邻域。
                data.dirtyEdges.add(edge.edge);
            }
            point.mask = mask;
        }
        if (mask != 0 && !ChainPreviewMeshBuilder.isStraight(mask)) {
            upsertPrimitive(position, position, true, owner, 0,
                ChainPreviewMeshBuilder.junctionCorners(position),
                ChainPreviewMeshBuilder.junctionFaces(mask), update);
        } else {
            removePrimitive(position, update);
        }
        if (mask == 0) {
            data.points.remove(position);
        }
    }

    private void refreshEdge(GridEdge edge, Update update) {
        EdgeRecord record = data.edges.get(edge);
        if (record == null) {
            removePrimitive(edge, update);
            return;
        }
        EdgeContribution first = record.first();
        upsertPrimitive(edge, edge.start, false, first.target, first.ordinal,
            ChainPreviewMeshBuilder.tubeCorners(edge, isJunction(edge.start), isJunction(edge.end)),
            ChainPreviewMeshBuilder.TUBE_FACES_BY_AXIS[edge.axis], update);
    }

    private boolean isJunction(GridPoint position) {
        PointRecord point = data.points.get(position);
        return point != null && point.mask != 0 && !ChainPreviewMeshBuilder.isStraight(point.mask);
    }

    private void upsertPrimitive(
            Object key, GridPoint storagePosition, boolean junction, TargetEntry owner, int ordinal,
            MeshVertexKey[] corners, int[] faces, Update update) {
        if (faces.length == 0) {
            removePrimitive(key, update);
            return;
        }
        Primitive primitive = data.primitives.get(key);
        if (primitive != null && primitive.owner == owner && primitive.ordinal == ordinal
                && Arrays.equals(primitive.corners, corners) && Arrays.equals(primitive.faces, faces)) {
            return;
        }
        if (primitive == null) {
            primitive = new Primitive(key, junction);
            primitive.page = allocatePage(key, storagePosition);
            primitive.page.primitives.add(primitive);
            data.primitives.put(key, primitive);
        } else {
            unregisterVertices(primitive);
            primitive.page.faceCount -= primitive.faces.length;
        }
        primitive.owner = owner;
        primitive.ordinal = ordinal;
        primitive.corners = corners;
        primitive.faces = faces;
        primitive.page.faceCount += faces.length;
        markPage(primitive.page, true);
        registerVertices(primitive);
        update.changedPrimitives++;
    }

    private void removePrimitive(Object key, Update update) {
        Primitive primitive = data.primitives.remove(key);
        if (primitive == null) {
            return;
        }
        unregisterVertices(primitive);
        StoragePage page = primitive.page;
        page.primitives.remove(primitive);
        page.faceCount -= primitive.faces.length;
        markPage(page, true);
        update.changedPrimitives++;
    }

    private StoragePage allocatePage(Object primitiveKey, GridPoint position) {
        StoragePage assigned = data.storageOwners.get(primitiveKey);
        if (assigned != null) {
            return assigned;
        }
        RegionKey key = new RegionKey(position);
        Region region = data.regions.get(key);
        if (region == null) {
            region = new Region(key);
            data.regions.put(key, region);
        }
        StoragePage page;
        if (region.available.isEmpty()) {
            page = new StoragePage(data.nextPageId++, region);
            region.available.add(page);
            data.pages.put(Integer.valueOf(page.id), page);
        } else {
            page = region.available.iterator().next();
        }
        page.reservedCount++;
        if (page.reservedCount == PAGE_PRIMITIVE_CAPACITY) {
            region.available.remove(page);
        }
        data.storageOwners.put(primitiveKey, page);
        return page;
    }

    private void markPage(StoragePage page, boolean topologyChanged) {
        page.topologyChanged |= topologyChanged;
        data.dirtyPages.add(page);
    }

    private void registerVertices(Primitive primitive) {
        Map<MeshVertexKey, VertexUse> uses = new LinkedHashMap<MeshVertexKey, VertexUse>();
        for (int slot = 0; slot < primitive.faces.length; slot++) {
            int face = primitive.faces[slot];
            int tubeEdge = primitive.junction ? ChainPreviewMesh.AUX_UNDEFINED : slot;
            for (int corner = 0; corner < 4; corner++) {
                MeshVertexKey key = primitive.corners[
                    ChainPreviewMeshBuilder.CUBOID_QUAD_INDICES[face * 4 + corner]].byPosition();
                VertexUse use = uses.get(key);
                if (use == null) {
                    use = new VertexUse(primitive);
                    uses.put(key, use);
                }
                use.faceMask |= 1 << face;
                use.tubeEdges[face] = tubeEdge;
            }
        }
        primitive.uses = uses;
        for (Map.Entry<MeshVertexKey, VertexUse> entry : uses.entrySet()) {
            PositionAttributes attributes = data.positions.get(entry.getKey());
            if (attributes == null) {
                attributes = new PositionAttributes();
                data.positions.put(entry.getKey(), attributes);
            }
            attributes.uses.put(primitive, entry.getValue());
            data.positionUseCount++;
            reducePosition(attributes);
        }
    }

    private void unregisterVertices(Primitive primitive) {
        for (MeshVertexKey key : primitive.uses.keySet()) {
            PositionAttributes attributes = data.positions.get(key);
            attributes.uses.remove(primitive);
            data.positionUseCount--;
            if (attributes.uses.isEmpty()) {
                data.positions.remove(key);
            } else {
                reducePosition(attributes);
            }
        }
        primitive.uses = null;
    }

    /** 只归约发生变化的整数位置；每处最多关联局部接头与管段，属性跨面、跨页共享。 */
    private void reducePosition(PositionAttributes attributes) {
        TargetEntry owner = null;
        VertexUse[] writers = new VertexUse[6];
        for (VertexUse use : attributes.uses.values()) {
            TargetEntry candidate = use.primitive.owner;
            if (owner == null || candidate.sequence < owner.sequence) {
                owner = candidate;
            }
            for (int face = 0; face < writers.length; face++) {
                if ((use.faceMask & (1 << face)) != 0
                        && (writers[face] == null || precedes(use.primitive, writers[face].primitive))) {
                    writers[face] = use;
                }
            }
        }
        boolean changed = attributes.owner != owner;
        attributes.owner = owner;
        for (int face = 0; face < writers.length; face++) {
            int tubeEdge = writers[face] == null
                ? ChainPreviewMesh.AUX_UNDEFINED : writers[face].tubeEdges[face];
            changed |= attributes.tubeEdges[face] != tubeEdge;
            attributes.tubeEdges[face] = tubeEdge;
        }
        if (changed) {
            for (Primitive primitive : attributes.uses.keySet()) {
                markPage(primitive.page, true);
            }
        }
    }

    /** 与参考发射顺序一致：接头优先，管段按首次贡献目标及其可见段顺序首写。 */
    private static boolean precedes(Primitive first, Primitive second) {
        if (first.junction != second.junction) {
            return first.junction;
        }
        if (first.owner.sequence != second.owner.sequence) {
            return first.owner.sequence < second.owner.sequence;
        }
        if (first.ordinal != second.ordinal) {
            return first.ordinal < second.ordinal;
        }
        if (first.key instanceof GridEdge && second.key instanceof GridEdge) {
            GridEdge a = (GridEdge) first.key;
            GridEdge b = (GridEdge) second.key;
            int start = a.start.compareTo(b.start);
            return start != 0 ? start < 0 : a.end.compareTo(b.end) < 0;
        }
        return false;
    }

    private static <T> T take(LinkedHashSet<T> values) {
        Iterator<T> iterator = values.iterator();
        T value = iterator.next();
        iterator.remove();
        return value;
    }

    static final class TargetEntry {
        final BlockPos position;
        final int semanticClass;
        final long sequence;
        boolean evaluated;
        boolean included;
        LineSegment[] segments = ChainPreviewMeshBuilder.NO_SEGMENTS;

        TargetEntry(BlockPos position, int semanticClass, long sequence) {
            this.position = position;
            this.semanticClass = semanticClass;
            this.sequence = sequence;
        }
    }

    private static final class EdgeContribution {
        final TargetEntry target;
        final int ordinal;

        EdgeContribution(TargetEntry target, int ordinal) {
            this.target = target;
            this.ordinal = ordinal;
        }
    }

    private static final class EdgeRecord {
        final GridEdge edge;
        // 单位格边最多由四个目标贡献；保留目标身份才能在删除最早贡献者后恢复语义。
        final TreeMap<Long, EdgeContribution> contributors = new TreeMap<Long, EdgeContribution>();

        EdgeRecord(GridEdge edge) {
            this.edge = edge;
        }

        EdgeContribution first() {
            return contributors.firstEntry().getValue();
        }
    }

    private static final class PointRecord {
        final GridPoint position;
        final Map<GridEdge, EdgeRecord> incident = new LinkedHashMap<GridEdge, EdgeRecord>();
        int mask;

        PointRecord(GridPoint position) {
            this.position = position;
        }
    }

    static final class Primitive {
        final Object key;
        final boolean junction;
        StoragePage page;
        TargetEntry owner;
        int ordinal;
        MeshVertexKey[] corners;
        int[] faces;
        Map<MeshVertexKey, VertexUse> uses;

        Primitive(Object key, boolean junction) {
            this.key = key;
            this.junction = junction;
        }
    }

    private static final class VertexUse {
        final Primitive primitive;
        final int[] tubeEdges = new int[6];
        int faceMask;

        VertexUse(Primitive primitive) {
            this.primitive = primitive;
            Arrays.fill(tubeEdges, ChainPreviewMesh.AUX_UNDEFINED);
        }
    }

    static final class PositionAttributes {
        final Map<Primitive, VertexUse> uses = new LinkedHashMap<Primitive, VertexUse>();
        final int[] tubeEdges = new int[6];
        TargetEntry owner;

        PositionAttributes() {
            Arrays.fill(tubeEdges, ChainPreviewMesh.AUX_UNDEFINED);
        }
    }

    private static final class RegionKey {
        final long x;
        final long y;
        final long z;

        RegionKey(GridPoint point) {
            x = Math.floorDiv(point.x, (long) PAGE_SPATIAL_SPAN);
            y = Math.floorDiv(point.y, (long) PAGE_SPATIAL_SPAN);
            z = Math.floorDiv(point.z, (long) PAGE_SPATIAL_SPAN);
        }

        @Override
        public boolean equals(Object other) {
            if (!(other instanceof RegionKey)) {
                return false;
            }
            RegionKey that = (RegionKey) other;
            return x == that.x && y == that.y && z == that.z;
        }

        @Override
        public int hashCode() {
            int result = Long.valueOf(x).hashCode();
            result = 31 * result + Long.valueOf(y).hashCode();
            return 31 * result + Long.valueOf(z).hashCode();
        }
    }

    private static final class Region {
        final RegionKey key;
        final LinkedHashSet<StoragePage> available = new LinkedHashSet<StoragePage>();

        Region(RegionKey key) {
            this.key = key;
        }
    }

    static final class StoragePage {
        final int id;
        final Region region;
        final int originX;
        final int originY;
        final int originZ;
        final LinkedHashSet<Primitive> primitives = new LinkedHashSet<Primitive>();
        int reservedCount;
        int faceCount;
        int vertexCount;
        int indexCount;
        int auxByteCount;
        boolean published;
        boolean topologyChanged;

        StoragePage(int id, Region region) {
            this.id = id;
            this.region = region;
            originX = anchor(region.key.x);
            originY = anchor(region.key.y);
            originZ = anchor(region.key.z);
        }

        private static int anchor(long cell) {
            long value = cell * PAGE_SPATIAL_SPAN;
            return (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, value));
        }
    }

    private static final class Data {
        final List<TargetEntry> orderedTargets = new ArrayList<TargetEntry>();
        final Map<BlockPos, TargetEntry> targets = new HashMap<BlockPos, TargetEntry>();
        final Set<BlockPos> occupancy = new HashSet<BlockPos>();
        final Map<GridEdge, EdgeRecord> edges = new HashMap<GridEdge, EdgeRecord>();
        final Map<GridPoint, PointRecord> points = new HashMap<GridPoint, PointRecord>();
        final Map<Object, Primitive> primitives = new HashMap<Object, Primitive>();
        // 单代所有潜在键来自每目标的十二条边和八个角，首次槽记录同样有界。
        final Map<Object, StoragePage> storageOwners = new HashMap<Object, StoragePage>();
        final Map<MeshVertexKey, PositionAttributes> positions =
            new HashMap<MeshVertexKey, PositionAttributes>();
        final Map<RegionKey, Region> regions = new HashMap<RegionKey, Region>();
        final Map<Integer, StoragePage> pages = new LinkedHashMap<Integer, StoragePage>();
        final LinkedHashSet<TargetEntry> dirtyTargets = new LinkedHashSet<TargetEntry>();
        final LinkedHashSet<GridPoint> dirtyPoints = new LinkedHashSet<GridPoint>();
        final LinkedHashSet<GridEdge> dirtyEdges = new LinkedHashSet<GridEdge>();
        final LinkedHashSet<StoragePage> dirtyPages = new LinkedHashSet<StoragePage>();
        long lastSequence = -1;
        int evaluatedTargetCount;
        int visibleTargets;
        int culledTargets;
        int visibleSegments;
        int edgeContributionCount;
        int positionUseCount;
        int nextPageId;
        int publishedPages;
        int vertexCount;
        int indexCount;
        int auxByteCount;
        boolean truncated;
        VisualParameters visuals;
        VisualParameters colorVisuals;
        boolean colorsCoherent;

        int cacheEntries() {
            return orderedTargets.size() + targets.size() + occupancy.size() + edges.size()
                + edgeContributionCount + points.size() + edges.size() * 2
                + primitives.size() * 2 + positions.size() + positionUseCount * 2
                + storageOwners.size() + regions.size() + pages.size();
        }
    }

    /** 从 LOD 决策到页编译共享一个恢复游标，开始修订没有无预算的准备阶段。 */
    static final class Update {
        private final ChainPreviewTopology topology;
        private final VisualParameters visuals;
        private final boolean cpuColorsRequired;
        private final int targetLimit;
        private final long targetSequence;
        private List<ChainPreviewSceneUpdate.Page> changedPages = new ArrayList<ChainPreviewSceneUpdate.Page>();
        private Iterator<BlockPos> memoryIterator;
        private Iterator<StoragePage> visualPageIterator;
        private StoragePage compilingPage;
        private ChainPreviewPageCompiler compiler;
        private int phase;
        private int targetCursor;
        private boolean fullLodCheck;
        private boolean colorsChanged;
        private boolean thicknessChanged;
        private boolean complete;
        private int processedTargets;
        private int recomputedTargets;
        private int changedPrimitives;
        private int compiledPages;
        private int visibleTargets;
        private int culledTargets;
        private int cacheEntries;
        private int pageCount;
        private int vertexCount;
        private int indexCount;
        private int auxByteCount;
        private boolean truncated;

        Update(ChainPreviewTopology topology, VisualParameters visuals, boolean cpuColorsRequired,
                int targetLimit, long targetSequence) {
            this.topology = topology;
            this.visuals = visuals;
            this.cpuColorsRequired = cpuColorsRequired;
            this.targetLimit = targetLimit;
            this.targetSequence = targetSequence;
        }

        boolean advance(WorkGate gate) {
            topology.checkLive();
            if (complete) {
                return true;
            }
            Data data = topology.data;
            if (phase == 0) {
                if (shouldYield(gate)) {
                    return false;
                }
                boolean reset = topology.lodReset.consume();
                fullLodCheck = !visuals.sameLod(data.visuals) || (reset && visuals.isLodEnabled());
                colorsChanged = cpuColorsRequired
                    && (!data.colorsCoherent || !visuals.sameColors(data.colorVisuals));
                thicknessChanged = data.visuals == null
                    || visuals.getBarThickness() != data.visuals.getBarThickness();
                targetCursor = fullLodCheck ? 0 : data.evaluatedTargetCount;
                memoryIterator = reset ? topology.lodMemory.iterator() : null;
                phase = 1;
            }
            if (phase == 1) {
                while (memoryIterator != null && memoryIterator.hasNext()) {
                    if (shouldYield(gate)) {
                        return false;
                    }
                    memoryIterator.next();
                    memoryIterator.remove();
                }
                memoryIterator = null;
                phase = 2;
            }
            if (phase == 2) {
                while (targetCursor < targetLimit) {
                    if (shouldYield(gate)) {
                        return false;
                    }
                    TargetEntry target = data.orderedTargets.get(targetCursor++);
                    boolean included = !visuals.isLodEnabled() || !ChainPreviewMeshBuilder.decideLodCull(
                        topology.lodMemory, visuals, target.position, null);
                    if (!target.evaluated) {
                        target.evaluated = true;
                        if (!included) {
                            data.culledTargets++;
                        }
                        topology.markNeighborhood(target);
                    } else if (target.included != included) {
                        data.culledTargets += included ? -1 : 1;
                    }
                    if (target.included != included) {
                        target.included = included;
                        if (included) {
                            data.occupancy.add(target.position);
                        } else {
                            data.occupancy.remove(target.position);
                        }
                        topology.markNeighborhood(target);
                    }
                    processedTargets++;
                }
                memoryIterator = fullLodCheck && visuals.isLodEnabled()
                    ? topology.lodMemory.iterator() : null;
                phase = 3;
            }
            if (phase == 3) {
                while (memoryIterator != null && memoryIterator.hasNext()) {
                    if (shouldYield(gate)) {
                        return false;
                    }
                    TargetEntry target = data.targets.get(memoryIterator.next());
                    if (target == null || target.included) {
                        memoryIterator.remove();
                    }
                }
                memoryIterator = null;
                phase = 4;
            }
            if (phase == 4) {
                while (!data.dirtyTargets.isEmpty()) {
                    if (shouldYield(gate)) {
                        return false;
                    }
                    topology.refreshTarget(take(data.dirtyTargets));
                    recomputedTargets++;
                }
                phase = 5;
            }
            if (phase == 5) {
                while (!data.dirtyPoints.isEmpty()) {
                    if (shouldYield(gate)) {
                        return false;
                    }
                    topology.refreshPoint(take(data.dirtyPoints), this);
                }
                phase = 6;
            }
            if (phase == 6) {
                while (!data.dirtyEdges.isEmpty()) {
                    if (shouldYield(gate)) {
                        return false;
                    }
                    topology.refreshEdge(take(data.dirtyEdges), this);
                }
                visualPageIterator = colorsChanged || thicknessChanged ? data.pages.values().iterator() : null;
                phase = 7;
            }
            if (phase == 7) {
                while (visualPageIterator != null && visualPageIterator.hasNext()) {
                    if (shouldYield(gate)) {
                        return false;
                    }
                    StoragePage page = visualPageIterator.next();
                    if (!page.primitives.isEmpty()) {
                        topology.markPage(page, thicknessChanged);
                    }
                }
                visualPageIterator = null;
                phase = 8;
            }
            if (phase == 8) {
                while (compilingPage != null || !data.dirtyPages.isEmpty()) {
                    if (compilingPage == null) {
                        if (shouldYield(gate)) {
                            return false;
                        }
                        compilingPage = take(data.dirtyPages);
                        if (compilingPage.primitives.isEmpty()) {
                            if (compilingPage.published) {
                                finishPage(ChainPreviewMesh.EMPTY, data);
                            } else {
                                compilingPage.topologyChanged = false;
                            }
                            compilingPage = null;
                            continue;
                        }
                        compiler = new ChainPreviewPageCompiler(
                            compilingPage, data.positions, visuals, data.truncated);
                    }
                    if (!compiler.advance(new WorkGate() {
                        @Override
                        public boolean shouldYield() {
                            return Update.this.shouldYield(gate);
                        }
                    })) {
                        return false;
                    }
                    topology.checkLive();
                    finishPage(compiler.getMesh(), data);
                    compiledPages++;
                    compiler = null;
                    compilingPage = null;
                }
                phase = 9;
            }
            if (shouldYield(gate)) {
                return false;
            }
            data.evaluatedTargetCount = targetLimit;
            if (colorsChanged || thicknessChanged) {
                data.colorVisuals = visuals;
                data.colorsCoherent = true;
            } else if (!changedPages.isEmpty() && !visuals.sameColors(data.colorVisuals)) {
                // shader 期间局部新页可采样新相机；转回 CPU 着色时须覆盖整代颜色。
                data.colorsCoherent = false;
            }
            data.visuals = visuals;
            visibleTargets = data.visibleTargets;
            culledTargets = data.culledTargets;
            cacheEntries = data.cacheEntries();
            pageCount = data.publishedPages;
            vertexCount = data.vertexCount;
            indexCount = data.indexCount;
            auxByteCount = data.auxByteCount;
            truncated = data.truncated;
            changedPages = Collections.unmodifiableList(changedPages);
            complete = true;
            return true;
        }

        private boolean shouldYield(WorkGate gate) {
            topology.checkLive();
            return gate.shouldYield();
        }

        private void finishPage(ChainPreviewMesh mesh, Data data) {
            data.vertexCount += mesh.getVertexCount() - compilingPage.vertexCount;
            data.indexCount += mesh.getIndexCount() - compilingPage.indexCount;
            data.auxByteCount += mesh.getAuxByteCount() - compilingPage.auxByteCount;
            boolean published = !mesh.isEmpty();
            if (published != compilingPage.published) {
                data.publishedPages += published ? 1 : -1;
            }
            compilingPage.vertexCount = mesh.getVertexCount();
            compilingPage.indexCount = mesh.getIndexCount();
            compilingPage.auxByteCount = mesh.getAuxByteCount();
            compilingPage.published = published;
            changedPages.add(new ChainPreviewSceneUpdate.Page(
                compilingPage.id, mesh, compilingPage.topologyChanged));
            compilingPage.topologyChanged = false;
        }

        private void release() {
            memoryIterator = null;
            visualPageIterator = null;
            compilingPage = null;
            compiler = null;
            if (!complete) {
                changedPages = null;
            }
        }

        List<ChainPreviewSceneUpdate.Page> getChangedPages() {
            if (!complete) {
                throw new IllegalStateException("Streaming update is not complete");
            }
            return changedPages;
        }

        long getTargetSequence() {
            return targetSequence;
        }

        int getVisibleTargetCount() {
            return visibleTargets;
        }

        int getCulledTargetCount() {
            return culledTargets;
        }

        int getCacheEntryCount() {
            return cacheEntries;
        }

        int getPageCount() {
            return pageCount;
        }

        int getVertexCount() {
            return vertexCount;
        }

        int getIndexCount() {
            return indexCount;
        }

        int getAuxByteCount() {
            return auxByteCount;
        }

        boolean isTruncated() {
            return truncated;
        }

        int getProcessedTargetCount() {
            return processedTargets;
        }

        int getRecomputedTargetCount() {
            return recomputedTargets;
        }

        int getChangedPrimitiveCount() {
            return changedPrimitives;
        }

        int getCompiledPageCount() {
            return compiledPages;
        }
    }
}
