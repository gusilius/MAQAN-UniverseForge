package dev.worldforge.people.mc;

import dev.worldforge.mod.Json;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * World-scoped, durable user-authored NPC templates.
 *
 * Templates are data, not Character identities. They are consumed by the existing
 * ModEntityNpcFactory and can be referenced by settlement production definitions.
 */
public final class NpcTemplateStore {
    private static final String FILE = "wf_npc_templates.json";
    private static final int MAX_TEMPLATES = 512;
    private static final int MAX_FILE_BYTES = 4 * 1024 * 1024;
    private NpcTemplateStore() {}

    public static boolean save(MinecraftServer server, String id, Map<String, Object> payload) {
        if (server == null) throw new IllegalArgumentException("server is required");
        String key = validId(id);
        Map<String, Object> clean = validatePayload(payload);
        synchronized (NpcTemplateStore.class) {
            Map<String, Object> all = read(server);
            if (!all.containsKey(key) && all.size() >= MAX_TEMPLATES)
                throw new IllegalStateException("Лимит шаблонов NPC достигнут: " + MAX_TEMPLATES);
            all.put(key, clean);
            write(server, all);
        }
        return true;
    }

    public static Map<String, Object> get(MinecraftServer server, String id) {
        if (server == null) return Map.of();
        synchronized (NpcTemplateStore.class) {
            Object raw = read(server).get(validId(id));
            if (!(raw instanceof Map<?, ?> map)) return Map.of();
            Map<String, Object> copy = new LinkedHashMap<>();
            map.forEach((key, value) -> { if (key instanceof String name) copy.put(name, value); });
            return Collections.unmodifiableMap(copy);
        }
    }

    public static List<String> ids(MinecraftServer server) {
        if (server == null) return List.of();
        synchronized (NpcTemplateStore.class) {
            return read(server).keySet().stream().sorted().toList();
        }
    }

    public static boolean delete(MinecraftServer server, String id) {
        if (server == null) return false;
        synchronized (NpcTemplateStore.class) {
            Map<String, Object> all = read(server);
            if (all.remove(validId(id)) == null) return false;
            write(server, all);
            return true;
        }
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> read(MinecraftServer server) {
        Path file = file(server);
        if (!Files.isRegularFile(file)) return new TreeMap<>();
        try {
            long size = Files.size(file);
            if (size < 2 || size > MAX_FILE_BYTES)
                throw new IllegalStateException("Некорректный размер файла шаблонов NPC: " + size);
            Object parsed = Json.parse(Files.readString(file, StandardCharsets.UTF_8));
            if (!(parsed instanceof Map<?, ?> root) || !(root.get("templates") instanceof Map<?, ?> templates))
                throw new IllegalStateException("Некорректный формат файла шаблонов NPC");
            Map<String, Object> result = new TreeMap<>();
            for (Map.Entry<?, ?> entry : templates.entrySet()) {
                if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof Map<?, ?> value))
                    continue;
                Map<String, Object> copy = new LinkedHashMap<>();
                value.forEach((key, field) -> { if (key instanceof String name) copy.put(name, field); });
                result.put(validId(id), validatePayload(copy));
            }
            if (result.size() > MAX_TEMPLATES)
                throw new IllegalStateException("Файл содержит слишком много шаблонов NPC");
            return result;
        } catch (IOException failure) {
            throw new IllegalStateException("Не удалось прочитать шаблоны NPC", failure);
        }
    }

    private static void write(MinecraftServer server, Map<String, Object> templates) {
        Path target = file(server);
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        try {
            Files.createDirectories(target.getParent());
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("version", 1);
            root.put("templates", new TreeMap<>(templates));
            try (var writer = Files.newBufferedWriter(temporary, StandardCharsets.UTF_8)) {
                Json.write(root, writer);
            }
            if (Files.size(temporary) > MAX_FILE_BYTES)
                throw new IllegalStateException("Файл шаблонов NPC превысил допустимый размер");
            try {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING,
                        StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failure) {
            try { Files.deleteIfExists(temporary); } catch (IOException ignored) {}
            throw new IllegalStateException("Не удалось сохранить шаблоны NPC", failure);
        }
    }

    private static Path file(MinecraftServer server) {
        return server.getWorldPath(LevelResource.ROOT).resolve(FILE);
    }

    private static String validId(String raw) {
        if (raw == null || !raw.matches("[a-zA-Z0-9_.:-]{1,64}"))
            throw new IllegalArgumentException("ID шаблона должен содержать 1–64 символа: латиница, цифры, _, ., :, -");
        return raw;
    }

    private static Map<String, Object> validatePayload(Map<String, Object> source) {
        if (source == null || source.size() > 32) throw new IllegalArgumentException("Некорректное содержимое шаблона NPC");
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : source.entrySet()) {
            String key = entry.getKey();
            if (key == null || !key.matches("[a-z_]{1,32}")) throw new IllegalArgumentException("Некорректное поле шаблона NPC");
            Object value = entry.getValue();
            if (!(value == null || value instanceof String || value instanceof Number
                    || value instanceof Boolean || value instanceof List<?> || value instanceof Map<?, ?>))
                throw new IllegalArgumentException("Неподдерживаемое значение шаблона: " + key);
            if (Json.write(value).length() > 16_384)
                throw new IllegalArgumentException("Поле шаблона слишком велико: " + key);
            result.put(key, value);
        }
        String entityType = String.valueOf(result.getOrDefault("entity_type", ""));
        if (!entityType.isBlank() && !entityType.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
            throw new IllegalArgumentException("Некорректный EntityType в шаблоне");
        return Collections.unmodifiableMap(result);
    }
}
