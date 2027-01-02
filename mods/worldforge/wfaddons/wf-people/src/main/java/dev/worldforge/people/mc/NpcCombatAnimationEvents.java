package dev.worldforge.people.mc;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Converts an actually applied server-side damage event into a synchronized MAQAN
 * combat presentation signal. It does not change damage, targets, cooldowns or AI.
 */
public final class NpcCombatAnimationEvents {
    /**
     * A real incoming hit cancels a queued combo continuation on the victim.
     * Epic Fight owns the current animation until its normal state transition.
     */
    @SubscribeEvent
    public void onLivingHurt(LivingHurtEvent event) {
        if (event == null || event.getAmount() <= 0.0F
                || event.getEntity().level().isClientSide
                || !(event.getEntity() instanceof WFNpc victim)
                || !TacticalAbilityPolicy.shouldInterruptCombo(event.getAmount())) return;
        EpicFightIntegration.interruptMaqanCombat(victim);
    }

    @SubscribeEvent
    public void onLivingDamage(LivingDamageEvent event) {
        if (event == null || event.getEntity().level().isClientSide
                || event.getAmount() <= 0.0F) return;

        // DamageSource#getEntity normally resolves the responsible shooter. Keep a
        // direct-projectile owner fallback for custom projectile implementations.
        Entity responsible = event.getSource().getEntity();
        if (!(responsible instanceof WFNpc)) {
            Entity direct = event.getSource().getDirectEntity();
            if (direct instanceof Projectile projectile) responsible = projectile.getOwner();
        }
        if (!(responsible instanceof WFNpc attacker) || attacker == event.getEntity()) return;
        attacker.recordConfirmedHit();
    }
}
