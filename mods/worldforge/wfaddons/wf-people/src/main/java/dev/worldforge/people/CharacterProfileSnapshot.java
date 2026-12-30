package dev.worldforge.people;

import java.util.*;

/**
 * Immutable client projection of one canonical Character. It contains no Entity reference
 * and can be refreshed without constructing, replacing or registering a Minecraft entity.
 */
public record CharacterProfileSnapshot(String entityUuid, String globalId, String name,
                                       String profession, String culture, List<String> traits, int age, String entityType,
                                       String visualProfile, String animationMapping, String role, String behaviorProfile, int level,
                                       Map<String, Integer> attributes, Map<String, Integer> skills,
                                       List<Ability> abilities, Map<String, Equipment> equipment, Map<String, Double> combatStats) {
    public record Ability(String id, String name, String category, String effect) { }
    public record Equipment(String id, int count, String data) { }

    public CharacterProfileSnapshot {
        entityUuid = clean(entityUuid, 64);
        globalId = clean(globalId, 192);
        name = clean(name, 96);
        profession = clean(profession, 96);
        culture = clean(culture, 48);
        traits = traits == null ? List.of() : traits.stream().filter(Objects::nonNull)
                .map(value -> clean(value, 64)).filter(value -> !value.isBlank()).distinct().limit(64).toList();
        age = Math.max(1, Math.min(120, age));
        entityType = clean(entityType, 128);
        visualProfile = clean(visualProfile, 96);
        animationMapping = clean(animationMapping, 512);
        animationMapping = clean(animationMapping, 512);
        role = clean(role, 32);
        behaviorProfile = clean(behaviorProfile, 32);
        level = Math.max(1, Math.min(1000, level));
        attributes = immutableMap(attributes, 32);
        skills = immutableMap(skills, 96);
        abilities = abilities == null ? List.of() : List.copyOf(abilities.subList(0, Math.min(64, abilities.size())));
        equipment = equipment == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(equipment));
        combatStats = combatStats == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(combatStats));
    }

    public static CharacterProfileSnapshot capture(String entityUuid, Character character) {
        return capture(entityUuid, character, null);
    }

    public static CharacterProfileSnapshot capture(String entityUuid, Character character,
                                                     net.minecraft.world.entity.Mob mob) {
        Objects.requireNonNull(character, "character");
        Map<String, Integer> attributes = new TreeMap<>();
        for (String attribute : CharacterStats.ATTRS)
            attributes.put(attribute, CharacterStats.value(character, attribute));
        Map<String, Integer> skills = new TreeMap<>();
        for (CharacterStats.Skill skill : CharacterStats.allSkills())
            skills.put(skill.id(), CharacterStats.skillRank(character, skill.id()));
        Set<String> learned = new LinkedHashSet<>(CharacterDevelopment.abilities(character));
        List<Ability> abilities = new ArrayList<>();
        for (String id : learned) {
            // The canonical snapshot is deliberately framework-independent. Keep stable ability
            // identifiers here; the client resolves display metadata from the synchronized
            // ability catalog, while unknown addon IDs remain visible instead of being dropped.
            abilities.add(new Ability(id, id, "UNRESOLVED", ""));
        }
        Map<String, Equipment> equipment = new TreeMap<>();
        for (Map.Entry<String, CharacterInventory.Item> entry : CharacterInventory.equipment(character).entrySet()) {
            CharacterInventory.Item item = entry.getValue();
            equipment.put(entry.getKey(), new Equipment(item.id(), item.count(), item.data()));
        }
        Object visual = character.props.get("visual.model_profile");
        // Keep a stable string even when the resource pack/mod that supplied it is absent.
        String visualProfile = visual instanceof String value ? value : "";
        Object animationValue = character.props.get("visual.animation_mapping");
        String animationMapping = animationValue instanceof String value ? value : "";
        Object animationValue = character.props.get("visual.animation_mapping");
        String animationMapping = animationValue instanceof String value ? value : "";
        Map<String, Double> combatStats = new TreeMap<>(dev.worldforge.people.mc.MobCharacterAttributes.combatProfile(character));
        if (mob != null) {
            var attributesView = mob.getAttributes();
            combatStats.put("current_health", (double) mob.getHealth());
            combatStats.put("max_health_live", (double) mob.getMaxHealth());
            combatStats.put("attack_damage_live", attributesView.hasAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)
                    ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE) : 0.0D);
            combatStats.put("armor_live", attributesView.hasAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR)
                    ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR) : 0.0D);
            combatStats.put("armor_toughness_live", attributesView.hasAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS)
                    ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS) : 0.0D);
            combatStats.put("knockback_resistance_live", attributesView.hasAttribute(net.minecraft.world.entity.ai.attributes.Attributes.KNOCKBACK_RESISTANCE)
                    ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.KNOCKBACK_RESISTANCE) : 0.0D);
            combatStats.put("movement_speed_live", attributesView.hasAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED)
                    ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED) : 0.0D);
            combatStats.put("follow_range_live", attributesView.hasAttribute(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE)
                    ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE) : 0.0D);
            combatStats.put("attack_speed_live", attributesView.hasAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED)
                    ? mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED) : 0.0D);
            var nbt = mob.getPersistentData();
            combatStats.put("mana_current", nbt.getDouble("wf_people_mana"));
            combatStats.put("mana_max_live", nbt.getDouble("wf_people_mana_max"));
            combatStats.put("stamina_current", nbt.getDouble("wf_people_stamina"));
            combatStats.put("stamina_max_live", nbt.getDouble("wf_people_stamina_max"));
            combatStats.put("mana_regen_live", nbt.getDouble("wf_people_mana_regen"));
            combatStats.put("stamina_regen_live", nbt.getDouble("wf_people_stamina_regen"));
        }
        String entityType = mob == null ? String.valueOf(character.props.getOrDefault("npc.entity_type", ""))
                : String.valueOf(net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(mob.getType()));
        if ("null".equals(entityType)) entityType = "";
        int age = Math.max(1, Math.min(120, dev.worldforge.people.mc.PeopleMod.YEAR - character.birthYear));
        return new CharacterProfileSnapshot(entityUuid, character.globalId, character.name,
                PopulationSimulation.profession(character), character.culture, new ArrayList<>(character.traits),
                age, entityType, visualProfile, animationMapping, animationMapping,
                String.valueOf(character.props.getOrDefault("npc.role", "general")),
                String.valueOf(character.props.getOrDefault("npc.behavior_profile", "balanced")),
                CharacterDevelopment.level(character), attributes, skills, abilities, equipment, combatStats);
    }

    /** Bounded, versioned JSON projection used only on the network. */
    public String toPayload() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        root.put("entityUuid", entityUuid);
        root.put("globalId", globalId);
        root.put("name", name);
        root.put("profession", profession);
        root.put("culture", culture);
        root.put("traits", traits);
        root.put("age", age);
        root.put("entityType", entityType);
        root.put("visualProfile", visualProfile);
        root.put("animationMapping", animationMapping);
        root.put("animationMapping", animationMapping);
        root.put("role", role);
        root.put("behaviorProfile", behaviorProfile);
        root.put("level", level);
        root.put("attributes", attributes);
        root.put("skills", skills);
        List<Object> abilityRows = new ArrayList<>();
        for (Ability ability : abilities) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", ability.id()); row.put("name", ability.name());
            row.put("category", ability.category()); row.put("effect", ability.effect());
            abilityRows.add(row);
        }
        root.put("abilities", abilityRows);
        Map<String, Object> equipmentRows = new TreeMap<>();
        equipment.forEach((slot, item) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", item.id()); row.put("count", item.count()); row.put("data", item.data());
            equipmentRows.put(slot, row);
        });
        root.put("equipment", equipmentRows);
        root.put("combatStats", combatStats);
        return dev.worldforge.mod.Json.write(root);
    }

    private static Map<String, Integer> immutableMap(Map<String, Integer> source, int max) {
        if (source == null || source.isEmpty()) return Map.of();
        Map<String, Integer> result = new TreeMap<>();
        source.entrySet().stream().limit(max).forEach(entry -> {
            if (entry.getKey() != null && entry.getKey().length() <= 96 && entry.getValue() != null)
                result.put(entry.getKey(), entry.getValue());
        });
        return Collections.unmodifiableMap(result);
    }

    private static String clean(String value, int max) {
        if (value == null) return "";
        String safe = value.replaceAll("[\\r\\n\\t]", " ").trim();
        return safe.length() > max ? safe.substring(0, max) : safe;
    }
}
