package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LeadershipTest {
    @Test
    void appointedCommanderAddsBoundedAuraAndRankBonus() {
        assertEquals(0.0D, Leadership.aura(0, false, false, 0));
        assertEquals(12.0D, Leadership.aura(0, true, false, 0));
        assertEquals(19.0D, Leadership.aura(0, true, true, 2));
        assertEquals(Leadership.MAX_AURA,
                Leadership.aura(1000, true, true, 10));
    }

    @Test
    void commandCapacityGrowsWithHeroAndLeadershipRank() {
        assertEquals(Leadership.BASE_COMMAND_CAPACITY,
                Leadership.commandCapacity(false, 0));
        assertEquals(Leadership.BASE_COMMAND_CAPACITY + Leadership.HERO_COMMAND_CAPACITY
                        + 3 * Leadership.RANK_COMMAND_CAPACITY,
                Leadership.commandCapacity(true, 3));
        assertEquals(Leadership.commandCapacity(true, 10),
                Leadership.commandCapacity(true, 100),
                "rank must be clamped to the supported cap");
    }

    @Test
    void moraleMultiplierIsBoundedBySupportedLeadershipRank() {
        assertEquals(1.0D, Leadership.moraleMultiplier(false, 0));
        assertEquals(1.16D, Leadership.moraleMultiplier(true, 3), 1.0E-9);
        assertEquals(Leadership.moraleMultiplier(true, 10),
                Leadership.moraleMultiplier(true, 100), 1.0E-9);
    }
}
