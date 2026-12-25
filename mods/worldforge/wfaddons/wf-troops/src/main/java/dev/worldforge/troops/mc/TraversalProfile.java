package dev.worldforge.troops.mc;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;

/**
 * Immutable movement contract inferred from the entity's actual navigation.
 * A capability is opt-in: unsupported movement is never introduced by RTS.
 */
public record TraversalProfile(
        boolean walk,
        boolean jump,
        boolean swim,
        boolean dive,
        boolean climb,
        boolean fly,
        double maxSafeFall,
        double maxStepUp) {

    public TraversalProfile {
        if (!Double.isFinite(maxSafeFall) || maxSafeFall < 0.0D
                || !Double.isFinite(maxStepUp) || maxStepUp < 0.0D) {
            throw new IllegalArgumentException("Traversal limits must be finite and non-negative");
        }
        if (fly && !walk && !swim && !dive && !climb && !jump) {
            // Pure flight is valid; this branch intentionally documents that no
            // ground capability is implied by a flying navigation implementation.
        }
    }

    public static TraversalProfile forMob(Mob mob) {
        if (mob == null) return none();
        PathNavigation navigation = mob.getNavigation();
        String type = navigation == null ? "" : navigation.getClass().getSimpleName();
        boolean flying = type.contains("Flying");
        boolean aquatic = type.contains("WaterBound");
        boolean amphibious = type.contains("Amphibious");
        boolean ground = navigation instanceof GroundPathNavigation;

        // Native navigation remains the authority for locomotion. Ground mobs can
        // step/jump through their own MoveControl, but ladder traversal and safe
        // high falls are not assumed without a dedicated adapter.
        return new TraversalProfile(
                ground || amphibious,
                ground || amphibious,
                aquatic || amphibious,
                aquatic || amphibious,
                false,
                flying,
                ground || amphibious ? 3.0D : 0.0D,
                ground || amphibious ? 1.0D : 0.0D);
    }

    /** Vanilla player movement supports walking, jumping, swimming and climbable blocks. */
    public static TraversalProfile player() {
        return new TraversalProfile(true, true, true, true, true, false, 3.0D, 1.0D);
    }

    public static TraversalProfile none() {
        return new TraversalProfile(false, false, false, false, false, false, 0.0D, 0.0D);
    }

    public boolean supports(TraversalPlanner.Mode mode) {
        return switch (mode) {
            case WALK -> walk;
            case JUMP -> jump;
            case SWIM -> swim;
            case DIVE -> dive;
            case CLIMB -> climb;
            case FLY -> fly;
        };
    }
}
