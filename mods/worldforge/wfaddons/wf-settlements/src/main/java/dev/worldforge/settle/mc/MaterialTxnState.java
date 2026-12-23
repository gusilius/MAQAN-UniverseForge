package dev.worldforge.settle.mc;

/**
 * Fail-closed state guards for the existing per-block material journal.
 * This class does not own persistence or payment; it centralizes the legal
 * transitions used by BuildingSite so replay cannot charge or place another
 * block while a different transaction is unresolved.
 */
public final class MaterialTxnState {
    private MaterialTxnState() {}

    public static boolean mayRecoverPayment(String stage, int transactionIndex, int placedIndex) {
        return transactionIndex == placedIndex
                && ("INTENT".equals(stage) || "DEBITED".equals(stage));
    }

    public static boolean mayPlacePaidBlock(String stage, int transactionIndex, int placedIndex) {
        return transactionIndex == placedIndex && "PAID".equals(stage);
    }
}
