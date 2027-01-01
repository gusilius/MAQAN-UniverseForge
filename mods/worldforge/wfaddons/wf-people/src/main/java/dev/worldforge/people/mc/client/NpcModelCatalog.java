package dev.worldforge.people.mc.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.worldforge.people.mc.PeopleMod;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.server.packs.resources.SimplePreparableReloadListener;
import net.minecraft.util.profiling.ProfilerFiller;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Reloadable, data-driven catalog for custom mesh NPCs.
 *
 * This is deliberately independent of Character identity and physical entities: a profile
 * selects visuals only. The GLB GPU/runtime renderer consumes these immutable definitions
 * in a later rendering stage; vanilla/modded entities continue using their own renderers.
 */
public final class NpcModelCatalog extends SimplePreparableReloadListener<NpcModelCatalog.Prepared> {
    private static final String DIRECTORY = "models/npc";
    private static final AtomicLong GENERATION = new AtomicLong();
    private static volatile Map<String, Definition> definitions = Map.of();
    private static volatile Map<String, GlbModelLoader.Model> decodedModels = Map.of();
    /** Immutable hand-off from background resource preparation to the reload apply phase. */
    public record Prepared(Map<String, Definition> definitions, Map<String, GlbModelLoader.Model> models) {
        public Prepared {
            definitions = Collections.unmodifiableMap(new LinkedHashMap<>(definitions));
            models = Collections.unmodifiableMap(new LinkedHashMap<>(models));
        }
    }

    /** A named, reusable node group inside a GLB model, intended as a modular body component. */
    public record BodyPart(
            String slot,
            String node,
            String family,
            java.util.Set<String> requires,
            java.util.Set<String> excludes,
            ResourceLocation sourceModel,
            String attachment,
            float[] translation,
            float[] rotation,
            float[] scale
    ) {
        public String section() { return sectionForSlot(slot); }
        public BodyPart {
            slot = normalizeToken(slot);
            node = node == null ? "" : node.trim();
            family = normalizeToken(family);
            requires = normalizeTokens(requires);
            excludes = normalizeTokens(excludes);
            attachment = attachment == null || attachment.isBlank() ? "root" : normalizeToken(attachment);
            translation = safeVector(translation, new float[]{0, 0, 0}, 100.0F);
            rotation = safeVector(rotation, new float[]{0, 0, 0}, 360.0F);
            scale = safeVector(scale, new float[]{1, 1, 1}, 8.0F);
        }
        public BodyPart(String slot, String node, String family,
                        java.util.Set<String> requires, java.util.Set<String> excludes) {
            this(slot, node, family, requires, excludes, null, "root",
                    new float[]{0, 0, 0}, new float[]{0, 0, 0}, new float[]{1, 1, 1});
        }
        @Override public float[] translation() { return translation.clone(); }
        @Override public float[] rotation() { return rotation.clone(); }
        @Override public float[] scale() { return scale.clone(); }
    }

    private static float[] safeVector(float[] value, float[] fallback, float limit) {
        if (value == null || value.length != 3) return fallback.clone();
        float[] result = value.clone();
        for (int i = 0; i < 3; i++)
            if (!Float.isFinite(result[i]) || Math.abs(result[i]) > limit) return fallback.clone();
        if (fallback[0] == 1.0F && fallback[1] == 1.0F && fallback[2] == 1.0F)
            for (float component : result) if (component <= 0.0F) return fallback.clone();
        return result;
    }

    /** Maps manifest slot IDs into the six stable editor sections. */
    public static String sectionForSlot(String rawSlot) {
        String slot = normalizeToken(rawSlot);
        if (java.util.Set.of("head", "torso", "skeleton", "proportions", "body", "base").contains(slot)) return "foundation";
        if (java.util.Set.of("arms", "hands", "legs", "feet", "paws", "extra_limbs", "limbs").contains(slot)) return "limbs";
        if (java.util.Set.of("wings", "tail", "horns", "fins", "tentacles", "spikes", "features").contains(slot)) return "features";
        if (java.util.Set.of("skin", "fur", "feathers", "scales", "chitin", "stone_plates", "covering").contains(slot)) return "covering";
        if (java.util.Set.of("eyes", "ears", "mouth", "sensory_organs", "antennae", "gills", "head_parts").contains(slot)) return "head";
        if (slot.startsWith("animation.") || slot.equals("animations")) return "animations";
        return "features";
    }

    private static String normalizeToken(String value) {
        return value == null ? "" : value.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private static java.util.Set<String> normalizeTokens(java.util.Set<String> values) {
        if (values == null || values.isEmpty()) return java.util.Set.of();
        return values.stream().map(NpcModelCatalog::normalizeToken)
                .filter(value -> !value.isBlank())
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public record Definition(
            ResourceLocation id,
            ResourceLocation model,
            ResourceLocation texture,
            float scale,
            Map<String, String> animations,
            Map<String, String> tags,
            Map<String, BodyPart> bodyParts
    ) {
        public Definition {
            animations = Collections.unmodifiableMap(new LinkedHashMap<>(animations));
            tags = Collections.unmodifiableMap(new LinkedHashMap<>(tags));
            bodyParts = Collections.unmodifiableMap(new LinkedHashMap<>(bodyParts));
        }

        /** Backward-compatible constructor for manifests/tests created before tags were introduced. */
        public Definition(ResourceLocation id, ResourceLocation model, ResourceLocation texture,
                          float scale, Map<String, String> animations) {
            this(id, model, texture, scale, animations, Map.of(), Map.of());
        }

        public Definition(ResourceLocation id, ResourceLocation model, ResourceLocation texture,
                          float scale, Map<String, String> animations, Map<String, String> tags) {
            this(id, model, texture, scale, animations, tags, Map.of());
        }

        /** Convenience constructor for minimal test and programmatic profiles. */
        public Definition(ResourceLocation id, ResourceLocation model, ResourceLocation texture,
                          float scale) {
            this(id, model, texture, scale, Map.of(), Map.of(), Map.of());
        }
    }

    public static Optional<Definition> find(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? Optional.empty() : Optional.ofNullable(definitions.get(key.toString()));
    }

    public static Map<String, Definition> snapshot() {
        return definitions;
    }

    /**
     * Reports semantic animation profile problems without rejecting an otherwise valid model.
     * Missing clips are optional: callers may show diagnostics while retaining static rendering.
     */
    public static java.util.List<String> animationDiagnostics(String id) {
        Definition definition = find(id).orElse(null);
        if (definition == null) return java.util.List.of("profile_not_found");
        GlbModelLoader.Model model = decoded(id).orElse(null);
        if (model == null) return java.util.List.of("model_not_decoded");

        java.util.Map<String, String> clips = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, String> entry : definition.animations().entrySet())
            clips.put(entry.getKey().toLowerCase(java.util.Locale.ROOT), entry.getValue());

        java.util.Set<String> available = model.animations().stream()
                .map(GlbModelLoader.Animation::name)
                .filter(java.util.Objects::nonNull)
                .map(name -> name.toLowerCase(java.util.Locale.ROOT))
                .collect(java.util.stream.Collectors.toSet());

        java.util.List<String> diagnostics = new java.util.ArrayList<>();
        for (String state : java.util.List.of("idle", "walk", "work", "attack", "hurt", "death")) {
            String clip = clips.get(state);
            if (clip == null || clip.isBlank()) {
                diagnostics.add("animation_mapping_missing:" + state);
            } else if (!available.contains(clip.toLowerCase(java.util.Locale.ROOT))) {
                diagnostics.add("animation_clip_missing:" + state + "=" + clip);
            }
        }
        return java.util.List.copyOf(diagnostics);
    }

    /** Resolve a visual profile by a data-driven UI role, e.g. profession=farmer or unit=archer. */
    /**
     * Deterministically selects a tagged GLB profile for a biological phenotype.
     * A body-plan match is mandatory; remaining matching traits refine the choice.
     * Explicitly selected profiles always take precedence in the renderer.
     */
    public static Optional<String> findByBiology(String compactProfile) {
        if (compactProfile == null || compactProfile.isBlank()) return Optional.empty();
        String[] values = compactProfile.split("\\|", -1);
        if (values.length != 5 || values[0].isBlank()) return Optional.empty();
        String[] keys = {"body_plan", "covering", "locomotion", "primary_sense", "habitat"};
        Map<String, String> expected = new LinkedHashMap<>();
        for (int i = 0; i < keys.length; i++) {
            String value = values[i].trim().toLowerCase(java.util.Locale.ROOT);
            if (!value.isBlank()) expected.put(keys[i], value);
        }
        return definitions.values().stream()
                .map(definition -> Map.entry(definition, biologyScore(definition.tags(), expected)))
                .filter(entry -> entry.getValue() >= 1)
                .sorted(java.util.Comparator.<Map.Entry<Definition, Integer>>comparingInt(Map.Entry::getValue)
                        .reversed().thenComparing(entry -> entry.getKey().id().toString()))
                .map(entry -> entry.getKey().id().toString())
                .findFirst();
    }

    private static int biologyScore(Map<String, String> tags, Map<String, String> expected) {
        int score = 0;
        for (Map.Entry<String, String> trait : expected.entrySet()) {
            String tagged = tags.getOrDefault("origin." + trait.getKey(),
                    tags.getOrDefault(trait.getKey(), ""));
            if (trait.getValue().equalsIgnoreCase(tagged)) score++;
            else if (trait.getKey().equals("body_plan")) return 0;
        }
        return score;
    }

    /** Builds a safe semantic mapping from a selected model manifest when no manual mapping exists. */
    public static String animationMapping(String id) {
        Definition definition = find(id).orElse(null);
        if (definition == null || definition.animations().isEmpty()) return "";
        Map<String, String> supported = new LinkedHashMap<>();
        for (String state : java.util.List.of("idle", "walk", "run", "work", "attack",
                "attack_hit", "stun", "hurt", "death", "talk")) {
            String clip = definition.animations().get(state);
            if (clip != null && !clip.isBlank()) supported.put(state, clip);
        }
        try { return NpcAnimationMapping.serialize(supported); }
        catch (IllegalArgumentException invalid) { return ""; }
    }

    public static Optional<String> findByTag(String key, String value) {
        if (key == null || value == null || key.isBlank() || value.isBlank()) return Optional.empty();
        String expected = value.trim().toLowerCase(java.util.Locale.ROOT);
        return definitions.values().stream()
                .filter(definition -> expected.equals(
                        definition.tags().getOrDefault(key.trim().toLowerCase(java.util.Locale.ROOT), "")
                                .toLowerCase(java.util.Locale.ROOT)))
                .map(definition -> definition.id().toString())
                .sorted()
                .findFirst();
    }

    /** Finds an already decoded catalog profile whose GLB resource matches a component source. */
    public static Optional<String> findDecodedProfileByModel(ResourceLocation modelResource) {
        if (modelResource == null) return Optional.empty();
        return definitions.values().stream()
                .filter(definition -> modelResource.equals(definition.model()))
                .map(definition -> definition.id().toString())
                .filter(decodedModels::containsKey)
                .sorted().findFirst();
    }

    public static Optional<GlbModelLoader.Model> decoded(String id) {
        if (id == null || id.isBlank()) return Optional.empty();
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? Optional.empty() : Optional.ofNullable(decodedModels.get(key.toString()));
    }

    public static Map<String, GlbModelLoader.Model> decodedSnapshot() {
        return decodedModels;
    }

    public static long generation() {
        return GENERATION.get();
    }

    @Override
    protected Prepared prepare(ResourceManager manager, ProfilerFiller profiler) {
        Map<String, Definition> loaded = new LinkedHashMap<>();
        Map<ResourceLocation, Resource> manifests = manager.listResources(
                DIRECTORY, location -> location.getPath().endsWith("/model.json"));

        manifests.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .forEach(entry -> readDefinition(manager, entry.getKey(), entry.getValue(), loaded));

        Map<String, GlbModelLoader.Model> decoded = new LinkedHashMap<>();
        for (Definition definition : loaded.values()) {
            try {
                GlbModelLoader.Model model = GlbModelLoader.load(manager, definition);
                decoded.put(definition.id().toString(), model);
                PeopleMod.LOGGER.info("wf_people: decoded GLB {} ({} vertices, {} triangles, {} clips)",
                        definition.id(), model.vertexCount(), model.triangleCount(), model.animations().size());
            } catch (Exception failure) {
                PeopleMod.LOGGER.warn("wf_people: GLB decode failed for {}: {}",
                        definition.id(), failure.getMessage());
            }
        }
        return new Prepared(Collections.unmodifiableMap(loaded), Collections.unmodifiableMap(decoded));
    }

    private static void readDefinition(
            ResourceManager manager,
            ResourceLocation manifestLocation,
            Resource manifest,
            Map<String, Definition> loaded
    ) {
        try (InputStreamReader reader = new InputStreamReader(manifest.open(), StandardCharsets.UTF_8)) {
            JsonObject json = JsonParser.parseReader(reader).getAsJsonObject();
            String rawId = string(json, "id", defaultId(manifestLocation));
            ResourceLocation id = ResourceLocation.tryParse(rawId);
            if (id == null) throw new IllegalArgumentException("invalid model id: " + rawId);

            String format = string(json, "format", "gltf2");
            if (!"gltf2".equalsIgnoreCase(format))
                throw new IllegalArgumentException("unsupported format '" + format + "' (expected gltf2)");

            ResourceLocation model = resolve(manifestLocation, string(json, "model", ""));
            if (model == null || !model.getPath().toLowerCase(java.util.Locale.ROOT).endsWith(".glb"))
                throw new IllegalArgumentException("model must reference a .glb resource");
            if (manager.getResource(model).isEmpty())
                throw new IllegalArgumentException("GLB resource not found: " + model);

            ResourceLocation texture = null;
            String texturePath = string(json, "texture", "");
            if (!texturePath.isBlank()) {
                texture = resolve(manifestLocation, texturePath);
                if (texture == null || manager.getResource(texture).isEmpty())
                    throw new IllegalArgumentException("texture resource not found: " + texturePath);
            }

            float scale = json.has("scale") ? json.get("scale").getAsFloat() : 1.0F;
            if (!Float.isFinite(scale) || scale <= 0.0F || scale > 8.0F)
                throw new IllegalArgumentException("scale must be finite and in range (0, 8]");

            Map<String, String> animations = new LinkedHashMap<>();
            JsonElement rawAnimations = json.get("animations");
            if (rawAnimations != null && rawAnimations.isJsonObject()) {
                for (Map.Entry<String, JsonElement> animation : rawAnimations.getAsJsonObject().entrySet()) {
                    if (animation.getValue().isJsonPrimitive()
                            && animation.getValue().getAsJsonPrimitive().isString()) {
                        String clip = animation.getValue().getAsString().trim();
                        if (!clip.isEmpty()) animations.put(animation.getKey(), clip);
                    }
                }
            }

            Map<String, String> tags = new LinkedHashMap<>();
            JsonElement rawTags = json.get("tags");
            if (rawTags != null && rawTags.isJsonObject()) {
                for (Map.Entry<String, JsonElement> tag : rawTags.getAsJsonObject().entrySet()) {
                    if (tag.getValue().isJsonPrimitive()
                            && tag.getValue().getAsJsonPrimitive().isString()) {
                        String key = tag.getKey().trim().toLowerCase(java.util.Locale.ROOT);
                        String value = tag.getValue().getAsString().trim().toLowerCase(java.util.Locale.ROOT);
                        if (key.matches("[a-z0-9_.-]{1,32}") && value.matches("[a-z0-9_.:-]{1,64}"))
                            tags.put(key, value);
                    }
                }
            }

            Map<String, BodyPart> bodyParts = new LinkedHashMap<>();
            JsonElement rawParts = json.get("body_parts");
            if (rawParts != null && rawParts.isJsonObject()) {
                for (Map.Entry<String, JsonElement> partEntry : rawParts.getAsJsonObject().entrySet()) {
                    String slot = partEntry.getKey().trim().toLowerCase(java.util.Locale.ROOT);
                    if (!slot.matches("[a-z0-9_.-]{1,32}") || !partEntry.getValue().isJsonObject()) continue;
                    JsonObject part = partEntry.getValue().getAsJsonObject();
                    String node = string(part, "node", "");
                    String family = string(part, "family", slot);
                    String rawSource = string(part, "source_model", "");
                    ResourceLocation sourceModel = rawSource.isBlank() ? null : resolve(manifestLocation, rawSource);
                    if (node.length() > 96 || (node.isBlank() && sourceModel == null)) continue;
                    if (sourceModel != null && (!sourceModel.getPath().toLowerCase(java.util.Locale.ROOT).endsWith(".glb")
                            || manager.getResource(sourceModel).isEmpty())) {
                        PeopleMod.LOGGER.warn("wf_people: body part {} in {} references missing GLB {}",
                                slot, manifestLocation, sourceModel);
                        continue;
                    }
                    java.util.Set<String> requires = stringSet(part.getAsJsonArray("requires"));
                    java.util.Set<String> excludes = stringSet(part.getAsJsonArray("excludes"));
                    bodyParts.putIfAbsent(slot, new BodyPart(slot, node, family, requires, excludes,
                            sourceModel, string(part, "attachment", "root"),
                            vector(part.getAsJsonArray("translation"), new float[]{0, 0, 0}),
                            vector(part.getAsJsonArray("rotation"), new float[]{0, 0, 0}),
                            vector(part.getAsJsonArray("scale"), new float[]{1, 1, 1})));
                }
            }

            Definition definition = new Definition(id, model, texture, scale, animations, tags, bodyParts);
            if (loaded.putIfAbsent(id.toString(), definition) != null)
                throw new IllegalArgumentException("duplicate model id: " + id);
        } catch (Exception failure) {
            PeopleMod.LOGGER.warn("wf_people: skipped NPC model manifest {}: {}",
                    manifestLocation, failure.getMessage());
        }
    }

    private static float[] vector(JsonArray values, float[] fallback) {
        if (values == null || values.size() != 3) return fallback.clone();
        float[] result = new float[3];
        try {
            for (int i = 0; i < 3; i++) result[i] = values.get(i).getAsFloat();
        } catch (RuntimeException invalid) {
            return fallback.clone();
        }
        return safeVector(result, fallback, fallback[0] == 1.0F ? 8.0F : 360.0F);
    }

    private static java.util.Set<String> stringSet(JsonArray values) {
        if (values == null) return java.util.Set.of();
        java.util.Set<String> result = new java.util.LinkedHashSet<>();
        for (JsonElement value : values) {
            if (value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()) {
                String token = value.getAsString().trim().toLowerCase(java.util.Locale.ROOT);
                if (token.matches("[a-z0-9_.-]{1,32}")) result.add(token);
            }
        }
        return java.util.Set.copyOf(result);
    }

    /** Returns the model's modular slots in stable order for editors and providers. */
    public static Map<String, BodyPart> bodyParts(String id) {
        return find(id).map(Definition::bodyParts).orElse(Map.of());
    }

    /**
     * Checks a proposed slot selection against required/excluded slots and node availability.
     * A missing node invalidates only that part, never the complete base model.
     */
    public static java.util.List<String> validateBodyComposition(String id, Map<String, String> selectedSlots) {
        Definition definition = find(id).orElse(null);
        if (definition == null) return java.util.List.of("profile_not_found");
        if (selectedSlots == null || selectedSlots.isEmpty()) return java.util.List.of();
        GlbModelLoader.Model model = decoded(id).orElse(null);
        if (model == null) return java.util.List.of("model_not_decoded");

        java.util.Set<String> nodeNames = model.nodes().stream().map(GlbModelLoader.Node::name)
                .filter(java.util.Objects::nonNull).map(NpcModelCatalog::normalizeToken)
                .collect(java.util.stream.Collectors.toSet());
        java.util.Set<String> chosen = selectedSlots.keySet().stream()
                .map(NpcModelCatalog::normalizeToken).collect(java.util.stream.Collectors.toSet());
        java.util.List<String> diagnostics = new java.util.ArrayList<>();
        java.util.Map<String, String> nodeOwners = new java.util.LinkedHashMap<>();

        if (chosen.size() != selectedSlots.size())
            diagnostics.add("duplicate_body_slot");
        for (Map.Entry<String, String> selection : selectedSlots.entrySet()) {
            String slot = normalizeToken(selection.getKey());
            BodyPart part = definition.bodyParts().get(slot);
            if (part == null || selection.getValue() == null
                    || !part.node().equalsIgnoreCase(selection.getValue().trim())) {
                diagnostics.add("unknown_body_part:" + slot);
                continue;
            }
            String nodeKey = normalizeToken(part.node());
            if (!nodeNames.contains(nodeKey))
                diagnostics.add("body_part_node_missing:" + slot + "=" + part.node());
            String previousOwner = nodeOwners.putIfAbsent(nodeKey, slot);
            if (previousOwner != null && !previousOwner.equals(slot))
                diagnostics.add("body_part_node_reused:" + previousOwner + "+" + slot);

            for (String required : part.requires()) {
                if (!definition.bodyParts().containsKey(required))
                    diagnostics.add("body_part_requirement_unknown:" + slot + "->" + required);
                else if (!chosen.contains(required))
                    diagnostics.add("body_part_requires:" + slot + "->" + required);
            }
            for (String excluded : part.excludes()) {
                if (!definition.bodyParts().containsKey(excluded))
                    diagnostics.add("body_part_exclusion_unknown:" + slot + "->" + excluded);
                else if (chosen.contains(excluded))
                    diagnostics.add("body_part_conflict:" + slot + "->" + excluded);
            }
        }
        // Exclusions are symmetric at validation time, even if only one manifest
        // entry declares the incompatibility. This prevents order-dependent edits.
        for (String slot : chosen) {
            BodyPart part = definition.bodyParts().get(slot);
            if (part == null) continue;
            for (String other : chosen) {
                if (slot.equals(other)) continue;
                BodyPart otherPart = definition.bodyParts().get(other);
                if (otherPart != null && otherPart.excludes().contains(slot)
                        && !part.excludes().contains(other))
                    diagnostics.add("body_part_conflict:" + slot + "->" + other);
            }
        }
        return diagnostics.stream().distinct().toList();
    }

    private static String string(JsonObject json, String key, String fallback) {
        JsonElement value = json.get(key);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                ? value.getAsString().trim() : fallback;
    }

    private static String defaultId(ResourceLocation manifest) {
        String path = manifest.getPath();
        String prefix = DIRECTORY + "/";
        if (path.startsWith(prefix) && path.endsWith("/model.json"))
            path = path.substring(prefix.length(), path.length() - "/model.json".length());
        return manifest.getNamespace() + ":" + path;
    }

    private static ResourceLocation resolve(ResourceLocation manifest, String raw) {
        if (raw == null || raw.isBlank()) return null;
        ResourceLocation parsed = ResourceLocation.tryParse(raw.trim());
        if (parsed == null) return null;
        return raw.indexOf(':') >= 0
                ? parsed
                : ResourceLocation.tryBuild(manifest.getNamespace(), parsed.getPath());
    }

    @Override
    protected void apply(Prepared prepared, ResourceManager manager, ProfilerFiller profiler) {
        definitions = prepared.definitions();
        decodedModels = prepared.models();
        long generation = GENERATION.incrementAndGet();
        PeopleMod.LOGGER.info("wf_people: loaded {} NPC profiles; decoded {} GLB assets (resource generation {})",
                definitions.size(), decodedModels.size(), generation);
    }
}
