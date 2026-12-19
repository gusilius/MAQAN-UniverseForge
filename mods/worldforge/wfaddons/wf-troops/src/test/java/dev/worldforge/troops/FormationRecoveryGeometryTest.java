package dev.worldforge.troops;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class FormationRecoveryGeometryTest {
    @Test
    void producesBoundedDetoursWithoutChangingFrontOrientation() {
        List<double[]> eastFacing = FormationRecoveryGeometry.candidates(10.0, 20.0, 90.0);
        assertEquals(6, eastFacing.size());
        assertEquals(2.2D, eastFacing.get(0)[0] - 10.0, 1.0e-9);
        assertEquals(0.0D, eastFacing.get(0)[1] - 20.0, 1.0e-9);
        assertEquals(2.2D, Math.hypot(eastFacing.get(2)[0] - 10.0,
                eastFacing.get(2)[1] - 20.0), 1.0e-9);
    }

    @Test
    void invalidInputsProduceNoDetours() {
        assertTrue(FormationRecoveryGeometry.candidates(Double.NaN, 0.0, 0.0).isEmpty());
        assertTrue(FormationRecoveryGeometry.candidates(0.0, 0.0, Double.POSITIVE_INFINITY).isEmpty());
    }

    @Test
    void eachCandidateIsIndependentAndDoesNotMutateTheAnchor() {
        double x = 4.5, z = -8.5, yaw = 35.0;
        List<double[]> points = FormationRecoveryGeometry.candidates(x, z, yaw);
        points.get(0)[0] = 999.0;
        assertEquals(x, 4.5);
        assertEquals(z, -8.5);
        assertNotEquals(999.0, points.get(1)[0]);
    }
}
