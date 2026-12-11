package dev.worldforge.troops;

/**
 * Shared per-server-pass budget for gradual physical army materialization.
 * It caps both entity work and wall-clock time, so many pending armies cannot
 * each consume a full independent spawn allowance in the same tick.
 */
final class MusterWorkBudget {
    static final int DEFAULT_MAX_PARTICIPANTS = 48;
    static final long DEFAULT_BUDGET_NANOS = 6_000_000L;

    private final int maxParticipants;
    private final long budgetNanos;
    private final long startedAtNanos;
    private int consumed;

    MusterWorkBudget(int maxParticipants, long budgetNanos, long startedAtNanos) {
        if (maxParticipants <= 0) throw new IllegalArgumentException("max participants must be positive");
        if (budgetNanos <= 0) throw new IllegalArgumentException("time budget must be positive");
        this.maxParticipants = maxParticipants;
        this.budgetNanos = budgetNanos;
        this.startedAtNanos = startedAtNanos;
    }

    boolean exhausted(long nowNanos) {
        return consumed >= maxParticipants || nowNanos - startedAtNanos >= budgetNanos;
    }

    void consume() {
        if (consumed >= maxParticipants)
            throw new IllegalStateException("muster participant budget exhausted");
        consumed++;
    }

    int remaining() {
        return Math.max(0, maxParticipants - consumed);
    }

    int consumed() {
        return consumed;
    }
}
