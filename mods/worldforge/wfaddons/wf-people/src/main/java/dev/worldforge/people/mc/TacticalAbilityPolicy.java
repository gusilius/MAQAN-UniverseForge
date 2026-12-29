package dev.worldforge.people.mc;

/**
 * Shared order/role policy for magic and physical combat decisions.
 * This class is deliberately pure: adapters provide verified spell metadata and world context,
 * while the policy decides whether an action is legal for the current command.
 */
final class TacticalAbilityPolicy {
    enum Kind { OFFENSIVE, CONTROL, HEALING, DEFENSIVE, SUPPORT }
    enum Role { MELEE, RANGED, CAVALRY, SUPPORT, MAGE, SIEGE, UNKNOWN }

    record Context(double healthFraction, int nearbyEnemies, int nearbyAllies,
                   double distanceToTarget, double effectiveRange, boolean targetValid,
                   boolean areaWouldHitAlly) {
        Context {
            healthFraction = Double.isFinite(healthFraction)
                    ? Math.max(0.0D, Math.min(1.0D, healthFraction)) : 1.0D;
            nearbyEnemies = Math.max(0, nearbyEnemies);
            nearbyAllies = Math.max(0, nearbyAllies);
            distanceToTarget = Double.isFinite(distanceToTarget) ? Math.max(0.0D, distanceToTarget) : Double.MAX_VALUE;
            effectiveRange = Double.isFinite(effectiveRange) ? Math.max(0.0D, effectiveRange) : 0.0D;
        }
    }

    private TacticalAbilityPolicy() {}

    static boolean mayUse(Kind kind, String order) {
        if (kind == null) return false;
        if (order == null || order.isBlank()) return true;
        return switch (normalize(order)) {
            case "ATTACK", "ATTACK_MOVE", "PATROL" -> true;
            case "HOLD", "GUARD" -> kind != Kind.OFFENSIVE;
            case "FOLLOW" -> kind == Kind.HEALING || kind == Kind.DEFENSIVE || kind == Kind.SUPPORT;
            case "RETREAT" -> kind == Kind.HEALING || kind == Kind.DEFENSIVE;
            case "MOVE", "STOP", "REFORM" -> kind == Kind.HEALING || kind == Kind.DEFENSIVE;
            default -> false;
        };
    }

    static boolean mayStartOffensiveCast(String order) { return mayUse(Kind.OFFENSIVE, order); }
    static boolean mayContinueOffensiveCast(String order) { return mayStartOffensiveCast(order); }

    /** Selects whether a known action is useful now; unknown spell metadata must not be guessed. */
    static boolean shouldUse(Kind kind, Role role, Context context, String order) {
        if (context == null || !mayUse(kind, order)) return false;
        if (kind == Kind.OFFENSIVE || kind == Kind.CONTROL) {
            if (!context.targetValid() || context.nearbyEnemies() == 0) return false;
            if (context.distanceToTarget() > context.effectiveRange()) return false;
            if (context.areaWouldHitAlly()) return false;
            return role != Role.SUPPORT || kind == Kind.CONTROL;
        }
        if (kind == Kind.HEALING)
            return context.healthFraction() < 0.80D && (role == Role.SUPPORT || role == Role.MAGE
                    || role == Role.UNKNOWN);
        if (kind == Kind.DEFENSIVE)
            return context.healthFraction() < 0.65D || context.nearbyEnemies() > context.nearbyAllies();
        return kind == Kind.SUPPORT && (role == Role.SUPPORT || role == Role.MAGE || role == Role.UNKNOWN);
    }

    /** Conservative friendly-fire gate for known area attacks. */
    static boolean areaAttackSafe(int nearbyAlliesInArea, boolean includesCaster) {
        return Math.max(0, nearbyAlliesInArea) == 0 && !includesCaster;
    }

    private static String normalize(String order) {
        return order.trim().toUpperCase(java.util.Locale.ROOT);
    }
}
