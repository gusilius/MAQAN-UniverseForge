package dev.worldforge.troops;

import dev.worldforge.army.Army;
import dev.worldforge.army.ArmyEngine;
import dev.worldforge.mod.Json;
import dev.worldforge.mod.TitleData;
import dev.worldforge.mod.TitleEditor;
import dev.worldforge.mod.api.TreasuryApi;
import dev.worldforge.war.WarEngine;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Bounded campaign-to-battle acceptance scenario.
 *
 * Four provinces, two realms, two armies, one strategic movement step and one encounter.
 * No Minecraft client, world ticks, random map generation, sleeps or unbounded loops.
 */
class CampaignEndToEndAcceptanceTest {
    private static final String A = "realm-a";
    private static final String B = "realm-b";

    private static final class Fixture {
        final WarEngine war;
        final ArmyEngine armies;
        final Army attacker;
        final Army defender;

        Fixture() {
            TreasuryApi.resetForTests();
            TitleData map = politicalMap();
            war = new WarEngine(new TitleEditor(map));
            war.loadCasusBelli("{\"casus_belli\":{\"conquest\":{\"name\":\"Conquest\","
                    + "\"goal\":\"conquer\",\"target\":\"independent\",\"max_goals\":2}}}");
            armies = new ArmyEngine(war);
            armies.ai = false;

            // Each realm owns two adjacent provinces; the border provinces touch.
            attacker = armies.createScenarioArmy(A, 2, "A border army", Map.of("levy", 80));
            defender = armies.createScenarioArmy(B, 3, "B border army", Map.of("levy", 80));
            war.declare(A, B, "conquest", List.of(3));
        }

        ArmyEngine.TacticalEncounter marchIntoEncounter() {
            AtomicReference<ArmyEngine.TacticalEncounter> offered = new AtomicReference<>();
            ArmyEngine.TacticalBattleBridge bridge = encounter -> {
                offered.set(encounter);
                return true; // tactical layer owns the result; strategic auto-combat must not run
            };
            armies.installTacticalBattleBridge(bridge);
            armies.move(attacker.id, 3, A);
            assertTrue(attacker.moving(), "strategic move order must create a route");
            armies.tick(1); // exactly one bounded campaign day and one border crossing
            armies.clearTacticalBattleBridge(bridge);

            ArmyEngine.TacticalEncounter encounter = offered.get();
            assertNotNull(encounter, "reaching the hostile army must publish a tactical encounter");
            assertEquals(3, attacker.location);
            assertEquals(3, defender.location);
            assertEquals(Map.of(attacker.id, Map.of("levy", 80)), encounter.sideARosters());
            assertEquals(Map.of(defender.id, Map.of("levy", 80)), encounter.sideBRosters());
            assertEquals(A, encounter.sideARealms().get(attacker.id));
            assertEquals(B, encounter.sideBRealms().get(defender.id));
            return encounter;
        }
    }

    @Test
    void manualBattleReturnsCasualtiesAndPrisonersToCampaignAndSurvivesReload() {
        Fixture f = new Fixture();
        ArmyEngine.TacticalEncounter encounter = f.marchIntoEncounter();
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        CampaignBattleDecision decision = coordinator.offer(encounter);
        assertTrue(decision.pending(), "encounter must wait for an explicit player choice");
        coordinator.choose(encounter.id(), CampaignBattleDecision.Choice.ATTACK);
        assertEquals(CampaignBattleDecision.State.TACTICAL, decision.state());

        CampaignBattleSession session = session(encounter, f.attacker.id, f.defender.id);
        session.observe("a-survivor", CampaignBattleSession.Outcome.ALIVE);
        session.observe("a-dead", CampaignBattleSession.Outcome.DEAD);
        session.observe("b-survivor", CampaignBattleSession.Outcome.ALIVE);
        session.observe("b-captive", CampaignBattleSession.Outcome.CAPTURED);
        assertTrue(session.readyToResolve());

        CampaignBattleSession.Result result = session.resolve(A);
        assertEquals(1, result.deployedSurvivorsA());
        assertEquals(1, result.deployedSurvivorsB());
        assertEquals(1, result.deployedLossesA());
        assertEquals(1, result.deployedLossesB());
        assertEquals(Set.of("b-captive"), result.capturedEntityIds());
        assertEquals(Map.of(f.attacker.id, Map.of("levy", 90)), result.survivorsA());
        assertEquals(Map.of(f.defender.id, Map.of("levy", 90)), result.survivorsB());

        CampaignCaptiveLedger captives = new CampaignCaptiveLedger();
        assertTrue(captives.capture(new CampaignCaptiveLedger.Captive(
                "b-captive", "character-b-captive", "levy_spear", B, A, encounter.id(),
                0, "minecraft:overworld", 3, 0, false, 0, 0,
                CampaignCaptiveLedger.Status.HELD)));

        assertTrue(f.armies.completeTacticalBattle(encounter, result.survivorsA(), result.survivorsB(),
                result.deployedA(), result.deployedB(), result.winnerRealm()));
        coordinator.complete(encounter.id());
        assertEquals(90, f.attacker.men(), "surviving deployed bodies return to their original army");
        assertEquals(90, f.defender.men(), "the defeated army keeps only its survivors");
        assertEquals(10, f.armies.latestBattle().sideACasualties());
        assertEquals(10, f.armies.latestBattle().sideBCasualties());
        assertEquals(A, captives.get("b-captive").captorRealm());
        assertFalse(f.armies.completeTacticalBattle(encounter, result.survivorsA(), result.survivorsB(),
                result.deployedA(), result.deployedB(), result.winnerRealm()),
                "replaying the same campaign result must not apply casualties twice");

        // Persist every owner of campaign state separately, then restore into fresh domain objects.
        String armyJson = f.armies.toJson();
        String warJson = f.war.toJson();
        String decisionJson = coordinator.toJson();
        String sessionJson = session.toJson();
        String captiveJson = captives.toJson();

        WarEngine restoredWar = new WarEngine(new TitleEditor(politicalMap()));
        restoredWar.loadCasusBelli("{\"casus_belli\":{\"conquest\":{\"name\":\"Conquest\","
                + "\"goal\":\"conquer\",\"target\":\"independent\",\"max_goals\":2}}}");
        restoredWar.fromJson(warJson);
        ArmyEngine restoredArmies = new ArmyEngine(restoredWar);
        restoredArmies.fromJson(armyJson);
        CampaignBattleCoordinator restoredCoordinator = new CampaignBattleCoordinator();
        restoredCoordinator.fromJson(decisionJson);
        CampaignBattleSession restoredSession = CampaignBattleSession.fromJson(encounter, sessionJson);
        CampaignCaptiveLedger restoredCaptives = new CampaignCaptiveLedger();
        restoredCaptives.fromJson(captiveJson);

        assertEquals(90, restoredArmies.army(f.attacker.id).men());
        assertEquals(90, restoredArmies.army(f.defender.id).men());
        assertEquals(encounter.id(), restoredArmies.latestBattle().id());
        assertTrue(restoredCoordinator.decision(encounter.id()).completed());
        assertTrue(restoredSession.readyToResolve());
        assertEquals(Set.of("b-captive"), restoredSession.resolve(A).capturedEntityIds());
        assertEquals(1, restoredCaptives.heldBy(A).size());
        assertEquals(restoredWar.day, f.war.day);
    }

    @Test
    void explicitAutoResolveUsesTheCampaignResolverAndPersistsItsResult() {
        Fixture f = new Fixture();
        ArmyEngine.TacticalEncounter encounter = f.marchIntoEncounter();
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter);
        coordinator.choose(encounter.id(), CampaignBattleDecision.Choice.AUTO_RESOLVE);

        assertTrue(f.armies.resolveTacticalBattleAutomatically(encounter));
        coordinator.complete(encounter.id());

        ArmyEngine.CampaignBattle battle = f.armies.campaignBattle(encounter.id());
        assertNotNull(battle, "auto-resolve must return a campaign battle record");
        assertTrue(battle.winnerRealm().equals(A) || battle.winnerRealm().equals(B));
        assertTrue(battle.sideACasualties() >= 0 && battle.sideBCasualties() >= 0);
        assertTrue(f.attacker.men() <= 80 && f.defender.men() <= 80,
                "auto-resolve must apply its calculated survivor rosters to campaign armies");

        ArmyEngine restored = new ArmyEngine(f.war);
        restored.fromJson(f.armies.toJson());
        assertEquals(encounter.id(), restored.latestBattle().id());
        assertEquals(f.attacker.men(), restored.army(f.attacker.id).men());
        assertEquals(f.defender.men(), restored.army(f.defender.id).men());
        assertTrue(coordinator.decision(encounter.id()).completed());
    }

    @Test
    void explicitRetreatWithdrawsBeforeCombatWithoutCasualties() {
        Fixture f = new Fixture();
        ArmyEngine.TacticalEncounter encounter = f.marchIntoEncounter();
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter);
        coordinator.choose(encounter.id(), CampaignBattleDecision.Choice.RETREAT);

        assertTrue(f.armies.canWithdrawFromEncounter(encounter, A));
        assertTrue(f.armies.withdrawFromEncounter(encounter, A));
        coordinator.complete(encounter.id());

        assertEquals(2, f.attacker.location, "retreat returns the army to its safe adjacent home province");
        assertEquals(80, f.attacker.men());
        assertEquals(80, f.defender.men());
        assertNull(f.armies.latestBattle(), "a pre-battle retreat must not fabricate combat casualties");
        assertTrue(coordinator.decision(encounter.id()).completed());

        ArmyEngine restored = new ArmyEngine(f.war);
        restored.fromJson(f.armies.toJson());
        assertEquals(2, restored.army(f.attacker.id).location);
        assertEquals(80, restored.army(f.attacker.id).men());
    }

    private static CampaignBattleSession session(ArmyEngine.TacticalEncounter encounter,
                                                   int armyA, int armyB) {
        CampaignArmyProjection.Snapshot projectionA = projection("a-survivor", "a-dead");
        CampaignArmyProjection.Snapshot projectionB = projection("b-survivor", "b-captive");
        return new CampaignBattleSession(encounter, List.of(
                new CampaignBattleSession.ArmyState(armyA, A, true, projectionA),
                new CampaignBattleSession.ArmyState(armyB, B, false, projectionB)));
    }

    private static CampaignArmyProjection.Snapshot projection(String first, String second) {
        List<CampaignArmyProjection.Participant> bodies = List.of(
                new CampaignArmyProjection.Participant(first, "levy_spear", "levy", "character-" + first),
                new CampaignArmyProjection.Participant(second, "levy_spear", "levy", "character-" + second));
        return new CampaignArmyProjection.Snapshot(
                Map.of("levy", 80), Map.of("levy", 20), Map.of("levy", 100), bodies);
    }

    private static TitleData politicalMap() {
        List<Object> titles = new ArrayList<>();
        titles.add(title(1, "a-home", "A Home", List.of(2)));
        titles.add(title(2, "a-border", "A Border", List.of(1, 3)));
        titles.add(title(3, "b-border", "B Border", List.of(2, 4)));
        titles.add(title(4, "b-home", "B Home", List.of(3)));

        Map<String, Object> titleRoot = new LinkedHashMap<>();
        titleRoot.put("format", "worldforge-titles/1");
        titleRoot.put("blocks_per_pixel", 1.0);
        titleRoot.put("tiers", List.of(Map.of("index", 0, "key", "barony", "name", "Province")));
        titleRoot.put("titles", titles);

        Map<String, Object> realmA = realm(A, "State A", List.of("a-home", "a-border"));
        Map<String, Object> realmB = realm(B, "State B", List.of("b-border", "b-home"));
        Map<String, Object> realmRoot = new LinkedHashMap<>();
        realmRoot.put("format", "worldforge-realms/1");
        realmRoot.put("relation_types", Map.of());
        realmRoot.put("realms", List.of(realmA, realmB));

        return TitleData.create(Json.write(titleRoot), Json.write(realmRoot),
                new short[]{1, 2, 3, 4}, 4, 1);
    }

    private static Map<String, Object> title(int id, String key, String name, List<Integer> neighbors) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("key", key);
        row.put("name", name);
        row.put("tier", 0);
        row.put("parent", 0);
        row.put("color", id % 2 == 0 ? "#336699" : "#996633");
        row.put("capital", Map.of("x", id * 16, "z", 0, "nx", 0.25, "ny", 0.5, "province", id));
        row.put("area_blocks", 100L);
        row.put("area_pct_of_land", 25.0);
        row.put("children", List.of());
        row.put("neighbors", neighbors);
        row.put("props", Map.of());
        return row;
    }

    private static Map<String, Object> realm(String id, String name, List<String> titles) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("name", name);
        row.put("ruler", id + "-ruler");
        row.put("color", id.equals(A) ? "#336699" : "#996633");
        row.put("titles", titles);
        row.put("subjects", List.of());
        row.put("overlord", null);
        row.put("relation", null);
        row.put("area_blocks", 200L);
        row.put("props", Map.of());
        return row;
    }
}
