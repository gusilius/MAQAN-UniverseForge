package dev.worldforge.people.mc;

import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.UUID;

/**
 * Applies the combat-relevant part of a canonical Character stat sheet to its original
 * Mob as additive, namespaced modifiers. Source-mod base attributes are never overwritten.
 * Social attributes (diplomacy/intrigue) remain character-only and are consumed by social systems.
 */
public final class MobCharacterAttributes {
    private static final int BASELINE = 10;
    private static final UUID HEALTH = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000101");
    private static final UUID ARMOR = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000102");
    private static final UUID ATTACK = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000103");
    private static final UUID FOLLOW = UUID.fromString("d6e34c10-2f35-4b62-9a20-000000000104");

    private MobCharacterAttributes() {}

    /**
     * Public bridge for addons that already resolved a canonical Character lease.
     * Keeps all physical stat, ability, equipment and doctrine projection in wf-people.
     */
    public static void applyCanonicalCharacter(Mob mob, dev.worldforge.people.Character character) {
        if (mob == null || mob.level().isClientSide || character == null || !character.alive) return;
        apply(mob, character);
    }

    /**
     * Combat stats scale the source Mob's real attributes instead of adding tiny fixed
     * amounts that are almost invisible on high-health/high-damage modded creatures.
     * 10 is neutral; 0 is 50%; 20 is 150%. The source EntityType base value remains intact.
     */
    static double healthMultiplier(int stewardship) { return 1.0D + (clamp(stewardship) - BASELINE) * 0.05D; }
    static double attackMultiplier(int martial) { return 1.0D + (clamp(martial) - BASELINE) * 0.05D; }
    static double armorBonus(int stewardship) { return (clamp(stewardship) - BASELINE) * 0.5D; }
    static double followRangeBonus(int learning) { return (clamp(learning) - BASELINE) * 0.75D; }

    /** Rebuilds all physical modifiers from the canonical Character record. */
    static void apply(Mob mob, dev.worldforge.people.Character character) {
        if (mob == null || character == null) return;
        String[] attributes = dev.worldforge.people.CharacterStats.ATTRS;
        int[] values = new int[attributes.length];
        for (int i = 0; i < attributes.length; i++)
            values[i] = dev.worldforge.people.CharacterStats.value(character, attributes[i]);
        apply(mob, values);
        java.util.List<String> learnedAbilities = dev.worldforge.people.CharacterDevelopment.abilities(character);
        applyAbilities(mob, learnedAbilities);
        persistExternalAbilities(mob, learnedAbilities);
        applyEquipment(mob, character);
        applyCombatProfile(mob, combatProfile(character));
        CombatDoctrine.project(character, mob);
    }

    static void apply(Mob mob, int[] stats) {
        if (mob == null || mob.level().isClientSide || stats == null || stats.length != 5) return;
        double oldHealth = mob.getHealth();
        double oldMax = mob.getMaxHealth();
        double healthRatio = oldMax > 0.0D ? oldHealth / oldMax : 1.0D;
        installMultiplier(mob, Attributes.MAX_HEALTH, HEALTH, "worldforge.character.stewardship.health",
                healthMultiplier(stats[3]));
        install(mob, Attributes.ARMOR, ARMOR, "worldforge.character.stewardship.armor",
                armorBonus(stats[3]));
        installMultiplier(mob, Attributes.ATTACK_DAMAGE, ATTACK, "worldforge.character.martial.attack",
                attackMultiplier(stats[1]));
        install(mob, Attributes.FOLLOW_RANGE, FOLLOW, "worldforge.character.learning.follow_range",
                followRangeBonus(stats[4]));
        if (mob.getAttribute(Attributes.MAX_HEALTH) != null) {
            double nextMax = mob.getMaxHealth();
            mob.setHealth((float) Math.max(0.0D, Math.min(nextMax, nextMax * healthRatio)));
        }
        mob.getPersistentData().putIntArray("wf_people_character_stats", stats.clone());
    }


    /**
     * Projects the canonical Character equipment ledger onto the original Mob body.
     * Missing equipment metadata means legacy/uninitialized state and is deliberately
     * left untouched; an explicitly present empty map clears the projection.
     */
    static void applyEquipment(Mob mob, dev.worldforge.people.Character character) {
        if (mob == null || character == null || mob.level().isClientSide
                || !character.props.containsKey("equipment.slots")) return;

        final java.util.Map<String, dev.worldforge.people.CharacterInventory.Item> equipment;
        try {
            equipment = dev.worldforge.people.CharacterInventory.equipment(character);
        } catch (RuntimeException corruptLedger) {
            System.getLogger(MobCharacterAttributes.class.getName()).log(
                    System.Logger.Level.WARNING, "Skipping invalid canonical equipment for {0}: {1}",
                    character.globalId, corruptLedger.getMessage());
            return;
        }

        // Decode and validate every slot before touching the live Mob. A single bad
        // modded stack must never leave a half-updated physical loadout.
        java.util.Map<EquipmentSlot, ItemStack> desired = new java.util.EnumMap<>(EquipmentSlot.class);
        java.util.Map<String, EquipmentSlot> slots = java.util.Map.of(
                "head", EquipmentSlot.HEAD, "chest", EquipmentSlot.CHEST,
                "legs", EquipmentSlot.LEGS, "feet", EquipmentSlot.FEET,
                "mainhand", EquipmentSlot.MAINHAND, "offhand", EquipmentSlot.OFFHAND);
        try {
            for (var entry : slots.entrySet()) {
                var stored = equipment.get(entry.getKey());
                ItemStack projected = ItemStack.EMPTY;
                if (stored != null) {
                    if (stored.data() != null && !stored.data().isBlank()) {
                        CompoundTag serialized = TagParser.parseTag(stored.data());
                        if (!serialized.contains("id", net.minecraft.nbt.Tag.TAG_STRING)
                                || !serialized.contains("Count", net.minecraft.nbt.Tag.TAG_ANY_NUMERIC)) {
                            throw new IllegalArgumentException("Missing ItemStack id/Count for " + entry.getKey());
                        }
                        projected = ItemStack.of(serialized);
                        ResourceLocation expectedId = ResourceLocation.tryParse(stored.id());
                        ResourceLocation actualId = projected.isEmpty() ? null
                                : ForgeRegistries.ITEMS.getKey(projected.getItem());
                        if (projected.isEmpty() || projected.getCount() != 1
                                || expectedId == null || !expectedId.equals(actualId)) {
                            throw new IllegalArgumentException("Invalid ItemStack identity/count for " + entry.getKey());
                        }
                    } else {
                        ResourceLocation id = ResourceLocation.tryParse(stored.id());
                        var item = id == null ? null : ForgeRegistries.ITEMS.getValue(id);
                        if (item == null || item == net.minecraft.world.item.Items.AIR) {
                            throw new IllegalArgumentException("Unknown equipment item " + stored.id());
                        }
                        projected = new ItemStack(item, 1);
                    }
                }
                desired.put(slots.get(entry.getKey()), projected);
            }
        } catch (Exception malformedStack) {
            System.getLogger(MobCharacterAttributes.class.getName()).log(
                    System.Logger.Level.WARNING, "Rejected complete equipment projection for {0}: {1}",
                    character.globalId, malformedStack.getMessage());
            return;
        }

        java.util.Map<EquipmentSlot, ItemStack> previous = new java.util.EnumMap<>(EquipmentSlot.class);
        for (EquipmentSlot slot : slots.values()) {
            previous.put(slot, mob.getItemBySlot(slot).copy());
        }
        try {
            for (var entry : desired.entrySet()) {
                mob.setItemSlot(entry.getKey(), entry.getValue().copy());
            }
        } catch (RuntimeException applyFailure) {
            for (EquipmentSlot slot : slots.values()) {
                try {
                    mob.setItemSlot(slot, previous.get(slot).copy());
                } catch (RuntimeException rollbackFailure) {
                    applyFailure.addSuppressed(rollbackFailure);
                }
            }
            throw applyFailure;
        }
    }


    /** Explicit combat values are stored on the canonical Character and projected onto the same Mob. */
    public static java.util.Map<String, Double> combatProfile(dev.worldforge.people.Character character) {
        java.util.Map<String, Double> result = new java.util.TreeMap<>();
        if (character == null) return result;
        Object raw = character.props.get("npc.combat_stats");
        if (raw instanceof java.util.Map<?, ?> map) {
            for (var entry : map.entrySet()) {
                if (entry.getKey() instanceof String key && entry.getValue() instanceof Number value
                        && Double.isFinite(value.doubleValue())) result.put(key, value.doubleValue());
            }
        }
        return java.util.Map.copyOf(result);
    }

    /**
     * Exact profile values override only the original Mob's base values. Its native
     * modifiers/equipment remain intact; original bases are captured once for safe reset.
     */
    static void applyCombatProfile(Mob mob, java.util.Map<String, Double> profile) {
        if (mob == null || mob.level().isClientSide) return;
        var data = mob.getPersistentData();
        CompoundTag original = data.getCompound("wf_people_combat_base").copy();
        boolean changed = false;
        java.util.Map<String, Attribute> attributes = java.util.Map.of(
                "max_health", Attributes.MAX_HEALTH,
                "attack_damage", Attributes.ATTACK_DAMAGE,
                "armor", Attributes.ARMOR,
                "armor_toughness", Attributes.ARMOR_TOUGHNESS,
                "knockback_resistance", Attributes.KNOCKBACK_RESISTANCE,
                "movement_speed", Attributes.MOVEMENT_SPEED,
                "follow_range", Attributes.FOLLOW_RANGE,
                "attack_speed", Attributes.ATTACK_SPEED);
        for (var entry : attributes.entrySet()) {
            AttributeInstance instance = mob.getAttribute(entry.getValue());
            if (instance == null) continue;
            String key = entry.getKey();
            String storedKey = key + "_base";
            if (!original.contains(storedKey)) original.putDouble(storedKey, instance.getBaseValue());
            Double configured = profile == null ? null : profile.get(key);
            instance.setBaseValue(configured == null ? original.getDouble(storedKey) : configured);
            // Exact configured values replace the corresponding Character attribute bonus,
            // while independent equipment/ability modifiers remain additive.
            if (configured != null) {
                if (key.equals("max_health")) instance.removeModifier(HEALTH);
                else if (key.equals("attack_damage")) instance.removeModifier(ATTACK);
                else if (key.equals("armor")) instance.removeModifier(ARMOR);
            }
            changed = true;
        }
        CompoundTag encodedProfile = new CompoundTag();
        if (profile != null) profile.forEach(encodedProfile::putDouble);
        data.put("wf_people_combat_values", encodedProfile);
        if (changed) {
            data.put("wf_people_combat_base", original);
            double max = mob.getMaxHealth();
            if (Double.isFinite(max) && max > 0.0D) mob.setHealth((float)Math.min(max, mob.getHealth()));
        }
        if (profile != null) {
            double manaMax = Math.max(0.0D, profile.getOrDefault("mana_max", 100.0D));
            double mana = Math.max(0.0D, Math.min(manaMax,
                    data.contains("wf_people_mana") ? data.getDouble("wf_people_mana") : manaMax));
            data.putDouble("wf_people_mana_max", manaMax);
            data.putDouble("wf_people_mana", mana);
            data.putDouble("wf_people_mana_regen", Math.max(0.0D, profile.getOrDefault("mana_regen", 1.0D)));
            double staminaMax = Math.max(0.0D, profile.getOrDefault("stamina_max", 100.0D));
            double stamina = Math.max(0.0D, Math.min(staminaMax,
                    data.contains("wf_people_stamina") ? data.getDouble("wf_people_stamina") : staminaMax));
            data.putDouble("wf_people_stamina_max", staminaMax);
            data.putDouble("wf_people_stamina", stamina);
            data.putDouble("wf_people_stamina_regen", Math.max(0.0D, profile.getOrDefault("stamina_regen", 1.0D)));
        }
    }

    /** Applies a production profile through the same physical combat projection used by canonical Characters. */
    public static void applyProductionCombatProfile(Mob mob, java.util.Map<String, Double> attributes,
                                                    java.util.Collection<String> abilities) {
        if (mob == null || mob.level().isClientSide) return;
        applyCombatProfile(mob, attributes == null ? java.util.Map.of() : attributes);
        java.util.Collection<String> selected = abilities == null ? java.util.List.of() : abilities;
        applyAbilities(mob, selected);
        persistExternalAbilities(mob, selected);
    }

    private static void persistExternalAbilities(Mob mob, java.util.Collection<String> abilities) {
        if (mob == null || mob.level().isClientSide) return;
        String encoded = abilities == null ? "" : abilities.stream().filter(java.util.Objects::nonNull)
                .map(String::trim).filter(id -> id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                .distinct().sorted().limit(64).collect(java.util.stream.Collectors.joining(","));
        mob.getPersistentData().putString("wf_people_external_abilities", encoded);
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

    private static void installMultiplier(Mob mob, Attribute attribute, UUID id, String name, double multiplier) {
        AttributeInstance instance = mob.getAttribute(attribute);
        if (instance == null) return; // Some modded species intentionally omit vanilla combat attributes.
        instance.removeModifier(id);
        double amount = multiplier - 1.0D;
        if (Math.abs(amount) > 0.0001D) {
            instance.addPermanentModifier(new AttributeModifier(id, name, amount,
                    AttributeModifier.Operation.MULTIPLY_TOTAL));
        }
    }

    /**
     * Small built-in combat ability vocabulary. IDs remain persisted on the canonical
     * Character; only explicitly recognized IDs receive generic additive effects.
     * Unknown mod-defined abilities remain data and require their registered executor.
     */
    record AbilityModifiers(double attack, double armor, double speed, double health) {}

    /** True only for built-in abilities with a concrete vanilla-attribute projection. */
    public static boolean supportsBuiltinAbility(String id) {
        if (id == null) return false;
        return switch (id.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "power_strike", "martial_mastery", "iron_skin", "shield_training",
                    "swift", "fleet_footed", "vitality", "toughness" -> true;
            default -> false;
        };
    }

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
                            .map(String::trim).filter(value -> !value.isBlank()).limit(64).toList();
            applyAbilities(mob, abilities);
        }
        CompoundTag storedCombat = data.getCompound("wf_people_combat_values");
        if (!storedCombat.isEmpty()) {
            java.util.Map<String, Double> values = new java.util.TreeMap<>();
            for (String key : storedCombat.getAllKeys()) values.put(key, storedCombat.getDouble(key));
            applyCombatProfile(mob, values);
        }
        return stats.length == 5 || hasAbilityProjection || !storedCombat.isEmpty();
    }

    private static int clamp(int value) { return Math.max(0, Math.min(20, value)); }
}
