package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MusterOperationOrderTest {
    @Test
    void rotatesToTheOperationAfterTheLastServedArmy() {
        List<String> pending = List.of("army-a", "army-b", "army-c");
        assertEquals(1, MusterOperationOrder.nextIndex(pending, "army-a"));
        assertEquals(2, MusterOperationOrder.nextIndex(pending, "army-b"));
        assertEquals(0, MusterOperationOrder.nextIndex(pending, "army-c"));
    }

    @Test
    void restartsSafelyWhenLastOperationIsNoLongerPending() {
        assertEquals(0, MusterOperationOrder.nextIndex(List.of("army-b", "army-c"), "army-a"));
        assertEquals(0, MusterOperationOrder.nextIndex(List.of(), "army-a"));
        assertEquals(0, MusterOperationOrder.nextIndex(null, "army-a"));
    }
}
