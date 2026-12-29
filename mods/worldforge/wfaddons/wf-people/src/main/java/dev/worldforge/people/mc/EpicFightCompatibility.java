package dev.worldforge.people.mc;

import net.minecraft.world.entity.Mob;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.util.Set;

/** Soft Epic Fight bridge. Never links the optional mod from wf-people's class signature. */
public final class EpicFightCompatibility {
    public enum State { NOT_INSTALLED, PATCHED, NOT_PATCHED, API_UNAVAILABLE }
    public enum PatchKind { NONE, GLOBAL_STUN_ONLY, HUMANOID_COMBAT, MOB_COMBAT, OTHER }

    public record Diagnostic(State state, PatchKind kind, String implementation) {
        public Diagnostic {
            implementation = implementation == null ? "" : implementation;
        }
        public boolean hasAnimatedHumanoidCombat() { return kind == PatchKind.HUMANOID_COMBAT; }
        public boolean hasAnyMobCombatPatch() {
            return kind == PatchKind.HUMANOID_COMBAT || kind == PatchKind.MOB_COMBAT;
        }
    }

    private static final String API = "yesman.epicfight.world.capabilities.EpicFightCapabilities";
    private static final String ENTITY_PATCH = "yesman.epicfight.world.capabilities.entitypatch.EntityPatch";
    private static final String HUMANOID_PATCH = "yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch";
    private static final String MOB_PATCH = "yesman.epicfight.world.capabilities.entitypatch.MobPatch";
    private static final String GLOBAL_PATCH = "yesman.epicfight.world.capabilities.entitypatch.GlobalMobPatch";
    private static final System.Logger LOGGER = System.getLogger(EpicFightCompatibility.class.getName());

    private EpicFightCompatibility() {}

    public static State state(Mob mob) { return inspect(mob).state(); }

    public static Diagnostic inspect(Mob mob) {
        if (!ModList.get().isLoaded("epicfight"))
            return new Diagnostic(State.NOT_INSTALLED, PatchKind.NONE, "");
        if (mob == null)
            return new Diagnostic(State.API_UNAVAILABLE, PatchKind.NONE, "");
        try {
            ClassLoader loader = EpicFightCompatibility.class.getClassLoader();
            Class<?> api = Class.forName(API, false, loader);
            Class<?> patchType = Class.forName(ENTITY_PATCH, false, loader);
            Method getter = api.getMethod("getEntityPatch", net.minecraft.world.entity.Entity.class, Class.class);
            Object patch = getter.invoke(null, mob, patchType);
            if (patch == null)
                return new Diagnostic(State.NOT_PATCHED, PatchKind.NONE, "");
            Class<?> humanoid = Class.forName(HUMANOID_PATCH, false, loader);
            Class<?> mobPatch = Class.forName(MOB_PATCH, false, loader);
            Class<?> global = Class.forName(GLOBAL_PATCH, false, loader);
            PatchKind kind = humanoid.isInstance(patch) ? PatchKind.HUMANOID_COMBAT
                    : mobPatch.isInstance(patch) ? PatchKind.MOB_COMBAT
                    : global.isInstance(patch) ? PatchKind.GLOBAL_STUN_ONLY
                    : PatchKind.OTHER;
            return new Diagnostic(State.PATCHED, kind, patch.getClass().getName());
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight capability API not available: {0}", failure.toString());
            return new Diagnostic(State.API_UNAVAILABLE, PatchKind.NONE, "");
        }
    }

    /** True only when Epic Fight attached its humanoid animation/combat patch, not GlobalMobPatch. */
    public static boolean hasAnimatedHumanoidCombat(Mob mob) {
        return inspect(mob).hasAnimatedHumanoidCombat();
    }

    /**
     * Play an Epic Fight registered animation on an already humanoid-patched mob.
     * This is deliberately not a fallback animation system: non-humanoid/global-stun
     * patches return false, leaving their source mod and MAQAN combat behavior intact.
     * Must be called on the logical server for server-authoritative NPC combat.
     */
    public static boolean playHumanoidAnimation(Mob mob, String animationId) {
        if (mob == null || mob.level().isClientSide() || !validAnimationId(animationId)
                || !ModList.get().isLoaded("epicfight")) return false;
        try {
            ClassLoader loader = EpicFightCompatibility.class.getClassLoader();
            Class<?> api = Class.forName(API, false, loader);
            Class<?> humanoidPatch = Class.forName(HUMANOID_PATCH, false, loader);
            Class<?> assetAccessor = Class.forName("yesman.epicfight.api.asset.AssetAccessor", false, loader);
            Class<?> animationManager = Class.forName("yesman.epicfight.api.animation.AnimationManager", false, loader);
            Object patch = api.getMethod("getEntityPatch", net.minecraft.world.entity.Entity.class, Class.class)
                    .invoke(null, mob, humanoidPatch);
            if (patch == null) return false;
            Object animation = animationManager.getMethod("byKey", String.class).invoke(null, animationId);
            if (animation == null) return false;
            try {
                if (Boolean.TRUE.equals(assetAccessor.getMethod("isEmpty").invoke(animation))) return false;
            } catch (NoSuchMethodException ignored) {
                // Older compatible builds may not expose AssetAccessor.isEmpty().
            }
            patch.getClass().getMethod("playAnimationSynchronized", assetAccessor, float.class).invoke(patch, animation, 0.0F);
            return true;
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Could not play Epic Fight animation {0}: {1}",
                    animationId, failure.toString());
            return false;
        }
    }

    /** Explicit name for server-authoritative defensive animation callers. */
    public static boolean playHumanoidAnimationSynchronized(Mob mob, String animationId) {
        return playHumanoidAnimation(mob, animationId);
    }

    static boolean validAnimationId(String animationId) {
        if (animationId == null || animationId.length() > 128
                || !animationId.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return false;
        int separator = animationId.indexOf(':');
        String path = animationId.substring(separator + 1);
        // Reject dot segments so an optional animation adapter cannot escape its asset path.
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return false;
        }
        return true;
    }

    public static boolean isPatched(Mob mob) { return state(mob) == State.PATCHED; }

    /** Package-visible pure classifier used by regression tests and diagnostics. */
    static PatchKind classifyHierarchy(Set<String> classNames) {
        if (classNames == null || classNames.isEmpty()) return PatchKind.NONE;
        if (classNames.contains(HUMANOID_PATCH)) return PatchKind.HUMANOID_COMBAT;
        if (classNames.contains(MOB_PATCH)) return PatchKind.MOB_COMBAT;
        if (classNames.contains(GLOBAL_PATCH)) return PatchKind.GLOBAL_STUN_ONLY;
        return PatchKind.OTHER;
    }
}
