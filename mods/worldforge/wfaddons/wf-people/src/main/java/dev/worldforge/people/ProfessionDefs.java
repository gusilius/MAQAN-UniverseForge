package dev.worldforge.people;

import dev.worldforge.mod.Json;
import java.util.*;

/** Data-driven profession catalog. Accepts one definition or an array of definitions. */
public final class ProfessionDefs {
    private final Map<String, ProfessionDef> definitions = new LinkedHashMap<>();

    public void add(String json) {
        Object raw = Json.parse(json);
        if (raw instanceof List<?> list) {
            for (Object item : list) {
                if (!(item instanceof Map<?, ?> map)) throw new IllegalArgumentException("Profession catalog entries must be objects");
                addDefinition(map);
            }
            return;
        }
        if (!(raw instanceof Map<?, ?> map)) throw new IllegalArgumentException("Profession must be a JSON object or array");
        addDefinition(map);
    }

    private void addDefinition(Map<?, ?> map) {
        String id = required(map, "id").toLowerCase(Locale.ROOT);
        if (!id.matches("[a-z0-9_.:-]{1,64}")) throw new IllegalArgumentException("Invalid profession id: " + id);
        String name = required(map, "name");
        String category = map.get("category") == null ? "worker" : String.valueOf(map.get("category")).toLowerCase(Locale.ROOT);
        if (!category.equals("worker") && !category.equals("specialist")) throw new IllegalArgumentException("Invalid profession category: " + category);
        PopulationSimulation.Duty duty = category.equals("specialist")
                ? PopulationSimulation.Duty.SPECIALIST : PopulationSimulation.Duty.WORKER;
        String workDomain = map.get("work_domain") == null ? "general"
                : String.valueOf(map.get("work_domain")).toLowerCase(Locale.ROOT);
        String primarySkill = map.get("primary_skill") == null ? ""
                : String.valueOf(map.get("primary_skill")).toLowerCase(Locale.ROOT);
        if (!workDomain.matches("[a-z0-9_.:-]{1,64}")
                || (!primarySkill.isEmpty() && !primarySkill.matches("[a-z0-9_.:-]{1,64}")))
            throw new IllegalArgumentException("Invalid work domain or primary skill for profession " + id);
        Map<String, Integer> skills = new LinkedHashMap<>();
        if (map.get("required_skills") instanceof Map<?, ?> requirements) {
            for (Map.Entry<?, ?> entry : requirements.entrySet()) {
                String skill = String.valueOf(entry.getKey()).toLowerCase(Locale.ROOT);
                if (!skill.matches("[a-z0-9_.:-]{1,64}") || !(entry.getValue() instanceof Number n) || n.intValue() < 0 || n.intValue() > PopulationSimulation.MAX_SKILL_RANK)
                    throw new IllegalArgumentException("Invalid skill requirement for profession " + id + ": " + skill);
                skills.put(skill, n.intValue());
            }
        }
        Set<String> actions = new LinkedHashSet<>();
        if (map.get("work_actions") instanceof List<?> rawActions) {
            for (Object rawAction : rawActions) {
                String action = String.valueOf(rawAction).toLowerCase(Locale.ROOT);
                if (!action.matches("[a-z0-9_.:-]{1,64}") || !actions.add(action))
                    throw new IllegalArgumentException("Invalid or duplicate work action for profession " + id);
            }
        }
        Set<String> certifiedActions = new LinkedHashSet<>();
        if (map.get("certified_actions") instanceof List<?> rawCertifiedActions) {
            for (Object rawAction : rawCertifiedActions) {
                String action = String.valueOf(rawAction).trim().toLowerCase(Locale.ROOT);
                if (!actions.contains(action) || !certifiedActions.add(action))
                    throw new IllegalArgumentException("Invalid or duplicate certified action for profession " + id + ": " + action);
            }
        }
        Map<String, Integer> practicalRequirements = new LinkedHashMap<>();
        if (map.get("practical_requirements") instanceof Map<?, ?> rawPractice) {
            for (Map.Entry<?, ?> entry : rawPractice.entrySet()) {
                String action = String.valueOf(entry.getKey()).trim().toLowerCase(Locale.ROOT);
                if (!action.matches("[a-z0-9_.:-]{1,64}") || !(entry.getValue() instanceof Number count)
                        || count.intValue() < 1 || count.intValue() > 100000
                        || !actions.contains(action) || practicalRequirements.putIfAbsent(action, count.intValue()) != null)
                    throw new IllegalArgumentException("Invalid practical requirement for profession " + id + ": " + action);
            }
        }
        List<String> trainingSkills = new ArrayList<>();
        if (map.get("training_skills") instanceof List<?> rawTrainingSkills) {
            for (Object rawSkill : rawTrainingSkills) {
                String skill = String.valueOf(rawSkill).trim().toLowerCase(Locale.ROOT);
                if (!skill.matches("[a-z0-9_.:-]{1,64}") || CharacterStats.skill(skill) == null
                        || trainingSkills.contains(skill))
                    throw new IllegalArgumentException("Invalid or duplicate training skill for profession " + id + ": " + skill);
                trainingSkills.add(skill);
            }
        } else {
            if (!primarySkill.isEmpty()) trainingSkills.add(primarySkill);
            for (String skill : skills.keySet()) if (!trainingSkills.contains(skill)) trainingSkills.add(skill);
        }
        for (String skill : trainingSkills)
            if (CharacterStats.skill(skill) == null)
                throw new IllegalArgumentException("Unknown training skill for profession " + id + ": " + skill);
        if (trainingSkills.isEmpty() && !primarySkill.isEmpty()) trainingSkills.add(primarySkill);
        String specializationParent = optionalId(map, "specialization_parent", id);
        String cultureScope = optionalId(map, "culture_scope", id);
        String eraScope = optionalId(map, "era_scope", id);
        String specializationAxis = optionalId(map, "specialization_axis", id);
        if (!specializationParent.isEmpty() && !definitions.containsKey(specializationParent))
            throw new IllegalArgumentException("Unknown specialization parent for profession " + id + ": " + specializationParent);
        int journeyman = rank(map, "journeyman_rank", 5, id);
        int expert = rank(map, "expert_rank", 10, id);
        int master = rank(map, "master_rank", PopulationSimulation.MAX_SKILL_RANK, id);
        if (journeyman > expert || expert > master)
            throw new IllegalArgumentException("Invalid career rank progression for profession " + id);
        if (definitions.putIfAbsent(id, new ProfessionDef(id, name, category, workDomain, primarySkill,
                skills, actions, certifiedActions, practicalRequirements, trainingSkills, journeyman, expert, master, duty,
                specializationParent, cultureScope, eraScope, specializationAxis)) != null)
            throw new IllegalArgumentException("Duplicate profession id: " + id);
    }

    public ProfessionDef get(String id) { return id == null ? null : definitions.get(id.toLowerCase(Locale.ROOT)); }
    public Collection<ProfessionDef> all() { return Collections.unmodifiableCollection(definitions.values()); }

    /** Returns professions that expose an action and whose skill requirements this character meets. */
    public List<ProfessionDef> availableFor(Character character, String action) {
        if (character == null || action == null || action.isBlank()) return List.of();
        String normalized = action.toLowerCase(Locale.ROOT);
        List<ProfessionDef> result = new ArrayList<>();
        for (ProfessionDef definition : definitions.values())
            if (definition.canPerform(character, normalized)) result.add(definition);
        return Collections.unmodifiableList(result);
    }

    /** Returns every profession advertising an action, regardless of the current character's rank. */
    public List<ProfessionDef> definingAction(String action) {
        if (action == null || action.isBlank()) return List.of();
        String normalized = action.toLowerCase(Locale.ROOT);
        List<ProfessionDef> result = new ArrayList<>();
        for (ProfessionDef definition : definitions.values())
            if (definition.workActions.contains(normalized)) result.add(definition);
        return Collections.unmodifiableList(result);
    }

    private static String optionalId(Map<?, ?> map, String key, String profession) {
        Object value = map.get(key);
        if (value == null) return "";
        String normalized = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if (normalized.isEmpty() || !normalized.matches("[a-z0-9_.:-]{1,96}"))
            throw new IllegalArgumentException("Invalid " + key + " for profession " + profession);
        return normalized;
    }

    private static int rank(Map<?, ?> map, String key, int fallback, String profession) {
        Object value = map.get(key);
        int rank = value instanceof Number number ? number.intValue() : fallback;
        if (rank < 0 || rank > PopulationSimulation.MAX_SKILL_RANK)
            throw new IllegalArgumentException("Invalid " + key + " for profession " + profession);
        return rank;
    }

    private static String required(Map<?, ?> map, String key) {
        Object value = map.get(key);
        if (!(value instanceof String s) || s.isBlank()) throw new IllegalArgumentException("Missing profession field: " + key);
        return s.trim();
    }
}
