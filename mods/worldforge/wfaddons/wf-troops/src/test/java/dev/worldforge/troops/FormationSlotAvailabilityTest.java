package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

class FormationSlotAvailabilityTest {
    @Test
    void unavailableSlotDoesNotCompactLaterRosterSlots() {
        java.util.List<double[]> positions = Arrays.asList(
                new double[]{10.5, 20.5},
                null,
                new double[]{14.5, 20.5});

        assertTrue(FormationSlotAvailability.usable(positions.get(0)));
        assertFalse(FormationSlotAvailability.usable(positions.get(1)));
        assertTrue(FormationSlotAvailability.usable(positions.get(2)));
        assertEquals(2, positions.indexOf(positions.get(2)));
    }

    @Test
    void assignedSlotNeverCompactsOrReassignsAnUnavailablePosition() {
        java.util.List<double[]> positions = Arrays.asList(
                new double[]{1.5, 2.5}, null, new double[]{5.5, 6.5});

        assertArrayEquals(new double[]{1.5, 2.5}, FormationSlotAvailability.assignedSlot(0, positions));
        assertNull(FormationSlotAvailability.assignedSlot(1, positions));
        assertArrayEquals(new double[]{5.5, 6.5}, FormationSlotAvailability.assignedSlot(2, positions));
        assertNull(FormationSlotAvailability.assignedSlot(3, positions));
        assertNull(FormationSlotAvailability.assignedSlot(-1, positions));
    }

    @Test
    void acceptsResolvedSlotWithFeetHeightAndRejectsNonFiniteHeight() {
        assertTrue(FormationSlotAvailability.usable(new double[]{10.5, 20.5, 64.0}));
        assertFalse(FormationSlotAvailability.usable(new double[]{10.5, 20.5, Double.NaN}));
        assertFalse(FormationSlotAvailability.usable(new double[]{10.5, 20.5, Double.POSITIVE_INFINITY}));
    }

    @Test
    void rejectsMissingAndNonFiniteDestinations() {
        assertFalse(FormationSlotAvailability.usable(null));
        assertFalse(FormationSlotAvailability.usable(new double[]{1.0}));
        assertFalse(FormationSlotAvailability.usable(new double[]{Double.NaN, 2.0}));
        assertFalse(FormationSlotAvailability.usable(new double[]{1.0, Double.POSITIVE_INFINITY}));
        assertTrue(FormationSlotAvailability.usable(new double[]{-12.5, 44.25}));
    }
}
