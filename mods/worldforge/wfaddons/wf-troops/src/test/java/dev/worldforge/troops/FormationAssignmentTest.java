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
    void allFormationLayoutsProduceFiniteDistinctSlotsAtConfiguredSpacing() {
        for (Formations.Type type : Formations.Type.values()) {
            List<Formations.Slot> compact = Formations.slots(type, 24, 1.35D);
            List<Formations.Slot> loose = Formations.slots(type, 24, 2.15D);
            assertEquals(24, compact.size(), type.name());
            assertEquals(24, loose.size(), type.name());
            java.util.Set<String> unique = new java.util.HashSet<>();
            for (Formations.Slot slot : compact) {
                assertTrue(Double.isFinite(slot.x()) && Double.isFinite(slot.z()), type.name());
                assertTrue(unique.add(slot.x() + ":" + slot.z()), type.name() + " duplicate slot");
            }
            double compactExtent = compact.stream().mapToDouble(slot -> Math.hypot(slot.x(), slot.z())).max().orElse(0);
            double looseExtent = loose.stream().mapToDouble(slot -> Math.hypot(slot.x(), slot.z())).max().orElse(0);
            assertTrue(looseExtent >= compactExtent, type.name() + " spacing should not shrink footprint");
        }
    }

    @Test
    void placementUsesRequestedFacingAndPreservesSlotCount() {
        List<Formations.Slot> slots = Formations.slots(Formations.Type.LINE, 5, 1.7D);
        List<double[]> north = Formations.place(slots, 100.0D, 200.0D, 0.0D);
        List<double[]> south = Formations.place(slots, 100.0D, 200.0D, 180.0D);
        assertEquals(5, north.size());
        assertEquals(5, south.size());
        for (int i = 0; i < slots.size(); i++) {
            assertEquals(100.0D + slots.get(i).x(), north.get(i)[0], 1.0e-8D);
            assertEquals(200.0D + slots.get(i).z(), north.get(i)[1], 1.0e-8D);
            assertEquals(100.0D - slots.get(i).x(), south.get(i)[0], 1.0e-8D);
            assertEquals(200.0D - slots.get(i).z(), south.get(i)[1], 1.0e-8D);
        }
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
