package dev.worldforge.troops;

import java.util.*;

/**
 * Immutable projection of one campaign army into its deployed physical soldiers.
 *
 * Strategic manpower is stored in wf-army while each deployed TroopEntity represents
 * Muster.SCALE people. Keeping the two parts separate prevents campaign battles from
 * either losing deployed soldiers or counting them twice.
 */
public final class CampaignArmyProjection {
    private CampaignArmyProjection() {}

    public record Participant(String entityId, String troopUnitId,
                              String strategicUnitId, String characterId) {
        public Participant {
            if (entityId == null || entityId.isBlank() || entityId.length() > 128)
                throw new IllegalArgumentException("invalid physical participant entity ID");
            if (troopUnitId == null || !troopUnitId.matches("[a-z0-9_.:-]{1,64}"))
                throw new IllegalArgumentException("invalid physical troop unit ID");
            strategicUnitId = strategicUnitId == null ? "" : strategicUnitId;
            characterId = characterId == null ? "" : characterId;
        }
    }

    public record Snapshot(Map<String, Integer> strategicReserve,
                           Map<String, Integer> deployedByStrategicType,
                           Map<String, Integer> combinedRoster,
                           List<Participant> participants) {
        public Snapshot {
            strategicReserve = immutableCounts(strategicReserve);
            deployedByStrategicType = immutableCounts(deployedByStrategicType);
            combinedRoster = immutableCounts(combinedRoster);
            participants = List.copyOf(participants);
        }
    }

    /** Builds a lossless roster view. Every physical body must resolve to its exact source type. */
    public static Snapshot project(Map<String, Integer> strategicReserve,
                                   Collection<Participant> physicalParticipants,
                                   Map<String, String> armyTypeMap) {
        Map<String, Integer> reserve = immutableCounts(strategicReserve);
        if (physicalParticipants == null || armyTypeMap == null)
            throw new IllegalArgumentException("physical participants and army type map are required");

        List<Participant> ordered = new ArrayList<>(physicalParticipants);
        if (ordered.stream().anyMatch(Objects::isNull))
            throw new IllegalArgumentException("physical participant list contains null");
        ordered.sort(Comparator.comparing(Participant::entityId));
        Set<String> seen = new HashSet<>();
        Map<String, Integer> deployed = new TreeMap<>();
        for (Participant participant : ordered) {
            if (participant == null || !seen.add(participant.entityId()))
                throw new IllegalArgumentException("duplicate or null physical participant");
            Map<String, Integer> source = Muster.back(participant.troopUnitId(),
                    participant.strategicUnitId(), armyTypeMap);
            if (source.isEmpty() || source.size() != 1)
                throw new IllegalStateException("physical participant has no exact strategic source: "
                        + participant.entityId());
            source.forEach((type, count) -> deployed.merge(type, count, Math::addExact));
        }

        Map<String, Integer> combined = new TreeMap<>(reserve);
        deployed.forEach((type, count) -> combined.merge(type, count, Math::addExact));
        return new Snapshot(reserve, deployed, combined, ordered);
    }

    /**
     * Rebuilds the post-battle strategic roster from untouched reserve manpower and
     * surviving physical UUIDs. Unknown/duplicate survivors are rejected, never guessed.
     */
    public static Map<String, Integer> survivors(Snapshot snapshot,
                                                  Collection<String> survivingEntityIds) {
        if (snapshot == null || survivingEntityIds == null)
            throw new IllegalArgumentException("battle snapshot and survivor identities are required");
        Map<String, Participant> participants = new HashMap<>();
        for (Participant participant : snapshot.participants())
            participants.put(participant.entityId(), participant);

        Set<String> survivors = new HashSet<>();
        Map<String, Integer> result = new TreeMap<>(snapshot.strategicReserve());
        for (String entityId : survivingEntityIds) {
            if (entityId == null || !survivors.add(entityId))
                throw new IllegalArgumentException("duplicate or null surviving entity ID");
            Participant participant = participants.get(entityId);
            if (participant == null)
                throw new IllegalArgumentException("survivor was not part of the original encounter: " + entityId);
            if (participant.strategicUnitId().isBlank())
                throw new IllegalStateException("surviving physical participant has no canonical strategic source: " + entityId);
            result.merge(participant.strategicUnitId(), Muster.SCALE, Math::addExact);
        }
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, Integer> immutableCounts(Map<String, Integer> source) {
        if (source == null) throw new IllegalArgumentException("roster is required");
        Map<String, Integer> copy = new TreeMap<>();
        source.forEach((type, count) -> {
            if (type == null || !type.matches("[a-z0-9_.:-]{1,64}") || count == null || count < 0)
                throw new IllegalArgumentException("invalid strategic roster entry");
            if (count > 0) copy.put(type, count);
        });
        return Collections.unmodifiableMap(copy);
    }
}
