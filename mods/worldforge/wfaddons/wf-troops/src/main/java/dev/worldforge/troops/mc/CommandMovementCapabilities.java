package dev.worldforge.troops.mc;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;

/**
 * Shared navigation setup for every ground-based entity temporarily controlled by RTS.
 *
 * Keep the entity's own navigation implementation and MoveControl: vanilla and modded
 * mobs retain species-specific jumping, ladder handling, collision and water movement.
 * Aquatic/flying navigation implementations are deliberately left untouched.
 */
final class CommandMovementCapabilities {
    private static final String CONFIGURED = "wf_troops_command_navigation_configured";

    private CommandMovementCapabilities() {}

    static TraversalProfile profile(Mob mob) {
        return TraversalProfile.forMob(mob);
    }

    static void prepare(Mob mob) {
        if (mob == null || mob.getPersistentData().getBoolean(CONFIGURED)) return;
        PathNavigation navigation = mob.getNavigation();
        if (navigation instanceof GroundPathNavigation ground) {
            // Ground navigation already owns obstacle stepping/jumping and ladder nodes.
            // Enable door traversal and floating so shallow water does not permanently
            // strand otherwise walk-capable units during a commanded route.
            ground.setCanOpenDoors(true);
            ground.setCanPassDoors(true);
            ground.setCanFloat(true);
        }
        mob.getPersistentData().putBoolean(CONFIGURED, true);
    }
}
