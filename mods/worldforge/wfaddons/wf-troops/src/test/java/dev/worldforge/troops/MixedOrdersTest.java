package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MixedOrdersTest {
    @Test
    void reformOrdersAreMilitaryOnlyForMixedSelections() {
        MixedOrders.Plan plan = MixedOrders.plan(Squads.Kind.REFORM, true, true);

        assertTrue(plan.commandTroops());
        assertEquals(MixedOrders.WorkerAction.NONE, plan.workers());
        assertTrue(plan.hasWork());
    }

    @Test
    void reformDoesNotCreateAWorkerOnlyCommand() {
        MixedOrders.Plan plan = MixedOrders.plan(Squads.Kind.REFORM, true, false);

        assertFalse(plan.commandTroops());
        assertEquals(MixedOrders.WorkerAction.NONE, plan.workers());
        assertFalse(plan.hasWork());
    }
}
