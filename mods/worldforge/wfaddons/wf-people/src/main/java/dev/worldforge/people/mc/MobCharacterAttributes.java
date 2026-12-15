package dev.worldforge.people.mc;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.util.UUID;

/**
 * Applies the combat-relevant part of a canonical Character stat sheet to its original
 * Mob as additive, namespaced modifiers. Source-mod base attributes are never overwritten.
 * Social attributes (diplomacy/intrigue) remain character-only and are consumed by social systems.
 */
final class MobCharacterAttributes {
    private static final int BASELINE = 10;
    private static final UUID HEALTH = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000101");
    private static final UUID ARMOR = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000102");
    private static final UUID ATTACK = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000103");
    private static final UUID FOLLOW = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000104");

    private MobCharacterAttributes() {}

    static double healthBonus(int stewardship) { return (clamp(stewardship) - BASELINE) * 0.5D; }
    static double armorBonus(int stewardship) { return (clamp(stewardship) - BASELINE) * 0.5D; }
    static double attackBonus(int martial) { return (clamp(martial) - BASELINE) * 0.04D; }
    static double followRangeBonus(int learning) { return (clamp(learning) - BASELINE) * 0.75D; }

    static void apply(Mob mob, int[] stats) {
        if (mob == null || mob.level().isClientSide || stats == null || stats.length != 5) return;
        double oldHealth = mob.getHealth();
        double oldMax = mob.getMaxHealth();
        double healthRatio = oldMax > 0.0D ? oldHealth / oldMax : 1.0D;
        install(mob, Attributes.MAX_HEALTH, HEALTH, "worldforge.character.stewardship.health",
                healthBonus(stats[3]));
        install(mob, Attributes.ARMOR, ARMOR, "worldforge.character.stewardship.armor",
                armorBonus(stats[3]));
        install(mob, Attributes.ATTACK_DAMAGE, ATTACK, "worldforge.character.martial.attack",
                attackBonus(stats[1]));
        install(mob, Attributes.FOLLOW_RANGE, FOLLOW, "worldforge.character.learning.follow_range",
                followRangeBonus(stats[4]));
        if (mob.getAttribute(Attributes.MAX_HEALTH) != null) {
            double nextMax = mob.getMaxHealth();
            mob.setHealth((float) Math.max(0.0D, Math.min(nextMax, nextMax * healthRatio)));
        }
        mob.getPersistentData().putIntArray("wf_people_character_stats", stats.clone());
    }

    private static void install(Mob mob, Attribute attribute, UUID id, String name, double amount) {
        AttributeInstance instance = mob.getAttribute(attribute);
        if (instance == null) return; // This species does not expose this vanilla attribute.
        instance.removeModifier(id);
        if (amount != 0.0D) {
            instance.addPermanentModifier(new AttributeModifier(id, name, amount,
                    AttributeModifier.Operation.ADDITION));
        }
    }

    private static int clamp(int value) { return Math.max(0, Math.min(20, value)); }
}
