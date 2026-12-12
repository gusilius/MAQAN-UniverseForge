package dev.worldforge.troops;

/**
 * Validates a resolved world destination without changing its roster/formation index.
 * A null slot means that bounded placement could not find a safe position in loaded chunks.
 */
public final class FormationSlotAvailability {
    private FormationSlotAvailability() {}

    public static boolean usable(double[] position) {
        return position != null && position.length >= 2
                && Double.isFinite(position[0]) && Double.isFinite(position[1]);
    }
}
