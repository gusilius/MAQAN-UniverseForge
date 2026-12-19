package dev.worldforge.troops;

import java.util.List;

/** Deterministic bounded slices of a canonical campaign deployment roster. */
public final class CampaignDeploymentWave {
    private CampaignDeploymentWave() {}

    public static List<String> next(List<String> orderedParticipantIds, int cursor, int maxParticipants) {
        if (orderedParticipantIds == null || maxParticipants <= 0
                || cursor < 0 || cursor > orderedParticipantIds.size())
            throw new IllegalArgumentException("invalid campaign deployment wave");
        int end = Math.min(orderedParticipantIds.size(), Math.addExact(cursor, maxParticipants));
        return List.copyOf(orderedParticipantIds.subList(cursor, end));
    }

    public static int nextCursor(int cursor, int waveSize) {
        if (cursor < 0 || waveSize < 0) throw new IllegalArgumentException("invalid campaign deployment cursor");
        return Math.addExact(cursor, waveSize);
    }
}
