package dev.worldforge.troops.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ExternalOrderQueuePolicyTest {
    @Test
    void acceptsQueueWhenNoActiveOrderExists() {
        assertTrue(ExternalOrderQueuePolicy.canAppend(false, 0));
        assertTrue(ExternalOrderQueuePolicy.canAppend(false, 32));
    }

    @Test
    void capsQueuedOrdersBehindAnActiveOrder() {
        assertTrue(ExternalOrderQueuePolicy.canAppend(true, 0));
        assertTrue(ExternalOrderQueuePolicy.canAppend(true, 31));
        assertFalse(ExternalOrderQueuePolicy.canAppend(true, 32));
        assertFalse(ExternalOrderQueuePolicy.canAppend(true, 33));
        assertFalse(ExternalOrderQueuePolicy.canAppend(true, -1));
    }

    @Test
    void rejectsNonFiniteOrderCoordinates() {
        assertTrue(ExternalOrderQueuePolicy.validCoordinates(0.0, -120.5));
        assertFalse(ExternalOrderQueuePolicy.validCoordinates(Double.NaN, 0.0));
        assertFalse(ExternalOrderQueuePolicy.validCoordinates(0.0, Double.POSITIVE_INFINITY));
        assertFalse(ExternalOrderQueuePolicy.validCoordinates(Double.NEGATIVE_INFINITY, 1.0));
    }

    @Test
    void rejectsMalformedPersistedOrdersAndStopQueueEntries() {
        assertTrue(ExternalOrderQueuePolicy.validPersistedOrder(1, 8, 0, 10.0, -4.0));
        assertFalse(ExternalOrderQueuePolicy.validPersistedOrder(-1, 8, 0, 10.0, -4.0));
        assertFalse(ExternalOrderQueuePolicy.validPersistedOrder(8, 8, 0, 10.0, -4.0));
        assertFalse(ExternalOrderQueuePolicy.validPersistedOrder(0, 8, 0, 10.0, -4.0));
        assertFalse(ExternalOrderQueuePolicy.validPersistedOrder(1, 8, 0, Double.NaN, -4.0));
    }
}
