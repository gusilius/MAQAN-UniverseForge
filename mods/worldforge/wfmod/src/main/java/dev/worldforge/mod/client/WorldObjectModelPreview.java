package dev.worldforge.mod.client;

import net.minecraft.client.gui.GuiGraphics;

import java.lang.reflect.Method;

/**
 * Optional bridge to the wf-people GLB renderer. WorldForge core remains usable
 * without the people addon and never links its client classes at verification time.
 */
public final class WorldObjectModelPreview {
    private static final String RENDERER =
            "dev.worldforge.people.mc.client.GlbPreviewRenderer";
    private static Method renderMethod;
    private static Method profileRenderMethod;
    private static boolean lookupAttempted;

    private WorldObjectModelPreview() {}

    public static boolean render(GuiGraphics graphics, String modelProfile,
                                 int x, int y, int width, int height, float partialTick) {
        if (modelProfile == null || modelProfile.isBlank()) return false;
        Method method = renderer();
        if (method == null) return false;
        try {
            Object result = method.invoke(null, graphics, modelProfile, x, y, width, height, partialTick);
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException | LinkageError failure) {
            dev.worldforge.mod.WorldForgeMod.LOGGER.debug(
                    "Optional GLB preview unavailable for {}: {}", modelProfile, failure.toString());
            return false;
        }
    }

    public static boolean renderProfile(GuiGraphics graphics, String profile,
                                         int x, int y, int width, int height,
                                         String view, float yaw, float zoom, float partialTick) {
        if (profile == null || profile.isBlank()) return false;
        Method method = profileRenderer();
        if (method == null) return false;
        try {
            Object result = method.invoke(null, graphics, profile, x, y, width, height,
                    view, yaw, zoom, partialTick);
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException | LinkageError failure) {
            dev.worldforge.mod.WorldForgeMod.LOGGER.debug(
                    "Optional GLB profile preview unavailable for {}: {}", profile, failure.toString());
            return false;
        }
    }

    private static synchronized Method profileRenderer() {
        if (profileRenderMethod != null) return profileRenderMethod;
        try {
            Class<?> type = Class.forName(RENDERER, false, WorldObjectModelPreview.class.getClassLoader());
            profileRenderMethod = type.getMethod("renderProfile", GuiGraphics.class, String.class,
                    int.class, int.class, int.class, int.class, String.class,
                    float.class, float.class, float.class);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            profileRenderMethod = null;
        }
        return profileRenderMethod;
    }

    public static java.util.List<String> modelProfiles() {
        try {
            Class<?> catalog = Class.forName("dev.worldforge.people.mc.client.NpcModelCatalog", false,
                    WorldObjectModelPreview.class.getClassLoader());
            Object value = catalog.getMethod("decodedSnapshot").invoke(null);
            if (value instanceof java.util.Map<?, ?> map)
                return map.keySet().stream().filter(String.class::isInstance)
                        .map(String.class::cast).sorted().toList();
        } catch (ReflectiveOperationException | LinkageError ignored) { }
        return java.util.List.of();
    }

    public static boolean renderByTag(GuiGraphics graphics, String key, String value,
                                      int x, int y, int width, int height,
                                      String view, float partialTick) {
        Method method = taggedRenderer();
        if (method == null) return false;
        try {
            Object result = method.invoke(null, graphics, key, value, x, y, width, height, view, partialTick);
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException | LinkageError failure) {
            dev.worldforge.mod.WorldForgeMod.LOGGER.debug(
                    "Optional tagged GLB preview unavailable for {}={}: {}", key, value, failure.toString());
            return false;
        }
    }

    private static Method taggedRenderMethod;
    private static synchronized Method taggedRenderer() {
        if (taggedRenderMethod != null) return taggedRenderMethod;
        try {
            Class<?> type = Class.forName(RENDERER, false, WorldObjectModelPreview.class.getClassLoader());
            taggedRenderMethod = type.getMethod("renderByTag", GuiGraphics.class, String.class, String.class,
                    int.class, int.class, int.class, int.class, String.class, float.class);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            taggedRenderMethod = null;
        }
        return taggedRenderMethod;
    }

    private static synchronized Method renderer() {
        if (lookupAttempted) return renderMethod;
        lookupAttempted = true;
        try {
            Class<?> type = Class.forName(RENDERER, false, WorldObjectModelPreview.class.getClassLoader());
            renderMethod = type.getMethod("render", GuiGraphics.class, String.class,
                    int.class, int.class, int.class, int.class, float.class);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            renderMethod = null;
        }
        return renderMethod;
    }
}
