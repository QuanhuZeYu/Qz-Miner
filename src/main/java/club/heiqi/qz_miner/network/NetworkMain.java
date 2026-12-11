package club.heiqi.qz_miner.network;

import cpw.mods.fml.relauncher.Side;

/**
 * 网络通信主类。
 *
 * 管理所有网络包的注册和发送。
 */
public final class NetworkMain {

    private static final int DISCRIMINATOR_KEY_STATE = 0;
    private static final int DISCRIMINATOR_CHAIN_MODE_SWITCH = 1;
    private static final int DISCRIMINATOR_CHAIN_SUB_MODE_SWITCH = 2;
    private static final int DISCRIMINATOR_CHAIN_CONFIG_REQUEST = 3;
    // 4、9 随旧对象组协议退役，不注册旁路写入口。
    private static final int DISCRIMINATOR_LOOTGAMES_PREVIEW_REQUEST = 5;
    private static final int DISCRIMINATOR_LOOTGAMES_PREVIEW_RESPONSE = 6;
    private static final int DISCRIMINATOR_CHAIN_PHASE_SNAPSHOT = 7;
    private static final int DISCRIMINATOR_CHAIN_CONFIG_SYNC = 8;
    private static final int DISCRIMINATOR_AUTO_TOOL_ROUND_START = 10;
    private static final int DISCRIMINATOR_AUTO_TOOL_INTENT = 11;
    private static final int DISCRIMINATOR_AUTO_TOOL_ROUND_RESULT = 12;
    private static final int DISCRIMINATOR_AUTO_TOOL_ACTION_RESULT = 13;
    private static final int DISCRIMINATOR_AUTO_TOOL_ROUND_PHASE = 14;
    private static final int DISCRIMINATOR_CUBOID_SELECTION_REQUEST = 15;
    private static final int DISCRIMINATOR_CUBOID_SELECTION_SYNC = 16;
    private static final int DISCRIMINATOR_TARGET_RULES_REQUEST = 17;
    private static final int DISCRIMINATOR_TARGET_RULES_SYNC = 18;
    private static final int DISCRIMINATOR_TARGET_POLICY_ROUND_BINDING = 19;
    private static final int DISCRIMINATOR_TARGET_POLICY_RESYNC = 20;

    /**
     * SimpleNetworkWrapper 实例，用于发送和接收网络包。
     */
    public final BusinessNetworkWrapper network = new BusinessNetworkWrapper();

    /**
     * 注册所有网络包。
     */
    public void register() {
        BusinessNetworkGate.register();
        network.registerMessage(
                PacketKeyState.KeyStatePacketHandler.class,
                PacketKeyState.class,
                DISCRIMINATOR_KEY_STATE,
                Side.SERVER);
        network.registerMessage(
                PacketChainModeSwitch.Handler.class,
                PacketChainModeSwitch.class,
                DISCRIMINATOR_CHAIN_MODE_SWITCH,
                Side.SERVER);
        network.registerMessage(
                PacketChainSubModeSwitch.Handler.class,
                PacketChainSubModeSwitch.class,
                DISCRIMINATOR_CHAIN_SUB_MODE_SWITCH,
                Side.SERVER);
        network.registerMessage(
                PacketChainConfigRequest.Handler.class,
                PacketChainConfigRequest.class,
                DISCRIMINATOR_CHAIN_CONFIG_REQUEST,
                Side.SERVER);
        network.registerMessage(
                PacketLootGamesMinesweeperPreviewRequest.Handler.class,
                PacketLootGamesMinesweeperPreviewRequest.class,
                DISCRIMINATOR_LOOTGAMES_PREVIEW_REQUEST,
                Side.SERVER);
        network.registerMessage(
                PacketLootGamesMinesweeperPreviewResponse.Handler.class,
                PacketLootGamesMinesweeperPreviewResponse.class,
                DISCRIMINATOR_LOOTGAMES_PREVIEW_RESPONSE,
                Side.CLIENT);
        // 服务端阶段投影桥下发客户端阶段快照。
        network.registerMessage(
                PacketChainPhaseSnapshot.Handler.class,
                PacketChainPhaseSnapshot.class,
                DISCRIMINATOR_CHAIN_PHASE_SNAPSHOT,
                Side.CLIENT);
        // 服务端配置投影桥同步已接受配置与匹配数。
        network.registerMessage(
                PacketChainConfigSync.Handler.class,
                PacketChainConfigSync.class,
                DISCRIMINATOR_CHAIN_CONFIG_SYNC,
                Side.CLIENT);
        network.registerMessage(
                PacketAutoToolSwapRoundStart.Handler.class,
                PacketAutoToolSwapRoundStart.class,
                DISCRIMINATOR_AUTO_TOOL_ROUND_START,
                Side.SERVER);
        network.registerMessage(
                PacketAutoToolSwapIntent.Handler.class,
                PacketAutoToolSwapIntent.class,
                DISCRIMINATOR_AUTO_TOOL_INTENT,
                Side.SERVER);
        network.registerMessage(
                PacketAutoToolSwapRoundResult.Handler.class,
                PacketAutoToolSwapRoundResult.class,
                DISCRIMINATOR_AUTO_TOOL_ROUND_RESULT,
                Side.CLIENT);
        network.registerMessage(
                PacketAutoToolSwapActionResult.Handler.class,
                PacketAutoToolSwapActionResult.class,
                DISCRIMINATOR_AUTO_TOOL_ACTION_RESULT,
                Side.CLIENT);
        network.registerMessage(
                PacketAutoToolSwapRoundPhase.Handler.class,
                PacketAutoToolSwapRoundPhase.class,
                DISCRIMINATOR_AUTO_TOOL_ROUND_PHASE,
                Side.CLIENT);
        network.registerMessage(
                PacketCuboidSelectionRequest.Handler.class,
                PacketCuboidSelectionRequest.class,
                DISCRIMINATOR_CUBOID_SELECTION_REQUEST,
                Side.SERVER);
        network.registerMessage(
                PacketCuboidSelectionSync.Handler.class,
                PacketCuboidSelectionSync.class,
                DISCRIMINATOR_CUBOID_SELECTION_SYNC,
                Side.CLIENT);
        network.registerMessage(PacketTargetRulesRequest.Handler.class, PacketTargetRulesRequest.class,
                DISCRIMINATOR_TARGET_RULES_REQUEST, Side.SERVER);
        network.registerMessage(PacketTargetRulesSync.Handler.class, PacketTargetRulesSync.class,
                DISCRIMINATOR_TARGET_RULES_SYNC, Side.CLIENT);
        network.registerMessage(PacketTargetPolicyRoundBinding.Handler.class, PacketTargetPolicyRoundBinding.class,
                DISCRIMINATOR_TARGET_POLICY_ROUND_BINDING, Side.CLIENT);
        network.registerMessage(PacketTargetPolicyResyncRequest.Handler.class, PacketTargetPolicyResyncRequest.class,
                DISCRIMINATOR_TARGET_POLICY_RESYNC, Side.SERVER);
    }
}
