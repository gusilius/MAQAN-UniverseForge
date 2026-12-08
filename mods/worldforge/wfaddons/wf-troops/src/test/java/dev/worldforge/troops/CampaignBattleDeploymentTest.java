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
