package dev.worldforge.troops;

import org.junit.jupiter.api.Test;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class CampaignDeploymentWaveTest {
    @Test
    void slicesLargeRosterInStableBoundedWaves() {
        List<String> ids = java.util.stream.IntStream.range(0, 101).mapToObj(i -> "participant-" + i).toList();
        List<String> first = CampaignDeploymentWave.next(ids, 0, 48);
        List<String> second = CampaignDeploymentWave.next(ids, 48, 48);
        List<String> third = CampaignDeploymentWave.next(ids, 96, 48);
        assertEquals(48, first.size());
        assertEquals(48, second.size());
        assertEquals(List.of("participant-96", "participant-97", "participant-98", "participant-99", "participant-100"), third);
        assertEquals(101, CampaignDeploymentWave.nextCursor(96, third.size()));
        assertEquals("participant-48", second.get(0));
    }

    @Test
    void rejectsInvalidCursorAndWaveSize() {
        assertThrows(IllegalArgumentException.class, () -> CampaignDeploymentWave.next(List.of("a"), -1, 1));
        assertThrows(IllegalArgumentException.class, () -> CampaignDeploymentWave.next(List.of("a"), 0, 0));
        assertThrows(IllegalArgumentException.class, () -> CampaignDeploymentWave.next(List.of("a"), 2, 1));
        assertThrows(IllegalArgumentException.class, () -> CampaignDeploymentWave.nextCursor(1, -1));
    }
}
