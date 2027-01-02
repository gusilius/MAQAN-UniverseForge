package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FormationCombatBoundsTest {
    @Test
    void roleRadiusUsesMaqanDoctrineAndSafeFallbacks() {
        assertEquals(8.0D, FormationCombatBounds.engagementRadius("shieldbearer"));
        assertEquals(8.0D, FormationCombatBounds.engagementRadius("spearman"));
        assertEquals(12.0D, FormationCombatBounds.engagementRadius("archer"));
        assertEquals(12.0D, FormationCombatBounds.engagementRadius("spellcaster"));
        assertEquals(14.0D, FormationCombatBounds.engagementRadius("cavalry"));
        assertEquals(10.0D, FormationCombatBounds.engagementRadius("artillery"));
        assertEquals(8.0D, FormationCombatBounds.engagementRadius(null));
    }

    @Test
    void engagementAreaIsMeasuredFromAssignedFormationPost() {
        assertTrue(FormationCombatBounds.withinEngagementArea(0, 0, 8, 0, 8));
        assertTrue(FormationCombatBounds.withinEngagementArea(0, 0, 5, 5, 8));
        assertFalse(FormationCombatBounds.withinEngagementArea(0, 0, 8.01, 0, 8));
        assertFalse(FormationCombatBounds.memberOutsideArea(0, 0, 7, 0, 8));
        assertTrue(FormationCombatBounds.memberOutsideArea(0, 0, 9, 0, 8));
    }

    @Test
    void invalidCoordinatesAndRadiiFailClosed() {
        assertFalse(FormationCombatBounds.withinEngagementArea(Double.NaN, 0, 0, 0, 8));
        assertFalse(FormationCombatBounds.withinEngagementArea(0, 0, 0, 0, -1));
        assertFalse(FormationCombatBounds.withinEngagementArea(0, 0, Double.POSITIVE_INFINITY, 0, 8));
    }
}
