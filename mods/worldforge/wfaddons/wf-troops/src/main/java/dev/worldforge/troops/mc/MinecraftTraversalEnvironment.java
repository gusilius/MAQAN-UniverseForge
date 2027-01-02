package dev.worldforge.troops.mc;

import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/** Minecraft world adapter for the shared bounded 3D traversal planner. */
final class MinecraftTraversalEnvironment implements TraversalPlanner.Environment {
    private static final int MAX_GOAL_VERTICAL_SCAN = 10;
    private final Entity entity;
    private final Level level;
    private final TraversalProfile profile;
    private final double width;
    private final double height;
    private final java.util.Set<BlockPos> excluded = new java.util.HashSet<>();

    MinecraftTraversalEnvironment(Entity entity, TraversalProfile profile) {
        if (entity == null || profile == null) throw new IllegalArgumentException("Entity and profile are required");
        this.entity = entity;
        this.level = entity.level();
        this.profile = profile;
        this.width = Math.max(0.2D, entity.getBbWidth());
        this.height = Math.max(0.5D, entity.getBbHeight());
    }

    void exclude(BlockPos position) { if (position != null && excluded.size() < 12) excluded.add(position.immutable()); }

    TraversalPlanner.Result findPath(double targetX, double targetZ, int maxVisited, int horizontalHorizon) {
        int startX = net.minecraft.core.BlockPos.containing(entity.getX(), entity.getY() + 0.05D, entity.getZ()).getX();
        int startY = net.minecraft.core.BlockPos.containing(entity.getX(), entity.getY() + 0.05D, entity.getZ()).getY();
        int startZ = net.minecraft.core.BlockPos.containing(entity.getX(), entity.getY() + 0.05D, entity.getZ()).getZ();
        int goalX = (int) Math.floor(targetX);
        int goalZ = (int) Math.floor(targetZ);
        int dx = goalX - startX, dz = goalZ - startZ;
        int span = Math.max(Math.abs(dx), Math.abs(dz));
        if (span > horizontalHorizon) {
            goalX = startX + (int) Math.round(dx * (horizontalHorizon / (double) span));
            goalZ = startZ + (int) Math.round(dz * (horizontalHorizon / (double) span));
        }

        TraversalPlanner.Node start = nodeAt(startX, startY, startZ, preferredMode(startX, startY, startZ));
        if (!isSafe(start, profile)) return new TraversalPlanner.Result(List.of(), Double.POSITIVE_INFINITY, 0, false);
        TraversalPlanner.Node goal = findGoal(goalX, goalZ, startY);
        if (goal == null) return new TraversalPlanner.Result(List.of(), Double.POSITIVE_INFINITY, 0, false);
        return TraversalPlanner.findPath(this, profile, start, goal, maxVisited);
    }

    private TraversalPlanner.Node findGoal(int x, int z, int startY) {
        if (!isChunkLoaded(x, z)) return null;
        int surfaceY = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        List<TraversalPlanner.Node> candidates = new ArrayList<>();
        for (int radius = 0; radius <= 2; radius++) {
            for (int ox = -radius; ox <= radius; ox++) {
                for (int oz = -radius; oz <= radius; oz++) {
                    if (Math.max(Math.abs(ox), Math.abs(oz)) != radius) continue;
                    int cx = x + ox, cz = z + oz;
                    if (!isChunkLoaded(cx, cz)) continue;
                    int base = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, cx, cz);
                    int low = Math.max(level.getMinBuildHeight() + 1, Math.min(startY - MAX_GOAL_VERTICAL_SCAN, base - 3));
                    int high = Math.min(level.getMaxBuildHeight() - 2, Math.max(startY + MAX_GOAL_VERTICAL_SCAN, base + 3));
                    for (int y = low; y <= high; y++) {
                        TraversalPlanner.Mode mode = preferredMode(cx, y, cz);
                        TraversalPlanner.Node candidate = nodeAt(cx, y, cz, mode);
                        if (isSafe(candidate, profile)) candidates.add(candidate);
                    }
                }
            }
            if (!candidates.isEmpty()) break;
        }
        return candidates.stream().min(Comparator
                .comparingDouble((TraversalPlanner.Node n) -> horizontalDistanceSq(n.x(), n.z(), x, z))
                .thenComparingDouble(n -> Math.abs(n.y() - surfaceY))
                .thenComparingDouble(n -> Math.abs(n.y() - startY))).orElse(null);
    }

    private static double horizontalDistanceSq(int ax, int az, int bx, int bz) {
        double dx = ax - bx, dz = az - bz;
        return dx * dx + dz * dz;
    }

    private TraversalPlanner.Node nodeAt(int x, int y, int z, TraversalPlanner.Mode mode) {
        return new TraversalPlanner.Node(x, y, z, mode);
    }

    private TraversalPlanner.Mode preferredMode(int x, int y, int z) {
        BlockPos feet = new BlockPos(x, y, z);
        BlockState state = level.getBlockState(feet);
        if (profile.climb() && state.is(BlockTags.CLIMBABLE)) return TraversalPlanner.Mode.CLIMB;
        FluidState fluid = state.getFluidState();
        if (fluid.is(FluidTags.WATER)) return level.getBlockState(feet.above()).getFluidState().is(FluidTags.WATER)
                ? TraversalPlanner.Mode.DIVE : TraversalPlanner.Mode.SWIM;
        return TraversalPlanner.Mode.WALK;
    }

    @Override
    public boolean isChunkLoaded(int x, int z) {
        return level.getChunk(x >> 4, z >> 4, net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    @Override
    public boolean isSafe(TraversalPlanner.Node node, TraversalProfile capabilities) {
        if (node == null || excluded.contains(new BlockPos(node.x(), node.y(), node.z())) || !isChunkLoaded(node.x(), node.z())
                || node.y() <= level.getMinBuildHeight() || node.y() >= level.getMaxBuildHeight() - 1) return false;
        BlockPos feet = new BlockPos(node.x(), node.y(), node.z());
        BlockState feetState = level.getBlockState(feet);
        FluidState fluid = feetState.getFluidState();
        if (feetState.is(Blocks.LAVA) || fluid.is(FluidTags.LAVA)
                || feetState.is(Blocks.FIRE) || feetState.is(Blocks.SOUL_FIRE)
                || feetState.is(Blocks.CACTUS) || feetState.is(Blocks.MAGMA_BLOCK)
                || feetState.is(Blocks.CAMPFIRE) || feetState.is(Blocks.SOUL_CAMPFIRE)
                || feetState.is(Blocks.SWEET_BERRY_BUSH) || feetState.is(Blocks.POWDER_SNOW)) return false;

        AABB body = new AABB(node.x() + 0.5D - width / 2.0D, node.y(),
                node.z() + 0.5D - width / 2.0D, node.x() + 0.5D + width / 2.0D,
                node.y() + height, node.z() + 0.5D + width / 2.0D);
        if (!level.noCollision(entity, body)) return false;
        int occupiedTop = Math.min(level.getMaxBuildHeight() - 1, node.y() + (int) Math.ceil(height));
        for (int scanY = node.y(); scanY <= occupiedTop; scanY++) {
            BlockState occupied = level.getBlockState(new BlockPos(node.x(), scanY, node.z()));
            FluidState occupiedFluid = occupied.getFluidState();
            if (occupied.is(Blocks.LAVA) || occupiedFluid.is(FluidTags.LAVA)
                    || occupied.is(Blocks.FIRE) || occupied.is(Blocks.SOUL_FIRE)
                    || occupied.is(Blocks.CACTUS) || occupied.is(Blocks.MAGMA_BLOCK)
                    || occupied.is(Blocks.CAMPFIRE) || occupied.is(Blocks.SOUL_CAMPFIRE)
                    || occupied.is(Blocks.SWEET_BERRY_BUSH) || occupied.is(Blocks.POWDER_SNOW)) return false;
        }

        return switch (node.mode()) {
            case WALK, JUMP -> !feetState.getFluidState().is(FluidTags.LAVA)
                    && !level.getBlockState(feet.below()).getCollisionShape(level, feet.below()).isEmpty();
            case SWIM, DIVE -> capabilities.swim() && fluid.is(FluidTags.WATER);
            case CLIMB -> capabilities.climb() && feetState.is(BlockTags.CLIMBABLE);
            case FLY -> capabilities.fly();
        };
    }

    @Override
    public Iterable<TraversalPlanner.Edge> outgoing(TraversalPlanner.Node from, TraversalProfile capabilities) {
        List<TraversalPlanner.Edge> edges = new ArrayList<>(24);
        // Generate land transitions even when the current node is in water: amphibious
        // participants must be able to leave a river or climb onto its bank.
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx == 0 && dz == 0) continue;
                for (int dy = -(int) Math.floor(capabilities.maxSafeFall()); dy <= (int) Math.ceil(capabilities.maxStepUp()); dy++) {
                    if (dy == 0) {
                        addGroundEdge(edges, from, dx, dy, dz, TraversalPlanner.Mode.WALK, capabilities);
                    } else if (dy > 0 && dy <= 1 && capabilities.jump()) {
                        addGroundEdge(edges, from, dx, dy, dz, TraversalPlanner.Mode.JUMP, capabilities);
                    } else if (dy < 0) {
                        addGroundEdge(edges, from, dx, dy, dz, TraversalPlanner.Mode.WALK, capabilities);
                    }
                }
            }
        }
        if (capabilities.climb()) {
            addClimbEdge(edges, from, 0, 1, 0, capabilities);
            addClimbEdge(edges, from, 0, -1, 0, capabilities);
        }
        if (capabilities.swim()) {
            addFluidEdge(edges, from, 1, 0, 0, capabilities);
            addFluidEdge(edges, from, -1, 0, 0, capabilities);
            addFluidEdge(edges, from, 0, 1, 0, capabilities);
            addFluidEdge(edges, from, 0, -1, 0, capabilities);
            addFluidEdge(edges, from, 0, 0, 1, capabilities);
            addFluidEdge(edges, from, 0, 0, -1, capabilities);
        }
        return edges;
    }

    private void addGroundEdge(List<TraversalPlanner.Edge> edges, TraversalPlanner.Node from,
                               int dx, int dy, int dz, TraversalPlanner.Mode mode,
                               TraversalProfile capabilities) {
        int x = from.x() + dx, y = from.y() + dy, z = from.z() + dz;
        if (!isChunkLoaded(x, z)) return;
        TraversalPlanner.Node next = nodeAt(x, y, z, preferredMode(x, y, z));
        if (dy > 0) next = nodeAt(x, y, z, mode);
        if (!isSafe(next, capabilities) || !transitionClear(from, x, y, z, capabilities)) return;
        if (dx != 0 && dz != 0) {
            TraversalPlanner.Node sideA = nodeAt(from.x() + dx, from.y(), from.z(), TraversalPlanner.Mode.WALK);
            TraversalPlanner.Node sideB = nodeAt(from.x(), from.y(), from.z() + dz, TraversalPlanner.Mode.WALK);
            if (!isSafe(sideA, capabilities) || !isSafe(sideB, capabilities)) return;
        }
        double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
        double hazard = dy < 0 ? Math.max(0.0D, Math.abs(dy) - 1.0D) * 1.75D : 0.0D;
        edges.add(new TraversalPlanner.Edge(next, Math.max(0.1D, distance), hazard));
    }

    private boolean transitionClear(TraversalPlanner.Node from, int x, int y, int z,
                                    TraversalProfile capabilities) {
        int direction = Integer.compare(y, from.y());
        if (direction == 0) return true;
        for (int scanY = from.y() + direction; scanY != y + direction; scanY += direction) {
            if (scanY <= level.getMinBuildHeight() || scanY >= level.getMaxBuildHeight() - 1) return false;
            AABB body = new AABB(x + 0.5D - width / 2.0D, scanY,
                    z + 0.5D - width / 2.0D, x + 0.5D + width / 2.0D,
                    scanY + height, z + 0.5D + width / 2.0D);
            if (!level.noCollision(entity, body)) return false;
        }
        return true;
    }

    private void addFluidEdge(List<TraversalPlanner.Edge> edges, TraversalPlanner.Node from,
                              int dx, int dy, int dz, TraversalProfile capabilities) {
        int x = from.x() + dx, y = from.y() + dy, z = from.z() + dz;
        if (!isChunkLoaded(x, z)) return;
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.getBlockState(pos).getFluidState().is(FluidTags.WATER)) return;
        TraversalPlanner.Mode mode = level.getBlockState(pos.above()).getFluidState().is(FluidTags.WATER)
                ? TraversalPlanner.Mode.DIVE : TraversalPlanner.Mode.SWIM;
        TraversalPlanner.Node next = nodeAt(x, y, z, mode);
        if (isSafe(next, capabilities)) edges.add(new TraversalPlanner.Edge(next, Math.max(0.1D,
                Math.sqrt(dx * dx + dy * dy + dz * dz)), 0.1D));
    }

    private void addClimbEdge(List<TraversalPlanner.Edge> edges, TraversalPlanner.Node from,
                              int dx, int dy, int dz, TraversalProfile capabilities) {
        int x = from.x() + dx, y = from.y() + dy, z = from.z() + dz;
        if (!isChunkLoaded(x, z)) return;
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.getBlockState(pos).is(BlockTags.CLIMBABLE)) return;
        TraversalPlanner.Node next = nodeAt(x, y, z, TraversalPlanner.Mode.CLIMB);
        if (isSafe(next, capabilities)) edges.add(new TraversalPlanner.Edge(next, 1.0D, 0.0D));
    }
}
