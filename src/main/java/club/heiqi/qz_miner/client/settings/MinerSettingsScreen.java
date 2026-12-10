package club.heiqi.qz_miner.client.settings;

import club.heiqi.uilib.ui.host.minecraft.MinecraftSceneScreen;
import club.heiqi.qz_miner.chain.state.ChainClientState;
import club.heiqi.qz_miner.client.ClientConnectionLifecycle;
import club.heiqi.qz_miner.client.ClientI18n;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/** 屏幕只跟随真实宿主语言与生命周期，输入、绘制和编辑均归正式 Scene 宿主。 */
public final class MinerSettingsScreen extends MinecraftSceneScreen {
    private final MinerSettingsScreens.Session session;
    private boolean knownFacts;
    private int knownRadius = -1;
    private int knownBlocks = -1;
    private String knownLanguage;
    private long knownResources = -1;
    public MinerSettingsScreen(GuiScreen parent) {
        this(MinerSettingsScreens.session(parent));
    }
    MinerSettingsScreen(MinerSettingsScreens.Session session) {
        super(session.domain, session.page);
        this.session = session;
    }
    @Override public void updateScreen() {
        super.updateScreen();
        Minecraft mc = Minecraft.getMinecraft();
        session.domain.execute(() -> {
            String language = mc.gameSettings.language;
            long resources = club.heiqi.uilib.host.client.font.MinecraftFontServices.resourceRevision();
            session.page.locale(language, resources);
            session.page.active(session.current.getAsBoolean());
            boolean facts = ClientServerConfigFacts.confirmed();
            club.heiqi.qz_miner.chain.state.ChainClientState state = club.heiqi.qz_miner.MyMod.chainStateService == null
                    ? null : club.heiqi.qz_miner.MyMod.chainStateService.getClientState();
            session.page.miningToolStatus(miningToolStatus(state));
            int radius = state == null ? -1 : state.getServerChainRadius();
            int blocks = state == null ? -1 : state.getServerChainMaxBlocks();
            if (facts != knownFacts || radius != knownRadius || blocks != knownBlocks
                    || !java.util.Objects.equals(language, knownLanguage) || resources != knownResources) {
                knownFacts = facts;
                knownRadius = radius;
                knownBlocks = blocks;
                knownLanguage = language;
                session.page.refreshServerFacts();
                knownResources = resources;
            }
        });
    }

    private static String miningToolStatus(ChainClientState state) {
        if (!ClientConnectionLifecycle.capture().isConnectionActive()) {
            return ClientI18n.tr("settings.qz_miner.tools.local");
        }
        if (state == null || !state.isMiningToolPolicySyncAccepted()) {
            return ClientI18n.tr("settings.qz_miner.tools.pending");
        }
        return ClientI18n.tr("settings.qz_miner.tools.confirmed") + " "
                + ClientI18n.tr("settings.qz_miner.choice." + state.getAcceptedMiningToolPolicy().mode().id());
    }
}
