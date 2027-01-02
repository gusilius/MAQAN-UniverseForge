package dev.worldforge.people.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.people.mc.CharacterProfileNet;
import net.minecraft.client.Minecraft;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Client-only read model. Cache keys are physical UUIDs; data is discarded on world disconnect. */
public final class ClientProfileCache {
    private static final Map<UUID, Map<String, Object>> PROFILES = new ConcurrentHashMap<>();
    private static final Set<UUID> REQUESTED = ConcurrentHashMap.newKeySet();
    private static final Map<String, Map<String, Object>> BY_GLOBAL_ID = new ConcurrentHashMap<>();
    private static final Set<String> REQUESTED_GLOBAL = ConcurrentHashMap.newKeySet();
    private static final Map<UUID, Long> LAST_REQUEST = new ConcurrentHashMap<>();
    private static final Map<String, Long> LAST_GLOBAL_REQUEST = new ConcurrentHashMap<>();

    private ClientProfileCache() { }

    public static void accept(String payload) {
        if (payload == null || payload.length() > 64_000) return;
        try {
            Object parsed = Json.parse(payload);
            if (!(parsed instanceof Map<?, ?> raw) || !(raw.get("version") instanceof Number version)
                    || version.intValue() != 1) return;
            Object id = raw.get("entityUuid");
            String rawUuid = id == null ? "" : String.valueOf(id);
            UUID uuid = rawUuid.isBlank() ? null : UUID.fromString(rawUuid);
            Map<String, Object> copy = new LinkedHashMap<>();
            for (String key : List.of("globalId", "name", "profession", "culture", "traits", "age", "entityType", "visualProfile", "animationMapping", "role", "behaviorProfile", "level",
                    "attributes", "skills", "abilities", "equipment", "combatStats", "morphWeights"))
                if (raw.containsKey(key)) copy.put(key, raw.get(key));
            Map<String, Object> immutable = Collections.unmodifiableMap(copy);
            if (uuid != null) {
                PROFILES.put(uuid, immutable);
                REQUESTED.remove(uuid);
            }
            Object global = immutable.get("globalId");
            if (global instanceof String globalId && !globalId.isBlank()) {
                BY_GLOBAL_ID.put(globalId, immutable);
                REQUESTED_GLOBAL.remove(globalId);
            }
        } catch (RuntimeException malformed) {
            // A malformed or legacy payload never replaces a previously valid cache entry.
        }
    }

    public static void request(UUID uuid) {
        if (uuid == null) return;
        var mc = Minecraft.getInstance();
        if (mc.getConnection() == null || mc.level == null) return;
        long tick = mc.level.getGameTime();
        Long last = LAST_REQUEST.get(uuid);
        if (PROFILES.containsKey(uuid) && last != null && tick - last < 40L) return;
        if (REQUESTED.contains(uuid)) {
            if (last == null || tick - last < 40L) return;
            REQUESTED.remove(uuid);
        }
        if (!REQUESTED.add(uuid)) return;
        LAST_REQUEST.put(uuid, tick);
        CharacterProfileNet.request(uuid);
    }

    public static void requestGlobal(String globalId) {
        if (globalId == null || globalId.isBlank()) return;
        var mc = Minecraft.getInstance();
        if (mc.getConnection() == null || mc.level == null) return;
        long tick = mc.level.getGameTime();
        Long last = LAST_GLOBAL_REQUEST.get(globalId);
        if (BY_GLOBAL_ID.containsKey(globalId) && last != null && tick - last < 40L) return;
        if (REQUESTED_GLOBAL.contains(globalId)) {
            if (last == null || tick - last < 40L) return;
            REQUESTED_GLOBAL.remove(globalId);
        }
        if (!REQUESTED_GLOBAL.add(globalId)) return;
        LAST_GLOBAL_REQUEST.put(globalId, tick);
        CharacterProfileNet.requestGlobal(globalId);
    }

    public static Map<String, Object> getGlobal(String globalId) {
        return globalId == null ? Map.of() : BY_GLOBAL_ID.getOrDefault(globalId, Map.of());
    }

    public static Map<String, Object> get(UUID uuid) {
        return uuid == null ? Map.of() : PROFILES.getOrDefault(uuid, Map.of());
    }

    public static String text(UUID uuid, String key) {
        Object value = get(uuid).get(key);
        return value == null ? "" : String.valueOf(value);
    }

    public static int number(UUID uuid, String mapKey, String key) {
        Object raw = get(uuid).get(mapKey);
        if (raw instanceof Map<?, ?> map && map.get(key) instanceof Number number) return number.intValue();
        return 0;
    }

    public static void clear() {
        PROFILES.clear();
        REQUESTED.clear();
        BY_GLOBAL_ID.clear();
        REQUESTED_GLOBAL.clear();
        LAST_REQUEST.clear();
        LAST_GLOBAL_REQUEST.clear();
    }
}
