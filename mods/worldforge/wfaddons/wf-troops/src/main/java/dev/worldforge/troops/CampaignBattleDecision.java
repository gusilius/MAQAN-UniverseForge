package dev.worldforge.troops;

import java.util.Objects;

/**
 * Explicit player decision for a strategic campaign encounter.
 * Merely detecting hostile armies never starts a tactical battle or resolves casualties.
 */
public final class CampaignBattleDecision {
    public enum Choice { ATTACK, AUTO_RESOLVE, RETREAT }
    public enum State { PENDING, TACTICAL, AUTO_RESOLVED, WITHDRAWN, COMPLETED }

    private final String encounterId;
    private final String initiatorRealm;
    private final String defenderRealm;
    private Choice choice;
    private State state = State.PENDING;
    private boolean completed;

    public CampaignBattleDecision(String encounterId, String initiatorRealm, String defenderRealm) {
        this.encounterId = require(encounterId, "encounterId");
        this.initiatorRealm = require(initiatorRealm, "initiatorRealm");
        this.defenderRealm = require(defenderRealm, "defenderRealm");
        if (initiatorRealm.equals(defenderRealm))
            throw new IllegalArgumentException("campaign encounter realms must be hostile and distinct");
    }

    /**
     * A decision is single-assignment. Replaying the same choice is harmless;
     * attempting to change a committed choice is rejected.
     */
    public synchronized boolean choose(Choice requested) {
        Objects.requireNonNull(requested, "requested");
        if (completed) throw new IllegalStateException("campaign encounter is already completed: " + encounterId);
        if (choice != null) {
            if (choice == requested) return false;
            throw new IllegalStateException("campaign encounter decision is already committed: " + encounterId);
        }
        choice = requested;
        state = switch (requested) {
            case ATTACK -> State.TACTICAL;
            case AUTO_RESOLVE -> State.AUTO_RESOLVED;
            case RETREAT -> State.WITHDRAWN;
        };
        return true;
    }

    public String encounterId() { return encounterId; }
    public String initiatorRealm() { return initiatorRealm; }
    public String defenderRealm() { return defenderRealm; }
    public synchronized Choice choice() { return choice; }
    public synchronized State state() { return state; }
    /** True until the chosen action has been durably executed and acknowledged. */
    public synchronized boolean pending() { return choice == null && !completed; }
    public synchronized boolean chosen() { return choice != null && !completed; }
    public synchronized boolean completed() { return completed; }
    synchronized void complete() {
        if (choice == null) throw new IllegalStateException("campaign encounter has no player decision: " + encounterId);
        completed = true;
        state = State.COMPLETED;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 256)
            throw new IllegalArgumentException(field + " is required and must be at most 256 characters");
        return value;
    }
}
