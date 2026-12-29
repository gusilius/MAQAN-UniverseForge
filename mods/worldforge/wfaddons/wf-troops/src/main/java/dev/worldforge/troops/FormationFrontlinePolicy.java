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
    /**
     * True when a living formation ally physically occupies the narrow XZ corridor
     * from a rear-line member to its target. Distances are measured in world blocks;
     * vertical separation is deliberately ignored because ranged attacks can pass
     * over a ground-line ally and callers may apply their own height/line-of-sight rules.
     */
    public static boolean allyBlocksAdvance(double memberX, double memberZ,
                                            double targetX, double targetZ,
                                            double allyX, double allyZ,
                                            double corridorHalfWidth, double endClearance) {
        if (!Double.isFinite(memberX) || !Double.isFinite(memberZ)
                || !Double.isFinite(targetX) || !Double.isFinite(targetZ)
                || !Double.isFinite(allyX) || !Double.isFinite(allyZ)
                || !Double.isFinite(corridorHalfWidth) || corridorHalfWidth < 0.0D
                || !Double.isFinite(endClearance) || endClearance < 0.0D) return false;
        double dx = targetX - memberX;
        double dz = targetZ - memberZ;
        double lengthSq = dx * dx + dz * dz;
        if (lengthSq < 1.0E-6D) return false;
        double length = Math.sqrt(lengthSq);
        double projection = ((allyX - memberX) * dx + (allyZ - memberZ) * dz) / length;
        if (projection <= endClearance || projection >= length - endClearance) return false;
        double crossTrack = Math.abs((allyX - memberX) * dz - (allyZ - memberZ) * dx) / length;
        return crossTrack <= corridorHalfWidth;
    }

    public enum CombatMode { AUTO, RANGED, MELEE }

    /** AUTO falls back to melee at contact range or when a tracked ammunition pool is empty. */
    public static boolean shouldUseMelee(CombatMode mode, boolean rangedCapable,
                                         double distanceSquared, double meleeReach,
                                         boolean ammunitionTracked, int ammunitionRemaining) {
        if (!rangedCapable) return true;
        if (mode == CombatMode.MELEE) return true;
        if (mode == CombatMode.RANGED) return false;
        if (!Double.isFinite(distanceSquared) || distanceSquared < 0.0D
                || !Double.isFinite(meleeReach) || meleeReach < 0.0D) return false;
        return distanceSquared <= Math.pow(meleeReach + 1.25D, 2.0D)
                || (ammunitionTracked && ammunitionRemaining <= 0);
    }

    public static CombatMode combatMode(String raw) {
        if (raw == null || raw.isBlank()) return CombatMode.AUTO;
        try { return CombatMode.valueOf(raw.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { return CombatMode.AUTO; }
    }


}
