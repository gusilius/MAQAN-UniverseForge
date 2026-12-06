package dev.worldforge.troops;

/**
 * Deterministic tactical decision layer for delegated squads.
 *
 * It produces intent only; the shared squad order queue and the existing
 * per-kind executors remain responsible for movement and combat.
 */
public final class CommanderTactics {
    public enum Action { NONE, ENGAGE, RETREAT }

    public record Decision(Action action, double x, double z) {
        public static Decision none() { return new Decision(Action.NONE, 0, 0); }
    }

    private CommanderTactics() {}

    public static Decision evaluate(CommandDelegation.Policy policy,
                                    boolean playerHasDirectOrder,
                                    boolean hasLocalOrder,
                                    double centerX, double centerZ,
                                    double enemyCount, double enemyX, double enemyZ,
                                    int rosterSize) {
        if (policy == null || policy.mode() == CommandDelegation.Mode.PLAYER_DIRECT
                || playerHasDirectOrder || hasLocalOrder
                || !Double.isFinite(centerX) || !Double.isFinite(centerZ)
                || !Double.isFinite(enemyCount) || enemyCount <= 0
                || !Double.isFinite(enemyX) || !Double.isFinite(enemyZ)
                || rosterSize <= 0) return Decision.none();

        double dx = enemyX - centerX;
        double dz = enemyZ - centerZ;
        double distance = Math.hypot(dx, dz);
        double leash = policy.leashBlocks();
        if (!Double.isFinite(distance) || (leash > 0 && distance > leash))
            return Decision.none();

        // Retreat is a deliberate formation-level decision, not a per-unit panic.
        // Use the canonical roster size so unloaded members are not counted as losses.
        if (policy.allowRetreat() && enemyCount >= Math.max(2.0, rosterSize * 1.35)) {
            double length = Math.max(1.0, distance);
            double retreatDistance = leash > 0 ? Math.min(24.0, leash) : 24.0;
            return new Decision(Action.RETREAT,
                    centerX - dx / length * retreatDistance,
                    centerZ - dz / length * retreatDistance);
        }

        if (policy.allowEngagement())
            return new Decision(Action.ENGAGE, enemyX, enemyZ);
        return Decision.none();
    }
}
