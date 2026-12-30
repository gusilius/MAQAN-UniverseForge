package dev.worldforge.people.mc.client;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Small, bounded semantic-to-native animation map stored inside the canonical Character props.
 * Syntax: idle=Idle,walk=Walk,run=Run,work=Work,attack=Attack,hurt=Hurt,death=Death
 */
public final class NpcAnimationMapping {
    private static final Set<String> STATES = Set.of("idle", "walk", "run", "work", "attack", "hurt", "death", "talk");
    private NpcAnimationMapping() {}

    public static Map<String, String> parse(String raw) {
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("none")) return Map.of();
        if (raw.length() > 512) throw new IllegalArgumentException("animation mapping exceeds 512 characters");
        Map<String, String> result = new LinkedHashMap<>();
        for (String token : raw.split(",", -1)) {
            String[] pair = token.trim().split("=", 2);
            if (pair.length != 2) throw new IllegalArgumentException("expected state=clip");
            String state = pair[0].trim().toLowerCase(Locale.ROOT);
            String clip = pair[1].trim();
            if (!STATES.contains(state) || !clip.matches("[a-zA-Z0-9_.:/-]{1,96}")
                    || result.putIfAbsent(state, clip) != null)
                throw new IllegalArgumentException("invalid or duplicate animation mapping: " + token);
        }
        return Map.copyOf(result);
    }

    public static String serialize(Map<String, String> mappings) {
        if (mappings == null || mappings.isEmpty()) return "";
        return mappings.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue())
                .collect(java.util.stream.Collectors.joining(","));
    }

    public static String resolve(String semanticState, String rawMappings) {
        String state = semanticState == null ? "idle" : semanticState.toLowerCase(Locale.ROOT);
        return parse(rawMappings).getOrDefault(state, "");
    }
}
