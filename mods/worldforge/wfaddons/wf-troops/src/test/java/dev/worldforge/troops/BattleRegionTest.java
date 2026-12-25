package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BattleRegionTest {
    @Test
    void boundaryRequiresGracePeriodAndAllowsReentry() {
        BattleRegion region = new BattleRegion("battle-1", 100, 200, 256, 40,
                BattleRegion.Terrain.FOREST, BattleRegion.Engagement.FIELD);
        assertTrue(region.registerForce("army-a"));
        assertFalse(region.registerForce("army-a"));

        assertEquals(BattleRegion.BoundaryState.INSIDE, region.observe("army-a", 356, 200, 10));
        assertEquals(BattleRegion.BoundaryState.RETREATING, region.observe("army-a", 357, 200, 11));
        assertEquals(40, region.remainingWithdrawalTicks("army-a"));
        assertEquals(BattleRegion.BoundaryState.RETREATING, region.observe("army-a", 400, 200, 50));
        assertEquals(BattleRegion.BoundaryState.WITHDRAWN, region.observe("army-a", 400, 200, 51));
        assertThrows(IllegalArgumentException.class, () -> region.observe("army-a", 100, 200, 50));
        assertEquals(BattleRegion.BoundaryState.WITHDRAWN, region.observe("army-a", 100, 200, 52));
    }

    @Test
    void returningInsideCancelsWithdrawalBeforeGraceExpires() {
        BattleRegion region = new BattleRegion("battle-2", 0, 0, 128, 20,
                BattleRegion.Terrain.HILLS, BattleRegion.Engagement.INTERCEPTION);
        region.registerForce("army-b");
        assertEquals(BattleRegion.BoundaryState.RETREATING, region.observe("army-b", 129, 0, 100));
        assertEquals(BattleRegion.BoundaryState.INSIDE, region.observe("army-b", 0, 0, 119));
        assertEquals(0, region.remainingWithdrawalTicks("army-b"));
        assertEquals(BattleRegion.BoundaryState.RETREATING, region.observe("army-b", 129, 0, 120));
    }

    @Test
    void snapshotRestoresBoundaryProgressWithoutResettingTimer() {
        BattleRegion region = new BattleRegion("battle-3", 10, 10, 64, 30,
                BattleRegion.Terrain.RIVER_CROSSING, BattleRegion.Engagement.RELIEF);
        region.registerForce("army-c");
        region.observe("army-c", 100, 100, 200);
        region.observe("army-c", 100, 100, 215);

        BattleRegion restored = BattleRegion.restore(region.snapshot());
        assertEquals(BattleRegion.BoundaryState.RETREATING, restored.stateOf("army-c"));
        assertEquals(15, restored.remainingWithdrawalTicks("army-c"));
        assertEquals(BattleRegion.BoundaryState.WITHDRAWN, restored.observe("army-c", 100, 100, 230));
    }

    @Test
    void invalidGeometryAndTimeAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> new BattleRegion(
                "bad", 0, 0, Double.NaN, 10, BattleRegion.Terrain.PLAINS, BattleRegion.Engagement.FIELD));
        BattleRegion region = new BattleRegion("battle-4", 0, 0, 64, 10,
                BattleRegion.Terrain.PLAINS, BattleRegion.Engagement.FIELD);
        region.registerForce("army-d");
        assertThrows(IllegalArgumentException.class, () -> region.observe("army-d", Double.NaN, 0, 1));
        assertEquals(BattleRegion.BoundaryState.RETREATING, region.observe("army-d", 100, 0, 10));
        assertThrows(IllegalArgumentException.class, () -> region.observe("army-d", 100, 0, 9));
    }
}
