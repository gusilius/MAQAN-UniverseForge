package dev.worldforge.troops;

import java.util.*;

/**
 * Reconciles the durable muster journal with the currently authoritative physical bodies
 * before a campaign army can be handed to a tactical battle.
 *
 * A missing body is never inferred to be dead: the caller must provide an explicit terminal
 * receipt (DEAD or RETURNED), or an exact loaded/alive body snapshot. Incomplete muster
 * operations and unresolved UUIDs fail closed.
 */
public final class CampaignBattleRosterSnapshot {
    private CampaignBattleRosterSnapshot() {}

    public enum BodyState { DEPLOYED, DEAD, RETURNED, UNRESOLVED }

    public record PhysicalBody(BodyState state, String dimension, double x, double z,
                               String unitId, String realm, int armyId) {
        public PhysicalBody {
            Objects.requireNonNull(state, "body state");
            dimension = dimension == null ? "" : dimension;
            unitId = unitId == null ? "" : unitId;
            realm = realm == null ? "" : realm;
            if (state == BodyState.DEPLOYED
                    && (dimension.isBlank() || unitId.isBlank()
                    || !Double.isFinite(x) || !Double.isFinite(z)))
                throw new IllegalArgumentException("deployed body requires a valid dimension, unit and position");
        }
    }

    public record PhysicalPosition(String entityId, String dimension, double x, double z) {
        public PhysicalPosition {
            if (entityId == null || entityId.isBlank() || dimension == null || dimension.isBlank()
                    || !Double.isFinite(x) || !Double.isFinite(z))
                throw new IllegalArgumentException("invalid physical campaign participant");
        }
    }

    public record Snapshot(CampaignArmyProjection.Snapshot projection,
                           List<PhysicalPosition> participants,
                           List<CampaignVirtualBattle.Participant> virtualParticipants) {
        public Snapshot {
            Objects.requireNonNull(projection, "army projection");
            participants = List.copyOf(participants);
            virtualParticipants = List.copyOf(virtualParticipants);
            if (projection.participants().size() != participants.size())
                throw new IllegalArgumentException("projection and physical participant counts differ");
        }
        public Snapshot(CampaignArmyProjection.Snapshot projection, List<PhysicalPosition> participants) {
            this(projection, participants, List.of());
        }
    }

    /**
     * Builds one map-scoped army projection. The bodyStates map must contain an explicit
     * status for every spawn UUID in every matching muster operation, including old operations.
     */
    public static Snapshot build(String worldId, String mapId, int armyId, String realm,
                                 Map<String, Integer> strategicReserve,
                                 Map<String, String> armyTypeMap,
                                 Collection<MilitaryMusterLedger.Operation> operations,
                                 Map<String, PhysicalBody> bodyStates) {
        return build(worldId, mapId, armyId, realm, strategicReserve, armyTypeMap,
                operations, bodyStates, List.of());
    }

    /**
     * Death receipts are authoritative terminal tombstones. They close the gap between
     * a successfully persisted Character death and removal of its physical entity from LIVE.
     */
    public static Snapshot build(String worldId, String mapId, int armyId, String realm,
                                 Map<String, Integer> strategicReserve,
                                 Map<String, String> armyTypeMap,
                                 Collection<MilitaryMusterLedger.Operation> operations,
                                 Map<String, PhysicalBody> bodyStates,
                                 Collection<MilitaryDeathLedger.Pending> deathReceipts) {
        return build(worldId, mapId, armyId, realm, strategicReserve, armyTypeMap,
                operations, bodyStates, deathReceipts, Set.of());
    }

    /** Return tombstones are supplied separately because they do not represent Character death. */
    public static Snapshot build(String worldId, String mapId, int armyId, String realm,
                                 Map<String, Integer> strategicReserve,
                                 Map<String, String> armyTypeMap,
                                 Collection<MilitaryMusterLedger.Operation> operations,
                                 Map<String, PhysicalBody> bodyStates,
                                 Collection<MilitaryDeathLedger.Pending> deathReceipts,
                                 Collection<String> returnReceipts) {
        if (worldId == null || worldId.isBlank() || mapId == null || mapId.isBlank()
                || armyId <= 0 || realm == null || realm.isBlank()
                || strategicReserve == null || armyTypeMap == null
                || operations == null || bodyStates == null || deathReceipts == null || returnReceipts == null)
            throw new IllegalArgumentException("complete campaign army identity and source snapshots are required");

        List<MilitaryMusterLedger.Operation> matching = operations.stream()
                .filter(Objects::nonNull)
                .filter(op -> op.worldId().equals(worldId) && op.mapId().equals(mapId)
                        && op.armyId() == armyId)
                .toList();
        // An army may have a strategic reserve and no physically mustered soldiers yet.
        // This is a valid empty physical projection; any known body still requires a receipt.
        if (matching.isEmpty() && !bodyStates.isEmpty())
            throw new IllegalStateException("campaign army has physical bodies but no durable muster history");

        Map<String, MilitaryDeathLedger.Pending> deathsByEntity = new HashMap<>();
        for (MilitaryDeathLedger.Pending receipt : deathReceipts) {
            if (receipt == null) throw new IllegalArgumentException("death receipt list contains null");
            if (deathsByEntity.putIfAbsent(receipt.troopEntityId(), receipt) != null)
                throw new IllegalStateException("duplicate terminal death receipt for entity " + receipt.troopEntityId());
        }

        Set<String> returnedByEntity = new HashSet<>();
        for (String id : returnReceipts)
            if (id == null || id.isBlank() || !returnedByEntity.add(id))
                throw new IllegalStateException("invalid or duplicate durable return receipt");

        Set<String> seen = new HashSet<>();
        List<CampaignArmyProjection.Participant> projected = new ArrayList<>();
        List<PhysicalPosition> positions = new ArrayList<>();
        List<CampaignVirtualBattle.Participant> virtual = new ArrayList<>();
        for (MilitaryMusterLedger.Operation operation : matching) {
            if (!realm.equals(operation.realm()))
                throw new IllegalStateException("muster receipt realm differs from the current campaign army");
            if (operation.phase() != MilitaryMusterLedger.Phase.COMMITTED)
                throw new IllegalStateException("campaign army has an incomplete muster operation: " + operation.id());

            for (MilitaryMusterLedger.Spawn spawn : operation.spawns()) {
                String id = spawn.entityId();
                if (!seen.add(id))
                    throw new IllegalStateException("physical UUID occurs in multiple muster receipts: " + id);
                PhysicalBody body = bodyStates.get(id);
                MilitaryDeathLedger.Pending death = deathsByEntity.get(id);
                if (death != null) {
                    if (!spawn.characterGlobalId().equals(death.characterGlobalId()))
                        throw new IllegalStateException("terminal death receipt Character differs from muster receipt: " + id);
                    if (body != null && body.state() == BodyState.DEPLOYED)
                        throw new IllegalStateException("terminally dead participant is still present as a living body: " + id);
                    continue;
                }
                if (body == null)
                    throw new IllegalStateException("physical participant state is missing from the reconciliation snapshot: " + id);
                if (body.state() == BodyState.UNRESOLVED) {
                    // A committed muster UUID remains a real campaign participant even
                    // while its Minecraft entity/chunk is unloaded. Preserve both UUIDs.
                    Map<String, String> mapping = armyTypeMap;
                    if (!Objects.equals(mapping.get(spawn.strategicUnitId()), spawn.unitId()))
                        throw new IllegalStateException("unloaded participant has no exact strategic source mapping: " + id);
                    String characterId = spawn.characterGlobalId() == null || spawn.characterGlobalId().isBlank()
                            ? CampaignVirtualBattle.stableUuid("maqan:legacy-character:" + worldId + ":" + mapId + ":" + id)
                            : spawn.characterGlobalId();
                    virtual.add(new CampaignVirtualBattle.Participant(id, characterId,
                            armyId, realm, false, spawn.strategicUnitId(), spawn.unitId(), Muster.SCALE, false,
                            CampaignVirtualBattle.attackForUnit(spawn.unitId()),
                            CampaignVirtualBattle.defenseForUnit(spawn.unitId()), 75, 75));
                    continue;
                }
                if (body.state() == BodyState.DEAD)
                    throw new IllegalStateException("dead body is missing its durable death receipt: " + id);
                if (body.state() == BodyState.RETURNED) {
                    if (!returnedByEntity.contains(id))
                        throw new IllegalStateException("returned body is missing its durable return receipt: " + id);
                    continue;
                }
                if (returnedByEntity.contains(id))
                    throw new IllegalStateException("durably returned participant is still projected as deployed: " + id);
                if (body.armyId() != armyId || !realm.equals(body.realm())
                        || !spawn.dimension().equals(body.dimension())
                        || !spawn.unitId().equals(body.unitId()))
                    throw new IllegalStateException("loaded physical body identity differs from its durable muster receipt: " + id);
                projected.add(new CampaignArmyProjection.Participant(id, spawn.unitId(),
                        spawn.strategicUnitId(), spawn.characterGlobalId()));
                positions.add(new PhysicalPosition(id, body.dimension(), body.x(), body.z()));
            }
        }

        CampaignArmyProjection.Snapshot projection = CampaignArmyProjection.project(
                strategicReserve, projected, armyTypeMap);
        // A campaign army may consist entirely of strategic reserve. Its allied armies
        // can still deploy; the encounter as a whole enforces that both sides have bodies.
        positions.sort(Comparator.comparing(PhysicalPosition::entityId));
        return new Snapshot(projection, positions, virtual);
    }
}
