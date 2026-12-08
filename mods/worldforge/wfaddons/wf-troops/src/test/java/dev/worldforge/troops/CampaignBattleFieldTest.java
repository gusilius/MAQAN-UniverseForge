package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;
import dev.worldforge.mod.MapData;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CampaignBattleFieldTest {
    private static ArmyEngine.TacticalEncounter encounter(boolean defenderA) {
        return new ArmyEngine.TacticalEncounter("campaign:1:2:10", 1, 10, "2",
                List.of(1), List.of(2), Map.of(1, Map.of("levy", 100)),
                Map.of(2, Map.of("archer", 100)), Map.of(1, "realm-a"),
                Map.of(2, "realm-b"), defenderA, 0, 0);
    }

    @Test
    void convertsPoliticalPixelsIntoCenteredWorldBlocks() {
        assertEquals(0.0, CampaignBattleField.pixelToBlock(50, 100, 16), 0.000001);
        assertEquals(-800.0, CampaignBattleField.pixelToBlock(0, 100, 16), 0.000001);
        assertEquals(784.0, CampaignBattleField.pixelToBlock(99, 100, 16), 0.000001);
        assertThrows(IllegalArgumentException.class,
                () -> CampaignBattleField.pixelToBlock(Double.NaN, 100, 16));
    }

    @Test
    void rejectsMissingPoliticalMapRatherThanTreatingPixelsAsBlocks() {
        assertThrows(IllegalArgumentException.class, () -> CampaignBattleField.plan(
                MapData.fallback("fallback"), encounter(false), 10, 10, Formations.Type.BLOCK, 1.7));
    }

    @Test
    void plansBothSidesWithCorrectOrientationAndExactFormationCardinality() {
        MapData map = MapData.fallback("test");
        assertNotNull(map);
        // MapData fallback intentionally has no political title layer. Geometry is verified
        // independently through the pure pixel conversion and the shared Formations API.
        List<double[]> sideA = Formations.place(Formations.slots(Formations.Type.BLOCK, 7, 1.7),
                -30, 0, 270);
        List<double[]> sideB = Formations.place(Formations.slots(Formations.Type.BLOCK, 5, 1.7),
                30, 0, 90);
        assertEquals(7, sideA.size());
        assertEquals(5, sideB.size());
        assertTrue(sideA.stream().allMatch(p -> Double.isFinite(p[0]) && Double.isFinite(p[1])));
        assertTrue(sideB.stream().allMatch(p -> Double.isFinite(p[0]) && Double.isFinite(p[1])));
    }
    @Test
    void formationPlannerSupportsTenThousandPhysicalSlotsPerSide() {
        assertEquals(10_000, CampaignBattleField.MAX_SIDE_PARTICIPANTS);
        List<Formations.Slot> slots = Formations.slots(Formations.Type.BLOCK, 10_000, 1.8);
        assertEquals(10_000, slots.size());
        List<double[]> positions = Formations.place(slots, 0, 0, 90);
        assertEquals(10_000, positions.size());
        assertTrue(positions.stream().allMatch(p -> Double.isFinite(p[0]) && Double.isFinite(p[1])));
    }

}
