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



    public record CoverPoint(double x, double z) {}

    /**
     * Computes a bounded interception point between a threatened rear-line unit
     * and its hostile. The defender never receives the hostile's position as a
     * destination, preventing this policy from becoming an unbounded chase order.
     */
    public static CoverPoint medicalCoverPoint(double healerX, double healerZ,
                                               double hostileX, double hostileZ,
                                               double defenderX, double defenderZ,
                                               double standOff, double maxDefenderTravel) {
        if (!Double.isFinite(healerX) || !Double.isFinite(healerZ)
                || !Double.isFinite(hostileX) || !Double.isFinite(hostileZ)
                || !Double.isFinite(defenderX) || !Double.isFinite(defenderZ)
                || !Double.isFinite(standOff) || !Double.isFinite(maxDefenderTravel)
                || standOff < 0.5D || maxDefenderTravel <= 0.0D) return null;
        double dx = hostileX - healerX, dz = hostileZ - healerZ;
        double length = Math.sqrt(dx * dx + dz * dz);
        if (!Double.isFinite(length) || length < 1.0D) return null;
        double ux = dx / length, uz = dz / length;
        // Intersect the healer-hostile segment with the defender's movement-radius
        // circle. Clamping the desired point toward the defender directly would move
        // the result off the segment and could place the defender beside the threat.
        double defenderAlong = (defenderX - healerX) * ux + (defenderZ - healerZ) * uz;
        double perpendicularX = defenderX - (healerX + ux * defenderAlong);
        double perpendicularZ = defenderZ - (healerZ + uz * defenderAlong);
        double perpendicularSquared = perpendicularX * perpendicularX + perpendicularZ * perpendicularZ;
        double travelSquared = maxDefenderTravel * maxDefenderTravel;
        if (!Double.isFinite(perpendicularSquared) || perpendicularSquared > travelSquared) return null;
        double reachableHalf = Math.sqrt(Math.max(0.0D, travelSquared - perpendicularSquared));
        double minimumAlong = Math.max(0.25D, defenderAlong - reachableHalf);
        double maximumAlong = Math.min(length - 0.25D, defenderAlong + reachableHalf);
        if (minimumAlong > maximumAlong) return null;
        double desiredAlong = Math.max(0.5D, length - standOff);
        double selectedAlong = Math.max(minimumAlong, Math.min(maximumAlong, desiredAlong));
        return new CoverPoint(healerX + ux * selectedAlong, healerZ + uz * selectedAlong);
    }

    /** A cover lease is eligible only while threat is live and both entities remain valid. */
    public static boolean mayMaintainMedicalCover(boolean threatActive, boolean sameSquad,
                                                   boolean sameDimension, boolean defenderHealthy,
                                                   boolean defenderAlreadyClaimed,
                                                   boolean defenderHasOwnEngagement) {
        return threatActive && sameSquad && sameDimension && defenderHealthy
                && !defenderAlreadyClaimed && !defenderHasOwnEngagement;
    }


    public record CoverCandidate(String id, double x, double z, double healthFraction,
                                 boolean frontlineRole, boolean alreadyClaimed,
                                 boolean engaged, boolean loaded, boolean sameDimension) {}

    /** Selects the nearest safe frontline candidate; invalid/unloaded candidates are ignored. */
    public static CoverCandidate selectMedicalCoverDefender(double healerX, double healerZ,
                                                              java.util.List<CoverCandidate> candidates,
                                                              double minimumHealth,
                                                              double maximumDistance) {
        if (!Double.isFinite(healerX) || !Double.isFinite(healerZ)
                || !Double.isFinite(minimumHealth) || !Double.isFinite(maximumDistance)
                || minimumHealth < 0.0D || minimumHealth > 1.0D || maximumDistance <= 0.0D
                || candidates == null) return null;
        CoverCandidate best = null;
        double bestDistance = maximumDistance * maximumDistance;
        for (CoverCandidate candidate : candidates) {
            if (candidate == null || candidate.id() == null || candidate.id().isBlank()
                    || !candidate.loaded() || !candidate.sameDimension()
                    || !candidate.frontlineRole() || candidate.alreadyClaimed() || candidate.engaged()
                    || !Double.isFinite(candidate.x()) || !Double.isFinite(candidate.z())
                    || !Double.isFinite(candidate.healthFraction())
                    || candidate.healthFraction() < minimumHealth || candidate.healthFraction() > 1.0D) continue;
            double dx = candidate.x() - healerX, dz = candidate.z() - healerZ;
            double distance = dx * dx + dz * dz;
            if (distance < bestDistance) {
                best = candidate;
                bestDistance = distance;
            }
        }
        return best;
    }

}
