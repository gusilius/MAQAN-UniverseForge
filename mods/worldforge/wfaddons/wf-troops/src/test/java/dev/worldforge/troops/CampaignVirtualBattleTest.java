package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class CampaignVirtualBattleTest {
    private static final int MANPOWER_PER_SIDE = 100_000;

    private static ArmyEngine.TacticalEncounter encounter() {
        return new ArmyEngine.TacticalEncounter("campaign:scale:10k-v-10k", 42, 7, "war-scale",
                List.of(101), List.of(202),
                Map.of(101, Map.of("levy", MANPOWER_PER_SIDE)),
                Map.of(202, Map.of("levy", MANPOWER_PER_SIDE)),
                Map.of(101, "realm-a"), Map.of(202, "realm-b"),
                true, 0, 0);
    }

    private static List<CampaignBattleSession.ArmyState> armies() {
        CampaignArmyProjection.Snapshot a = CampaignArmyProjection.project(
                Map.of("levy", MANPOWER_PER_SIDE), List.of(), Map.of("levy", "levy_spear"));
        CampaignArmyProjection.Snapshot b = CampaignArmyProjection.project(
                Map.of("levy", MANPOWER_PER_SIDE), List.of(), Map.of("levy", "levy_spear"));
        return List.of(
                new CampaignBattleSession.ArmyState(101, "realm-a", true, a),
                new CampaignBattleSession.ArmyState(202, "realm-b", false, b));
    }

    @Test
    void tenThousandAgainstTenThousandCreatesTwentyThousandStableCanonicalParticipants() {
        ArmyEngine.TacticalEncounter encounter = encounter();
        List<CampaignVirtualBattle.Participant> first =
                CampaignVirtualBattle.fromReserves(encounter, armies(), Map.of("levy", "levy_spear"));
        List<CampaignVirtualBattle.Participant> retry =
                CampaignVirtualBattle.fromReserves(encounter, armies(), Map.of("levy", "levy_spear"));

        assertEquals(20_000, first.size());
        assertEquals(first, retry, "rebuilding the same encounter must reproduce the exact canonical UUID roster");
        assertEquals(10_000, first.stream().filter(CampaignVirtualBattle.Participant::sideA).count());
        assertEquals(10_000, first.stream().filter(p -> !p.sideA()).count());
        assertEquals(MANPOWER_PER_SIDE, first.stream().filter(CampaignVirtualBattle.Participant::sideA)
                .mapToInt(CampaignVirtualBattle.Participant::strategicCount).sum());
        assertEquals(MANPOWER_PER_SIDE, first.stream().filter(p -> !p.sideA())
                .mapToInt(CampaignVirtualBattle.Participant::strategicCount).sum());

        Set<String> entityIds = first.stream().map(CampaignVirtualBattle.Participant::entityId)
                .collect(Collectors.toSet());
        Set<String> characterIds = first.stream().map(CampaignVirtualBattle.Participant::characterId)
                .collect(Collectors.toSet());
        assertEquals(20_000, entityIds.size(), "each canonical participant must have one unique entity UUID");
        assertEquals(20_000, characterIds.size(), "each canonical participant must have one unique Character UUID");
        assertTrue(first.stream().allMatch(CampaignVirtualBattle.Participant::reserveBacked));
        assertTrue(first.stream().allMatch(p -> p.strategicCount() == Muster.SCALE));
    }

    @Test
    void twentyThousandParticipantBattleIsDeterministicAndProducesOneOutcomePerUuid() {
        String encounterId = encounter().id();
        List<CampaignVirtualBattle.Participant> participants =
                CampaignVirtualBattle.fromReserves(encounter(), armies(), Map.of("levy", "levy_spear"));

        Map<String, CampaignBattleSession.Outcome> result =
                CampaignVirtualBattle.simulate(encounterId, participants);
        Map<String, CampaignBattleSession.Outcome> retry =
                CampaignVirtualBattle.simulate(encounterId, participants);

        assertEquals(20_000, result.size());
        assertEquals(result, retry, "replaying after restart must not change per-UUID outcomes");
        assertEquals(participants.stream().map(CampaignVirtualBattle.Participant::entityId)
                .collect(Collectors.toSet()), result.keySet());
        assertTrue(result.values().stream().allMatch(outcome -> outcome != null));
    }

    @Test
    void twentyThousandParticipantsResolveThroughPersistedCampaignSessionExactlyOnce() {
        ArmyEngine.TacticalEncounter encounter = encounter();
        List<CampaignBattleSession.ArmyState> armyStates = armies();
        List<CampaignVirtualBattle.Participant> participants =
                CampaignVirtualBattle.fromReserves(encounter, armyStates, Map.of("levy", "levy_spear"));

        CampaignBattleSession session = new CampaignBattleSession(encounter, armyStates);
        session.registerVirtualParticipants(participants);
        Map<String, CampaignBattleSession.Outcome> outcomes =
                CampaignVirtualBattle.simulate(encounter.id(), participants);
        session.applyVirtualOutcomes(outcomes);

        assertTrue(session.readyToResolve(), "all 20,000 canonical participants must have terminal outcomes");
        String persisted = session.toJson();
        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter, persisted);
        assertTrue(restored.readyToResolve(), "restart must restore all UUID ownership and outcomes");
        assertEquals(session.observations(), restored.observations());
        Map<String, CampaignVirtualBattle.Participant> expectedParticipants = participants.stream()
                .collect(Collectors.toMap(CampaignVirtualBattle.Participant::entityId, p -> p));
        Map<String, CampaignVirtualBattle.Participant> restoredParticipants = restored.virtualParticipants().stream()
                .collect(Collectors.toMap(CampaignVirtualBattle.Participant::entityId, p -> p));
        assertEquals(expectedParticipants, restoredParticipants,
                "restart must preserve each participant's UUID, owner, side and strategic count independent of iteration order");

        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(20_000, result.deployedSurvivorsA() + result.deployedLossesA()
                + result.deployedSurvivorsB() + result.deployedLossesB());
        assertEquals(10_000, result.deployedSurvivorsA() + result.deployedLossesA());
        assertEquals(10_000, result.deployedSurvivorsB() + result.deployedLossesB());
        assertTrue(result.deployedA().values().stream().allMatch(Map::isEmpty)
                        && result.deployedB().values().stream().allMatch(Map::isEmpty),
                "reserve-backed virtual participants must not be misreported as physically deployed bodies");

        int survivingA = result.survivorsA().get(101).getOrDefault("levy", 0);
        int survivingB = result.survivorsB().get(202).getOrDefault("levy", 0);
        assertTrue(survivingA >= 0 && survivingA <= MANPOWER_PER_SIDE);
        assertTrue(survivingB >= 0 && survivingB <= MANPOWER_PER_SIDE);
        Map<String, CampaignVirtualBattle.Participant> byId = participants.stream()
                .collect(Collectors.toMap(CampaignVirtualBattle.Participant::entityId, p -> p));
        int lostA = outcomes.entrySet().stream()
                .filter(e -> byId.get(e.getKey()).sideA())
                .filter(e -> e.getValue() == CampaignBattleSession.Outcome.DEAD
                        || e.getValue() == CampaignBattleSession.Outcome.CAPTURED)
                .mapToInt(e -> byId.get(e.getKey()).strategicCount()).sum();
        int lostB = outcomes.entrySet().stream()
                .filter(e -> !byId.get(e.getKey()).sideA())
                .filter(e -> e.getValue() == CampaignBattleSession.Outcome.DEAD
                        || e.getValue() == CampaignBattleSession.Outcome.CAPTURED)
                .mapToInt(e -> byId.get(e.getKey()).strategicCount()).sum();
        assertEquals(MANPOWER_PER_SIDE, survivingA + lostA);
        assertEquals(MANPOWER_PER_SIDE, survivingB + lostB);
    }



    @Test
    void twentyThousandVirtualParticipantsResolveAcrossEightPersistedRounds() {
        ArmyEngine.TacticalEncounter encounter = encounter();
        List<CampaignVirtualBattle.Participant> participants =
                CampaignVirtualBattle.fromReserves(encounter, armies(), Map.of("levy", "levy_spear"));
        CampaignBattleSession session = new CampaignBattleSession(encounter, armies());
        session.registerVirtualParticipants(participants);

        Set<String> assigned = new HashSet<>();
        for (int round = 1; round <= CampaignVirtualBattle.VIRTUAL_COMBAT_ROUNDS; round++) {
            CampaignBattleSession currentSession = session;
            List<CampaignVirtualBattle.Participant> active = currentSession.virtualParticipants().stream()
                    .filter(p -> {
                        CampaignBattleSession.Outcome outcome = currentSession.observations().get(p.entityId());
                        return outcome == null || outcome == CampaignBattleSession.Outcome.ALIVE
                                || outcome == CampaignBattleSession.Outcome.WOUNDED;
                    }).toList();
            Set<String> resolved = new HashSet<>(currentSession.observations().keySet());
            Map<String, CampaignBattleSession.Outcome> outcomes =
                    CampaignVirtualBattle.simulateRound(encounter.id(), active, resolved, 0, 0, round);
            assertTrue(assigned.stream().noneMatch(outcomes::containsKey),
                    "a canonical UUID must be assigned to only one virtual combat round");
            assigned.addAll(outcomes.keySet());
            session.applyVirtualRoundOutcomes(round, outcomes);
            assertEquals(round, session.virtualCombatRound());
            String snapshot = session.toJson();
            session = CampaignBattleSession.fromJson(encounter, snapshot);
            assertEquals(round, session.virtualCombatRound(),
                    "virtual combat progress must survive a server restart");
        }
        assertEquals(20_000, assigned.size(), "all canonical UUIDs must be assigned to one of eight rounds");
        assertTrue(session.readyToResolve(), "all virtual UUIDs must have one terminal outcome after round eight");
        assertEquals(20_000, session.observations().size());
    }

    @Test
    void virtualReinforcementSupportIsBoundedAndRequiresMaterializedLine() {
        assertEquals(1.0, CampaignVirtualBattle.physicalSupportMultiplier(0, 1000), 0.0001);
        assertEquals(1.0, CampaignVirtualBattle.physicalSupportMultiplier(500, 0), 0.0001);
        assertEquals(1.25, CampaignVirtualBattle.physicalSupportMultiplier(250, 1000), 0.0001);
        assertEquals(1.35, CampaignVirtualBattle.physicalSupportMultiplier(10_000, 1000), 0.0001);
        assertThrows(IllegalArgumentException.class,
                () -> CampaignVirtualBattle.physicalSupportMultiplier(-1, 1000));
        assertThrows(IllegalArgumentException.class,
                () -> CampaignVirtualBattle.physicalSupportMultiplier(1000, -1));
    }

    @Test
    void duplicateCanonicalUuidIsRejectedInsteadOfBeingCountedTwice() {
        List<CampaignVirtualBattle.Participant> participants =
                CampaignVirtualBattle.fromReserves(encounter(), armies(), Map.of("levy", "levy_spear"));
        assertThrows(IllegalArgumentException.class, () -> CampaignVirtualBattle.simulate(
                encounter().id(), List.of(participants.get(0), participants.get(0))));
    }
}
