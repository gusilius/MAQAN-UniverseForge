package dev.worldforge.troops;

/**
 * Pure formation-relative combat bounds shared by participant adapters.
 * The anchor is a member's assigned slot, not its current facing or moving target.
 */
public final class FormationCombatBounds {
    private FormationCombatBounds() {}

    public static double engagementRadius(String role) {
        if (role == null) return 8.0D;
        return switch (role.trim().toLowerCase(java.util.Locale.ROOT).replace('-', '_').replace(' ', '_')) {
            case "archer", "ranged", "crossbowman", "gunner", "mage", "spellcaster", "wizard" -> 12.0D;
            case "cavalry", "mounted", "horseman", "scout" -> 14.0D;
            case "siege", "artillery", "engineer" -> 10.0D;
            default -> 8.0D;
        };
    }

    public static boolean withinEngagementArea(double anchorX, double anchorZ,
                                               double targetX, double targetZ, double radius) {
        if (!Double.isFinite(anchorX) || !Double.isFinite(anchorZ)
                || !Double.isFinite(targetX) || !Double.isFinite(targetZ)
                || !Double.isFinite(radius) || radius < 0.0D) return false;
        double dx = targetX - anchorX;
        double dz = targetZ - anchorZ;
        return dx * dx + dz * dz <= radius * radius;
    }

    public static boolean memberOutsideArea(double anchorX, double anchorZ,
                                            double memberX, double memberZ, double radius) {
        return !withinEngagementArea(anchorX, anchorZ, memberX, memberZ, radius);
    }
}
