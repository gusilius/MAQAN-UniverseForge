package dev.maqan.platform.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.DataInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.prefs.Preferences;

/**
 * The single owner of MAQAN interface skins. layout.json is the source of
 * truth for texture names and 1368x760 logical rectangles.
 */
public final class ThemeManager {
    public static final int REFERENCE_WIDTH = 1368;
    public static final int REFERENCE_HEIGHT = 760;
    private static final String[] BUILTIN_THEMES = {"royal", "iron", "grim", "elf"};
    private static String[] availableThemes = BUILTIN_THEMES.clone();
    private static final String[] FRAME_ELEMENTS = {"top", "lcol", "rcol", "mm", "cor"};
    private static final String[] CHROME_ELEMENTS = {"top", "lcol", "rcol", "mm", "bot", "cor", "lp", "rp"};
    private static final String[] ALL_ELEMENTS = {"top", "lcol", "lp", "rp", "rcol", "mm", "bot", "cor", "lw", "rw"};
    private static final Map<String, Texture> TEXTURES = new LinkedHashMap<>();
    /** Canonical Ork RTS command console; the older Ork console is no longer used. */
    private static Texture ORK_CONSOLE;
    private static final Map<String, int[]> RECTANGLES = new LinkedHashMap<>();
    /** Optional per-element texture fitting; absent entries retain legacy stretching. */
    private static final Map<String, String> TEXTURE_MODES = new LinkedHashMap<>();
    /** [x,y,width,height] command-card hitboxes in reference-viewport coordinates. */
    private static final Map<String, int[][]> RTS_BUTTONS = new LinkedHashMap<>();
    /** Validated resource-pack command card for the active optional faction skin. */
    private static String RTS_COMMAND_CARD_JSON = "";
    private static String selectedTheme = "royal";
    private static String fallbackTheme = "royal";
    private static float sourceScale = 1.6F;
    private static int windowBorderPixels = 48;
    private static int selectedAccent = 0xFFD7B56D;
    private static boolean initialized;
    private static boolean preferenceLoaded;
    private static boolean manifestValid;

    private record Texture(ResourceLocation location, int width, int height) { }

    private ThemeManager() { }

    public static synchronized void initialize() {
        if (initialized) return;
        Preferences prefs = Preferences.userNodeForPackage(PlatformShellScreen.class).node("workspace");
        if (!preferenceLoaded) {
            selectedTheme = prefs.get("theme", "");
            preferenceLoaded = true;
        }
        loadSelectedTheme();
    }

    private static void loadSelectedTheme() {
        initialized = true;
        manifestValid = false;
        TEXTURES.clear();
        ORK_CONSOLE = null;
        RECTANGLES.clear();
        TEXTURE_MODES.clear();
        RTS_BUTTONS.clear();
        RTS_COMMAND_CARD_JSON = "";
        try {
            Minecraft mc = Minecraft.getInstance();
            Resource manifest = mc.getResourceManager()
                    .getResource(new ResourceLocation("maqan", "gui/builtin_layout.json"))
                    .orElseThrow(() -> new IllegalStateException("Missing assets/maqan/gui/builtin_layout.json"));
            JsonObject root;
            try (InputStreamReader reader = new InputStreamReader(manifest.open(), StandardCharsets.UTF_8)) {
                root = JsonParser.parseReader(reader).getAsJsonObject();
            }

            if (root.get("schemaVersion").getAsInt() != 2)
                throw new IllegalStateException("Unsupported MAQAN layout schema");
            JsonObject viewport = root.getAsJsonObject("referenceViewport");
            if (viewport == null || viewport.get("width").getAsInt() != REFERENCE_WIDTH
                    || viewport.get("height").getAsInt() != REFERENCE_HEIGHT)
                throw new IllegalStateException("Expected 1368x760 reference viewport");
            sourceScale = root.has("sourceScale") ? root.get("sourceScale").getAsFloat() : 1.6F;
            if (!Float.isFinite(sourceScale) || sourceScale < 0.5F || sourceScale > 4.0F)
                throw new IllegalStateException("Invalid texture sourceScale");
            if (root.has("windowBorderPixels")) {
                windowBorderPixels = root.get("windowBorderPixels").getAsInt();
                if (windowBorderPixels < 8 || windowBorderPixels > 160)
                    throw new IllegalStateException("Invalid nine-slice border");
            }

            JsonObject names = root.getAsJsonObject("textureNames");
            JsonObject skins = root.getAsJsonObject("skins");
            if (skins == null || skins.size() == 0)
                throw new IllegalStateException("Layout manifest contains no skins");

            // Legacy Warcraft packs shipped a complete assets/maqan/gui/layout.json.
            // The built-in catalog is now loaded from builtin_layout.json, so that
            // legacy file can safely be interpreted as an additive source instead
            // of replacing the four shipped MAQAN themes.
            Optional<Resource> legacyLayout = mc.getResourceManager()
                    .getResource(new ResourceLocation("maqan", "gui/layout.json"));
            if (legacyLayout.isPresent()) {
                try (InputStreamReader legacyReader = new InputStreamReader(
                        legacyLayout.get().open(), StandardCharsets.UTF_8)) {
                    JsonObject legacyRoot = JsonParser.parseReader(legacyReader).getAsJsonObject();
                    JsonObject legacySkins = legacyRoot.getAsJsonObject("skins");
                    if (legacySkins != null) {
                        for (Map.Entry<String, com.google.gson.JsonElement> skinEntry : legacySkins.entrySet()) {
                            String id = normalizeId(skinEntry.getKey());
                            if (id.isEmpty() || !id.equals(skinEntry.getKey()) || skins.has(id)) continue;
                            skins.add(id, skinEntry.getValue().deepCopy());
                        }
                    }
                } catch (Exception legacyError) {
                    System.err.println("[MAQAN] Ignoring legacy layout extension: " + legacyError.getMessage());
                }
            }

            // Optional resource-pack extensions live beside, not on top of,
            // the built-in layout.json. This keeps the four shipped MAQAN
            // themes available while allowing any pack to add its own skins.
            for (Map.Entry<ResourceLocation, Resource> extension
                    : mc.getResourceManager().listResources("gui/skins",
                    id -> id.getPath().endsWith(".json")).entrySet()) {
                try (InputStreamReader extensionReader = new InputStreamReader(
                        extension.getValue().open(), StandardCharsets.UTF_8)) {
                    JsonObject extensionRoot = JsonParser.parseReader(extensionReader).getAsJsonObject();
                    if (!extensionRoot.has("schemaVersion")
                            || extensionRoot.get("schemaVersion").getAsInt() != 2)
                        throw new IllegalStateException("Unsupported skin extension schema");
                    JsonObject extensionViewport = extensionRoot.getAsJsonObject("referenceViewport");
                    if (extensionViewport == null
                            || extensionViewport.get("width").getAsInt() != REFERENCE_WIDTH
                            || extensionViewport.get("height").getAsInt() != REFERENCE_HEIGHT)
                        throw new IllegalStateException("Invalid skin extension viewport");
                    JsonObject extensionSkins = extensionRoot.getAsJsonObject("skins");
                    if (extensionSkins == null || extensionSkins.size() == 0)
                        throw new IllegalStateException("Empty skin extension");
                    for (Map.Entry<String, com.google.gson.JsonElement> skinEntry : extensionSkins.entrySet()) {
                        String id = normalizeId(skinEntry.getKey());
                        if (id.isEmpty() || !id.equals(skinEntry.getKey()) || skins.has(id))
                            throw new IllegalStateException("Invalid or duplicate extension theme id: " + skinEntry.getKey());
                        skins.add(id, skinEntry.getValue().deepCopy());
                    }
                } catch (Exception extensionError) {
                    // A malformed optional pack must not disable the shipped MAQAN skins.
                    System.err.println("[MAQAN] Ignoring skin extension " + extension.getKey()
                            + ": " + extensionError.getMessage());
                }
            }

            // The Warcraft faction archive also exists in a legacy, folder-only
            // form (gui/human, gui/orc, gui/undead, gui/nightelf) without a
            // per-pack manifest. Discover complete folders and apply one shared
            // Human/royal geometry template; the four shipped themes are never
            // replaced and are never inferred from these optional folders.
            discoverLegacyFactionSkins(mc.getResourceManager(), skins, names);

            // Keep the shipped catalogue first, then append resource-pack themes
            // in stable order. A pack can add themes without replacing built-ins.
            java.util.ArrayList<String> discoveredThemes = new java.util.ArrayList<>();
            for (String builtin : BUILTIN_THEMES) if (skins.has(builtin)) discoveredThemes.add(builtin);
            java.util.ArrayList<String> additionalThemes = new java.util.ArrayList<>();
            for (Map.Entry<String, com.google.gson.JsonElement> entry : skins.entrySet()) {
                String id = normalizeId(entry.getKey());
                if (id.isEmpty() || !id.equals(entry.getKey()) || !entry.getValue().isJsonObject()) {
                    System.err.println("[MAQAN] Ignoring invalid theme entry: " + entry.getKey());
                    continue;
                }
                if (!discoveredThemes.contains(id)) additionalThemes.add(id);
            }
            java.util.Collections.sort(additionalThemes);
            discoveredThemes.addAll(additionalThemes);
            if (discoveredThemes.isEmpty()) throw new IllegalStateException("No valid interface themes found");
            availableThemes = discoveredThemes.toArray(String[]::new);
            String requestedDefault = root.has("defaultTheme")
                    ? normalizeId(root.get("defaultTheme").getAsString()) : availableThemes[0];
            fallbackTheme = isSupported(requestedDefault) ? requestedDefault : availableThemes[0];
            if (!isSupported(selectedTheme)) selectedTheme = fallbackTheme;

            // Validate each theme independently. One broken optional resource-pack
            // skin must never make the built-in themes disappear.
            java.util.ArrayList<String> validThemes = new java.util.ArrayList<>();
            for (String theme : availableThemes) {
                try {
                    JsonObject skin = skins.getAsJsonObject(theme);
                    JsonObject skinNames = skin.has("textureNames") ? skin.getAsJsonObject("textureNames") : names;
                    if (skinNames == null) throw new IllegalStateException("Missing textureNames");
                    for (String element : ALL_ELEMENTS) {
                        if (!skinNames.has(element) || skinNames.get(element).getAsString().isBlank())
                            throw new IllegalStateException("Missing " + element + " texture name");
                    }
                    for (String element : CHROME_ELEMENTS) validateRectangle(skin, theme, element);
                    // Validate optional command-slot geometry per skin. A malformed
                    // third-party theme must be skipped without disabling the four
                    // built-in MAQAN themes or the currently selected valid skin.
                    loadRtsButtonLayout(skin);
                    validateCommandCard(skin);
                    if (skin.has("sourceScale")) {
                        float skinScale = skin.get("sourceScale").getAsFloat();
                        if (!Float.isFinite(skinScale) || skinScale < 0.5F || skinScale > 4.0F)
                            throw new IllegalStateException("Invalid skin sourceScale");
                    }
                    if (skin.has("windowBorderPixels")) {
                        int skinBorder = skin.get("windowBorderPixels").getAsInt();
                        if (skinBorder < 8 || skinBorder > 160)
                            throw new IllegalStateException("Invalid skin nine-slice border");
                    }
                    // Do not advertise a theme that has no actual artwork. Validate
                    // all layers at resource reload time, not only after the user selects it.
                    String namespace = skin.has("textureNamespace")
                            ? skin.get("textureNamespace").getAsString() : "maqan";
                    String basePath = skin.has("textureBasePath")
                            ? skin.get("textureBasePath").getAsString()
                            : "textures/gui/" + theme + "/";
                    if (basePath.startsWith("/") || basePath.contains("..")
                            || !(basePath.startsWith("textures/") || basePath.startsWith("gui/")))
                        throw new IllegalStateException("Invalid textureBasePath");
                    for (String element : ALL_ELEMENTS) {
                        ResourceLocation textureId = resolveThemeTexture(mc.getResourceManager(), namespace,
                                basePath, theme, skinNames.get(element).getAsString());
                        Resource textureResource = mc.getResourceManager().getResource(textureId)
                                .orElseThrow(() -> new IllegalStateException("Missing texture " + textureId));
                        try (InputStream textureStream = textureResource.open()) {
                            pngDimensions(textureStream);
                        }
                    }
                    validThemes.add(theme);
                } catch (Exception invalidSkin) {
                    System.err.println("[MAQAN] Ignoring invalid theme " + theme + ": " + invalidSkin.getMessage());
                }
            }
            RTS_BUTTONS.clear();
            availableThemes = validThemes.toArray(String[]::new);
            if (availableThemes.length == 0) throw new IllegalStateException("No valid interface themes found");
            // A previously selected optional theme may have been removed or become
            // invalid after a pack reload. Fall back without disturbing built-ins.
            if (!isSupported(selectedTheme)) selectedTheme = availableThemes[0];
            if (!isSupported(fallbackTheme)) fallbackTheme = availableThemes[0];

            JsonObject activeSkin = skins.getAsJsonObject(selectedTheme);
            loadRtsButtonLayout(activeSkin);
            RTS_COMMAND_CARD_JSON = activeSkin.has("commandCard")
                    ? activeSkin.getAsJsonObject("commandCard").toString() : "";
            selectedAccent = activeSkin.has("accent")
                    ? parseAccent(activeSkin.get("accent").getAsString()) : 0xFFD7B56D;
            if (activeSkin.has("sourceScale")) sourceScale = activeSkin.get("sourceScale").getAsFloat();
            if (activeSkin.has("windowBorderPixels")) windowBorderPixels = activeSkin.get("windowBorderPixels").getAsInt();
            for (String element : CHROME_ELEMENTS) RECTANGLES.put(element, rectangle(activeSkin, element));
            loadTextureModes(activeSkin);
            JsonObject activeNames = activeSkin.has("textureNames")
                    ? activeSkin.getAsJsonObject("textureNames") : names;
            String textureNamespace = activeSkin.has("textureNamespace")
                    ? activeSkin.get("textureNamespace").getAsString() : "maqan";
            String textureBasePath = activeSkin.has("textureBasePath")
                    ? activeSkin.get("textureBasePath").getAsString()
                    : "textures/gui/" + selectedTheme + "/";
            if (textureBasePath.startsWith("/") || textureBasePath.contains("..")
                    || !(textureBasePath.startsWith("textures/") || textureBasePath.startsWith("gui/")))
                throw new IllegalStateException("Invalid textureBasePath for theme " + selectedTheme);
            loadAllTextures(mc, activeNames, selectedTheme, textureNamespace, textureBasePath);
            loadOrkConsole(mc.getResourceManager());
            manifestValid = true;
        } catch (Exception error) {
            TEXTURES.clear();
            RECTANGLES.clear();
            RTS_BUTTONS.clear();
            RTS_COMMAND_CARD_JSON = "";
            System.err.println("[MAQAN] Theme loading failed; retaining safe UI fallback: " + error.getMessage());
        }
    }

    /**
     * Ork is the canonical live RTS command console for every faction theme.
     * Its 2039x446 source artwork is fitted into the manifest bottom viewport
     * without distortion; all hitboxes are mapped from the same source pixels.
     */
    private static void loadOrkConsole(ResourceManager manager) {
        ResourceLocation location = new ResourceLocation("maqan", "textures/gui/rts/panels/ork.png");
        Optional<Resource> resource = manager.getResource(location);
        if (resource.isEmpty()) return;
        try (InputStream stream = resource.get().open()) {
            int[] dimensions = pngDimensions(stream);
            ORK_CONSOLE = new Texture(location, dimensions[0], dimensions[1]);
        } catch (Exception invalidOrkArtwork) {
            ORK_CONSOLE = null;
            System.err.println("[MAQAN] Ork RTS console unavailable; using theme console fallback: "
                    + invalidOrkArtwork.getMessage());
        }
    }

    /** True when the canonical Ork command console has loaded successfully. */
    public static synchronized boolean usesOrkConsole() {
        initialize();
        return ORK_CONSOLE != null;
    }

    private static void loadTextureModes(JsonObject skin) {
        TEXTURE_MODES.clear();
        JsonObject modes = skin.getAsJsonObject("textureModes");
        // Faction packs are optional skins, so their minimap and console must not
        // inherit the old built-in stretch behavior when a legacy manifest omits
        // explicit fitting metadata. Built-in themes remain byte-for-byte visual.
        if (!java.util.Arrays.asList(BUILTIN_THEMES).contains(selectedTheme)) {
            TEXTURE_MODES.put("mm", "contain");
            TEXTURE_MODES.put("bot", "nine_slice");
        }
        if (modes == null) return;
        for (Map.Entry<String, com.google.gson.JsonElement> entry : modes.entrySet()) {
            String element = entry.getKey();
            String mode = entry.getValue().getAsString().toLowerCase(Locale.ROOT);
            if (!java.util.Arrays.asList(ALL_ELEMENTS).contains(element)
                    || !("stretch".equals(mode) || "contain".equals(mode) || "cover".equals(mode) || "nine_slice".equals(mode)))
                throw new IllegalStateException("Invalid textureModes entry: " + element + "=" + mode);
            TEXTURE_MODES.put(element, mode);
        }
    }

    private static void loadRtsButtonLayout(JsonObject skin) {
        RTS_BUTTONS.clear();
        JsonObject groups = skin.getAsJsonObject("rtsButtons");
        // Geometry is optional: legacy MAQAN skins keep their proven native hitboxes.
        // A resource pack opts into manifest-driven placement by supplying all groups.
        if (groups == null) return;
        for (String group : new String[]{"formations", "commands", "groups"}) {
            JsonArray entries = groups.getAsJsonArray(group);
            if (entries == null || entries.size() == 0)
                throw new IllegalStateException("Missing rtsButtons/" + group);
            int expected = "formations".equals(group) ? 9 : 10;
            if (entries.size() != expected)
                throw new IllegalStateException("Expected " + expected + " rtsButtons/" + group);
            int[][] parsed = new int[entries.size()][4];
            for (int i = 0; i < entries.size(); i++) {
                JsonArray rect = entries.get(i).getAsJsonArray();
                if (rect == null || rect.size() != 4)
                    throw new IllegalStateException("Invalid rtsButtons/" + group + "[" + i + "]");
                int x=rect.get(0).getAsInt(), y=rect.get(1).getAsInt();
                int w=rect.get(2).getAsInt(), h=rect.get(3).getAsInt();
                if (x < 0 || y < 0 || w < 1 || h < 1 || x+w > REFERENCE_WIDTH || y+h > REFERENCE_HEIGHT)
                    throw new IllegalStateException("Out-of-range " + group + "[" + i + "]");
                parsed[i] = new int[]{x,y,w,h};
            }
            RTS_BUTTONS.put(group, parsed);
        }
    }

    /** Exact screen rectangle occupied by the proportion-preserving Ork artwork. */
    private static int[] orkConsoleArtworkBounds(int width, int height) {
        if (width <= 0 || height <= 0) return new int[]{0,0,0,0};
        int[] bot = RECTANGLES.get("bot");
        if (bot == null) return new int[]{0,0,0,0};
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float ox = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float oy = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        int x = Math.round(ox + bot[0] * scale), y = Math.round(oy + bot[1] * scale);
        int w = Math.max(1, Math.round((bot[2] - bot[0]) * scale));
        int h = Math.max(1, Math.round((bot[3] - bot[1]) * scale));
        if (ORK_CONSOLE == null) return new int[]{x,y,w,h};
        float fit = Math.min(w / (float) ORK_CONSOLE.width(), h / (float) ORK_CONSOLE.height());
        int drawW = Math.max(1, Math.round(ORK_CONSOLE.width() * fit));
        int drawH = Math.max(1, Math.round(ORK_CONSOLE.height() * fit));
        return new int[]{x + (w - drawW) / 2, y + (h - drawH) / 2, drawW, drawH};
    }

    /**
     * Ork console geometry is authored in source-image pixels (2039x446).
     * Hit rectangles use the exact fitted artwork bounds returned by the renderer.
     */
    public static synchronized int[] rtsWolfDockButtonBounds(int width, int height, String group, int index) {
        initialize();
        if (!manifestValid || ORK_CONSOLE == null || width <= 0 || height <= 0 || index < 0)
            return new int[]{0,0,0,0};
        if (!"commands".equals(group) || index >= 12 || index == 6)
            return new int[]{0,0,0,0};
        int col = index % 4, row = index / 4;
        // Top: sword / stop / shield / move. Middle: build / repair / empty / page.
        // Bottom is left-to-right pickaxe / shovel / axe / hammer.
        int sx = 1564 + col * 96;
        int sy = 126 + row * 96;
        int[] art = orkConsoleArtworkBounds(width, height);
        if (art[2] <= 0 || art[3] <= 0) return new int[]{0,0,0,0};
        int x = Math.round(art[0] + sx / 2039.0F * art[2]);
        int y = Math.round(art[1] + sy / 446.0F * art[3]);
        int w = Math.max(1, Math.round(88 / 2039.0F * art[2]));
        int h = Math.max(1, Math.round(84 / 446.0F * art[3]));
        return new int[]{x,y,w,h};
    }

    /** The same manifest rectangle drives both drawing and mouse hit-testing. */
    public static synchronized int[] rtsDockButtonBounds(int width, int height, String group, int index) {
        initialize();
        int[][] entries = RTS_BUTTONS.get(group);
        if (!manifestValid || entries == null || index < 0 || index >= entries.length || width <= 0 || height <= 0)
            return new int[]{0,0,0,0};
        int[] rect=entries[index];
        float scale=Math.min(width/(float)REFERENCE_WIDTH,height/(float)REFERENCE_HEIGHT);
        float ox=(width-REFERENCE_WIDTH*scale)*0.5F, oy=(height-REFERENCE_HEIGHT*scale)*0.5F;
        int x=Math.round(ox+rect[0]*scale), y=Math.round(oy+rect[1]*scale);
        int w=Math.max(1,Math.round(rect[2]*scale)), h=Math.max(1,Math.round(rect[3]*scale));
        return new int[]{x,y,w,h};
    }


    /**
     * Validate the resource-pack-owned Warcraft command card. Geometry and
     * presentation are data; action IDs are deliberately restricted to the
     * existing RTS command handlers in wf-troops.
     */
    private static void validateCommandCard(JsonObject skin) {
        if (!skin.has("commandCard")) return;
        JsonObject card = skin.getAsJsonObject("commandCard");
        if (card == null || !card.has("version") || card.get("version").getAsInt() != 1)
            throw new IllegalStateException("Unsupported commandCard version");
        JsonArray slots = card.getAsJsonArray("slots");
        if (slots == null || slots.size() < 1 || slots.size() > 12)
            throw new IllegalStateException("commandCard must contain 1..12 slots");
        java.util.Set<String> actions = java.util.Set.of(
                "attack", "defend", "stop", "move", "repair", "page", "empty", "chop", "build", "mine", "clear");
        for (int i = 0; i < slots.size(); i++) {
            JsonObject slot = slots.get(i).getAsJsonObject();
            if (slot == null) throw new IllegalStateException("Invalid commandCard slot " + i);
            int x = slot.get("x").getAsInt(), y = slot.get("y").getAsInt();
            int w = slot.get("w").getAsInt(), h = slot.get("h").getAsInt();
            if (x < 0 || y < 0 || w < 16 || h < 16
                    || x + w > REFERENCE_WIDTH || y + h > REFERENCE_HEIGHT)
                throw new IllegalStateException("Out-of-range commandCard slot " + i);
            String action = slot.get("action").getAsString();
            String icon = slot.get("icon").getAsString();
            if (!actions.contains(action))
                throw new IllegalStateException("Unsupported commandCard action: " + action);
            if (!icon.matches("[a-z0-9_./-]{1,96}") || icon.contains(".."))
                throw new IllegalStateException("Invalid commandCard icon: " + icon);
            if (!slot.has("label") || slot.get("label").getAsString().isBlank()
                    || !slot.has("tooltip") || slot.get("tooltip").getAsString().isBlank())
                throw new IllegalStateException("commandCard slot needs label and tooltip");
            if (slot.has("selectedWhen")) {
                String state = slot.get("selectedWhen").getAsString();
                if (!java.util.Set.of("work_chop", "build", "work_mine", "work_clear").contains(state))
                    throw new IllegalStateException("Unsupported commandCard selectedWhen: " + state);
            }
            if (slot.has("enabledWhen")) {
                String state = slot.get("enabledWhen").getAsString();
                if (!java.util.Set.of("always", "selection", "workers").contains(state))
                    throw new IllegalStateException("Unsupported commandCard enabledWhen: " + state);
            }
        }
    }

    /** JSON descriptor consumed by the RTS screen; empty for the four legacy built-ins. */
    public static synchronized String rtsCommandCardJson() {
        initialize();
        return RTS_COMMAND_CARD_JSON;
    }

    /** Scaled command-card slot bounds. The same manifest coordinates drive draw and hit-test. */
    public static synchronized int[] rtsCommandCardBounds(int width, int height, int index) {
        initialize();
        if (!manifestValid || width <= 0 || height <= 0 || RTS_COMMAND_CARD_JSON.isBlank())
            return new int[]{0, 0, 0, 0};
        try {
            JsonArray slots = JsonParser.parseString(RTS_COMMAND_CARD_JSON).getAsJsonObject().getAsJsonArray("slots");
            if (index < 0 || index >= slots.size()) return new int[]{0, 0, 0, 0};
            JsonObject slot = slots.get(index).getAsJsonObject();
            int[] rect = {slot.get("x").getAsInt(), slot.get("y").getAsInt(),
                    slot.get("w").getAsInt(), slot.get("h").getAsInt()};
            float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
            float ox = (width - REFERENCE_WIDTH * scale) * 0.5F;
            float oy = (height - REFERENCE_HEIGHT * scale) * 0.5F;
            return new int[]{Math.round(ox + rect[0] * scale), Math.round(oy + rect[1] * scale),
                    Math.max(1, Math.round(rect[2] * scale)), Math.max(1, Math.round(rect[3] * scale))};
        } catch (RuntimeException malformed) {
            return new int[]{0, 0, 0, 0};
        }
    }

    private static void validateRectangle(JsonObject skin, String theme, String element) {
        JsonArray rect = skin.getAsJsonArray(element);
        if (rect == null || rect.size() != 4) throw new IllegalStateException("Invalid " + theme + "/" + element + " rectangle");
        int x1 = rect.get(0).getAsInt(), y1 = rect.get(1).getAsInt();
        int x2 = rect.get(2).getAsInt(), y2 = rect.get(3).getAsInt();
        if (x1 < 0 || y1 < 0 || x2 <= x1 || y2 <= y1 || x2 > REFERENCE_WIDTH || y2 > REFERENCE_HEIGHT)
            throw new IllegalStateException("Out-of-range " + theme + "/" + element + " rectangle");
    }

    private static int[] rectangle(JsonObject skin, String element) {
        JsonArray rect = skin.getAsJsonArray(element);
        return new int[] {rect.get(0).getAsInt(), rect.get(1).getAsInt(),
                rect.get(2).getAsInt(), rect.get(3).getAsInt()};
    }

    private static void discoverLegacyFactionSkins(ResourceManager manager,
                                                    JsonObject skins, JsonObject textureNames) {
        if (textureNames == null) return;
        Map<String, String> folders = Map.of(
                "human", "human", "orc", "orc",
                "undead", "undead", "nightelf", "nightelf");
        java.util.LinkedHashMap<String, String> discovered = new java.util.LinkedHashMap<>();
        for (Map.Entry<ResourceLocation, Resource> entry : manager.listResources("",
                id -> id.getPath().endsWith("/top_bar.png")).entrySet()) {
            String path = entry.getKey().getPath();
            for (Map.Entry<String, String> faction : folders.entrySet()) {
                String id = faction.getKey();
                String legacy = "gui/" + faction.getValue() + "/";
                String modern = "textures/gui/" + faction.getValue() + "/";
                if (path.equals(legacy + "top_bar.png")) discovered.putIfAbsent(id, legacy);
                else if (path.equals(modern + "top_bar.png")) discovered.putIfAbsent(id, modern);
            }
        }
        String templateId = skins.has("human") ? "human" : "royal";
        if (!skins.has(templateId) || !skins.get(templateId).isJsonObject()) return;
        JsonObject template = skins.getAsJsonObject(templateId);
        for (Map.Entry<String, String> faction : discovered.entrySet()) {
            String id = faction.getKey();
            if (skins.has(id)) continue;
            boolean complete = true;
            for (String element : ALL_ELEMENTS) {
                if (!textureNames.has(element)) { complete = false; break; }
                String candidate = faction.getValue() + textureNames.get(element).getAsString();
                try {
                    if (manager.getResource(new ResourceLocation("maqan", candidate)).isEmpty()) {
                        complete = false;
                        break;
                    }
                } catch (RuntimeException invalidPath) {
                    complete = false;
                    break;
                }
            }
            if (!complete) continue;
            JsonObject skin = template.deepCopy();
            skin.add("textureNames", textureNames.deepCopy());
            skin.addProperty("textureNamespace", "maqan");
            skin.addProperty("textureBasePath", faction.getValue());
            skins.add(id, skin);
        }
    }

    private static void loadAllTextures(Minecraft mc, JsonObject names, String theme) throws Exception {
        loadAllTextures(mc, names, theme, "maqan", "textures/gui/" + theme + "/");
    }

    private static void loadAllTextures(Minecraft mc, JsonObject names, String theme,
                                        String textureNamespace, String textureBasePath) throws Exception {
        for (String element : ALL_ELEMENTS) {
            String filename = names.get(element).getAsString();
            ResourceLocation location = resolveThemeTexture(mc.getResourceManager(), textureNamespace,
                    textureBasePath, theme, filename);
            Resource resource = mc.getResourceManager().getResource(location)
                    .orElseThrow(() -> new IllegalStateException("Missing theme texture " + location));
            int[] dimensions;
            try (InputStream stream = resource.open()) {
                dimensions = pngDimensions(stream);
            }
            TEXTURES.put(element, new Texture(location, dimensions[0], dimensions[1]));
        }
    }

    /**
     * Resolve both the current texture-root format and the original
     * MAQAN-Warcraft-Faction-Interfaces archive layout. The latter stored
     * faction PNGs under assets/maqan/gui/Human|Orc|Undead|NightElf instead
     * of the conventional assets/maqan/textures/gui/<theme> directory.
     */
    private static ResourceLocation resolveThemeTexture(ResourceManager manager, String namespace,
                                                          String basePath, String theme, String filename) {
        java.util.LinkedHashSet<String> candidates = new java.util.LinkedHashSet<>();
        candidates.add(basePath + filename);
        if (basePath.equals("textures/gui/" + theme + "/")) {
            String factionFolder = switch (theme.toLowerCase(Locale.ROOT).replace("_", "").replace("-", "")) {
                case "human" -> "human";
                case "orc" -> "orc";
                case "undead" -> "undead";
                case "nightelf", "nightelves" -> "nightelf";
                default -> null;
            };
            if (factionFolder != null) {
                candidates.add("gui/" + factionFolder + "/" + filename);
                candidates.add("textures/gui/" + factionFolder + "/" + filename);
            }
        }
        for (String candidate : candidates) {
            try {
                ResourceLocation location = new ResourceLocation(namespace, candidate);
                if (manager.getResource(location).isPresent()) return location;
            } catch (RuntimeException invalidLocation) {
                // Try the next safe candidate; validation below will report the missing asset.
            }
        }
        String attempted = String.join(", ", candidates);
        throw new IllegalStateException("Missing texture for " + theme + "/" + filename
                + " (tried " + attempted + ")");
    }

    private static int[] pngDimensions(InputStream stream) throws Exception {
        try (DataInputStream input = new DataInputStream(stream)) {
            byte[] signature = new byte[8];
            input.readFully(signature);
            if ((signature[0] & 255) != 137 || signature[1] != 80 || signature[2] != 78 || signature[3] != 71)
                throw new IllegalStateException("Invalid PNG signature");
            input.readInt();
            if (input.readInt() != 0x49484452) throw new IllegalStateException("PNG IHDR chunk missing");
            int width = input.readInt();
            int height = input.readInt();
            if (width <= 0 || height <= 0) throw new IllegalStateException("Invalid PNG dimensions");
            return new int[] {width, height};
        }
    }

    public static synchronized boolean setTheme(String theme) {
        initialize();
        String normalized = normalize(theme);
        if (!isSupported(theme == null ? "" : theme.toLowerCase(Locale.ROOT).trim())) return false;
        if (normalized.equals(selectedTheme) && manifestValid) return true;

        String previous = selectedTheme;
        selectedTheme = normalized;
        initialized = false;
        loadSelectedTheme();
        if (!manifestValid) {
            selectedTheme = previous;
            initialized = false;
            loadSelectedTheme();
            return false;
        }
        Preferences.userNodeForPackage(PlatformShellScreen.class).node("workspace")
                .put("theme", selectedTheme);
        return true;
    }

    public static synchronized String selectedTheme() {
        initialize();
        return selectedTheme;
    }

    /** Theme-owned accent loaded from the same skin manifest as its textures. */
    public static synchronized int accentColor() {
        initialize();
        return selectedAccent;
    }

    private static int parseAccent(String value) {
        if (value == null) throw new IllegalStateException("Missing theme accent");
        String hex = value.startsWith("#") ? value.substring(1) : value;
        if (hex.length() != 6) throw new IllegalStateException("Theme accent must be #RRGGBB");
        try { return 0xFF000000 | Integer.parseInt(hex, 16); }
        catch (NumberFormatException error) { throw new IllegalStateException("Invalid theme accent", error); }
    }

    public static synchronized String[] themes() { initialize(); return availableThemes.clone(); }

    public static boolean isSupported(String value) {
        if (value == null) return false;
        for (String theme : availableThemes) if (theme.equals(value)) return true;
        return false;
    }

    public static synchronized boolean isThemeLoaded() {
        initialize();
        return manifestValid && TEXTURES.size() == ALL_ELEMENTS.length;
    }

    private static String normalize(String value) {
        String candidate = normalizeId(value);
        return isSupported(candidate) ? candidate : fallbackTheme;
    }

    private static String normalizeId(String value) {
        return value == null ? "" : value.toLowerCase(Locale.ROOT).trim();
    }

    /** Called after Minecraft reloads enabled resource packs. */
    public static synchronized void onResourceManagerReload(ResourceManager manager) {
        initialized = false;
        loadSelectedTheme();
    }

    public static synchronized void renderChrome(GuiGraphics graphics, int width, int height) {
        renderChrome(graphics, width, height, true);
    }

    /** Render the shared frame; the RTS console is intentionally absent outside command mode. */
    public static synchronized void renderChrome(GuiGraphics graphics, int width, int height,
                                                   boolean showRtsConsole) {
        initialize();
        if (!manifestValid || width <= 0 || height <= 0) return;
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float offsetX = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float offsetY = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        // Warcraft RTS is one composed frame, not a collection of independently
        // positioned widgets. Every plate is drawn from the same 1368x760 manifest
        // coordinate system and the same aspect-preserving transform.
        if (showRtsConsole) {
            drawChromeElement(graphics, "top", scale, offsetX, offsetY);
            drawChromeElement(graphics, "cor", scale, offsetX, offsetY);
            drawChromeElement(graphics, "lcol", scale, offsetX, offsetY);
            drawChromeElement(graphics, "rcol", scale, offsetX, offsetY);
            // Ork is the one canonical backing plate for portraits, groups,
            // formations and the 4x3 Warcraft command card. All hitboxes are
            // transformed from the same bot rectangle below, so the art and
            // interactive controls remain registered at every GUI scale/resolution.
            int[] consoleRect = RECTANGLES.get("bot");
            if (ORK_CONSOLE != null && consoleRect != null) {
                int x = Math.round(offsetX + consoleRect[0] * scale);
                int y = Math.round(offsetY + consoleRect[1] * scale);
                int w = Math.max(1, Math.round((consoleRect[2] - consoleRect[0]) * scale));
                int h = Math.max(1, Math.round((consoleRect[3] - consoleRect[1]) * scale));
                // Keep the Ork artwork's authored proportions. The logical
                // console rectangle is a placement viewport, not permission to
                // stretch the source art independently on X and Y.
                float fit = Math.min(w / (float) ORK_CONSOLE.width(),
                        h / (float) ORK_CONSOLE.height());
                int drawW = Math.max(1, Math.round(ORK_CONSOLE.width() * fit));
                int drawH = Math.max(1, Math.round(ORK_CONSOLE.height() * fit));
                graphics.enableScissor(x, y, x + w, y + h);
                drawScaled(graphics, ORK_CONSOLE, x + (w - drawW) / 2,
                        y + (h - drawH) / 2, drawW, drawH);
                graphics.disableScissor();
            } else {
                drawChromeElement(graphics, "bot", scale, offsetX, offsetY);
            }
        }
    }

    /** Draw the minimap frame above its live map contents. */
    public static synchronized void renderMinimapFrame(GuiGraphics graphics, int width, int height) {
        initialize();
        if (!manifestValid || width <= 0 || height <= 0) return;
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float offsetX = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float offsetY = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        drawChromeElement(graphics, "mm", scale, offsetX, offsetY);
    }

    /** Render the exact concept side-window plate at its manifest coordinates. */
    public static synchronized void renderConceptPanel(GuiGraphics graphics, int width, int height, String side) {
        initialize();
        if (!manifestValid || width <= 0 || height <= 0) return;
        // Live RTS panels must use the blank frame assets. The old lp/rp
        // textures contain a complete sample kingdom/diplomacy screen, so their
        // baked labels and values bled through the actual interactive controls.
        String rectangleKey = "left".equalsIgnoreCase(side) ? "lp" : "rp";
        String textureKey = "left".equalsIgnoreCase(side) ? "lw" : "rw";
        int[] rect = RECTANGLES.get(rectangleKey);
        Texture texture = TEXTURES.get(textureKey);
        if (rect == null || texture == null) return;
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float offsetX = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float offsetY = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        int x = Math.round(offsetX + rect[0] * scale);
        int y = Math.round(offsetY + rect[1] * scale);
        int w = Math.max(1, Math.round((rect[2] - rect[0]) * scale));
        int h = Math.max(1, Math.round((rect[3] - rect[1]) * scale));
        drawTextureElement(graphics, texture, textureKey, x, y, w, h);
    }

    /** Exact scaled bounds of the same manifest rectangle used by renderConceptPanel. */
    public static synchronized int[] conceptPanelBounds(int width, int height, String side) {
        initialize();
        if (!manifestValid || width <= 0 || height <= 0) return new int[]{0, 0, 0, 0};
        String element = "left".equalsIgnoreCase(side) ? "lp" : "rp";
        int[] rect = RECTANGLES.get(element);
        if (rect == null) return new int[]{0, 0, 0, 0};
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float offsetX = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float offsetY = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        int x = Math.round(offsetX + rect[0] * scale);
        int y = Math.round(offsetY + rect[1] * scale);
        int w = Math.max(1, Math.round((rect[2] - rect[0]) * scale));
        int h = Math.max(1, Math.round((rect[3] - rect[1]) * scale));
        return new int[]{x, y, w, h};
    }

    /** Exact visible rectangle of the fitted Ork RTS console and its hit area. */
    public static synchronized int[] rtsConsoleBounds(int width, int height) {
        initialize();
        if (!manifestValid || width <= 0 || height <= 0) return new int[]{0, 0, 0, 0};
        return orkConsoleArtworkBounds(width, height);
    }

    /** Exact scaled bounds for a frame element such as the lower-left minimap plate. */
    public static synchronized int[] elementBounds(int width, int height, String element) {
        initialize();
        int[] rect = RECTANGLES.get(element);
        if (!manifestValid || rect == null || width <= 0 || height <= 0) return new int[]{0,0,0,0};
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float ox = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float oy = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        int x = Math.round(ox + rect[0] * scale), y = Math.round(oy + rect[1] * scale);
        return new int[]{x,y,Math.max(1,Math.round((rect[2]-rect[0])*scale)),
                Math.max(1,Math.round((rect[3]-rect[1])*scale))};
    }

    public static synchronized String nextTheme() {
        initialize();
        if (availableThemes.length == 0) return selectedTheme;
        int current = 0;
        for (int i=0;i<availableThemes.length;i++) if (availableThemes[i].equals(selectedTheme)) { current=i; break; }
        String next = availableThemes[(current+1)%availableThemes.length];
        setTheme(next);
        return selectedTheme;
    }

    /** Four portrait sockets painted into the Ork console (two columns by two rows). */
    public static synchronized int[] rtsUnitSlotBounds(int width, int height, int index) {
        initialize();
        if (!manifestValid || ORK_CONSOLE == null || width <= 0 || height <= 0 || index < 0 || index >= 4)
            return new int[]{0, 0, 0, 0};
        int[] art = orkConsoleArtworkBounds(width, height);
        if (art[2] <= 0 || art[3] <= 0) return new int[]{0, 0, 0, 0};
        int col = index % 2, row = index / 2;
        int sx = 1344 + col * 96, sy = 126 + row * 96;
        int x = Math.round(art[0] + sx / 2039.0F * art[2]);
        int y = Math.round(art[1] + sy / 446.0F * art[3]);
        int w = Math.max(1, Math.round(84 / 2039.0F * art[2]));
        int h = Math.max(1, Math.round(84 / 446.0F * art[3]));
        return new int[]{x, y, w, h};
    }

    /** Compact overflow counter beside the four visible unit portrait sockets. */
    public static synchronized int[] rtsUnitOverflowBounds(int width, int height, int row) {
        initialize();
        if (!manifestValid || ORK_CONSOLE == null || width <= 0 || height <= 0 || row < 0 || row > 1)
            return new int[]{0, 0, 0, 0};
        int[] art = orkConsoleArtworkBounds(width, height);
        int sx = 1520, sy = 156 + row * 96;
        return new int[]{Math.round(art[0] + sx / 2039.0F * art[2]),
                Math.round(art[1] + sy / 446.0F * art[3]),
                Math.max(1, Math.round(24 / 2039.0F * art[2])),
                Math.max(1, Math.round(24 / 446.0F * art[3]))};
    }

    private static void drawChromeElement(GuiGraphics graphics, String element,
                                          float scale, float offsetX, float offsetY) {
        int[] rect = RECTANGLES.get(element);
        Texture texture = TEXTURES.get(element);
        if (rect == null || texture == null) return;
        int x = Math.round(offsetX + rect[0] * scale);
        int y = Math.round(offsetY + rect[1] * scale);
        int w = Math.max(1, Math.round((rect[2] - rect[0]) * scale));
        int h = Math.max(1, Math.round((rect[3] - rect[1]) * scale));
        drawTextureElement(graphics, texture, element, x, y, w, h);
    }

    public static synchronized void renderWindow(GuiGraphics graphics, int x, int y,
                                                   int width, int height, String panelId) {
        initialize();
        if (!manifestValid || width <= 0 || height <= 0) return;
        // Blank frames are decorative only; live text and controls are rendered by the host.
        String element = ("inspector".equals(panelId) || "tools".equals(panelId)) ? "rw" : "lw";
        Texture texture = TEXTURES.get(element);
        if (texture != null) drawNineSlice(graphics, texture, x, y, width, height, windowBorderPixels);
    }

    /**
     * Preserve ornate source corners while stretching only the edges and center.
     * Source border is converted using the scale declared by the actual asset pack.
     */
    private static void drawNineSlice(GuiGraphics graphics, Texture texture,
                                      int x, int y, int width, int height, int requestedBorder) {
        int border = Math.max(1, Math.min(requestedBorder,
                Math.min(texture.width(), texture.height()) / 3));
        int logicalBorder = Math.max(1, Math.round(border / sourceScale));
        int targetX = Math.min(width / 2, logicalBorder);
        int targetY = Math.min(height / 2, logicalBorder);
        int[] sx = {0, border, texture.width() - border, texture.width()};
        int[] sy = {0, border, texture.height() - border, texture.height()};
        int[] dx = {x, x + targetX, x + width - targetX, x + width};
        int[] dy = {y, y + targetY, y + height - targetY, y + height};
        for (int row = 0; row < 3; row++) {
            for (int col = 0; col < 3; col++) {
                int sw = sx[col + 1] - sx[col], sh = sy[row + 1] - sy[row];
                int dw = dx[col + 1] - dx[col], dh = dy[row + 1] - dy[row];
                if (sw <= 0 || sh <= 0 || dw <= 0 || dh <= 0) continue;
                graphics.pose().pushPose();
                graphics.pose().translate(dx[col], dy[row], 0.0D);
                graphics.pose().scale(dw / (float) sw, dh / (float) sh, 1.0F);
                graphics.blit(texture.location(), 0, 0, (float) sx[col], (float) sy[row],
                        sw, sh, texture.width(), texture.height());
                graphics.pose().popPose();
            }
        }
    }

    /** Draw one optional theme layer using its manifest fitting mode. */
    private static void drawTextureElement(GuiGraphics graphics, Texture texture, String element,
                                           int x, int y, int width, int height) {
        String mode = TEXTURE_MODES.getOrDefault(element, "stretch");
        if ("stretch".equals(mode)) {
            drawScaled(graphics, texture, x, y, width, height);
            return;
        }
        if ("nine_slice".equals(mode)) {
            drawNineSlice(graphics, texture, x, y, width, height, windowBorderPixels);
            return;
        }
        float sx = width / (float) texture.width();
        float sy = height / (float) texture.height();
        float scale = "cover".equals(mode) ? Math.max(sx, sy) : Math.min(sx, sy);
        int drawWidth = Math.max(1, Math.round(texture.width() * scale));
        int drawHeight = Math.max(1, Math.round(texture.height() * scale));
        int drawX = x + (width - drawWidth) / 2;
        int drawY = y + (height - drawHeight) / 2;
        graphics.enableScissor(x, y, x + width, y + height);
        drawScaled(graphics, texture, drawX, drawY, drawWidth, drawHeight);
        graphics.disableScissor();
    }

    private static void drawScaled(GuiGraphics graphics, Texture texture,
                                   int x, int y, int width, int height) {
        // Fit the complete texture into its manifest-defined logical rectangle.
        // Transparent margins in the source PNG remain part of the authored skin.
        graphics.pose().pushPose();
        graphics.pose().translate(x, y, 0.0D);
        graphics.pose().scale(width / (float) texture.width(),
                height / (float) texture.height(), 1.0F);
        graphics.blit(texture.location(), 0, 0, 0.0F, 0.0F,
                texture.width(), texture.height(), texture.width(), texture.height());
        graphics.pose().popPose();
    }
}
