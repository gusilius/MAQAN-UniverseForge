package dev.worldforge.people.mc;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraftforge.event.entity.living.LivingDamageEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Converts an actually applied server-side damage event into a synchronized MAQAN
 * combat presentation signal. It does not change damage, targets, cooldowns or AI.
 */
public final class NpcCombatAnimationEvents {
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
