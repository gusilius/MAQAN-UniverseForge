package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ProjectionTest {
    private static double[] viewProjection(double yaw, double pitch) {
        return Projection.mul(Projection.perspective(70.0D, 16.0D / 9.0D, 0.05D, 1000.0D),
                Projection.view(yaw, pitch));
    }

    @Test
    void centerRayFollowsCameraHeading() {
        double[] inverse = Projection.invert(viewProjection(0.0D, 0.0D));
        double[] ray = Projection.ray(inverse, 960.0D, 540.0D, 1920, 1080);
        assertEquals(0.0D, ray[0], 1.0e-6D);
        assertEquals(0.0D, ray[1], 1.0e-6D);
        assertEquals(1.0D, ray[2], 1.0e-6D);
    }

    @Test
    void centerRayRotatesWithYawAndPitch() {
        double[] yawed = Projection.ray(Projection.invert(viewProjection(90.0D, 0.0D)),
                960.0D, 540.0D, 1920, 1080);
        assertEquals(-1.0D, yawed[0], 1.0e-6D);
        assertEquals(0.0D, yawed[1], 1.0e-6D);
        assertEquals(0.0D, yawed[2], 1.0e-6D);

        double[] pitched = Projection.ray(Projection.invert(viewProjection(0.0D, 30.0D)),
                960.0D, 540.0D, 1920, 1080);
        assertEquals(0.0D, pitched[0], 1.0e-6D);
        assertEquals(-0.5D, pitched[1], 1.0e-6D);
        assertEquals(Math.sqrt(3.0D) / 2.0D, pitched[2], 1.0e-6D);
    }

    @Test
    void screenRightUsesCameraRightAxisAtZeroYaw() {
        double[] ray = Projection.ray(Projection.invert(viewProjection(0.0D, 0.0D)),
                1440.0D, 540.0D, 1920, 1080);
        assertTrue(ray[0] < 0.0D, "screen-right must point toward negative world X at yaw zero");
        assertEquals(0.0D, ray[1], 1.0e-6D);
        assertTrue(ray[2] > 0.0D);
    }

    @Test
    void rendererCameraAxesProduceTheExpectedCursorRay() {
        // At yaw 0 Minecraft's camera-left axis is -X, up is +Y and look is +Z.
        double[] view = Projection.viewFromCameraAxes(
                -1, 0, 0, 0, 1, 0, 0, 0, 1);
        assertNotNull(view);
        double[] inverse = Projection.invert(Projection.mul(
                Projection.perspective(70.0D, 16.0D / 9.0D, 0.05D, 1000.0D), view));
        double[] center = Projection.ray(inverse, 960, 540, 1920, 1080);
        assertEquals(0.0D, center[0], 1.0e-6D);
        assertEquals(0.0D, center[1], 1.0e-6D);
        assertEquals(1.0D, center[2], 1.0e-6D);
        double[] right = Projection.ray(inverse, 1440, 540, 1920, 1080);
        assertTrue(right[0] < 0.0D, "screen-right must follow the renderer camera's left axis");
    }

    @Test
    void invalidOrSingularCameraMatricesProduceAnInvalidRayInsteadOfNaNPropagation() {
        double[] missing = Projection.ray(null, 10, 10, 100, 100);
        assertTrue(Double.isNaN(missing[0]));
        assertTrue(Double.isNaN(missing[1]));
        assertTrue(Double.isNaN(missing[2]));

        double[] singular = Projection.ray(new double[16], 50, 50, 100, 100);
        assertTrue(Double.isNaN(singular[0]));
        assertTrue(Double.isNaN(singular[1]));
        assertTrue(Double.isNaN(singular[2]));

        double[] invalidViewport = Projection.ray(new double[16], 50, 50, 0, 100);
        assertTrue(Double.isNaN(invalidViewport[0]));
    }

    @Test
    void projectionAndPickingShareTheSameViewportCoordinates() {
        double[] vp = viewProjection(37.0D, 24.0D);
        double[] inverse = Projection.invert(vp);
        double yaw = Math.toRadians(37.0D), pitch = Math.toRadians(24.0D);
        double distance = 48.0D;
        double x = -Math.sin(yaw) * Math.cos(pitch) * distance;
        double y = -Math.sin(pitch) * distance;
        double z = Math.cos(yaw) * Math.cos(pitch) * distance;
        double[] screen = Projection.project(vp, x, y, z, 1920, 1080);
        double[] ray = Projection.ray(inverse, screen[0], screen[1], 1920, 1080);
        assertEquals(x / distance, ray[0], 1.0e-6D);
        assertEquals(y / distance, ray[1], 1.0e-6D);
        assertEquals(z / distance, ray[2], 1.0e-6D);
    }
}
