package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CampaignFortOutcomeTest {
    @Test
    void fortBattleLossesAndCaptureSurviveRestartAndCannotBeAppliedTwice() {
        Forts forts = new Forts();
        Forts.Fort fort = forts.create("North Keep", "old-owner", "realm-defender",
                "minecraft:overworld", 120, 240, 24, 3);
        fort.garrison = 5;
        fort.capture = 0.65;
        fort.sinceHit = 2.5;

        // Army attacks the keep: two defenders die, three return under the victor's control.
        assertTrue(forts.applyCampaignBattleOutcome("campaign:8:war:3", fort.id,
                "realm-defender", "realm-attacker", 3));
        assertEquals(3, fort.garrison);
        assertEquals("realm-attacker", fort.realm);
        assertEquals("", fort.owner);

        String saved = forts.toJson();
        Forts restored = new Forts();
        restored.fromJson(saved);
        Forts.Fort recovered = restored.get(fort.id);
        assertNotNull(recovered);
        assertEquals(3, recovered.garrison);
        assertEquals("realm-attacker", recovered.realm);
        assertEquals(2.5, recovered.sinceHit);

        // Replaying after restart is a no-op, not another casualty application.
        assertFalse(restored.applyCampaignBattleOutcome("campaign:8:war:3", fort.id,
                "realm-defender", "realm-attacker", 3));
        assertEquals(3, recovered.garrison);
        assertEquals("realm-attacker", recovered.realm);
        assertThrows(IllegalStateException.class, () -> restored.applyCampaignBattleOutcome(
                "campaign:8:war:3", fort.id, "realm-defender", "realm-attacker", 2));
    }

    @Test
    void defenderVictoryKeepsFortOwnerAndUpdatesSurvivorCount() {
        Forts forts = new Forts();
        Forts.Fort fort = forts.create("East Watch", "owner", "realm-a",
                "minecraft:overworld", 0, 0, 16, 2);
        fort.garrison = 7;

        assertTrue(forts.applyCampaignBattleOutcome("campaign:defend", fort.id,
                "realm-a", "realm-a", 4));
        assertEquals("owner", fort.owner);
        assertEquals("realm-a", fort.realm);
        assertEquals(4, fort.garrison);
    }

    @Test
    void siegeProgressAndOutcomeReceiptsArePersistedTogether() {
        Forts forts = new Forts();
        Forts.Fort fort = forts.create("South Gate", "owner", "realm-a",
                "minecraft:overworld", 10, 10, 20, 1);
        fort.capture = 0.4;
        fort.sinceHit = 4.0;
        forts.applyCampaignBattleOutcome("campaign:siege", fort.id, "realm-a", "realm-b", 1);

        Forts restored = new Forts();
        restored.fromJson(forts.toJson());
        Forts.Fort recovered = restored.get(fort.id);
        assertEquals(0, recovered.capture);
        assertEquals(4.0, recovered.sinceHit);
        assertTrue(restored.hasCampaignOutcome("campaign:siege", fort.id));
    }
}
