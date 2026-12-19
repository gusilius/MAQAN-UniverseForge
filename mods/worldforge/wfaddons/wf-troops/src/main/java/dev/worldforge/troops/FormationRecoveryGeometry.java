package dev.worldforge.troops;

import java.util.ArrayList;
import java.util.List;

/** Deterministic temporary detour candidates; does not mutate canonical slot or formation yaw. */
public final class FormationRecoveryGeometry {
    private FormationRecoveryGeometry() { }

    public static List<double[]> candidates(double x, double z, double yawDegrees) {
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(yawDegrees))
            return List.of();
        double forwardX = Math.sin(Math.toRadians(yawDegrees));
        double forwardZ = -Math.cos(Math.toRadians(yawDegrees));
        double sideX = Math.cos(Math.toRadians(yawDegrees));
        double sideZ = Math.sin(Math.toRadians(yawDegrees));
        double[][] offsets = {
                {forwardX * 2.2D, forwardZ * 2.2D},
                {-forwardX * 2.2D, -forwardZ * 2.2D},
                {sideX * 2.2D, sideZ * 2.2D},
                {-sideX * 2.2D, -sideZ * 2.2D},
                {forwardX * 1.6D + sideX * 1.6D, forwardZ * 1.6D + sideZ * 1.6D},
                {forwardX * 1.6D - sideX * 1.6D, forwardZ * 1.6D - sideZ * 1.6D}
        };
        List<double[]> result = new ArrayList<>(offsets.length);
        for (double[] offset : offsets) result.add(new double[]{x + offset[0], z + offset[1]});
        return List.copyOf(result);
    }
}
