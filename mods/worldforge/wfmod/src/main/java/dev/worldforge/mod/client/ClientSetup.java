package dev.worldforge.mod.client;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.lwjgl.glfw.GLFW;

/** Клавиши (M: карта, N: миникарта) и миникарта. Подключается только на клиенте. */
public final class ClientSetup {
    public static final KeyMapping OPEN = new KeyMapping("key.worldforge.map", GLFW.GLFW_KEY_M, "key.categories.worldforge");
    public static final KeyMapping MINI = new KeyMapping("key.worldforge.minimap", GLFW.GLFW_KEY_N, "key.categories.worldforge");
    public static final KeyMapping ADMIN_OBJECTS = new KeyMapping("key.worldforge.admin_objects", GLFW.GLFW_KEY_F7, "key.categories.worldforge");

    private ClientSetup() {}

    public static void register(IEventBus modBus) {
        ClientViews.register("wf:clock", ClientClock::update);
        PlatformWorkspaceBridge.registerInspector("worldforge", ClientSetup::inspectPoliticalSelection);
        modBus.addListener(WorldObjectVisualCatalog::registerReloadListener);
        modBus.addListener(ClientSetup::keys);
        modBus.addListener(ClientSetup::overlays);
        MinecraftForge.EVENT_BUS.register(new ClientSetup());
        MinecraftForge.EVENT_BUS.register(new ClientPerformanceTelemetry());
    }

    /**
     * Route the legacy WorldForge map hotkey into the single MAQAN workspace
     * whenever Platform is installed. Keep the old standalone map only as a
     * compatibility fallback for installations without the optional Platform mod.
     */
    private static boolean openMaqanWorkspace(Minecraft mc) {
        if (!net.minecraftforge.fml.ModList.get().isLoaded("maqan_platform")) return false;
        try {
            Class<?> type = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
            Object instance = type.getDeclaredConstructor().newInstance();
            if (instance instanceof net.minecraft.client.gui.screens.Screen screen) {
                mc.setScreen(screen);
                return true;
            }
        } catch (ReflectiveOperationException | LinkageError error) {
            dev.worldforge.mod.WorldForgeMod.LOGGER.error("Unable to open MAQAN global workspace", error);
        }
        return false;
    }

    /** Detailed political-map inspector backed by the authoritative synchronized TitleData snapshot. */
    private static java.util.List<String[]> inspectPoliticalSelection(String entityId) {
        java.util.List<String[]> fields = new java.util.ArrayList<>();
        if (entityId == null || !entityId.startsWith("province:") || ClientState.state == null
                || ClientState.state.titles == null) return fields;
        try {
            int id = Integer.parseInt(entityId.substring("province:".length()));
            dev.worldforge.mod.TitleData data = ClientState.state.titles;
            dev.worldforge.mod.TitleData.Title title = data.get(id);
            if (title == null) return fields;
            String tier = title.tier >= 0 && title.tier < data.tiers.size()
                    ? data.tiers.get(title.tier).name : "Unknown";
            dev.worldforge.mod.TitleData.Title parent = title.parent > 0 ? data.get(title.parent) : null;
            dev.worldforge.mod.TitleData.Realm realm = data.realmOf(title);
            fields.add(new String[]{"POLITICAL MAP", "Rank", tier});
            fields.add(new String[]{"POLITICAL MAP", "Title ID", Integer.toString(title.id)});
            fields.add(new String[]{"POLITICAL MAP", "Area", title.areaBlocks + " blocks²"});
            fields.add(new String[]{"POLITICAL MAP", "Neighbors", Integer.toString(title.neighbors.length)});
            fields.add(new String[]{"POLITICAL MAP", "Subtitles", Integer.toString(title.children.length)});
            fields.add(new String[]{"POLITICAL MAP", "Capital coordinates", title.capX + ", " + title.capZ});
            if (parent != null) fields.add(new String[]{"HIERARCHY", "Parent title", parent.name});
            if (realm != null) {
                fields.add(new String[]{"SOVEREIGNTY", "Realm", realm.name});
                if (realm.ruler != null && !realm.ruler.isBlank())
                    fields.add(new String[]{"SOVEREIGNTY", "Ruler", realm.ruler});
                if (realm.overlordId != null && !realm.overlordId.isBlank())
                    fields.add(new String[]{"SOVEREIGNTY", "Overlord ID", realm.overlordId});
            }
        } catch (RuntimeException ignored) {
            // A stale map selection must not break the global workspace render.
        }
        return fields;
    }

    private static void keys(RegisterKeyMappingsEvent e) {
        e.register(OPEN);
        e.register(MINI);
        e.register(ADMIN_OBJECTS);
    }

    private static void overlays(RegisterGuiOverlaysEvent e) {
        e.registerAboveAll("minimap", new MiniMap());
    }

    @SubscribeEvent
    public void onTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        while (OPEN.consumeClick()) {
            if (mc.player == null || mc.screen != null) continue;
            if (openMaqanWorkspace(mc)) continue;
            if (ClientState.state == null) {
                mc.player.displayClientMessage(Component.literal("На этой планете нет политической карты"), true);
            } else {
                mc.setScreen(new MapScreen());
            }
        }
        while (MINI.consumeClick()) {
            ClientState.minimap = !ClientState.minimap;
            if (mc.player != null) mc.player.displayClientMessage(Component.literal(ClientState.minimap ? "Миникарта включена" : "Миникарта выключена"), true);
        }
        while (ADMIN_OBJECTS.consumeClick()) {
            if (mc.player == null || mc.screen != null || !mc.player.hasPermissions(2)) continue;
            WorldObjectAdminScreen.open();
        }
    }
}
