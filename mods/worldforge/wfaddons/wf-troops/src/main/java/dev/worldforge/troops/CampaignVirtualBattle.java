package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;

import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Canonical identities and deterministic aggregate combat for campaign participants
 * that are not currently materialized as Minecraft entities.
 *
 * A virtual participant is still an individual with stable entity and Character UUIDs.
 * strategicCount is normally one; an unloaded previously-mustered TroopEntity keeps its
 * original UUID and represents Muster.SCALE people until it is materialized again.
 */
public final class CampaignVirtualBattle {
    private CampaignVirtualBattle() {}

    public static final int MAX_CANONICAL_PARTICIPANTS = 100_000;
    /** Eight durable virtual combat rounds spread across the live tactical encounter. */
    public static final int VIRTUAL_COMBAT_ROUNDS = 8;

    public record Participant(String entityId, String characterId, int armyId, String realm,
                              boolean sideA, String strategicUnitId, String troopUnitId,
                              int strategicCount, boolean reserveBacked,
                              int attack, int defense, int morale, int supply) {
        public Participant {
            requireUuid(entityId, "participant UUID");
            requireUuid(characterId, "Character UUID");
            if (armyId <= 0 || realm == null || realm.isBlank()
                    || strategicUnitId == null || !strategicUnitId.matches("[a-z0-9_.:-]{1,64}")
                    || troopUnitId == null || !troopUnitId.matches("[a-z0-9_.:-]{1,64}")
                    || strategicCount <= 0 || strategicCount > Muster.SCALE
                    || attack < 1 || attack > 1000 || defense < 1 || defense > 1000
                    || morale < 0 || morale > 100 || supply < 0 || supply > 100)
                throw new IllegalArgumentException("invalid virtual campaign participant");
        }

        public long power() {
            return powerForStats(attack, defense, strategicCount, morale, supply);
        }
    }

    /** Creates stable individual UUIDs for strategic reserve manpower. */
    public static List<Participant> fromReserves(ArmyEngine.TacticalEncounter encounter,
                                                  Collection<CampaignBattleSession.ArmyState> armies,
                                                  Map<String, String> armyTypeMap) {
        Objects.requireNonNull(encounter, "encounter");
        Objects.requireNonNull(armies, "armies");
        Objects.requireNonNull(armyTypeMap, "army type map");
        List<Participant> result = new ArrayList<>();
        for (CampaignBattleSession.ArmyState army : armies) {
            for (Map.Entry<String, Integer> entry : army.projection().strategicReserve().entrySet()) {
                String troop = armyTypeMap.get(entry.getKey());
                if (troop == null)
                    throw new IllegalStateException("No physical troop mapping for virtual strategic type " + entry.getKey());
                int remaining = entry.getValue();
                int index = 0;
                while (remaining > 0) {
                    // One canonical campaign participant represents one muster-sized
                    // soldier group (normally ten people), not ten duplicate entities.
                    int represented = Math.min(Muster.SCALE, remaining);
                    String key = encounter.id() + ":" + army.armyId() + ":" + entry.getKey() + ":" + index++;
                    String entityId = stableUuid("maqan:campaign:participant:" + key);
                    String characterId = stableUuid("maqan:campaign:character:" + key);
                    result.add(new Participant(entityId, characterId, army.armyId(), army.realm(),
                            army.sideA(), entry.getKey(), troop, represented, true,
                            attackForUnit(troop), defenseForUnit(troop), 75, 75));
                    remaining -= represented;
                    if (result.size() > MAX_CANONICAL_PARTICIPANTS)
                        throw new IllegalStateException("Campaign encounter exceeds canonical participant limit "
                                + MAX_CANONICAL_PARTICIPANTS);
                }
            }
        }
        // Keep army roster order stable before UUID tie-breaking so callers can process
        // each army as a contiguous canonical range without relying on random UUID order.
        result.sort(Comparator.comparingInt(Participant::armyId)
                .thenComparing(Participant::strategicUnitId)
                .thenComparing(Participant::entityId));
        return List.copyOf(result);
    }

    /**
     * Deterministic aggregate battle for unmaterialized participants. Each UUID receives
     * exactly one durable terminal outcome; physical participants continue fighting in-world.
     * The seeded roll makes retries/restarts idempotent and independent of iteration order.
     */
    public static Map<String, CampaignBattleSession.Outcome> simulate(
            String encounterId, Collection<Participant> participants) {
        return simulate(encounterId, participants, 0, 0);
    }

    /** physicalPowerA/B lets reserve participants resolve against already materialized forces. */
    public static Map<String, CampaignBattleSession.Outcome> simulate(
            String encounterId, Collection<Participant> participants,
            long physicalPowerA, long physicalPowerB) {
        if (encounterId == null || encounterId.isBlank() || participants == null
                || physicalPowerA < 0 || physicalPowerB < 0)
            throw new IllegalArgumentException("encounter, virtual participants and physical powers are required");
        long powerA = physicalPowerA, powerB = physicalPowerB;
        for (Participant participant : participants) {
            if (participant == null) throw new IllegalArgumentException("null virtual participant");
            if (participant.sideA()) powerA = Math.addExact(powerA, participant.power());
            else powerB = Math.addExact(powerB, participant.power());
        }
        if (powerA == 0 && powerB == 0)
            throw new IllegalStateException("campaign simulation has no physical or virtual combat strength");
        double total = (double) powerA + powerB;
        double lossA = powerA == 0 ? 1.0
                : powerB == 0 ? 0.04 : clamp(0.16 + (powerB - powerA) / total * 0.34, 0.04, 0.62);
        double lossB = powerB == 0 ? 1.0
                : powerA == 0 ? 0.04 : clamp(0.16 + (powerA - powerB) / total * 0.34, 0.04, 0.62);
        Map<String, CampaignBattleSession.Outcome> result = new TreeMap<>();
        Set<String> seen = new HashSet<>();
        for (Participant participant : participants) {
            if (!seen.add(participant.entityId()))
                throw new IllegalArgumentException("duplicate virtual participant UUID " + participant.entityId());
            long hash = stableHash(encounterId + "|" + participant.entityId());
            int roll = (int) Math.floorMod(hash, 10_000);
            double loss = participant.sideA() ? lossA : lossB;
            double wound = participant.sideA() ? 0.11 : 0.11;
            double retreat = participant.sideA() ? 0.08 : 0.08;
            double capture = participant.sideA() == (powerA < powerB) ? 0.035 : 0.012;
            double casualtyEdge = loss * 10_000.0;
            CampaignBattleSession.Outcome outcome;
            if (roll < casualtyEdge) outcome = CampaignBattleSession.Outcome.DEAD;
            else if (roll < casualtyEdge + capture * 10_000.0)
                outcome = CampaignBattleSession.Outcome.CAPTURED;
            else if (roll < casualtyEdge + (capture + wound) * 10_000.0)
                outcome = CampaignBattleSession.Outcome.WOUNDED;
            else if (roll < casualtyEdge + (capture + wound + retreat) * 10_000.0)
                outcome = CampaignBattleSession.Outcome.RETREATED;
            else outcome = CampaignBattleSession.Outcome.ALIVE;
            result.put(participant.entityId(), outcome);
        }
        return Collections.unmodifiableMap(result);
    }

    /**
     * Resolves only the deterministic slice assigned to this live combat round.
     * All canonical virtual UUIDs are assigned to exactly one of eight rounds, so
     * the virtual line fights alongside loaded entities instead of waiting for the
     * physical encounter to finish. Current physical power is sampled by the caller
     * on each round, making later slices respond to casualties and retreats.
     */
    public static Map<String, CampaignBattleSession.Outcome> simulateRound(
            String encounterId, Collection<Participant> participants,
            long physicalPowerA, long physicalPowerB, int round) {
        return simulateRound(encounterId, participants, Set.of(), physicalPowerA, physicalPowerB, round);
    }

    public static Map<String, CampaignBattleSession.Outcome> simulateRound(
            String encounterId, Collection<Participant> activeParticipants, Set<String> resolvedIds,
            long physicalPowerA, long physicalPowerB, int round) {
        if (encounterId == null || encounterId.isBlank() || activeParticipants == null
                || resolvedIds == null || physicalPowerA < 0 || physicalPowerB < 0
                || round < 1 || round > VIRTUAL_COMBAT_ROUNDS)
            throw new IllegalArgumentException("invalid virtual campaign combat round");
        long powerA = physicalPowerA, powerB = physicalPowerB;
        Set<String> seen = new HashSet<>();
        for (Participant participant : activeParticipants) {
            if (participant == null || !seen.add(participant.entityId()))
                throw new IllegalArgumentException("null or duplicate virtual participant");
            // Already-resolved living/wounded participants still fight in later rounds;
            // resolvedIds suppresses only a second terminal outcome, not their combat power.
            if (participant.sideA()) powerA = Math.addExact(powerA, participant.power());
            else powerB = Math.addExact(powerB, participant.power());
        }
        if (powerA == 0 && powerB == 0)
            throw new IllegalStateException("campaign round has no physical or virtual combat strength");
        double total = (double) powerA + powerB;
        double lossA = powerA == 0 ? 1.0
                : powerB == 0 ? 0.04 : clamp(0.16 + (powerB - powerA) / total * 0.34, 0.04, 0.62);
        double lossB = powerB == 0 ? 1.0
                : powerA == 0 ? 0.04 : clamp(0.16 + (powerA - powerB) / total * 0.34, 0.04, 0.62);
        Map<String, CampaignBattleSession.Outcome> result = new TreeMap<>();
        for (Participant participant : activeParticipants) {
            if (resolvedIds.contains(participant.entityId())) continue;
            int bucket = (int) Math.floorMod(
                    stableHash(encounterId + "|virtual-round|" + participant.entityId()),
                    VIRTUAL_COMBAT_ROUNDS);
            if (bucket != round - 1) continue;
            int roll = (int) Math.floorMod(
                    stableHash(encounterId + "|" + participant.entityId() + "|round:" + round), 10_000);
            double loss = participant.sideA() ? lossA : lossB;
            double capture = participant.sideA() == (powerA < powerB) ? 0.035 : 0.012;
            double casualtyEdge = loss * 10_000.0;
            CampaignBattleSession.Outcome outcome;
            if (roll < casualtyEdge) outcome = CampaignBattleSession.Outcome.DEAD;
            else if (roll < casualtyEdge + capture * 10_000.0)
                outcome = CampaignBattleSession.Outcome.CAPTURED;
            else if (roll < casualtyEdge + (capture + 0.11) * 10_000.0)
                outcome = CampaignBattleSession.Outcome.WOUNDED;
            else if (roll < casualtyEdge + (capture + 0.19) * 10_000.0)
                outcome = CampaignBattleSession.Outcome.RETREATED;
            else outcome = CampaignBattleSession.Outcome.ALIVE;
            result.put(participant.entityId(), outcome);
        }
        return Collections.unmodifiableMap(result);
    }

    public static String stableUuid(String key) {
        return UUID.nameUUIDFromBytes(key.getBytes(StandardCharsets.UTF_8)).toString();
    }

    private static long stableHash(String value) {
        // FNV-1a 64-bit: stable across JVMs and Java versions.
        long hash = 0xcbf29ce484222325L;
        for (byte b : value.getBytes(StandardCharsets.UTF_8)) {
            hash ^= b & 0xffL;
            hash *= 0x100000001b3L;
        }
        return hash & Long.MAX_VALUE;
    }

    /** Shared strength formula for loaded and virtual soldiers; both represent the same manpower scale. */
    public static long powerForUnit(String troopUnitId, int strategicCount, int morale, int supply) {
        return powerForStats(attackForUnit(troopUnitId), defenseForUnit(troopUnitId),
                strategicCount, morale, supply);
    }

    private static long powerForStats(int attack, int defense, int strategicCount, int morale, int supply) {
        if (strategicCount <= 0 || morale < 0 || supply < 0)
            throw new IllegalArgumentException("invalid campaign combat power inputs");
        long base = (long) (attack * 2 + defense) * strategicCount;
        return Math.max(1L, base * Math.max(10, morale) * Math.max(10, supply) / 10_000L);
    }

    public static int attackForUnit(String unit) {
        String id = unit.toLowerCase(Locale.ROOT);
        if (id.contains("knight") || id.contains("cavalry")) return 125;
        if (id.contains("archer")) return 95;
        if (id.contains("ram") || id.contains("siege")) return 80;
        return 100;
    }

    public static int defenseForUnit(String unit) {
        String id = unit.toLowerCase(Locale.ROOT);
        if (id.contains("knight") || id.contains("pikeman")) return 125;
        if (id.contains("archer")) return 80;
        return 100;
    }

    /**
     * Converts virtual campaign strength into a bounded support modifier for the
     * materialized line. Virtual troops therefore contribute during the live fight,
     * not only when the final casualty ledger is calculated.
     */
    public static double physicalSupportMultiplier(long virtualPower, long physicalPower) {
        if (virtualPower < 0 || physicalPower < 0)
            throw new IllegalArgumentException("campaign support power cannot be negative");
        if (virtualPower == 0 || physicalPower == 0) return 1.0;
        return clamp(1.0 + (double) virtualPower / physicalPower, 1.0, 1.35);
    }

    private static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }

    private static void requireUuid(String value, String field) {
        try { UUID.fromString(Objects.requireNonNull(value, field)); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("invalid " + field, invalid); }
    }
}
