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
        assertEquals("fort:" + fort.id, fort.owner);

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
    void campaignSiegeDamagesWallsAndFiresTowersButNeverCapturesLocally() {
        Forts forts = new Forts();
        Forts.Fort fort = forts.create("Assault Keep", "defender", "realm-defender",
                "minecraft:overworld", 0, 0, 20, 3);
        double initialWall = fort.wall;
        fort.garrison = 37; // saved roster includes defenders whose chunks are not currently loaded
        Forts.Tick first = forts.tickCampaignSiege(fort, 25, 0, true, 1.0);
        assertTrue(first.wallFell() == (fort.wall <= 0));
        assertTrue(fort.wall < initialWall);
        assertTrue(first.towerDps() > 0);
        assertEquals(37, fort.garrison, "campaign wall/tower tick must not erase unloaded garrison members");
        for (int i = 0; i < 40; i++)
            forts.tickCampaignSiege(fort, 25, 0, true, 1.0);
        assertEquals("realm-defender", fort.realm);
        assertEquals("defender", fort.owner);
        assertEquals(0.0, fort.capture);
        assertFalse(forts.hasCampaignOutcome("local-siege", fort.id));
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
    @Test
    void armyAttacksFortRecordsLossesCapturesAndReturnsLivingDefendersAfterReload() {
        Forts forts = new Forts();
        Forts.Fort keep = forts.create("Campaign Keep", "defender-owner", "realm-defender",
                "minecraft:overworld", 128, 256, 24, 2);
        keep.garrison = 5;
        int fortId = keep.id;

        ArmyEngine.TacticalEncounter encounter = new ArmyEngine.TacticalEncounter(
                "campaign:fort-assault:war-9", 9, 44, "9",
                List.of(11), List.of(22),
                Map.of(11, Map.of("infantry", 100)),
                Map.of(22, Map.of("infantry", 80)),
                Map.of(11, "realm-attacker"), Map.of(22, "realm-defender"),
                false, 128, 256);
        CampaignArmyProjection.Snapshot attackerProjection = new CampaignArmyProjection.Snapshot(
                Map.of("infantry", 100), Map.of("infantry", 10), Map.of("infantry", 110),
                List.of(new CampaignArmyProjection.Participant(
                        "attacker-body", "infantry", "infantry", "character-attacker")));
        CampaignArmyProjection.Snapshot defenderProjection = new CampaignArmyProjection.Snapshot(
                Map.of("infantry", 80), Map.of(), Map.of("infantry", 80), List.of());
        List<CampaignBattleSession.FortParticipant> guards = List.of(
                new CampaignBattleSession.FortParticipant("guard-1", fortId, "realm-defender", "infantry", false, "minecraft:overworld", 128, 256),
                new CampaignBattleSession.FortParticipant("guard-2", fortId, "realm-defender", "infantry", false, "minecraft:overworld", 129, 256),
                new CampaignBattleSession.FortParticipant("guard-3", fortId, "realm-defender", "infantry", false, "minecraft:overworld", 130, 256),
                new CampaignBattleSession.FortParticipant("guard-4", fortId, "realm-defender", "infantry", false, "minecraft:overworld", 131, 256),
                new CampaignBattleSession.FortParticipant("guard-5", fortId, "realm-defender", "infantry", false, "minecraft:overworld", 132, 256));
        CampaignBattleSession session = new CampaignBattleSession(encounter, List.of(
                new CampaignBattleSession.ArmyState(11, "realm-attacker", true, attackerProjection),
                new CampaignBattleSession.ArmyState(22, "realm-defender", false, defenderProjection)), guards);
        session.observe("attacker-body", CampaignBattleSession.Outcome.ALIVE);
        session.observe("guard-1", CampaignBattleSession.Outcome.ALIVE);
        session.observe("guard-2", CampaignBattleSession.Outcome.ALIVE);
        session.observe("guard-3", CampaignBattleSession.Outcome.ALIVE);
        session.observe("guard-4", CampaignBattleSession.Outcome.DEAD);
        session.observe("guard-5", CampaignBattleSession.Outcome.DEAD);
        assertTrue(session.readyToResolve());

        CampaignBattleSession restoredSession =
                CampaignBattleSession.fromJson(encounter, session.toJson());
        CampaignBattleSession.Result result = restoredSession.resolve("realm-attacker");
        assertEquals(1, result.deployedSurvivorsA());
        assertEquals(0, result.deployedLossesA());
        assertEquals("realm-attacker", result.winnerRealm());

        assertTrue(forts.applyCampaignBattleOutcome(result.encounterId(), fortId,
                "realm-defender", result.winnerRealm(), 3));
        Forts reloaded = new Forts();
        reloaded.fromJson(forts.toJson());
        Forts.Fort captured = reloaded.get(fortId);
        assertEquals("realm-attacker", captured.realm);
        assertEquals("fort:" + fortId, captured.owner);
        assertEquals(3, captured.garrison);
        assertFalse(reloaded.applyCampaignBattleOutcome(result.encounterId(), fortId,
                "realm-defender", "realm-attacker", 3));
        assertEquals(3, captured.garrison);
    }



    @Test
    void canonicalGarrisonUuidRosterSurvivesRestartAndExactBattleOutcome() {
        Forts forts = new Forts();
        Forts.Fort keep = forts.create("UUID Keep", "owner", "realm-defender",
                "minecraft:overworld", 64, 96, 18, 2);
        forts.registerGarrisonMember(keep.id, new Forts.GarrisonMember("guard-a", "character-a", "infantry", 91, 88));
        forts.registerGarrisonMember(keep.id, new Forts.GarrisonMember("guard-b", "character-b", "archer", 72, 64));
        forts.registerGarrisonMember(keep.id, new Forts.GarrisonMember("guard-c", "character-c", "infantry", 55, 40));
        assertEquals(3, keep.garrison);
        assertThrows(IllegalStateException.class, () -> forts.registerGarrisonMember(
                keep.id, new Forts.GarrisonMember("guard-a", "other-character", "infantry", 100, 100)));

        assertTrue(forts.updateGarrisonMember(keep.id,
                new Forts.GarrisonMember("guard-b", "character-b", "archer", 61, 58)));
        Forts restored = new Forts();
        restored.fromJson(forts.toJson());
        assertEquals(List.of("guard-a", "guard-b", "guard-c"),
                restored.garrisonRoster(keep.id).stream().map(Forts.GarrisonMember::entityId).toList());
        assertEquals("character-b", restored.garrisonRoster(keep.id).get(1).characterId());
        assertEquals(61, restored.garrisonRoster(keep.id).get(1).morale());
        assertEquals(58, restored.garrisonRoster(keep.id).get(1).supply());

        List<Forts.GarrisonMember> survivors = List.of(
                restored.garrisonRoster(keep.id).get(0),
                restored.garrisonRoster(keep.id).get(2));
        assertTrue(restored.applyCampaignBattleOutcome("battle:uuid:1", keep.id,
                "realm-defender", "realm-attacker", survivors));
        assertEquals(List.of("guard-a", "guard-c"),
                restored.garrisonRoster(keep.id).stream().map(Forts.GarrisonMember::entityId).toList());
        assertEquals(2, restored.get(keep.id).garrison);

        Forts reloaded = new Forts();
        reloaded.fromJson(restored.toJson());
        assertFalse(reloaded.applyCampaignBattleOutcome("battle:uuid:1", keep.id,
                "realm-defender", "realm-attacker", survivors));
        assertEquals(List.of("guard-a", "guard-c"),
                reloaded.garrisonRoster(keep.id).stream().map(Forts.GarrisonMember::entityId).toList());
        assertThrows(IllegalStateException.class, () -> reloaded.applyCampaignBattleOutcome(
                "battle:uuid:1", keep.id, "realm-defender", "realm-attacker", List.of(survivors.get(0))));
    }

    @Test
    void replayWithSameEntityIdsButChangedCanonicalIdentityIsRejected() {
        Forts forts = new Forts();
        Forts.Fort keep = forts.create("Receipt Keep", "owner", "realm-a",
                "minecraft:overworld", 0, 0, 16, 1);
        Forts.GarrisonMember survivor = new Forts.GarrisonMember(
                "guard-uuid", "character-original", "infantry", 87, 73, 12.5, 18.25);
        assertTrue(forts.applyCampaignBattleOutcome("battle:receipt", keep.id,
                "realm-a", "realm-b", List.of(survivor)));

        Forts restored = new Forts();
        restored.fromJson(forts.toJson());
        assertFalse(restored.applyCampaignBattleOutcome("battle:receipt", keep.id,
                "realm-a", "realm-b", List.of(survivor)));
        assertThrows(IllegalStateException.class, () -> restored.applyCampaignBattleOutcome(
                "battle:receipt", keep.id, "realm-a", "realm-b", List.of(
                        new Forts.GarrisonMember("guard-uuid", "different-character",
                                "infantry", 87, 73, 12.5, 18.25))));
        assertThrows(IllegalStateException.class, () -> restored.applyCampaignBattleOutcome(
                "battle:receipt", keep.id, "realm-a", "realm-b", List.of(
                        new Forts.GarrisonMember("guard-uuid", "character-original",
                                "archer", 87, 73, 12.5, 18.25))));
    }

    @Test
    void countOnlyOutcomeCannotSilentlyDiscardCanonicalGarrisonUuids() {
        Forts forts = new Forts();
        Forts.Fort keep = forts.create("Count Guard", "owner", "realm-a",
                "minecraft:overworld", 0, 0, 16, 1);
        forts.registerGarrisonMember(keep.id, new Forts.GarrisonMember("guard-1", "", "infantry", 100, 100));
        assertThrows(IllegalStateException.class, () -> forts.applyCampaignBattleOutcome(
                "battle:count-only", keep.id, "realm-a", "realm-b", 0));
        assertEquals("realm-a", keep.realm);
        assertEquals(List.of("guard-1"), forts.garrisonRoster(keep.id).stream()
                .map(Forts.GarrisonMember::entityId).toList());
        assertFalse(forts.hasCampaignOutcome("battle:count-only", keep.id));
    }


    @Test
    void localSiegeTickCannotReplaceCanonicalRosterWithLoadedSubset() {
        Forts forts = new Forts();
        Forts.Fort keep = forts.create("Unloaded Watch", "owner", "realm-a",
                "minecraft:overworld", 0, 0, 18, 2);
        forts.registerGarrisonMember(keep.id, new Forts.GarrisonMember("loaded-guard", "", "infantry", 100, 100));
        forts.registerGarrisonMember(keep.id, new Forts.GarrisonMember("unloaded-guard", "", "archer", 80, 90));

        forts.tick(keep, 0, 0, 1, false, 1.0);
        assertEquals(2, keep.garrison, "a local entity scan must not erase unloaded canonical defenders");
        assertEquals(List.of("loaded-guard", "unloaded-guard"),
                forts.garrisonRoster(keep.id).stream().map(Forts.GarrisonMember::entityId).toList());
    }

    @Test
    void legacyCountOnlyFortCanBeMigratedOnlyWithCompletePhysicalRoster() {
        Forts forts = new Forts();
        Forts.Fort keep = forts.create("Legacy Watch", "owner", "realm-a",
                "minecraft:overworld", 0, 0, 18, 2);
        keep.garrison = 2;
        String legacy = forts.toJson();
        Forts restored = new Forts();
        restored.fromJson(legacy);
        assertEquals(2, restored.get(keep.id).garrison);
        assertTrue(restored.garrisonRoster(keep.id).isEmpty(),
                "legacy count-only records must not fabricate participant UUIDs");
        restored.replaceGarrisonRoster(keep.id, List.of(
                new Forts.GarrisonMember("legacy-guard-a", "", "infantry", 100, 100),
                new Forts.GarrisonMember("legacy-guard-b", "", "infantry", 100, 100)));
        assertEquals(2, restored.garrisonRoster(keep.id).size());
    }

    @Test
    void explicitDirectCaptureClearsCanonicalRosterAndHeadcountTogether() {
        Forts forts = new Forts();
        Forts.Fort keep = forts.create("Direct Capture", "old-owner", "realm-old",
                "minecraft:overworld", 0, 0, 16, 1);
        forts.registerGarrisonMember(keep.id,
                new Forts.GarrisonMember("guard-direct", "character-direct", "infantry", 90, 80));
        assertEquals(1, keep.garrison);
        forts.capture(keep, "new-owner", "realm-new");
        assertEquals("new-owner", keep.owner);
        assertEquals("realm-new", keep.realm);
        assertEquals(0, keep.garrison);
        assertTrue(forts.garrisonRoster(keep.id).isEmpty());

        Forts restored = new Forts();
        restored.fromJson(forts.toJson());
        assertEquals(0, restored.get(keep.id).garrison);
        assertTrue(restored.garrisonRoster(keep.id).isEmpty());
    }

    @Test
    void fortProvinceBindingSurvivesReloadAndOnlyOwnLocationForcesDefense() {
        Forts forts = new Forts();
        Forts.Fort fort = forts.create("Province Keep", "owner", "realm-a",
                "minecraft:overworld", 40, 80, 18, 2, 731);
        assertTrue(fort.participatesInCampaignBattle(731, 900, 900, 48));
        assertFalse(fort.participatesInCampaignBattle(732, 40, 80, 48));
        assertFalse(fort.participatesInCampaignBattle(732, 60, 80, 48));
        fort.supportsNearbyCampaignBattles = true;
        assertTrue(fort.participatesInCampaignBattle(732, 60, 80, 48));

        Forts restored = new Forts();
        restored.fromJson(forts.toJson());
        Forts.Fort loaded = restored.get(fort.id);
        assertEquals(731, loaded.locationId);
        assertTrue(loaded.participatesInCampaignBattle(731, 900, 900, 48));
        assertTrue(loaded.supportsNearbyCampaignBattles);
    }

    @Test
    void legacyFortWithoutProvinceKeepsCoordinateBasedHomeDefenseCompatibility() {
        Forts forts = new Forts();
        Forts.Fort legacy = forts.create("Legacy Keep", "owner", "realm-a",
                "minecraft:overworld", 10, 10, 16, 1);
        assertEquals(0, legacy.locationId);
        assertTrue(legacy.participatesInCampaignBattle(0, 10, 10, 8));
        assertFalse(legacy.participatesInCampaignBattle(12, 100, 100, 8));
    }

}
