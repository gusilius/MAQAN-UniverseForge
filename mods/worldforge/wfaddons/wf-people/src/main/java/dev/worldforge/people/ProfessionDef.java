package dev.worldforge.people;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/** Data-driven profession definition. Political posts remain separate from professions. */
public final class ProfessionDef {
    public final String id, name, category, workDomain, primarySkill;
    public final String specializationParent, cultureScope, eraScope, specializationAxis;
    public final Map<String, Integer> requiredSkills;
    public final Set<String> workActions;
    public final int journeymanRank, expertRank, masterRank;
    public final PopulationSimulation.Duty duty;

    ProfessionDef(String id, String name, String category, String workDomain, String primarySkill,
                  Map<String, Integer> requiredSkills, Set<String> workActions,
                  int journeymanRank, int expertRank, int masterRank, PopulationSimulation.Duty duty,
                  String specializationParent, String cultureScope, String eraScope, String specializationAxis) {
        this.id = id;
        this.name = name;
        this.category = category;
        this.workDomain = workDomain;
        this.primarySkill = primarySkill;
        this.requiredSkills = Collections.unmodifiableMap(new LinkedHashMap<>(requiredSkills));
        this.workActions = Collections.unmodifiableSet(new LinkedHashSet<>(workActions));
        this.journeymanRank = journeymanRank;
        this.expertRank = expertRank;
        this.masterRank = masterRank;
        this.duty = duty;
        this.specializationParent = specializationParent;
        this.cultureScope = cultureScope;
        this.eraScope = eraScope;
        this.specializationAxis = specializationAxis;
    }

    /** Qualification is derived from the canonical skill sheet; no parallel career state is stored. */
    public String qualification(Character character) {
        if (character == null) return "unqualified";
        for (Map.Entry<String, Integer> requirement : requiredSkills.entrySet())
            if (CharacterStats.skillRank(character, requirement.getKey()) < requirement.getValue())
                return "unqualified";
        int rank = primarySkill.isEmpty() ? 0 : CharacterStats.skillRank(character, primarySkill);
        if (rank >= masterRank) return "master";
        if (rank >= expertRank) return "expert";
        if (rank >= journeymanRank) return "journeyman";
        return "apprentice";
    }

    /**
     * Maps an existing settlement work-order mode to the canonical profession action.
     * Unknown modes are denied for catalogued professions instead of silently granting work.
     */
    public boolean canPerformWorkMode(Character character, String mode) {
        if (mode == null) return false;
        String action = switch (mode.toLowerCase(java.util.Locale.ROOT)) {
            case "wood" -> "fell_trees";
            case "stone" -> "extract_stone";
            case "ore" -> "extract_ore";
            case "harvest" -> "harvest_crops";
            case "honey" -> "harvest_honey";
            case "herbs" -> "gather_herbs";
            case "level" -> "survey_site";
            case "clear" -> "clear_site";
            case "demolish" -> "demolish_structure";
            default -> null;
        };
        return action != null && canPerform(character, action);
    }

    /** Skill credited for a completed settlement work order; eligibility is checked first. */
    public String skillForWorkMode(Character character, String mode) {
        return canPerformWorkMode(character, mode) ? primarySkill : "";
    }

    public boolean canPerform(Character character, String action) {
        if (character == null || action == null || !workActions.contains(action.toLowerCase(java.util.Locale.ROOT)))
            return false;
        for (Map.Entry<String, Integer> requirement : requiredSkills.entrySet())
            if (CharacterStats.skillRank(character, requirement.getKey()) < requirement.getValue()) return false;
        return true;
    }
}
