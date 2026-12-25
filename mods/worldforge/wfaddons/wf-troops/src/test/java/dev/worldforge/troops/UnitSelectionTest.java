package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class UnitSelectionTest {
    @Test
    void boxSelectsVisibleUnitFootprintsThatIntersectTheMarquee() {
        UnitSelection selection = new UnitSelection();
        List<UnitSelection.Screen> units = List.of(
                new UnitSelection.Screen("inside", "soldier", 10, 10, 2, true),
                new UnitSelection.Screen("edge", "soldier", 22, 10, 3, true),
                new UnitSelection.Screen("outside", "soldier", 30, 10, 2, true),
                new UnitSelection.Screen("hidden", "soldier", 10, 10, 4, false));

        assertEquals(2, selection.box(units, 0, 0, 20, 20, false));
        assertEquals(Set.of("inside", "edge"), selection.selected());
    }

    @Test
    void shiftBoxTogglesIntersectingUnitsWithoutDuplicatingIds() {
        UnitSelection selection = new UnitSelection();
        selection.set(List.of("kept", "toggle-off"));
        List<UnitSelection.Screen> units = List.of(
                new UnitSelection.Screen("toggle-off", "worker", 5, 5, 2, true),
                new UnitSelection.Screen("toggle-on", "worker", 8, 8, 2, true),
                new UnitSelection.Screen("toggle-on", "worker", 8, 8, 2, true));

        assertEquals(2, selection.box(units, 0, 0, 10, 10, true));
        assertEquals(Set.of("kept", "toggle-on"), selection.selected());
    }

    @Test
    void ordinaryBoxReplacesSelectionAndInvalidCoordinatesAreIgnored() {
        UnitSelection selection = new UnitSelection();
        selection.set(List.of("old"));
        assertEquals(0, selection.box(
                List.of(new UnitSelection.Screen("bad", "soldier", Double.NaN, 2, 5, true)),
                0, 0, 10, 10, false));
        assertTrue(selection.selected().isEmpty(),
                "a valid ordinary marquee replaces the old selection even when every candidate is invalid");
        assertEquals(0, selection.box(List.of(), Double.NaN, 0, 10, 10, true));
        assertTrue(selection.selected().isEmpty(),
                "an invalid marquee must leave the current (already empty) selection unchanged");
    }

    @Test
    void shiftClickAndDoubleClickKeepExistingSelectionSemantics() {
        UnitSelection selection = new UnitSelection();
        List<UnitSelection.Screen> units = List.of(
                new UnitSelection.Screen("a", "archer", 10, 10, 5, true),
                new UnitSelection.Screen("b", "archer", 30, 10, 5, true),
                new UnitSelection.Screen("c", "worker", 50, 10, 5, true));

        assertTrue(selection.click(units, 10, 10, false, 100));
        assertTrue(selection.click(units, 30, 10, true, 200));
        assertEquals(Set.of("a", "b"), selection.selected());
        assertTrue(selection.click(units, 10, 10, true, 250));
        assertEquals(Set.of("b"), selection.selected());
        assertTrue(selection.click(units, 10, 10, false, 300));
        assertTrue(selection.click(units, 10, 10, false, 400));
        assertEquals(Set.of("a", "b"), selection.selected());
    }
    @Test
    void shiftClickBreaksTheDoubleClickGesture() {
        UnitSelection selection = new UnitSelection();
        List<UnitSelection.Screen> units = List.of(
                new UnitSelection.Screen("a", "archer", 10, 10, 5, true),
                new UnitSelection.Screen("b", "archer", 30, 10, 5, true));

        assertTrue(selection.click(units, 10, 10, false, 100));
        assertTrue(selection.click(units, 30, 10, true, 200));
        assertTrue(selection.click(units, 10, 10, false, 250));

        assertEquals(Set.of("a"), selection.selected(),
                "a modifier-click must prevent the next ordinary click from completing an old double-click");
    }

}
