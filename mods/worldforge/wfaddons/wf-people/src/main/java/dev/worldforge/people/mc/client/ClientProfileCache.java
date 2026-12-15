package dev.worldforge.people.mc.client;

import dev.worldforge.mod.Json;
import net.minecraft.client.Minecraft;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** Client-only read model. Cache keys are physical UUIDs; data is discarded on world disconnect. */
public final class ClientProfileCache {
    private static final Map<UUID, Map<String, Object>> PROFILES = new ConcurrentHashMap<>();
    private static final Set<UUID> REQUESTED = ConcurrentHashMap.newKeySet();

    private ClientProfileCache() { }

    public static void accept(String payload) {
        if (payload == null || payload.length() > 64_000) return;
        try {
            Object parsed = Json.parse(payload);
            if (!(parsed instanceof Map<?, ?> raw) || !(raw.get("version") instanceof Number version)
                    || version.intValue() != 1) return;
            Object id = raw.get("entityUuid");
            UUID uuid = UUID.fromString(String.valueOf(id));
            Map<String, Object> copy = new LinkedHashMap<>();
            for (String key : List.of("globalId", "name", "profession", "visualProfile", "level",
                    "attributes", "skills", "abilities", "equipment"))
                if (raw.containsKey(key)) copy.put(key, raw.get(key));
            PROFILES.put(uuid, Collections.unmodifiableMap(copy));
            REQUESTED.remove(uuid);
        } catch (RuntimeException malformed) {
            // A malformed or legacy payload never replaces a previously valid cache entry.
        }
    }

    public static void request(UUID uuid) {
        if (uuid == null || PROFILES.containsKey(uuid) || !REQUESTED.add(uuid)) return;
        var mc = Minecraft.getInstance();
        if (mc.getConnection() == null) { REQUESTED.remove(uuid); return; }
        CharacterProfileNet.request(uuid);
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
    }
}
