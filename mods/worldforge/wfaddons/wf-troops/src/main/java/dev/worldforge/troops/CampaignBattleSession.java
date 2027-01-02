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
    public enum Outcome { ALIVE, WOUNDED, RETREATED, CAPTURED, DEAD }

    public record ArmyState(int armyId, String realm, boolean sideA,
                            CampaignArmyProjection.Snapshot projection) {
        public ArmyState {
            if (armyId <= 0 || realm == null || realm.isBlank() || projection == null)
                throw new IllegalArgumentException("invalid campaign army state");
        }
    }

    /** A fort defender joins the physical fight but never becomes campaign army manpower. */
    public record FortParticipant(String entityId, int fortId, String realm, String troopUnitId,
                                   boolean sideA, String dimension, double x, double z) {
        public FortParticipant {
            if (entityId == null || entityId.isBlank() || fortId <= 0 || realm == null || realm.isBlank()
                    || troopUnitId == null || troopUnitId.isBlank() || dimension == null || dimension.isBlank()
                    || !Double.isFinite(x) || !Double.isFinite(z))
                throw new IllegalArgumentException("invalid fort battle participant");
        }
        public FortParticipant(String entityId, int fortId, String realm, String troopUnitId) {
            this(entityId, fortId, realm, troopUnitId, false, "minecraft:overworld", 0, 0);
        }
    }

    /** A canonical fort defender whose body is unloaded; it is never counted as field-army manpower. */
    public record FortVirtualParticipant(String entityId, String characterId, int fortId,
                                         String realm, String troopUnitId, boolean sideA,
                                         String dimension, double x, double z, int morale, int supply) {
        public FortVirtualParticipant {
            if (entityId == null || entityId.isBlank() || fortId <= 0 || realm == null || realm.isBlank()
                    || troopUnitId == null || !troopUnitId.matches("[a-z0-9_.:-]{1,64}")
                    || dimension == null || dimension.isBlank() || !Double.isFinite(x) || !Double.isFinite(z)
                    || morale < 0 || morale > 100 || supply < 0 || supply > 100)
                throw new IllegalArgumentException("invalid virtual fort participant");
            characterId = characterId == null ? "" : characterId;
        }

        /** Combat-only adapter. Its synthetic Character key is never persisted as a real Character. */
        public CampaignVirtualBattle.Participant combatParticipant(int armyId) {
            String combatCharacter = characterId.isBlank()
                    ? CampaignVirtualBattle.stableUuid("maqan:fort-combat-character:" + entityId) : characterId;
            return new CampaignVirtualBattle.Participant(entityId, combatCharacter, armyId, realm, sideA,
                    "fort_guard", troopUnitId, Muster.SCALE, false,
                    CampaignVirtualBattle.attackForUnit(troopUnitId),
                    CampaignVirtualBattle.defenseForUnit(troopUnitId), morale, supply);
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
                         Set<String> retreatedEntityIds,
                         Set<String> woundedEntityIds, Set<String> capturedEntityIds) {
        public Result {
            if (encounterId == null || encounterId.isBlank() || winnerRealm == null || winnerRealm.isBlank())
                throw new IllegalArgumentException("invalid campaign battle result");
            survivorsA = freeze(survivorsA);
            survivorsB = freeze(survivorsB);
            deployedA = freeze(deployedA);
            deployedB = freeze(deployedB);
            retreatedEntityIds = Collections.unmodifiableSet(new TreeSet<>(retreatedEntityIds == null ? Set.of() : retreatedEntityIds));
            woundedEntityIds = Collections.unmodifiableSet(new TreeSet<>(woundedEntityIds == null ? Set.of() : woundedEntityIds));
            capturedEntityIds = Collections.unmodifiableSet(new TreeSet<>(capturedEntityIds == null ? Set.of() : capturedEntityIds));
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
    private final Map<String, CampaignArmyProjection.Participant> physicalParticipantsById;
    private final Map<String, FortParticipant> fortParticipants;
    private final Map<String, FortVirtualParticipant> virtualFortParticipants = new TreeMap<>();
    private final Map<String, CampaignVirtualBattle.Participant> virtualParticipants = new TreeMap<>();
    private final Map<String, Outcome> observations = new LinkedHashMap<>();
    /** Immutable placement journal, persisted before the first entity is moved. */
    private String deploymentDimension = "";
    private Map<String, CampaignBattleField.Position> deploymentPositions = Map.of();
    /** Last persisted position of each materialized participant, updated while its entity is loaded. */
    private final Map<String, CampaignBattleField.Position> lastKnownPositions = new TreeMap<>();
    private boolean deploymentApplied;
    /** Number of deterministic physical UUID slots durably processed during staged deployment. */
    private int deploymentWaveCursor;
    /** Last durably applied virtual combat round; 0 means not started. */
    private int virtualCombatRound;

    public CampaignBattleSession(ArmyEngine.TacticalEncounter encounter,
                                 Collection<ArmyState> armyStates) {
        this(encounter, armyStates, List.of());
    }

    public CampaignBattleSession(ArmyEngine.TacticalEncounter encounter,
                                 Collection<ArmyState> armyStates,
                                 Collection<FortParticipant> fortParticipants) {
        this.encounter = Objects.requireNonNull(encounter, "encounter");
        if (armyStates == null) throw new IllegalArgumentException("campaign army states are required");
        Map<Integer, ArmyState> byId = new TreeMap<>();
        Map<String, Integer> participantOwners = new HashMap<>();
        Map<String, CampaignArmyProjection.Participant> physicalById = new HashMap<>();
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
                if (participantOwners.putIfAbsent(participant.entityId(), state.armyId()) != null
                        || physicalById.putIfAbsent(participant.entityId(), participant) != null)
                    throw new IllegalArgumentException("physical entity belongs to more than one campaign army");
            }
        }
        Set<Integer> expectedIds = new HashSet<>(encounter.sideAArmyIds());
        expectedIds.addAll(encounter.sideBArmyIds());
        if (!byId.keySet().equals(expectedIds))
            throw new IllegalArgumentException("campaign session must contain every army in the encounter exactly once");
        Map<String, FortParticipant> forts = new TreeMap<>();
        if (fortParticipants == null) throw new IllegalArgumentException("fort participants are required");
        for (FortParticipant participant : fortParticipants) {
            if (participant == null || participantOwners.containsKey(participant.entityId())
                    || forts.putIfAbsent(participant.entityId(), participant) != null)
                throw new IllegalArgumentException("duplicate or null physical campaign/fort participant");
        }
        this.armies = Collections.unmodifiableMap(byId);
        this.participantArmy = participantOwners;
        this.physicalParticipantsById = Collections.unmodifiableMap(physicalById);
        this.fortParticipants = Collections.unmodifiableMap(forts);
    }

    public String encounterId() { return encounter.id(); }
    public ArmyEngine.TacticalEncounter encounter() { return encounter; }
    public Collection<ArmyState> armies() { return armies.values(); }
    public Collection<FortParticipant> fortParticipants() { return fortParticipants.values(); }
    public synchronized Collection<CampaignVirtualBattle.Participant> virtualParticipants() { return List.copyOf(virtualParticipants.values()); }
    public synchronized Collection<FortVirtualParticipant> virtualFortParticipants() { return List.copyOf(virtualFortParticipants.values()); }
    public synchronized Map<String, Outcome> observations() { return Collections.unmodifiableMap(observations); }

    public synchronized void registerVirtualParticipants(Collection<CampaignVirtualBattle.Participant> participants) {
        if (participants == null || !virtualParticipants.isEmpty() || !observations.isEmpty())
            throw new IllegalStateException("virtual roster must be registered once before observations");
        Map<String, CampaignVirtualBattle.Participant> additions = new TreeMap<>();
        for (CampaignVirtualBattle.Participant p : participants) {
            boolean samePreviouslyDeployedIdentity = p != null && !p.reserveBacked()
                    && participantArmy.containsKey(p.entityId())
                    && physicalParticipant(p.entityId()) != null
                    && participantArmy.get(p.entityId()) == p.armyId();
            if (p == null || !armies.containsKey(p.armyId())
                    || participantArmy.containsKey(p.entityId()) && !samePreviouslyDeployedIdentity
                    || fortParticipants.containsKey(p.entityId()) || additions.putIfAbsent(p.entityId(), p) != null)
                throw new IllegalArgumentException("unknown army or duplicate virtual UUID");
            ArmyState owner = armies.get(p.armyId());
            if (owner.sideA() != p.sideA() || !owner.realm().equals(p.realm()))
                throw new IllegalArgumentException("virtual participant ownership mismatch");
        }
        if (additions.size() > CampaignVirtualBattle.MAX_CANONICAL_PARTICIPANTS)
            throw new IllegalArgumentException("virtual participant limit exceeded");
        for (ArmyState army : armies.values()) {
            Map<String,Integer> represented = new TreeMap<>();
            additions.values().stream().filter(p -> p.armyId() == army.armyId())
                    .forEach(p -> represented.merge(p.strategicUnitId(), p.strategicCount(), Math::addExact));
            Map<String,Integer> reserveRepresented = new TreeMap<>();
            additions.values().stream().filter(p -> p.armyId() == army.armyId() && p.reserveBacked())
                    .forEach(p -> reserveRepresented.merge(p.strategicUnitId(), p.strategicCount(), Math::addExact));
            boolean hasReserveBackedParticipants = additions.values().stream()
                    .anyMatch(p -> p.armyId() == army.armyId() && p.reserveBacked());
            // An empty/physical-only virtual roster leaves strategic reserve untouched.
            // Exact coverage is required only when this session virtualizes reserve manpower.
            if (hasReserveBackedParticipants && !reserveRepresented.equals(army.projection().strategicReserve()))
                throw new IllegalArgumentException("reserve-backed virtual roster does not exactly represent reserve for army " + army.armyId());
        }
        for (CampaignVirtualBattle.Participant participant : additions.values())
            if (!participant.reserveBacked()) participantArmy.remove(participant.entityId());
        virtualParticipants.putAll(additions);
    }

    public synchronized void registerVirtualFortParticipants(Collection<FortVirtualParticipant> participants) {
        if (participants == null || !virtualFortParticipants.isEmpty() || !observations.isEmpty())
            throw new IllegalStateException("virtual fort roster must be registered once before observations");
        Map<String, FortVirtualParticipant> additions = new TreeMap<>();
        for (FortVirtualParticipant participant : participants) {
            boolean sideA = participant != null && encounter.sideARealms().containsValue(participant.realm());
            boolean sideB = participant != null && encounter.sideBRealms().containsValue(participant.realm());
            if (participant == null || sideA == sideB || participant.sideA() != sideA
                    || participantArmy.containsKey(participant.entityId())
                    || fortParticipants.containsKey(participant.entityId())
                    || virtualParticipants.containsKey(participant.entityId())
                    || additions.putIfAbsent(participant.entityId(), participant) != null)
                throw new IllegalArgumentException("duplicate virtual fort UUID or invalid realm ownership");
        }
        if (virtualFortParticipants.size() + additions.size() > CampaignVirtualBattle.MAX_CANONICAL_PARTICIPANTS)
            throw new IllegalArgumentException("campaign virtual fort participant limit exceeded");
        virtualFortParticipants.putAll(additions);
    }

    public synchronized List<CampaignVirtualBattle.Participant> virtualFortCombatParticipants() {
        List<CampaignVirtualBattle.Participant> result = new ArrayList<>();
        for (FortVirtualParticipant participant : virtualFortParticipants.values()) {
            int armyId = armies.values().stream()
                    .filter(army -> army.sideA() == participant.sideA())
                    .mapToInt(ArmyState::armyId).findFirst()
                    .orElseThrow(() -> new IllegalStateException("virtual fort has no campaign army on its side"));
            result.add(participant.combatParticipant(armyId));
        }
        return List.copyOf(result);
    }

    private CampaignArmyProjection.Participant physicalParticipant(String entityId) {
        return physicalParticipantsById.get(entityId);
    }

    /** Converts a previously deployed UUID to virtual execution while its Minecraft chunk is unloaded. */
    /** Re-materializes the same UUID if its chunk returns before a virtual outcome is committed. */
    public synchronized boolean materializeVirtualizedParticipant(String entityId) {
        CampaignVirtualBattle.Participant participant = virtualParticipants.get(entityId);
        if (participant == null || participant.reserveBacked() || observations.containsKey(entityId)) return false;
        CampaignArmyProjection.Participant physical = physicalParticipantsById.get(entityId);
        if (physical == null) throw new IllegalStateException("virtualized physical UUID has no original projection");
        ArmyState owner = armies.get(participant.armyId());
        if (owner == null || !owner.projection().participants().contains(physical))
            throw new IllegalStateException("virtualized physical UUID has no army owner");
        virtualParticipants.remove(entityId);
        participantArmy.put(entityId, participant.armyId());
        return true;
    }

    public synchronized boolean virtualizeUnloadedPhysicalParticipant(String entityId, String characterId,
                                                                       String troopUnitId, int morale, int supply) {
        if (entityId == null || characterId == null || characterId.isBlank()
                || troopUnitId == null || troopUnitId.isBlank())
            throw new IllegalArgumentException("unloaded physical participant identity is incomplete");
        Integer armyId = participantArmy.get(entityId);
        if (armyId == null || observations.containsKey(entityId) || virtualParticipants.containsKey(entityId))
            return false;
        CampaignArmyProjection.Participant physical = physicalParticipant(entityId);
        if (physical == null) throw new IllegalStateException("physical participant projection is missing");
        ArmyState army = armies.get(armyId);
        CampaignVirtualBattle.Participant virtual = new CampaignVirtualBattle.Participant(
                entityId, characterId, armyId, army.realm(), army.sideA(),
                physical.strategicUnitId(), troopUnitId, Muster.SCALE, false,
                CampaignVirtualBattle.attackForUnit(troopUnitId),
                CampaignVirtualBattle.defenseForUnit(troopUnitId),
                Math.max(0, Math.min(100, morale)), Math.max(0, Math.min(100, supply)));
        if (virtualParticipants.size() >= CampaignVirtualBattle.MAX_CANONICAL_PARTICIPANTS)
            throw new IllegalStateException("campaign virtual participant limit exceeded");
        participantArmy.remove(entityId);
        virtualParticipants.put(entityId, virtual);
        return true;
    }

    /** Applies one sequential, idempotently persisted slice of the virtual battle. */
    public synchronized void applyVirtualRoundOutcomes(int round, Map<String, Outcome> outcomes) {
        if (round != virtualCombatRound + 1 || round < 1
                || round > CampaignVirtualBattle.VIRTUAL_COMBAT_ROUNDS || outcomes == null)
            throw new IllegalArgumentException("virtual combat round is out of sequence");
        for (Map.Entry<String, Outcome> entry : outcomes.entrySet()) {
            if (!virtualParticipants.containsKey(entry.getKey()) && !virtualFortParticipants.containsKey(entry.getKey())
                    || entry.getValue() == null || observations.containsKey(entry.getKey()))
                throw new IllegalArgumentException("virtual round contains an unknown or already resolved UUID");
        }
        outcomes.forEach(this::observe);
        virtualCombatRound = round;
    }

    /** Legacy all-at-once result application is retained for old save/test callers. */
    public synchronized void applyVirtualOutcomes(Map<String, Outcome> outcomes) {
        if (outcomes == null || !outcomes.keySet().equals(virtualParticipants.keySet()))
            throw new IllegalArgumentException("virtual outcomes must cover the complete virtual roster");
        outcomes.forEach(this::observe);
        virtualCombatRound = CampaignVirtualBattle.VIRTUAL_COMBAT_ROUNDS;
    }

    public synchronized int virtualCombatRound() { return virtualCombatRound; }
    public synchronized String deploymentDimension() { return deploymentDimension; }
    public synchronized Map<String, CampaignBattleField.Position> deploymentPositions() { return deploymentPositions; }
    public synchronized Map<String, CampaignBattleField.Position> lastKnownPositions() {
        return Collections.unmodifiableMap(new TreeMap<>(lastKnownPositions));
    }
    public synchronized CampaignBattleField.Position lastKnownPosition(String entityId) {
        return lastKnownPositions.getOrDefault(entityId, deploymentPositions.get(entityId));
    }
    public synchronized void recordParticipantPosition(String entityId, double x, double z) {
        if (!physicalParticipantsById.containsKey(entityId) || !Double.isFinite(x) || !Double.isFinite(z))
            throw new IllegalArgumentException("invalid physical participant position update");
        lastKnownPositions.put(entityId, new CampaignBattleField.Position(x, z));
    }
    public synchronized boolean deploymentApplied() { return deploymentApplied; }
    public synchronized int deploymentWaveCursor() { return deploymentWaveCursor; }
    public synchronized int deploymentParticipantCount() {
        // The wave roster is immutable: unloading/virtualizing a physical participant
        // must not shrink the cursor range or make a partially applied deployment complete.
        return physicalParticipantsById.size() + fortParticipants.size();
    }
    public synchronized void advanceDeploymentWaveCursor(int expectedCursor, int nextCursor) {
        if (deploymentApplied || expectedCursor != deploymentWaveCursor
                || nextCursor < expectedCursor || nextCursor > deploymentParticipantCount())
            throw new IllegalStateException("invalid campaign deployment wave cursor transition");
        deploymentWaveCursor = nextCursor;
    }

    public synchronized void setDeploymentPlan(String dimension, Map<String, CampaignBattleField.Position> positions) {
        if (deploymentApplied) throw new IllegalStateException("campaign deployment is already applied");
        if (dimension == null || dimension.isBlank() || positions == null)
            throw new IllegalArgumentException("campaign deployment dimension and positions are required");
        // Deployment positions belong only to bodies that were physically deployed.
        // Reserve-backed virtual identities never occupy Minecraft coordinates; a body
        // virtualized after unloading retains its original position in the immutable projection.
        Set<String> expected = new HashSet<>();
        for (ArmyState army : armies.values())
            army.projection().participants().forEach(participant -> expected.add(participant.entityId()));
        expected.addAll(fortParticipants.keySet());
        if (!positions.keySet().equals(expected))
            throw new IllegalArgumentException("deployment plan must position every physical participant exactly once");
        Map<String, CampaignBattleField.Position> copy = new TreeMap<>();
        positions.forEach((id, position) -> {
            if (id == null || id.isBlank() || position == null) throw new IllegalArgumentException("invalid deployment position");
            copy.put(id, position);
        });
        if (!deploymentDimension.isBlank() && (!deploymentDimension.equals(dimension) || !deploymentPositions.equals(copy)))
            throw new IllegalStateException("campaign deployment plan is immutable");
        deploymentDimension = dimension;
        deploymentPositions = Collections.unmodifiableMap(copy);
    }

    public synchronized void markDeploymentApplied() {
        if (deploymentDimension.isBlank() || deploymentPositions.isEmpty()
                && participantArmy.isEmpty() && fortParticipants.isEmpty() && virtualParticipants.isEmpty()
                || deploymentWaveCursor != deploymentParticipantCount())
            throw new IllegalStateException("campaign deployment waves are not fully persisted");
        deploymentApplied = true;
    }

    private synchronized void markLegacyDeploymentApplied() { deploymentApplied = true; }

    /**
     * Records a terminal state for a physical UUID. Replayed identical observations are
     * idempotent; contradictory states are rejected. An unloaded/missing UUID is not passed here.
     */
    public synchronized boolean observe(String entityId, Outcome outcome) {
        if (entityId == null || !participantArmy.containsKey(entityId) && !fortParticipants.containsKey(entityId)
                && !virtualParticipants.containsKey(entityId) && !virtualFortParticipants.containsKey(entityId) || outcome == null)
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

    /** A wounded soldier remains alive and returns to the original strategic roster. */
    public synchronized boolean observeWounded(String entityId) {
        return observe(entityId, Outcome.WOUNDED);
    }

    /**
     * Captivity is finalized after battlefield observations: a living or wounded loser may
     * be captured during post-battle control resolution. Death and retreat are immutable.
     */
    public synchronized boolean observeCaptured(String entityId) {
        if (!participantArmy.containsKey(entityId) && !fortParticipants.containsKey(entityId)
                && !virtualParticipants.containsKey(entityId) && !virtualFortParticipants.containsKey(entityId))
            throw new IllegalArgumentException("unknown campaign battle participant: " + entityId);
        Outcome previous = observations.get(entityId);
        if (previous == Outcome.CAPTURED) return false;
        if (previous != Outcome.ALIVE && previous != Outcome.WOUNDED)
            throw new IllegalStateException("only a living, non-retreated participant can be captured: " + entityId);
        observations.put(entityId, Outcome.CAPTURED);
        return true;
    }

    public synchronized boolean readyToResolve() {
        return observations.size() == participantArmy.size() + fortParticipants.size()
                + virtualParticipants.size() + virtualFortParticipants.size();
    }

    /**
     * A defeated fort garrison cannot retreat as a field army. Living defenders still
     * present when the opposing realm wins the fort encounter are taken captive;
     * their injury state is retained by the captive ledger. Field-army survivors are
     * deliberately untouched and remain eligible to retreat.
     */
    public synchronized int captureDefeatedFortDefenders(String winnerRealm) {
        if (winnerRealm == null || winnerRealm.isBlank())
            throw new IllegalArgumentException("campaign winner realm is required");
        if (!readyToResolve())
            throw new IllegalStateException("all physical participants must be observed before fort surrender resolution");
        int captured = 0;
        for (FortParticipant participant : fortParticipants.values()) {
            if (winnerRealm.equals(participant.realm())) continue;
            Outcome outcome = observations.get(participant.entityId());
            if (outcome == Outcome.ALIVE || outcome == Outcome.WOUNDED) {
                observations.put(participant.entityId(), Outcome.CAPTURED);
                captured++;
            }
        }
        for (FortVirtualParticipant participant : virtualFortParticipants.values()) {
            if (winnerRealm.equals(participant.realm())) continue;
            Outcome outcome = observations.get(participant.entityId());
            if (outcome == Outcome.ALIVE || outcome == Outcome.WOUNDED) {
                observations.put(participant.entityId(), Outcome.CAPTURED);
                captured++;
            }
        }
        return captured;
    }


    /** Durable snapshot of physical ownership and terminal observations for restart recovery. */
    public synchronized String toJson() {
        List<Object> armyRows = new ArrayList<>();
        for (ArmyState state : armies.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("armyId", state.armyId());
            row.put("realm", state.realm());
            row.put("sideA", state.sideA());
            row.put("reserve", state.projection().strategicReserve());
            row.put("deployed", state.projection().deployedByStrategicType());
            row.put("combined", state.projection().combinedRoster());
            List<Object> participants = new ArrayList<>();
            for (CampaignArmyProjection.Participant participant : state.projection().participants()) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("entity", participant.entityId());
                p.put("unit", participant.troopUnitId());
                p.put("strategicUnit", participant.strategicUnitId());
                p.put("character", participant.characterId());
                participants.add(p);
            }
            row.put("participants", participants);
            armyRows.add(row);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "wf-campaign-battle-session/1");
        root.put("encounter", encounter.id());
        root.put("armies", armyRows);
        List<Object> fortRows = new ArrayList<>();
        for (FortParticipant participant : fortParticipants.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", participant.entityId());
            row.put("fortId", participant.fortId());
            row.put("realm", participant.realm());
            row.put("unit", participant.troopUnitId());
            row.put("sideA", participant.sideA());
            row.put("dimension", participant.dimension());
            row.put("x", participant.x());
            row.put("z", participant.z());
            fortRows.add(row);
        }
        root.put("fortParticipants", fortRows);
        List<Object> virtualFortRows = new ArrayList<>();
        for (FortVirtualParticipant participant : virtualFortParticipants.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", participant.entityId()); row.put("character", participant.characterId());
            row.put("fortId", participant.fortId()); row.put("realm", participant.realm());
            row.put("unit", participant.troopUnitId()); row.put("sideA", participant.sideA());
            row.put("dimension", participant.dimension()); row.put("x", participant.x()); row.put("z", participant.z());
            row.put("morale", participant.morale()); row.put("supply", participant.supply());
            virtualFortRows.add(row);
        }
        root.put("virtualFortParticipants", virtualFortRows);
        List<Object> virtualRows = new ArrayList<>();
        for (CampaignVirtualBattle.Participant p : virtualParticipants.values()) {
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("entity",p.entityId()); row.put("character",p.characterId()); row.put("armyId",p.armyId());
            row.put("realm",p.realm()); row.put("sideA",p.sideA()); row.put("strategicUnit",p.strategicUnitId());
            row.put("troopUnit",p.troopUnitId()); row.put("strategicCount",p.strategicCount());
            row.put("reserveBacked",p.reserveBacked()); row.put("attack",p.attack()); row.put("defense",p.defense()); row.put("morale",p.morale()); row.put("supply",p.supply());
            virtualRows.add(row);
        }
        root.put("virtualParticipants",virtualRows);
        Map<String, String> outcomes = new TreeMap<>();
        observations.forEach((id, outcome) -> outcomes.put(id, outcome.name()));
        root.put("observations", outcomes);
        root.put("virtualCombatRound", virtualCombatRound);
        root.put("deploymentDimension", deploymentDimension);
        Map<String, Object> positions = new TreeMap<>();
        deploymentPositions.forEach((id, point) -> positions.put(id, Map.of("x", point.x(), "z", point.z())));
        root.put("deploymentPositions", positions);
        Map<String, Object> lastKnown = new TreeMap<>();
        lastKnownPositions.forEach((id, point) -> lastKnown.put(id, Map.of("x", point.x(), "z", point.z())));
        root.put("lastKnownPositions", lastKnown);
        root.put("deploymentWaveCursor", deploymentWaveCursor);
        root.put("deploymentApplied", deploymentApplied);
        return dev.worldforge.mod.Json.write(root);
    }

    /** Restores ownership only against the exact immutable encounter; world entities are revalidated separately. */
    public static CampaignBattleSession fromJson(ArmyEngine.TacticalEncounter encounter, String json) {
        Object parsed = dev.worldforge.mod.Json.parse(Objects.requireNonNull(json, "json"));
        if (!(parsed instanceof Map<?, ?> root)
                || !"wf-campaign-battle-session/1".equals(root.get("format"))
                || !Objects.equals(encounter == null ? null : encounter.id(), root.get("encounter"))
                || !(root.get("armies") instanceof List<?> rows))
            throw new IllegalArgumentException("invalid or mismatched campaign battle session snapshot");
        List<ArmyState> states = new ArrayList<>();
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row))
                throw new IllegalArgumentException("invalid campaign battle army row");
            int armyId = integer(row.get("armyId"), "army ID");
            String realm = string(row.get("realm"), "realm");
            if (!(row.get("sideA") instanceof Boolean sideA))
                throw new IllegalArgumentException("invalid campaign battle side");
            Map<String, Integer> reserve = counts(row.get("reserve"));
            Map<String, Integer> deployed = counts(row.get("deployed"));
            Map<String, Integer> combined = counts(row.get("combined"));
            if (!(row.get("participants") instanceof List<?> participants))
                throw new IllegalArgumentException("campaign battle participants are missing");
            List<CampaignArmyProjection.Participant> physical = new ArrayList<>();
            for (Object item : participants) {
                if (!(item instanceof Map<?, ?> p))
                    throw new IllegalArgumentException("invalid campaign physical participant");
                physical.add(new CampaignArmyProjection.Participant(
                        string(p.get("entity"), "entity UUID"),
                        string(p.get("unit"), "unit ID"),
                        string(p.get("strategicUnit"), "strategic unit ID"),
                        string(p.get("character"), "Character UUID")));
            }
            CampaignArmyProjection.Snapshot projection =
                    new CampaignArmyProjection.Snapshot(reserve, deployed, combined, physical);
            states.add(new ArmyState(armyId, realm, sideA, projection));
        }
        List<FortParticipant> fortParticipants = new ArrayList<>();
        if (root.get("fortParticipants") instanceof List<?> fortRows)
            for (Object value : fortRows) {
                if (!(value instanceof Map<?, ?> row))
                    throw new IllegalArgumentException("invalid campaign fort participant row");
                fortParticipants.add(new FortParticipant(
                        string(row.get("entity"), "fort participant UUID"),
                        integer(row.get("fortId"), "fort ID"),
                        string(row.get("realm"), "fort realm"),
                        string(row.get("unit"), "fort troop unit"),
                        Boolean.TRUE.equals(row.get("sideA")),
                        row.get("dimension") instanceof String dimensionValue ? dimensionValue : "minecraft:overworld",
                        row.get("x") instanceof Number x ? x.doubleValue() : 0,
                        row.get("z") instanceof Number z ? z.doubleValue() : 0));
            }
        CampaignBattleSession session = new CampaignBattleSession(encounter, states, fortParticipants);
        if (root.get("virtualFortParticipants") instanceof List<?> virtualFortRows) {
            List<FortVirtualParticipant> restoredForts = new ArrayList<>();
            for (Object value : virtualFortRows) {
                if (!(value instanceof Map<?, ?> row))
                    throw new IllegalArgumentException("invalid virtual fort participant row");
                restoredForts.add(new FortVirtualParticipant(
                        string(row.get("entity"), "virtual fort UUID"),
                        row.get("character") instanceof String character ? character : "",
                        integer(row.get("fortId"), "virtual fort ID"),
                        string(row.get("realm"), "virtual fort realm"),
                        string(row.get("unit"), "virtual fort troop unit"),
                        Boolean.TRUE.equals(row.get("sideA")),
                        string(row.get("dimension"), "virtual fort dimension"),
                        row.get("x") instanceof Number x ? x.doubleValue() : 0,
                        row.get("z") instanceof Number z ? z.doubleValue() : 0,
                        integer(row.get("morale"), "virtual fort morale"),
                        integer(row.get("supply"), "virtual fort supply")));
            }
            session.registerVirtualFortParticipants(restoredForts);
        }
        if (root.get("virtualParticipants") instanceof List<?> virtualRows) {
            List<CampaignVirtualBattle.Participant> restored = new ArrayList<>();
            for (Object value : virtualRows) {
                if (!(value instanceof Map<?, ?> row)) throw new IllegalArgumentException("invalid virtual participant row");
                restored.add(new CampaignVirtualBattle.Participant(
                        string(row.get("entity"),"virtual UUID"), string(row.get("character"),"virtual Character UUID"),
                        integer(row.get("armyId"),"virtual army"), string(row.get("realm"),"virtual realm"),
                        Boolean.TRUE.equals(row.get("sideA")), string(row.get("strategicUnit"),"strategic unit"),
                        string(row.get("troopUnit"),"troop unit"), integer(row.get("strategicCount"),"strategic count"),
                        Boolean.TRUE.equals(row.get("reserveBacked")),
                        integer(row.get("attack"),"attack"), integer(row.get("defense"),"defense"),
                        integer(row.get("morale"),"morale"), integer(row.get("supply"),"supply")));
            }
            session.registerVirtualParticipants(restored);
        }
        if (root.get("virtualCombatRound") instanceof Number roundValue) {
            int round = integer(roundValue, "virtual combat round");
            if (round < 0 || round > CampaignVirtualBattle.VIRTUAL_COMBAT_ROUNDS)
                throw new IllegalArgumentException("invalid virtual combat round");
            session.virtualCombatRound = round;
        }
        if (!(root.get("observations") instanceof Map<?, ?> outcomes))
            throw new IllegalArgumentException("campaign battle observations are missing");
        for (Map.Entry<?, ?> entry : outcomes.entrySet()) {
            String id = string(entry.getKey(), "observation entity UUID");
            Outcome outcome;
            try { outcome = Outcome.valueOf(string(entry.getValue(), "participant outcome")); }
            catch (RuntimeException error) { throw new IllegalArgumentException("invalid campaign participant outcome", error); }
            session.observe(id, outcome);
        }
        if (root.get("deploymentPositions") instanceof Map<?, ?> savedPositions) {
            String dimension = root.get("deploymentDimension") instanceof String value ? value : "";
            if (savedPositions.isEmpty() && dimension.isEmpty()) {
                if (Boolean.TRUE.equals(root.get("deploymentApplied")))
                    throw new IllegalArgumentException("invalid empty campaign deployment journal");
            } else {
                if (dimension.isBlank()) throw new IllegalArgumentException("missing deployment dimension");
                Map<String, CampaignBattleField.Position> positions = new TreeMap<>();
                for (Map.Entry<?, ?> entry : savedPositions.entrySet()) {
                    if (!(entry.getValue() instanceof Map<?, ?> point)
                            || !(point.get("x") instanceof Number x) || !(point.get("z") instanceof Number z))
                        throw new IllegalArgumentException("invalid saved campaign deployment position");
                    positions.put(string(entry.getKey(), "deployment entity UUID"),
                            new CampaignBattleField.Position(x.doubleValue(), z.doubleValue()));
                }
                session.setDeploymentPlan(dimension, positions);
                if (root.get("deploymentWaveCursor") instanceof Number cursor) {
                    double value = cursor.doubleValue();
                    if (!Double.isFinite(value) || value != Math.rint(value)
                            || value < 0 || value > Integer.MAX_VALUE)
                        throw new IllegalArgumentException("invalid deployment wave cursor");
                    session.advanceDeploymentWaveCursor(0, (int) value);
                } else if (Boolean.TRUE.equals(root.get("deploymentApplied"))) {
                    // Backward compatibility: older snapshots only recorded a single
                    // deploymentApplied bit, so their completed roster is already applied.
                    session.advanceDeploymentWaveCursor(0, session.deploymentParticipantCount());
                }
                if (Boolean.TRUE.equals(root.get("deploymentApplied"))) session.markDeploymentApplied();
            }
        } else {
            session.markLegacyDeploymentApplied();
        }
        if (root.get("lastKnownPositions") instanceof Map<?, ?> savedLastKnown)
            for (Map.Entry<?, ?> entry : savedLastKnown.entrySet()) {
                if (!(entry.getValue() instanceof Map<?, ?> point)
                        || !(point.get("x") instanceof Number x) || !(point.get("z") instanceof Number z))
                    throw new IllegalArgumentException("invalid last-known campaign participant position");
                session.recordParticipantPosition(string(entry.getKey(), "last-known participant UUID"),
                        x.doubleValue(), z.doubleValue());
            }
        return session;
    }

    private static Map<String, Integer> counts(Object value) {
        if (!(value instanceof Map<?, ?> source))
            throw new IllegalArgumentException("invalid campaign roster counts");
        Map<String, Integer> result = new TreeMap<>();
        for (Map.Entry<?, ?> entry : source.entrySet()) {
            String key = string(entry.getKey(), "roster type");
            int count = integer(entry.getValue(), "roster count");
            if (count < 0 || result.putIfAbsent(key, count) != null)
                throw new IllegalArgumentException("invalid or duplicate campaign roster count");
        }
        return result;
    }

    private static int integer(Object value, String field) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())
                || number.doubleValue() != Math.rint(number.doubleValue())
                || number.doubleValue() < Integer.MIN_VALUE || number.doubleValue() > Integer.MAX_VALUE)
            throw new IllegalArgumentException("invalid " + field);
        return number.intValue();
    }

    private static String string(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank())
            throw new IllegalArgumentException("invalid " + field);
        return text;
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
        Set<String> wounded = new TreeSet<>();
        Set<String> captured = new TreeSet<>();
        for (ArmyState state : armies.values()) {
            List<String> survivingIds = state.projection().participants().stream()
                    .map(CampaignArmyProjection.Participant::entityId)
                     .filter(id -> !virtualParticipants.containsKey(id)
                            && (observations.get(id) == Outcome.ALIVE
                            || observations.get(id) == Outcome.WOUNDED
                            || observations.get(id) == Outcome.RETREATED)).toList();
            Map<String,Integer> roster = new TreeMap<>(state.projection().strategicReserve());
            Map<String,Integer> reserveVirtual = new TreeMap<>(), reserveSurvivors = new TreeMap<>();
            Map<String,Integer> unloadedDeployed = new TreeMap<>(), unloadedSurvivors = new TreeMap<>();
            for (CampaignVirtualBattle.Participant p : virtualParticipants.values()) if (p.armyId() == state.armyId()) {
                Outcome outcome = observations.get(p.entityId());
                if (p.reserveBacked()) {
                    reserveVirtual.merge(p.strategicUnitId(), p.strategicCount(), Math::addExact);
                    if (outcome == Outcome.ALIVE || outcome == Outcome.WOUNDED || outcome == Outcome.RETREATED)
                        reserveSurvivors.merge(p.strategicUnitId(), p.strategicCount(), Math::addExact);
                } else {
                    // A virtualized physical UUID is already represented in the immutable
                    // army projection. A separately mustered virtual UUID is not.
                    if (physicalParticipant(p.entityId()) == null)
                        unloadedDeployed.merge(p.strategicUnitId(), p.strategicCount(), Math::addExact);
                    if (outcome == Outcome.ALIVE || outcome == Outcome.WOUNDED || outcome == Outcome.RETREATED)
                        unloadedSurvivors.merge(p.strategicUnitId(), p.strategicCount(), Math::addExact);
                }
            }
            reserveVirtual.forEach((type,count) -> roster.compute(type,(k,current)->{
                int left=(current==null?0:current)-count;
                if(left<0)throw new IllegalStateException("reserve-backed virtual roster exceeds reserve");
                return left==0?null:left;
            }));
            reserveSurvivors.forEach((type,count)->roster.merge(type,count,Math::addExact));
            Map<String,Integer> physical = CampaignArmyProjection.survivors(state.projection(),survivingIds);
            physical.forEach((type,count)->{
                int reserve=state.projection().strategicReserve().getOrDefault(type,0);
                if(count>reserve)roster.merge(type,count-reserve,Math::addExact);
            });
            unloadedSurvivors.forEach((type,count)->roster.merge(type,count,Math::addExact));
            (state.sideA() ? survivorsA : survivorsB).put(state.armyId(), Collections.unmodifiableMap(roster));
            // The immutable projection already counts every deployed UUID, including
            // those temporarily virtualized while their Minecraft chunks are unloaded.
            Map<String,Integer> deployedRoster = new TreeMap<>(state.projection().deployedByStrategicType());
            unloadedDeployed.forEach((type,count)->deployedRoster.merge(type,count,Math::addExact));
            (state.sideA() ? deployedA : deployedB).put(state.armyId(), Collections.unmodifiableMap(deployedRoster));
            for (String id : survivingIds) {
                if (observations.get(id) == Outcome.RETREATED) retreated.add(id);
                if (observations.get(id) == Outcome.WOUNDED) wounded.add(id);
            }
            for (CampaignArmyProjection.Participant participant : state.projection().participants())
                if (observations.get(participant.entityId()) == Outcome.CAPTURED) captured.add(participant.entityId());
            int survivors = survivingIds.size();
            if (survivors > 0 && state.realm().equals(winnerRealm)) winnerHasSurvivors = true;
            int losses = (int) state.projection().participants().stream()
                    .filter(p -> !virtualParticipants.containsKey(p.entityId())
                            && (observations.get(p.entityId()) == Outcome.DEAD
                            || observations.get(p.entityId()) == Outcome.CAPTURED)).count();
            int virtualSurvivors=0, virtualLosses=0;
            for (CampaignVirtualBattle.Participant p : virtualParticipants.values()) if (p.armyId()==state.armyId()) {
                Outcome outcome=observations.get(p.entityId());
                if(outcome==Outcome.ALIVE||outcome==Outcome.WOUNDED||outcome==Outcome.RETREATED)
                    virtualSurvivors=Math.addExact(virtualSurvivors,1);
                else if(outcome==Outcome.DEAD||outcome==Outcome.CAPTURED)
                    virtualLosses=Math.addExact(virtualLosses,1);
            }
            survivors=Math.addExact(survivors,virtualSurvivors);
            losses=Math.addExact(losses,virtualLosses);
            if (state.sideA()) { liveA += survivors; deadA += losses; }
            else { liveB += survivors; deadB += losses; }
        }
        if (!winnerHasSurvivors)
            winnerHasSurvivors = fortParticipants.values().stream().anyMatch(participant ->
                    participant.realm().equals(winnerRealm)
                            && (observations.get(participant.entityId()) == Outcome.ALIVE
                            || observations.get(participant.entityId()) == Outcome.WOUNDED
                            || observations.get(participant.entityId()) == Outcome.RETREATED));
        if (!winnerHasSurvivors)
            winnerHasSurvivors = virtualParticipants.values().stream().anyMatch(participant ->
                    participant.realm().equals(winnerRealm)
                            && (observations.get(participant.entityId()) == Outcome.ALIVE
                            || observations.get(participant.entityId()) == Outcome.WOUNDED
                            || observations.get(participant.entityId()) == Outcome.RETREATED));
        if (!winnerHasSurvivors)
            winnerHasSurvivors = virtualFortParticipants.values().stream().anyMatch(participant ->
                    participant.realm().equals(winnerRealm)
                            && (observations.get(participant.entityId()) == Outcome.ALIVE
                            || observations.get(participant.entityId()) == Outcome.WOUNDED
                            || observations.get(participant.entityId()) == Outcome.RETREATED));
        if (!winnerHasSurvivors)
            throw new IllegalArgumentException("winner realm has no surviving physical participants");
        for (FortParticipant participant : fortParticipants.values()) {
            Outcome outcome = observations.get(participant.entityId());
            if (outcome == Outcome.WOUNDED) wounded.add(participant.entityId());
            if (outcome == Outcome.CAPTURED) captured.add(participant.entityId());
        }
        for (CampaignVirtualBattle.Participant p : virtualParticipants.values()) {
            Outcome outcome=observations.get(p.entityId());
            if(outcome==Outcome.WOUNDED)wounded.add(p.entityId());
            if(outcome==Outcome.CAPTURED)captured.add(p.entityId());
            if(outcome==Outcome.RETREATED)retreated.add(p.entityId());
        }
        for (FortVirtualParticipant participant : virtualFortParticipants.values()) {
            Outcome outcome = observations.get(participant.entityId());
            if (outcome == Outcome.WOUNDED) wounded.add(participant.entityId());
            if (outcome == Outcome.CAPTURED) captured.add(participant.entityId());
            if (outcome == Outcome.RETREATED) retreated.add(participant.entityId());
        }
        return new Result(encounter.id(), survivorsA, survivorsB, deployedA, deployedB,
                winnerRealm, liveA, liveB, deadA, deadB, retreated, wounded, captured);
    }
}
