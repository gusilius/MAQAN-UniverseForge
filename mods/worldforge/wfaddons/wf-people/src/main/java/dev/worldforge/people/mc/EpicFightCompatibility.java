package dev.worldforge.people.mc;

import net.minecraft.world.entity.Mob;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;

/** Soft Epic Fight bridge. Uses Epic Fight's public capability accessor without linking it at compile time. */
public final class EpicFightCompatibility {
    public enum State { NOT_INSTALLED, PATCHED, NOT_PATCHED, API_UNAVAILABLE }
    private static final System.Logger LOGGER = System.getLogger(EpicFightCompatibility.class.getName());
    private EpicFightCompatibility() {}

    public static State state(Mob mob) {
        if (!ModList.get().isLoaded("epicfight")) return State.NOT_INSTALLED;
        if (mob == null) return State.API_UNAVAILABLE;
        try {
            Class<?> api = Class.forName("yesman.epicfight.world.capabilities.EpicFightCapabilities");
            Class<?> patch = Class.forName("yesman.epicfight.world.capabilities.entitypatch.EntityPatch");
            Method getter = api.getMethod("getEntityPatch", net.minecraft.world.entity.Entity.class, Class.class);
            Object result = getter.invoke(null, mob, patch);
            return result == null ? State.NOT_PATCHED : State.PATCHED;
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight capability API not available: {0}", failure.toString());
            return State.API_UNAVAILABLE;
        }
    }

    public static boolean isPatched(Mob mob) { return state(mob) == State.PATCHED; }
}
