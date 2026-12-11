package club.heiqi.qz_miner.chain.state;

import club.heiqi.qz_miner.chain.planner.ChainTarget;
import club.heiqi.qz_miner.chain.selection.CuboidBounds;

/** 同一个请求冻结的纯值空间身份；不持有世界、玩家、工具或可变输入。 */
public final class TargetPolicyRoundAnchor {
    public static final int HORIZONTAL_LIMIT = 30000000;
    public static final int WORLD_HEIGHT = 256;

    private final int dimensionId;
    private final int originX;
    private final int originY;
    private final int originZ;
    private final int interactFace;
    private final float interactHitX;
    private final float interactHitY;
    private final float interactHitZ;
    private final int requestedChainRadius;
    private final int requestedChainMaxBlocks;
    private final CuboidBounds cuboidBounds;

    public TargetPolicyRoundAnchor(int dimensionId, int originX, int originY, int originZ,
            int interactFace, float interactHitX, float interactHitY, float interactHitZ,
            int requestedChainRadius, int requestedChainMaxBlocks, CuboidBounds cuboidBounds) {
        requireCoordinates(originX, originY, originZ);
        if (interactFace < 0 || interactFace > 5 || !validHit(interactHitX)
                || !validHit(interactHitY) || !validHit(interactHitZ)
                || requestedChainRadius <= 0 || requestedChainMaxBlocks <= 0) {
            throw new IllegalArgumentException("轮次空间锚点字段非法");
        }
        if (cuboidBounds != null) {
            requireCoordinates(cuboidBounds.getMinX(), cuboidBounds.getMinY(), cuboidBounds.getMinZ());
            requireCoordinates(cuboidBounds.getMaxX(), cuboidBounds.getMaxY(), cuboidBounds.getMaxZ());
            if (cuboidBounds.getDimensionId() != dimensionId || !cuboidBounds.fitsWithin(requestedChainMaxBlocks)) {
                throw new IllegalArgumentException("轮次选区与请求维度或上限不一致");
            }
        }
        this.dimensionId = dimensionId;
        this.originX = originX;
        this.originY = originY;
        this.originZ = originZ;
        this.interactFace = interactFace;
        this.interactHitX = interactHitX;
        this.interactHitY = interactHitY;
        this.interactHitZ = interactHitZ;
        this.requestedChainRadius = requestedChainRadius;
        this.requestedChainMaxBlocks = requestedChainMaxBlocks;
        this.cuboidBounds = cuboidBounds;
    }

    public static TargetPolicyRoundAnchor fromRequest(int dimensionId, ChainRequest request) {
        if (request == null || request.getOrigin() == null) {
            throw new IllegalArgumentException("轮次空间锚点缺少请求");
        }
        ChainTarget origin = request.getOrigin();
        return new TargetPolicyRoundAnchor(dimensionId, origin.getX(), origin.getY(), origin.getZ(),
                request.getInteractFace(), request.getInteractHitX(), request.getInteractHitY(), request.getInteractHitZ(),
                request.getRequestedChainRadius(), request.getRequestedChainMaxBlocks(), request.getCuboidBounds());
    }

    private static void requireCoordinates(int x, int y, int z) {
        if (x < -HORIZONTAL_LIMIT || x >= HORIZONTAL_LIMIT || z < -HORIZONTAL_LIMIT || z >= HORIZONTAL_LIMIT
                || y < 0 || y >= WORLD_HEIGHT) {
            throw new IllegalArgumentException("轮次空间锚点坐标超界");
        }
    }

    private static boolean validHit(float hit) {
        return !Float.isNaN(hit) && !Float.isInfinite(hit) && hit >= 0.0F && hit <= 1.0F;
    }

    public int getDimensionId() {
        return dimensionId;
    }

    public int getOriginX() {
        return originX;
    }

    public int getOriginY() {
        return originY;
    }

    public int getOriginZ() {
        return originZ;
    }

    public int getInteractFace() {
        return interactFace;
    }

    public float getInteractHitX() {
        return interactHitX;
    }

    public float getInteractHitY() {
        return interactHitY;
    }

    public float getInteractHitZ() {
        return interactHitZ;
    }

    /** 请求界限，不是客户端显示收窄值，也不重新读取当前服务器配置。 */
    public int getRequestedChainRadius() {
        return requestedChainRadius;
    }

    public int getRequestedChainMaxBlocks() {
        return requestedChainMaxBlocks;
    }

    public CuboidBounds getCuboidBounds() {
        return cuboidBounds;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof TargetPolicyRoundAnchor)) {
            return false;
        }
        TargetPolicyRoundAnchor that = (TargetPolicyRoundAnchor) other;
        return dimensionId == that.dimensionId && originX == that.originX && originY == that.originY
                && originZ == that.originZ && interactFace == that.interactFace
                && Float.compare(interactHitX, that.interactHitX) == 0
                && Float.compare(interactHitY, that.interactHitY) == 0
                && Float.compare(interactHitZ, that.interactHitZ) == 0
                && requestedChainRadius == that.requestedChainRadius
                && requestedChainMaxBlocks == that.requestedChainMaxBlocks
                && java.util.Objects.equals(cuboidBounds, that.cuboidBounds);
    }

    @Override
    public int hashCode() {
        return java.util.Objects.hash(dimensionId, originX, originY, originZ, interactFace,
                Float.floatToIntBits(interactHitX), Float.floatToIntBits(interactHitY),
                Float.floatToIntBits(interactHitZ), requestedChainRadius, requestedChainMaxBlocks, cuboidBounds);
    }
}
