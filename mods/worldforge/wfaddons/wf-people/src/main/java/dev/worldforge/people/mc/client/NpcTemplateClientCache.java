package dev.worldforge.people.mc.client;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Read-only client projection of server-owned NPC templates. */
public final class NpcTemplateClientCache {
    private static volatile List<String> ids = List.of();
    private static final Map<String, Map<String, String>> templates = new ConcurrentHashMap<>();
    private NpcTemplateClientCache() { }

    public static void accept(List<String> nextIds, String id, String entityType, String profession,
                              String role, String profile, String attributes, String abilities,
                              String skills, String equipment, String combatStats) {
        ids = nextIds == null ? List.of() : nextIds.stream().filter(value -> value != null && !value.isBlank())
                .distinct().sorted().toList();
        if (id != null && !id.isBlank()) {
            Map<String, String> payload = new java.util.LinkedHashMap<>();
            payload.put("entity_type", entityType);
            payload.put("profession", profession);
            payload.put("role", role);
            payload.put("profile", profile);
            payload.put("attributes", attributes);
            payload.put("abilities", abilities);
            payload.put("skills", skills);
            payload.put("equipment", equipment);
            payload.put("combat_stats", combatStats);
            templates.put(id, Map.copyOf(payload));
        }
        templates.keySet().retainAll(ids);
    }

    public static List<String> ids() { return ids; }
    public static Map<String, String> get(String id) { return templates.getOrDefault(id, Map.of()); }
    public static void clear() { ids = List.of(); templates.clear(); }
}
