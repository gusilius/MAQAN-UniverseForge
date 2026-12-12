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
    @Test
    void typedRosterRoutesEachParticipantKindWithoutMakingWorkersCombatants() {
        var roster = java.util.List.of(
                new Squads.MemberRef(Squads.MemberKind.TROOP, "troop-1"),
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-1"),
                new Squads.MemberRef(Squads.MemberKind.WORKER, "colony:worker-1"));

        MixedOrders.RosterPlan attack = MixedOrders.plan(Squads.Kind.ATTACK, roster);
        assertTrue(attack.troops());
        assertTrue(attack.characters());
        assertEquals(MixedOrders.WorkerAction.NONE, attack.workers());
        assertTrue(attack.hasWork());

        MixedOrders.RosterPlan move = MixedOrders.plan(Squads.Kind.MOVE, roster);
        assertTrue(move.troops());
        assertTrue(move.characters());
        assertEquals(MixedOrders.WorkerAction.MOVE, move.workers());
    }

    @Test
    void typedCharacterOnlySquadStillReceivesOrders() {
        var roster = java.util.List.of(
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-1"),
                new Squads.MemberRef(Squads.MemberKind.CHARACTER, "character-2"));
        MixedOrders.RosterPlan plan = MixedOrders.plan(Squads.Kind.FOLLOW, roster);
        assertFalse(plan.troops());
        assertTrue(plan.characters());
        assertEquals(MixedOrders.WorkerAction.NONE, plan.workers());
        assertTrue(plan.hasWork());
    }

    @Test
    void typedWorkerOnlyRosterCannotAttackButCanHold() {
        var roster = java.util.List.of(
                new Squads.MemberRef(Squads.MemberKind.WORKER, "colony:worker-1"));
        MixedOrders.RosterPlan attack = MixedOrders.plan(Squads.Kind.ATTACK, roster);
        assertFalse(attack.troops());
        assertFalse(attack.characters());
        assertEquals(MixedOrders.WorkerAction.NONE, attack.workers());
        assertFalse(attack.hasWork());

        MixedOrders.RosterPlan hold = MixedOrders.plan(Squads.Kind.HOLD, roster);
        assertEquals(MixedOrders.WorkerAction.HOLD, hold.workers());
        assertTrue(hold.hasWork());
    }

    @Test
    void typedPlannerRejectsMissingOrderOrRoster() {
        assertThrows(IllegalArgumentException.class, () -> MixedOrders.plan(null, java.util.List.of()));
        assertThrows(IllegalArgumentException.class, () -> MixedOrders.plan(Squads.Kind.MOVE, null));
    }

}
