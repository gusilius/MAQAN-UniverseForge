package dev.maqan.platform.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.maqan.platform.MaqanPlatform;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.gui.screens.Screen;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.fml.ModList;
import net.minecraft.client.Minecraft;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.lwjgl.glfw.GLFW;

@Mod.EventBusSubscriber(modid = MaqanPlatform.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class PlatformClient {
    private static final KeyMapping OPEN = new KeyMapping(
            "key.maqan_platform.open", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F10, "key.categories.maqan");
    private PlatformClient() { }

    @SubscribeEvent
    public static void registerKeys(RegisterKeyMappingsEvent event) { event.register(OPEN); }

    @SubscribeEvent
    public static void registerResourceReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener((net.minecraft.server.packs.resources.ResourceManagerReloadListener)
                ThemeManager::onResourceManagerReload);
    }

    @Mod.EventBusSubscriber(modid = MaqanPlatform.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
    public static final class Ticks {
        private static boolean legacyPackPreferenceCleaned;
        private Ticks() { }

        /**
         * One-time migration of the obsolete external Warcraft faction archive.
         * All MAQAN UI assets are now bundled in the mod JAR; remove the stale
         * options.txt entry so Minecraft no longer reports the missing ZIP.
         */
        private static void removeObsoleteFactionPackPreference(Minecraft minecraft) {
            if (legacyPackPreferenceCleaned) return;
            legacyPackPreferenceCleaned = true;
            if (minecraft.options.resourcePacks.remove("file/MAQAN-Warcraft-Faction-Interfaces.zip")) {
                minecraft.options.save();
            }
        }
        /**
         * Intercept legacy WorldForge screens before Minecraft installs them.
         * Their existing rendering, input and domain actions are hosted by the
         * corresponding MAQAN workspace instead of replacing the global shell.
         */
        @SubscribeEvent
        public static void routeWorldForgeScreens(ScreenEvent.Opening event) {
            Screen next = event.getScreen();
            if (next == null || next instanceof PlatformShellScreen) return;
            // WorldForge screens (including world-creation and editor screens) must
            // never summon the MAQAN workspace by themselves. A provider may only
            // mount into a shell the player explicitly opened already. RTS creates
            // its dedicated shell through CommandMode.openUnified().
            Minecraft mc = Minecraft.getInstance();
            if (!(mc.screen instanceof PlatformShellScreen shell)) return;
            String className = next.getClass().getName();
            if (!className.startsWith("dev.worldforge.")) return;
            String packageRoot = className.substring("dev.worldforge.".length()).split("\\.")[0];
            String providerModId = packageRoot.equals("mod") ? "worldforge" : "wf_" + packageRoot;
            if (!ModList.get().isLoaded(providerModId) && !providerModId.equals("worldforge")) return;
            if (shell.attachProviderView(providerModId, next)) event.setCanceled(true);
        }

        @SubscribeEvent
        public static void clientTick(TickEvent.ClientTickEvent event) {
            if (event.phase != TickEvent.Phase.END) return;
            ProviderInspectorBootstrap.ensureRegistered();
            Minecraft mc = Minecraft.getInstance();
            removeObsoleteFactionPackPreference(mc);
            while (OPEN.consumeClick()) {
                if (mc.screen instanceof PlatformShellScreen) mc.setScreen(null);
                else mc.setScreen(new PlatformShellScreen());
            }
        }
    }
}
