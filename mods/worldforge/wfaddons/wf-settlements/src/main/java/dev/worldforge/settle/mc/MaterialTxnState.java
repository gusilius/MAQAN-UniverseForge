package dev.worldforge.settle.mc;

/**
 * Fail-closed state guards for the existing per-block material journal.
 * This class does not own persistence or payment; it centralizes the legal
 * transitions used by BuildingSite so replay cannot charge or place another
 * block while a different transaction is unresolved.
 */
public final class MaterialTxnState {
    private MaterialTxnState() {}

    public enum ReconcileAction { KEEP_PENDING, COMMIT_COMPLETED, WAIT_FOR_PREFIX }

    /**
     * Compare the pending transaction's block index with the confirmed physical prefix.
     * Equality means the transaction is for the next block and must remain pending.
     * A lower index is physically present and can be committed; a higher index indicates
     * inconsistent ordering and must stop reconciliation rather than discard the journal.
     */
    public static ReconcileAction reconcile(int transactionIndex, int confirmedPrefix) {
        if (transactionIndex < 0 || transactionIndex == confirmedPrefix)
            return ReconcileAction.KEEP_PENDING;
        return transactionIndex < confirmedPrefix
                ? ReconcileAction.COMMIT_COMPLETED : ReconcileAction.WAIT_FOR_PREFIX;
    }

    public static boolean mayRecoverPayment(String stage, int transactionIndex, int placedIndex) {
        return transactionIndex == placedIndex
                && ("INTENT".equals(stage) || "DEBITED".equals(stage));
    }

    public static boolean mayPlacePaidBlock(String stage, int transactionIndex, int placedIndex) {
        return transactionIndex == placedIndex && "PAID".equals(stage);
    }
}
