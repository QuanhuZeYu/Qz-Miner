package club.heiqi.qz_miner.config;

import java.util.List;
import java.util.Map;

import club.heiqi.uilib.ui.config.ConfigDocument;

/** 仅供纯 JVM 测试构造不可变提交快照。 */
public final class CommittedSnapshotTestFactory {

    private CommittedSnapshotTestFactory() {
    }

    public static CommittedSnapshot create(long epoch, List<Map<String, Object>> rules) {
        ConfigDocument document = ConfigDocument.defaults(QzMinerConfigSchema.SCHEMA).withAll(
                ConfigTestSupport.changes("player.objectRules", rules));
        return new CommittedSnapshot(epoch, ConfigSemanticValidator.requireValid(document));
    }
}
