package dev.worldforge.troops;

import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CampaignDeathFinalizerTest {
    private static final String CHARACTER = "00000000-0000-0000-0000-000000000001";
    private static final String ENTITY = "00000000-0000-0000-0000-000000000002";

    @Test
    void completedReceiptStillDiscardsReMaterializedBodyWithoutRepeatingCharacterMutation() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        var pending = new MilitaryDeathLedger.Pending(CHARACTER, ENTITY, 42, "campaign battle test");
        assertTrue(ledger.stage(pending));
        assertTrue(ledger.complete(CHARACTER));
        MilitaryDeathLedger restored = new MilitaryDeathLedger();
        restored.fromJson(ledger.toJson());

        List<String> discarded = new ArrayList<>();
        List<MilitaryDeathLedger.Pending> completed = new ArrayList<>();
        CampaignDeathFinalizer.finalizeDeath(CHARACTER, ENTITY, 42, "campaign battle test",
                restored, () -> fail("completed receipt must not be persisted again"),
                p -> { completed.add(p); return true; }, discarded::add);

        assertTrue(completed.isEmpty());
        assertEquals(List.of(ENTITY), discarded);
        assertTrue(restored.hasCompletedEntity(ENTITY));
    }

    @Test
    void persistsPendingReceiptBeforeCharacterCompletionAndThenDiscardsBody() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        List<String> order = new ArrayList<>();
        CampaignDeathFinalizer.finalizeDeath(CHARACTER, ENTITY, 42, "campaign battle test",
                ledger, () -> { order.add("persist"); assertNotNull(ledger.get(CHARACTER)); return true; },
                pending -> { order.add("complete"); assertEquals(ENTITY, pending.troopEntityId()); return ledger.complete(CHARACTER); },
                id -> order.add("discard"));
        assertEquals(List.of("persist", "complete", "discard"), order);
        assertTrue(ledger.hasCompletedEntity(ENTITY));
    }

    @Test
    void failedDurableStageDoesNotCompleteCharacterOrDiscardBody() {
        MilitaryDeathLedger ledger = new MilitaryDeathLedger();
        List<String> order = new ArrayList<>();
        assertThrows(IllegalStateException.class, () -> CampaignDeathFinalizer.finalizeDeath(
                CHARACTER, ENTITY, 42, "campaign battle test", ledger,
                () -> { order.add("persist"); return false; },
                pending -> { order.add("complete"); return true; },
                id -> order.add("discard")));
        assertEquals(List.of("persist"), order);
        assertNotNull(ledger.get(CHARACTER));
        assertFalse(ledger.hasCompletedEntity(ENTITY));
    }

    @Test
    void stagedIntentSurvivesRestartAndRetriesAfterCharacterPersistenceWasInterrupted() {
        MilitaryDeathLedger beforeCrash = new MilitaryDeathLedger();
        var pending = new MilitaryDeathLedger.Pending(CHARACTER, ENTITY, 42, "campaign battle test");
        assertTrue(beforeCrash.stage(pending));
        String durableSnapshot = beforeCrash.toJson();

        MilitaryDeathLedger afterRestart = new MilitaryDeathLedger();
        afterRestart.fromJson(durableSnapshot);
        List<String> order = new ArrayList<>();
        List<String> discarded = new ArrayList<>();

        // Simulate the first retry finding the canonical Character estate already persisted,
        // but the terminal ledger acknowledgement not yet committed.
        assertThrows(IllegalStateException.class, () -> CampaignDeathFinalizer.finalizeDeath(
                CHARACTER, ENTITY, 42, "campaign battle test", afterRestart,
                () -> { order.add("persist"); assertEquals(pending, afterRestart.get(CHARACTER)); return true; },
                ignored -> { order.add("complete-interrupted"); return false; },
                discarded::add));
        assertEquals(List.of("persist", "complete-interrupted"), order);
        assertTrue(discarded.isEmpty());
        assertEquals(pending, afterRestart.get(CHARACTER));

        // The next server tick/restart retries the same pending receipt and commits the tombstone.
        CampaignDeathFinalizer.finalizeDeath(CHARACTER, ENTITY, 42, "campaign battle test",
                afterRestart, () -> { order.add("persist-retry"); return true; },
                ignored -> { order.add("complete-retry"); return afterRestart.complete(CHARACTER); },
                discarded::add);
        assertEquals(List.of("persist", "complete-interrupted", "persist-retry", "complete-retry"),
                order);
        assertTrue(afterRestart.hasCompletedEntity(ENTITY));
        assertEquals(List.of(ENTITY), discarded);
    }

    @Test
    void legacyVirtualDefenderWithoutCharacterStillGetsBodyCleanup() {
        List<String> discarded = new ArrayList<>();
        CampaignDeathFinalizer.finalizeDeath("", ENTITY, 42, "fort siege test",
                new MilitaryDeathLedger(), () -> fail("no Character receipt expected"),
                pending -> fail("no Character completion expected"), discarded::add);
        assertEquals(List.of(ENTITY), discarded);
    }
}