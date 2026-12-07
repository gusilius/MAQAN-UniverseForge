package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class CampaignArmyProjectionTest {
    private static final Map<String, String> TYPES = Map.of(
            "levy", "levy_spear",
            "archer", "archer",
            "knight", "knight");

    @Test
    void combinesUnmobilizedReserveWithExactDeployedSourceTypes() {
        CampaignArmyProjection.Snapshot snapshot = CampaignArmyProjection.project(
                Map.of("levy", 40, "archer", 20),
                List.of(
                        new CampaignArmyProjection.Participant("00000000-0000-0000-0000-000000000002",
                                "archer", "archer", "character-b"),
                        new CampaignArmyProjection.Participant("00000000-0000-0000-0000-000000000001",
                                "levy_spear", "levy", "character-a")),
                TYPES);

        assertEquals(Map.of("levy", 10, "archer", 10), snapshot.deployedByStrategicType());
        assertEquals(Map.of("levy", 50, "archer", 30), snapshot.combinedRoster());
        assertEquals("00000000-0000-0000-0000-000000000001",
                snapshot.participants().get(0).entityId());
    }

    @Test
    void battleSurvivorsReturnOnlySurvivingBodiesAndPreserveReserve() {
        CampaignArmyProjection.Snapshot snapshot = CampaignArmyProjection.project(
                Map.of("levy", 40),
                List.of(
                        new CampaignArmyProjection.Participant("troop-a", "levy_spear", "levy", "person-a"),
                        new CampaignArmyProjection.Participant("troop-b", "levy_spear", "levy", "person-b")),
                TYPES);

        assertEquals(Map.of("levy", 50),
                CampaignArmyProjection.survivors(snapshot, List.of("troop-a")));
        assertEquals(Map.of("levy", 40),
                CampaignArmyProjection.survivors(snapshot, List.of()));
    }

    @Test
    void rejectsAmbiguousOrMissingSourceMappingInsteadOfGuessing() {
        Map<String, String> ambiguous = Map.of("levy", "spear", "militia", "spear");
        assertThrows(IllegalStateException.class, () -> CampaignArmyProjection.project(
                Map.of(), List.of(new CampaignArmyProjection.Participant("troop-a", "spear", "", "")),
                ambiguous));
        assertThrows(IllegalStateException.class, () -> CampaignArmyProjection.project(
                Map.of(), List.of(new CampaignArmyProjection.Participant("troop-a", "unknown", "levy", "")),
                TYPES));
    }

    @Test
    void rejectsDuplicateParticipantsAndUnknownSurvivors() {
        CampaignArmyProjection.Participant participant =
                new CampaignArmyProjection.Participant("troop-a", "levy_spear", "levy", "");
        assertThrows(IllegalArgumentException.class, () -> CampaignArmyProjection.project(
                Map.of(), List.of(participant, participant), TYPES));
        CampaignArmyProjection.Snapshot snapshot = CampaignArmyProjection.project(
                Map.of(), List.of(participant), TYPES);
        assertThrows(IllegalArgumentException.class, () ->
                CampaignArmyProjection.survivors(snapshot, List.of("not-in-encounter")));
    }
}
