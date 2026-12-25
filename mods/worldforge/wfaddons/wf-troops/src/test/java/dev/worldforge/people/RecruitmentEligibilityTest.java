package dev.worldforge.people;

import dev.worldforge.troops.RecruitmentEligibility;
import dev.worldforge.troops.RecruitmentQueue;
import dev.worldforge.troops.TroopDefs;
import dev.worldforge.people.PopulationSimulation;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RecruitmentEligibilityTest {
    private static TroopDefs.Unit unit() {
        return new TroopDefs.Unit("archer", "Archer", "ranged", 20, 3, 16, 1, 0, 24,
                10, 0.2, "minecraft:bow", "", "", "", "", "", "",
                0, 0, 0, Set.of("hunter"), Map.of("combat", 2, "archery", 3),
                Set.of("medieval"), Set.of("minecraft:bow"));
    }

    private static Character candidate(String id) {
        Character person = new Character(id, "Hunter");
        person.birthYear = 980;
        PopulationSimulation.assignProfession(person, "hunter", 1000);
        PopulationSimulation.setSkillRank(person, "combat", 2);
        PopulationSimulation.setSkillRank(person, "archery", 3);
        return person;
    }

    @Test
    void requiresAdultEligibleProfessionSkillsEraAndCorrectBuilding() {
        Character person = candidate("c1");
        RecruitmentQueue queue = new RecruitmentQueue();
        assertTrue(RecruitmentEligibility.evaluate(person, unit(), "archery_range",
                "archery_range", "medieval", 1000, queue).eligible());
        assertFalse(RecruitmentEligibility.evaluate(person, unit(), "archery_range",
                "barracks", "medieval", 1000, queue).eligible());
        assertFalse(RecruitmentEligibility.evaluate(person, unit(), "archery_range",
                "archery_range", "industrial", 1000, queue).eligible());
    }

    @Test
    void excludesAlreadyServingReservedAndDeadResidents() {
        RecruitmentQueue queue = new RecruitmentQueue();
        Character person = candidate("c2");
        PopulationSimulation.addDuty(person, PopulationSimulation.Duty.SOLDIER);
        assertFalse(RecruitmentEligibility.evaluate(person, unit(), "archery_range",
                "archery_range", "medieval", 1000, queue).eligible());
        PopulationSimulation.removeDuty(person, PopulationSimulation.Duty.SOLDIER);
        queue.enqueue(new RecruitmentQueue.Order(UUID.randomUUID().toString(), "archery-1", "owner",
                "archer", person.globalId, UUID.randomUUID().toString(), Map.of("food", 1),
                0, 0, 20, RecruitmentQueue.Phase.RESERVED));
        assertFalse(RecruitmentEligibility.evaluate(person, unit(), "archery_range",
                "archery_range", "medieval", 1000, queue).eligible());
        person.alive = false;
        assertFalse(RecruitmentEligibility.evaluate(person, unit(), "archery_range",
                "archery_range", "medieval", 1000, queue).eligible());
    }

    @Test
    void excludesResidentsBelowWorkingAge() {
        Character person = candidate("c3");
        person.birthYear = 990;
        assertFalse(RecruitmentEligibility.evaluate(person, unit(), "archery_range",
                "archery_range", "medieval", 1000, new RecruitmentQueue()).eligible());
    }
}
