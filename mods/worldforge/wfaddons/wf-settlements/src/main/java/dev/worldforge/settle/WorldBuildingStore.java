package dev.worldforge.settle;

import dev.worldforge.mod.Json;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * World-local persistence for custom building definitions.
 *
 * This is deliberately a storage/validation helper, not another runtime catalogue:
 * the returned Defs instance is published into the existing SettleMod.DEFS only
 * after the complete world source has been read successfully.
 */
public final class WorldBuildingStore {
    private WorldBuildingStore() {}

    public record Snapshot(Defs defs, List<String> raw) {}

    public static Snapshot load(List<String> baseRaw, Path customFile) throws IOException {
        Defs candidate = new Defs();
        List<String> sources = new ArrayList<>();
        if (baseRaw != null) for (String source : baseRaw) {
            if (source == null || source.isBlank()) continue;
            candidate.add(source);
            sources.add(source);
        }
        if (Files.isRegularFile(customFile)) {
            String customJson = Files.readString(customFile, StandardCharsets.UTF_8);
            Map<String, Object> buildings = readBuildings(customJson);
            for (String id : buildings.keySet()) {
                if (candidate.buildings.containsKey(id))
                    throw new IllegalArgumentException("Пользовательское здание конфликтует с базовым определением: " + id);
            }
            candidate.add(customJson);
            List<String> errors = candidate.validate().stream()
                    .filter(problem -> !problem.startsWith("Предупреждение:")).toList();
            if (!errors.isEmpty())
                throw new IllegalArgumentException("Некорректные пользовательские здания: " + String.join("; ", errors));
            sources.add(customJson);
        }
        return new Snapshot(candidate, List.copyOf(sources));
    }

    public static String merge(Path destination, String id, Map<?, ?> definition) throws IOException {
        if (id == null || !id.matches("[a-z0-9][a-z0-9_.-]{1,63}"))
            throw new IllegalArgumentException("Некорректный ID пользовательского здания: " + id);
        if (definition == null) throw new IllegalArgumentException("Определение здания отсутствует");
        Map<String, Object> buildings = new LinkedHashMap<>();
        if (Files.isRegularFile(destination)) {
            String existingJson = Files.readString(destination, StandardCharsets.UTF_8);
            buildings.putAll(readBuildings(existingJson));
        }
        if (buildings.containsKey(id))
            throw new IllegalArgumentException("ID уже сохранён в пользовательском каталоге: " + id);
        Map<String, Object> safeDefinition = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : definition.entrySet()) {
            if (!(entry.getKey() instanceof String key))
                throw new IllegalArgumentException("Поле определения здания должно иметь строковый ключ");
            safeDefinition.put(key, entry.getValue());
        }
        buildings.put(id, safeDefinition);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("buildings", buildings);
        return Json.write(root);
    }

    private static Map<String, Object> readBuildings(String json) {
        Object parsed = Json.parse(json);
        if (!(parsed instanceof Map<?, ?> root) || !(root.get("buildings") instanceof Map<?, ?> rawBuildings))
            throw new IllegalArgumentException("custom_buildings.json должен содержать объект buildings");
        Map<String, Object> buildings = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rawBuildings.entrySet()) {
            if (!(entry.getKey() instanceof String id) || !id.matches("[a-z0-9][a-z0-9_.-]{1,63}"))
                throw new IllegalArgumentException("Некорректный ID в custom_buildings.json: " + entry.getKey());
            if (!(entry.getValue() instanceof Map<?, ?>))
                throw new IllegalArgumentException("Определение здания должно быть объектом: " + id);
            buildings.put(id, entry.getValue());
        }
        return buildings;
    }

    public static void writeAtomically(Path destination, String json) throws IOException {
        Files.createDirectories(destination.getParent());
        Path temporary = destination.resolveSibling(destination.getFileName() + ".tmp");
        try {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            try (FileChannel channel = FileChannel.open(temporary, StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) channel.write(buffer);
                channel.force(true);
            }
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException failure) {
            try { Files.deleteIfExists(temporary); }
            catch (IOException cleanup) { failure.addSuppressed(cleanup); }
            throw failure;
        }
    }
}
