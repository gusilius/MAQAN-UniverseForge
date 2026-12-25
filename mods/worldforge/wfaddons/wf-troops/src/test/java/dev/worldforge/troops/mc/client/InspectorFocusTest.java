package dev.worldforge.troops.mc.client;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class InspectorFocusTest {
    @Test
    void inspectingMemberDoesNotChangeMixedCommandRecipients() {
        CommandSelection commands = new CommandSelection();
        commands.applyResolved("squad-a", List.of("soldier-a", "soldier-b"), 0);
        commands.applyResolved("", List.of("worker-c"), 2);
        CommandSelection.Snapshot before = commands.snapshot();
        List<String> recipients = commands.entityIds();

        InspectorFocus focus = new InspectorFocus();
        focus.focus("worker-c", recipients);

        assertEquals("worker-c", focus.id());
        assertEquals(before, commands.snapshot());
        assertEquals(List.of("soldier-a", "soldier-b", "worker-c"), commands.entityIds());
    }

    @Test
    void singleUnitBecomesFocusAndSquadCommanderIsDefaultForSquad() {
        InspectorFocus focus = new InspectorFocus();
        assertEquals("unit-a", focus.update(List.of("unit-a"), "player", "",
                id -> true));
        assertEquals("commander", focus.update(List.of("commander", "unit-b"), "player",
                "commander", id -> true));
    }

    @Test
    void playerIsDefaultForMixedSelectionAndWhenSelectionClears() {
        InspectorFocus focus = new InspectorFocus();
        assertEquals("player", focus.update(List.of("player", "unit-a"), "player", "",
                id -> true));
        assertEquals("player", focus.update(List.of(), "player", "", id -> true));
    }

    @Test
    void explicitFocusSurvivesUntilSelectionChangesOrEntityDisappears() {
        InspectorFocus focus = new InspectorFocus();
        focus.focus("unit-b", List.of("player", "unit-a", "unit-b"));
        assertEquals("unit-b", focus.update(List.of("player", "unit-a", "unit-b"),
                "player", "", id -> true));
        assertEquals("player", focus.update(List.of("player", "unit-a"), "player", "",
                id -> true));
        assertEquals("player", focus.update(List.of("player", "unit-a"), "player", "",
                id -> false));
    }

    @Test
    void selectedOrderChangeDoesNotLoseFocusWhenSameRecipientsRemain() {
        InspectorFocus focus = new InspectorFocus();
        focus.focus("unit-b", List.of("player", "unit-a", "unit-b"));
        assertEquals("unit-b", focus.update(List.of("unit-b", "unit-a", "player"),
                "player", "", id -> true));
    }
}
