package dev.worldforge.mod.client;

import dev.worldforge.mod.MapSync;
import dev.worldforge.mod.PoliticalMapBootstrap;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.FluidState;

import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Builds the local political-atlas fallback from chunks already loaded by the
 * client. It never requests chunks. Sampling is incremental and bounded per tick;
 * the atlas raster is rebuilt only after a batch, never from the render method.
 */
public final class ClientWorldMapBootstrap {
    private static final int CHUNK_PIXELS = 8;       // one sample per 2x2 blocks
    private static final double BLOCKS_PER_PIXEL = 2.0;
    private static final int MAX_ATLAS_PIXELS = 4 * 1024 * 1024;
    private static final int FOG = 0xFF111B27;
    private static final int SCAN_INTERVAL = 10;
    private static final int COMPOSE_INTERVAL = 20;
    private static final int MAX_CHUNKS_PER_TICK = 6;

    private static final class ExploredChunk {
        final int[] terrain = new int[CHUNK_PIXELS * CHUNK_PIXELS];
        final boolean[] land = new boolean[CHUNK_PIXELS * CHUNK_PIXELS];
        final boolean[] known = new boolean[CHUNK_PIXELS * CHUNK_PIXELS];
        ExploredChunk() { Arrays.fill(terrain, FOG); }
        boolean complete() {
            for (boolean value : known) if (!value) return false;
            return true;
        }
    }

    private static final Map<Long, ExploredChunk> EXPLORED = new LinkedHashMap<>();
    private static final Set<Long> QUEUED = new HashSet<>();
    private static final Set<Long> DIRTY_CHUNKS = new HashSet<>();
    private static final ArrayDeque<Long> PENDING = new ArrayDeque<>();
    private static String dimension = "";
    private static int atlasMinChunkX, atlasMinChunkZ, atlasChunksWide, atlasChunksHigh;
    private static int[] atlasTerrain;
    private static boolean[] atlasLand;
    private static int scanTicks, composeTicks;
    private static boolean dirty;
    private static boolean storeLoading;
    private static boolean storeLoaded;
    private static final java.util.List<ClientPoliticalExplorationStore.ChunkRecord> pendingStoreWrites = new java.util.ArrayList<>();

    private ClientWorldMapBootstrap() {}

    private static long key(int x, int z) {
        return ((long) x << 32) ^ (z & 0xffffffffL);
    }

    private static int chunkX(long key) { return (int) (key >> 32); }
    private static int chunkZ(long key) { return (int) key; }

    /** Called from MapScreen.tick, never once per rendered frame. */
    public static void ensure() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        if (ClientState.state != null && !ClientState.localWorldSnapshot) return;

        String currentDimension = worldIdentity(mc) + "|" + mc.level.dimension().location();
        if (!currentDimension.equals(dimension)) {
            EXPLORED.clear();
            QUEUED.clear();
            DIRTY_CHUNKS.clear();
            PENDING.clear();
            atlasTerrain = null;
            atlasLand = null;
            atlasChunksWide = atlasChunksHigh = 0;
            dimension = currentDimension;
            scanTicks = composeTicks = 0;
            dirty = false;
            storeLoading = true;
            storeLoaded = false;
            pendingStoreWrites.clear();
            ClientState.state = null;
            ClientPoliticalExplorationStore.load(currentDimension).whenComplete((records, error) ->
                    mc.execute(() -> {
                        if (!currentDimension.equals(dimension)) return;
                        if (error == null && records != null) for (ClientPoliticalExplorationStore.ChunkRecord record : records) {
                            long packed = key(record.chunkX(), record.chunkZ());
                            int[] colors = record.terrain();
                            ExploredChunk restored = new ExploredChunk();
                            long landMask = record.landMask();
                            for (int i = 0; i < CHUNK_PIXELS * CHUNK_PIXELS; i++) {
                                restored.known[i] = true;
                                restored.terrain[i] = colors[i];
                                restored.land[i] = (landMask & (1L << i)) != 0;
                            }
                            EXPLORED.putIfAbsent(packed, restored);
                        }
                        storeLoading = false;
                        storeLoaded = true;
                        dirty = !EXPLORED.isEmpty();
                    }));
            ClientState.terrain = null;
            ClientState.localWorldSnapshot = false;
        }

        if (!storeLoaded) return;
        if (++scanTicks >= SCAN_INTERVAL) {
            scanTicks = 0;
            enqueueLoadedChunks(mc);
        }

        int processed = 0;
        while (processed < MAX_CHUNKS_PER_TICK && !PENDING.isEmpty()) {
            long packed = PENDING.removeFirst();
            QUEUED.remove(packed);
            int cx = chunkX(packed), cz = chunkZ(packed);
            if (!mc.level.hasChunk(cx, cz)) continue;
            ExploredChunk chunk = EXPLORED.computeIfAbsent(packed, ignored -> new ExploredChunk());
            if (sampleLoadedChunk(mc, cx, cz, chunk)) {
                dirty = true;
                DIRTY_CHUNKS.add(packed);
                if (chunk.complete()) {
                    int[] colors = chunk.terrain.clone();
                    long landMask = 0L;
                    for (int i = 0; i < chunk.land.length; i++) if (chunk.land[i]) landMask |= 1L << i;
                    pendingStoreWrites.add(new ClientPoliticalExplorationStore.ChunkRecord(cx, cz, colors, landMask));
                }
            }
            processed++;
        }

        if (!pendingStoreWrites.isEmpty()) {
            ClientPoliticalExplorationStore.append(dimension, java.util.List.copyOf(pendingStoreWrites));
            pendingStoreWrites.clear();
        }
        // Coalesce a discovery burst into one atlas publication. Rebuilding the
        // political hierarchy while the loaded-chunk queue is still draining caused
        // repeated full-raster work and visible frame-time spikes.
        if (dirty && PENDING.isEmpty() && ++composeTicks >= COMPOSE_INTERVAL) {
            composeTicks = 0;
            publishAtlas(mc);
        }
    }

    /**
     * Queue every currently loaded chunk within the user's configured view distance.
     * hasChunk() is a non-loading presence check; no getChunk(create=true) calls.
     */
    private static void enqueueLoadedChunks(Minecraft mc) {
        int radius = Math.max(2, mc.options.renderDistance().get() + 1);
        int playerChunkX = mc.player.chunkPosition().x;
        int playerChunkZ = mc.player.chunkPosition().z;
        for (int cz = playerChunkZ - radius; cz <= playerChunkZ + radius; cz++) {
            for (int cx = playerChunkX - radius; cx <= playerChunkX + radius; cx++) {
                long packed = key(cx, cz);
                ExploredChunk known = EXPLORED.get(packed);
                if (known != null && known.complete()) continue;
                if (!mc.level.hasChunk(cx, cz)) continue;
                if (QUEUED.add(packed)) PENDING.addLast(packed);
            }
        }
    }

    private static boolean sampleLoadedChunk(Minecraft mc, int chunkX, int chunkZ, ExploredChunk tile) {
        boolean changed = false;
        int originX = chunkX << 4;
        int originZ = chunkZ << 4;
        for (int z = 0; z < CHUNK_PIXELS; z++) {
            for (int x = 0; x < CHUNK_PIXELS; x++) {
                int index = z * CHUNK_PIXELS + x;
                if (tile.known[index]) continue;
                int worldX = originX + x * 2 + 1;
                int worldZ = originZ + z * 2 + 1;
                int surfaceY = mc.level.getHeight(Heightmap.Types.WORLD_SURFACE, worldX, worldZ);
                BlockPos surface = new BlockPos(worldX,
                        Math.max(mc.level.getMinBuildHeight(), surfaceY - 1), worldZ);
                FluidState fluid = mc.level.getFluidState(surface);
                ResourceLocation biomeKey = mc.level.getBiome(surface).unwrapKey()
                        .map(key -> key.location()).orElse(null);
                String biome = biomeKey == null ? "" : biomeKey.getPath();
                boolean oceanBiome = biome.contains("ocean") || biome.equals("river") || biome.equals("lake");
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
                tile.known[index] = true;
                tile.terrain[index] = color;
                tile.land[index] = isLand;
                changed = true;
            }
        }
        return changed;
    }

    private static String worldIdentity(Minecraft mc) {
        try {
            if (mc.getSingleplayerServer() != null) {
                return "single:" + mc.getSingleplayerServer()
                        .getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                        .toAbsolutePath().normalize();
            }
            if (mc.getCurrentServer() != null && mc.getCurrentServer().ip != null)
                return "server:" + mc.getCurrentServer().ip.trim().toLowerCase(java.util.Locale.ROOT);
        } catch (RuntimeException ignored) { }
        return "session:" + mc.getUser().getName();
    }

    private static void copyChunk(ExploredChunk source, int[] terrain, boolean[] land,
                                  int width, int dx, int dz) {
        for (int z = 0; z < CHUNK_PIXELS; z++) {
            int src = z * CHUNK_PIXELS, dst = (dz + z) * width + dx;
            System.arraycopy(source.terrain, src, terrain, dst, CHUNK_PIXELS);
            System.arraycopy(source.land, src, land, dst, CHUNK_PIXELS);
        }
    }

    private static void publishAtlas(Minecraft mc) {
        if (EXPLORED.isEmpty()) { dirty = false; return; }
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
        int maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (long packed : EXPLORED.keySet()) {
            int x = chunkX(packed), z = chunkZ(packed);
            minX = Math.min(minX, x); maxX = Math.max(maxX, x);
            minZ = Math.min(minZ, z); maxZ = Math.max(maxZ, z);
        }
        int chunksWide = maxX - minX + 1, chunksHigh = maxZ - minZ + 1;
        long pixelCount = (long) chunksWide * CHUNK_PIXELS * chunksHigh * CHUNK_PIXELS;
        if (pixelCount > MAX_ATLAS_PIXELS) return;

        int width = chunksWide * CHUNK_PIXELS, height = chunksHigh * CHUNK_PIXELS;
        boolean resized = atlasTerrain == null || atlasLand == null
                || minX != atlasMinChunkX || minZ != atlasMinChunkZ
                || chunksWide != atlasChunksWide || chunksHigh != atlasChunksHigh;
        boolean politicalTopologyChanged = resized;
        if (resized) {
            atlasTerrain = new int[width * height];
            atlasLand = new boolean[width * height];
            Arrays.fill(atlasTerrain, FOG);
            for (Map.Entry<Long, ExploredChunk> entry : EXPLORED.entrySet()) {
                int dx = (chunkX(entry.getKey()) - minX) * CHUNK_PIXELS;
                int dz = (chunkZ(entry.getKey()) - minZ) * CHUNK_PIXELS;
                copyChunk(entry.getValue(), atlasTerrain, atlasLand, width, dx, dz);
            }
            atlasMinChunkX = minX;
            atlasMinChunkZ = minZ;
            atlasChunksWide = chunksWide;
            atlasChunksHigh = chunksHigh;
        } else if (!DIRTY_CHUNKS.isEmpty()) {
            // Bounds did not move: patch only changed 8x8 chunk tiles.
            for (long packed : DIRTY_CHUNKS) {
                ExploredChunk source = EXPLORED.get(packed);
                if (source == null) continue;
                int dx = (chunkX(packed) - minX) * CHUNK_PIXELS;
                int dz = (chunkZ(packed) - minZ) * CHUNK_PIXELS;
                for (int z = 0; z < CHUNK_PIXELS; z++) {
                    int src = z * CHUNK_PIXELS, dst = (dz + z) * width + dx;
                    for (int x = 0; x < CHUNK_PIXELS; x++) {
                        if (atlasLand[dst + x] != source.land[src + x]) politicalTopologyChanged = true;
                        atlasTerrain[dst + x] = source.terrain[src + x];
                        atlasLand[dst + x] = source.land[src + x];
                    }
                }
            }
        }
        DIRTY_CHUNKS.clear();

        MapSync.State snapshot = new MapSync.State();
        snapshot.name = "local:" + dimension;
        snapshot.version = ClientState.revision + 1;
        snapshot.w = width;
        snapshot.h = height;
        snapshot.bpp = BLOCKS_PER_PIXEL;
        snapshot.seaLevel = mc.level.getSeaLevel();
        snapshot.minY = mc.level.getMinBuildHeight();
        snapshot.maxY = mc.level.getMaxBuildHeight();
        snapshot.titles = politicalTopologyChanged || ClientState.state == null
                ? PoliticalMapBootstrap.generate(width, height, BLOCKS_PER_PIXEL, atlasLand)
                : ClientState.state.titles;

        ClientState.state = snapshot;
        ClientState.terrain = atlasTerrain;
        ClientState.terrainHash = "";
        ClientState.markers = new dev.worldforge.mod.Markers();
        ClientState.actions = java.util.List.of();
        ClientState.localWorldSnapshot = true;
        ClientState.localWorldOriginX = (minX << 4) + width * BLOCKS_PER_PIXEL * 0.5;
        ClientState.localWorldOriginZ = (minZ << 4) + height * BLOCKS_PER_PIXEL * 0.5;
        ClientState.revision++;
        dirty = false;
    }
}
