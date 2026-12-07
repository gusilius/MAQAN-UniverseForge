package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;

import java.util.*;

/**
 * Deterministic physical-participant ledger for a single strategic encounter.
 *
 * Missing entities are deliberately unresolved: chunk unload, dimension unload and
 * server restart are not deaths. A result can be produced only after every deployed
 * UUID has an explicit terminal observation.
 */
public final class CampaignBattleSession {
    public enum Outcome { ALIVE, RETREATED, DEAD }

    public record ArmyState(int armyId, String realm, boolean sideA,
                            CampaignArmyProjection.Snapshot projection) {
        public ArmyState {
            if (armyId <= 0 || realm == null || realm.isBlank() || projection == null)
                throw new IllegalArgumentException("invalid campaign army state");
        }
    }

    public record Result(String encounterId,
                         Map<Integer, Map<String, Integer>> survivorsA,
                         Map<Integer, Map<String, Integer>> survivorsB,
                         Map<Integer, Map<String, Integer>> deployedA,
                         Map<Integer, Map<String, Integer>> deployedB,
                         String winnerRealm,
                         int deployedSurvivorsA, int deployedSurvivorsB,
                         int deployedLossesA, int deployedLossesB,
                         Set<String> retreatedEntityIds) {
        public Result {
            if (encounterId == null || encounterId.isBlank() || winnerRealm == null || winnerRealm.isBlank())
                throw new IllegalArgumentException("invalid campaign battle result");
            survivorsA = freeze(survivorsA);
            survivorsB = freeze(survivorsB);
            deployedA = freeze(deployedA);
            deployedB = freeze(deployedB);
            retreatedEntityIds = Collections.unmodifiableSet(new TreeSet<>(retreatedEntityIds == null ? Set.of() : retreatedEntityIds));
            if (deployedSurvivorsA < 0 || deployedSurvivorsB < 0 || deployedLossesA < 0 || deployedLossesB < 0)
                throw new IllegalArgumentException("negative campaign battle totals");
        }
        private static Map<Integer, Map<String, Integer>> freeze(Map<Integer, Map<String, Integer>> source) {
            Map<Integer, Map<String, Integer>> copy = new TreeMap<>();
            source.forEach((id, roster) -> copy.put(id, Map.copyOf(roster)));
            return Collections.unmodifiableMap(copy);
        }
    }

    private final ArmyEngine.TacticalEncounter encounter;
    private final Map<Integer, ArmyState> armies;
    private final Map<String, Integer> participantArmy;
    private final Map<String, Outcome> observations = new LinkedHashMap<>();

    public CampaignBattleSession(ArmyEngine.TacticalEncounter encounter,
                                 Collection<ArmyState> armyStates) {
        this.encounter = Objects.requireNonNull(encounter, "encounter");
        if (armyStates == null) throw new IllegalArgumentException("campaign army states are required");
        Map<Integer, ArmyState> byId = new TreeMap<>();
        Map<String, Integer> participantOwners = new HashMap<>();
        for (ArmyState state : armyStates) {
            if (state == null || byId.putIfAbsent(state.armyId(), state) != null)
                throw new IllegalArgumentException("duplicate or null campaign army state");
            Map<String, Integer> expected = state.sideA()
                    ? encounter.sideARosters().get(state.armyId())
                    : encounter.sideBRosters().get(state.armyId());
            String expectedRealm = state.sideA()
                    ? encounter.sideARealms().get(state.armyId())
                    : encounter.sideBRealms().get(state.armyId());
            if (expected == null || !Objects.equals(expectedRealm, state.realm())
                    || !expected.equals(state.projection().strategicReserve()))
                throw new IllegalArgumentException("physical projection does not match immutable campaign army snapshot");
            for (CampaignArmyProjection.Participant participant : state.projection().participants()) {
                if (participantOwners.putIfAbsent(participant.entityId(), state.armyId()) != null)
                    throw new IllegalArgumentException("physical entity belongs to more than one campaign army");
            }
        }
        Set<Integer> expectedIds = new HashSet<>(encounter.sideAArmyIds());
        expectedIds.addAll(encounter.sideBArmyIds());
        if (!byId.keySet().equals(expectedIds))
            throw new IllegalArgumentException("campaign session must contain every army in the encounter exactly once");
        this.armies = Collections.unmodifiableMap(byId);
        this.participantArmy = Collections.unmodifiableMap(participantOwners);
    }

    public String encounterId() { return encounter.id(); }
    public ArmyEngine.TacticalEncounter encounter() { return encounter; }
    public Map<String, Outcome> observations() { return Collections.unmodifiableMap(observations); }

    /**
     * Records a terminal state for a physical UUID. Replayed identical observations are
     * idempotent; contradictory states are rejected. An unloaded/missing UUID is not passed here.
     */
    public synchronized boolean observe(String entityId, Outcome outcome) {
        if (entityId == null || !participantArmy.containsKey(entityId) || outcome == null)
            throw new IllegalArgumentException("unknown campaign battle participant or outcome");
        Outcome previous = observations.putIfAbsent(entityId, outcome);
        if (previous != null && previous != outcome)
            throw new IllegalStateException("campaign participant terminal state changed: " + entityId);
        return previous == null;
    }

    /** Records a battlefield-boundary retreat as a surviving terminal outcome, never as a casualty. */
    public synchronized boolean observeRetreat(String entityId) {
        return observe(entityId, Outcome.RETREATED);
    }

    public synchronized boolean readyToResolve() {
        return observations.size() == participantArmy.size();
    }

    public synchronized Result resolve(String winnerRealm) {
        if (!readyToResolve())
            throw new IllegalStateException("campaign battle still has unloaded or unresolved physical participants");
        if (winnerRealm == null || winnerRealm.isBlank())
            throw new IllegalArgumentException("winner realm is required");

        Map<Integer, Map<String, Integer>> survivorsA = new TreeMap<>(), survivorsB = new TreeMap<>();
        boolean winnerHasSurvivors = false;
        Map<Integer, Map<String, Integer>> deployedA = new TreeMap<>(), deployedB = new TreeMap<>();
        int liveA = 0, liveB = 0, deadA = 0, deadB = 0;
        Set<String> retreated = new TreeSet<>();
        for (ArmyState state : armies.values()) {
            List<String> survivingIds = state.projection().participants().stream()
                    .map(CampaignArmyProjection.Participant::entityId)
                     .filter(id -> observations.get(id) == Outcome.ALIVE
                            || observations.get(id) == Outcome.RETREATED).toList();
            Map<String, Integer> roster = CampaignArmyProjection.survivors(state.projection(), survivingIds);
            (state.sideA() ? survivorsA : survivorsB).put(state.armyId(), roster);
            (state.sideA() ? deployedA : deployedB).put(state.armyId(),
                    state.projection().deployedByStrategicType());
            for (String id : survivingIds)
                if (observations.get(id) == Outcome.RETREATED) retreated.add(id);
            int survivors = survivingIds.size();
            if (survivors > 0 && state.realm().equals(winnerRealm)) winnerHasSurvivors = true;
            int losses = state.projection().participants().size() - survivors;
            if (state.sideA()) { liveA += survivors; deadA += losses; }
            else { liveB += survivors; deadB += losses; }
        }
        if (!winnerHasSurvivors)
            throw new IllegalArgumentException("winner realm has no surviving physical participants");
        return new Result(encounter.id(), survivorsA, survivorsB, deployedA, deployedB,
                winnerRealm, liveA, liveB, deadA, deadB, retreated);
    }
}
