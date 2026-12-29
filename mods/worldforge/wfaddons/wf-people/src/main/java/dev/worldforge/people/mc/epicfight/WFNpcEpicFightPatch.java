package dev.worldforge.people.mc.epicfight;

import dev.worldforge.people.mc.WFNpc;
import yesman.epicfight.api.animation.Animator;
import yesman.epicfight.world.entity.ai.goal.CombatBehaviors;
import yesman.epicfight.world.capabilities.entitypatch.Factions;
import yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch;

/**
 * Optional Epic Fight humanoid capability for MAQAN's own NPC body.
 *
 * MAQAN remains the authority for target selection, movement, formations and orders.
 * In particular, do not call HumanoidMobPatch.initAI(): its default implementation
 * removes vanilla melee goals and injects Epic Fight chase goals, which would steal
 * movement authority from the existing MAQAN command goals.
 */
public final class WFNpcEpicFightPatch extends HumanoidMobPatch<WFNpc> {
    public WFNpcEpicFightPatch() {
        super(Factions.VILLAGER);
    }

    @Override
    public void updateMotion(boolean considerInaction) {
        commonMobUpdateMotion(considerInaction);
    }

    @Override
    protected void initAnimator(Animator animator) {
        commonMobAnimatorInit(animator);
    }

    public CombatBehaviors<HumanoidMobPatch<?>> createMaqanCombatBehaviors() {
        CombatBehaviors.Builder<HumanoidMobPatch<?>> builder = getHoldingItemWeaponMotionBuilder();
        return builder == null ? null : builder.build(this);
    }

    @Override
    protected void initAI() {
        // Deliberately preserve WFNpc's existing command-aware GoalSelector.
        // The MAQAN Epic Fight attack executor runs alongside its movement goal.
    }
}
