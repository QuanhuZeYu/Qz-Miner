package club.heiqi.qz_miner.chain.client.render;

import java.nio.ByteBuffer;

import org.junit.Assert;
import org.junit.Test;

import club.heiqi.qz_miner.chain.client.ChainPreviewMesh;

/** 验证辅助缓冲内容、无上下文生命周期和程序类初始化；真实 GL 状态恢复另由宿主实机验收。 */
public class ChainPreviewShaderFenceTest {

    /** 纯 JVM 分配器：headless 测试不加载 LWJGL native。 */
    private static final ChainPreviewShaderBackend.BufferAllocator HEAP_ALLOCATOR =
            new ChainPreviewShaderBackend.BufferAllocator() {

                @Override
                public java.nio.FloatBuffer floatBuffer(int capacity) {
                    return java.nio.ByteBuffer.allocate(capacity * 4).asFloatBuffer();
                }

                @Override
                public java.nio.IntBuffer intBuffer(int capacity) {
                    return java.nio.ByteBuffer.allocate(capacity * 4).asIntBuffer();
                }

                @Override
                public ByteBuffer byteBuffer(int capacity) {
                    return ByteBuffer.allocate(capacity);
                }
            };

    /**
     * D5：无语义流时 aAux 必须整段填 0xFF。
     *
     * <p>只填前 64 字节会让第 16 个顶点之后的 aAux 读到未定义数据；B2.3 接线颜色语义后必现。</p>
     */
    @Test
    public void undefinedAuxBufferFillsEveryRequestedByte() {
        for (int vertexCount : new int[] {1, 16, 4096, 65536}) {
            int required = vertexCount * 4;
            ByteBuffer buffer = ChainPreviewShaderBackend.prepareUndefinedBuffer(null, required, HEAP_ALLOCATOR);
            Assert.assertEquals("position 必须归零", 0, buffer.position());
            Assert.assertTrue("buffer 长度必须覆盖请求", buffer.limit() >= required);
            for (int index = 0; index < required; index++) {
                Assert.assertEquals("第 " + index + " 字节必须是 0xFF（未定义）",
                        (byte) 0xFF, buffer.get(index));
            }
        }
    }

    /** 纯 JVM 分配器下实际调用空网格上传、绘制与释放，验证无上下文生命周期可安全结束。 */
    @Test
    public void backendWithHeapAllocatorSurvivesFullLifecycle() {
        ChainPreviewShaderBackend backend = new ChainPreviewShaderBackend(
                new ChainPreviewShaderProgram(), HEAP_ALLOCATOR);
        backend.ensureReady();
        backend.uploadTopology(null);
        backend.uploadTopology(ChainPreviewMesh.EMPTY);
        Assert.assertFalse(backend.uploadColors(ChainPreviewMesh.EMPTY));
        backend.draw(null);
        Assert.assertTrue(backend.describe().contains("drawFailures="));
        backend.dispose();
    }

    /** 同一缓冲复用：第二次请求较短长度时不得残留上一次的有效数据。 */
    @Test
    public void undefinedAuxBufferReuseKeepsPrefixUndefined() {
        ByteBuffer reused = ChainPreviewShaderBackend.prepareUndefinedBuffer(null, 4096, HEAP_ALLOCATOR);
        reused = ChainPreviewShaderBackend.prepareUndefinedBuffer(reused, 256, HEAP_ALLOCATOR);
        Assert.assertEquals(0, reused.position());
        for (int index = 0; index < 256; index++) {
            Assert.assertEquals((byte) 0xFF, reused.get(index));
        }
    }

    /** 类首次加载保持 native 惰性访问，使无上下文失败留在可处理的实例入口。 */
    @Test
    public void staticInitializationDoesNotTouchLwjgl() throws Exception {
        // 直接触发程序类初始化与构造，检查当前无上下文环境下的实际结果。
        String programName = ChainPreviewShaderProgram.class.getName();
        Assert.assertNotNull(Class.forName(programName));
        Assert.assertNotNull(ChainPreviewShaderBackend.class.getName());
        Assert.assertNotNull(new ChainPreviewShaderProgram().toString());
    }
}
