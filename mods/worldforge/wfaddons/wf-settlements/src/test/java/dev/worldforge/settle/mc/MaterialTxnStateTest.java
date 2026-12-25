package dev.worldforge.settle.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MaterialTxnStateTest {
    @Test
    void onlyMatchingIntentOrDebitedTransactionMayRecoverPayment() {
        assertTrue(MaterialTxnState.mayRecoverPayment("INTENT", 4, 4));
        assertTrue(MaterialTxnState.mayRecoverPayment("DEBITED", 4, 4));
        assertFalse(MaterialTxnState.mayRecoverPayment("PAID", 4, 4));
        assertFalse(MaterialTxnState.mayRecoverPayment("INTENT", 3, 4));
        assertFalse(MaterialTxnState.mayRecoverPayment("DEBITED", 5, 4));
        assertFalse(MaterialTxnState.mayRecoverPayment("", 4, 4));
        assertFalse(MaterialTxnState.mayRecoverPayment(null, 4, 4));
    }

    @Test
    void onlyMatchingPaidTransactionMayPlaceBlock() {
        assertTrue(MaterialTxnState.mayPlacePaidBlock("PAID", 4, 4));
        assertFalse(MaterialTxnState.mayPlacePaidBlock("INTENT", 4, 4));
        assertFalse(MaterialTxnState.mayPlacePaidBlock("DEBITED", 4, 4));
        assertFalse(MaterialTxnState.mayPlacePaidBlock("PAID", 3, 4));
        assertFalse(MaterialTxnState.mayPlacePaidBlock("PAID", 4, 5));
        assertFalse(MaterialTxnState.mayPlacePaidBlock(null, 4, 4));
    }

    @Test
    void reconciliationCommitsOnlyTransactionsInsideConfirmedPhysicalPrefix() {
        assertEquals(MaterialTxnState.ReconcileAction.KEEP_PENDING,
                MaterialTxnState.reconcile(-1, 0));
        assertEquals(MaterialTxnState.ReconcileAction.KEEP_PENDING,
                MaterialTxnState.reconcile(4, 4));
        assertEquals(MaterialTxnState.ReconcileAction.COMMIT_COMPLETED,
                MaterialTxnState.reconcile(3, 4));
        assertEquals(MaterialTxnState.ReconcileAction.WAIT_FOR_PREFIX,
                MaterialTxnState.reconcile(5, 4));
    }

    @Test
    void pinnedPayerSurvivesRosterRemovalAndReplacementCannotBeCharged() {
        assertTrue(MaterialTxnState.hasPinnedPayer("character-uuid"));
        assertFalse(MaterialTxnState.hasPinnedPayer(""));
        assertFalse(MaterialTxnState.hasPinnedPayer(null));
        assertFalse(MaterialTxnState.mayChargeAssignedBuilder(
                false, 7, 7, "builder", true));
        assertFalse(MaterialTxnState.mayChargeAssignedBuilder(
                true, 8, 7, "builder", true));
        assertFalse(MaterialTxnState.mayChargeAssignedBuilder(
                true, 7, 7, "worker", true));
        assertFalse(MaterialTxnState.mayChargeAssignedBuilder(
                true, 7, 7, "builder", false));
        assertTrue(MaterialTxnState.mayChargeAssignedBuilder(
                true, 7, 7, "builder", true));
    }

    @Test
    void physicalProgressRequiresLoadedChunkAndExactBlockState() {
        assertTrue(MaterialTxnState.isPhysicalBlockConfirmed(true, true));
        assertFalse(MaterialTxnState.isPhysicalBlockConfirmed(false, true));
        assertFalse(MaterialTxnState.isPhysicalBlockConfirmed(true, false));
        assertFalse(MaterialTxnState.isPhysicalBlockConfirmed(false, false));
    }
}
