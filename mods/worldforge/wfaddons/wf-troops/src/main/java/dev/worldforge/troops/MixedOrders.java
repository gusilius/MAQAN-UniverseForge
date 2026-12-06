package dev.worldforge.troops;

/**
 * Policy for orders issued to a mixed selection of settlement workers and military units.
 * Workers remain non-combatants: they can move, hold or stop, but never receive direct attack orders.
 */
public final class MixedOrders {
    private MixedOrders() {}

    public enum WorkerAction { NONE, MOVE, FOLLOW, HOLD, STOP }

    public record Plan(boolean commandTroops, WorkerAction workers) {
        public boolean hasWork() { return commandTroops || workers != WorkerAction.NONE; }
    }

    /**
     * Routing decision for a permanent typed roster. CHARACTER entries are
     * player-owned wf_people bodies; TROOP entries are military entities.
     * Workers are deliberately assigned a restricted non-combat action.
     */
    public record RosterPlan(boolean troops, boolean characters, WorkerAction workers) {
        public boolean hasWork() {
            return troops || characters || workers != WorkerAction.NONE;
        }
        public boolean hasParticipants() { return troops || characters || workers != WorkerAction.NONE; }
    }

    public static RosterPlan plan(Squads.Kind order, java.util.Collection<Squads.MemberRef> roster) {
        if (order == null) throw new IllegalArgumentException("order is required");
        if (roster == null) throw new IllegalArgumentException("roster is required");
        boolean troops = false;
        boolean characters = false;
        boolean workers = false;
        for (Squads.MemberRef member : roster) {
            if (member == null) continue;
            switch (member.kind()) {
                case TROOP -> troops = true;
                case CHARACTER -> characters = true;
                case WORKER -> workers = true;
            }
        }
        WorkerAction workerAction = workers ? workerAction(order) : WorkerAction.NONE;
        return new RosterPlan(troops, characters, workerAction);
    }

    private static WorkerAction workerAction(Squads.Kind order) {
        return switch (order) {
            case MOVE, ATTACK_MOVE, PATROL -> WorkerAction.MOVE;
            case FOLLOW -> WorkerAction.FOLLOW;
            case HOLD, GUARD -> WorkerAction.HOLD;
            case STOP, RETREAT -> WorkerAction.STOP;
            case ATTACK, REFORM -> WorkerAction.NONE;
        };
    }

    public static Plan plan(Squads.Kind order, boolean workersSelected, boolean troopsSelected) {
        if (order == null) throw new IllegalArgumentException("order is required");
        return new Plan(troopsSelected, workersSelected ? workerAction(order) : WorkerAction.NONE);
    }
}
