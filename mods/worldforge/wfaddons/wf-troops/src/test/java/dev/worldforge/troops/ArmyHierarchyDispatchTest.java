package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArmyHierarchyDispatchTest {
    @Test
    void armyOrdersReachDivisionSquadsExactlyOnce() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(41, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        ArmyHierarchy.Division division = hierarchy.createDivision(corps.id, "Division");
        Squads.Squad first = squads.create("player", "First", List.of("troop-1"));
        Squads.Squad second = squads.create("player", "Second", List.of("troop-2"));

        assertTrue(hierarchy.assignSquadToDivision(division.id, first.id, squads));
        assertTrue(hierarchy.assignSquadToDivision(division.id, second.id, squads));

        ArmyHierarchy.DispatchStats result = hierarchy.commandArmy(army.ref, squads,
                Squads.Order.move(24, 32), false, new CommandDelegation());

        assertEquals(new ArmyHierarchy.DispatchStats(2, 0, 0), result);
        assertEquals(Squads.Kind.MOVE, first.current().kind());
        assertEquals(Squads.Kind.MOVE, second.current().kind());
        assertEquals(1, first.queue.size());
        assertEquals(1, second.queue.size());
    }

    @Test
    void delegatedSquadKeepsItsLocalOrderWhileSiblingReceivesParentOrder() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        CommandDelegation delegation = new CommandDelegation();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(42, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        ArmyHierarchy.Division division = hierarchy.createDivision(corps.id, "Division");
        Squads.Squad delegated = squads.create("player", "Delegated", List.of("troop-3"));
        Squads.Squad direct = squads.create("player", "Direct", List.of("troop-4"));
        assertTrue(hierarchy.assignSquadToDivision(division.id, delegated.id, squads));
        assertTrue(hierarchy.assignSquadToDivision(division.id, direct.id, squads));

        Squads.Order local = Squads.Order.move(5, 7);
        squads.command(delegated.id, local, false);
        assertTrue(delegation.assign(delegated.id, CommandDelegation.Mode.DELEGATED,
                "captain", "hold-the-road", 40, true, false, true));

        ArmyHierarchy.DispatchStats result = hierarchy.commandArmy(army.ref, squads,
                Squads.Order.move(80, 90), false, delegation);

        assertEquals(new ArmyHierarchy.DispatchStats(1, 1, 0), result);
        assertEquals(local, delegated.current());
        assertEquals(80, direct.current().x());
        assertEquals(90, direct.current().z());
    }

    @Test
    void coordinationGroupContainsOnlyPermanentSquadsFromTheSameArmy() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(44, "Army A", "player", "realm");
        ArmyHierarchy.Corps firstCorps = hierarchy.createCorps(army.ref, "First Corps");
        ArmyHierarchy.Corps secondCorps = hierarchy.createCorps(army.ref, "Second Corps");
        ArmyHierarchy.ArmyNode otherArmy = hierarchy.ensureArmy(45, "Army B", "player", "realm");
        ArmyHierarchy.Corps otherCorps = hierarchy.createCorps(otherArmy.ref, "Other Corps");
        Squads.Squad first = squads.create("player", "First", List.of("troop-a"));
        Squads.Squad second = squads.create("player", "Second", List.of("troop-b"));
        Squads.Squad foreign = squads.create("player", "Foreign", List.of("troop-c"));
        assertTrue(hierarchy.assignSquad(firstCorps.id, first.id, squads));
        assertTrue(hierarchy.assignSquad(secondCorps.id, second.id, squads));
        assertTrue(hierarchy.assignSquad(otherCorps.id, foreign.id, squads));

        var group = hierarchy.coordinationGroup(first.id, squads);
        assertEquals(List.of(first.id, second.id), group.stream().map(s -> s.id).toList());
        assertFalse(group.stream().anyMatch(s -> s.id.equals(foreign.id)));
    }

    @Test
    void coordinationRolesAndExecutionReceiptsSurviveHierarchyReload() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(46, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        ArmyHierarchy.Division division = hierarchy.createDivision(corps.id, "Division");
        Squads.Squad hold = squads.create("player", "Hold", List.of("hold-unit"));
        Squads.Squad flank = squads.create("player", "Flank", List.of("flank-unit"));
        Squads.Squad reserve = squads.create("player", "Reserve", List.of("reserve-unit"));
        assertTrue(hierarchy.assignSquadToDivision(division.id, hold.id, squads));
        assertTrue(hierarchy.assignSquadToDivision(division.id, flank.id, squads));
        assertTrue(hierarchy.assignSquadToDivision(division.id, reserve.id, squads));

        var positions = List.of(
                new CommanderTactics.SquadPosition(hold.id, 4, 0),
                new CommanderTactics.SquadPosition(flank.id, 12, 0),
                new CommanderTactics.SquadPosition(reserve.id, 30, 0));
        var initial = hierarchy.ensureCoordinationPlan(hold.id, positions, 0, 0);
        assertEquals("HOLD", initial.role());
        var flankTask = hierarchy.ensureCoordinationPlan(flank.id, positions, 0, 0);
        assertEquals("FLANK", flankTask.role());
        assertTrue(hierarchy.updateCoordinationFeedback(flank.id,
                ArmyHierarchy.CoordinationStatus.BLOCKED, "Путь перекрыт"));
        var saved = hierarchy.toJson();

        ArmyHierarchy restored = new ArmyHierarchy();
        restored.fromJson(saved);
        var restoredHold = restored.coordinationTask(hold.id);
        var restoredFlank = restored.coordinationTask(flank.id);
        var restoredReserve = restored.coordinationTask(reserve.id);
        assertEquals("HOLD", restoredHold.role());
        assertEquals("DIVISION", restoredFlank.echelon());
        assertEquals(ArmyHierarchy.CoordinationStatus.BLOCKED.name(), restoredFlank.status());
        assertEquals("Путь перекрыт", restoredFlank.reason());
        assertEquals("RESERVE", restoredReserve.role());

        // Same roster and nearby threat must not reshuffle the persisted assignments.
        var unchanged = restored.ensureCoordinationPlan(flank.id, positions, 3, 0);
        assertEquals("FLANK", unchanged.role());
        assertEquals(restoredFlank.flankSide(), unchanged.flankSide());
        assertEquals(ArmyHierarchy.CoordinationStatus.BLOCKED.name(), unchanged.status());
    }

    @Test
    void blockedFlankCanReverseAndReserveCanBePromotedExactlyOnce() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(47, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        Squads.Squad hold = squads.create("player", "Hold", List.of("hold-unit"));
        Squads.Squad flank = squads.create("player", "Flank", List.of("flank-unit"));
        Squads.Squad reserve = squads.create("player", "Reserve", List.of("reserve-unit"));
        assertTrue(hierarchy.assignSquad(corps.id, hold.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, flank.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, reserve.id, squads));
        var positions = List.of(
                new CommanderTactics.SquadPosition(hold.id, 4, 0),
                new CommanderTactics.SquadPosition(flank.id, 12, 0),
                new CommanderTactics.SquadPosition(reserve.id, 30, 0));
        hierarchy.ensureCoordinationPlan(hold.id, positions, 0, 0);
        var flankTask = hierarchy.coordinationTask(flank.id);
        assertTrue(hierarchy.reverseFlank(flank.id, 10, -10));
        assertEquals(-flankTask.flankSide(), hierarchy.coordinationTask(flank.id).flankSide());
        var promoted = hierarchy.activateReserve(hold.id, "Передняя линия перегружена");
        assertEquals(reserve.id, promoted.squadId());
        assertEquals("HOLD", promoted.role());
        assertEquals("Передняя линия перегружена", promoted.reason());
        assertNull(hierarchy.activateReserve(hold.id, "Повторный вызов"));
    }

    @Test
    void taskAndOrderGenerationsRejectLateFeedbackAndSurviveReload() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(48, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        Squads.Squad hold = squads.create("player", "Hold", List.of("hold-unit"));
        Squads.Squad flank = squads.create("player", "Flank", List.of("flank-unit"));
        Squads.Squad reserve = squads.create("player", "Reserve", List.of("reserve-unit"));
        assertTrue(hierarchy.assignSquad(corps.id, hold.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, flank.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, reserve.id, squads));
        var positions = List.of(
                new CommanderTactics.SquadPosition(hold.id, 2, 0),
                new CommanderTactics.SquadPosition(flank.id, 10, 0),
                new CommanderTactics.SquadPosition(reserve.id, 25, 0));
        var task = hierarchy.ensureCoordinationPlan(hold.id, positions, 0, 0);
        assertNotNull(task);
        assertTrue(task.generation() > 0);
        assertTrue(hierarchy.recordCoordinationOrder(hold.id, task.generation(), 11));
        assertTrue(hierarchy.updateCoordinationFeedback(hold.id, task.generation(), 11,
                ArmyHierarchy.CoordinationStatus.EXECUTING, "Движение начато"));
        assertFalse(hierarchy.updateCoordinationFeedback(hold.id, task.generation(), 10,
                ArmyHierarchy.CoordinationStatus.COMPLETED, "Запоздалое подтверждение"));
        assertEquals("EXECUTING", hierarchy.coordinationTask(hold.id).status());
        assertEquals(11, hierarchy.coordinationTask(hold.id).orderGeneration());

        var restored = new ArmyHierarchy();
        restored.fromJson(hierarchy.toJson());
        var receipt = restored.coordinationTask(hold.id);
        assertEquals(task.generation(), receipt.generation());
        assertEquals(11, receipt.orderGeneration());
        assertEquals("Движение начато", receipt.reason());

        String view = restored.viewJson(army.ref, squads);
        assertTrue(view.contains("\"taskSummary\""));
        assertTrue(view.contains("\"executing\":1"));
    }

    @Test
    void flankRetryIsLimitedToOneAndItsRetryCountPersists() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(49, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        Squads.Squad hold = squads.create("player", "Hold", List.of("hold-unit"));
        Squads.Squad flank = squads.create("player", "Flank", List.of("flank-unit"));
        assertTrue(hierarchy.assignSquad(corps.id, hold.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, flank.id, squads));
        var positions = List.of(
                new CommanderTactics.SquadPosition(hold.id, 2, 0),
                new CommanderTactics.SquadPosition(flank.id, 10, 0));
        hierarchy.ensureCoordinationPlan(hold.id, positions, 0, 0);
        var before = hierarchy.coordinationTask(flank.id);
        assertTrue(hierarchy.reverseFlank(flank.id, 10, -10));
        var after = hierarchy.coordinationTask(flank.id);
        assertEquals(1, after.flankRetries());
        assertEquals(-before.flankSide(), after.flankSide());
        assertFalse(hierarchy.reverseFlank(flank.id, 10, 10));
        var restored = new ArmyHierarchy();
        restored.fromJson(hierarchy.toJson());
        assertEquals(1, restored.coordinationTask(flank.id).flankRetries());
        assertFalse(restored.reverseFlank(flank.id, 10, 10));
    }

    @Test
    void coordinationGroupIncludesDivisionalSquadsWithoutDuplicates() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(50, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        ArmyHierarchy.Division division = hierarchy.createDivision(corps.id, "Division");
        Squads.Squad corpsSquad = squads.create("player", "Corps squad", List.of("corps-unit"));
        Squads.Squad divisionSquad = squads.create("player", "Division squad", List.of("division-unit"));
        assertTrue(hierarchy.assignSquad(corps.id, corpsSquad.id, squads));
        assertTrue(hierarchy.assignSquadToDivision(division.id, divisionSquad.id, squads));

        var group = hierarchy.coordinationGroup(corpsSquad.id, squads);
        assertEquals(2, group.size());
        assertTrue(group.stream().anyMatch(squad -> squad.id.equals(corpsSquad.id)));
        assertTrue(group.stream().anyMatch(squad -> squad.id.equals(divisionSquad.id)));
    }

    @Test
    void staleOrderCannotOverwriteNewerGenerationOrCompleteItsTask() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(51, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        Squads.Squad hold = squads.create("player", "Hold", List.of("hold-unit"));
        Squads.Squad flank = squads.create("player", "Flank", List.of("flank-unit"));
        assertTrue(hierarchy.assignSquad(corps.id, hold.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, flank.id, squads));
        var positions = List.of(new CommanderTactics.SquadPosition(hold.id, 1, 0),
                new CommanderTactics.SquadPosition(flank.id, 8, 0));
        var task = hierarchy.ensureCoordinationPlan(hold.id, positions, 0, 0);
        assertTrue(hierarchy.recordCoordinationOrder(hold.id, task.generation(), 12));
        assertFalse(hierarchy.recordCoordinationOrder(hold.id, task.generation(), 11));
        assertFalse(hierarchy.updateCoordinationFeedback(hold.id, task.generation(), 11,
                ArmyHierarchy.CoordinationStatus.COMPLETED, "old completion"));
        assertTrue(hierarchy.updateCoordinationFeedback(hold.id, task.generation(), 12,
                ArmyHierarchy.CoordinationStatus.EXECUTING, "current order"));
        assertEquals("EXECUTING", hierarchy.coordinationTask(hold.id).status());
        assertEquals(12, hierarchy.coordinationTask(hold.id).orderGeneration());
    }

    @Test
    void reserveReceivesFrontLineCoordinatesAndKeepsThreatCentroid() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(52, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        Squads.Squad hold = squads.create("player", "Hold", List.of("hold-unit"));
        Squads.Squad flank = squads.create("player", "Flank", List.of("flank-unit"));
        Squads.Squad reserve = squads.create("player", "Reserve", List.of("reserve-unit"));
        assertTrue(hierarchy.assignSquad(corps.id, hold.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, flank.id, squads));
        assertTrue(hierarchy.assignSquad(corps.id, reserve.id, squads));
        var positions = List.of(new CommanderTactics.SquadPosition(hold.id, 4, 2),
                new CommanderTactics.SquadPosition(flank.id, 12, 2),
                new CommanderTactics.SquadPosition(reserve.id, 30, 2));
        hierarchy.ensureCoordinationPlan(hold.id, positions, 18, 9);
        var promoted = hierarchy.activateReserve(hold.id, "Линия перегружена", 7, 3);
        assertNotNull(promoted);
        assertEquals(7, promoted.targetX());
        assertEquals(3, promoted.targetZ());
        assertEquals(18, promoted.threatX());
        assertEquals(9, promoted.threatZ());
    }

    @Test
    void participantReceiptsSurviveSquadSaveAndRestore() {
        Squads squads = new Squads();
        Squads.MemberRef external = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB,
                "external:guard-1");
        Squads.Squad squad = squads.createMixed("player", "Mixed", List.of("troop-1"), List.of(external));
        squads.command(squad.id, Squads.Order.move(20, 25), false);
        long generation = squad.orderGeneration();
        squads.setParticipantFeedback(squad.id, external, generation,
                new Squads.ParticipantFeedback("COMPLETED", "Позиция занята",
                        true, false, false, 0.25, generation));

        String saved = squads.toJson();
        Squads restored = new Squads();
        restored.fromJson(saved);
        Squads.Squad restoredSquad = restored.get(squad.id);
        assertNotNull(restoredSquad);
        var receipt = restoredSquad.participantFeedback.get(external);
        assertNotNull(receipt);
        assertEquals("COMPLETED", receipt.state());
        assertEquals("Позиция занята", receipt.reason());
        assertEquals(generation, receipt.generation());
        assertTrue(restored.nonTroopParticipantsComplete(restoredSquad, Squads.Kind.MOVE));
        assertTrue(restored.nonTroopParticipantsSucceeded(restoredSquad, Squads.Kind.MOVE));
    }

    @Test
    void nonTerminalParticipantReceiptRestartsAsWaitingForAdapterRebind() {
        Squads squads = new Squads();
        Squads.MemberRef worker = new Squads.MemberRef(Squads.MemberKind.WORKER, "worker:mill-1");
        Squads.Squad squad = squads.createMixed("player", "Workers", List.of("troop-2"), List.of(worker));
        squads.command(squad.id, Squads.Order.move(30, 35), false);
        long generation = squad.orderGeneration();
        squads.setParticipantFeedback(squad.id, worker, generation,
                new Squads.ParticipantFeedback("EXECUTING", "Маршрут построен",
                        true, true, false, 5.0, generation));

        Squads restored = new Squads();
        restored.fromJson(squads.toJson());
        var receipt = restored.get(squad.id).participantFeedback.get(worker);
        assertNotNull(receipt);
        assertEquals("WAITING", receipt.state());
        assertFalse(receipt.loaded());
        assertEquals(generation, receipt.generation());
        assertFalse(restored.nonTroopParticipantsComplete(restored.get(squad.id), Squads.Kind.MOVE));
    }

    @Test
    void directDivisionOrderDoesNotLeakIntoSiblingDivision() {
        ArmyHierarchy hierarchy = new ArmyHierarchy();
        Squads squads = new Squads();
        ArmyHierarchy.ArmyNode army = hierarchy.ensureArmy(43, "Army", "player", "realm");
        ArmyHierarchy.Corps corps = hierarchy.createCorps(army.ref, "Corps");
        ArmyHierarchy.Division firstDivision = hierarchy.createDivision(corps.id, "First");
        ArmyHierarchy.Division secondDivision = hierarchy.createDivision(corps.id, "Second");
        Squads.Squad first = squads.create("player", "First squad", List.of("troop-5"));
        Squads.Squad second = squads.create("player", "Second squad", List.of("troop-6"));
        assertTrue(hierarchy.assignSquadToDivision(firstDivision.id, first.id, squads));
        assertTrue(hierarchy.assignSquadToDivision(secondDivision.id, second.id, squads));

        ArmyHierarchy.DispatchStats result = hierarchy.commandDivision(firstDivision.id, squads,
                Squads.Order.move(12, 13), false, new CommandDelegation());

        assertEquals(new ArmyHierarchy.DispatchStats(1, 0, 0), result);
        assertEquals(Squads.Kind.MOVE, first.current().kind());
        assertNull(second.current());
    }
}
