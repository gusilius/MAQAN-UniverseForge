package dev.worldforge.mod;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class WorldForgeProvinceContourBuilderTest {
    @Test
    void rectangularProvinceIsReducedToFourStableCorners() {
        short[] labels = {
                7, 7, 7,
                7, 7, 7
        };

        Map<Integer, List<List<WorldForgeProvinceContourBuilder.Point>>> contours =
                WorldForgeProvinceContourBuilder.build(labels, 3, 2);

        assertEquals(1, contours.size());
        List<List<WorldForgeProvinceContourBuilder.Point>> rings = contours.get(7);
        assertNotNull(rings);
        assertEquals(1, rings.size());
        assertEquals(4, rings.get(0).size());
        assertEquals(12.0, Math.abs(signedDoubleArea(rings.get(0))));
    }

    @Test
    void diagonalTouchingCellsRemainTwoIndependentRings() {
        short[] labels = {
                11, 0,
                0, 11
        };

        Map<Integer, List<List<WorldForgeProvinceContourBuilder.Point>>> contours =
                WorldForgeProvinceContourBuilder.build(labels, 2, 2);

        assertEquals(2, contours.get(11).size(),
                "diagonal contact must not merge separate four-connected land pieces");
        for (List<WorldForgeProvinceContourBuilder.Point> ring : contours.get(11)) {
            assertEquals(4, ring.size());
            assertEquals(2.0, Math.abs(signedDoubleArea(ring)));
        }
    }

    @Test
    void inlandWaterHoleProducesAnInnerAndOuterBoundary() {
        short[] labels = {
                3, 3, 3,
                3, 0, 3,
                3, 3, 3
        };

        Map<Integer, List<List<WorldForgeProvinceContourBuilder.Point>>> contours =
                WorldForgeProvinceContourBuilder.build(labels, 3, 3);

        List<List<WorldForgeProvinceContourBuilder.Point>> rings = contours.get(3);
        assertNotNull(rings);
        assertEquals(2, rings.size(), "province coastline and inland-water edge must both be retained");
        assertEquals(List.of(18.0, 2.0), rings.stream()
                .map(ring -> Math.abs(signedDoubleArea(ring))).sorted().toList());
    }

    @Test
    void adjacentProvinceIdsKeepSeparateStableContours() {
        short[] labels = {
                1, 1, 2, 2,
                1, 1, 2, 2
        };

        Map<Integer, List<List<WorldForgeProvinceContourBuilder.Point>>> contours =
                WorldForgeProvinceContourBuilder.build(labels, 4, 2);

        assertEquals(2, contours.size());
        assertEquals(1, contours.get(1).size());
        assertEquals(1, contours.get(2).size());
        assertEquals(8.0, Math.abs(signedDoubleArea(contours.get(1).get(0))));
        assertEquals(8.0, Math.abs(signedDoubleArea(contours.get(2).get(0))));
    }

    @Test
    void invalidRasterDimensionsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> WorldForgeProvinceContourBuilder.build(new short[3], 2, 2));
        assertThrows(IllegalArgumentException.class,
                () -> WorldForgeProvinceContourBuilder.build(null, 2, 2));
    }

    private static long signedDoubleArea(List<WorldForgeProvinceContourBuilder.Point> ring) {
        long area = 0;
        for (int i = 0; i < ring.size(); i++) {
            var a = ring.get(i);
            var b = ring.get((i + 1) % ring.size());
            area += (long) a.x() * b.z() - (long) b.x() * a.z();
        }
        return area;
    }
}
