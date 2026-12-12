package dev.worldforge.troops;

/**
 * Shared per-server-pass budget for gradual physical army materialization.
 * It caps both entity work and wall-clock time, so many pending armies cannot
 * each consume a full independent spawn allowance in the same tick.
 */
public final class MusterWorkBudget {
    public static final int DEFAULT_MAX_PARTICIPANTS = 48;
    public static final long DEFAULT_BUDGET_NANOS = 6_000_000L;

    /** Select a conservative work allowance from the observed server tick interval. */
    public static MusterWorkBudget adaptive(double averageTickMillis, long startedAtNanos) {
        double tickMillis = Double.isFinite(averageTickMillis) && averageTickMillis > 0.0
                ? averageTickMillis : 50.0;
        if (tickMillis >= 65.0) return new MusterWorkBudget(4, 750_000L, startedAtNanos);
        if (tickMillis >= 58.0) return new MusterWorkBudget(8, 1_500_000L, startedAtNanos);
        if (tickMillis >= 52.0) return new MusterWorkBudget(16, 2_500_000L, startedAtNanos);
        if (tickMillis >= 46.0) return new MusterWorkBudget(32, 4_000_000L, startedAtNanos);
        return new MusterWorkBudget(DEFAULT_MAX_PARTICIPANTS, DEFAULT_BUDGET_NANOS, startedAtNanos);
    }

    private final int maxParticipants;
    private final long budgetNanos;
    private final long startedAtNanos;
    private int consumed;

    public MusterWorkBudget(int maxParticipants, long budgetNanos, long startedAtNanos) {
        if (maxParticipants <= 0) throw new IllegalArgumentException("max participants must be positive");
        if (budgetNanos <= 0) throw new IllegalArgumentException("time budget must be positive");
        this.maxParticipants = maxParticipants;
        this.budgetNanos = budgetNanos;
        this.startedAtNanos = startedAtNanos;
    }

    public boolean exhausted(long nowNanos) {
        return consumed >= maxParticipants || nowNanos - startedAtNanos >= budgetNanos;
    }

    public void consume() {
        if (consumed >= maxParticipants)
            throw new IllegalStateException("muster participant budget exhausted");
        consumed++;
    }

    /**
     * Bounds journal scanning as well as entity creation. Chunk-waiting operations
     * may consume no participant slots, so this separate cap prevents thousands
     * of blocked deployments from monopolizing a server tick.
     */
    public int maxOperationsPerPass() {
        if (maxParticipants <= 4) return 2;
        if (maxParticipants <= 8) return 4;
        if (maxParticipants <= 16) return 6;
        if (maxParticipants <= 32) return 8;
        return 12;
    }

    /**
     * Bounds journal entries inspected per operation, including entries waiting on
     * unloaded chunks. Without this cap, an entirely unloaded 5,000-person plan could
     * still scan its full roster on every server pass while consuming zero spawn budget.
     */
    public int maxScansPerOperation() {
        return Math.max(16, Math.multiplyExact(maxParticipants, 4));
    }

    public int remaining() {
        return Math.max(0, maxParticipants - consumed);
    }

    public int consumed() {
        return consumed;
    }
}
