package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CampaignCaptiveLedgerTest {
    private static CampaignCaptiveLedger.Captive captive(String entity, String character, int severity, int ticks) {
        return new CampaignCaptiveLedger.Captive(entity, character, "infantry",
                "realm-loser", "realm-winner", "campaign:42:war:7", 0,
                "minecraft:overworld", 10, 20, severity > 0, severity, ticks,
                CampaignCaptiveLedger.Status.HELD);
    }

    @Test
    void replayReceiptRejectsChangedCharacterUnitAndLocationAfterReload() {
        CampaignCaptiveLedger ledger = new CampaignCaptiveLedger();
        CampaignCaptiveLedger.Captive original = captive("entity-replay", "character-a", 2, 2400);
        assertTrue(ledger.capture(original));

        CampaignCaptiveLedger restored = new CampaignCaptiveLedger();
        restored.fromJson(ledger.toJson());
        assertFalse(restored.capture(original), "exact replay must be idempotent");
        assertThrows(IllegalStateException.class, () -> restored.capture(
                new CampaignCaptiveLedger.Captive("entity-replay", "character-b", "infantry",
                        "realm-loser", "realm-winner", "campaign:42:war:7", 0,
                        "minecraft:overworld", 10, 20, true, 2, 2400,
                        CampaignCaptiveLedger.Status.HELD)));
        assertThrows(IllegalStateException.class, () -> restored.capture(
                new CampaignCaptiveLedger.Captive("entity-replay", "character-a", "archer",
                        "realm-loser", "realm-winner", "campaign:42:war:7", 0,
                        "minecraft:overworld", 10, 20, true, 2, 2400,
                        CampaignCaptiveLedger.Status.HELD)));
        assertThrows(IllegalStateException.class, () -> restored.capture(
                new CampaignCaptiveLedger.Captive("entity-replay", "character-a", "infantry",
                        "realm-loser", "realm-winner", "campaign:42:war:7", 0,
                        "minecraft:overworld", 11, 20, true, 2, 2400,
                        CampaignCaptiveLedger.Status.HELD)));
    }

    @Test
    void healingPlanDoesNotMutateLedgerUntilCanonicalCharacterWasPersisted() {
        CampaignCaptiveLedger ledger = new CampaignCaptiveLedger();
        ledger.capture(captive("entity-1", "character-1", 2, 2400));

        List<CampaignCaptiveLedger.HealingStep> first = ledger.planHealing(100);
        assertEquals(1, first.size());
        assertEquals(0, first.get(0).healedPoints());
        assertEquals(2400, ledger.get("entity-1").healingTicks());
        assertTrue(ledger.applyHealing(first.get(0)));
        assertEquals(2300, ledger.get("entity-1").healingTicks());

        for (int i = 0; i < 10; i++) {
            CampaignCaptiveLedger.HealingStep step = ledger.planHealing(100).get(0);
            assertEquals(0, step.healedPoints());
            assertTrue(ledger.applyHealing(step));
        }
        CampaignCaptiveLedger.HealingStep due = ledger.planHealing(100).get(0);
        assertEquals(1, due.healedPoints());
        assertEquals(2, ledger.get("entity-1").woundSeverity(),
                "planning must not claim a wound healed before canonical persistence");
        assertTrue(ledger.applyHealing(due));
        assertEquals(1, ledger.get("entity-1").woundSeverity());
        assertFalse(ledger.applyHealing(due), "a healing receipt cannot be applied twice");
    }

    @Test
    void healingAdvancesOnlyHeldCaptivesAndCanFinishAllWounds() {
        CampaignCaptiveLedger ledger = new CampaignCaptiveLedger();
        ledger.capture(captive("entity-1", "character-1", 1, 1200));
        CampaignCaptiveLedger.Captive released = ledger.transition(
                "entity-1", "realm-winner", CampaignCaptiveLedger.Status.RELEASED);
        assertNotNull(released);
        assertEquals(CampaignCaptiveLedger.Status.RELEASED, released.status());
        assertNull(ledger.transition("entity-1", "realm-winner", CampaignCaptiveLedger.Status.RELEASED),
                "a completed release cannot be replayed as a second state transition");
        assertTrue(ledger.planHealing(1200).isEmpty());
        assertEquals(0, ledger.advanceHealing(1200).size());
    }

    @Test
    void legacyHealingAggregatesPointsForSharedCanonicalCharacter() {
        CampaignCaptiveLedger ledger = new CampaignCaptiveLedger();
        ledger.capture(captive("entity-1", "character-shared", 1, 1200));
        ledger.capture(captive("entity-2", "character-shared", 1, 1200));
        assertEquals(2, ledger.advanceHealing(1200).get("character-shared"));
    }
}
