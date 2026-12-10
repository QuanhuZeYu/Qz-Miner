package club.heiqi.qz_miner.chain.client;

import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;

import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.MeshVertexKey;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.VisualParameters;
import club.heiqi.qz_miner.chain.client.ChainPreviewMeshBuilder.WorkGate;
import club.heiqi.qz_miner.chain.client.ChainPreviewTopology.PositionAttributes;
import club.heiqi.qz_miner.chain.client.ChainPreviewTopology.Primitive;
import club.heiqi.qz_miner.chain.client.ChainPreviewTopology.StoragePage;
import club.heiqi.qz_miner.chain.client.ChainPreviewTopology.TargetEntry;

/** 有界页编译器；整数位置与属性取自整代拓扑，页边界不参与几何规则。 */
final class ChainPreviewPageCompiler {

    private final StoragePage page;
    private final Map<MeshVertexKey, PositionAttributes> positions;
    private final VisualParameters visuals;
    private final boolean truncated;
    private final Iterator<Primitive> primitives;
    private final Map<MeshVertexKey, Integer> vertexIndices = new HashMap<MeshVertexKey, Integer>();
    private final Set<Long> owners = new HashSet<Long>();
    private final float[] vertices;
    private final float[] colors;
    private final int[] indices;
    private final byte[] aux;
    private final byte[] directions;
    private Primitive current;
    private int faceCursor;
    private int vertexCount;
    private int indexCount;
    private ChainPreviewMesh mesh;

    ChainPreviewPageCompiler(
            StoragePage page, Map<MeshVertexKey, PositionAttributes> positions,
            VisualParameters visuals, boolean truncated) {
        this.page = page;
        this.positions = positions;
        this.visuals = visuals;
        this.truncated = truncated;
        primitives = page.primitives.iterator();
        // 最坏每面四个独立顶点；页图元上限同时约束分配和收尾复制的最大工作量。
        int capacity = page.faceCount * 4;
        vertices = new float[capacity * 3];
        colors = new float[capacity * 4];
        indices = new int[capacity];
        aux = new byte[capacity * ChainPreviewMesh.AUX_BYTES_PER_VERTEX];
        directions = new byte[capacity * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX];
    }

    boolean advance(WorkGate gate) {
        if (mesh != null) {
            return true;
        }
        while (current != null || primitives.hasNext()) {
            if (current == null) {
                if (gate.shouldYield()) {
                    return false;
                }
                current = primitives.next();
                owners.add(Long.valueOf(current.owner.sequence));
                faceCursor = 0;
            }
            while (faceCursor < current.faces.length) {
                if (gate.shouldYield()) {
                    return false;
                }
                appendFace(current.faces[faceCursor++]);
            }
            current = null;
        }
        if (gate.shouldYield()) {
            return false;
        }
        mesh = new ChainPreviewMesh(
            vertices, vertexCount * 3, colors, vertexCount * 4, indices, indexCount,
            page.originX, page.originY, page.originZ, owners.size(), truncated, 0,
            Arrays.copyOf(aux, vertexCount * ChainPreviewMesh.AUX_BYTES_PER_VERTEX),
            Arrays.copyOf(directions, vertexCount * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX));
        return true;
    }

    private void appendFace(int face) {
        for (int corner = 0; corner < 4; corner++) {
            MeshVertexKey key = current.corners[
                ChainPreviewMeshBuilder.CUBOID_QUAD_INDICES[face * 4 + corner]];
            MeshVertexKey vertexKey = key.tiedToFace(face);
            Integer existing = vertexIndices.get(vertexKey);
            int index;
            if (existing == null) {
                index = appendVertex(key, face);
                vertexIndices.put(vertexKey, Integer.valueOf(index));
            } else {
                index = existing.intValue();
            }
            indices[indexCount++] = index;
        }
    }

    private int appendVertex(MeshVertexKey key, int face) {
        PositionAttributes attributes = positions.get(key.byPosition());
        if (attributes == null || attributes.owner == null) {
            throw new IllegalStateException("Missing global vertex attributes");
        }
        int index = vertexCount++;
        float halfThickness = visuals.getBarThickness() * 0.5F;
        float x = ChainPreviewMeshBuilder.localCoordinate(key.x, key.offsetX, page.originX, halfThickness);
        float y = ChainPreviewMeshBuilder.localCoordinate(key.y, key.offsetY, page.originY, halfThickness);
        float z = ChainPreviewMeshBuilder.localCoordinate(key.z, key.offsetZ, page.originZ, halfThickness);
        int positionOffset = index * 3;
        vertices[positionOffset] = x;
        vertices[positionOffset + 1] = y;
        vertices[positionOffset + 2] = z;
        float[] normal = ChainPreviewMeshBuilder.FACE_NORMALS[face];
        float shade = visuals.isFaceShadingEnabled()
            ? ChainPreviewMeshBuilder.faceShading(normal[0], normal[1], normal[2]) : 1.0F;
        int colorOffset = index * 4;
        colors[colorOffset] = ChainPreviewMeshBuilder.BASE_RED * shade;
        colors[colorOffset + 1] = ChainPreviewMeshBuilder.BASE_GREEN * shade;
        colors[colorOffset + 2] = ChainPreviewMeshBuilder.BASE_BLUE * shade;
        colors[colorOffset + 3] = visuals.alphaFor(
            page.originX + (double) x, page.originY + (double) y, page.originZ + (double) z);
        int directionOffset = index * ChainPreviewMesh.DIRECTION_BYTES_PER_VERTEX;
        directions[directionOffset] = ChainPreviewMeshBuilder.directionByte(normal[0]);
        directions[directionOffset + 1] = ChainPreviewMeshBuilder.directionByte(normal[1]);
        directions[directionOffset + 2] = ChainPreviewMeshBuilder.directionByte(normal[2]);
        TargetEntry owner = attributes.owner;
        int order = (int) owner.sequence;
        int auxOffset = index * ChainPreviewMesh.AUX_BYTES_PER_VERTEX;
        aux[auxOffset] = (byte) owner.semanticClass;
        aux[auxOffset + 1] = (byte) attributes.tubeEdges[face];
        aux[auxOffset + 2] = (byte) (order & 0xFF);
        aux[auxOffset + 3] = (byte) ((order >>> 8) & 0xFF);
        return index;
    }

    ChainPreviewMesh getMesh() {
        if (mesh == null) {
            throw new IllegalStateException("Preview page compilation is not complete");
        }
        return mesh;
    }
}
