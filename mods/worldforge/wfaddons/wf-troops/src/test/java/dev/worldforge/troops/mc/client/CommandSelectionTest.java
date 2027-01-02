package dev.worldforge.troops.mc.client;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CommandSelectionTest {
    @Test
    void mixedSelectionCountsSquadsAndStandaloneUnitsAsSeparateObjects() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("squad-a", List.of("a1", "a2", "a3"), 0);
        selection.applyResolved("squad-b", List.of("b1", "b2"), 2);
        selection.applyResolved("", List.of("npc-1"), 2);
        selection.applyResolved("", List.of("npc-2"), 2);

        assertEquals(4, selection.objectCount());
        assertEquals(2, selection.squadCount());
        assertEquals(2, selection.individualCount());
        assertEquals(7, selection.entityIds().size());
    }

    @Test
    void pinnedPlayerBodyCanBeAddedWithoutReplacingTheCurrentMixedSelection() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("squad-a", List.of("soldier-1", "soldier-2"), 0);
        selection.addIndividuals(List.of("player", "player"));

        assertEquals(List.of("player"), selection.individualIds());
        assertEquals(List.of("soldier-1", "soldier-2", "player"), selection.entityIds());
        assertEquals(2, selection.objectCount());
        selection.addIndividuals(List.of("player"));
        assertEquals(1, selection.individualCount());
    }

    @Test
    void removingPinnedPlayerDoesNotMutateSelectedSquadRoster() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("squad-a", List.of("soldier-1", "soldier-2"), 0);
        selection.addIndividuals(List.of("player"));
        selection.removeIndividual("player");
        assertEquals(List.of("soldier-1", "soldier-2"), selection.entityIds());
        assertEquals(List.of("soldier-1", "soldier-2"), selection.squads().get("squad-a"));
    }

    @Test
    void addingSquadDoesNotPermanentlyMergeStandaloneUnitsIntoItsRoster() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("", List.of("worker"), 0);
        selection.applyResolved("squad-a", List.of("soldier-1", "soldier-2"), 2);

        assertEquals(Map.of("squad-a", List.of("soldier-1", "soldier-2")), selection.squads());
        assertEquals(List.of("worker"), selection.individualIds());
        assertEquals(2, selection.objectCount());
    }

    @Test
    void shiftSelectingSquadMemberConvertsWholeTemporarySquadToIndividuals() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("squad-a", List.of("a1", "a2", "a3"), 0);
        selection.selectIndividual("a2", true);

        assertTrue(selection.squads().isEmpty());
        assertEquals(List.of("a1", "a2", "a3"), selection.individualIds());
        assertEquals(3, selection.objectCount());
        assertEquals(List.of("a1", "a2", "a3"), selection.entityIds());
    }

    @Test
    void shiftConvertingSquadAtSelectionLimitNeverDropsClickedMember() {
        CommandSelection selection = new CommandSelection();
        List<String> members = java.util.stream.IntStream.range(0, 200)
                .mapToObj(i -> "unit-" + i).toList();
        selection.applyResolved("large-squad", members, 0);
        selection.selectIndividual("unit-199", true);

        assertTrue(selection.squads().isEmpty());
        assertEquals(200, selection.individualIds().size());
        assertTrue(selection.individualIds().contains("unit-199"));
        assertEquals(200, selection.entityIds().size());
    }

    @Test
    void controlGroupSnapshotRestoresObjectKindsWithoutDuplicates() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("squad-a", List.of("a1", "a2"), 0);
        selection.applyResolved("", List.of("npc"), 2);
        CommandSelection.Snapshot snapshot = selection.snapshot();

        CommandSelection restored = new CommandSelection();
        restored.restore(snapshot);

        assertEquals(snapshot, restored.snapshot());
        assertEquals(2, restored.objectCount());
        assertEquals(3, restored.entityIds().size());
    }

    @Test
    void repeatedMarqueeHitsForSameSquadAreIdempotent() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("squad-a", List.of("a1", "a2"), 2);
        selection.applyResolved("squad-a", List.of("a1", "a2"), 2);

        assertEquals(1, selection.objectCount());
        assertEquals(1, selection.squadCount());
    }

    @Test
    void standaloneUnitToggleDoesNotChangeSquadMembership() {
        CommandSelection selection = new CommandSelection();
        selection.applyResolved("squad-a", List.of("a1", "a2"), 0);
        selection.applyResolved("", List.of("npc"), 2);
        selection.applyResolved("", List.of("npc"), 1);

        assertEquals(Map.of("squad-a", List.of("a1", "a2")), selection.squads());
        assertTrue(selection.individualIds().isEmpty());
        assertEquals(1, selection.objectCount());
    }
}
