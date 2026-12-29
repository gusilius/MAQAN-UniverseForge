package dev.worldforge.troops;

import java.util.Locale;

/**
 * Formation-relative movement policy. Coordinates are projected onto the squad's
 * forward axis; this policy never depends on optional combat/animation mods.
 */
public final class FormationFrontlinePolicy {
    private FormationFrontlinePolicy() {}

    public static boolean isRearSupportRole(String role) {
        if (role == null) return false;
        return switch (role.trim().toLowerCase(Locale.ROOT).replace('-', '_').replace(' ', '_')) {
            case "archer", "ranged", "crossbowman", "gunner", "mage", "spellcaster",
                    "wizard", "support", "healer", "priest" -> true;
            default -> false;
        };
    }

    /** True when a rear-line participant may close distance without crossing the frontline. */
    public static boolean mayAdvanceToTarget(String role,
                                             double squadCenterX, double squadCenterZ, double squadYaw,
                                             double memberX, double memberZ,
                                             double targetX, double targetZ,
                                             double clearance) {
        if (!isRearSupportRole(role)) return true;
        if (!Double.isFinite(squadCenterX) || !Double.isFinite(squadCenterZ)
                || !Double.isFinite(squadYaw) || !Double.isFinite(memberX)
                || !Double.isFinite(memberZ) || !Double.isFinite(targetX)
                || !Double.isFinite(targetZ) || !Double.isFinite(clearance) || clearance < 0.0D)
            return false;
        // Minecraft yaw 0 faces +Z; positive yaw turns toward -X.
        double radians = Math.toRadians(squadYaw);
        double forwardX = -Math.sin(radians);
        double forwardZ = Math.cos(radians);
        double memberForward = (memberX - squadCenterX) * forwardX
                + (memberZ - squadCenterZ) * forwardZ;
        double targetForward = (targetX - squadCenterX) * forwardX
                + (targetZ - squadCenterZ) * forwardZ;
        return targetForward <= memberForward + clearance;
    }
}
