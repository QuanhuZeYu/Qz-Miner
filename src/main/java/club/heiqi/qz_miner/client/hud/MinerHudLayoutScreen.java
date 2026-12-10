package club.heiqi.qz_miner.client.hud;

import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

import club.heiqi.qz_miner.client.ClientConnectionLifecycle;
import club.heiqi.qz_miner.client.ClientI18n;
import club.heiqi.qz_miner.client.settings.MinerSettingsSave;
import club.heiqi.qz_miner.client.settings.MinerSettingsScreens;
import club.heiqi.qz_miner.config.ConfigBootstrap;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.host.minecraft.MinecraftHudEditorScreen;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/** Minecraft 只提供生命周期；布局业务直接组合正式 final 编辑宿主。 */
public final class MinerHudLayoutScreen {
    private MinerHudLayoutScreen() { }
    public static MinecraftHudEditorScreen create(GuiScreen parent) {
        return create(parent, ConfigBootstrap.document(), null, () -> MinerSettingsScreens.open(parent));
    }

    /** 主设置工作区提供预览基线；应用只回传已验证的 HUD 更新，不进入文件事务。 */
    public static MinecraftHudEditorScreen create(GuiScreen parent, ConfigDocument baseline,
            Consumer<Map<ConfigKey<?>, Object>> apply, Runnable back) {
        Objects.requireNonNull(baseline, "baseline");
        Objects.requireNonNull(back, "back");
        ReactiveDomain domain = new ReactiveDomain(MinerSettingsScreens.CLIENT);
        MinecraftHudEditorScreen[] created = new MinecraftHudEditorScreen[1];
        ClientConnectionLifecycle.Token token = ClientConnectionLifecycle.capture();
        domain.execute(() -> {
            Minecraft mc = Minecraft.getMinecraft();
            MinerSettingsSave saver = apply == null ? new MinerSettingsSave(MinerSettingsScreens.IO,
                    task -> MinerSettingsScreens.CLIENT.execute(() -> domain.execute(task)),
                    () -> ClientConnectionLifecycle.capture() == token) : null;
            MinerHudModel model = new MinerHudModel(domain, ClientI18n::tr);
            sample(model);
            MinerHudLayoutPage page = new MinerHudLayoutPage(domain, baseline, saver,
                    () -> ClientConnectionLifecycle.capture() == token, ClientI18n::tr,
                    apply, back, model);
            page.locale(mc.gameSettings.language, club.heiqi.uilib.host.client.font.MinecraftFontServices.resourceRevision());
            created[0] = new MinecraftHudEditorScreen(domain, context -> {
                context.own(new HudTicker(domain, model, token, page));
                page.build(context);
            });
        });
        return created[0];
    }

    private static void sample(MinerHudModel model) {
        Minecraft mc = Minecraft.getMinecraft();
        model.context(club.heiqi.qz_miner.MyMod.chainStateService == null ? null
                : club.heiqi.qz_miner.MyMod.chainStateService.getClientState(),
                club.heiqi.qz_miner.client.settings.ClientServerConfigFacts.confirmed(), mc.gameSettings.language,
                club.heiqi.uilib.host.client.font.MinecraftFontServices.resourceRevision());
        club.heiqi.qz_miner.chain.client.projection.ChainPreviewPresentationProjection projection =
                club.heiqi.qz_miner.chain.client.projection.ChainPreviewPresentationProjection.installed();
        model.header(projection == null ? null : projection.currentHeader());
    }

    /** 页面关闭时解除动态业务事实订阅；不注册输入监听。 */
    public static final class HudTicker implements AutoCloseable {
        private final ReactiveDomain domain;
        private boolean closed;
        private final MinerHudModel model;
        private final ClientConnectionLifecycle.Token token;
        private final MinerHudLayoutPage page;
        private HudTicker(ReactiveDomain domain, MinerHudModel model, ClientConnectionLifecycle.Token token, MinerHudLayoutPage page) {
            this.domain = domain;
            this.model = model;
            this.token = token;
            this.page = page;
            FMLCommonHandler.instance().bus().register(this);
        }
        @SubscribeEvent public void tick(TickEvent.ClientTickEvent event) {
            if (closed || event.phase != TickEvent.Phase.END) {
                return;
            }
            Minecraft mc = Minecraft.getMinecraft();
            domain.execute(() -> {
                if (closed) {
                    return;
                }
                boolean current = ClientConnectionLifecycle.capture() == token;
                page.active(current);
                page.locale(mc.gameSettings.language, club.heiqi.uilib.host.client.font.MinecraftFontServices.resourceRevision());
                if (current) {
                    sample(model);
                }
            });
        }
        @Override public void close() {
            if (closed) {
                return;
            }
            closed = true;
            FMLCommonHandler.instance().bus().unregister(this);
        }
    }
}
