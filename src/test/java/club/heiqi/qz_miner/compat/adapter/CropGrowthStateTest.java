package club.heiqi.qz_miner.compat.adapter;

import java.util.Arrays;
import java.util.Collections;

import org.junit.Assert;
import org.junit.Test;

import net.minecraft.block.Block;
import net.minecraft.block.material.Material;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;

/** 作物三态、vanilla 映射与 adapter fail-closed 合同。 */
public class CropGrowthStateTest {

    private static final Block TEST_BLOCK = new TestBlock();

    /** vanilla canGrow 返回值映射为成熟度。 */
    @Test
    public void vanillaCanGrowResultMapsToGrowthState() {
        Assert.assertEquals("can-grow=true 必须是未成熟",
                CropGrowthState.IMMATURE, CompatAdapters.classifyVanillaGrowth(true));
        Assert.assertEquals("can-grow=false 必须是成熟",
                CropGrowthState.MATURE, CompatAdapters.classifyVanillaGrowth(false));
    }

    /** 方块实例或 metadata 漂移时拒绝使用原目标。 */
    @Test
    public void liveBlockIdentityAndMetadataMustMatch() {
        Assert.assertTrue("同实例同 metadata 必须判为一致",
                CompatAdapters.matchesLiveBlock(TEST_BLOCK, 6, TEST_BLOCK, 6));
        Assert.assertFalse("块漂移必须拒绝（否则会按陈旧方块判成熟度）",
                CompatAdapters.matchesLiveBlock(new TestBlock(), 6, TEST_BLOCK, 6));
        Assert.assertFalse("metadata 漂移必须拒绝（否则 meta 6/7 会串味）",
                CompatAdapters.matchesLiveBlock(TEST_BLOCK, 7, TEST_BLOCK, 6));
        Assert.assertFalse("期望 metadata 非法必须拒绝",
                CompatAdapters.matchesLiveBlock(TEST_BLOCK, 6, TEST_BLOCK, -1));
        Assert.assertFalse("live 方块缺失必须拒绝",
                CompatAdapters.matchesLiveBlock(null, 0, TEST_BLOCK, 0));
    }

    /** 默认 adapter 不得猜测成熟度。 */
    @Test
    public void adapterDefaultIsUnknown() {
        CropCompatAdapter adapter = new RecognizingAdapter();
        Assert.assertEquals(CropGrowthState.UNKNOWN,
                adapter.growthState(null, 0, 0, 0, TEST_BLOCK, 0, null));
    }

    /** 已识别 adapter 可跳过 UNKNOWN，返回后续首个已知结果。 */
    @Test
    public void facadeReturnsFirstNonUnknownFromRecognizedAdapters() {
        CropCompatAdapter unknown = new RecognizingAdapter();
        CropCompatAdapter mature = new FixedGrowthAdapter(CropGrowthState.MATURE);
        CropCompatAdapter immature = new FixedGrowthAdapter(CropGrowthState.IMMATURE);

        CropGrowthState state = CompatAdapters.growthState(
                null, 0, 0, 0, TEST_BLOCK, 0, null, Arrays.asList(unknown, mature, immature));

        Assert.assertEquals(CropGrowthState.MATURE, state);
    }

    /** 未识别、null 返回和可选兼容异常全部 fail-closed。 */
    @Test
    public void unknownAndAdapterFailuresAreFailClosed() {
        Assert.assertEquals(CropGrowthState.UNKNOWN, CompatAdapters.growthState(
                null, 0, 0, 0, TEST_BLOCK, 0, null,
                Collections.<CropCompatAdapter>singletonList(new NonRecognizingAdapter())));
        Assert.assertEquals(CropGrowthState.UNKNOWN, CompatAdapters.growthState(
                null, 0, 0, 0, TEST_BLOCK, 0, null,
                Collections.<CropCompatAdapter>singletonList(new FixedGrowthAdapter(null))));
        Assert.assertEquals(CropGrowthState.UNKNOWN, CompatAdapters.growthState(
                null, 0, 0, 0, TEST_BLOCK, 0, null,
                Collections.<CropCompatAdapter>singletonList(new ThrowingGrowthAdapter())));
    }

    /** 测试方块。 */
    private static final class TestBlock extends Block {
        private TestBlock() {
            super(Material.plants);
        }
    }

    /** 只识别作物并使用接口默认 UNKNOWN。 */
    private static class RecognizingAdapter implements CropCompatAdapter {
        @Override
        public boolean isAvailable() {
            return true;
        }

        @Override
        public boolean isCropBlock(Block block, TileEntity tileEntity) {
            return block == TEST_BLOCK;
        }
    }

    /** 不识别测试方块。 */
    private static final class NonRecognizingAdapter extends RecognizingAdapter {
        @Override
        public boolean isCropBlock(Block block, TileEntity tileEntity) {
            return false;
        }
    }

    /** 固定三态 adapter。 */
    private static final class FixedGrowthAdapter extends RecognizingAdapter {
        private final CropGrowthState state;

        private FixedGrowthAdapter(CropGrowthState state) {
            this.state = state;
        }

        @Override
        public CropGrowthState growthState(World world, int x, int y, int z, Block block, int metadata,
                TileEntity tileEntity) {
            return state;
        }
    }

    /** 模拟可选兼容调用异常。 */
    private static final class ThrowingGrowthAdapter extends RecognizingAdapter {
        @Override
        public CropGrowthState growthState(World world, int x, int y, int z, Block block, int metadata,
                TileEntity tileEntity) {
            throw new IllegalStateException("synthetic optional compat failure");
        }
    }
}
