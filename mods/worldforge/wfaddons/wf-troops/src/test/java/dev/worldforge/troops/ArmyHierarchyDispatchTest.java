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
