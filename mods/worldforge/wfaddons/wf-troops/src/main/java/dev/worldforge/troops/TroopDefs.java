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

    public static final Set<String> ROLES = Set.of("melee", "ranged", "cavalry", "support", "siege");
    public final Map<String, Unit> units = new LinkedHashMap<>();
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
        for (String id : staged.units.keySet()) {
            if (staged.recruitmentBuildings.containsKey(id)) recruitmentBuildings.put(id, staged.recruitmentBuildings.get(id));
            if (staged.recruitmentCosts.containsKey(id)) recruitmentCosts.put(id, staged.recruitmentCosts.get(id));
        }
        armyMap.putAll(staged.armyMap);
    }

    public Map<String, String> armyTypes() { return armyMap.isEmpty() ? Muster.defaultMap() : armyMap; }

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
