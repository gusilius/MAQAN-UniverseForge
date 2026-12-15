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

    /** Rebuilds all physical modifiers from the canonical Character record. */
    static void apply(Mob mob, dev.worldforge.people.Character character) {
        if (mob == null || character == null) return;
        String[] attributes = dev.worldforge.people.CharacterStats.ATTRS;
        int[] values = new int[attributes.length];
        for (int i = 0; i < attributes.length; i++)
            values[i] = dev.worldforge.people.CharacterStats.value(character, attributes[i]);
        apply(mob, values);
        applyAbilities(mob, dev.worldforge.people.CharacterDevelopment.abilities(character));
    }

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

    /**
     * Small built-in combat ability vocabulary. IDs remain persisted on the canonical
     * Character; only explicitly recognized IDs receive generic additive effects.
     * Unknown mod-defined abilities remain data and require their registered executor.
     */
    record AbilityModifiers(double attack, double armor, double speed, double health) {}

    /** Deterministic projection for the small built-in ability vocabulary. Unknown IDs are inert. */
    static AbilityModifiers abilityModifiers(java.util.Collection<String> abilities) {
        double attack = 0.0D, armor = 0.0D, speed = 0.0D, health = 0.0D;
        if (abilities != null) for (String raw : abilities) {
            if (raw == null) continue;
            switch (raw.trim().toLowerCase(java.util.Locale.ROOT)) {
                case "power_strike", "martial_mastery" -> attack += 1.5D;
                case "iron_skin", "shield_training" -> armor += 2.0D;
                case "swift", "fleet_footed" -> speed += 0.05D;
                case "vitality", "toughness" -> health += 4.0D;
                default -> { /* A mod-specific ability needs its registered executor. */ }
            }
        }
        return new AbilityModifiers(attack, armor, speed, health);
    }

    static void applyAbilities(Mob mob, java.util.Collection<String> abilities) {
        if (mob == null || mob.level().isClientSide) return;
        double oldMax = mob.getMaxHealth();
        double healthRatio = oldMax > 0.0D ? mob.getHealth() / oldMax : 1.0D;
        AbilityModifiers modifiers = abilityModifiers(abilities);
        double attack = modifiers.attack(), armor = modifiers.armor();
        double speed = modifiers.speed(), health = modifiers.health();
        install(mob, Attributes.ATTACK_DAMAGE,
                UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000105"),
                "worldforge.ability.attack", attack);
        install(mob, Attributes.ARMOR,
                UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000106"),
                "worldforge.ability.armor", armor);
        install(mob, Attributes.MOVEMENT_SPEED,
                UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000107"),
                "worldforge.ability.speed", speed);
        install(mob, Attributes.MAX_HEALTH,
                UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000108"),
                "worldforge.ability.health", health);
        // Reapplying after chunk reload must never heal repeatedly. Preserve the
        // current health ratio while the maximum-health modifier is rebuilt.
        if (mob.getAttribute(Attributes.MAX_HEALTH) != null) {
            double nextMax = mob.getMaxHealth();
            mob.setHealth((float)Math.max(0.0D, Math.min(nextMax, nextMax * healthRatio)));
        }
        dev.worldforge.people.CharacterAbilityCatalog.applyExecutors(mob, abilities);
    }

    /** Reapplies the persisted canonical stat/ability projection when the original Mob loads. */
    static boolean restore(Mob mob) {
        if (mob == null || mob.level().isClientSide) return false;
        var data = mob.getPersistentData();
        if (!data.hasUUID("wf_people_character") && !data.contains("wf_people_character")) return false;
        int[] stats = data.getIntArray("wf_people_character_stats");
        if (stats.length == 5) apply(mob, stats);
        // Presence is significant even when the value is empty: an empty canonical
        // ability set must remove modifiers left by an older profile after a reload.
        boolean hasAbilityProjection = data.contains("wf_people_character_abilities", net.minecraft.nbt.Tag.TAG_STRING);
        if (hasAbilityProjection) {
            String raw = data.getString("wf_people_character_abilities");
            java.util.List<String> abilities = raw.isBlank() ? java.util.List.of()
                    : java.util.Arrays.stream(raw.split(","))
                            .map(String::trim).filter(value -> !value.isBlank()).limit(16).toList();
            applyAbilities(mob, abilities);
        }
        return stats.length == 5 || hasAbilityProjection;
    }

    private static int clamp(int value) { return Math.max(0, Math.min(20, value)); }
}
