package dev.worldforge.mod.client;

import net.minecraft.client.Minecraft;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Append-only local exploration journal for the political atlas.
 *
 * Each fully sampled chunk is written once. The file is independent per dimension,
 * tolerates a truncated final record, and avoids rewriting the entire exploration
 * history when the player discovers another area.
 */
public final class ClientPoliticalExplorationStore {
    private static final int MAGIC = 0x57465041; // WFPA
    private static final int VERSION = 1;
    private static final int PIXELS = 64;
    private static final ExecutorService IO = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "WorldForge-PoliticalAtlas-IO");
        thread.setDaemon(true);
        return thread;
    });

    public record ChunkRecord(int chunkX, int chunkZ, int[] terrain, long landMask) {
        public ChunkRecord {
            if (terrain == null || terrain.length != PIXELS)
                throw new IllegalArgumentException("political atlas chunk must contain 64 colors");
            terrain = terrain.clone();
        }
        @Override public int[] terrain() { return terrain.clone(); }
    }

    private ClientPoliticalExplorationStore() {}

    private static Path file(String worldKey) {
        // World keys may contain absolute save paths or server addresses. Keep the
        // on-disk name short and Windows-safe while preserving stable per-world scope.
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(worldKey.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder key = new StringBuilder(32);
            for (int i = 0; i < 16; i++) key.append(String.format(java.util.Locale.ROOT, "%02x", digest[i]));
            return Minecraft.getInstance().gameDirectory.toPath().resolve("config")
                    .resolve("maqan").resolve("political-atlas").resolve(key + ".bin");
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    public static CompletableFuture<List<ChunkRecord>> load(String dimension) {
        return CompletableFuture.supplyAsync(() -> {
            Path path = file(dimension);
            if (!Files.isRegularFile(path)) return List.of();
            List<ChunkRecord> records = new ArrayList<>();
            final long recordBytes = 4L + 4L + 8L + PIXELS * 4L;
            try (java.io.RandomAccessFile in = new java.io.RandomAccessFile(path.toFile(), "rw")) {
                if (in.length() < 8L || in.readInt() != MAGIC || in.readInt() != VERSION) {
                    System.err.println("[WorldForge] Political atlas journal has an invalid header: " + path);
                    return List.of();
                }
                long lastGood = 8L;
                while (in.getFilePointer() + recordBytes <= in.length()) {
                    int x = in.readInt(), z = in.readInt();
                    long land = in.readLong();
                    int[] colors = new int[PIXELS];
                    for (int i = 0; i < PIXELS; i++) colors[i] = in.readInt();
                    records.add(new ChunkRecord(x, z, colors, land));
                    lastGood = in.getFilePointer();
                }
                // A power loss may leave a partial final record. Truncate it before
                // future appends, otherwise every subsequent record becomes unreadable.
                if (lastGood != in.length()) {
                    in.setLength(lastGood);
                    System.err.println("[WorldForge] Truncated incomplete political atlas journal tail: " + path);
                }
            } catch (Exception error) {
                System.err.println("[WorldForge] Political atlas journal read failed: " + error.getMessage());
            }
            return List.copyOf(records);
        }, IO);
    }

    public static void append(String dimension, List<ChunkRecord> records) {
        if (dimension == null || dimension.isBlank() || records == null || records.isEmpty()) return;
        List<ChunkRecord> immutable = List.copyOf(records);
        IO.execute(() -> {
            Path path = file(dimension);
            try {
                Files.createDirectories(path.getParent());
                boolean fresh = !Files.exists(path) || Files.size(path) == 0L;
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(
                        Files.newOutputStream(path, StandardOpenOption.CREATE, StandardOpenOption.APPEND)))) {
                    if (fresh) { out.writeInt(MAGIC); out.writeInt(VERSION); }
                    for (ChunkRecord record : immutable) {
                        out.writeInt(record.chunkX());
                        out.writeInt(record.chunkZ());
                        out.writeLong(record.landMask());
                        for (int color : record.terrain) out.writeInt(color);
                    }
                }
            } catch (Exception error) {
                System.err.println("[WorldForge] Political atlas journal write failed: " + error.getMessage());
            }
        });
    }
}
