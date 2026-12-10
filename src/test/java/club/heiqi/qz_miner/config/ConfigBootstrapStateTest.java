package club.heiqi.qz_miner.config;

import org.junit.Test;

/** 初始化前不能读取已提交快照。 */
public class ConfigBootstrapStateTest {

    @Test(expected = IllegalStateException.class)
    public void currentSnapshotGetterFailsFastBeforeBootstrap() {
        ConfigTestSupport.reset();
        ConfigBootstrap.currentValidatedSnapshot();
    }
}
