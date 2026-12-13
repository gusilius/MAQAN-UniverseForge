package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CampaignBattleSessionTest {
    private static ArmyEngine.TacticalEncounter encounter() {
        return new ArmyEngine.TacticalEncounter("campaign:10:2:100", 10, 100, "2",
                List.of(1), List.of(2), Map.of(1, Map.of("levy", 40)),
                Map.of(2, Map.of("archer", 20)), Map.of(1, "realm-a"),
                Map.of(2, "realm-b"), true, 0, 0);
    }

    private static CampaignBattleSession session() {
        CampaignArmyProjection.Snapshot a = CampaignArmyProjection.project(Map.of("levy", 40),
                List.of(new CampaignArmyProjection.Participant("a1", "levy_spear", "levy", "person-a"),
                        new CampaignArmyProjection.Participant("a2", "levy_spear", "levy", "person-b")),
                Map.of("levy", "levy_spear"));
        CampaignArmyProjection.Snapshot b = CampaignArmyProjection.project(Map.of("archer", 20),
                List.of(new CampaignArmyProjection.Participant("b1", "archer", "archer", "person-c")),
                Map.of("archer", "archer"));
        return new CampaignBattleSession(encounter(), List.of(
                new CampaignBattleSession.ArmyState(1, "realm-a", true, a),
                new CampaignBattleSession.ArmyState(2, "realm-b", false, b)));
    }

    @Test
    void deploymentWaveCursorPersistsAndCannotBeMarkedCompleteEarly() {
        CampaignBattleSession original = session();
        original.setDeploymentPlan("minecraft:overworld", Map.of(
                "a1", new CampaignBattleField.Position(-10, 0),
                "a2", new CampaignBattleField.Position(-12, 0),
                "b1", new CampaignBattleField.Position(10, 0)));
        original.advanceDeploymentWaveCursor(0, 2);
        assertEquals(2, original.deploymentWaveCursor());
        assertThrows(IllegalStateException.class, original::markDeploymentApplied);

        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter(), original.toJson());
        assertEquals(2, restored.deploymentWaveCursor());
        restored.advanceDeploymentWaveCursor(2, 3);
        restored.markDeploymentApplied();
        assertTrue(restored.deploymentApplied());
        assertEquals(3, CampaignBattleSession.fromJson(encounter(), restored.toJson())
                .deploymentWaveCursor());
    }

    @Test
    void deploymentWaveCursorRejectsSkippedOrRegressiveProgress() {
        CampaignBattleSession session = session();
        session.setDeploymentPlan("minecraft:overworld", Map.of(
                "a1", new CampaignBattleField.Position(-10, 0),
                "a2", new CampaignBattleField.Position(-12, 0),
                "b1", new CampaignBattleField.Position(10, 0)));
        assertThrows(IllegalStateException.class, () -> session.advanceDeploymentWaveCursor(1, 2));
        assertThrows(IllegalStateException.class, () -> session.advanceDeploymentWaveCursor(0, 4));
        session.advanceDeploymentWaveCursor(0, 1);
        assertThrows(IllegalStateException.class, () -> session.advanceDeploymentWaveCursor(0, 2));
    }

    @Test
    void missingOrUnloadedParticipantsBlockResolution() {
        CampaignBattleSession session = session();
        session.observe("a1", CampaignBattleSession.Outcome.ALIVE);
        session.observe("b1", CampaignBattleSession.Outcome.DEAD);
        assertFalse(session.readyToResolve());
        assertThrows(IllegalStateException.class, () -> session.resolve("realm-a"));
    }

    @Test
    void returnsSurvivorsToTheirOriginalArmiesAndKeepsReserve() {
        CampaignBattleSession session = session();
        session.observe("a1", CampaignBattleSession.Outcome.ALIVE);
        session.observe("a2", CampaignBattleSession.Outcome.DEAD);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        assertTrue(session.readyToResolve());

        CampaignBattleSession.Result result = session.resolve("realm-a");
        assertEquals(Map.of("levy", 50), result.survivorsA().get(1));
        assertEquals(Map.of("archer", 30), result.survivorsB().get(2));
        assertEquals(Map.of(1, Map.of("levy", 20)), result.deployedA());
        assertEquals(Map.of(2, Map.of("archer", 10)), result.deployedB());
        assertEquals(1, result.deployedSurvivorsA());
        assertEquals(1, result.deployedSurvivorsB());
        assertEquals(1, result.deployedLossesA());
        assertEquals(0, result.deployedLossesB());
    }

    @Test
    void fortDefendersAreIndependentParticipantsAndSurviveSessionRestore() {
        CampaignBattleSession original = new CampaignBattleSession(encounter(), session().armies(),
                List.of(new CampaignBattleSession.FortParticipant("fort-guard", 9, "realm-a",
                        "levy_spear", true, "minecraft:overworld", 2, 3)));
        original.observe("a1", CampaignBattleSession.Outcome.DEAD);
        original.observe("a2", CampaignBattleSession.Outcome.DEAD);
        original.observe("b1", CampaignBattleSession.Outcome.DEAD);
        assertFalse(original.readyToResolve());
        original.observe("fort-guard", CampaignBattleSession.Outcome.ALIVE);
        assertTrue(original.readyToResolve());

        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter(), original.toJson());
        assertEquals(1, restored.fortParticipants().size());
        assertEquals("fort-guard", restored.fortParticipants().iterator().next().entityId());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals("realm-a", result.winnerRealm());
        assertEquals(0, result.deployedSurvivorsA());
        assertEquals(0, result.deployedSurvivorsB());
    }

    @Test
    void defeatedFortGarrisonIsCapturedButFieldArmySurvivorsRemainFree() {
        CampaignBattleSession original = new CampaignBattleSession(encounter(), session().armies(),
                List.of(new CampaignBattleSession.FortParticipant("fort-guard", 9, "realm-b",
                        "archer", false, "minecraft:overworld", 2, 3)));
        original.observe("a1", CampaignBattleSession.Outcome.ALIVE);
        original.observe("a2", CampaignBattleSession.Outcome.DEAD);
        original.observe("b1", CampaignBattleSession.Outcome.RETREATED);
        original.observeWounded("fort-guard");
        assertEquals(1, original.captureDefeatedFortDefenders("realm-a"));
        assertEquals(CampaignBattleSession.Outcome.RETREATED, original.observations().get("b1"));
        assertEquals(CampaignBattleSession.Outcome.CAPTURED, original.observations().get("fort-guard"));
        CampaignBattleSession.Result result = original.resolve("realm-a");
        assertEquals(java.util.Set.of("fort-guard"), result.capturedEntityIds());
        assertTrue(result.woundedEntityIds().isEmpty());
        assertEquals(java.util.Set.of("b1"), result.retreatedEntityIds());
    }

    @Test
    void legacyVirtualFortDeathAndTerminalObservationSurviveRestartAndReplay() {
        CampaignBattleSession original = new CampaignBattleSession(encounter(), session().armies(),
                List.of());
        CampaignBattleSession.FortVirtualParticipant legacy = new CampaignBattleSession.FortVirtualParticipant(
                "legacy-fort-guard", "", 9, "realm-a", "levy_spear", true,
                "minecraft:overworld", 12.5, 24.5, 70, 55);
        original.registerVirtualFortParticipants(List.of(legacy));
        original.observe("a1", CampaignBattleSession.Outcome.ALIVE);
        original.observe("a2", CampaignBattleSession.Outcome.DEAD);
        original.observe("b1", CampaignBattleSession.Outcome.DEAD);
        original.observe("legacy-fort-guard", CampaignBattleSession.Outcome.DEAD);
        assertTrue(original.readyToResolve());

        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter(), original.toJson());
        CampaignBattleSession.FortVirtualParticipant recovered =
                restored.virtualFortParticipants().iterator().next();
        assertEquals("legacy-fort-guard", recovered.entityId());
        assertEquals("", recovered.characterId(),
                "legacy defender must not gain a fabricated canonical Character UUID");
        assertEquals(CampaignBattleSession.Outcome.DEAD,
                restored.observations().get("legacy-fort-guard"));

        // Resolution is pure and repeatable: a restart/replay cannot turn a dead
        // virtual fort defender into a survivor or alter the strategic result.
        CampaignBattleSession.Result first = restored.resolve("realm-a");
        CampaignBattleSession.Result replay = CampaignBattleSession.fromJson(
                encounter(), restored.toJson()).resolve("realm-a");
        assertEquals(first, replay);
        assertEquals(1, first.deployedSurvivorsA());
        assertEquals(0, first.deployedSurvivorsB());
        assertEquals(1, first.deployedLossesA());
        assertEquals(1, first.deployedLossesB());
        assertEquals(Map.of("levy", 50), first.survivorsA().get(1));
        assertEquals(Map.of("archer", 20), first.survivorsB().get(2),
                "dead deployed defenders must not consume the untouched strategic reserve");
    }

    @Test
    void rejectsFortParticipantDuplicatingArmyIdentity() {
        assertThrows(IllegalArgumentException.class, () -> new CampaignBattleSession(encounter(),
                session().armies(), List.of(new CampaignBattleSession.FortParticipant(
                        "a1", 9, "realm-a", "levy_spear", true,
                        "minecraft:overworld", 2, 3))));
    }

    @Test
    void rejectsWinnerWhosePhysicalForceWasCompletelyDestroyed() {
        CampaignBattleSession session = session();
        session.observe("a1", CampaignBattleSession.Outcome.DEAD);
        session.observe("a2", CampaignBattleSession.Outcome.DEAD);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        assertThrows(IllegalArgumentException.class, () -> session.resolve("realm-a"));
        CampaignBattleSession.Result result = session.resolve("realm-b");
        assertEquals("realm-b", result.winnerRealm());
        assertEquals(0, result.deployedSurvivorsA());
        assertEquals(1, result.deployedSurvivorsB());
    }

    @Test
    void retreatIsARecordedSurvivalAndNotACasualty() {
        CampaignBattleSession session = session();
        session.observeRetreat("a1");
        session.observe("a2", CampaignBattleSession.Outcome.DEAD);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);

        CampaignBattleSession.Result result = session.resolve("realm-a");
        assertEquals(1, result.deployedSurvivorsA());
        assertEquals(1, result.deployedLossesA());
        assertEquals(java.util.Set.of("a1"), result.retreatedEntityIds());
        assertEquals(Map.of("levy", 50), result.survivorsA().get(1));
    }

    @Test
    void woundedParticipantsReturnToTheirOriginalArmyAndAreReportedSeparately() {
        CampaignBattleSession session = session();
        session.observeWounded("a1");
        session.observe("a2", CampaignBattleSession.Outcome.DEAD);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        CampaignBattleSession.Result result = session.resolve("realm-b");
        assertEquals(1, result.deployedSurvivorsA());
        assertEquals(1, result.deployedLossesA());
        assertEquals(java.util.Set.of("a1"), result.woundedEntityIds());
        assertTrue(result.capturedEntityIds().isEmpty());
        assertEquals(Map.of("levy", 50), result.survivorsA().get(1));
    }

    @Test
    void capturedParticipantsAreNotCountedAsLivingSurvivors() {
        CampaignBattleSession session = session();
        session.observe("a1", CampaignBattleSession.Outcome.ALIVE);
        assertTrue(session.observeCaptured("a1"));
        session.observe("a2", CampaignBattleSession.Outcome.DEAD);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        CampaignBattleSession.Result result = session.resolve("realm-b");
        assertEquals(0, result.deployedSurvivorsA());
        assertEquals(2, result.deployedLossesA());
        assertEquals(java.util.Set.of("a1"), result.capturedEntityIds());
    }

    @Test
    void woundedLoserCanBeExplicitlyCapturedAfterBattle() {
        CampaignBattleSession session = session();
        session.observeWounded("a1");
        session.observe("a2", CampaignBattleSession.Outcome.DEAD);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        assertTrue(session.observeCaptured("a1"));
        assertFalse(session.observeCaptured("a1"));
        CampaignBattleSession.Result result = session.resolve("realm-b");
        assertEquals(0, result.deployedSurvivorsA());
        assertEquals(2, result.deployedLossesA());
        assertTrue(result.woundedEntityIds().isEmpty());
        assertEquals(java.util.Set.of("a1"), result.capturedEntityIds());
    }

    @Test
    void captureCannotOverwriteDeathOrRetreat() {
        CampaignBattleSession session = session();
        session.observeRetreat("a1");
        assertThrows(IllegalStateException.class, () -> session.observeCaptured("a1"));
        session.observe("a2", CampaignBattleSession.Outcome.DEAD);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        assertThrows(IllegalStateException.class, () -> session.observeCaptured("a2"));
    }

    @Test
    void identicalObservationsAreIdempotentAndContradictionsFail() {
        CampaignBattleSession session = session();
        assertTrue(session.observe("a1", CampaignBattleSession.Outcome.ALIVE));
        assertFalse(session.observe("a1", CampaignBattleSession.Outcome.ALIVE));
        assertThrows(IllegalStateException.class,
                () -> session.observe("a1", CampaignBattleSession.Outcome.DEAD));
    }

    @Test
    void activeSessionRoundTripsParticipantsAndTerminalObservations() {
        CampaignBattleSession original = session();
        original.observe("a1", CampaignBattleSession.Outcome.ALIVE);
        original.observeRetreat("b1");

        CampaignBattleSession restored = CampaignBattleSession.fromJson(
                encounter(), original.toJson());

        assertEquals(original.observations(), restored.observations());
        assertFalse(restored.readyToResolve());
        restored.observe("a2", CampaignBattleSession.Outcome.DEAD);
        assertTrue(restored.readyToResolve());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(Map.of("levy", 50), result.survivorsA().get(1));
        assertEquals(java.util.Set.of("b1"), result.retreatedEntityIds());
    }

    @Test
    void deploymentPlanAndAppliedReceiptSurviveRestart() {
        CampaignBattleSession original = session();
        Map<String, CampaignBattleField.Position> positions = Map.of(
                "a1", new CampaignBattleField.Position(-30, 0),
                "a2", new CampaignBattleField.Position(-32, 0),
                "b1", new CampaignBattleField.Position(30, 0));
        original.setDeploymentPlan("minecraft:overworld", positions);
        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter(), original.toJson());
        assertEquals("minecraft:overworld", restored.deploymentDimension());
        assertEquals(positions, restored.deploymentPositions());
        assertFalse(restored.deploymentApplied());
        restored.advanceDeploymentWaveCursor(0, restored.deploymentParticipantCount());
        restored.markDeploymentApplied();
        CampaignBattleSession applied = CampaignBattleSession.fromJson(encounter(), restored.toJson());
        assertTrue(applied.deploymentApplied());
        assertEquals(positions, applied.deploymentPositions());
        assertThrows(IllegalStateException.class, () -> applied.setDeploymentPlan("minecraft:the_nether", positions));
    }

    @Test
    void sessionSnapshotCannotBeAttachedToAnotherEncounter() {
        CampaignBattleSession original = session();
        String other = new ArmyEngine.TacticalEncounter("campaign:11:2:100", 11, 100, "2",
                List.of(1), List.of(2), Map.of(1, Map.of("levy", 40)),
                Map.of(2, Map.of("archer", 20)), Map.of(1, "realm-a"),
                Map.of(2, "realm-b"), true, 0, 0).id();
        ArmyEngine.TacticalEncounter mismatched = new ArmyEngine.TacticalEncounter(other, 11, 100, "2",
                List.of(1), List.of(2), Map.of(1, Map.of("levy", 40)),
                Map.of(2, Map.of("archer", 20)), Map.of(1, "realm-a"),
                Map.of(2, "realm-b"), true, 0, 0);
        assertThrows(IllegalArgumentException.class,
                () -> CampaignBattleSession.fromJson(mismatched, original.toJson()));
    }

    @Test
    void rejectsCrossArmyDuplicatePhysicalIdentityAndMissingArmyState() {
        CampaignArmyProjection.Snapshot duplicate = CampaignArmyProjection.project(Map.of(),
                List.of(new CampaignArmyProjection.Participant("same", "levy_spear", "levy", "")),
                Map.of("levy", "levy_spear"));
        CampaignArmyProjection.Snapshot other = CampaignArmyProjection.project(Map.of(),
                List.of(new CampaignArmyProjection.Participant("same", "archer", "archer", "")),
                Map.of("archer", "archer"));
        assertThrows(IllegalArgumentException.class, () -> new CampaignBattleSession(encounter(), List.of(
                new CampaignBattleSession.ArmyState(1, "realm-a", true, duplicate),
                new CampaignBattleSession.ArmyState(2, "realm-b", false, other))));
        assertThrows(IllegalArgumentException.class, () -> new CampaignBattleSession(encounter(), List.of(
                new CampaignBattleSession.ArmyState(1, "realm-a", true,
                        CampaignArmyProjection.project(Map.of("levy", 40), List.of(), Map.of())))));
    }
    @Test
    void twentyThousandCanonicalVirtualParticipantsSurviveSaveRestoreAndResolveDeterministically() {
        ArmyEngine.TacticalEncounter large = new ArmyEngine.TacticalEncounter(
                "campaign:virtual:10k-vs-10k", 10, 100, "war-large",
                List.of(101), List.of(202),
                Map.of(101, Map.of("levy", 100_000)),
                Map.of(202, Map.of("archer", 100_000)),
                Map.of(101, "realm-a"), Map.of(202, "realm-b"), true, 0, 0);
        CampaignBattleSession original = new CampaignBattleSession(large, List.of(
                new CampaignBattleSession.ArmyState(101, "realm-a", true,
                        CampaignArmyProjection.project(Map.of("levy", 100_000), List.of(), Map.of("levy", "levy_spear"))),
                new CampaignBattleSession.ArmyState(202, "realm-b", false,
                        CampaignArmyProjection.project(Map.of("archer", 100_000), List.of(), Map.of("archer", "archer")))));
        List<CampaignVirtualBattle.Participant> virtual = CampaignVirtualBattle.fromReserves(
                large, original.armies(), Map.of("levy", "levy_spear", "archer", "archer"));
        assertEquals(20_000, virtual.size());
        assertEquals(20_000, virtual.stream().map(CampaignVirtualBattle.Participant::entityId).distinct().count());
        assertEquals(10, virtual.get(0).strategicCount());
        assertEquals(CampaignVirtualBattle.powerForUnit("levy_spear", Muster.SCALE, 75, 75),
                virtual.stream().filter(p -> p.sideA()).findFirst().orElseThrow().power(),
                "one materialized soldier and one unloaded canonical soldier use the same combat scale");
        assertTrue(virtual.stream().allMatch(p -> java.util.UUID.fromString(p.entityId()) != null
                && java.util.UUID.fromString(p.characterId()) != null));
        original.registerVirtualParticipants(virtual);
        Map<String, CampaignBattleSession.Outcome> outcomes = CampaignVirtualBattle.simulate(large.id(), virtual);
        original.applyVirtualOutcomes(outcomes);
        assertTrue(original.readyToResolve());

        CampaignBattleSession restored = CampaignBattleSession.fromJson(large, original.toJson());
        assertEquals(20_000, restored.virtualParticipants().size());
        assertEquals(outcomes, restored.observations());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(100_000, result.survivorsA().get(101).get("levy")
                + result.deployedLossesA() * Muster.SCALE);
        assertEquals(100_000, result.survivorsB().get(202).get("archer")
                + result.deployedLossesB() * Muster.SCALE);
    }

    @Test
    void mixedReserveAndUnloadedMusteredVirtualParticipantsDoNotDoubleCount() {
        ArmyEngine.TacticalEncounter mixed = new ArmyEngine.TacticalEncounter(
                "campaign:mixed:virtual-physical", 12, 100, "war-large",
                List.of(101), List.of(202),
                Map.of(101, Map.of("levy", 20)),
                Map.of(202, Map.of("archer", 20)),
                Map.of(101, "realm-a"), Map.of(202, "realm-b"), true, 0, 0);
        CampaignBattleSession session = new CampaignBattleSession(mixed, List.of(
                new CampaignBattleSession.ArmyState(101, "realm-a", true,
                        CampaignArmyProjection.project(Map.of("levy", 20), List.of(), Map.of("levy", "levy_spear"))),
                new CampaignBattleSession.ArmyState(202, "realm-b", false,
                        CampaignArmyProjection.project(Map.of("archer", 20), List.of(), Map.of("archer", "archer")))));
        List<CampaignVirtualBattle.Participant> reserve = CampaignVirtualBattle.fromReserves(
                mixed, session.armies(), Map.of("levy", "levy_spear", "archer", "archer"));
        CampaignVirtualBattle.Participant unloaded = new CampaignVirtualBattle.Participant(
                CampaignVirtualBattle.stableUuid("existing-mustered-body"),
                CampaignVirtualBattle.stableUuid("existing-character"),
                101, "realm-a", true, "levy", "levy_spear", Muster.SCALE, false,
                100, 100, 75, 75);
        List<CampaignVirtualBattle.Participant> all = new java.util.ArrayList<>(reserve);
        all.add(unloaded);
        session.registerVirtualParticipants(all);
        Map<String, CampaignBattleSession.Outcome> outcomes = new java.util.TreeMap<>();
        outcomes.put(reserve.get(0).entityId(), CampaignBattleSession.Outcome.ALIVE);
        outcomes.put(reserve.get(1).entityId(), CampaignBattleSession.Outcome.DEAD);
        outcomes.put(reserve.get(2).entityId(), CampaignBattleSession.Outcome.ALIVE);
        outcomes.put(reserve.get(3).entityId(), CampaignBattleSession.Outcome.DEAD);
        outcomes.put(unloaded.entityId(), CampaignBattleSession.Outcome.ALIVE);
        session.applyVirtualOutcomes(outcomes);

        CampaignBattleSession.Result result = CampaignBattleSession.fromJson(mixed, session.toJson()).resolve("realm-a");
        assertEquals(Map.of("levy", 20), result.survivorsA().get(101));
        assertEquals(Map.of("archer", 10), result.survivorsB().get(202));
        assertEquals(Map.of("levy", 10), result.deployedA().get(101));
        assertEquals(Map.of(), result.deployedB().get(202));
    }

    @Test
    void unloadedPhysicalParticipantKeepsUuidAndIsNotDoubleCountedWhenVirtualized() {
        String entityA = CampaignVirtualBattle.stableUuid("test:unloaded:body-a");
        String characterA = CampaignVirtualBattle.stableUuid("test:unloaded:character-a");
        String entityB = CampaignVirtualBattle.stableUuid("test:unloaded:body-b");
        String characterB = CampaignVirtualBattle.stableUuid("test:unloaded:character-b");
        ArmyEngine.TacticalEncounter encounter = new ArmyEngine.TacticalEncounter(
                "campaign:unloaded:physical-to-virtual", 13, 100, "war-large",
                List.of(101), List.of(202), Map.of(101, Map.of()), Map.of(202, Map.of()),
                Map.of(101, "realm-a"), Map.of(202, "realm-b"), true, 0, 0);
        CampaignBattleSession session = new CampaignBattleSession(encounter, List.of(
                new CampaignBattleSession.ArmyState(101, "realm-a", true,
                        CampaignArmyProjection.project(Map.of(), List.of(
                                new CampaignArmyProjection.Participant(entityA, "levy_spear", "levy", characterA)),
                                Map.of("levy", "levy_spear"))),
                new CampaignBattleSession.ArmyState(202, "realm-b", false,
                        CampaignArmyProjection.project(Map.of(), List.of(
                                new CampaignArmyProjection.Participant(entityB, "archer", "archer", characterB)),
                                Map.of("archer", "archer")))));
        assertTrue(session.virtualizeUnloadedPhysicalParticipant(entityA, characterA, "levy_spear", 75, 75));
        assertTrue(session.virtualizeUnloadedPhysicalParticipant(entityB, characterB, "archer", 75, 75));
        CampaignVirtualBattle.Participant virtualA = session.virtualParticipants().stream()
                .filter(p -> p.entityId().equals(entityA)).findFirst().orElseThrow();
        assertEquals(characterA, virtualA.characterId());
        assertFalse(virtualA.reserveBacked());
        session.setDeploymentPlan("minecraft:overworld", Map.of(
                entityA, new CampaignBattleField.Position(10, 10),
                entityB, new CampaignBattleField.Position(20, 20)));
        session.advanceDeploymentWaveCursor(0, session.deploymentParticipantCount());
        session.markDeploymentApplied();
        session.applyVirtualOutcomes(Map.of(entityA, CampaignBattleSession.Outcome.ALIVE,
                entityB, CampaignBattleSession.Outcome.DEAD));
        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter, session.toJson());
        assertTrue(restored.deploymentApplied());
        assertEquals(2, restored.deploymentPositions().size());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(Map.of("levy", Muster.SCALE), result.survivorsA().get(101));
        assertEquals(Map.of(), result.survivorsB().get(202));
        assertEquals(Map.of("levy", Muster.SCALE), result.deployedA().get(101));
        assertEquals(Map.of("archer", Muster.SCALE), result.deployedB().get(202));
    }

    @Test
    void mixedPhysicalUnloadedAndReserveParticipantsReconcileExactlyOnceAfterRestart() {
        String loadedA = CampaignVirtualBattle.stableUuid("mixed:loaded:a");
        String unloadedA = CampaignVirtualBattle.stableUuid("mixed:unloaded:a");
        String loadedB = CampaignVirtualBattle.stableUuid("mixed:loaded:b");
        String unloadedB = CampaignVirtualBattle.stableUuid("mixed:unloaded:b");
        String characterUnloadedA = CampaignVirtualBattle.stableUuid("mixed:character:unloaded:a");
        String characterUnloadedB = CampaignVirtualBattle.stableUuid("mixed:character:unloaded:b");
        ArmyEngine.TacticalEncounter mixed = new ArmyEngine.TacticalEncounter(
                "campaign:mixed:physical-unloaded-reserve-restart", 14, 100, "war-mixed",
                List.of(101), List.of(202),
                Map.of(101, Map.of("levy", 20)),
                Map.of(202, Map.of("archer", 20)),
                Map.of(101, "realm-a"), Map.of(202, "realm-b"), true, 0, 0);
        CampaignBattleSession original = new CampaignBattleSession(mixed, List.of(
                new CampaignBattleSession.ArmyState(101, "realm-a", true,
                        CampaignArmyProjection.project(Map.of("levy", 20), List.of(
                                new CampaignArmyProjection.Participant(loadedA, "levy_spear", "levy", "character-loaded-a"),
                                new CampaignArmyProjection.Participant(unloadedA, "levy_spear", "levy", characterUnloadedA)),
                                Map.of("levy", "levy_spear"))),
                new CampaignBattleSession.ArmyState(202, "realm-b", false,
                        CampaignArmyProjection.project(Map.of("archer", 20), List.of(
                                new CampaignArmyProjection.Participant(loadedB, "archer", "archer", "character-loaded-b"),
                                new CampaignArmyProjection.Participant(unloadedB, "archer", "archer", characterUnloadedB)),
                                Map.of("archer", "archer")))));

        List<CampaignVirtualBattle.Participant> reserves = CampaignVirtualBattle.fromReserves(
                mixed, original.armies(), Map.of("levy", "levy_spear", "archer", "archer"));
        original.registerVirtualParticipants(reserves);
        assertTrue(original.virtualizeUnloadedPhysicalParticipant(
                unloadedA, characterUnloadedA, "levy_spear", 75, 75));
        assertTrue(original.virtualizeUnloadedPhysicalParticipant(
                unloadedB, characterUnloadedB, "archer", 75, 75));

        original.observe(loadedA, CampaignBattleSession.Outcome.ALIVE);
        original.observe(loadedB, CampaignBattleSession.Outcome.DEAD);
        Map<String, CampaignBattleSession.Outcome> virtualOutcomes = new java.util.TreeMap<>();
        for (CampaignVirtualBattle.Participant participant : original.virtualParticipants()) {
            CampaignBattleSession.Outcome outcome;
            if (participant.entityId().equals(unloadedA)) outcome = CampaignBattleSession.Outcome.WOUNDED;
            else if (participant.entityId().equals(unloadedB)) outcome = CampaignBattleSession.Outcome.CAPTURED;
            else outcome = participant.sideA()
                    ? (virtualOutcomes.keySet().stream().filter(id -> original.virtualParticipants().stream()
                            .anyMatch(p -> p.entityId().equals(id) && p.sideA() && p.reserveBacked())).count() == 0
                            ? CampaignBattleSession.Outcome.ALIVE : CampaignBattleSession.Outcome.DEAD)
                    : (virtualOutcomes.keySet().stream().filter(id -> original.virtualParticipants().stream()
                            .anyMatch(p -> p.entityId().equals(id) && !p.sideA() && p.reserveBacked())).count() == 0
                            ? CampaignBattleSession.Outcome.ALIVE : CampaignBattleSession.Outcome.DEAD);
            virtualOutcomes.put(participant.entityId(), outcome);
        }
        original.applyVirtualOutcomes(virtualOutcomes);
        assertTrue(original.readyToResolve());

        CampaignBattleSession restored = CampaignBattleSession.fromJson(mixed, original.toJson());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(Map.of("levy", 30), result.survivorsA().get(101),
                "one loaded, one unloaded and one reserve-backed participant survive for side A");
        assertEquals(Map.of("archer", 10), result.survivorsB().get(202),
                "only the reserve-backed survivor returns for side B");
        assertEquals(Map.of(101, Map.of("levy", 20)), result.deployedA(),
                "deployed roster counts the two originally mustered physical identities exactly once");
        assertEquals(Map.of(202, Map.of("archer", 20)), result.deployedB(),
                "unloaded physical identities remain in the original deployed roster exactly once");
        assertEquals(java.util.Set.of(unloadedB), result.capturedEntityIds());
        assertEquals(java.util.Set.of(unloadedA), result.woundedEntityIds());
        assertEquals(3, result.deployedSurvivorsA());
        assertEquals(1, result.deployedSurvivorsB());
        assertEquals(1, result.deployedLossesA());
        assertEquals(3, result.deployedLossesB());
    }

    @Test
    void campaignLedgerResolvesAndRestoresTwentyThousandPhysicalIdentities() {
        List<CampaignArmyProjection.Participant> sideA = new java.util.ArrayList<>(10_000);
        List<CampaignArmyProjection.Participant> sideB = new java.util.ArrayList<>(10_000);
        for (int i = 0; i < 10_000; i++) {
            String entityA = java.util.UUID.nameUUIDFromBytes(
                    ("maqan:test:army-a:" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            String entityB = java.util.UUID.nameUUIDFromBytes(
                    ("maqan:test:army-b:" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            String characterA = java.util.UUID.nameUUIDFromBytes(
                    ("maqan:test:character-a:" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            String characterB = java.util.UUID.nameUUIDFromBytes(
                    ("maqan:test:character-b:" + i).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            sideA.add(new CampaignArmyProjection.Participant(entityA, "levy_spear", "levy", characterA));
            sideB.add(new CampaignArmyProjection.Participant(entityB, "archer", "archer", characterB));
        }
        // The encounter roster is the strategic reserve. The 10,000 deployed bodies
        // are projected separately and each represents Muster.SCALE strategic people.
        ArmyEngine.TacticalEncounter largeEncounter = new ArmyEngine.TacticalEncounter(
                "campaign:large-scale:10k-vs-10k", 10, 100, "war-large",
                List.of(101), List.of(202),
                Map.of(101, Map.of()),
                Map.of(202, Map.of()),
                Map.of(101, "realm-a"), Map.of(202, "realm-b"), true, 0, 0);
        CampaignBattleSession original = new CampaignBattleSession(largeEncounter, List.of(
                new CampaignBattleSession.ArmyState(101, "realm-a", true,
                        CampaignArmyProjection.project(Map.of(), sideA, Map.of("levy", "levy_spear"))),
                new CampaignBattleSession.ArmyState(202, "realm-b", false,
                        CampaignArmyProjection.project(Map.of(), sideB, Map.of("archer", "archer")))));

        for (int i = 0; i < 10_000; i++) {
            original.observe(sideA.get(i).entityId(), CampaignBattleSession.Outcome.ALIVE);
            original.observe(sideB.get(i).entityId(), CampaignBattleSession.Outcome.DEAD);
        }
        assertTrue(original.readyToResolve());

        CampaignBattleSession restored = CampaignBattleSession.fromJson(largeEncounter, original.toJson());
        assertTrue(restored.readyToResolve());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(10_000, result.deployedSurvivorsA());
        assertEquals(0, result.deployedSurvivorsB());
        assertEquals(0, result.deployedLossesA());
        assertEquals(10_000, result.deployedLossesB());
        assertEquals(Map.of("levy", 100_000), result.survivorsA().get(101));
        assertEquals(Map.of(), result.survivorsB().get(202));
    }

}
