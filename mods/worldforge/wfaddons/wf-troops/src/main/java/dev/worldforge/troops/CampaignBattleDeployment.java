package dev.worldforge.troops;

import java.util.*;
import java.util.function.Predicate;

/**
 * Fail-closed readiness gate between a strategic encounter and existing physical troops.
 * It does not create, clone, load or teleport entities. Every physical UUID must already
 * be present in the correct dimension, inside the planned battlefield and in loaded chunks.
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
     * The caller supplies a chunk-loaded predicate backed by getChunk(..., FULL, false).
     * A missing/unloaded entity or chunk rejects the entire deployment; it is never a casualty.
     */
    public static Ready prepare(dev.worldforge.army.ArmyEngine.TacticalEncounter encounter,
                                CampaignBattleField.Plan field,
                                Collection<ArmyDeployment> deployments,
                                Predicate<CampaignBattleField.Position> chunkLoaded) {
        return prepare(encounter, field, deployments, List.of(), chunkLoaded);
    }

    public static Ready prepare(dev.worldforge.army.ArmyEngine.TacticalEncounter encounter,
                                CampaignBattleField.Plan field,
                                Collection<ArmyDeployment> deployments,
                                Collection<FortDeployment> fortDeployments,
                                Predicate<CampaignBattleField.Position> chunkLoaded) {
        Objects.requireNonNull(encounter, "encounter");
        Objects.requireNonNull(field, "field");
        Objects.requireNonNull(chunkLoaded, "chunkLoaded");
        if (deployments == null || fortDeployments == null)
            throw new IllegalArgumentException("army and fort deployments are required");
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
            if (deployment.participants().size() != projected.size())
                throw new IllegalStateException("every deployed soldier must be loaded before tactical ownership can transfer");

            for (PhysicalPosition physical : deployment.participants()) {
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
        if (dimension == null || positions.isEmpty())
            throw new IllegalStateException("no physical participants are available for the campaign battle");
        CampaignBattleSession session = new CampaignBattleSession(encounter,
                byArmy.values().stream().map(ArmyDeployment::army).toList(), forts);
        session.setDeploymentPlan(dimension, positions);
        return new Ready(session, dimension, positions);
    }
}
