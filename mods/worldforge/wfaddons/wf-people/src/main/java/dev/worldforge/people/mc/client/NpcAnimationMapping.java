package dev.worldforge.people.mc.client;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Validated mapping from MAQAN semantic states to provider-native clips.
 *
 * Entry syntax: state=clip[@speed][@loop|@once]
 * Example: idle=Idle@0.85@loop,attack=Slash@1.2@once
 * Legacy state=clip entries remain valid.
 */
public final class NpcAnimationMapping {
    private static final Set<String> STATES = Set.of(
            "idle", "walk", "run", "work", "attack", "attack_hit", "stun", "hurt", "death", "talk");
    private NpcAnimationMapping() {}

    private static boolean safeClip(String clip) {
        if (clip == null || clip.isBlank() || clip.length() > 96
                || !clip.matches("[a-zA-Z0-9_.:/-]{1,96}") || clip.indexOf('\\') >= 0) return false;
        for (String segment : clip.split("/", -1))
            if (segment.isEmpty() || segment.equals(".") || segment.equals("..")) return false;
        return true;
    }

    public record Playback(String clip, float speed, boolean loop, int priority) {
        public Playback {
            if (!safeClip(clip)) throw new IllegalArgumentException("invalid clip identifier");
            if (!Float.isFinite(speed) || speed < 0.1F || speed > 4.0F)
                throw new IllegalArgumentException("speed must be between 0.1 and 4.0");
            priority = Math.max(0, Math.min(100, priority));
        }
    }

    /** Backward-compatible clip-only view used by provider defaults and older profiles. */
    public static Map<String, String> parse(String raw) {
        Map<String, Playback> parsed = parsePlayback(raw);
        Map<String, String> result = new LinkedHashMap<>();
        parsed.forEach((state, playback) -> result.put(state, playback.clip()));
        return Map.copyOf(result);
    }

    public static Map<String, Playback> parsePlayback(String raw) {
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("none")) return Map.of();
        if (raw.length() > 512) throw new IllegalArgumentException("animation mapping exceeds 512 characters");
        Map<String, Playback> result = new LinkedHashMap<>();
        for (String token : raw.split(",", -1)) {
            String[] pair = token.trim().split("=", 2);
            if (pair.length != 2) throw new IllegalArgumentException("expected state=clip[@speed][@loop|@once]");
            String state = pair[0].trim().toLowerCase(Locale.ROOT);
            String[] options = pair[1].trim().split("@", -1);
            if (!STATES.contains(state) || options.length < 1 || options.length > 3)
                throw new IllegalArgumentException("invalid animation state or options: " + token);
            String clip = options[0].trim();
            float speed = 1.0F;
            if (options.length >= 2 && !options[1].isBlank()) {
                try { speed = Float.parseFloat(options[1].trim()); }
                catch (NumberFormatException invalid) { throw new IllegalArgumentException("invalid speed: " + token); }
            }
            boolean loop = defaultLoop(state);
            if (options.length == 3) {
                String mode = options[2].trim().toLowerCase(Locale.ROOT);
                if (mode.equals("loop")) loop = true;
                else if (mode.equals("once")) loop = false;
                else throw new IllegalArgumentException("playback mode must be loop or once: " + token);
            }
            Playback playback;
            try { playback = new Playback(clip, speed, loop, priority(state)); }
            catch (IllegalArgumentException invalid) { throw new IllegalArgumentException(token + ": " + invalid.getMessage()); }
            if (result.putIfAbsent(state, playback) != null)
                throw new IllegalArgumentException("duplicate animation state: " + state);
        }
        return Map.copyOf(result);
    }

    public static String serialize(Map<String, String> mappings) {
        if (mappings == null || mappings.isEmpty()) return "";
        Map<String, Playback> converted = new LinkedHashMap<>();
        mappings.forEach((state, clip) -> converted.put(state,
                new Playback(clip, 1.0F, defaultLoop(state), priority(state))));
        return serializePlayback(converted);
    }

    public static String serializePlayback(Map<String, Playback> mappings) {
        if (mappings == null || mappings.isEmpty()) return "";
        return mappings.entrySet().stream().sorted(Map.Entry.comparingByKey())
                .map(entry -> entry.getKey() + "=" + entry.getValue().clip() + "@"
                        + Float.toString(entry.getValue().speed()) + "@"
                        + (entry.getValue().loop() ? "loop" : "once"))
                .collect(java.util.stream.Collectors.joining(","));
    }

    public static String resolve(String semanticState, String rawMappings) {
        return resolvePlayback(semanticState, rawMappings).map(Playback::clip).orElse("");
    }

    public static Optional<Playback> resolvePlayback(String semanticState, String rawMappings) {
        String state = semanticState == null ? "idle" : semanticState.toLowerCase(Locale.ROOT);
        return Optional.ofNullable(parsePlayback(rawMappings).get(state));
    }

    public static boolean defaultLoop(String state) {
        return switch (state == null ? "idle" : state.toLowerCase(Locale.ROOT)) {
            case "attack", "attack_hit", "stun", "hurt", "death" -> false;
            default -> true;
        };
    }

    public static int priority(String state) {
        return switch (state == null ? "idle" : state.toLowerCase(Locale.ROOT)) {
            case "death" -> 100;
            case "stun" -> 95;
            case "hurt" -> 90;
            case "attack_hit" -> 85;
            case "attack" -> 80;
            case "work", "talk" -> 40;
            case "run", "walk" -> 30;
            default -> 10;
        };
    }
}
