package dev.worldforge.mod.client;

import dev.worldforge.mod.MapSync;
import dev.worldforge.mod.PoliticalMapBootstrap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.resources.ResourceLocation;

import java.util.HashMap;
import java.util.Map;

/**
 * Persistent political-atlas preview for ordinary Minecraft dimensions without
 * an authored WorldForge map package. Explored 64x64-block tiles are retained in
 * world coordinates and assembled into one growing raster. No chunks are loaded
 * or requested by this class.
 */
public final class ClientWorldMapBootstrap {
    private static final int TILE_BLOCKS = 64;
    private static final int TILE_PIXELS = 32;
    private static final double BLOCKS_PER_PIXEL = 2.0;
    private static final int MAX_ATLAS_PIXELS = 4 * 1024 * 1024;
    private static final int FOG = 0xFF111B27;
    private static final int REFRESH_INTERVAL = 40;

    private static final class ExploredTile {
        final int[] terrain = new int[TILE_PIXELS * TILE_PIXELS];
        final boolean[] land = new boolean[TILE_PIXELS * TILE_PIXELS];
        final boolean[] known = new boolean[TILE_PIXELS * TILE_PIXELS];
        ExploredTile() { java.util.Arrays.fill(terrain, FOG); }
    }

    private static final Map<Long, ExploredTile> EXPLORED = new HashMap<>();
    private static String dimension = "";
    private static int centerX = Integer.MIN_VALUE;
    private static int centerZ = Integer.MIN_VALUE;
    private static int refreshTicks;
    private static int lastAtlasMinX = Integer.MIN_VALUE;
    private static int lastAtlasMinZ = Integer.MIN_VALUE;
    private static int lastAtlasMaxX = Integer.MIN_VALUE;
    private static int lastAtlasMaxZ = Integer.MIN_VALUE;

    private ClientWorldMapBootstrap() {}

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    public static void ensure() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        if (ClientState.state != null && !ClientState.localWorldSnapshot) return;

        String currentDimension = mc.level.dimension().location().toString();
        if (!currentDimension.equals(dimension)) {
            EXPLORED.clear();
            dimension = currentDimension;
            centerX = centerZ = Integer.MIN_VALUE;
            lastAtlasMinX = lastAtlasMinZ = lastAtlasMaxX = lastAtlasMaxZ = Integer.MIN_VALUE;
            ClientState.state = null;
            ClientState.terrain = null;
            ClientState.localWorldSnapshot = false;
        }

        int anchorX = Math.floorDiv(mc.player.blockPosition().getX(), TILE_BLOCKS);
        int anchorZ = Math.floorDiv(mc.player.blockPosition().getZ(), TILE_BLOCKS);
        boolean moved = anchorX != centerX || anchorZ != centerZ;
        if (!moved && ++refreshTicks < REFRESH_INTERVAL) return;
        refreshTicks = 0;
        centerX = anchorX;
        centerZ = anchorZ;

        long tileKey = key(anchorX, anchorZ);
        ExploredTile tile = EXPLORED.computeIfAbsent(tileKey, ignored -> new ExploredTile());
        boolean tileChanged = sampleLoadedTile(mc, anchorX, anchorZ, tile);
        if (!tileChanged && !moved && ClientState.state != null) return;

        int minX = anchorX, maxX = anchorX, minZ = anchorZ, maxZ = anchorZ;
        for (long packed : EXPLORED.keySet()) {
            int tx = (int) (packed >> 32), tz = (int) packed;
            minX = Math.min(minX, tx); maxX = Math.max(maxX, tx);
            minZ = Math.min(minZ, tz); maxZ = Math.max(maxZ, tz);
        }
        int tilesWide = maxX - minX + 1, tilesHigh = maxZ - minZ + 1;
        long pixels = (long) tilesWide * TILE_PIXELS * tilesHigh * TILE_PIXELS;
        // Keep the accumulated atlas intact rather than silently dropping old discoveries.
        if (pixels > MAX_ATLAS_PIXELS) return;

        int width = tilesWide * TILE_PIXELS, height = tilesHigh * TILE_PIXELS;
        int[] terrain = new int[width * height];
        boolean[] land = new boolean[width * height];
        java.util.Arrays.fill(terrain, FOG);
        for (Map.Entry<Long, ExploredTile> entry : EXPLORED.entrySet()) {
            int tx = (int) (entry.getKey() >> 32), tz = (int) (long) entry.getKey();
            int dx = (tx - minX) * TILE_PIXELS, dz = (tz - minZ) * TILE_PIXELS;
            ExploredTile source = entry.getValue();
            for (int z = 0; z < TILE_PIXELS; z++) {
                int src = z * TILE_PIXELS, dst = (dz + z) * width + dx;
                System.arraycopy(source.terrain, src, terrain, dst, TILE_PIXELS);
                System.arraycopy(source.land, src, land, dst, TILE_PIXELS);
            }
        }

        MapSync.State snapshot = new MapSync.State();
        snapshot.name = "local:" + currentDimension;
        snapshot.version = ClientState.revision + 1;
        snapshot.w = width;
        snapshot.h = height;
        snapshot.bpp = BLOCKS_PER_PIXEL;
        snapshot.seaLevel = mc.level.getSeaLevel();
        snapshot.minY = mc.level.getMinBuildHeight();
        snapshot.maxY = mc.level.getMaxBuildHeight();
        snapshot.titles = PoliticalMapBootstrap.generate(width, height, BLOCKS_PER_PIXEL, land);

        ClientState.state = snapshot;
        ClientState.terrain = terrain;
        ClientState.terrainHash = "";
        ClientState.markers = new dev.worldforge.mod.Markers();
        ClientState.actions = java.util.List.of();
        ClientState.localWorldSnapshot = true;
        // These are the world coordinates at the geographic center of the atlas.
        ClientState.localWorldOriginX = (minX * TILE_BLOCKS) + width * BLOCKS_PER_PIXEL * 0.5;
        ClientState.localWorldOriginZ = (minZ * TILE_BLOCKS) + height * BLOCKS_PER_PIXEL * 0.5;
        ClientState.revision++;
        lastAtlasMinX = minX; lastAtlasMinZ = minZ;
        lastAtlasMaxX = maxX; lastAtlasMaxZ = maxZ;
    }

    private static boolean sampleLoadedTile(Minecraft mc, int tileX, int tileZ, ExploredTile tile) {
        boolean changed = false;
        int originX = tileX * TILE_BLOCKS;
        int originZ = tileZ * TILE_BLOCKS;
        for (int z = 0; z < TILE_PIXELS; z++) {
            for (int x = 0; x < TILE_PIXELS; x++) {
                int worldX = originX + x * 2 + 1;
                int worldZ = originZ + z * 2 + 1;
                if (!mc.level.hasChunk(worldX >> 4, worldZ >> 4)) continue;
                int index = z * TILE_PIXELS + x;
                int surfaceY = mc.level.getHeight(Heightmap.Types.WORLD_SURFACE, worldX, worldZ);
                BlockPos surface = new BlockPos(worldX,
                        Math.max(mc.level.getMinBuildHeight(), surfaceY - 1), worldZ);
                FluidState fluid = mc.level.getFluidState(surface);
                ResourceLocation biomeKey = mc.level.getBiome(surface).unwrapKey()
                        .map(key -> key.location()).orElse(null);
                String biome = biomeKey == null ? "" : biomeKey.getPath();
                boolean oceanBiome = biome.contains("ocean") || biome.equals("river");
                boolean isLand = !fluid.is(FluidTags.WATER) && !oceanBiome
                        && surfaceY > mc.level.getSeaLevel();
                int color;
                if (!isLand) color = biome.contains("frozen") ? 0xFF9DBBCB : 0xFF315E83;
                else if (surfaceY > mc.level.getSeaLevel() + 80) color = 0xFF8D8A83;
                else if (surfaceY > mc.level.getSeaLevel() + 42) color = 0xFF9C987B;
                else if (biome.contains("desert") || biome.contains("badlands") || biome.contains("beach")) color = 0xFFC6AD72;
                else if (biome.contains("forest") || biome.contains("jungle") || biome.contains("taiga")) color = 0xFF47744C;
                else if (biome.contains("snow") || biome.contains("ice")) color = 0xFFCBD5D6;
                else color = 0xFF8EA66B;
                if (!tile.known[index] || tile.terrain[index] != color || tile.land[index] != isLand) {
                    tile.known[index] = true;
                    tile.terrain[index] = color;
                    tile.land[index] = isLand;
                    changed = true;
                }
            }
        }
        return changed;
    }
}
