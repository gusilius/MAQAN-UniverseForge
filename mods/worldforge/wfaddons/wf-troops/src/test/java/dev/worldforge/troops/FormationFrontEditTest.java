package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FormationFrontEditTest {
    @Test
    void resizingLeftEdgeKeepsRightEdgeFixedAndFacingUnchanged() {
        Formations.Drag drag = Formations.drag(2.0D, 4.0D, 12.0D, 4.0D,
                20, 1.7D, 0.0D);
        Formations.FrontEdit initial = Formations.frontEdit(2.0D, 4.0D, 12.0D, 4.0D,
                20, 1.7D, drag.yaw());

        Formations.FrontEdit resized = Formations.resizeFront(initial, 0.0D, 4.0D,
                true, 20, 1.7D);

        assertEquals(0.0D, resized.leftX(), 1.0e-8D);
        assertEquals(4.0D, resized.leftZ(), 1.0e-8D);
        assertEquals(12.0D, resized.rightX(), 1.0e-8D);
        assertEquals(4.0D, resized.rightZ(), 1.0e-8D);
        assertEquals(initial.yaw(), resized.yaw(), 1.0e-8D);
        assertEquals(8, resized.columns());
        assertEquals(6.0D, resized.centerX(), 1.0e-8D);
    }

    @Test
    void resizingRightEdgeKeepsLeftEdgeFixed() {
        Formations.Drag drag = Formations.drag(2.0D, 4.0D, 12.0D, 4.0D,
                20, 1.7D, 0.0D);
        Formations.FrontEdit initial = Formations.frontEdit(2.0D, 4.0D, 12.0D, 4.0D,
                20, 1.7D, drag.yaw());

        Formations.FrontEdit resized = Formations.resizeFront(initial, 15.0D, 4.0D,
                false, 20, 1.7D);

        assertEquals(2.0D, resized.leftX(), 1.0e-8D);
        assertEquals(4.0D, resized.leftZ(), 1.0e-8D);
        assertEquals(15.0D, resized.rightX(), 1.0e-8D);
        assertEquals(4.0D, resized.rightZ(), 1.0e-8D);
        assertEquals(initial.yaw(), resized.yaw(), 1.0e-8D);
    }

    @Test
    void independentSpacingScalesLateralAndRankAxesSeparately() {
        List<Formations.Slot> base = Formations.slots(Formations.Type.LINE, 12, 1.0D, 4, 1.0D);
        List<Formations.Slot> adjusted = Formations.slotsWithSpacing(
                Formations.Type.LINE, 12, 2.0D, 3.0D, 4, 1.5D);

        assertEquals(base.size(), adjusted.size());
        for (int i = 0; i < base.size(); i++) {
            assertEquals(base.get(i).x() * 2.0D, adjusted.get(i).x(), 1.0e-8D);
            assertEquals(base.get(i).z() * 4.5D, adjusted.get(i).z(), 1.0e-8D);
        }
    }

    @Test
    void exactFrontSpanScalesOnlyLateralAxis() {
        List<Formations.Slot> adjusted = Formations.slotsWithSpacing(
                Formations.Type.LINE, 8, 1.7D, 2.0D, 4, 1.5D, 12.0D);
        double minX = adjusted.stream().mapToDouble(Formations.Slot::x).min().orElseThrow();
        double maxX = adjusted.stream().mapToDouble(Formations.Slot::x).max().orElseThrow();
        double minZ = adjusted.stream().mapToDouble(Formations.Slot::z).min().orElseThrow();
        double maxZ = adjusted.stream().mapToDouble(Formations.Slot::z).max().orElseThrow();
        assertEquals(12.0D, maxX - minX, 1.0e-8D);
        assertEquals(6.0D, maxZ - minZ, 1.0e-8D);
    }

    @Test
    void frontAndSpacingHelpersRejectInvalidInputs() {
        assertThrows(IllegalArgumentException.class,
                () -> Formations.frontEdit(Double.NaN, 0, 1, 0, 4, 1.7D, 0));
        assertThrows(IllegalArgumentException.class,
                () -> Formations.resizeFront(null, 0, 0, true, 4, 1.7D));
        assertThrows(IllegalArgumentException.class,
                () -> Formations.slotsWithSpacing(Formations.Type.LINE, 4,
                        Double.NaN, 1.0D, 2, 1.0D));
        assertThrows(IllegalArgumentException.class,
                () -> Formations.slotsWithSpacing(Formations.Type.LINE, 4,
                        1.7D, 1.7D, 2, 1.0D, Double.NaN));
    }
}
