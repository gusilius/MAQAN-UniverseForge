package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CampaignBattleDeploymentTest {
    private static ArmyEngine.TacticalEncounter encounter() {
        return new ArmyEngine.TacticalEncounter("campaign:3:9:17", 3, 17, "9",
                List.of(11), List.of(12), Map.of(11, Map.of("levy", 40)),
                Map.of(12, Map.of("archer", 20)), Map.of(11, "realm-a"),
                Map.of(12, "realm-b"), true, 0, 0);
    }

    private static CampaignBattleField.Plan field() {
        return new CampaignBattleField.Plan(17, 0, 0, 100,
                List.of(new CampaignBattleField.Position(-30, 0)),
                List.of(new CampaignBattleField.Position(30, 0)), 90, 270);
    }

    private static List<CampaignBattleDeployment.ArmyDeployment> deployments() {
        CampaignArmyProjection.Snapshot a = CampaignArmyProjection.project(Map.of("levy", 40),
                List.of(new CampaignArmyProjection.Participant("a1", "levy_spear", "levy", "person-a")),
                Map.of("levy", "levy_spear"));
        CampaignArmyProjection.Snapshot b = CampaignArmyProjection.project(Map.of("archer", 20),
                List.of(new CampaignArmyProjection.Participant("b1", "archer", "archer", "person-b")),
                Map.of("archer", "archer"));
        return List.of(
                new CampaignBattleDeployment.ArmyDeployment(
                        new CampaignBattleSession.ArmyState(11, "realm-a", true, a), "minecraft:overworld",
                        List.of(new CampaignBattleDeployment.PhysicalPosition("a1", "minecraft:overworld", -30, 0))),
                new CampaignBattleDeployment.ArmyDeployment(
                        new CampaignBattleSession.ArmyState(12, "realm-b", false, b), "minecraft:overworld",
                        List.of(new CampaignBattleDeployment.PhysicalPosition("b1", "minecraft:overworld", 30, 0))));
    }

    @Test
    void acceptsOnlyCompletePhysicalRosterInsideLoadedBattlefield() {
        AtomicInteger checks = new AtomicInteger();
        CampaignBattleDeployment.Ready ready = CampaignBattleDeployment.prepare(
                encounter(), field(), deployments(), position -> { checks.incrementAndGet(); return true; });
        assertEquals("minecraft:overworld", ready.dimension());
        assertEquals(2, ready.participantPositions().size());
        assertEquals(2, checks.get());
        assertFalse(ready.session().readyToResolve());
        assertEquals(ready.participantPositions(), ready.session().deploymentPositions());
        assertEquals("minecraft:overworld", ready.session().deploymentDimension());
        assertFalse(ready.session().deploymentApplied());
    }


    @Test
    void mixedLoadedAndUnloadedPhysicalRosterKeepsCanonicalIdentityAcrossRestore() {
        String unloadedId = "00000000-0000-0000-0000-000000000011";
        String characterId = "00000000-0000-0000-0000-000000000111";
        CampaignArmyProjection.Snapshot mixed = CampaignArmyProjection.project(Map.of("levy", 40),
                List.of(
                        new CampaignArmyProjection.Participant("a1", "levy_spear", "levy", "person-a"),
                        new CampaignArmyProjection.Participant(unloadedId, "levy_spear", "levy", characterId)),
                Map.of("levy", "levy_spear"));
        var a = new CampaignBattleDeployment.ArmyDeployment(
                new CampaignBattleSession.ArmyState(11, "realm-a", true, mixed), "minecraft:overworld",
                List.of(new CampaignBattleDeployment.PhysicalPosition("a1", "minecraft:overworld", -30, 0)));
        var b = deployments().get(1);
        var unloaded = new CampaignBattleDeployment.UnloadedPhysicalParticipant(
                11, unloadedId, characterId, "levy_spear", "minecraft:overworld",
                -32, 0, 80, 70);

        var ready = CampaignBattleDeployment.prepare(encounter(), field(), List.of(a, b), List.of(),
                List.of(unloaded), position -> true);
        CampaignBattleSession original = ready.session();
        assertEquals(3, ready.participantPositions().size());
        assertEquals(1, original.virtualParticipants().size());
        var virtual = original.virtualParticipants().iterator().next();
        assertEquals(unloadedId, virtual.entityId());
        assertEquals(characterId, virtual.characterId());
        assertFalse(virtual.reserveBacked());
        assertTrue(original.materializeVirtualizedParticipant(unloadedId));
        assertTrue(original.virtualParticipants().isEmpty());
        assertTrue(original.virtualizeUnloadedPhysicalParticipant(
                unloadedId, characterId, "levy_spear", 80, 70));

        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter(), original.toJson());
        assertEquals(unloadedId, restored.virtualParticipants().iterator().next().entityId());
        restored.observe("a1", CampaignBattleSession.Outcome.ALIVE);
        restored.observe(unloadedId, CampaignBattleSession.Outcome.WOUNDED);
        restored.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        assertTrue(restored.readyToResolve());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(2, result.deployedSurvivorsA());
        assertEquals(0, result.deployedLossesA());
        assertEquals(Map.of("levy", 60), result.survivorsA().get(11));
        assertEquals(Map.of("levy", 20), result.deployedA().get(11));
        assertEquals(java.util.Set.of(unloadedId), result.woundedEntityIds());
    }


    @Test
    void rosterSnapshotVirtualParticipantsJoinTheSamePreparedBattleSession() {
        String entityId = "00000000-0000-0000-0000-000000000211";
        String characterId = "00000000-0000-0000-0000-000000000212";
        CampaignArmyProjection.Snapshot reserveOnly = CampaignArmyProjection.project(
                Map.of("levy", 40), List.of(), Map.of("levy", "levy_spear"));
        var a = new CampaignBattleDeployment.ArmyDeployment(
                new CampaignBattleSession.ArmyState(11, "realm-a", true, reserveOnly),
                "minecraft:overworld", List.of());
        var b = deployments().get(1);
        var virtual = new CampaignVirtualBattle.Participant(entityId, characterId, 11,
                "realm-a", true, "levy", "levy_spear", Muster.SCALE, false,
                100, 100, 75, 75);

        var ready = CampaignBattleDeployment.prepare(encounter(), field(), List.of(a, b),
                List.of(), List.of(), List.of(virtual), position -> true);
        CampaignBattleSession session = ready.session();
        assertEquals(1, session.virtualParticipants().size());
        assertEquals(1, ready.participantPositions().size());
        session.observe(entityId, CampaignBattleSession.Outcome.ALIVE);
        session.observe("b1", CampaignBattleSession.Outcome.ALIVE);
        assertTrue(session.readyToResolve());

        CampaignBattleSession restored = CampaignBattleSession.fromJson(encounter(), session.toJson());
        CampaignBattleSession.Result result = restored.resolve("realm-a");
        assertEquals(1, result.deployedSurvivorsA());
        assertEquals(Map.of("levy", 50), result.survivorsA().get(11));
        assertEquals(Map.of("levy", 10), result.deployedA().get(11));
    }

    @Test
    void remotePhysicalArmyCannotBeTeleportedIntoCampaignBattle() {
        assertDoesNotThrow(() -> CampaignBattleDeployment.requireAtBattlefield(field(), -30, 0));
        assertThrows(IllegalStateException.class,
                () -> CampaignBattleDeployment.requireAtBattlefield(field(), 500, 500));
        assertThrows(IllegalArgumentException.class,
                () -> CampaignBattleDeployment.requireAtBattlefield(field(), Double.NaN, 0));
    }

    @Test
    void unloadedChunkAndMissingParticipantFailClosed() {
        assertThrows(IllegalStateException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), deployments(), position -> false));
        var complete = deployments();
        var a = complete.get(0);
        var missing = new CampaignBattleDeployment.ArmyDeployment(a.army(), a.dimension(), List.of());
        assertThrows(IllegalStateException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), List.of(missing, complete.get(1)), position -> true));
    }

    @Test
    void differentDimensionsOrOutsideBattleRadiusAreRejected() {
        var complete = deployments();
        var b = complete.get(1);
        var wrongDimension = new CampaignBattleDeployment.ArmyDeployment(b.army(),
                "minecraft:the_nether", b.participants());
        assertThrows(IllegalStateException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), List.of(complete.get(0), wrongDimension), position -> true));

        var far = new CampaignBattleDeployment.ArmyDeployment(b.army(), b.dimension(),
                List.of(new CampaignBattleDeployment.PhysicalPosition("b1", b.dimension(), 500, 500)));
        assertThrows(IllegalStateException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), List.of(complete.get(0), far), position -> true));
    }

    @Test
    void reserveOnlyArmyCanJoinAnEncounterWithPhysicalAllies() {
        var complete = deployments();
        var reserveOnly = new CampaignBattleDeployment.ArmyDeployment(
                new CampaignBattleSession.ArmyState(11, "realm-a", true,
                        CampaignArmyProjection.project(Map.of("levy", 40), List.of(),
                                Map.of("levy", "levy_spear"))),
                "minecraft:overworld", List.of());
        var result = CampaignBattleDeployment.prepare(encounter(), field(),
                List.of(reserveOnly, complete.get(1)), position -> true);
        assertEquals(1, result.participantPositions().size());
        assertEquals(40, result.session().armies().stream()
                .filter(army -> army.armyId() == 11).findFirst().orElseThrow()
                .projection().strategicReserve().get("levy"));
    }

    @Test
    void fortGarrisonParticipantsJoinCorrectSideAndLoadedBattlefield() {
        var forts = List.of(new CampaignBattleDeployment.FortDeployment(
                new CampaignBattleSession.FortParticipant("fort-a", 4, "realm-a", "levy_spear",
                        true, "minecraft:overworld", 0, 0)));
        var result = CampaignBattleDeployment.prepare(encounter(), field(), deployments(), forts,
                position -> true);
        assertEquals(3, result.participantPositions().size());
        assertEquals(1, result.session().fortParticipants().size());
        assertTrue(result.participantPositions().containsKey("fort-a"));
    }

    @Test
    void fortGarrisonWithWrongSideOrUnloadedChunkIsRejected() {
        var wrongSide = List.of(new CampaignBattleDeployment.FortDeployment(
                new CampaignBattleSession.FortParticipant("fort-a", 4, "realm-a", "levy_spear",
                        false, "minecraft:overworld", 0, 0)));
        assertThrows(IllegalArgumentException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), deployments(), wrongSide, position -> true));
        var valid = List.of(new CampaignBattleDeployment.FortDeployment(
                new CampaignBattleSession.FortParticipant("fort-a", 4, "realm-a", "levy_spear",
                        true, "minecraft:overworld", 0, 0)));
        assertThrows(IllegalStateException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), deployments(), valid, position -> false));
    }

    @Test
    void everyCampaignArmyMustBePresentExactlyOnce() {
        assertThrows(IllegalArgumentException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), List.of(deployments().get(0)), position -> true));
        var both = deployments();
        assertThrows(IllegalArgumentException.class, () -> CampaignBattleDeployment.prepare(
                encounter(), field(), List.of(both.get(0), both.get(0), both.get(1)), position -> true));
    }
}
