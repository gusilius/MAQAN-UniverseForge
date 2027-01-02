package dev.worldforge.troops;

import java.util.ArrayList;
import java.util.List;

/** Deterministic temporary detour candidates; does not mutate canonical slot or formation yaw. */
public final class FormationRecoveryGeometry {
    private FormationRecoveryGeometry() { }

    /** True only when a candidate keeps at least one block of horizontal separation. */
    public static boolean separatedFrom(double[] candidate, List<double[]> reserved) {
        if (candidate == null || candidate.length < 2
                || !Double.isFinite(candidate[0]) || !Double.isFinite(candidate[1])) return false;
        if (reserved == null) return true;
        for (double[] other : reserved) {
            if (other == null || other.length < 2
                    || !Double.isFinite(other[0]) || !Double.isFinite(other[1])) continue;
            double dx = candidate[0] - other[0], dz = candidate[1] - other[1];
            if (dx * dx + dz * dz < 1.0D) return false;
        }
        return true;
    }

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
