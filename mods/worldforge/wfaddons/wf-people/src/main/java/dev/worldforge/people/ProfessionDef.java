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
    public final Set<String> workActions, certifiedActions;
    public final Map<String, Integer> practicalRequirements;
    public final java.util.List<String> trainingSkills;
    public final int journeymanRank, expertRank, masterRank;
    public final PopulationSimulation.Duty duty;

    ProfessionDef(String id, String name, String category, String workDomain, String primarySkill,
                  Map<String, Integer> requiredSkills, Set<String> workActions, Set<String> certifiedActions, Map<String, Integer> practicalRequirements, java.util.List<String> trainingSkills,
                  int journeymanRank, int expertRank, int masterRank, PopulationSimulation.Duty duty,
                  String specializationParent, String cultureScope, String eraScope, String specializationAxis) {
        this.id = id;
        this.name = name;
        this.category = category;
        this.workDomain = workDomain;
        this.primarySkill = primarySkill;
        this.requiredSkills = Collections.unmodifiableMap(new LinkedHashMap<>(requiredSkills));
        this.workActions = Collections.unmodifiableSet(new LinkedHashSet<>(workActions));
        this.certifiedActions = Collections.unmodifiableSet(new LinkedHashSet<>(certifiedActions));
        this.practicalRequirements = Collections.unmodifiableMap(new LinkedHashMap<>(practicalRequirements));
        this.trainingSkills = Collections.unmodifiableList(new java.util.ArrayList<>(trainingSkills));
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
        if (!meetsPracticalRequirements(character)) return "apprentice";
        int rank = primarySkill.isEmpty() ? 0 : CharacterStats.skillRank(character, primarySkill);
        if (rank >= masterRank) return "master";
        if (rank >= expertRank) return "expert";
        if (rank >= journeymanRank) return "journeyman";
        return "apprentice";
    }

    /** Practical qualification is backed only by successfully completed physical work orders. */
    public boolean meetsPracticalRequirements(Character character) {
        if (character == null) return false;
        for (Map.Entry<String, Integer> requirement : practicalRequirements.entrySet())
            if (PopulationSimulation.professionPracticeCount(character, id, requirement.getKey()) < requirement.getValue())
                return false;
        return true;
    }

    /** Bounded productivity bonus unlocked by demonstrated professional mastery. */
    public double masteryWorkRate(Character character) {
        if (character == null || primarySkill.isEmpty()) return 1.0D;
        int rank = CharacterStats.skillRank(character, primarySkill);
        if (rank >= masterRank) return 1.20D;
        if (rank >= expertRank) return 1.12D;
        if (rank >= journeymanRank) return 1.06D;
        return 1.0D;
    }

    /** Maximum concurrent apprentices supported by the mentor's demonstrated rank. */
    public int mentorshipCapacity(Character mentor) {
        return mentorshipCapacity(mentor, primarySkill);
    }

    public int mentorshipCapacity(Character mentor, String skill) {
        if (mentor == null || skill == null || !trainingSkills.contains(skill)) return 0;
        int rank = CharacterStats.skillRank(mentor, skill);
        if (rank < expertRank) return 0;
        // Secondary curriculum skills can have one apprentice; the primary profession
        // skill retains the larger master-level capacity.
        if (!skill.equals(primarySkill)) return 1;
        return rank >= masterRank ? 3 : 1;
    }

    /**
     * A workplace reserves one training seat per two staffed production slots.
     * This is derived from the building definition; no second persisted slot registry is needed.
     */
    public int mentorshipWorkplaceCapacity(int staffedSlots) {
        if (staffedSlots <= 0) return 0;
        return Math.min(8, Math.max(1, (staffedSlots + 1) / 2));
    }

    /** Curriculum stage is derived from the canonical skill rank, not separately persisted. */
    public String mentorshipStage(Character apprentice) {
        return mentorshipStage(apprentice, primarySkill);
    }

    public String mentorshipStage(Character apprentice, String skill) {
        if (apprentice == null || skill == null || !trainingSkills.contains(skill)) return "unqualified";
        int rank = CharacterStats.skillRank(apprentice, skill);
        if (rank >= expertRank) return skill.equals(primarySkill) ? "advanced" : "expert";
        if (rank >= journeymanRank) return "journeyman";
        return "apprentice";
    }

    /** Selects the first curriculum skill for which this mentor can advance this apprentice. */
    public String mentorshipSkill(Character mentor, Character apprentice) {
        if (mentor == null || apprentice == null || trainingSkills.isEmpty()) return "";
        for (String skill : trainingSkills) {
            int mentorRank = CharacterStats.skillRank(mentor, skill);
            int apprenticeRank = CharacterStats.skillRank(apprentice, skill);
            if (mentorRank >= expertRank && mentorRank > apprenticeRank && apprenticeRank < expertRank)
                return skill;
        }
        return "";
    }

    /**
     * Transfers a small amount of canonical skill XP from a qualified expert to a same-profession
     * apprentice. The caller owns mentor assignment and scheduling; this method owns eligibility.
     */
    public int mentorApprentice(Character mentor, Character apprentice, String action, String skill, long xp) {
        if (mentor == null || apprentice == null || mentor == apprentice
                || mentor.id.equals(apprentice.id) || !trainingSkills.contains(skill))
            throw new IllegalArgumentException("Distinct mentor and apprentice are required");
        if (xp <= 0 || xp > 25L) throw new IllegalArgumentException("Mentorship session XP must be in 1..25");
        if (!mentor.alive || !apprentice.alive)
            throw new IllegalStateException("Mentor and apprentice must be alive");
        if (!id.equals(PopulationSimulation.profession(mentor))
                || !id.equals(PopulationSimulation.profession(apprentice)))
            throw new IllegalStateException("Mentor and apprentice must share this profession");
        if (!canPerform(mentor, action) || CharacterStats.skillRank(mentor, skill) < expertRank)
            throw new IllegalStateException("Mentor is not qualified to teach this curriculum skill");
        int mentorRank = CharacterStats.skillRank(mentor, skill);
        int apprenticeRank = CharacterStats.skillRank(apprentice, skill);
        if (apprenticeRank >= expertRank)
            throw new IllegalStateException("Apprentice has already reached expert rank");
        if (mentorRank <= apprenticeRank)
            throw new IllegalStateException("Mentor must have a higher skill rank than the apprentice");
        return CharacterStats.trainSkill(apprentice, skill, xp);
    }

    /**
     * Maps an existing settlement work-order mode to the canonical profession action.
     * Unknown modes are denied for catalogued professions instead of silently granting work.
     */
    public String actionForWorkMode(String mode) {
        if (mode == null) return "";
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
            default -> "";
        };
        return workActions.contains(action) ? action : "";
    }

    public boolean canPerformWorkMode(Character character, String mode) {
        String action = actionForWorkMode(mode);
        return !action.isEmpty() && canPerform(character, action);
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
        if (certifiedActions.contains(action.toLowerCase(java.util.Locale.ROOT))
                && !PopulationSimulation.hasProfessionCertificate(character, id)) return false;
        return true;
    }
}
