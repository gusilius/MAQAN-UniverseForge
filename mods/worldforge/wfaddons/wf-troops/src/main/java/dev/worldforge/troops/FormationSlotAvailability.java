package dev.worldforge.troops;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.levelgen.Heightmap;

import java.util.List;

/**
 * Resolves formation slots against the actual loaded world surface.
 * Client ghosts and server movement use this same bounded, non-loading search.
 * A null slot means no safe destination was found; the canonical roster index is
 * retained by callers and must never be compacted around an unavailable slot.
 */
public final class FormationSlotAvailability {
    private FormationSlotAvailability() {}

    public enum Failure {
        NONE, INVALID_COORDINATES, UNLOADED_CHUNK, NO_STANDABLE_SURFACE,
        BLOCKED_BODY, OVERLAPPING_SLOT
    }

    /** Detailed result for UI diagnostics; position is null when no safe cell exists. */
    public record Resolution(double[] position, Failure failure, boolean exact) {
        public boolean usable() { return position != null && failure == Failure.NONE; }
    }

    public static double[] assignedSlot(int slot, List<double[]> positions) {
        if (positions == null || slot < 0 || slot >= positions.size()) return null;
        double[] position = positions.get(slot);
        return usable(position) ? position : null;
    }

    public static boolean usable(double[] position) {
        return position != null && position.length >= 2
                && Double.isFinite(position[0]) && Double.isFinite(position[1])
                && (position.length < 3 || Double.isFinite(position[2]));
    }

    /** Compatibility entry point shared by existing server executors. */
    public static double[] resolve(LevelReader level, double[] desired, List<double[]> reserved) {
        return resolveDetailed(level, desired, reserved).position();
    }

    /**
     * Find a collision-free standing cell near a desired X/Z point. Only loaded
     * chunks are inspected; this method never requests terrain generation/loading.
     * Failure is explicit so the ghost can distinguish missing chunks, unsafe
     * terrain/body clearance and slot overlap instead of showing a false green.
     */
    public static Resolution resolveDetailed(LevelReader level, double[] desired, List<double[]> reserved) {
        if (level == null || !usable(desired))
            return new Resolution(null, Failure.INVALID_COORDINATES, false);
        int baseX = net.minecraft.util.Mth.floor(desired[0]);
        int baseZ = net.minecraft.util.Mth.floor(desired[1]);
        boolean sawLoadedChunk = false;
        boolean sawStandableFloor = false;
        boolean sawClearBody = false;
        boolean sawOverlap = false;
        for (int radius = 0; radius <= 4; radius++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int x = baseX + dx, z = baseZ + dz;
                    if (level.getChunk(x >> 4, z >> 4,
                            net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null) continue;
                    sawLoadedChunk = true;
                    int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    if (surfaceY <= level.getMinBuildHeight() || surfaceY >= level.getMaxBuildHeight() - 2) continue;
                    int lowestFeetY = Math.max(level.getMinBuildHeight() + 1, surfaceY - 16);
                    for (int y = surfaceY; y >= lowestFeetY; y--) {
                        BlockPos feet = new BlockPos(x, y, z), floor = feet.below();
                        net.minecraft.world.level.block.state.BlockState support = level.getBlockState(floor);
                        if (support.is(net.minecraft.tags.BlockTags.LOGS)
                                || support.is(net.minecraft.tags.BlockTags.LEAVES)
                                || !support.isFaceSturdy(level, floor, Direction.UP)) continue;
                        sawStandableFloor = true;
                        if (!level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                                || !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty())
                            continue;
                        sawClearBody = true;
                        boolean overlaps = false;
                        if (reserved != null) for (double[] other : reserved) {
                            if (!usable(other)) continue;
                            double ox = other[0] - (x + 0.5D), oz = other[1] - (z + 0.5D);
                            if (ox * ox + oz * oz < 1.0D) { overlaps = true; break; }
                        }
                        if (overlaps) { sawOverlap = true; continue; }
                        double[] resolved = new double[]{x + 0.5D, z + 0.5D, y};
                        boolean exact = Math.abs(resolved[0] - desired[0]) < 0.500001D
                                && Math.abs(resolved[1] - desired[1]) < 0.500001D;
                        return new Resolution(resolved, Failure.NONE, exact);
                    }
                }
            }
        }
        Failure failure = !sawLoadedChunk ? Failure.UNLOADED_CHUNK
                : sawOverlap && sawClearBody ? Failure.OVERLAPPING_SLOT
                : sawStandableFloor && !sawClearBody ? Failure.BLOCKED_BODY
                : Failure.NO_STANDABLE_SURFACE;
        return new Resolution(null, failure, false);
    }
}
