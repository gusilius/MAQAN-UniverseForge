package dev.worldforge.people.mc.epicfight;

import dev.worldforge.people.mc.WFNpc;
import dev.worldforge.people.mc.WeaponCombatProfile;
import yesman.epicfight.api.animation.Animator;
import yesman.epicfight.world.entity.ai.goal.CombatBehaviors;
import yesman.epicfight.api.animation.types.EntityState;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShieldItem;
import net.minecraftforge.registries.ForgeRegistries;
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
    private CombatBehaviors<HumanoidMobPatch<?>> maqanCombatBehaviors;
    private ItemStack weaponSnapshot = ItemStack.EMPTY;
    private ItemStack offhandSnapshot = ItemStack.EMPTY;
    private WeaponCombatProfile weaponProfile = WeaponCombatProfile.unarmed();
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

    /** Resolved from both hands; exposed for diagnostics and optional combat adapters. */
    public WeaponCombatProfile weaponProfile() { return weaponProfile; }

    public boolean isMaqanCombatActive() {
        // INACTION means no animation is currently playing. A non-inaction state
        // or an unfinished behavior series belongs to Epic Fight, not vanilla melee.
        return !getEntityState().inaction()
                || (maqanCombatBehaviors != null && maqanCombatBehaviors.hasActivatedMove());
    }

    /**
     * Executes one Epic Fight behavior step for the existing MAQAN melee goal.
     * The goal still owns navigation; this method owns only the attack animation/action.
     */
    public boolean tickMaqanCombat() {
        if (getOriginal().getTarget() == null || !getOriginal().getTarget().isAlive()) return false;
        ItemStack held = getOriginal().getMainHandItem();
        ItemStack offhand = getOriginal().getOffhandItem();
        if (maqanCombatBehaviors == null
                || !ItemStack.isSameItemSameTags(weaponSnapshot, held)
                || !ItemStack.isSameItemSameTags(offhandSnapshot, offhand)) {
            CombatBehaviors.Builder<HumanoidMobPatch<?>> builder = getHoldingItemWeaponMotionBuilder();
            if (builder == null) return false;
            maqanCombatBehaviors = builder.build(this);
            weaponSnapshot = held.copy();
            offhandSnapshot = offhand.copy();
            var mainId = ForgeRegistries.ITEMS.getKey(held.getItem());
            var offhandId = ForgeRegistries.ITEMS.getKey(offhand.getItem());
            weaponProfile = WeaponCombatProfile.resolve(
                    mainId == null ? "" : mainId.toString(),
                    offhandId == null ? "" : offhandId.toString(),
                    offhand.getItem() instanceof ShieldItem);
        }

        EntityState state = getEntityState();
        if (!state.inaction()) {
            // Advance cooldowns while an animation is running. Epic Fight owns the
            // hit timing; vanilla must not apply a second direct melee hit.
            maqanCombatBehaviors.tick();
            if (maqanCombatBehaviors.hasActivatedMove() && state.canBasicAttack()) {
                CombatBehaviors.Behavior<HumanoidMobPatch<?>> next = maqanCombatBehaviors.tryProceed();
                if (next != null) {
                    if (getOriginal() instanceof WFNpc npc) npc.recordAttackStarted();
                    next.execute(this);
                }
            }
            return true;
        }

        // No animation is playing. Continue an unfinished combo first; otherwise
        // select a new weapon-derived behavior series. The old code had this branch
        // reversed and only selected a series while an animation was already active.
        CombatBehaviors.Behavior<HumanoidMobPatch<?>> next = maqanCombatBehaviors.hasActivatedMove()
                ? maqanCombatBehaviors.tryProceed()
                : maqanCombatBehaviors.selectRandomBehaviorSeries();
        if (next == null) return false;
        if (getOriginal() instanceof WFNpc npc) npc.recordAttackStarted();
        next.execute(this);
        return true;
    }

    /**
     * Damage cancels the queued continuation. The current Epic Fight animation is
     * allowed to finish naturally; vanilla never overlaps it with a replacement hit.
     */
    public void interruptMaqanCombo() {
        maqanCombatBehaviors = null;
    }

    @Override
    protected void initAI() {
        // Deliberately preserve WFNpc's existing command-aware GoalSelector.
        // The MAQAN Epic Fight attack executor runs alongside its movement goal.
    }
}
