package dev.worldforge.people.mc;

import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ShieldItem;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.event.entity.living.LivingHurtEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;

/**
 * Server-authoritative, deliberately narrow NPC shield response.
 * It changes real incoming damage; Epic Fight supplies only the matching visual.
 */
public final class NpcDefenseEvents {
    private static final String LAST_SHIELD_BLOCK = "wf_people_last_shield_block";
    private static final long BLOCK_COOLDOWN_TICKS = 10L;
    private static final String SHIELD_BLOCK_ANIMATION = "epicfight:biped/living/shield";

    @SubscribeEvent
    public void onLivingHurt(LivingHurtEvent event) {
        if (!(event.getEntity() instanceof WFNpc npc) || npc.level().isClientSide
                || event.getAmount() <= 0.0F || !npc.isGuarding()) return;

        DamageSource source = event.getSource();
        if (source.is(DamageTypeTags.BYPASSES_SHIELD)) return;
        Entity responsible = source.getEntity();
        if (!(responsible instanceof LivingEntity)) {
            Entity direct = source.getDirectEntity();
            if (direct instanceof Projectile projectile) responsible = projectile.getOwner();
        }
        if (!(responsible instanceof LivingEntity attacker)
                || attacker == npc || !attacker.isAlive() || attacker.level() != npc.level()) return;

        EquipmentSlot shieldSlot;
        ItemStack shield;
        if (npc.getOffhandItem().getItem() instanceof ShieldItem) {
            shieldSlot = EquipmentSlot.OFFHAND;
            shield = npc.getOffhandItem();
        } else if (npc.getMainHandItem().getItem() instanceof ShieldItem) {
            shieldSlot = EquipmentSlot.MAINHAND;
            shield = npc.getMainHandItem();
        } else {
            return;
        }

        Vec3 look = npc.getLookAngle();
        Vec3 towardAttacker = attacker.position().subtract(npc.position());
        Vec3 horizontalLook = new Vec3(look.x, 0.0D, look.z);
        Vec3 horizontalThreat = new Vec3(towardAttacker.x, 0.0D, towardAttacker.z);
        if (horizontalLook.lengthSqr() < 1.0E-6D || horizontalThreat.lengthSqr() < 1.0E-6D) return;
        double facingDot = horizontalLook.normalize().dot(horizontalThreat.normalize());
        if (!TacticalAbilityPolicy.shouldBlockIncomingHit(facingDot, true, npc.isGuarding(), false)) return;

        long now = npc.level().getGameTime();
        var data = npc.getPersistentData();
        boolean parry = TacticalAbilityPolicy.shouldParryIncomingHit(facingDot, true,
                npc.isParryWindowActive(), source.getDirectEntity() == attacker, false);
        if (!parry && data.contains(LAST_SHIELD_BLOCK)
                && now - data.getLong(LAST_SHIELD_BLOCK) < BLOCK_COOLDOWN_TICKS) return;

        data.putLong(LAST_SHIELD_BLOCK, now);
        int durabilityCost = parry ? 1 : Math.max(1, (int) Math.ceil(event.getAmount()));
        shield.hurtAndBreak(durabilityCost, npc, broken -> broken.broadcastBreakEvent(shieldSlot));
        event.setAmount(0.0F);
        npc.level().playSound(null, npc.blockPosition(), SoundEvents.SHIELD_BLOCK,
                SoundSource.PLAYERS, parry ? 1.0F : 0.8F,
                parry ? 1.35F : 0.9F + npc.getRandom().nextFloat() * 0.2F);
        if (parry && npc.consumeParryWindow()) {
            // One successful direct strike consumes this input window. No reflected damage:
            // MAQAN remains the sole owner of combat damage and attacker attribution.
            attacker.knockback(0.65D, npc.getX() - attacker.getX(), npc.getZ() - attacker.getZ());
            attacker.hurtMarked = true;
            int stunTicks = TacticalAbilityPolicy.parryStunTicks(
                    WeaponCombatProfile.resolve(attacker));
            // Source-mod renderers receive the ordinary entity hurt event; Epic Fight adds
            // its registered humanoid reaction when a compatible patch is installed.
            attacker.level().broadcastEntityEvent(attacker, (byte) 2);
            if (attacker instanceof net.minecraft.world.entity.Mob mob)
                EpicFightCompatibility.playHumanoidAnimationSynchronized(
                        mob, "epicfight:biped/living/hurt");
            if (attacker instanceof WFNpc maqanAttacker) {
                maqanAttacker.applyCombatStun(stunTicks);
            } else if (attacker instanceof net.minecraft.world.entity.Mob externalMob) {
                applyExternalMobParryStun(externalMob, stunTicks);
            }
        }

        // Do not replace an attack/combo animation with a guard pose.
        if (!EpicFightIntegration.isMaqanCombatActive(npc))
            EpicFightCompatibility.playHumanoidAnimationSynchronized(npc, SHIELD_BLOCK_ANIMATION);
    }

    /** wf-troops is optional, so resolve its existing controller without a hard addon dependency. */
    private static void applyExternalMobParryStun(net.minecraft.world.entity.Mob mob, int durationTicks) {
        try {
            Class<?> controller = Class.forName("dev.worldforge.troops.mc.ExternalMobController", false,
                    NpcDefenseEvents.class.getClassLoader());
            controller.getMethod("applyParryStun", net.minecraft.world.entity.Mob.class, int.class)
                    .invoke(null, mob, durationTicks);
        } catch (ClassNotFoundException absent) {
            // The external-mob controller is an optional addon.
        } catch (ReflectiveOperationException | LinkageError failure) {
            System.getLogger(NpcDefenseEvents.class.getName()).log(System.Logger.Level.DEBUG,
                    "External mob parry reaction unavailable: {0}", failure.toString());
        }
    }
}
