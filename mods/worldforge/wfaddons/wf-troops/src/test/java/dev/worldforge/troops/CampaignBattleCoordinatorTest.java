package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CampaignBattleCoordinatorTest {
    private static ArmyEngine.TacticalEncounter encounter() {
        return new ArmyEngine.TacticalEncounter("campaign:4:war:2", 4, 10, "2",
                List.of(1), List.of(2), Map.of(1, Map.of("infantry", 100)),
                Map.of(2, Map.of("infantry", 80)), Map.of(1, "realm-a"),
                Map.of(2, "realm-b"), true, 120, 240);
    }

    @Test
    void repeatedStrategicOffersAreDeduplicatedUntilDecision() {
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        CampaignBattleDecision first = coordinator.offer(encounter());
        CampaignBattleDecision second = coordinator.offer(encounter());
        assertSame(first, second);
        assertEquals(1, coordinator.pending().size());
        assertNull(first.choice());
    }

    @Test
    void encounterSnapshotCannotDriftWhileDecisionIsPending() {
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter());
        ArmyEngine.TacticalEncounter changed = new ArmyEngine.TacticalEncounter("campaign:4:war:2",
                4, 10, "2", List.of(1), List.of(2), Map.of(1, Map.of("infantry", 101)),
                Map.of(2, Map.of("infantry", 80)), Map.of(1, "realm-a"),
                Map.of(2, "realm-b"), true, 120, 240);
        assertThrows(IllegalStateException.class, () -> coordinator.offer(changed));
    }

    @Test
    void decisionIsNotAutomaticallyCompleted() {
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter());
        coordinator.choose("campaign:4:war:2", CampaignBattleDecision.Choice.ATTACK);
        assertEquals(CampaignBattleDecision.State.TACTICAL,
                coordinator.decision("campaign:4:war:2").state());
        assertNotNull(coordinator.encounter("campaign:4:war:2"));
        assertTrue(coordinator.decision("campaign:4:war:2").chosen());
        assertFalse(coordinator.decision("campaign:4:war:2").completed());
        assertEquals(1, coordinator.active().size());
    }

    @Test
    void pendingAndChosenDecisionsSurviveJsonRoundTrip() {
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter());
        coordinator.offer(new ArmyEngine.TacticalEncounter("campaign:5:war:2", 5, 11, "2",
                List.of(3), List.of(4), Map.of(3, Map.of("archer", 30)),
                Map.of(4, Map.of("infantry", 40)), Map.of(3, "realm-a"),
                Map.of(4, "realm-b"), false, -12.5, 44.25));
        coordinator.choose("campaign:5:war:2", CampaignBattleDecision.Choice.RETREAT);

        CampaignBattleCoordinator restored = new CampaignBattleCoordinator();
        restored.fromJson(coordinator.toJson());
        assertEquals(1, restored.pending().size());
        assertEquals(2, restored.active().size());
        assertEquals(CampaignBattleDecision.Choice.RETREAT,
                restored.decision("campaign:5:war:2").choice());
        assertEquals(Map.of(3, Map.of("archer", 30)),
                restored.encounter("campaign:5:war:2").sideARosters());
        assertEquals(-12.5, restored.encounter("campaign:5:war:2").centerX());
    }

    @Test
    void malformedSnapshotDoesNotPartiallyReplaceCurrentState() {
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter());
        assertThrows(IllegalArgumentException.class, () -> coordinator.fromJson("{\"version\":1,\"encounters\":[{}]}"));
        assertEquals(1, coordinator.pending().size());
    }

    @Test
    void completedEncounterIsRemovedExactlyOnce() {
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter());
        coordinator.choose("campaign:4:war:2", CampaignBattleDecision.Choice.AUTO_RESOLVE);
        coordinator.complete("campaign:4:war:2");
        assertNotNull(coordinator.encounter("campaign:4:war:2"));
        assertEquals(1, coordinator.purgeCompleted());
        assertNull(coordinator.encounter("campaign:4:war:2"));
        assertEquals(0, coordinator.purgeCompleted());
        assertTrue(coordinator.pending().isEmpty());
    }
}
