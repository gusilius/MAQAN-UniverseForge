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

    /**
     * Resolve a participant's canonical slot without compaction or modulo fallback.
     * An unavailable slot remains unavailable; callers must not move another member
     * into it because that would create duplicate destinations and swap formation ranks.
     */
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

    /**
     * Find a collision-free standing cell near a desired X/Z point. Only loaded
     * chunks are inspected; this method never requests terrain generation/loading.
     * Returned coordinates are block centers, suitable for mob navigation.
     */
    public static double[] resolve(LevelReader level, double[] desired, List<double[]> reserved) {
        if (level == null || !usable(desired)) return null;
        int baseX = net.minecraft.util.Mth.floor(desired[0]);
        int baseZ = net.minecraft.util.Mth.floor(desired[1]);
        for (int radius = 0; radius <= 4; radius++) {
            for (int dz = -radius; dz <= radius; dz++) {
                for (int dx = -radius; dx <= radius; dx++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    int x = baseX + dx, z = baseZ + dz;
                    BlockPos probe = new BlockPos(x, level.getMinBuildHeight() + 1, z);
                    if (level.getChunk(x >> 4, z >> 4, net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null) continue;
                    int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    if (y <= level.getMinBuildHeight() || y >= level.getMaxBuildHeight() - 2) continue;
                    BlockPos feet = new BlockPos(x, y, z), floor = feet.below();
                    net.minecraft.world.level.block.state.BlockState support = level.getBlockState(floor);
                    // MOTION_BLOCKING_NO_LEAVES can still select the top of a tree trunk.
                    // A soldier must stand on terrain/building ground, never on logs or leaves.
                    if (support.is(net.minecraft.tags.BlockTags.LOGS)
                            || support.is(net.minecraft.tags.BlockTags.LEAVES)
                            || !support.isFaceSturdy(level, floor, Direction.UP)
                            || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                            || !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty())
                        continue;
                    boolean overlaps = false;
                    if (reserved != null) for (double[] other : reserved) {
                        if (!usable(other)) continue;
                        double ox = other[0] - (x + 0.5D), oz = other[1] - (z + 0.5D);
                        if (ox * ox + oz * oz < 1.0D) { overlaps = true; break; }
                    }
                    // Keep the resolved feet height with the slot. X/Z remain the
                    // first two coordinates for navigation adapters; renderers and
                    // validation can now use the exact same support surface instead
                    // of re-reading a heightmap that may point at a tree trunk.
                    if (!overlaps) return new double[]{x + 0.5D, z + 0.5D, y};
                }
            }
        }
        return null;
    }
}
