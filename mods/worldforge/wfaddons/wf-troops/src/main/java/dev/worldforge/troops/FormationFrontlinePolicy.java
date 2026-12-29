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


    public record RotationCandidate(String id, double x, double z, double healthFraction) {}

    /** A frontline member rotates out only below the configured health fraction. */
    public static boolean shouldRotateOut(double healthFraction, double threshold) {
        return Double.isFinite(healthFraction) && Double.isFinite(threshold)
                && threshold > 0.0D && threshold < 1.0D
                && healthFraction >= 0.0D && healthFraction <= threshold;
    }

    /**
     * Select the nearest healthy reserve behind the wounded member in squad-local
     * coordinates. Returns null rather than pulling a flank/front fighter out of position.
     */
    public static RotationCandidate nearestRearReserve(double squadYaw,
                                                        double woundedX, double woundedZ,
                                                        double woundedHealth,
                                                        java.util.List<RotationCandidate> candidates,
                                                        double minimumHealth) {
        if (!Double.isFinite(squadYaw) || !Double.isFinite(woundedX) || !Double.isFinite(woundedZ)
                || !Double.isFinite(woundedHealth) || candidates == null
                || !Double.isFinite(minimumHealth)) return null;
        double radians = Math.toRadians(squadYaw);
        double forwardX = -Math.sin(radians), forwardZ = Math.cos(radians);
        RotationCandidate best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (RotationCandidate candidate : candidates) {
            if (candidate == null || candidate.id() == null || candidate.id().isBlank()
                    || !Double.isFinite(candidate.x()) || !Double.isFinite(candidate.z())
                    || !Double.isFinite(candidate.healthFraction())
                    || candidate.healthFraction() < minimumHealth) continue;
            double dx = candidate.x() - woundedX, dz = candidate.z() - woundedZ;
            double forward = dx * forwardX + dz * forwardZ;
            if (forward >= -0.75D) continue;
            double distance = dx * dx + dz * dz;
            if (distance < bestDistance) { best = candidate; bestDistance = distance; }
        }
        return best;
    }


    /** Prevents mass routing: only frontline members with a ready reserve may auto-rotate. */
    public static boolean shouldAutoRotate(double healthFraction, double threshold,
                                           boolean frontlineRole, boolean reserveAvailable,
                                           boolean anotherMemberAlreadyRotating) {
        return frontlineRole && reserveAvailable && !anotherMemberAlreadyRotating
                && shouldRotateOut(healthFraction, threshold);
    }

    public enum WoundedRetreatMode { AUTO, OFF, MANUAL }
    public static WoundedRetreatMode woundedRetreatMode(String raw) {
        if (raw == null || raw.isBlank()) return WoundedRetreatMode.AUTO;
        try { return WoundedRetreatMode.valueOf(raw.trim().toUpperCase(Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { return WoundedRetreatMode.AUTO; }
    }


}
