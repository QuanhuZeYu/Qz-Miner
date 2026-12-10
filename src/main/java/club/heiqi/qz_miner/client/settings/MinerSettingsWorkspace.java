package club.heiqi.qz_miner.client.settings;

import club.heiqi.qz_miner.client.ClientConnectionLifecycle;
import club.heiqi.qz_miner.config.ConfigBootstrap;

/** 跨设置与 HUD 子页只保留业务草稿和导航意图，Scene 节点随各页独立释放。 */
final class MinerSettingsWorkspace {
    final MinerSettingsDraft draft;
    final ClientConnectionLifecycle.Token connection;
    String section = "mining";
    String query = "";
    boolean modifiedOnly;
    boolean errorsOnly;
    boolean searchOpen;

    MinerSettingsWorkspace() {
        draft = new MinerSettingsDraft(ConfigBootstrap.document(), MinerSettingsScreens.access());
        connection = ClientConnectionLifecycle.capture();
    }

    boolean current() {
        return ClientConnectionLifecycle.capture() == connection && MinerSettingsScreens.access() == draft.access();
    }
}
