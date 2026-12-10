package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MilitaryDeathLedgerTest {
    private static final String CHARACTER = "00000000-0000-0000-0000-000000000001";
    private static final String ENTITY = "00000000-0000-0000-0000-000000000002";

    private static MilitaryDeathLedger.Pending pending() {
        return new MilitaryDeathLedger.Pending(CHARACTER, ENTITY, 42, "mob");
    }

    @Test
    void completedDeathRemainsAQueryableTerminalTombstoneAfterRoundTrip() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        assertTrue(ledger.stage(pending()));
        assertTrue(ledger.complete(CHARACTER));
        assertEquals(0, ledger.size());
        assertEquals(1, ledger.completedSize());
        assertTrue(ledger.hasCompletedEntity(ENTITY));
        assertEquals(pending(), ledger.completedEntity(ENTITY));

        MilitaryDeathLedger restored = new MilitaryDeathLedger();
        restored.fromJson(ledger.toJson());
        assertTrue(restored.pending().isEmpty());
        assertTrue(restored.hasCompletedEntity(ENTITY));
        assertEquals(pending(), restored.completedEntity(ENTITY));
    }

    @Test
    void exactCompletedDeathReplayIsIdempotentButDifferentDeathIsRejected() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        assertTrue(ledger.stage(pending()));
        assertTrue(ledger.complete(CHARACTER));
        assertFalse(ledger.stage(pending()), "same terminal receipt must be an idempotent replay");
        var conflictingCause = new MilitaryDeathLedger.Pending(CHARACTER, ENTITY, 43, "fall");
        assertThrows(IllegalStateException.class, () -> ledger.stage(conflictingCause));

        var anotherEntitySameCharacter = new MilitaryDeathLedger.Pending(
                CHARACTER, "00000000-0000-0000-0000-000000000003", 43, "fall");
        assertThrows(IllegalStateException.class, () -> ledger.stage(anotherEntitySameCharacter));
        assertEquals(1, ledger.completedSize());
        assertEquals(0, ledger.size());
    }

    @Test
    void pendingDeathStillRetriesAndLegacySnapshotsRemainReadable() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        ledger.fromJson("{\"format\":\"wf-military-death-outbox/1\",\"pending\":["
                + "{\"character\":\"" + CHARACTER + "\",\"entity\":\"" + ENTITY
                + "\",\"year\":42,\"cause\":\"mob\"}]}");
        assertEquals(1, ledger.size());
        assertEquals(pending(), ledger.get(CHARACTER));
        assertFalse(ledger.hasCompletedEntity(ENTITY));

        MilitaryDeathLedger restored = new MilitaryDeathLedger();
        restored.fromJson(ledger.toJson());
        assertEquals(pending(), restored.get(CHARACTER));
        assertFalse(restored.hasCompletedEntity(ENTITY));
    }

    @Test
    void refusesDuplicateEntityAcrossPendingAndCompletedReceipts() {
        String duplicate = "{\"format\":\"wf-military-death-outbox/2\","
                + "\"pending\":[{\"character\":\"" + CHARACTER + "\",\"entity\":\"" + ENTITY
                + "\",\"year\":42,\"cause\":\"mob\"}],"
                + "\"completed\":[{\"character\":\"00000000-0000-0000-0000-000000000003\","
                + "\"entity\":\"" + ENTITY + "\",\"year\":43,\"cause\":\"mob\"}]}";
        assertThrows(IllegalArgumentException.class, () -> new MilitaryDeathLedger().fromJson(duplicate));
    }

    @Test
    void restoreRejectsSameCharacterAcrossPendingAndCompletedReceipts() {
        String duplicateCharacter = "{\"format\":\"wf-military-death-outbox/2\","
                + "\"pending\":[{\"character\":\"" + CHARACTER + "\",\"entity\":\"" + ENTITY
                + "\",\"year\":42,\"cause\":\"mob\"}],"
                + "\"completed\":[{\"character\":\"" + CHARACTER
                + "\",\"entity\":\"00000000-0000-0000-0000-000000000003\","
                + "\"year\":43,\"cause\":\"fall\"}]}";
        assertThrows(IllegalArgumentException.class,
                () -> new MilitaryDeathLedger().fromJson(duplicateCharacter));
    }

    @Test
    void explicitRollbackReopensOnlyTheExactUnacknowledgedReceipt() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        ledger.stage(pending());
        ledger.complete(CHARACTER);
        assertTrue(ledger.reopen(pending()));
        assertEquals(pending(), ledger.get(CHARACTER));
        assertFalse(ledger.hasCompletedEntity(ENTITY));
        assertFalse(ledger.reopen(pending()));

        ledger.complete(CHARACTER);
        var conflicting = new MilitaryDeathLedger.Pending(CHARACTER, ENTITY, 43, "fall");
        assertFalse(ledger.reopen(conflicting));
        assertTrue(ledger.hasCompletedEntity(ENTITY));
    }

    @Test
    void rejectsReplayingDifferentDeathForAnAlreadyCompletedBody() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        ledger.stage(pending());
        ledger.complete(CHARACTER);
        var conflicting = new MilitaryDeathLedger.Pending(CHARACTER, ENTITY, 43, "fall");
        assertThrows(IllegalStateException.class, () -> ledger.stage(conflicting));
    }
}
