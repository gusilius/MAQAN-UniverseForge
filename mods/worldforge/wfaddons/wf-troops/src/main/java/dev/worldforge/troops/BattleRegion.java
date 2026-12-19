package dev.worldforge.troops;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Tactical engagement envelope created from a strategic-map encounter.
 *
 * Coordinates are strategic-map coordinates, not Minecraft entity coordinates. The
 * adapter that materializes a battle maps this envelope onto the selected local terrain.
 * Leaving the envelope starts an orderly withdrawal; it never teleports or kills an army.
 */
public final class BattleRegion {
    public enum Terrain {
        PLAINS, FOREST, HILLS, MOUNTAINS, SWAMP, DESERT, URBAN, RIVER_CROSSING, FORTRESS
    }

    public enum Engagement {
        FIELD, AMBUSH, SETTLEMENT_ASSAULT, SIEGE, RELIEF, INTERCEPTION
    }

    public enum BoundaryState { INSIDE, RETREATING, WITHDRAWN }

    /** Serializable per-force boundary state. */
    public record ForceSnapshot(String forceId, long outsideSinceTick, long lastObservedTick,
                                boolean withdrawn) {
        public ForceSnapshot {
            requireId(forceId, "forceId");
            if (outsideSinceTick < -1 || lastObservedTick < -1)
                throw new IllegalArgumentException("invalid boundary timestamps");
            if (withdrawn && outsideSinceTick < 0)
                throw new IllegalArgumentException("withdrawn force must have left the region");
        }
    }

    /** Complete value snapshot; persistence adapters can store this alongside campaign battle state. */
    public record Snapshot(String battleId, double centerX, double centerZ, double radius,
                           long withdrawalGraceTicks, Terrain terrain, Engagement engagement,
                           Map<String, ForceSnapshot> forces) {
        public Snapshot {
            requireId(battleId, "battleId");
            validateGeometry(centerX, centerZ, radius, withdrawalGraceTicks);
            Objects.requireNonNull(terrain, "terrain");
            Objects.requireNonNull(engagement, "engagement");
            forces = Map.copyOf(forces == null ? Map.of() : forces);
        }
    }

    private final String battleId;
    private final double centerX, centerZ, radius, radiusSquared;
    private final long withdrawalGraceTicks;
    private final Terrain terrain;
    private final Engagement engagement;
    private final Map<String, ForceSnapshot> forces = new LinkedHashMap<>();

    public BattleRegion(String battleId, double centerX, double centerZ, double radius,
                        long withdrawalGraceTicks, Terrain terrain, Engagement engagement) {
        requireId(battleId, "battleId");
        validateGeometry(centerX, centerZ, radius, withdrawalGraceTicks);
        this.battleId = battleId;
        this.centerX = centerX;
        this.centerZ = centerZ;
        this.radius = radius;
        this.radiusSquared = radius * radius;
        this.withdrawalGraceTicks = withdrawalGraceTicks;
        this.terrain = Objects.requireNonNull(terrain, "terrain");
        this.engagement = Objects.requireNonNull(engagement, "engagement");
    }

    public static BattleRegion restore(Snapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        BattleRegion region = new BattleRegion(snapshot.battleId(), snapshot.centerX(), snapshot.centerZ(),
                snapshot.radius(), snapshot.withdrawalGraceTicks(), snapshot.terrain(), snapshot.engagement());
        for (Map.Entry<String, ForceSnapshot> entry : snapshot.forces().entrySet()) {
            ForceSnapshot state = entry.getValue();
            if (!entry.getKey().equals(state.forceId()))
                throw new IllegalArgumentException("force snapshot key mismatch");
            region.forces.put(entry.getKey(), state);
        }
        return region;
    }

    public boolean registerForce(String forceId) {
        requireId(forceId, "forceId");
        if (forces.containsKey(forceId)) return false;
        forces.put(forceId, new ForceSnapshot(forceId, -1, -1, false));
        return true;
    }

    /**
     * Updates one strategic army's position. A force must remain outside for the configured
     * grace period before it is considered withdrawn; stepping back inside cancels retreat.
     */
    public BoundaryState observe(String forceId, double x, double z, long tick) {
        requireId(forceId, "forceId");
        if (!Double.isFinite(x) || !Double.isFinite(z) || tick < 0)
            throw new IllegalArgumentException("invalid force position or tick");
        ForceSnapshot previous = forces.get(forceId);
        if (previous == null) throw new IllegalArgumentException("unregistered force: " + forceId);
        if (previous.lastObservedTick() > tick)
            throw new IllegalArgumentException("battle tick cannot move backwards");
        if (previous.withdrawn()) return BoundaryState.WITHDRAWN;

        boolean inside = squaredDistance(x, z) <= radiusSquared;
        if (inside) {
            forces.put(forceId, new ForceSnapshot(forceId, -1, tick, false));
            return BoundaryState.INSIDE;
        }

        long outsideSince = previous.outsideSinceTick() < 0 ? tick : previous.outsideSinceTick();
        boolean withdrawn = tick - outsideSince >= withdrawalGraceTicks;
        forces.put(forceId, new ForceSnapshot(forceId, outsideSince, tick, withdrawn));
        return withdrawn ? BoundaryState.WITHDRAWN : BoundaryState.RETREATING;
    }

    public BoundaryState stateOf(String forceId) {
        ForceSnapshot state = forces.get(forceId);
        if (state == null) throw new IllegalArgumentException("unregistered force: " + forceId);
        if (state.withdrawn()) return BoundaryState.WITHDRAWN;
        return state.outsideSinceTick() < 0 ? BoundaryState.INSIDE : BoundaryState.RETREATING;
    }

    public long remainingWithdrawalTicks(String forceId) {
        ForceSnapshot state = forces.get(forceId);
        if (state == null) throw new IllegalArgumentException("unregistered force: " + forceId);
        if (state.withdrawn() || state.outsideSinceTick() < 0) return 0;
        return Math.max(0, withdrawalGraceTicks - (state.lastObservedTick() - state.outsideSinceTick()));
    }

    public boolean contains(double x, double z) {
        return Double.isFinite(x) && Double.isFinite(z) && squaredDistance(x, z) <= radiusSquared;
    }

    private double squaredDistance(double x, double z) {
        double dx = x - centerX, dz = z - centerZ;
        return dx * dx + dz * dz;
    }

    public Snapshot snapshot() {
        return new Snapshot(battleId, centerX, centerZ, radius, withdrawalGraceTicks,
                terrain, engagement, forces);
    }

    public String battleId() { return battleId; }
    public double centerX() { return centerX; }
    public double centerZ() { return centerZ; }
    public double radius() { return radius; }
    public long withdrawalGraceTicks() { return withdrawalGraceTicks; }
    public Terrain terrain() { return terrain; }
    public Engagement engagement() { return engagement; }
    public Map<String, ForceSnapshot> forces() { return Map.copyOf(forces); }

    private static void validateGeometry(double centerX, double centerZ, double radius, long grace) {
        if (!Double.isFinite(centerX) || !Double.isFinite(centerZ) || !Double.isFinite(radius)
                || radius < 16 || radius > 4096 || grace < 1 || grace > 1_000_000)
            throw new IllegalArgumentException("invalid battle region geometry or withdrawal grace");
    }

    private static void requireId(String value, String field) {
        if (value == null || value.isBlank() || value.length() > 256)
            throw new IllegalArgumentException(field + " is required and must be at most 256 characters");
    }
}
