package club.heiqi.qz_miner.client.settings;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import club.heiqi.qz_miner.client.ClientI18n;
import club.heiqi.qz_miner.client.ClientMainThreadDispatcher;
import club.heiqi.qz_miner.client.hud.MinerHudLayoutScreen;
import club.heiqi.qz_miner.config.QzMinerConfigSchema;
import club.heiqi.uilib.ui.config.ConfigDocument;
import club.heiqi.uilib.ui.config.ConfigKey;
import club.heiqi.uilib.ui.reactive.ReactiveDomain;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiScreen;

/** 设置工作台装配；跨子页只保留纯业务工作区，后台队列只执行文件事务。 */
public final class MinerSettingsScreens {
    public static final Executor IO = new ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS,
            new ArrayBlockingQueue<Runnable>(4), task -> {
                Thread thread = new Thread(task, "qz-miner-config-io");
                thread.setDaemon(true);
                return thread;
            }, new ThreadPoolExecutor.AbortPolicy());
    public static final Executor CLIENT = task -> {
        if (!ClientMainThreadDispatcher.tryRun(task)) {
            throw new java.util.concurrent.RejectedExecutionException("客户端已关闭");
        }
    };

    private MinerSettingsScreens() {
    }

    public static void open(GuiScreen parent) {
        Minecraft.getMinecraft().displayGuiScreen(new MinerSettingsScreen(parent));
    }

    private static void open(GuiScreen parent, MinerSettingsWorkspace workspace) {
        Minecraft.getMinecraft().displayGuiScreen(new MinerSettingsScreen(session(parent, workspace)));
    }

    static Session session(GuiScreen parent) {
        return session(parent, new MinerSettingsWorkspace());
    }

    private static Session session(GuiScreen parent, MinerSettingsWorkspace workspace) {
        Minecraft mc = Minecraft.getMinecraft();
        BooleanSupplier current = workspace::current;
        ReactiveDomain domain = new ReactiveDomain(CLIENT);
        Session[] created = new Session[1];
        domain.execute(() -> {
            MinerSettingsSave save = new MinerSettingsSave(IO, task -> CLIENT.execute(() -> domain.execute(task)),
                    () -> club.heiqi.qz_miner.client.ClientConnectionLifecycle.capture() == workspace.connection, current);
            MinerSettingsPage[] pageRef = new MinerSettingsPage[1];
            MinerSettingsPage page = new MinerSettingsPage(domain, workspace.draft, save, ClientI18n::tr, key -> {
                String value = ClientServerConfigFacts.value(key);
                if (!value.isEmpty()) {
                    return ClientI18n.tr("settings.qz_miner.confirmed") + " " + value;
                }
                return ClientI18n.tr(ClientServerConfigFacts.confirmed()
                        ? "settings.qz_miner.remote.unprovided" : "settings.qz_miner.remote.pending");
            }, () -> mc.displayGuiScreen(parent), () -> open(parent),
                    () -> editHud(parent, workspace, pageRef[0]));
            pageRef[0] = page;
            page.restore(workspace);
            created[0] = new Session(domain, page, current);
        });
        return created[0];
    }

    private static void editHud(GuiScreen parent, MinerSettingsWorkspace workspace, MinerSettingsPage page) {
        Map<ConfigKey<?>, Object> hud = new LinkedHashMap<ConfigKey<?>, Object>();
        for (ConfigKey<?> key : QzMinerConfigSchema.SCHEMA.keys()) {
            if (!key.name().startsWith("client.hud")) {
                continue;
            }
            Object value = workspace.draft.value(key);
            try {
                if (key.defaultValue() instanceof Double && value instanceof String) {
                    value = Double.valueOf((String) value);
                }
                workspace.draft.baseline().withAll(java.util.Collections.singletonMap(key, value));
                hud.put(key, value);
            } catch (IllegalArgumentException failure) {
                page.hudInvalid(key.name(), failure.getMessage());
                return;
            }
        }
        ConfigDocument baseline = workspace.draft.baseline().withAll(hud);
        page.remember(workspace);
        Minecraft.getMinecraft().displayGuiScreen(MinerHudLayoutScreen.create(parent, baseline,
                updates -> {
                    for (Map.Entry<ConfigKey<?>, Object> update : updates.entrySet()) {
                        workspace.draft.set(update.getKey(), update.getValue());
                    }
                }, () -> open(parent, workspace)));
    }

    public static MinerSettingsAccess access() {
        Minecraft mc = Minecraft.getMinecraft();
        if (mc.theWorld == null && !club.heiqi.qz_miner.client.ClientConnectionLifecycle.capture().isConnectionActive()) {
            return MinerSettingsAccess.MENU;
        }
        if (!mc.isSingleplayer() || mc.getIntegratedServer() == null || mc.thePlayer == null) {
            return MinerSettingsAccess.REMOTE;
        }
        net.minecraft.entity.player.EntityPlayerMP authority = mc.getIntegratedServer().getConfigurationManager()
                .func_152612_a(mc.thePlayer.getCommandSenderName());
        boolean admin = authority != null && authority.canCommandSenderUseCommand(4, "qzminer");
        return admin ? MinerSettingsAccess.INTEGRATED_ADMIN : MinerSettingsAccess.INTEGRATED_READ_ONLY;
    }

    static final class Session {
        final ReactiveDomain domain;
        final MinerSettingsPage page;
        final BooleanSupplier current;

        Session(ReactiveDomain domain, MinerSettingsPage page, BooleanSupplier current) {
            this.domain = domain;
            this.page = page;
            this.current = current;
        }
    }
}
