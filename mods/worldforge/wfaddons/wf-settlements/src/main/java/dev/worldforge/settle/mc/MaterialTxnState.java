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
    /** A pinned payer remains the sole recovery authority even after roster removal. */
    public static boolean hasPinnedPayer(String payerId) {
        return payerId != null && !payerId.isBlank();
    }

    /** New inventory debits are allowed only from a live builder assigned to this site. */
    public static boolean mayChargeAssignedBuilder(boolean alive, int assignedBuilding,
                                                   int targetBuilding, String role,
                                                   boolean hasRequiredItem) {
        return alive && assignedBuilding == targetBuilding
                && "builder".equals(role) && hasRequiredItem;
    }

}
    /** A physical cursor may advance only from an observed, loaded block. */
    public static boolean isPhysicalBlockConfirmed(boolean chunkLoaded, boolean exactStateMatch) {
        return chunkLoaded && exactStateMatch;
    }

