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
            assertEquals(100.0D - slots.get(i).x(), north.get(i)[0], 1.0e-8D);
            assertEquals(200.0D + slots.get(i).z(), north.get(i)[1], 1.0e-8D);
            assertEquals(100.0D + slots.get(i).x(), south.get(i)[0], 1.0e-8D);
            assertEquals(200.0D - slots.get(i).z(), south.get(i)[1], 1.0e-8D);
        }
    }

    @Test
    void totalWarDragControlsFrontWidthAndKeepsTheDraggedLineCentered() {
        Formations.Drag drag = Formations.drag(2.0D, 4.0D, 12.0D, 4.0D,
                30, 1.7D, 0.0D);
        assertEquals(7.0D, drag.centerX(), 1.0e-9D);
        assertEquals(4.0D, drag.centerZ(), 1.0e-9D);
        assertEquals(6, drag.columns());

        List<Formations.Slot> slots = Formations.slots(Formations.Type.LINE,
                30, 1.7D, drag.columns());
        assertEquals(30, slots.size());
        assertEquals(6, slots.stream().filter(slot -> Math.abs(slot.z() - slots.get(0).z()) < 1.0e-9D).count());
        List<double[]> world = Formations.place(slots, drag.centerX(), drag.centerZ(), drag.yaw());
        double minX = world.stream().mapToDouble(point -> point[0]).min().orElseThrow();
        double maxX = world.stream().mapToDouble(point -> point[0]).max().orElseThrow();
        assertEquals(8.5D, maxX - minX, 1.0e-8D,
                "front-rank width must match the exact slot spacing sent to the server");
        assertEquals(7.0D, (minX + maxX) * 0.5D, 1.0e-8D,
                "the front rank must remain centered on the drag line");
    }

    @Test
    void totalWarDragUsesFallbackFacingForClickAndRejectsInvalidGeometry() {
        Formations.Drag click = Formations.drag(3, 8, 3.2D, 8.1D, 10, 1.7D, 45D);
        assertEquals(3.0D, click.centerX(), 1.0e-9D);
        assertEquals(8.0D, click.centerZ(), 1.0e-9D);
        assertEquals(45D, click.yaw(), 1.0e-9D);
        assertEquals(1, click.columns());
        assertThrows(IllegalArgumentException.class,
                () -> Formations.drag(0, 0, 1, 1, 0, 1.7D, 0));
    }

    @Test
    void dragWidthScalesEveryFormationWithoutChangingSlotCount() {
        int count = 32;
        int columns = 11;
        double spacing = 1.7D;
        for (Formations.Type type : Formations.Type.values()) {
            List<Formations.Slot> slots = Formations.slots(type, count, spacing, columns);
            assertEquals(count, slots.size(), type.name());
            double minX = slots.stream().mapToDouble(Formations.Slot::x).min().orElseThrow();
            double maxX = slots.stream().mapToDouble(Formations.Slot::x).max().orElseThrow();
            assertEquals((columns - 1) * spacing, maxX - minX, 1.0e-7D,
                    type + " must use the requested RMB frontage");
            assertEquals(0.0D, (minX + maxX) * 0.5D, 1.0e-7D,
                    type + " must stay centered on the drag axis");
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
    @Test
    void frontlineRotationCanAtomicallyExchangeOnlyTheTwoCanonicalSlots() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "line", List.of("front", "reserve", "other"));
        Squads.MemberRef front = new Squads.MemberRef(Squads.MemberKind.TROOP, "front");
        Squads.MemberRef reserve = new Squads.MemberRef(Squads.MemberKind.TROOP, "reserve");
        Squads.MemberRef other = new Squads.MemberRef(Squads.MemberKind.TROOP, "other");
        int frontSlot = squads.ensureFormationSlot(squad.id, front);
        int reserveSlot = squads.ensureFormationSlot(squad.id, reserve);
        int otherSlot = squads.ensureFormationSlot(squad.id, other);

        assertTrue(squads.swapFormationSlots(squad.id, front, reserve));

        assertEquals(reserveSlot, squads.formationSlot(squad.id, front));
        assertEquals(frontSlot, squads.formationSlot(squad.id, reserve));
        assertEquals(otherSlot, squads.formationSlot(squad.id, other));
        assertFalse(squads.swapFormationSlots(squad.id, front, front));
    }

    @Test
    void frontlineRotationRejectsForeignOrTransientMembersWithoutMutatingSlots() {
        Squads squads = new Squads();
        Squads.Squad squad = squads.create("owner", "line", List.of("front", "reserve"));
        Squads.MemberRef front = new Squads.MemberRef(Squads.MemberKind.TROOP, "front");
        Squads.MemberRef reserve = new Squads.MemberRef(Squads.MemberKind.TROOP, "reserve");
        Squads.MemberRef foreign = new Squads.MemberRef(Squads.MemberKind.TROOP, "foreign");
        int frontSlot = squads.ensureFormationSlot(squad.id, front);
        int reserveSlot = squads.ensureFormationSlot(squad.id, reserve);

        assertFalse(squads.swapFormationSlots(squad.id, front, foreign));
        assertEquals(frontSlot, squads.formationSlot(squad.id, front));
        assertEquals(reserveSlot, squads.formationSlot(squad.id, reserve));
    }


}
