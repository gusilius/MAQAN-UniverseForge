package dev.worldforge.troops;

import dev.worldforge.mod.Json;

import java.util.*;

/**
 * Типы солдат из JSON (секция "units"). role: melee, ranged, cavalry, support. Один солдат в мире - один человек.
 * hp, dmg, armor - в единицах Майнкрафта; range - дальность стрельбы или удара (блоки), speed - множитель скорости, sight - радиус обзора (блоки),
 * cost - золото за найм, upkeep - содержание в день. weapon, head, chest - предметы, которые солдат держит и носит; skin - вид (steve, alex, zombie...).
 */
public final class TroopDefs {
    public record Unit(String id, String name, String role, double hp, double dmg, double range, double speed, double armor, double sight,
                       int cost, double upkeep, String weapon, String offhand, String head, String chest, String legs, String feet, String desc, double aura, double heal, double siege,
                       Set<String> eligibleProfessions, Map<String, Integer> requiredSkills, Set<String> eras, Set<String> requiredEquipment) {
        public Unit {
            eligibleProfessions = Set.copyOf(eligibleProfessions);
            requiredSkills = Map.copyOf(requiredSkills);
            eras = Set.copyOf(eras);
            requiredEquipment = Set.copyOf(requiredEquipment);
        }
    }

    /** Flexible production profile for an original Forge EntityType. Building/profession lists are defaults,
     * not global hard bans: a profile may be explicitly attached to any custom or existing building. */
    public record EntityProduct(String id, String name, String entityTypeId, String unitClass, String role,
                                String preferredBuilding, Set<String> compatibleBuildings,
                                Set<String> eligibleProfessions, String staffProfession,
                                Map<String, Integer> cost, int requiredTicks,
                                String adapter, String behaviorProfile, boolean addToSquad,
                                Map<String, Double> combatAttributes, Set<String> abilities,
                                Map<String, String> equipment, Map<String, List<EnchantmentProfile>> enchantments,
                                List<EffectProfile> effects, List<LoadoutVariant> loadoutVariants,
                                String characterProfession, Set<String> characterTraits, Map<String, Integer> characterSkills,
                                Map<String, Integer> characterTemperament, Map<String, Integer> characterDrives) {
        public EntityProduct {
            compatibleBuildings = Set.copyOf(compatibleBuildings);
            eligibleProfessions = Set.copyOf(eligibleProfessions);
            cost = Map.copyOf(cost);
            combatAttributes = Map.copyOf(combatAttributes);
            abilities = Set.copyOf(abilities);
            equipment = Map.copyOf(equipment);
            Map<String, List<EnchantmentProfile>> enchantmentCopy = new LinkedHashMap<>();
            enchantments.forEach((slot, values) -> enchantmentCopy.put(slot, List.copyOf(values)));
            enchantments = Map.copyOf(enchantmentCopy);
            effects = List.copyOf(effects);
            loadoutVariants = List.copyOf(loadoutVariants);
        }
    }

    public record LoadoutVariant(String id, int weight, Map<String, String> equipment) {
        public LoadoutVariant { equipment = Map.copyOf(equipment); }
    }

    public record EffectProfile(String id, int duration, int amplifier) {}
    public record EnchantmentProfile(String id, int level) {}

    public static final Set<String> ROLES = Set.of("melee", "ranged", "cavalry", "support", "siege", "worker", "civilian", "mount");
    public final Map<String, Unit> units = new LinkedHashMap<>();
    public final Map<String, EntityProduct> entityProducts = new LinkedHashMap<>();
    /** Namespaced addon data retained losslessly with each product; interpreted only by an installed adapter. */
    public final Map<String, Map<String, Object>> entityProductExtensions = new LinkedHashMap<>();

    public Map<String, Object> entityProductExtensions(String productId) {
        return entityProductExtensions.getOrDefault(productId, Map.of());
    }

    private static Map<String, Object> extensionObject(Object raw, String profileId, String field) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> values))
            throw new IllegalArgumentException(profileId + ": " + field + " должен быть JSON-объектом");
        if (values.size() > 128) throw new IllegalArgumentException(profileId + ": слишком много полей в " + field);
        Map<String, Object> result = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !key.matches("[a-zA-Z0-9_.:/-]{1,128}"))
                throw new IllegalArgumentException(profileId + ": некорректный ключ в " + field);
            result.put(key, copyExtensionValue(entry.getValue(), profileId, field, 0));
        }
        return Collections.unmodifiableMap(result);
    }

    private static Object copyExtensionValue(Object value, String profileId, String field, int depth) {
        if (depth > 8) throw new IllegalArgumentException(profileId + ": превышена глубина " + field);
        if (value == null) throw new IllegalArgumentException(profileId + ": null запрещён в " + field);
        if (value instanceof Boolean || value instanceof String || value instanceof Number) {
            if (value instanceof String text && text.length() > 4096)
                throw new IllegalArgumentException(profileId + ": слишком длинная строка в " + field);
            if (value instanceof Number number && !Double.isFinite(number.doubleValue()))
                throw new IllegalArgumentException(profileId + ": нечисловое значение в " + field);
            return value;
        }
        if (value instanceof List<?> list) {
            if (list.size() > 256) throw new IllegalArgumentException(profileId + ": слишком большой массив " + field);
            List<Object> copy = new ArrayList<>(list.size());
            for (Object item : list) copy.add(copyExtensionValue(item, profileId, field, depth + 1));
            return List.copyOf(copy);
        }
        if (value instanceof Map<?, ?> map) {
            if (map.size() > 128) throw new IllegalArgumentException(profileId + ": слишком большой объект " + field);
            Map<String, Object> copy = new LinkedHashMap<>();
            for (var entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !key.matches("[a-zA-Z0-9_.:/-]{1,128}"))
                    throw new IllegalArgumentException(profileId + ": некорректный вложенный ключ " + field);
                copy.put(key, copyExtensionValue(entry.getValue(), profileId, field, depth + 1));
            }
            return Collections.unmodifiableMap(copy);
        }
        throw new IllegalArgumentException(profileId + ": неподдерживаемый тип значения в " + field);
    }
    /** Соответствие типов армии wf-army типам солдат (секция "army_map"); пусто - Muster.defaultMap(). */
    public final Map<String, String> armyMap = new LinkedHashMap<>();
    /** Реальные производственные здания и расход материалов для найма каждого архетипа. */
    public final Map<String, String> recruitmentBuildings = new LinkedHashMap<>();
    public final Map<String, Map<String, Integer>> recruitmentCosts = new LinkedHashMap<>();

    public String recruitmentBuilding(String unitId) { return recruitmentBuildings.getOrDefault(unitId, "barracks"); }
    public Map<String, Integer> recruitmentCost(String unitId) { return recruitmentCosts.getOrDefault(unitId, Map.of()); }

    private static double dbl(Object o, double d) { return o instanceof Number n ? n.doubleValue() : d; }
    private static String str(Object o, String d) { return o == null ? d : String.valueOf(o); }

    private static Set<String> stringSet(Object raw, Set<String> fallback, String field, String unitId) {
        if (raw == null) return Set.copyOf(fallback);
        if (!(raw instanceof List<?> values)) throw new IllegalArgumentException(unitId + ": " + field + " должен быть массивом строк");
        Set<String> result = new LinkedHashSet<>();
        for (Object value : values) {
            if (!(value instanceof String text) || !text.matches("[a-z0-9_.:-]{1,64}"))
                throw new IllegalArgumentException(unitId + ": некорректное значение " + field);
            result.add(text);
        }
        return Set.copyOf(result);
    }

    private static final Set<String> BUILTIN_ABILITIES = Set.of(
            "power_strike", "iron_skin", "swift");

    private static boolean validNamespacedAbilityId(String id) {
        if (id == null || id.length() > 128 || !id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return false;
        String path = id.substring(id.indexOf(':') + 1);
        for (String segment : path.split("/", -1)) {
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return false;
        }
        return true;
    }

    private static Set<String> abilitySet(Object raw, String profileId) {
        if (raw == null) return Set.of();
        if (!(raw instanceof List<?> values) || values.size() > 64)
            throw new IllegalArgumentException(profileId + ": abilities должен быть массивом до 64 ID");
        Set<String> result = new LinkedHashSet<>();
        for (Object value : values) {
            if (!(value instanceof String id)
                    || !(BUILTIN_ABILITIES.contains(id) || validNamespacedAbilityId(id)))
                throw new IllegalArgumentException(profileId + ": некорректный встроенный или namespaced ability ID");
            result.add(id);
        }
        return Set.copyOf(result);
    }

    private static Map<String, Integer> skillRequirements(Object raw, String unitId) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> values)) throw new IllegalArgumentException(unitId + ": required_skills должен быть объектом");
        Map<String, Integer> result = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            String skill = String.valueOf(entry.getKey());
            if (!skill.matches("[a-z0-9_.:-]{1,64}") || !(entry.getValue() instanceof Number number)
                    || number.intValue() < 0 || number.intValue() > 100)
                throw new IllegalArgumentException(unitId + ": некорректное требование навыка " + skill);
            result.put(skill, number.intValue());
        }
        return Map.copyOf(result);
    }

    private static Set<String> defaultProfessions(String role) {
        return switch (role) {
            case "ranged" -> Set.of("hunter", "guard", "laborer");
            case "cavalry" -> Set.of("stable_hand", "guard", "laborer");
            case "support" -> Set.of("healer", "priest", "laborer");
            case "siege" -> Set.of("engineer", "builder", "miner");
            default -> Set.of("guard", "laborer", "farmer");
        };
    }

    @SuppressWarnings("unchecked")
    public void load(String json) {
        // Parse each datapack/world override into an isolated delta first. A malformed
        // file must not leave half of its archetypes or recruitment rules in the live registry.
        Object root = Json.parse(json);
        if (!(root instanceof Map<?, ?> raw)) throw new IllegalArgumentException("Нужен объект JSON");
        TroopDefs staged = new TroopDefs();
        Object rawUnits = raw.get("units");
        if (rawUnits != null) {
            if (!(rawUnits instanceof List<?> list)) throw new IllegalArgumentException("units должен быть массивом");
            for (Object value : list) {
                if (!(value instanceof Map<?, ?> entry)) throw new IllegalArgumentException("Некорректный архетип войска");
                staged.add((Map<String, Object>) entry);
            }
        }
        Object rawProducts = raw.get("entity_products");
        if (rawProducts != null) {
            if (!(rawProducts instanceof List<?> list)) throw new IllegalArgumentException("entity_products должен быть массивом");
            for (Object value : list) {
                if (!(value instanceof Map<?, ?> entry)) throw new IllegalArgumentException("Некорректный профиль entity production");
                staged.addEntityProduct((Map<String, Object>) entry);
            }
        }
        Object rawArmyMap = raw.get("army_map");
        if (rawArmyMap != null) {
            if (!(rawArmyMap instanceof Map<?, ?> map)) throw new IllegalArgumentException("army_map должен быть объектом");
            for (var entry : map.entrySet()) {
                String key = String.valueOf(entry.getKey());
                String value = String.valueOf(entry.getValue());
                if (key.isBlank() || value.isBlank()) throw new IllegalArgumentException("Пустая запись army_map");
                staged.armyMap.put(key, value);
            }
        }
        for (String id : staged.units.keySet()) {
            recruitmentBuildings.remove(id);
            recruitmentCosts.remove(id);
        }
        units.putAll(staged.units);
        entityProducts.putAll(staged.entityProducts);
        for (String id : staged.units.keySet()) {
            if (staged.recruitmentBuildings.containsKey(id)) recruitmentBuildings.put(id, staged.recruitmentBuildings.get(id));
            if (staged.recruitmentCosts.containsKey(id)) recruitmentCosts.put(id, staged.recruitmentCosts.get(id));
        }
        armyMap.putAll(staged.armyMap);
    }

    public Map<String, String> armyTypes() { return armyMap.isEmpty() ? Muster.defaultMap() : armyMap; }

    private static Map<String, Integer> resourceCost(Object raw, String profileId) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> values)) throw new IllegalArgumentException(profileId + ": cost должен быть объектом");
        Map<String, Integer> result = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            String id = String.valueOf(entry.getKey());
            if (!id.matches("[a-z0-9_.:-]{1,96}") || !(entry.getValue() instanceof Number n)
                    || n.intValue() < 0 || n.intValue() > 1_000_000)
                throw new IllegalArgumentException(profileId + ": некорректная стоимость " + id);
            if (n.intValue() > 0) result.put(id, n.intValue());
        }
        return Map.copyOf(result);
    }

    private static final Set<String> COMBAT_ATTRIBUTE_KEYS = Set.of(
            "max_health", "attack_damage", "armor", "armor_toughness", "knockback_resistance",
            "movement_speed", "follow_range", "attack_speed", "mana_max", "mana_regen",
            "stamina_max", "stamina_regen");

    private static Map<String, Double> combatAttributes(Object raw, String profileId) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> values))
            throw new IllegalArgumentException(profileId + ": combat_attributes должен быть объектом");
        Map<String, Double> result = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (!COMBAT_ATTRIBUTE_KEYS.contains(key) || !(entry.getValue() instanceof Number number))
                throw new IllegalArgumentException(profileId + ": неизвестный или нечисловой combat attribute " + key);
            double value = number.doubleValue();
            double max = key.equals("knockback_resistance") ? 1.0D
                    : key.equals("movement_speed") ? 2.0D
                    : key.endsWith("_regen") ? 1000.0D : 100_000.0D;
            if (!Double.isFinite(value) || value < 0.0D || value > max
                    || (key.equals("max_health") && value < 1.0D))
                throw new IllegalArgumentException(profileId + ": значение combat attribute вне диапазона: " + key);
            result.put(key, value);
        }
        return Map.copyOf(result);
    }

    private static Map<String, String> equipment(Object raw, String profileId) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> values)) throw new IllegalArgumentException(profileId + ": equipment должен быть объектом");
        Set<String> slots = Set.of("mainhand", "offhand", "head", "chest", "legs", "feet");
        Map<String, String> result = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            String slot = String.valueOf(entry.getKey());
            String item = String.valueOf(entry.getValue());
            if (!slots.contains(slot) || !item.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                throw new IllegalArgumentException(profileId + ": некорректный слот или item в equipment: " + slot);
            result.put(slot, item);
        }
        return Map.copyOf(result);
    }

    private static List<EffectProfile> effects(Object raw, String profileId) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> values)) throw new IllegalArgumentException(profileId + ": effects должен быть массивом");
        if (values.size() > 16) throw new IllegalArgumentException(profileId + ": не более 16 эффектов");
        List<EffectProfile> result = new ArrayList<>();
        for (Object value : values) {
            if (!(value instanceof Map<?, ?> effect)) throw new IllegalArgumentException(profileId + ": эффект должен быть объектом");
            String id = str(effect.get("id"), "");
            int duration = (int) dbl(effect.get("duration"), 200);
            int amplifier = (int) dbl(effect.get("amplifier"), 0);
            if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || duration < 1 || duration > 72_000
                    || amplifier < 0 || amplifier > 10)
                throw new IllegalArgumentException(profileId + ": некорректный эффект " + id);
            result.add(new EffectProfile(id, duration, amplifier));
        }
        return List.copyOf(result);
    }

    private static Map<String, List<EnchantmentProfile>> enchantments(Object raw, String profileId) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> values)) throw new IllegalArgumentException(profileId + ": enchantments должен быть объектом");
        Set<String> slots = Set.of("mainhand", "offhand", "head", "chest", "legs", "feet");
        Map<String, List<EnchantmentProfile>> result = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            String slot = String.valueOf(entry.getKey());
            if (!slots.contains(slot) || !(entry.getValue() instanceof List<?> list) || list.size() > 16)
                throw new IllegalArgumentException(profileId + ": некорректный слот/список enchantments " + slot);
            List<EnchantmentProfile> parsed = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (Object value : list) {
                if (!(value instanceof Map<?, ?> enchantment)) throw new IllegalArgumentException(profileId + ": enchantment должен быть объектом");
                String id = str(enchantment.get("id"), "");
                int level = (int) dbl(enchantment.get("level"), 1);
                if (!id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+") || level < 1 || level > 10 || !seen.add(id))
                    throw new IllegalArgumentException(profileId + ": некорректное зачарование " + id);
                parsed.add(new EnchantmentProfile(id, level));
            }
            result.put(slot, List.copyOf(parsed));
        }
        return Map.copyOf(result);
    }

    private static List<LoadoutVariant> loadoutVariants(Object raw, String profileId) {
        if (raw == null) return List.of();
        if (!(raw instanceof List<?> values) || values.size() > 32)
            throw new IllegalArgumentException(profileId + ": loadout_variants должен быть массивом до 32 вариантов");
        List<LoadoutVariant> result = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        int totalWeight = 0;
        for (Object value : values) {
            if (!(value instanceof Map<?, ?> variant)) throw new IllegalArgumentException(profileId + ": вариант комплекта должен быть объектом");
            String id = str(variant.get("id"), "");
            int weight = (int) dbl(variant.get("weight"), 1);
            if (!id.matches("[a-z0-9_.-]{1,48}") || !ids.add(id) || weight < 1 || weight > 10_000)
                throw new IllegalArgumentException(profileId + ": некорректный id/weight варианта " + id);
            Map<String, String> items = equipment(variant.get("equipment"), profileId + "/" + id);
            if (items.isEmpty()) throw new IllegalArgumentException(profileId + ": пустой комплект " + id);
            totalWeight += weight;
            if (totalWeight > 100_000) throw new IllegalArgumentException(profileId + ": сумма весов вариантов превышает 100000");
            result.add(new LoadoutVariant(id, weight, items));
        }
        return List.copyOf(result);
    }

    private static Map<String, Integer> boundedProfileValues(Object raw, String profileId, String field) {
        if (raw == null) return Map.of();
        if (!(raw instanceof Map<?, ?> values))
            throw new IllegalArgumentException(profileId + ": " + field + " должен быть объектом");
        Map<String, Integer> result = new LinkedHashMap<>();
        for (var entry : values.entrySet()) {
            String key = String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT);
            if (!key.matches("[a-z_]{1,48}") || !(entry.getValue() instanceof Number number)
                    || number.intValue() < 0 || number.intValue() > 100)
                throw new IllegalArgumentException(profileId + ": некорректное значение " + field + "." + key);
            result.put(key, number.intValue());
        }
        return Map.copyOf(result);
    }

    private static Map<String,Object> capabilityFlags(Object raw, String profileId) {
        if (raw == null) return Map.of("auto", true);
        Set<String> allowed = Set.of("auto","ground","flying","aquatic","rideable","humanoid","ranged","combat","special");
        Map<String,Object> flags = new LinkedHashMap<>();
        if (raw instanceof List<?> values) {
            for (Object value : values) {
                if (!(value instanceof String key) || !allowed.contains(key))
                    throw new IllegalArgumentException(profileId + ": неизвестная возможность " + value);
                flags.put(key, true);
            }
            if (!flags.containsKey("auto")) flags.put("auto", false);
        } else if (raw instanceof Map<?,?> values) {
            if (values.size() > allowed.size()) throw new IllegalArgumentException(profileId + ": слишком много capability flags");
            for (var entry : values.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !allowed.contains(key)
                        || !(entry.getValue() instanceof Boolean))
                    throw new IllegalArgumentException(profileId + ": некорректный capability flag " + entry.getKey());
                flags.put(key, entry.getValue());
            }
            flags.putIfAbsent("auto", false);
        } else throw new IllegalArgumentException(profileId + ": capabilities должен быть массивом или объектом");
        return Collections.unmodifiableMap(flags);
    }

    private static String movementMode(Object raw, String profileId) {
        String mode = str(raw, "AUTO").trim().toUpperCase(Locale.ROOT);
        if (!Set.of("AUTO", "FLIGHT_ONLY", "GROUND_ONLY").contains(mode))
            throw new IllegalArgumentException(profileId + ": invalid movement_mode " + mode);
        return mode;
    }

    private static boolean validAdapterId(String id) {
        if (id == null || id.length() > 128 || !id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) return false;
        for (String segment : id.substring(id.indexOf(':') + 1).split("/", -1))
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return false;
        return true;
    }

    public void addEntityProduct(Map<String, Object> raw) {
        String id = str(raw.get("id"), "");
        if (!id.matches("[a-z0-9_.-]{1,64}")) throw new IllegalArgumentException("Некорректный id entity product");
        String entityType = str(raw.get("entity_type"), "");
        if (!entityType.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
            throw new IllegalArgumentException(id + ": некорректный entity_type");
        String role = str(raw.get("role"), "civilian");
        if (!ROLES.contains(role)) throw new IllegalArgumentException(id + ": неизвестная роль " + role);
        String unitClass = str(raw.get("unit_class"), switch (role) {
            case "melee" -> "infantry";
            case "ranged" -> "archer";
            case "cavalry", "mount" -> "cavalry";
            case "support", "siege" -> "specialist";
            case "worker" -> "worker";
            default -> "civilian";
        });
        if (!Set.of("infantry","heavy_infantry","archer","cavalry","specialist","civilian","worker","mount","construct")
                .contains(unitClass)) throw new IllegalArgumentException(id + ": неизвестный unit_class " + unitClass);
        String preferred = str(raw.get("preferred_building"), "");
        if (!preferred.isBlank() && !preferred.matches("[a-z0-9_.:-]{1,96}"))
            throw new IllegalArgumentException(id + ": некорректное preferred_building");
        Set<String> buildings = stringSet(raw.get("compatible_buildings"), Set.of(), "compatible_buildings", id);
        Set<String> professions = stringSet(raw.get("eligible_professions"), Set.of("laborer"), "eligible_professions", id);
        String staff = str(raw.get("staff_profession"), professions.stream().findFirst().orElse("laborer"));
        if (!staff.matches("[a-z0-9_.:-]{1,64}")) throw new IllegalArgumentException(id + ": некорректная staff_profession");
        int duration = (int) dbl(raw.get("required_ticks"), 1200);
        if (duration < 1 || duration > 20_000_000) throw new IllegalArgumentException(id + ": некорректная длительность");
        String adapter = str(raw.get("adapter"), "none");
        if (!adapter.equals("none") && !adapter.equals("external_mob")
                && !validAdapterId(adapter))
            throw new IllegalArgumentException(id + ": некорректный namespaced adapter ID");
        String behavior = str(raw.get("behavior_profile"), "balanced");
        if (!Set.of("balanced", "aggressive", "defensive", "passive").contains(behavior))
            throw new IllegalArgumentException(id + ": некорректный behavior_profile");
        Map<String, String> authoredEquipment = equipment(raw.get("equipment"), id);
        Map<String, List<EnchantmentProfile>> authoredEnchantments = enchantments(raw.get("enchantments"), id);
        if (!authoredEquipment.keySet().containsAll(authoredEnchantments.keySet()))
            throw new IllegalArgumentException(id + ": зачарование задано для слота без экипировки");
        entityProducts.put(id, new EntityProduct(id, str(raw.get("name"), id), entityType, unitClass, role,
                preferred, buildings, professions, staff, resourceCost(raw.get("cost"), id), duration,
                adapter, behavior, raw.get("add_to_squad") instanceof Boolean b && b,
                combatAttributes(raw.get("combat_attributes"), id),
                abilitySet(raw.get("abilities"), id),
                authoredEquipment, authoredEnchantments, effects(raw.get("effects"), id),
                loadoutVariants(raw.get("loadout_variants"), id),
                str(raw.get("character_profession"), ""),
                stringSet(raw.get("character_traits"), Set.of(), "character_traits", id),
                skillRequirements(raw.get("character_skills"), id),
                boundedProfileValues(raw.get("character_temperament"), id, "character_temperament"),
                boundedProfileValues(raw.get("character_drives"), id, "character_drives")));
        Map<String, Object> extensions = new LinkedHashMap<>();
        extensions.put("mod_attributes", extensionObject(raw.get("mod_attributes"), id, "mod_attributes"));
        extensions.put("ai_profile", extensionObject(raw.get("ai_profile"), id, "ai_profile"));
        extensions.put("visual_profile", extensionObject(raw.get("visual_profile"), id, "visual_profile"));
        extensions.put("adapter_config", extensionObject(raw.get("adapter_config"), id, "adapter_config"));
        extensions.put("capabilities", capabilityFlags(raw.get("capabilities"), id));
        extensions.put("capability_config", extensionObject(raw.get("capability_config"), id, "capability_config"));
        extensions.put("audio_profile", extensionObject(raw.get("audio_profile"), id, "audio_profile"));
        extensions.put("loot_profile", extensionObject(raw.get("loot_profile"), id, "loot_profile"));
        extensions.put("progression_profile", extensionObject(raw.get("progression_profile"), id, "progression_profile"));
        extensions.put("faction_profile", extensionObject(raw.get("faction_profile"), id, "faction_profile"));
        extensions.put("recruitment_policy", extensionObject(raw.get("recruitment_policy"), id, "recruitment_policy"));
        extensions.put("template_metadata", extensionObject(raw.get("template_metadata"), id, "template_metadata"));
        extensions.put("movement_mode", movementMode(raw.get("movement_mode"), id));
        entityProductExtensions.put(id, Collections.unmodifiableMap(extensions));
    }

    public List<String> validateEntityProducts() {
        List<String> errors = new ArrayList<>();
        for (EntityProduct p : entityProducts.values()) {
            if (p.cost().isEmpty()) errors.add(p.id() + ": не указана стоимость entity product");
            if (p.eligibleProfessions().isEmpty()) errors.add(p.id() + ": не указаны допустимые профессии");
            if (!p.compatibleBuildings().isEmpty() && p.compatibleBuildings().stream()
                    .anyMatch(id -> !id.matches("[a-z0-9_.:-]{1,96}")))
                errors.add(p.id() + ": некорректный compatible_buildings");
        }
        return errors;
    }

    public String recruitmentBuilding(Unit unit) {
        return recruitmentBuilding(unit.id());
    }

    public Map<String, Integer> recruitmentCost(Unit unit) {
        return recruitmentCost(unit.id());
    }

    public void add(Map<String, Object> u) {
        String id = str(u.get("id"), "");
        if (id.isEmpty()) throw new IllegalArgumentException("Тип солдата без id");
        // An override replaces the whole archetype, including its recruitment metadata.
        // Do not silently inherit a stale building/cost from the previous definition.
        recruitmentBuildings.remove(id);
        recruitmentCosts.remove(id);
        String role = str(u.get("role"), "melee");
        String weapon = str(u.get("weapon"), ""), offhand = str(u.get("offhand"), "");
        String head = str(u.get("head"), ""), chest = str(u.get("chest"), "");
        String legs = str(u.get("legs"), ""), feet = str(u.get("feet"), "");
        Set<String> equipment = new LinkedHashSet<>();
        for (String item : List.of(weapon, offhand, head, chest, legs, feet))
            if (!item.isBlank()) equipment.add(item.contains(":") ? item : "minecraft:" + item);
        Set<String> explicitEquipment = stringSet(u.get("required_equipment"), equipment, "required_equipment", id);
        Set<String> professions = stringSet(u.get("eligible_professions"), defaultProfessions(role), "eligible_professions", id);
        Set<String> eras = stringSet(u.get("era_compatibility"), Set.of("any"), "era_compatibility", id);
        Map<String, Integer> skills = skillRequirements(u.get("required_skills"), id);
        units.put(id, new Unit(id, str(u.get("name"), id), role, dbl(u.get("hp"), 20), dbl(u.get("dmg"), 3), dbl(u.get("range"), 2), dbl(u.get("speed"), 1),
                dbl(u.get("armor"), 0), dbl(u.get("sight"), 24), (int) dbl(u.get("cost"), 10), dbl(u.get("upkeep"), 0.2),
                weapon, offhand, head, chest, legs, feet, str(u.get("desc"), ""), dbl(u.get("aura"), 0), dbl(u.get("heal"), 0), dbl(u.get("siege"), 0),
                professions, skills, eras, explicitEquipment));
        String building = str(u.get("recruitment_building"), "");
        if (!building.isEmpty()) recruitmentBuildings.put(id, building);
        if (u.get("recruitment_cost") instanceof Map<?, ?> raw) {
            Map<String, Integer> cost = new LinkedHashMap<>();
            for (var e : raw.entrySet()) {
                int amount = e.getValue() instanceof Number n ? n.intValue() : -1;
                if (amount < 0) throw new IllegalArgumentException(id + ": неверная стоимость ресурса " + e.getKey());
                if (amount > 0) cost.put(String.valueOf(e.getKey()), amount);
            }
            recruitmentCosts.put(id, Map.copyOf(cost));
        }
    }

    public List<String> validate() {
        List<String> e = new ArrayList<>();
        for (Unit u : units.values()) {
            if (!ROLES.contains(u.role())) e.add(u.id() + ": неизвестная роль " + u.role());
            if (!Double.isFinite(u.hp()) || u.hp() <= 0) e.add(u.id() + ": здоровье должно быть конечным и больше нуля");
            if (!Double.isFinite(u.dmg()) || u.dmg() < 0) e.add(u.id() + ": урон должен быть конечным и неотрицательным");
            if (!Double.isFinite(u.range()) || u.range() < 0) e.add(u.id() + ": дальность должна быть конечной и неотрицательной");
            if (!Double.isFinite(u.speed()) || u.speed() <= 0 || u.speed() > 3) e.add(u.id() + ": скорость должна быть конечной и от 0 до 3");
            if (!Double.isFinite(u.armor()) || u.armor() < 0) e.add(u.id() + ": броня должна быть конечной и неотрицательной");
            if (!Double.isFinite(u.sight()) || u.sight() < 0) e.add(u.id() + ": обзор должен быть конечным и неотрицательным");
            if (!Double.isFinite(u.upkeep()) || u.upkeep() < 0) e.add(u.id() + ": содержание должно быть конечным и неотрицательным");
            if (!Double.isFinite(u.aura()) || u.aura() < 0 || !Double.isFinite(u.heal()) || u.heal() < 0
                    || !Double.isFinite(u.siege()) || u.siege() < 0)
                e.add(u.id() + ": параметры поддержки и осады должны быть конечными и неотрицательными");
            if (u.role().equals("ranged") && u.range() < 6) e.add(u.id() + ": у стрелка дальность меньше 6");
            if (u.cost() < 0) e.add(u.id() + ": цена не может быть отрицательной");
            if (!recruitmentBuildings.containsKey(u.id())) e.add(u.id() + ": не указано здание найма");
            if (u.eligibleProfessions().isEmpty()) e.add(u.id() + ": не указаны допустимые профессии");
            if (u.eras().isEmpty()) e.add(u.id() + ": не указана эпоха совместимости");
            for (String item : u.requiredEquipment())
                if (!item.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) e.add(u.id() + ": некорректный предмет экипировки " + item);
            if (!recruitmentCosts.containsKey(u.id()) || recruitmentCosts.get(u.id()).isEmpty())
                e.add(u.id() + ": не указана стоимость найма");
        }
        if (units.isEmpty()) e.add("нет типов солдат");
        for (var m : armyMap.entrySet()) if (!units.containsKey(m.getValue())) e.add("army_map: нет солдата " + m.getValue() + " для " + m.getKey());
        for (var eCost : recruitmentCosts.entrySet()) {
            if (!units.containsKey(eCost.getKey())) e.add("recruitment_cost: нет типа войска " + eCost.getKey());
            for (var resource : eCost.getValue().entrySet()) {
                if (!resource.getKey().matches("[a-z0-9_.:-]{1,96}"))
                    e.add(eCost.getKey() + ": некорректный идентификатор ресурса " + resource.getKey());
                if (resource.getValue() < 0) e.add(eCost.getKey() + ": отрицательная стоимость " + resource.getKey());
            }
        }
        // Building ids are data-driven: datapacks may register new recruitment facilities.
        // Validate identifier syntax here; the settlement runtime verifies that the
        // referenced building actually exists, is completed, physical and staffed.
        for (var entry : recruitmentBuildings.entrySet())
            if (!units.containsKey(entry.getKey()) || !entry.getValue().matches("[a-z0-9_.:-]{1,96}"))
                e.add(entry.getKey() + ": некорректный идентификатор здания найма " + entry.getValue());
        return e;
    }
}
