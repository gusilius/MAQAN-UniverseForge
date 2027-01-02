package dev.worldforge.settle;

import dev.worldforge.settle.mc.Blueprints;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class BlueprintAnchorTest {
    @Test
    void evenAndOddDimensionsUseTheSameCenterConvention() {
        assertEquals(10, Blueprints.anchorMin(12, 4));
        assertEquals(11, Blueprints.anchorMin(12, 3));
        assertEquals(-2, Blueprints.anchorMin(0, 4));
        assertEquals(-1, Blueprints.anchorMin(0, 3));
    }

    @Test
    void rotatedRectangularFootprintsRemainCenteredOnTheSameHitBlock() {
        int centerX = 37, centerZ = -19;
        int sx = 7, sz = 4;
        int minX0 = Blueprints.anchorMin(centerX, sx);
        int minZ0 = Blueprints.anchorMin(centerZ, sz);

        // A quarter-turn swaps the footprint dimensions, not its chosen center cell.
        int minX90 = Blueprints.anchorMin(centerX, sz);
        int minZ90 = Blueprints.anchorMin(centerZ, sx);
        assertEquals(centerX, minX0 + sx / 2);
        assertEquals(centerZ, minZ0 + sz / 2);
        assertEquals(centerX, minX90 + sz / 2);
        assertEquals(centerZ, minZ90 + sx / 2);
    }

    @Test
    void invalidDimensionsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> Blueprints.anchorMin(0, 0));
        assertThrows(IllegalArgumentException.class, () -> Blueprints.anchorMin(0, -1));
    }
}
