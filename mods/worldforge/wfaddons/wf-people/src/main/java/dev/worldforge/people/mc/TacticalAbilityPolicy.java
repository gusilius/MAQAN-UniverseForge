package dev.worldforge.people.mc;

/**
 * Tactical authorization for offensive external abilities.
 * Empty order preserves autonomous behavior for NPCs not controlled by the RTS layer.
 */
final class TacticalAbilityPolicy {
    private TacticalAbilityPolicy() {}

    static boolean mayStartOffensiveCast(String order) {
        if (order == null || order.isBlank()) return true;
        return switch (order.trim().toUpperCase(java.util.Locale.ROOT)) {
            case "ATTACK", "ATTACK_MOVE", "PATROL" -> true;
            default -> false;
        };
    }

    static boolean mayContinueOffensiveCast(String order) {
        return mayStartOffensiveCast(order);
    }
}
