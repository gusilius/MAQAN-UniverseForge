package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FormationAssignmentTest {
    @Test
    void assignmentHandlesMissingAndMalformedCurrentPositions() {
        List<String> roles = List.of("ranged", "melee", "cavalry");
        List<Formations.Slot> slots = Formations.slots(Formations.Type.LINE, 3, 1.7);

        int[] assignment = Formations.assign(roles, slots,
                java.util.Arrays.asList(new double[]{Double.NaN}, null));

        assertEquals(3, assignment.length);
        assertEquals(3, java.util.Arrays.stream(assignment).distinct().count());
        for (int slot : assignment) assertTrue(slot >= 0 && slot < slots.size());
    }

    @Test
    void assignmentRejectsInsufficientOrInvalidSlotsBeforeSorting() {
        assertThrows(IllegalArgumentException.class,
                () -> Formations.assign(List.of("melee", "ranged"),
                        List.of(new Formations.Slot(0, 0)), null));
        assertThrows(IllegalArgumentException.class,
                () -> Formations.assign(List.of("melee"),
                        List.of(new Formations.Slot(Double.NaN, 0)), null));
    }

    @Test
    void assignmentTreatsNullAndUnknownRolesAsGeneral() {
        int[] assignment = Formations.assign(
                java.util.Arrays.asList(null, "unknown", " RANGED "),
                Formations.slots(Formations.Type.LINE, 3, 1.7), null);

        assertEquals(3, assignment.length);
        assertEquals(3, java.util.Arrays.stream(assignment).distinct().count());
    }
}
