package dev.maqan.platform.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraftforge.fml.loading.FMLPaths;
import java.nio.file.Files;
import java.nio.file.Path;
import java.io.IOException;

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
    /** Player-owned geometry overrides; coordinates are stored in the 1368x760 logical viewport. */
    private static final Map<String, int[]> USER_LAYOUT = new LinkedHashMap<>();
    private static final java.util.ArrayDeque<Map<String, int[]>> LAYOUT_UNDO = new java.util.ArrayDeque<>();
    private static final java.util.ArrayDeque<Map<String, JsonObject>> PANEL_UNDO = new java.util.ArrayDeque<>();
    /** User-authored panels and controls; independent of any shipped faction skin. */
    private static final Map<String, JsonObject> USER_PANELS = new LinkedHashMap<>();
    /** Per-screen customization profiles shared by every MAQAN interface. */
    private static final Map<String, JsonObject> USER_INTERFACES = new LinkedHashMap<>();
    private static boolean userLayoutLoaded;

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
                    .getResource(ResourceLocation.fromNamespaceAndPath("maqan", "gui/builtin_layout.json"))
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

            // All interface themes and artwork are shipped inside the MAQAN mod JAR.
            // External faction ZIPs, pack extensions and legacy folder discovery are intentionally unsupported.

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
            loadUserLayout();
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
     * Its 2119x480 source artwork is fitted into the manifest bottom viewport
     * without distortion; all hitboxes are mapped from the same source pixels.
     */
    private static void loadOrkConsole(ResourceManager manager) {
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath("maqan", "textures/gui/rts/panels/ork-theme.png");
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
        // Button groups are extensible. Built-in groups keep their historical
        // sizes, while custom themes/add-ons may declare their own panel groups
        // without modifying ThemeManager or CommandScreen.
        for (Map.Entry<String, com.google.gson.JsonElement> groupEntry : groups.entrySet()) {
            String group = groupEntry.getKey();
            if (!group.matches("[a-z0-9_-]{1,48}") || !groupEntry.getValue().isJsonArray())
                throw new IllegalStateException("Invalid rtsButtons group: " + group);
            JsonArray entries = groupEntry.getValue().getAsJsonArray();
            if (entries.size() == 0 || entries.size() > 64)
                throw new IllegalStateException("rtsButtons/" + group + " must contain 1..64 buttons");
            int expected = "formations".equals(group) ? 9 : "groups".equals(group) ? 10 : -1;
            if ("commands".equals(group) && (entries.size() < 1 || entries.size() > 24))
                throw new IllegalStateException("rtsButtons/commands must contain 1..24 buttons");
            if (expected > 0 && entries.size() != expected)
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
        return applyUserBounds("console", width, height, new int[]{x + (w - drawW) / 2, y + (h - drawH) / 2, drawW, drawH});
    }

    /**
     * Ork console geometry is authored in the verified 2119x480 source-image pixels.
     * Hit rectangles use the exact fitted artwork bounds returned by the renderer.
     */
    public static synchronized int[] rtsWolfDockButtonBounds(int width, int height, String group, int index) {
        initialize();
        if (!manifestValid || ORK_CONSOLE == null || width <= 0 || height <= 0 || index < 0)
            return new int[]{0,0,0,0};
        if (!"commands".equals(group) || index >= 12 || index == 6)
            return new int[]{0,0,0,0};
        int col = index % 4, row = index / 4;
        // Match the four columns and three rows of carved sockets on the right.
        // These are inner clickable rectangles; artwork, hover and click share them.
        // Slight optical correction: center the glyphs in the carved sockets.
        // The same corrected rectangle is consumed by rendering and hit testing.
        // The current console artwork's carved sockets sit slightly farther right
        // than the previous hitbox centers. Shift the full draw+hit rectangle together.
        int sx = 1624 + col * 106, sy = 132 + row * 102;
        int[] art = orkConsoleArtworkBounds(width, height);
        if (art[2] <= 0 || art[3] <= 0) return new int[]{0,0,0,0};
        int x = Math.round(art[0] + sx / (float) ORK_CONSOLE.width() * art[2]);
        int y = Math.round(art[1] + sy / (float) ORK_CONSOLE.height() * art[3]);
        int w = Math.max(1, Math.round(96 / (float) ORK_CONSOLE.width() * art[2]));
        int h = Math.max(1, Math.round(92 / (float) ORK_CONSOLE.height() * art[3]));
        return applyUserBounds("command_" + index, width, height, new int[]{x,y,w,h});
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

    /** Resolve only textures packaged inside the MAQAN mod JAR. */
    private static ResourceLocation resolveThemeTexture(ResourceManager manager, String namespace,
                                                          String basePath, String theme, String filename) {
        if (namespace == null || namespace.isBlank() || basePath == null || filename == null
                || basePath.startsWith("/") || basePath.contains("..") || filename.contains("..")
                || filename.startsWith("/") || filename.contains("\\")) {
            throw new IllegalStateException("Unsafe built-in theme texture path: " + theme + "/" + filename);
        }
        ResourceLocation location = ResourceLocation.fromNamespaceAndPath(namespace, basePath + filename);
        if (manager.getResource(location).isEmpty())
            throw new IllegalStateException("Missing bundled theme texture " + location);
        return location;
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

    private static Path userLayoutPath() { return FMLPaths.CONFIGDIR.get().resolve("maqan").resolve("ui_layout.json"); }

    private static void loadUserLayout() {
        if (userLayoutLoaded) return;
        userLayoutLoaded = true;
        USER_LAYOUT.clear();
        Path file = userLayoutPath();
        if (!Files.isRegularFile(file)) return;
        try (InputStreamReader reader = new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8)) {
            JsonObject root = JsonParser.parseReader(reader).getAsJsonObject();
            int layoutVersion = root.has("schemaVersion") ? root.get("schemaVersion").getAsInt() : 0;
            if (layoutVersion >= 1 && layoutVersion <= 3) {
                JsonObject elements = root.getAsJsonObject("elements");
                if (elements != null) for (Map.Entry<String, com.google.gson.JsonElement> e : elements.entrySet()) {
                    if (!e.getValue().isJsonArray()) continue;
                    JsonArray a = e.getValue().getAsJsonArray();
                    if (a.size() != 4) continue;
                    int x=a.get(0).getAsInt(), y=a.get(1).getAsInt(), w=a.get(2).getAsInt(), h=a.get(3).getAsInt();
                    if (w >= 12 && h >= 12 && w <= REFERENCE_WIDTH * 2 && h <= REFERENCE_HEIGHT * 2
                            && x >= -REFERENCE_WIDTH && y >= -REFERENCE_HEIGHT
                            && x + w <= REFERENCE_WIDTH * 2 && y + h <= REFERENCE_HEIGHT * 2)
                        USER_LAYOUT.put(e.getKey(), new int[]{x,y,w,h});
                }
                // Schema 1 stored the portrait card at the old stretched 150x195
                // size. Migrate only the untouched default so custom user edits survive.
                int[] oldPortrait = USER_LAYOUT.get("portrait");
                if (layoutVersion == 1 && oldPortrait != null
                        && oldPortrait[0] == 459 && oldPortrait[1] == 583
                        && oldPortrait[2] == 75 && oldPortrait[3] == 98)
                    USER_LAYOUT.put("portrait", new int[]{460,583,73,98});
                USER_PANELS.clear();
                USER_INTERFACES.clear();
                JsonObject interfaces = root.getAsJsonObject("interfaces");
                if (interfaces != null) for (Map.Entry<String, com.google.gson.JsonElement> entry : interfaces.entrySet()) {
                    String screenId=entry.getKey();
                    if (validPanelId(screenId) && entry.getValue().isJsonObject())
                        USER_INTERFACES.put(screenId,entry.getValue().getAsJsonObject().deepCopy());
                }
                JsonObject panels = root.getAsJsonObject("panels");
                if (panels != null) for (Map.Entry<String, com.google.gson.JsonElement> entry : panels.entrySet()) {
                    String id = entry.getKey();
                    if (!validPanelId(id) || !entry.getValue().isJsonObject()) continue;
                    JsonObject panel = entry.getValue().getAsJsonObject();
                    if (validPanel(panel)) USER_PANELS.put(id, panel.deepCopy());
                }
            }
        } catch (Exception invalid) {
            System.err.println("[MAQAN] Ignoring invalid config/maqan/ui_layout.json: " + invalid.getMessage());
        }
    }

    private static int[] applyUserBounds(String key, int width, int height, int[] fallback) {
        int[] logical = USER_LAYOUT.get(key);
        if (logical == null || width <= 0 || height <= 0) return fallback;
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float ox = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float oy = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        // Saved layouts may come from a larger monitor or an older UI scale.
        // Clamp the live rectangle to the current GUI viewport before either drawing
        // or hit-testing consumes it; never let a stored override strand controls off-screen.
        int w = Math.max(8, Math.min(width, Math.round(logical[2] * scale)));
        int h = Math.max(8, Math.min(height, Math.round(logical[3] * scale)));
        int x = Math.max(0, Math.min(width - w, Math.round(ox + logical[0] * scale)));
        int y = Math.max(0, Math.min(height - h, Math.round(oy + logical[1] * scale)));
        return new int[]{x, y, w, h};
    }

    /** Editor API: the same live bounds used by rendering and hit testing. */
    public static synchronized int[] editorBounds(String key, int width, int height) {
        initialize();
        return switch (key) {
            case "console" -> orkConsoleArtworkBounds(width, height);
            case "minimap" -> rtsOrkMinimapBounds(width, height);
            case "portrait" -> rtsUnitSlotBounds(width, height, 0);
            default -> {
                if (key.startsWith("command_")) {
                    yield rtsWolfDockButtonBounds(width, height, "commands",
                            Integer.parseInt(key.substring("command_".length())));
                }
                int[] fallback = interfaceEditorFallback(key);
                yield fallback == null ? new int[]{0,0,0,0}
                        : applyUserBounds(key, width, height, fallback);
            }
        };
    }

    /** Reference-viewport defaults exposed to the single global layout editor. */
    private static int[] interfaceEditorFallback(String key) {
        int w, h;
        switch (key) {
            case "ui_wf_genesis_root" -> { w = 960; h = 540; }
            case "ui_wf_army_root", "ui_wf_court_root" -> { w = 780; h = 460; }
            case "ui_wf_people_root" -> { w = 760; h = 450; }
            case "ui_wf_settlements_root" -> { w = 640; h = 400; }
            case "ui_wf_origins_root", "ui_wf_progress_root" -> { w = 860; h = 500; }
            case "ui_wf_quests_root" -> { w = 760; h = 450; }
            case "ui_wf_trade_root", "ui_wf_war_root" -> { w = 780; h = 460; }
            case "ui_wf_shop_root" -> { w = 640; h = 400; }
            case "ui_wf_treasury_root" -> { w = 780; h = 450; }
            case "ui_wf_dialogue_root" -> { w = 720; h = 210; }
            case "ui_wf_eventlog_root", "ui_wf_ledger_root" -> { w = 900; h = 440; }
            case "ui_wf_forms_root", "ui_wf_orders_root", "ui_wf_relations_root" -> { w = 780; h = 460; }
            default -> { return null; }
        }
        return new int[]{(REFERENCE_WIDTH - w) / 2, (REFERENCE_HEIGHT - h) / 2, w, h};
    }

    /** Start one undo transaction when the user grabs an element, not on every drag frame. */
    public static synchronized void editorBeginEdit() {
        LAYOUT_UNDO.push(copyUserLayout());
        PANEL_UNDO.push(copyUserPanels());
        while (LAYOUT_UNDO.size() > 32) LAYOUT_UNDO.removeLast();
        while (PANEL_UNDO.size() > 32) PANEL_UNDO.removeLast();
    }

    /** Move/resize an element in screen pixels, then store it in reference-viewport coordinates. */
    public static synchronized void editorSetBounds(String key, int width, int height, int x, int y, int w, int h) {
        initialize();
        if (width <= 0 || height <= 0 || w < 12 || h < 12) return;
        float scale = Math.min(width / (float) REFERENCE_WIDTH, height / (float) REFERENCE_HEIGHT);
        float ox = (width - REFERENCE_WIDTH * scale) * 0.5F;
        float oy = (height - REFERENCE_HEIGHT * scale) * 0.5F;
        int lx=Math.round((x-ox)/scale), ly=Math.round((y-oy)/scale);
        int lw=Math.max(12,Math.round(w/scale)), lh=Math.max(12,Math.round(h/scale));
        lx=Math.max(-REFERENCE_WIDTH/2,Math.min(REFERENCE_WIDTH*2-lw,lx));
        ly=Math.max(-REFERENCE_HEIGHT/2,Math.min(REFERENCE_HEIGHT*2-lh,ly));
        if ("console".equals(key)) reflowConsoleChildren(width,height,x,y,w,h);
        if (key.startsWith("ui_")) {
            int maxW = Math.max(12, Math.round(width / scale));
            int maxH = Math.max(12, Math.round(height / scale));
            lw = Math.min(lw, maxW);
            lh = Math.min(lh, maxH);
            lx = Math.max(0, Math.min(maxW - lw, lx));
            ly = Math.max(0, Math.min(maxH - lh, ly));
        }
        USER_LAYOUT.put(key,new int[]{lx,ly,lw,lh});
    }

    /**
     * The minimap, unit portrait and command sockets are children of the Ork
     * console. When the console is moved/resized, carry their live rectangles
     * with it so the map, 3D portrait, icons, hover and click zones stay aligned.
     */
    private static void reflowConsoleChildren(int width,int height,int nx,int ny,int nw,int nh) {
        int[] old=orkConsoleArtworkBounds(width,height);
        if(old[2]<=0||old[3]<=0)return;
        String[] keys=new String[13];
        keys[0]="minimap"; keys[1]="portrait";
        int at=2;
        for(int i=0;i<12;i++)if(i!=6)keys[at++]="command_"+i;
        float scale=Math.min(width/(float)REFERENCE_WIDTH,height/(float)REFERENCE_HEIGHT);
        float ox=(width-REFERENCE_WIDTH*scale)*0.5F, oy=(height-REFERENCE_HEIGHT*scale)*0.5F;
        for(String child:keys) {
            int[] r;
            if("minimap".equals(child))r=rtsOrkMinimapBounds(width,height);
            else if("portrait".equals(child))r=rtsUnitSlotBounds(width,height,0);
            else r=rtsWolfDockButtonBounds(width,height,"commands",
                    Integer.parseInt(child.substring("command_".length())));
            if(r[2]<=0||r[3]<=0)continue;
            int cx=nx+Math.round((r[0]-old[0])*(nw/(float)old[2]));
            int cy=ny+Math.round((r[1]-old[1])*(nh/(float)old[3]));
            int cw=Math.max(12,Math.round(r[2]*(nw/(float)old[2])));
            int ch=Math.max(12,Math.round(r[3]*(nh/(float)old[3])));
            int lx=Math.round((cx-ox)/scale), ly=Math.round((cy-oy)/scale);
            int lw=Math.max(12,Math.round(cw/scale)), lh=Math.max(12,Math.round(ch/scale));
            USER_LAYOUT.put(child,new int[]{lx,ly,lw,lh});
        }
    }

    public static synchronized boolean editorUndo() {
        if (LAYOUT_UNDO.isEmpty() && PANEL_UNDO.isEmpty()) return false;
        if (!LAYOUT_UNDO.isEmpty()) { USER_LAYOUT.clear(); USER_LAYOUT.putAll(LAYOUT_UNDO.pop()); }
        if (!PANEL_UNDO.isEmpty()) { USER_PANELS.clear(); USER_PANELS.putAll(PANEL_UNDO.pop()); }
        saveUserLayout();
        return true;
    }

    /** Snapshot discrete editor operations once; drag updates use editorBeginEdit at pointer-down. */
    private static void beginDiscreteEditorMutation() { editorBeginEdit(); }
    private static void finishDiscreteEditorMutation() { saveUserLayout(); }

    private static Map<String,JsonObject> copyUserPanels() {
        Map<String,JsonObject> copy=new LinkedHashMap<>();
        USER_PANELS.forEach((id,panel)->copy.put(id,panel.deepCopy()));
        return copy;
    }

    public static synchronized void editorSetCustomPanelBounds(String id,int width,int height,int x,int y,int w,int h) {
        initialize(); JsonObject panel=USER_PANELS.get(id);
        if(panel==null||width<=0||height<=0||w<64||h<48)return;
        float scale=Math.min(width/(float)REFERENCE_WIDTH,height/(float)REFERENCE_HEIGHT);
        float ox=(width-REFERENCE_WIDTH*scale)*0.5F, oy=(height-REFERENCE_HEIGHT*scale)*0.5F;
        int lx=Math.round((x-ox)/scale),ly=Math.round((y-oy)/scale);
        int lw=Math.max(64,Math.round(w/scale)),lh=Math.max(48,Math.round(h/scale));
        lx=Math.max(0,Math.min(REFERENCE_WIDTH-lw,lx));ly=Math.max(0,Math.min(REFERENCE_HEIGHT-lh,ly));
        panel.addProperty("x",lx);panel.addProperty("y",ly);panel.addProperty("w",lw);panel.addProperty("h",lh);
    }

    public static synchronized void editorSetCustomButtonBounds(String id,int index,int width,int height,int x,int y,int w,int h) {
        initialize(); JsonObject panel=USER_PANELS.get(id);
        if(panel==null||index<0||index>=panel.getAsJsonArray("buttons").size())return;
        JsonObject button=panel.getAsJsonArray("buttons").get(index).getAsJsonObject();
        int[] parent=customPanelBounds(id,width,height);
        float scale=Math.min(width/(float)REFERENCE_WIDTH,height/(float)REFERENCE_HEIGHT);
        int bx=Math.max(0,Math.round((x-parent[0])/scale)),by=Math.max(0,Math.round((y-parent[1])/scale));
        int bw=Math.max(12,Math.round(w/scale)),bh=Math.max(12,Math.round(h/scale));
        int pw=panel.get("w").getAsInt(),ph=panel.get("h").getAsInt();
        bw=Math.min(bw,pw-bx);bh=Math.min(bh,ph-by);
        if(bw<12||bh<12)return;
        button.addProperty("x",bx);button.addProperty("y",by);button.addProperty("w",bw);button.addProperty("h",bh);
    }

    public static synchronized void editorReset() {
        LAYOUT_UNDO.push(copyUserLayout());
        USER_LAYOUT.clear();
        saveUserLayout();
    }

    private static Map<String,int[]> copyUserLayout() {
        Map<String,int[]> copy=new LinkedHashMap<>();
        USER_LAYOUT.forEach((k,v)->copy.put(k,v.clone()));
        return copy;
    }

    public static synchronized boolean saveUserLayout() {
        try {
            Path file=userLayoutPath();
            Files.createDirectories(file.getParent());

            // WFUi and the platform editor intentionally share this file. Start
            // from the existing object so saving RTS geometry cannot erase
            // screenLayouts (or future provider-owned sections) written by
            // another part of the interface system.
            JsonObject root = new JsonObject();
            if (Files.isRegularFile(file)) {
                try (InputStreamReader reader = new InputStreamReader(Files.newInputStream(file), StandardCharsets.UTF_8)) {
                    com.google.gson.JsonElement parsed = JsonParser.parseReader(reader);
                    if (!parsed.isJsonObject()) throw new IOException("ui_layout.json root is not an object");
                    root = parsed.getAsJsonObject().deepCopy();
                }
            }
            // This writer currently implements schema 3. Do not advertise a
            // newer schema until this version can also read its semantics.
            root.addProperty("schemaVersion", 3);
            root.addProperty("referenceWidth", REFERENCE_WIDTH);
            root.addProperty("referenceHeight", REFERENCE_HEIGHT);

            JsonObject elements=new JsonObject();
            USER_LAYOUT.forEach((k,v)->{ JsonArray a=new JsonArray(); for(int n:v)a.add(n); elements.add(k,a); });
            root.add("elements",elements);
            JsonObject panels=new JsonObject();
            USER_PANELS.forEach((id,panel)->panels.add(id,panel.deepCopy()));
            root.add("panels",panels);
            JsonObject interfaces=new JsonObject();
            USER_INTERFACES.forEach((id,profile)->interfaces.add(id,profile.deepCopy()));
            root.add("interfaces",interfaces);
            Path temporary = file.resolveSibling(file.getFileName() + ".tmp");
            String serialized = new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root);
            Files.writeString(temporary, serialized, StandardCharsets.UTF_8);
            try {
                Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            return true;
        } catch (IOException | RuntimeException error) {
            System.err.println("[MAQAN] Cannot save ui_layout.json: " + error.getMessage()); return false;
        }
    }

    /**
     * Universal interface customization API. Every screen supplies a stable screenId
     * and elementId; layout, style, state and action data are stored in the same
     * config/maqan/ui_layout.json used by the in-game editor.
     */
    public static synchronized int[] interfaceElementBounds(String screenId,String elementId,
                                                              int width,int height,int[] fallback) {
        initialize();
        if(!validPanelId(screenId)||!validPanelId(elementId)||fallback==null||fallback.length<4)
            return fallback==null?new int[]{0,0,0,0}:fallback.clone();
        return applyUserBounds("ui_"+screenId+"_"+elementId,width,height,fallback.clone());
    }

    public static synchronized void editorSetInterfaceElementBounds(String screenId,String elementId,
                                                                      int width,int height,
                                                                      int x,int y,int w,int h) {
        if(!validPanelId(screenId)||!validPanelId(elementId))return;
        editorSetBounds("ui_"+screenId+"_"+elementId,width,height,x,y,w,h);
        saveUserLayout();
    }

    public static synchronized String interfaceTheme(String screenId,String fallbackThemeId) {
        initialize();
        if(!validPanelId(screenId))return fallbackThemeId==null?"":fallbackThemeId;
        JsonObject profile=USER_INTERFACES.get(screenId);
        return profile!=null&&profile.has("theme")?normalizeId(profile.get("theme").getAsString())
                :(fallbackThemeId==null?"":fallbackThemeId);
    }

    public static synchronized boolean editorSetInterfaceTheme(String screenId,String themeId) {
        initialize();
        String normalized=normalizeId(themeId);
        if(!validPanelId(screenId)||!isSupported(normalized))return false;
        JsonObject profile=USER_INTERFACES.computeIfAbsent(screenId,k->new JsonObject());
        if(profile.has("theme")&&normalized.equals(profile.get("theme").getAsString()))return false;
        beginDiscreteEditorMutation();profile.addProperty("theme",normalized);finishDiscreteEditorMutation();return true;
    }

    /** Read one element's custom properties; returned object is detached from persisted state. */
    public static synchronized JsonObject interfaceElementProfile(String screenId,String elementId) {
        initialize();
        if(!validPanelId(screenId)||!validPanelId(elementId))return new JsonObject();
        JsonObject profile=USER_INTERFACES.get(screenId);
        if(profile==null||!profile.has("elements")||!profile.get("elements").isJsonObject())return new JsonObject();
        JsonObject elements=profile.getAsJsonObject("elements");
        return elements.has(elementId)&&elements.get(elementId).isJsonObject()
                ?elements.getAsJsonObject(elementId).deepCopy():new JsonObject();
    }

    public static synchronized boolean editorSetInterfaceElementProperty(String screenId,String elementId,
                                                                            String property,String value) {
        initialize();
        if(!validPanelId(screenId)||!validPanelId(elementId)||property==null
                ||!property.matches("[a-zA-Z][a-zA-Z0-9_]{0,39}")||value==null||value.length()>512)return false;
        JsonObject profile=USER_INTERFACES.computeIfAbsent(screenId,k->new JsonObject());
        JsonObject elements=profile.has("elements")&&profile.get("elements").isJsonObject()
                ?profile.getAsJsonObject("elements"):new JsonObject();
        JsonObject element=elements.has(elementId)&&elements.get(elementId).isJsonObject()
                ?elements.getAsJsonObject(elementId):new JsonObject();
        if(element.has(property)&&value.equals(element.get(property).getAsString()))return false;
        beginDiscreteEditorMutation();element.addProperty(property,value);elements.add(elementId,element);
        profile.add("elements",elements);finishDiscreteEditorMutation();return true;
    }

    public static synchronized String interfaceElementAction(String screenId,String elementId) {
        JsonObject element=interfaceElementProfile(screenId,elementId);
        return element.has("action")?element.get("action").getAsString():"";
    }

    public static synchronized boolean editorSetInterfaceElementAction(String screenId,String elementId,String actionId) {
        if(actionId==null||actionId.length()>160)return false;
        return editorSetInterfaceElementProperty(screenId,elementId,"action",actionId);
    }

    public static synchronized int interfaceElementColor(String screenId,String elementId,String property,int fallback) {
        JsonObject element=interfaceElementProfile(screenId,elementId);
        if(!element.has(property))return fallback;
        try{return (int)Long.decode(element.get(property).getAsString()).longValue();}
        catch(RuntimeException ignored){return fallback;}
    }


    /** Font resource id for one screen element; minecraft:default is the safe fallback. */
    public static synchronized String interfaceElementFont(String screenId,String elementId) {
        JsonObject element=interfaceElementProfile(screenId,elementId);
        String value=element.has("font")?element.get("font").getAsString():"minecraft:default";
        return validFontId(value)?value:"minecraft:default";
    }

    /** Text scale percentage, clamped so user layouts cannot create unreadable or runaway text. */
    public static synchronized int interfaceElementTextScale(String screenId,String elementId) {
        JsonObject element=interfaceElementProfile(screenId,elementId);
        try{return element.has("textScale")?Math.max(50,Math.min(200,element.get("textScale").getAsInt())):100;}
        catch(RuntimeException ignored){return 100;}
    }

    public static synchronized boolean editorSetInterfaceElementFont(String screenId,String elementId,String fontId) {
        if(!validFontId(fontId))return false;
        return editorSetInterfaceElementProperty(screenId,elementId,"font",fontId);
    }

    public static synchronized boolean editorAdjustInterfaceElementColor(String screenId,String elementId,String property,int delta) {
        if(delta==0||!java.util.Set.of("textColor","background","outline","hoverColor","disabledColor").contains(property))return false;
        int current=interfaceElementColor(screenId,elementId,property,
                "textColor".equals(property)?0xFFE8E0CF:0xFF35404C);
        int next=cycleColor(current,delta,new int[]{0xFFE8E0CF,0xFFFFD36B,0xFF8BC7E8,0xFF91C78B,0xFFD58BE8,0xFFE58B8B,0xFFB8C1CC,0xFF202A35,0xFF101820});
        return editorSetInterfaceElementProperty(screenId,elementId,property,String.format(Locale.ROOT,"0x%08X",next));
    }

    private static boolean validFontId(String fontId) {
        return fontId!=null&&fontId.length()<=128&&fontId.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")
                &&!fontId.contains("..");
    }

    /** Available fonts are discovered from active resource packs, not hardcoded to one theme. */
    public static synchronized String[] editorAvailableFonts() {
        initialize();
        java.util.TreeSet<String> fonts=new java.util.TreeSet<>();
        fonts.add("minecraft:default");
        try {
            Minecraft mc=Minecraft.getInstance();
            mc.getResourceManager().listResources("font",id->id.getPath().endsWith(".json")).keySet().forEach(id->{
                String path=id.getPath();
                if(path.startsWith("font/")&&path.endsWith(".json")) {
                    String name=path.substring(5,path.length()-5);
                    String candidate=id.getNamespace()+":"+name;
                    if(validFontId(candidate))fonts.add(candidate);
                }
            });
        } catch(RuntimeException ignored) { }
        return fonts.toArray(String[]::new);
    }

    /** Resolve a named visual state with element-level fallback. */
    public static synchronized JsonObject interfaceElementState(String screenId,String elementId,String state) {
        JsonObject profile=interfaceElementProfile(screenId,elementId);
        if(state==null||state.equals("normal")||!profile.has("states")||!profile.get("states").isJsonObject())
            return profile;
        JsonObject states=profile.getAsJsonObject("states");
        return states.has(state)&&states.get(state).isJsonObject()
                ?states.getAsJsonObject(state).deepCopy():profile;
    }

    private static boolean validPanelId(String id) {
        return id != null && id.matches("[a-z0-9_-]{1,40}");
    }

    private static boolean validPanel(JsonObject panel) {
        try {
            int x=panel.get("x").getAsInt(), y=panel.get("y").getAsInt();
            int w=panel.get("w").getAsInt(), h=panel.get("h").getAsInt();
            if (x < -REFERENCE_WIDTH || y < -REFERENCE_HEIGHT || w < 48 || h < 36
                    || w > REFERENCE_WIDTH * 2 || h > REFERENCE_HEIGHT * 2
                    || x + w > REFERENCE_WIDTH * 2 || y + h > REFERENCE_HEIGHT * 2) return false;
            if (!panel.has("title") || panel.get("title").getAsString().length() > 64) return false;
            JsonArray buttons=panel.getAsJsonArray("buttons");
            if (buttons == null || buttons.size() > 24) return false;
            for (int i=0;i<buttons.size();i++) {
                JsonObject button=buttons.get(i).getAsJsonObject();
                int bx=button.get("x").getAsInt(), by=button.get("y").getAsInt();
                int bw=button.get("w").getAsInt(), bh=button.get("h").getAsInt();
                String icon=button.has("icon")?button.get("icon").getAsString():"";
                String action=button.get("action").getAsString();
                if (bx < 0 || by < 0 || bw < 12 || bh < 12 || bx+bw > w || by+bh > h
                        || icon.length() > 160 || icon.contains("..")
                        || !action.matches("[a-z0-9_.-]{1,48}")) return false;
                if (button.has("label") && button.get("label").getAsString().length() > 64) return false;
                if ((button.has("iconScale")&&(button.get("iconScale").getAsInt()<40||button.get("iconScale").getAsInt()>160))
                        ||(button.has("iconOffsetX")&&Math.abs(button.get("iconOffsetX").getAsInt())>48)
                        ||(button.has("iconOffsetY")&&Math.abs(button.get("iconOffsetY").getAsInt())>48)
                        ||(button.has("opacity")&&(button.get("opacity").getAsInt()<0||button.get("opacity").getAsInt()>100))
                        ||(button.has("hitShape")&&(button.get("hitShape").getAsInt()<0||button.get("hitShape").getAsInt()>2)))return false;
            }
            return true;
        } catch (RuntimeException malformed) { return false; }
    }

    public static synchronized int customPanelCount() { initialize(); return USER_PANELS.size(); }
    public static synchronized String customPanelId(int index) {
        initialize(); return index < 0 || index >= USER_PANELS.size() ? "" : USER_PANELS.keySet().stream().skip(index).findFirst().orElse("");
    }
    private static JsonObject customPanel(String id) { return USER_PANELS.get(id); }
    public static synchronized int[] customPanelBounds(String id,int width,int height) {
        initialize(); JsonObject p=customPanel(id);
        if(p==null)return new int[]{0,0,0,0};
        int[] logical={p.get("x").getAsInt(),p.get("y").getAsInt(),p.get("w").getAsInt(),p.get("h").getAsInt()};
        return scaleLogicalBounds(logical,width,height);
    }
    private static int[] scaleLogicalBounds(int[] r,int width,int height) {
        if(width<=0||height<=0)return new int[]{0,0,0,0};
        float scale=Math.min(width/(float)REFERENCE_WIDTH,height/(float)REFERENCE_HEIGHT);
        float ox=(width-REFERENCE_WIDTH*scale)*0.5F, oy=(height-REFERENCE_HEIGHT*scale)*0.5F;
        return new int[]{Math.round(ox+r[0]*scale),Math.round(oy+r[1]*scale),
                Math.max(1,Math.round(r[2]*scale)),Math.max(1,Math.round(r[3]*scale))};
    }
    public static synchronized String customPanelTitle(String id) {
        initialize(); JsonObject p=customPanel(id); return p==null?"":p.get("title").getAsString();
    }
    public static synchronized int customPanelButtonCount(String id) {
        initialize(); JsonObject p=customPanel(id); return p==null?0:p.getAsJsonArray("buttons").size();
    }
    public static synchronized int[] customPanelButtonBounds(String id,int index,int width,int height) {
        initialize(); JsonObject p=customPanel(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return new int[]{0,0,0,0};
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        int[] panel=customPanelBounds(id,width,height);
        float scale=Math.min(width/(float)REFERENCE_WIDTH,height/(float)REFERENCE_HEIGHT);
        return new int[]{panel[0]+Math.round(b.get("x").getAsInt()*scale),
                panel[1]+Math.round(b.get("y").getAsInt()*scale),
                Math.max(1,Math.round(b.get("w").getAsInt()*scale)),
                Math.max(1,Math.round(b.get("h").getAsInt()*scale))};
    }
    /** Returns button appearance: icon scale %, icon offset X/Y, opacity %, background ARGB, outline ARGB, hit shape. */
    public static synchronized int[] customPanelButtonStyle(String id,int index) {
        initialize();JsonObject p=customPanel(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return new int[]{100,0,0,100,0x354B6073,0xFFE6C068,0};
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        return new int[]{b.has("iconScale")?b.get("iconScale").getAsInt():100,
                b.has("iconOffsetX")?b.get("iconOffsetX").getAsInt():0,
                b.has("iconOffsetY")?b.get("iconOffsetY").getAsInt():0,
                b.has("opacity")?b.get("opacity").getAsInt():100,
                b.has("background")?b.get("background").getAsInt():0x354B6073,
                b.has("outline")?b.get("outline").getAsInt():0xFFE6C068,
                b.has("hitShape")?b.get("hitShape").getAsInt():0};
    }

    public static synchronized int customPanelButtonTextColor(String id,int index) {
        initialize();JsonObject p=customPanel(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return 0xFFE8E0CF;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        return b.has("textColor")?b.get("textColor").getAsInt():0xFFE8E0CF;
    }

    public static synchronized String customPanelButtonFont(String id,int index) {
        initialize();JsonObject p=customPanel(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return "minecraft:default";
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        String value=b.has("font")?b.get("font").getAsString():"minecraft:default";
        return validFontId(value)?value:"minecraft:default";
    }

    public static synchronized boolean editorCycleCustomButtonFont(String id,int index,int delta) {
        JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()||delta==0)return false;
        String[] fonts=editorAvailableFonts();if(fonts.length==0)return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        String current=b.has("font")?b.get("font").getAsString():"minecraft:default";
        int at=java.util.Arrays.asList(fonts).indexOf(current);
        String next=fonts[Math.floorMod((at<0?0:at)+delta,fonts.length)];
        if(next.equals(current))return false;
        beginDiscreteEditorMutation();b.addProperty("font",next);finishDiscreteEditorMutation();return true;
    }

    private static int cycleColor(int current,int delta,int[] palette) {
        int at=0;for(int i=0;i<palette.length;i++)if(palette[i]==current){at=i;break;}
        return palette[Math.floorMod(at+delta,palette.length)];
    }

    /** Per-state overrides. "normal" inherits the base style; other states are stored independently. */
    public static synchronized int[] customPanelButtonStateStyle(String id,int index,String state) {
        int[] base=customPanelButtonStyle(id,index);
        if(state==null||state.equals("normal"))return base;
        initialize();JsonObject p=customPanel(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return base;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        if(!b.has("states")||!b.get("states").isJsonObject())return base;
        JsonObject states=b.getAsJsonObject("states");
        if(!states.has(state)||!states.get(state).isJsonObject())return base;
        JsonObject s=states.getAsJsonObject(state);
        return new int[]{
            s.has("iconScale")?s.get("iconScale").getAsInt():base[0],
            s.has("iconOffsetX")?s.get("iconOffsetX").getAsInt():base[1],
            s.has("iconOffsetY")?s.get("iconOffsetY").getAsInt():base[2],
            s.has("opacity")?s.get("opacity").getAsInt():base[3],
            s.has("background")?s.get("background").getAsInt():base[4],
            s.has("outline")?s.get("outline").getAsInt():base[5],
            s.has("hitShape")?s.get("hitShape").getAsInt():base[6]
        };
    }

    public static synchronized boolean editorAdjustCustomButtonStateStyle(String id,int index,String state,String field,int delta) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()
                ||state==null||!java.util.Set.of("hover","pressed","disabled","active").contains(state)||delta==0)return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        JsonObject states=b.has("states")&&b.get("states").isJsonObject()?b.getAsJsonObject("states"):new JsonObject();
        JsonObject s=states.has(state)&&states.get(state).isJsonObject()?states.getAsJsonObject(state):new JsonObject();
        String key=switch(field){case "scale"->"iconScale";case "x"->"iconOffsetX";case "y"->"iconOffsetY";case "opacity"->"opacity";case "bg"->"background";case "outline"->"outline";default->null;};
        if(key==null)return false;
        int[] base=customPanelButtonStyle(id,index);
        int fallback=switch(key){case "iconScale"->base[0];case "iconOffsetX"->base[1];case "iconOffsetY"->base[2];case "opacity"->base[3];case "background"->base[4];case "outline"->base[5];default->0;};
        int current=s.has(key)?s.get(key).getAsInt():fallback;
        int next=switch(key){
            case "iconScale"->Math.max(40,Math.min(160,current+delta*5));
            case "iconOffsetX","iconOffsetY"->Math.max(-48,Math.min(48,current+delta*2));
            case "opacity"->Math.max(0,Math.min(100,current+delta*10));
            case "background"->cycleColor(current,delta,new int[]{0x354B6073,0x55301D18,0x554C3520,0x55304030,0x55303050,0x00000000});
            case "outline"->cycleColor(current,delta,new int[]{0xFFE6C068,0xFF8BC7E8,0xFF91C78B,0xFFD58BE8,0xFFE58B8B,0xFFB8C1CC});
            case "textColor"->cycleColor(current,delta,new int[]{0xFFE8E0CF,0xFFFFD36B,0xFF8BC7E8,0xFF91C78B,0xFFD58BE8,0xFFE58B8B,0xFFB8C1CC});
            default->current;
        };
        if(next==current)return false;
        beginDiscreteEditorMutation();
        s.addProperty(key,next);states.add(state,s);b.add("states",states);
        finishDiscreteEditorMutation();return true;
    }

    /** Animation profile: duration in milliseconds and easing id (0 linear, 1 in, 2 out, 3 in-out). */
    public static synchronized int[] customPanelButtonAnimation(String id,int index) {
        initialize();JsonObject p=customPanel(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return new int[]{180,3};
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        JsonObject a=b.has("animation")&&b.get("animation").isJsonObject()?b.getAsJsonObject("animation"):new JsonObject();
        return new int[]{a.has("durationMs")?Math.max(60,Math.min(1200,a.get("durationMs").getAsInt())):180,
                a.has("easing")?Math.floorMod(a.get("easing").getAsInt(),4):3};
    }

    public static synchronized boolean editorAdjustCustomButtonAnimation(String id,int index,String field,int delta) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()||delta==0)return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        JsonObject a=b.has("animation")&&b.get("animation").isJsonObject()?b.getAsJsonObject("animation"):new JsonObject();
        int current=field.equals("duration")?(a.has("durationMs")?a.get("durationMs").getAsInt():180)
                :(a.has("easing")?a.get("easing").getAsInt():3);
        int next=field.equals("duration")?Math.max(60,Math.min(1200,current+delta*30)):Math.floorMod(current+delta,4);
        if(next==current)return false;
        beginDiscreteEditorMutation();
        if(field.equals("duration"))a.addProperty("durationMs",next);
        else if(field.equals("easing"))a.addProperty("easing",next);
        else return false;
        b.add("animation",a);finishDiscreteEditorMutation();return true;
    }

    public static synchronized boolean editorAdjustCustomButtonStyle(String id,int index,String field,int delta) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()||delta==0)return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        String key=switch(field){case "scale"->"iconScale";case "x"->"iconOffsetX";case "y"->"iconOffsetY";case "opacity"->"opacity";case "hit"->"hitShape";case "bg"->"background";case "outline"->"outline";case "textColor"->"textColor";default->null;};
        if(key==null)return false;
        int fallback=switch(key){case "iconScale","opacity"->100;case "hitShape"->0;case "background"->0x354B6073;case "outline"->0xFFE6C068;default->0;};
        int current=b.has(key)?b.get(key).getAsInt():fallback;
        int next=switch(key){
            case "iconScale"->Math.max(40,Math.min(160,current+delta*5));
            case "iconOffsetX","iconOffsetY"->Math.max(-48,Math.min(48,current+delta*2));
            case "opacity"->Math.max(0,Math.min(100,current+delta*10));
            case "hitShape"->Math.floorMod(current+delta,3);
            case "background"->cycleColor(current,delta,new int[]{0x354B6073,0x55301D18,0x554C3520,0x55304030,0x55303050,0x00000000});
            case "outline"->cycleColor(current,delta,new int[]{0xFFE6C068,0xFF8BC7E8,0xFF91C78B,0xFFD58BE8,0xFFE58B8B,0xFFB8C1CC});
            case "textColor"->cycleColor(current,delta,new int[]{0xFFE8E0CF,0xFFFFD36B,0xFF8BC7E8,0xFF91C78B,0xFFD58BE8,0xFFE58B8B,0xFFB8C1CC});
            default->current;
        };
        if(next==current)return false;
        beginDiscreteEditorMutation();b.addProperty(key,next);finishDiscreteEditorMutation();return true;
    }

    public static synchronized boolean editorSetCustomButtonStyle(String id,int index,int iconScale,
            int offsetX,int offsetY,int opacity,int background,int outline,int hitShape) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()
                ||iconScale<40||iconScale>160||offsetX< -48||offsetX>48||offsetY< -48||offsetY>48
                ||opacity<0||opacity>100||hitShape<0||hitShape>2)return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        beginDiscreteEditorMutation();
        b.addProperty("iconScale",iconScale);b.addProperty("iconOffsetX",offsetX);b.addProperty("iconOffsetY",offsetY);
        b.addProperty("opacity",opacity);b.addProperty("background",background);b.addProperty("outline",outline);
        b.addProperty("hitShape",hitShape);
        finishDiscreteEditorMutation();return true;
    }

    public static synchronized String customPanelButtonIcon(String id,int index) {
        initialize(); JsonObject p=customPanel(id);
        return p==null||index<0||index>=p.getAsJsonArray("buttons").size()?"":p.getAsJsonArray("buttons").get(index).getAsJsonObject().get("icon").getAsString();
    }
    public static synchronized String customPanelButtonLabel(String id,int index) {
        initialize(); JsonObject p=customPanel(id);
        return p==null||index<0||index>=p.getAsJsonArray("buttons").size()?"":p.getAsJsonArray("buttons").get(index).getAsJsonObject().get("label").getAsString();
    }
    public static synchronized String customPanelButtonAction(String id,int index) {
        initialize(); JsonObject p=customPanel(id);
        return p==null||index<0||index>=p.getAsJsonArray("buttons").size()?"":p.getAsJsonArray("buttons").get(index).getAsJsonObject().get("action").getAsString();
    }
    public static synchronized boolean editorCreatePanel(String id,String title,int x,int y,int w,int h) {
        initialize();
        if(!validPanelId(id)||USER_PANELS.size()>=16||USER_PANELS.containsKey(id)||title==null||title.length()>64
                ||w<96||h<56||w>REFERENCE_WIDTH*2||h>REFERENCE_HEIGHT*2)return false;
        JsonObject p=new JsonObject();p.addProperty("title",title);p.addProperty("x",x);p.addProperty("y",y);
        p.addProperty("w",w);p.addProperty("h",h);p.add("buttons",new JsonArray());
        beginDiscreteEditorMutation(); USER_PANELS.put(id,p); finishDiscreteEditorMutation(); return true;
    }
    public static synchronized boolean editorRemovePanel(String id) {
        initialize(); if(!USER_PANELS.containsKey(id))return false; beginDiscreteEditorMutation(); USER_PANELS.remove(id); finishDiscreteEditorMutation(); return true;
    }
    public static synchronized boolean editorAddPanelButton(String id,String label,String icon,String action,
                                                               int x,int y,int w,int h) {
        initialize();JsonObject p=customPanel(id);
        if(p==null||p.getAsJsonArray("buttons").size()>=24||label==null||label.length()>64
                ||icon==null||icon.length()>160||icon.contains("..")||action==null
                ||!action.matches("[a-z0-9_.-]{1,48}")||x<0||y<0||w<12||h<12
                ||x+w>p.get("w").getAsInt()||y+h>p.get("h").getAsInt())return false;
        JsonObject b=new JsonObject();b.addProperty("label",label);b.addProperty("icon",icon);
        b.addProperty("action",action);b.addProperty("x",x);b.addProperty("y",y);b.addProperty("w",w);b.addProperty("h",h);
        beginDiscreteEditorMutation(); p.getAsJsonArray("buttons").add(b); finishDiscreteEditorMutation(); return true;
    }
    public static synchronized boolean editorRemovePanelButton(String id,int index) {
        initialize();JsonObject p=customPanel(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return false;
        beginDiscreteEditorMutation(); p.getAsJsonArray("buttons").remove(index); finishDiscreteEditorMutation(); return true;
    }

    private static final String[] EDITOR_ACTIONS={"select_player","select_npcs","select_workers","select_troops","stop","hold","move","formation","stance","build","recruit","toggle_minimap"};
    public static synchronized boolean editorUpdatePanelButton(String id,int index,String label,String icon,String action) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()||label==null||label.length()>64
                ||icon==null||icon.length()>160||icon.contains("..")||action==null
                ||!java.util.Arrays.asList(EDITOR_ACTIONS).contains(action))return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        beginDiscreteEditorMutation(); b.addProperty("label",label);b.addProperty("icon",icon);b.addProperty("action",action);finishDiscreteEditorMutation();return true;
    }
    public static synchronized boolean editorDuplicatePanel(String id) {
        initialize();JsonObject source=USER_PANELS.get(id);
        if(source==null||USER_PANELS.size()>=16)return false;
        String base=id+"_copy",next=base;int n=2;
        while(USER_PANELS.containsKey(next)&&n<100)next=base+n++;
        if(!validPanelId(next))return false;
        beginDiscreteEditorMutation(); USER_PANELS.put(next,source.deepCopy());JsonObject copy=USER_PANELS.get(next);
        copy.addProperty("x",Math.min(REFERENCE_WIDTH-copy.get("w").getAsInt(),copy.get("x").getAsInt()+24));
        copy.addProperty("y",Math.min(REFERENCE_HEIGHT-copy.get("h").getAsInt(),copy.get("y").getAsInt()+24));
        finishDiscreteEditorMutation(); return true;
    }
    public static synchronized boolean editorDuplicatePanelButton(String id,int index) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()||p.getAsJsonArray("buttons").size()>=24)return false;
        JsonObject copy=p.getAsJsonArray("buttons").get(index).getAsJsonObject().deepCopy();
        copy.addProperty("x",Math.min(p.get("w").getAsInt()-copy.get("w").getAsInt(),copy.get("x").getAsInt()+12));
        copy.addProperty("y",Math.min(p.get("h").getAsInt()-copy.get("h").getAsInt(),copy.get("y").getAsInt()+12));
        beginDiscreteEditorMutation(); p.getAsJsonArray("buttons").add(copy);finishDiscreteEditorMutation();return true;
    }
    private static final String[] EDITOR_ICONS={"stop","move","hold","formation","stance","build","recruit","select_player","select_npcs","select_workers","select_troops","axe","pickaxe","shovel","sword","shield","banner","map"};
    /** PNG resources exposed to the in-game icon picker; resource-pack overrides are included. */
    public static synchronized String[] editorAvailablePngIcons() {
        initialize();
        try {
            ResourceManager manager=Minecraft.getInstance().getResourceManager();
            java.util.List<String> discovered=new java.util.ArrayList<>();
            manager.listResources("textures/gui/rts/icons", location ->
                    location.getPath().toLowerCase(Locale.ROOT).endsWith(".png"))
                    .keySet().forEach(location -> discovered.add(location.getNamespace()+":"+location.getPath().substring("textures/".length())));
            discovered.sort(String.CASE_INSENSITIVE_ORDER);
            int count=Math.min(128,discovered.size());
            return discovered.subList(0,count).toArray(String[]::new);
        } catch(RuntimeException unavailable) { return new String[0]; }
    }

    public static synchronized boolean editorSetCustomButtonIcon(String id,int index,String icon) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size()||icon==null||icon.length()>256)return false;
        ResourceLocation parsed=ResourceLocation.tryParse(icon);
        if(parsed==null||parsed.getPath().contains("..")||parsed.getPath().startsWith("/")
                ||!parsed.getPath().toLowerCase(java.util.Locale.ROOT).endsWith(".png"))return false;
        beginDiscreteEditorMutation();
        p.getAsJsonArray("buttons").get(index).getAsJsonObject().addProperty("icon",icon);
        finishDiscreteEditorMutation();return true;
    }

    public static synchronized boolean editorCycleButtonIcon(String id,int index) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        String current=b.get("icon").getAsString();
        int at=java.util.Arrays.asList(EDITOR_ICONS).indexOf(current);
        String next=EDITOR_ICONS[(at+1+EDITOR_ICONS.length)%EDITOR_ICONS.length];
        beginDiscreteEditorMutation();b.addProperty("icon",next);finishDiscreteEditorMutation();return true;
    }

    public static synchronized boolean editorCycleButtonAction(String id,int index) {
        initialize();JsonObject p=USER_PANELS.get(id);
        if(p==null||index<0||index>=p.getAsJsonArray("buttons").size())return false;
        JsonObject b=p.getAsJsonArray("buttons").get(index).getAsJsonObject();
        String current=b.get("action").getAsString();
        int at=java.util.Arrays.asList(EDITOR_ACTIONS).indexOf(current);
        String next=EDITOR_ACTIONS[(at+1+EDITOR_ACTIONS.length)%EDITOR_ACTIONS.length];
        beginDiscreteEditorMutation(); b.addProperty("action",next);b.addProperty("label",next);finishDiscreteEditorMutation();return true;
    }
    public static synchronized boolean exportCustomTheme(String name) {
        initialize();
        if(name==null||!name.matches("[a-z0-9_-]{1,32}")||USER_PANELS.isEmpty())return false;
        try {
            Path dir=FMLPaths.CONFIGDIR.get().resolve("maqan/themes");Files.createDirectories(dir);
            JsonObject root=new JsonObject();root.addProperty("format","maqan-custom-theme");root.addProperty("version",2);
            root.addProperty("referenceWidth",REFERENCE_WIDTH);root.addProperty("referenceHeight",REFERENCE_HEIGHT);
            JsonObject panels=new JsonObject();USER_PANELS.forEach((id,p)->panels.add(id,p.deepCopy()));root.add("panels",panels);
            JsonObject elements=new JsonObject();
            USER_LAYOUT.forEach((id,bounds)->{JsonArray a=new JsonArray();for(int value:bounds)a.add(value);elements.add(id,a);});
            root.add("elements",elements);
            Files.writeString(dir.resolve(name+".json"),new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(root),StandardCharsets.UTF_8);
            return true;
        }catch(IOException e){System.err.println("[MAQAN] Theme export failed: "+e.getMessage());return false;}
    }
    public static synchronized boolean importCustomTheme(String name) {
        initialize();
        if(name==null||!name.matches("[a-z0-9_-]{1,32}"))return false;
        Path file=FMLPaths.CONFIGDIR.get().resolve("maqan/themes").resolve(name+".json");
        try {
            JsonObject root=JsonParser.parseString(Files.readString(file,StandardCharsets.UTF_8)).getAsJsonObject();
            int version=root.get("version").getAsInt();
            if(!"maqan-custom-theme".equals(root.get("format").getAsString())||(version!=1&&version!=2))return false;
            JsonObject panels=root.getAsJsonObject("panels");
            if(panels==null||panels.size()==0||panels.size()>16)return false;
            Map<String,JsonObject> validated=new LinkedHashMap<>();
            for(Map.Entry<String,com.google.gson.JsonElement> e:panels.entrySet()){
                if(!validPanelId(e.getKey())||!e.getValue().isJsonObject())return false;
                JsonObject p=e.getValue().getAsJsonObject();if(!validPanel(p))return false;
                for(com.google.gson.JsonElement be:p.getAsJsonArray("buttons")){
                    String action=be.getAsJsonObject().get("action").getAsString();
                    if(!java.util.Arrays.asList(EDITOR_ACTIONS).contains(action))return false;
                }
                validated.put(e.getKey(),p.deepCopy());
            }
            Map<String,int[]> validatedElements=new LinkedHashMap<>();
            if(version>=2&&root.has("elements")){
                JsonObject elements=root.getAsJsonObject("elements");
                if(elements.size()>32)return false;
                for(Map.Entry<String,com.google.gson.JsonElement> e:elements.entrySet()){
                    String key=e.getKey();
                    if(!("console".equals(key)||"minimap".equals(key)||"portrait".equals(key)||key.matches("command_(0|[1-9][0-9]?)")))return false;
                    if(!e.getValue().isJsonArray())return false;
                    JsonArray a=e.getValue().getAsJsonArray();if(a.size()!=4)return false;
                    int x=a.get(0).getAsInt(),y=a.get(1).getAsInt(),w=a.get(2).getAsInt(),h=a.get(3).getAsInt();
                    if(w<12||h<12||w>REFERENCE_WIDTH*2||h>REFERENCE_HEIGHT*2
                            ||x< -REFERENCE_WIDTH||y< -REFERENCE_HEIGHT
                            ||x+w>REFERENCE_WIDTH*2||y+h>REFERENCE_HEIGHT*2)return false;
                    validatedElements.put(key,new int[]{x,y,w,h});
                }
            }
            beginDiscreteEditorMutation();
            USER_PANELS.clear();USER_PANELS.putAll(validated);
            if(version>=2){USER_LAYOUT.clear();USER_LAYOUT.putAll(validatedElements);}
            finishDiscreteEditorMutation();return true;
        }catch(Exception e){System.err.println("[MAQAN] Theme import failed: "+e.getMessage());return false;}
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
            // The Ork command console is a self-contained skin. Never layer
            // legacy top/left/right chrome from the four older MAQAN themes.
            int[] bounds = orkConsoleArtworkBounds(width, height);
            if (ORK_CONSOLE != null && bounds[2] > 0 && bounds[3] > 0) {
                drawScaled(graphics, ORK_CONSOLE, bounds[0], bounds[1], bounds[2], bounds[3]);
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
        int[] rect = RECTANGLES.get("mm");
        Texture texture = TEXTURES.get("mm");
        if (rect == null || texture == null) return;
        int opticalShiftX = Math.round(6 * scale);
        int x = Math.round(offsetX + rect[0] * scale) + opticalShiftX;
        int y = Math.round(offsetY + rect[1] * scale);
        int w = Math.max(1, Math.round((rect[2] - rect[0]) * scale));
        int h = Math.max(1, Math.round((rect[3] - rect[1]) * scale));
        drawTextureElement(graphics, texture, "mm", x, y, w, h);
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

    /**
     * Live minimap viewport inside the left recessed map well of Ork-theme.png.
     * Coordinates are source-image pixels and share the exact fitted artwork transform.
     */
    public static synchronized int[] rtsOrkMinimapBounds(int width, int height) {
        initialize();
        if (!manifestValid || ORK_CONSOLE == null || width <= 0 || height <= 0)
            return new int[]{0, 0, 0, 0};
        int[] art = orkConsoleArtworkBounds(width, height);
        if (art[2] <= 0 || art[3] <= 0) return new int[]{0, 0, 0, 0};
        // Full recessed stone well measured from the 2119x480 source artwork.
        // Keep only a narrow safety inset so terrain fills the entire visible cavity.
        int sx = 108, sy = 126, sw = 388, sh = 286;
        int x = Math.round(art[0] + sx / (float) ORK_CONSOLE.width() * art[2]);
        int y = Math.round(art[1] + sy / (float) ORK_CONSOLE.height() * art[3]);
        int w = Math.max(1, Math.round(sw / (float) ORK_CONSOLE.width() * art[2]));
        int h = Math.max(1, Math.round(sh / (float) ORK_CONSOLE.height() * art[3]));
        return applyUserBounds("minimap", width, height, new int[]{x, y, w, h});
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

    /**
     * Four live portrait sockets on the central wooden roster board.
     * They use the same 128:171 unit-frame aspect ratio and the exact fitted
     * 2119x480 console transform as the minimap and command buttons.
     */
    public static synchronized int rtsUnitSlotCount(int width, int height) {
        initialize();
        return manifestValid && ORK_CONSOLE != null && width > 0 && height > 0 ? 4 : 0;
    }

    public static synchronized int[] rtsUnitSlotBounds(int width, int height, int index) {
        initialize();
        if (!manifestValid || ORK_CONSOLE == null || width <= 0 || height <= 0
                || index < 0 || index >= rtsUnitSlotCount(width, height))
            return new int[]{0, 0, 0, 0};
        int[] art = orkConsoleArtworkBounds(width, height);
        if (art[2] <= 0 || art[3] <= 0) return new int[]{0, 0, 0, 0};

        // Four equally sized cards occupy the empty roster plank between the
        // portrait alcove and the command sockets. Their complete frames remain
        // inside the 2119x480 artwork; no screen-edge offsets or legacy panel
        // coordinates are mixed into this source-image coordinate system.
        int sourceX = 790 + index * 202, sourceY = 108;
        int sourceW = 180, sourceH = 240;
        int x = Math.round(art[0] + sourceX / (float) ORK_CONSOLE.width() * art[2]);
        int y = Math.round(art[1] + sourceY / (float) ORK_CONSOLE.height() * art[3]);
        int w = Math.max(1, Math.round(sourceW / (float) ORK_CONSOLE.width() * art[2]));
        int h = Math.max(1, Math.round(sourceH / (float) ORK_CONSOLE.height() * art[3]));
        int[] defaultFirst = {
                Math.round(art[0] + 790 / (float) ORK_CONSOLE.width() * art[2]),
                y, w, h
        };
        int[] configuredFirst = applyUserBounds("portrait", width, height, defaultFirst);
        // The layout editor's single portrait control moves/resizes the complete
        // card rail as one unit, so customization can never stack the four cards
        // on top of each other.
        double sx = configuredFirst[2] / (double) Math.max(1, defaultFirst[2]);
        double sy = configuredFirst[3] / (double) Math.max(1, defaultFirst[3]);
        int configuredX = configuredFirst[0] + (int) Math.round((x - defaultFirst[0]) * sx);
        int configuredY = configuredFirst[1] + (int) Math.round((y - defaultFirst[1]) * sy);
        int configuredW = Math.max(1, (int) Math.round(w * sx));
        int configuredH = Math.max(1, (int) Math.round(h * sy));
        return new int[]{Math.max(0, Math.min(width - configuredW, configuredX)),
                Math.max(0, Math.min(height - configuredH, configuredY)),
                Math.min(width, configuredW), Math.min(height, configuredH)};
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
