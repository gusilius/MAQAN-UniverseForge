package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MusterScoutIntegrationTest {
    @Test
    void strategicScoutsResolveToPhysicalScoutArchetype() {
        assertEquals("scout", Muster.defaultMap().get("scout"));
    }

    @Test
    void scoutDeploymentConsumesAndReturnsTheSameStrategicType() {
        Muster.Plan plan = Muster.plan(Map.of("scout", 50), 3, Muster.defaultMap());

        assertEquals(Map.of("scout", 3), plan.soldiers());
        assertEquals(Map.of("scout", 30), plan.menTaken());
        assertEquals(3, plan.allocations().size());
        assertTrue(plan.allocations().stream().allMatch(soldier ->
                soldier.armyUnitId().equals("scout") && soldier.troopUnitId().equals("scout")));

        assertEquals(Map.of("scout", Muster.SCALE),
                Muster.back("scout", "scout", Muster.defaultMap()));
    }

    @Test
    void scoutDeploymentDoesNotConsumeOtherArmyTypes() {
        Map<String, Integer> roster = new java.util.LinkedHashMap<>();
        roster.put("scout", 20);
        roster.put("spear", 40);
        Muster.Plan plan = Muster.plan(roster, 2, Muster.defaultMap());

        assertEquals(Map.of("scout", 2), plan.soldiers());
        assertEquals(Map.of("scout", 20), plan.menTaken());
    }
}
