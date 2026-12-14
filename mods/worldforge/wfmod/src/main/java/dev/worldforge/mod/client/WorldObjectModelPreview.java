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
