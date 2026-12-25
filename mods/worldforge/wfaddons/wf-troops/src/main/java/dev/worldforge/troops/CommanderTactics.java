package dev.worldforge.troops;

import dev.worldforge.mod.WorldAiDifficulty;

/**
 * Deterministic tactical decision layer for delegated squads.
 *
 * It produces intent only; the shared squad order queue and the existing
 * per-kind executors remain responsible for movement and combat.
 */
public final class CommanderTactics {
    public enum Action { NONE, ENGAGE, RETREAT }
    public enum CoordinationRole { HOLD, FLANK, RESERVE }
    public record SquadPosition(String squadId, double x, double z) {}
    public record CoordinationAssignment(CoordinationRole role, int rank, int groupSize) {}

    public record Decision(Action action, double x, double z) {
        public static Decision none() { return new Decision(Action.NONE, 0, 0); }
    }

    /**
     * Deterministic army-level assignment: the squad nearest the threat fixes it,
     * the next squad manoeuvres around it, and remaining delegated squads stay
     * uncommitted as reserve. Only supplied eligible squads participate.
     */
    public static CoordinationAssignment coordinationAssignment(
            java.util.List<SquadPosition> candidates, String squadId,
            double enemyX, double enemyZ) {
        if (candidates == null || squadId == null || squadId.isBlank()
                || !Double.isFinite(enemyX) || !Double.isFinite(enemyZ)) return null;
        java.util.List<SquadPosition> ordered = candidates.stream()
                .filter(p -> p != null && p.squadId() != null && !p.squadId().isBlank()
                        && Double.isFinite(p.x()) && Double.isFinite(p.z()))
                .collect(java.util.stream.Collectors.toMap(SquadPosition::squadId,
                        p -> p, (first, ignored) -> first, java.util.LinkedHashMap::new))
                .values().stream()
                .sorted(java.util.Comparator
                        .comparingDouble((SquadPosition p) -> Math.hypot(p.x() - enemyX, p.z() - enemyZ))
                        .thenComparing(SquadPosition::squadId))
                .toList();
        for (int i = 0; i < ordered.size(); i++) {
            if (!ordered.get(i).squadId().equals(squadId)) continue;
            CoordinationRole role = i == 0 ? CoordinationRole.HOLD
                    : i == 1 ? CoordinationRole.FLANK : CoordinationRole.RESERVE;
            return new CoordinationAssignment(role, i, ordered.size());
        }
        return null;
    }

    /** Stable left/right flank destination around the shared threat centroid. */
    public static double[] flankDestination(double centerX, double centerZ,
                                            double enemyX, double enemyZ, int side) {
        double dx = enemyX - centerX, dz = enemyZ - centerZ;
        double length = Math.max(1.0, Math.hypot(dx, dz));
        double sign = side < 0 ? -1.0 : 1.0;
        return new double[]{enemyX + (dz / length) * 10.0 * sign,
                enemyZ - (dx / length) * 10.0 * sign};
    }

    private CommanderTactics() {}

    /**
     * Converts the canonical Character profile (all source values are 0..20)
     * into the 0..100 judgement scale used by delegation. Martial ability is
     * balanced with learned tactics, command and leadership; this is decision
     * quality only and never grants troop combat-stat bonuses.
     */
    public static int commanderSkill(int martial, int tactics, int command, int leadership) {
        int m = Math.max(0, Math.min(20, martial));
        int t = Math.max(0, Math.min(20, tactics));
        int c = Math.max(0, Math.min(20, command));
        int l = Math.max(0, Math.min(20, leadership));
        return (m * 30 + t * 30 + c * 25 + l * 15) / 20;
    }

    /** Skilled commanders reassess faster; this changes information/reaction quality, not unit stats. */
    public static int decisionInterval(int skill, Action action) {
        int bounded = WorldAiDifficulty.effectiveSkill(skill);
        int base = 24 - (bounded * 18 / 100);
        return action == Action.RETREAT ? base * 3 : base;
    }

    public static Decision evaluate(CommandDelegation.Policy policy,
                                    boolean playerHasDirectOrder,
                                    boolean hasLocalOrder,
                                    double centerX, double centerZ,
                                    double enemyCount, double enemyX, double enemyZ,
                                    int rosterSize) {
        return evaluate(policy, playerHasDirectOrder, hasLocalOrder, centerX, centerZ,
                enemyCount, enemyX, enemyZ, rosterSize, 1.0, 50);
    }

    /**
     * Formation-level opponent assessment. Morale changes the retreat threshold,
     * while canonical roster size avoids treating unloaded members as casualties.
     */
    public static Decision evaluate(CommandDelegation.Policy policy,
                                    boolean playerHasDirectOrder,
                                    boolean hasLocalOrder,
                                    double centerX, double centerZ,
                                    double enemyCount, double enemyX, double enemyZ,
                                    int rosterSize, double morale) {
        return evaluate(policy, playerHasDirectOrder, hasLocalOrder, centerX, centerZ,
                enemyCount, enemyX, enemyZ, rosterSize, morale, 50);
    }

    public static Decision evaluate(CommandDelegation.Policy policy,
                                    boolean playerHasDirectOrder,
                                    boolean hasLocalOrder,
                                    double centerX, double centerZ,
                                    double enemyCount, double enemyX, double enemyZ,
                                    int rosterSize, double morale, int skill) {
        return evaluate(policy, playerHasDirectOrder, hasLocalOrder, centerX, centerZ,
                enemyCount, enemyX, enemyZ, rosterSize, morale, skill,
                0, enemyX, enemyZ);
    }

    /** Uses formation-relative flank pressure and a nearest-threat priority target. */
    public static Decision evaluate(CommandDelegation.Policy policy,
                                    boolean playerHasDirectOrder,
                                    boolean hasLocalOrder,
                                    double centerX, double centerZ,
                                    double enemyCount, double enemyX, double enemyZ,
                                    int rosterSize, double morale, int skill,
                                    double flankCount, double priorityX, double priorityZ) {
        if (policy == null || policy.mode() == CommandDelegation.Mode.PLAYER_DIRECT
                || playerHasDirectOrder || hasLocalOrder
                || !Double.isFinite(centerX) || !Double.isFinite(centerZ)
                || !Double.isFinite(enemyCount) || enemyCount <= 0
                || !Double.isFinite(enemyX) || !Double.isFinite(enemyZ)
                || !Double.isFinite(flankCount) || flankCount < 0 || flankCount > enemyCount
                || !Double.isFinite(priorityX) || !Double.isFinite(priorityZ)
                || rosterSize <= 0 || !Double.isFinite(morale) || skill < 0 || skill > 100)
            return Decision.none();

        double dx = enemyX - centerX;
        double dz = enemyZ - centerZ;
        double distance = Math.hypot(dx, dz);
        double leash = policy.leashBlocks();
        if (!Double.isFinite(distance) || (leash > 0 && distance > leash))
            return Decision.none();
        double priorityDistance = Math.hypot(priorityX - centerX, priorityZ - centerZ);
        if (!Double.isFinite(priorityDistance) || (leash > 0 && priorityDistance > leash))
            return Decision.none();

        double cohesion = Math.max(0.0, Math.min(1.0, morale));
        double outnumbered = enemyCount / Math.max(1.0, rosterSize);
        double flankRatio = flankCount / enemyCount;
        // Side/rear pressure can force a coordinated withdrawal before raw numbers
        // alone would: one exposed flank is dangerous even when totals are equal.
        boolean exposedFlanks = flankRatio >= 0.75
                || (flankRatio >= 0.55 && outnumbered >= 0.65 && cohesion <= 0.65);
        double judgement = WorldAiDifficulty.effectiveSkill(skill) / 100.0;
        boolean criticalMorale = cohesion <= 0.35 && outnumbered >= (0.75 + judgement * 0.40);
        boolean overwhelmingForce = outnumbered >= (cohesion < 0.60
                ? 1.10 + judgement * 0.20 : 1.10 + judgement * 0.60);
        if (policy.allowRetreat() && (criticalMorale || overwhelmingForce || exposedFlanks)) {
            double length = Math.max(1.0, distance);
            double retreatDistance = leash > 0 ? Math.min(24.0, leash) : 24.0;
            return new Decision(Action.RETREAT,
                    centerX - dx / length * retreatDistance,
                    centerZ - dz / length * retreatDistance);
        }

        if (policy.allowEngagement())
            return new Decision(Action.ENGAGE, priorityX, priorityZ);
        return Decision.none();
    }
}
