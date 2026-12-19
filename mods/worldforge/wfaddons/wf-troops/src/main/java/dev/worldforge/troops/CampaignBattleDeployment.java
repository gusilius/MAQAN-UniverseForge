package dev.worldforge.troops;

import java.util.*;
import java.util.function.Predicate;

/**
 * Fail-closed readiness gate between a strategic encounter and its canonical participants.
 * It never creates, clones, loads or teleports entities. Each projected physical UUID must
 * be represented either by a loaded body in a fully loaded chunk or by an explicit unloaded
 * record carrying its stable Character UUID and last known battlefield position.
 */
public final class CampaignBattleDeployment {
    private CampaignBattleDeployment() {}

    public record PhysicalPosition(String entityId, String dimension, double x, double z) {
        public PhysicalPosition {
            if (entityId == null || entityId.isBlank() || dimension == null || dimension.isBlank()
                    || !Double.isFinite(x) || !Double.isFinite(z))
                throw new IllegalArgumentException("invalid physical battlefield participant position");
        }
    }

    public record ArmyDeployment(CampaignBattleSession.ArmyState army,
                                 String dimension,
                                 List<PhysicalPosition> participants) {
        public ArmyDeployment {
            Objects.requireNonNull(army, "army");
            if (dimension == null || dimension.isBlank() || participants == null)
                throw new IllegalArgumentException("army dimension and participants are required");
            participants = List.copyOf(participants);
        }
    }

    /** Canonical physical soldier whose entity/chunk is currently unavailable. */
    public record UnloadedPhysicalParticipant(int armyId, String entityId, String characterId,
                                              String troopUnitId, String dimension,
                                              double x, double z, int morale, int supply) {
        public UnloadedPhysicalParticipant {
            if (armyId <= 0 || entityId == null || entityId.isBlank()
                    || characterId == null || characterId.isBlank()
                    || troopUnitId == null || !troopUnitId.matches("[a-z0-9_.:-]{1,64}")
                    || dimension == null || dimension.isBlank()
                    || !Double.isFinite(x) || !Double.isFinite(z)
                    || morale < 0 || morale > 100 || supply < 0 || supply > 100)
                throw new IllegalArgumentException("invalid unloaded physical campaign participant");
        }
    }

    public record FortDeployment(CampaignBattleSession.FortParticipant participant) {
        public FortDeployment { Objects.requireNonNull(participant, "fort participant"); }
    }

    public record Ready(CampaignBattleSession session, String dimension,
                        Map<String, CampaignBattleField.Position> participantPositions) {
        public Ready {
            Objects.requireNonNull(session, "session");
            if (dimension == null || dimension.isBlank()) throw new IllegalArgumentException("battle dimension is required");
            participantPositions = Collections.unmodifiableMap(new TreeMap<>(participantPositions));
        }
    }

    /** Rejects remote physical armies; this deployment gate is never a world-scale teleport. */
    public static void requireAtBattlefield(CampaignBattleField.Plan field, double x, double z) {
        Objects.requireNonNull(field, "battlefield");
        if (!Double.isFinite(x) || !Double.isFinite(z))
            throw new IllegalArgumentException("physical army position must be finite");
        double dx = x - field.centerX(), dz = z - field.centerZ();
        if (dx * dx + dz * dz > field.radius() * field.radius())
            throw new IllegalStateException("campaign army is not physically present at the battlefield");
    }

    /**
     * Compatibility overload for deployments in which every projected physical participant
     * is currently loaded. Use the mixed overload to explicitly represent unloaded UUIDs.
     */
    public static Ready prepare(dev.worldforge.army.ArmyEngine.TacticalEncounter encounter,
                                CampaignBattleField.Plan field,
                                Collection<ArmyDeployment> deployments,
                                Predicate<CampaignBattleField.Position> chunkLoaded) {
        return prepare(encounter, field, deployments, List.of(), List.of(), chunkLoaded);
    }

    public static Ready prepare(dev.worldforge.army.ArmyEngine.TacticalEncounter encounter,
                                CampaignBattleField.Plan field,
                                Collection<ArmyDeployment> deployments,
                                Collection<FortDeployment> fortDeployments,
                                Predicate<CampaignBattleField.Position> chunkLoaded) {
        return prepare(encounter, field, deployments, fortDeployments, List.of(), chunkLoaded);
    }

    /**
     * Prepares a mixed physical/virtual deployment. Unloaded entries are still canonical
     * deployed soldiers: their UUID, Character UUID and last known battlefield position
     * are retained, while no Minecraft entity is loaded or spawned by this gate.
     */
    public static Ready prepare(dev.worldforge.army.ArmyEngine.TacticalEncounter encounter,
                                CampaignBattleField.Plan field,
                                Collection<ArmyDeployment> deployments,
                                Collection<FortDeployment> fortDeployments,
                                Collection<UnloadedPhysicalParticipant> unloadedParticipants,
                                Predicate<CampaignBattleField.Position> chunkLoaded) {
        return prepare(encounter, field, deployments, fortDeployments, unloadedParticipants,
                List.of(), chunkLoaded);
    }

    /**
     * Integrates participants already virtualized by CampaignBattleRosterSnapshot.
     * These UUIDs have no loaded body or deployment coordinate, but remain first-class
     * participants in the same battle session and its durable outcome ledger.
     */
    public static Ready prepare(dev.worldforge.army.ArmyEngine.TacticalEncounter encounter,
                                CampaignBattleField.Plan field,
                                Collection<ArmyDeployment> deployments,
                                Collection<FortDeployment> fortDeployments,
                                Collection<UnloadedPhysicalParticipant> unloadedParticipants,
                                Collection<CampaignVirtualBattle.Participant> rosterVirtualParticipants,
                                Predicate<CampaignBattleField.Position> chunkLoaded) {
        Objects.requireNonNull(encounter, "encounter");
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(chunkLoaded, "chunkLoaded");
        if (deployments == null || fortDeployments == null || unloadedParticipants == null
                || rosterVirtualParticipants == null)
            throw new IllegalArgumentException("army, fort and virtual participant deployments are required");
        if (field.location() != encounter.location())
            throw new IllegalArgumentException("battlefield does not match strategic encounter location");

        Set<Integer> expectedArmies = new TreeSet<>(encounter.sideAArmyIds());
        expectedArmies.addAll(encounter.sideBArmyIds());
        Map<Integer, ArmyDeployment> byArmy = new TreeMap<>();
        String dimension = null;
        Map<String, CampaignBattleField.Position> positions = new TreeMap<>();
        Set<String> expectedParticipants = new HashSet<>();

        for (ArmyDeployment deployment : deployments) {
            if (deployment == null || byArmy.putIfAbsent(deployment.army().armyId(), deployment) != null)
                throw new IllegalArgumentException("duplicate or null army deployment");
            CampaignBattleSession.ArmyState army = deployment.army();
            boolean sideA = encounter.sideAArmyIds().contains(army.armyId());
            String expectedRealm = sideA ? encounter.sideARealms().get(army.armyId())
                    : encounter.sideBRealms().get(army.armyId());
            Map<String, Integer> expectedReserve = sideA ? encounter.sideARosters().get(army.armyId())
                    : encounter.sideBRosters().get(army.armyId());
            if (expectedRealm == null || expectedReserve == null || army.sideA() != sideA
                    || !expectedRealm.equals(army.realm())
                    || !expectedReserve.equals(army.projection().strategicReserve()))
                throw new IllegalArgumentException("army deployment does not match immutable campaign snapshot");

            if (dimension == null) dimension = deployment.dimension();
            else if (!dimension.equals(deployment.dimension()))
                throw new IllegalStateException("campaign armies are in different Minecraft dimensions");

            Map<String, CampaignArmyProjection.Participant> projected = new HashMap<>();
            for (CampaignArmyProjection.Participant participant : army.projection().participants())
                if (projected.putIfAbsent(participant.entityId(), participant) != null)
                    throw new IllegalArgumentException("duplicate participant in army projection");
            Set<String> suppliedForArmy = new HashSet<>();
            for (PhysicalPosition physical : deployment.participants()) {
                suppliedForArmy.add(physical.entityId());
                CampaignArmyProjection.Participant identity = projected.get(physical.entityId());
                if (identity == null || !expectedParticipants.add(physical.entityId()))
                    throw new IllegalArgumentException("physical participant identity differs from campaign projection");
                if (!deployment.dimension().equals(physical.dimension()))
                    throw new IllegalStateException("physical participant is in a different Minecraft dimension");
                CampaignBattleField.Position position = new CampaignBattleField.Position(physical.x(), physical.z());
                double dx = physical.x() - field.centerX(), dz = physical.z() - field.centerZ();
                if (dx * dx + dz * dz > field.radius() * field.radius())
                    throw new IllegalStateException("campaign army is not physically present at the battlefield");
                if (!chunkLoaded.test(position))
                    throw new IllegalStateException("battlefield participant chunk is not fully loaded");
                positions.put(physical.entityId(), position);
            }
            for (UnloadedPhysicalParticipant unloaded : unloadedParticipants) {
                if (unloaded.armyId() != army.armyId()) continue;
                CampaignArmyProjection.Participant identity = projected.get(unloaded.entityId());
                if (identity == null || !suppliedForArmy.add(unloaded.entityId())
                        || !expectedParticipants.add(unloaded.entityId()))
                    throw new IllegalArgumentException("unloaded participant identity differs from campaign projection");
                if (!identity.troopUnitId().equals(unloaded.troopUnitId())
                        || !identity.characterId().equals(unloaded.characterId()))
                    throw new IllegalArgumentException("unloaded participant Character UUID or troop type differs from campaign projection");
                if (!deployment.dimension().equals(unloaded.dimension()))
                    throw new IllegalStateException("unloaded participant belongs to a different Minecraft dimension");
                CampaignBattleField.Position position = new CampaignBattleField.Position(unloaded.x(), unloaded.z());
                double dx = unloaded.x() - field.centerX(), dz = unloaded.z() - field.centerZ();
                if (dx * dx + dz * dz > field.radius() * field.radius())
                    throw new IllegalStateException("unloaded campaign participant was not last known inside the battlefield");
                positions.put(unloaded.entityId(), position);
            }
            if (suppliedForArmy.size() != projected.size())
                throw new IllegalStateException("every projected soldier must be represented as loaded or explicitly unloaded");
        }
        Set<String> deployedIds = new HashSet<>();
        for (ArmyDeployment deployment : deployments)
            deployment.army().projection().participants().forEach(p -> deployedIds.add(p.entityId()));
        Set<String> unloadedIds = new HashSet<>();
        for (UnloadedPhysicalParticipant unloaded : unloadedParticipants) {
            if (!byArmy.containsKey(unloaded.armyId()) || !unloadedIds.add(unloaded.entityId())
                    || !deployedIds.contains(unloaded.entityId()))
                throw new IllegalArgumentException("unloaded participant references an unknown army or duplicate/unknown UUID");
        }

        if (!byArmy.keySet().equals(expectedArmies))
            throw new IllegalArgumentException("every participating campaign army must be deployed exactly once");
        List<CampaignBattleSession.FortParticipant> forts = new ArrayList<>();
        for (FortDeployment deployment : fortDeployments) {
            CampaignBattleSession.FortParticipant participant = deployment.participant();
            boolean sideA = encounter.sideARealms().containsValue(participant.realm());
            boolean sideB = encounter.sideBRealms().containsValue(participant.realm());
            if (sideA == sideB)
                throw new IllegalArgumentException("fort realm must belong to exactly one side of the encounter");
            if (dimension == null) dimension = participant.dimension();
            else if (!dimension.equals(participant.dimension()))
                throw new IllegalStateException("fort garrison is in a different Minecraft dimension");
            if (participant.sideA() != sideA)
                throw new IllegalArgumentException("fort participant side differs from its realm");
            if (!expectedParticipants.add(participant.entityId()))
                throw new IllegalArgumentException("fort participant duplicates an army or fort UUID");
            CampaignBattleField.Position position = new CampaignBattleField.Position(participant.x(), participant.z());
            double dx = participant.x() - field.centerX(), dz = participant.z() - field.centerZ();
            if (dx * dx + dz * dz > field.radius() * field.radius())
                throw new IllegalStateException("fort garrison is outside the campaign battlefield");
            if (!chunkLoaded.test(position))
                throw new IllegalStateException("fort garrison participant chunk is not fully loaded");
            positions.put(participant.entityId(), position);
            forts.add(participant);
        }
        if (dimension == null)
            throw new IllegalStateException("campaign battle dimension is unavailable");
        CampaignBattleSession session = new CampaignBattleSession(encounter,
                byArmy.values().stream().map(ArmyDeployment::army).toList(), forts);
        session.setDeploymentPlan(dimension, positions);
        if (!rosterVirtualParticipants.isEmpty())
            session.registerVirtualParticipants(rosterVirtualParticipants);
        for (UnloadedPhysicalParticipant unloaded : unloadedParticipants) {
            if (!session.virtualizeUnloadedPhysicalParticipant(unloaded.entityId(), unloaded.characterId(),
                    unloaded.troopUnitId(), unloaded.morale(), unloaded.supply()))
                throw new IllegalStateException("could not virtualize unloaded deployed participant " + unloaded.entityId());
        }
        return new Ready(session, dimension, positions);
    }
}
