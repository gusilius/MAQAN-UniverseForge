package dev.worldforge.troops.mc;

import net.minecraft.world.entity.Mob;
import dev.worldforge.troops.TroopDefs;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Bridges the existing wf-people Epic Fight capability detector into the
 * external-mob command capability registry. It never registers or replaces a
 * third-party MobPatch and never suspends the source mod's AI.
 */
final class EpicFightExternalMobAdapter implements ExternalMobProfileAdapterRegistry.Adapter {
    private static final String COMPATIBILITY = "dev.worldforge.people.mc.EpicFightCompatibility";
    private static final System.Logger LOGGER = System.getLogger(EpicFightExternalMobAdapter.class.getName());

    @Override public String id() { return "epicfight:native_mob_patch"; }

    @Override public boolean supports(Mob mob) {
        return inspect(mob) != null;
    }

    @Override public void apply(Mob mob, TroopDefs.EntityProduct product, Map<String, Object> extensionData) {
        // Epic Fight owns its registered patch and renderer. Profile application must not replace either.
    }

    @Override public String describe(Mob mob) {
        Object diagnostic = inspect(mob);
        if (diagnostic == null) return "Epic Fight patch unavailable";
        try {
            Object kind = diagnostic.getClass().getMethod("kind").invoke(diagnostic);
            return "Epic Fight native patch: " + kind;
        } catch (ReflectiveOperationException failure) {
            return "Epic Fight patch detected";
        }
    }

    @Override public Set<String> capabilities(Mob mob) {
        Object diagnostic = inspect(mob);
        if (diagnostic == null) return Set.of();
        Set<String> result = new LinkedHashSet<>();
        result.add("epic_fight");
        if (hasAnyMobCombatPatch(diagnostic)) result.add("epic_fight_native_combat");
        try {
            Object kind = diagnostic.getClass().getMethod("kind").invoke(diagnostic);
            String value = String.valueOf(kind);
            if ("HUMANOID_COMBAT".equals(value)) result.add("epic_fight_humanoid_combat");
            if ("MOB_COMBAT".equals(value)) result.add("epic_fight_mob_combat");
            if ("GLOBAL_STUN_ONLY".equals(value)) result.add("epic_fight_global_stun");
        } catch (ReflectiveOperationException failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight patch kind unavailable: {0}", failure.toString());
        }
        return Set.copyOf(result);
    }

    @Override public boolean supportsNativeCombat(Mob mob) {
        Object diagnostic = inspect(mob);
        return diagnostic != null && hasAnyMobCombatPatch(diagnostic);
    }

    private static boolean hasAnyMobCombatPatch(Object diagnostic) {
        try {
            return Boolean.TRUE.equals(diagnostic.getClass().getMethod("hasAnyMobCombatPatch").invoke(diagnostic));
        } catch (ReflectiveOperationException failure) {
            return false;
        }
    }

    private static Object inspect(Mob mob) {
        if (mob == null || mob.level().isClientSide) return null;
        try {
            ClassLoader loader = EpicFightExternalMobAdapter.class.getClassLoader();
            Class<?> compatibility = Class.forName(COMPATIBILITY, false, loader);
            Method inspect = compatibility.getMethod("inspect", Mob.class);
            Object diagnostic = inspect.invoke(null, mob);
            if (diagnostic == null) return null;
            Object state = diagnostic.getClass().getMethod("state").invoke(diagnostic);
            return "PATCHED".equals(String.valueOf(state)) ? diagnostic : null;
        } catch (ClassNotFoundException absent) {
            return null;
        } catch (InvocationTargetException failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight compatibility inspection failed: {0}",
                    failure.getCause() == null ? failure.toString() : failure.getCause().toString());
            return null;
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight compatibility API unavailable: {0}", failure.toString());
            return null;
        }
    }
}
