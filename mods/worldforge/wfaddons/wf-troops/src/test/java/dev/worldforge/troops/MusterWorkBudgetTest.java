package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MusterWorkBudgetTest {
    @Test
    void capsTotalMaterializationAcrossAllOperationsInOnePass() {
        MusterWorkBudget budget = new MusterWorkBudget(3, 1_000, 10);
        assertFalse(budget.exhausted(11));
        budget.consume();
        budget.consume();
        assertEquals(1, budget.remaining());
        assertFalse(budget.exhausted(12));
        budget.consume();
        assertTrue(budget.exhausted(12));
        assertEquals(3, budget.consumed());
        assertThrows(IllegalStateException.class, budget::consume);
    }

    @Test
    void yieldsWhenWallClockBudgetIsSpentEvenIfParticipantSlotsRemain() {
        MusterWorkBudget budget = new MusterWorkBudget(48, 6_000, 100);
        budget.consume();
        assertFalse(budget.exhausted(6_099));
        assertTrue(budget.exhausted(6_100));
        assertEquals(47, budget.remaining());
    }

    @Test
    void adaptsDeploymentAllowanceToObservedServerTickPressure() {
        assertEquals(48, MusterWorkBudget.adaptive(40.0, 0).remaining());
        assertEquals(32, MusterWorkBudget.adaptive(50.0, 0).remaining());
        assertEquals(16, MusterWorkBudget.adaptive(55.0, 0).remaining());
        assertEquals(8, MusterWorkBudget.adaptive(60.0, 0).remaining());
        assertEquals(4, MusterWorkBudget.adaptive(70.0, 0).remaining());
        // Invalid samples use the conservative nominal 50 ms fallback tier.
        assertEquals(32, MusterWorkBudget.adaptive(Double.NaN, 0).remaining());
        assertEquals(32, MusterWorkBudget.adaptive(-1.0, 0).remaining());
    }

    @Test
    void boundsJournalScanningMoreAggressivelyWhenServerIsUnderPressure() {
        assertEquals(12, MusterWorkBudget.adaptive(40.0, 0).maxOperationsPerPass());
        assertEquals(8, MusterWorkBudget.adaptive(50.0, 0).maxOperationsPerPass());
        assertEquals(6, MusterWorkBudget.adaptive(55.0, 0).maxOperationsPerPass());
        assertEquals(4, MusterWorkBudget.adaptive(60.0, 0).maxOperationsPerPass());
        assertEquals(2, MusterWorkBudget.adaptive(70.0, 0).maxOperationsPerPass());
    }

    @Test
    void boundsUnloadedSpawnPlanScanningPerOperation() {
        assertEquals(192, new MusterWorkBudget(48, 6_000, 100).maxScansPerOperation());
        assertEquals(128, new MusterWorkBudget(32, 6_000, 100).maxScansPerOperation());
        assertEquals(16, new MusterWorkBudget(4, 6_000, 100).maxScansPerOperation());
    }

    @Test
    void rejectsInvalidBudgets() {
        assertThrows(IllegalArgumentException.class, () -> new MusterWorkBudget(0, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> new MusterWorkBudget(1, 0, 0));
    }
}
