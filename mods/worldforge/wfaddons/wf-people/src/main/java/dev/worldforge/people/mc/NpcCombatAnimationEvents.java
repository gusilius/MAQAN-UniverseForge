package dev.worldforge.people.mc;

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
                || !(event.getSource().getEntity() instanceof WFNpc attacker)
                || event.getAmount() <= 0.0F) return;
        attacker.recordConfirmedHit();
    }
}
