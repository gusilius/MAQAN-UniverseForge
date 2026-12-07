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
        assertThrows(IllegalStateException.class, () -> coordinator.complete("campaign:4:war:2"));
    }

    @Test
    void completedEncounterIsRemovedExactlyOnce() {
        CampaignBattleCoordinator coordinator = new CampaignBattleCoordinator();
        coordinator.offer(encounter());
        coordinator.choose("campaign:4:war:2", CampaignBattleDecision.Choice.AUTO_RESOLVE);
        coordinator.complete("campaign:4:war:2");
        assertNull(coordinator.encounter("campaign:4:war:2"));
        assertTrue(coordinator.pending().isEmpty());
    }
}
