package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Settlement;
import dev.worldforge.settle.mc.Colony;
import dev.worldforge.settle.mc.client.SettlePreviewRenderer;
import dev.worldforge.troops.BuildGhost;
import dev.worldforge.troops.CameraRig;
import dev.worldforge.troops.Formations;
import dev.worldforge.troops.FormationSlotAvailability;
import dev.worldforge.troops.Projection;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.UnitSelection;
import dev.worldforge.troops.mc.OrderPacket;
import dev.worldforge.troops.mc.TroopsMod;
import dev.worldforge.troops.mc.TroopEntity;
import net.minecraft.util.Mth;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.tags.BlockTags;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.*;
import java.io.DataInputStream;
import java.io.InputStream;

/**
 * Экран командного режима: прозрачный, не ставит игру на паузу. Выбор мышкой (клик, рамка, Shift, двойной клик, группы 1-9),
 * приказы (ПКМ), камера (колесо - высота, средняя кнопка - вращение, Tab - вид, Space - к выбранным), меню стройки (B) с призраком здания.
 * Все клавиши забирает экран, поэтому «F» не меняет руки, а цифры не листают панель предметов.
 */
public final class CommandScreen extends Screen {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level,
                                         net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    public static final String BUILD_VIEW = "wf_troops:builds";
    private static final Map<String, String> CONFIRMED_MOB_PROFILES = new java.util.concurrent.ConcurrentHashMap<>();

    /** Only a server receipt may change the profile displayed on an RTS card. */
    public static void acceptMobProfileResult(String entityId, boolean accepted, String profile, String message) {
        if (entityId != null && !entityId.isBlank() && accepted
                && Set.of("balanced", "aggressive", "defensive", "passive").contains(profile))
            CONFIRMED_MOB_PROFILES.put(entityId, profile);
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null) mc.player.displayClientMessage(Component.literal(
                (accepted ? "Профиль подтверждён сервером: " : "Профиль не изменён: ")
                        + (message == null || message.isBlank() ? profile : message)), true);
    }

    private static final String[][] CATS = {{"housing", "Жильё"}, {"food", "Еда"}, {"industry", "Производство"}, {"storage", "Склад"}, {"military", "Армия"},
            {"trade", "Торговля"}, {"civic", "Общество"}, {"schem", "Схемы"}, {"other", "Прочее"}};
    private static final Map<String, String> RES = Map.of("wood", "дерево", "stone", "камень", "food", "еда", "iron", "железо", "gold", "золото", "planks", "доски", "bread", "хлеб", "tools", "инструменты");
    private static final int BTN_W = 70, BTN_H = 16, PANEL_W = 184, ROW = 12;
    /** Resource-pack-overridable command-card artwork. Cache is invalidated on pack reload. */
    private static net.minecraft.server.packs.resources.ResourceManager actionIconManager;
    private static final Map<String, ResourceLocation> ACTION_ICONS = new HashMap<>();
    private static final Map<String, int[]> ACTION_ICON_SIZES = new HashMap<>();
    private static final Map<String, AlphaMask> ACTION_ICON_MASKS = new HashMap<>();
    private record AlphaMask(int width, int height, byte[] alpha) {
        boolean opaqueAt(int x, int y) {
            return x >= 0 && y >= 0 && x < width && y < height
                    && (alpha[y * width + x] & 0xFF) >= 48;
        }
    }

    private static ResourceLocation actionIcon(String key) {
        if (key == null || key.isBlank()) return null;
        var manager = Minecraft.getInstance().getResourceManager();
        if (actionIconManager != manager) {
            actionIconManager = manager;
            ACTION_ICONS.clear();
            ACTION_ICON_SIZES.clear();
            ACTION_ICON_MASKS.clear();
        }
        ResourceLocation cached = ACTION_ICONS.get(key);
        if (cached != null) return cached;
        // Canonical Ork faction icons are framed 128x128 PNG tiles with alpha.
        String relative = switch (key) {
            case "sword" -> "combat/ork-sword.png";
            case "shield" -> "combat/ork-shield.png";
            case "stop" -> "combat/ork-stop.png";
            case "hammer" -> "construction/ork-hammer.png";
            case "axe" -> "construction/ork-axe.png";
            case "shovel" -> "construction/ork-shovel.png";
            case "pickaxe" -> "construction/ork-pickaxe.png";
            default -> null;
        };
        ResourceLocation location;
        if (relative != null) {
            location = ResourceLocation.tryBuild("maqan", "textures/gui/rts/icons/" + relative);
        } else {
            // Custom resource-pack icon: namespace:path.png (path may already
            // include textures/). Restrict paths to PNG texture resources.
            ResourceLocation custom = ResourceLocation.tryParse(key);
            if (custom == null || custom.getPath().contains("..") || custom.getPath().startsWith("/"))
                return null;
            String texturePath = custom.getPath().startsWith("textures/")
                    ? custom.getPath() : "textures/" + custom.getPath();
            if (!texturePath.toLowerCase(Locale.ROOT).endsWith(".png")) return null;
            location = ResourceLocation.tryBuild(custom.getNamespace(), texturePath);
        }
        var resource = manager.getResource(location);
        if (resource.isEmpty()) return null;
        try (InputStream stream = resource.get().open()) {
            java.awt.image.BufferedImage image = javax.imageio.ImageIO.read(stream);
            if (image == null || image.getWidth() < 1 || image.getHeight() < 1) return null;
            int iw = image.getWidth(), ih = image.getHeight();
            byte[] alpha = new byte[iw * ih];
            boolean hasTransparency = false;
            for (int py = 0; py < ih; py++) for (int px = 0; px < iw; px++) {
                int a = (image.getRGB(px, py) >>> 24) & 0xFF;
                alpha[py * iw + px] = (byte) a;
                if (a < 250) hasTransparency = true;
            }
            ACTION_ICON_SIZES.put(key, new int[]{iw, ih});
            if (hasTransparency) ACTION_ICON_MASKS.put(key, new AlphaMask(iw, ih, alpha));
        } catch (Exception invalidIcon) {
            return null;
        }
        ACTION_ICONS.put(key, location);
        return location;
    }

    private static String actionIconForLabel(String label) {
        // Match the supplied Warcraft command-card artwork to the action it depicts.
        return switch (label) {
            case "Атака", "Командир: приказ" -> "sword";
            case "Оборона" -> "shield";
            case "Стоп" -> "stop";
            case "Молот" -> "hammer";
            case "Топор" -> "axe";
            case "Лопата" -> "shovel";
            case "Кирка" -> "pickaxe";
            default -> null;
        };
    }

    /**
     * Shape-aware command hit test. Transparent icon pixels do not intercept
     * mouse input; opaque legacy tiles use a compact rounded contour instead
     * of the full rectangular button bounds.
     */
    private boolean dockButtonHit(Btn button, double mouseX, double mouseY) {
        if (!button.hit(mouseX, mouseY)) return false;
        FactionCardSlot card = factionCardSlots.get(button.label());
        String icon = card == null || commanderCommandPage || controlGroupCommandPage || persistentSquadPage
                ? actionIconForLabel(button.label()) : card.icon();
        if (icon == null || actionIcon(icon) == null) return button.hit(mouseX, mouseY);
        int[] size = ACTION_ICON_SIZES.get(icon);
        if (size == null) return false;
        int insetX = Math.round(size[0] * 0.125F), insetY = Math.round(size[1] * 0.125F);
        int sourceW = Math.max(1, size[0] - insetX * 2), sourceH = Math.max(1, size[1] - insetY * 2);
        int destInsetX = Math.max(5, button.w() / 8), destInsetY = Math.max(5, button.h() / 8);
        int maxW = Math.max(1, button.w() - destInsetX * 2), maxH = Math.max(1, button.h() - destInsetY * 2);
        float fit = Math.min(maxW / (float) sourceW, maxH / (float) sourceH);
        int drawW = Math.max(1, Math.round(sourceW * fit)), drawH = Math.max(1, Math.round(sourceH * fit));
        int drawX = button.x() + (button.w() - drawW) / 2, drawY = button.y() + (button.h() - drawH) / 2;
        int dx = (int) Math.floor(mouseX - drawX), dy = (int) Math.floor(mouseY - drawY);
        if (dx < 0 || dy < 0 || dx >= drawW || dy >= drawH) return false;
        int sx = insetX + Math.min(sourceW - 1, Math.max(0, (int) (dx / (float) drawW * sourceW)));
        int sy = insetY + Math.min(sourceH - 1, Math.max(0, (int) (dy / (float) drawH * sourceH)));
        AlphaMask mask = ACTION_ICON_MASKS.get(icon);
        if (mask != null) return mask.opaqueAt(sx, sy);
        // Opaque square artwork has no alpha contour; constrain its target to
        // an ellipse so the empty corners remain pass-through.
        double nx = (mouseX - (button.x() + button.w() * 0.5D)) / Math.max(1.0D, button.w() * 0.46D);
        double ny = (mouseY - (button.y() + button.h() * 0.5D)) / Math.max(1.0D, button.h() * 0.46D);
        return nx * nx + ny * ny <= 1.0D;
    }

    private static void drawActionIcon(GuiGraphics g, String key, int x, int y, int width, int height) {
        ResourceLocation texture = actionIcon(key);
        if (texture == null) return;
        int[] source = ACTION_ICON_SIZES.get(key);
        if (source == null || source[0] <= 0 || source[1] <= 0) return;
        // The panel already has its own carved socket. The supplied 128x128
        // command PNGs are also framed tiles; drawing the whole tile inside the
        // socket creates a second rim and makes the weapon look off-center.
        // Sample only the inner artwork field, leaving the console's own socket
        // visible as the single frame. Keep the source crop symmetric.
        int sourceInsetX = Math.round(source[0] * 0.125F);
        int sourceInsetY = Math.round(source[1] * 0.125F);
        int sourceW = Math.max(1, source[0] - sourceInsetX * 2);
        int sourceH = Math.max(1, source[1] - sourceInsetY * 2);
        int destInsetX = Math.max(5, width / 8);
        int destInsetY = Math.max(5, height / 8);
        int maxWidth = Math.max(1, width - destInsetX * 2);
        int maxHeight = Math.max(1, height - destInsetY * 2);
        float fit = Math.min(maxWidth / (float) sourceW, maxHeight / (float) sourceH);
        int drawWidth = Math.max(1, Math.round(sourceW * fit));
        int drawHeight = Math.max(1, Math.round(sourceH * fit));
        int drawX = x + (width - drawWidth) / 2;
        int drawY = y + (height - drawHeight) / 2;
        g.blit(texture, drawX, drawY, drawWidth, drawHeight,
                (float) sourceInsetX, (float) sourceInsetY, sourceW, sourceH, source[0], source[1]);
    }


    private static boolean showUnitOverlays = true;
    // F8 layout editor. Geometry is delegated to ThemeManager so draw and hitboxes stay in lockstep.
    private boolean layoutEditorOpen, layoutEditorGrid = true, layoutEditorDragging, layoutEditorResizing;
    private boolean layoutEditorIconPickerOpen;
    private int layoutEditorIconPickerOffset;
    private String[] layoutEditorAvailableIcons = new String[0];
    private String layoutEditorSelected = "";
    private double layoutEditorMouseX, layoutEditorMouseY, layoutEditorStartX, layoutEditorStartY;
    private int[] layoutEditorStartBounds;
    private int layoutEditorResizeCorner = 3;
    private static final String[] LAYOUT_EDITOR_KEYS = {
            "console", "minimap", "portrait",
            "command_0", "command_1", "command_2", "command_3",
            "command_4", "command_5", "command_7", "command_8",
            "command_9", "command_10", "command_11",
            "ui_wf_genesis_root", "ui_wf_army_root", "ui_wf_court_root",
            "ui_wf_people_root", "ui_wf_settlements_root",
            "ui_wf_origins_root", "ui_wf_quests_root", "ui_wf_progress_root",
            "ui_wf_trade_root", "ui_wf_shop_root", "ui_wf_war_root", "ui_wf_treasury_root",
            "ui_wf_dialogue_root", "ui_wf_eventlog_root", "ui_wf_ledger_root"
    };
    private boolean dragging, midDrag, zoomDragging;
    // Commit selection on mouse-down so hosted screens remain usable if the shell
    // loses the matching release event. A real drag may still replace it on release.
    private boolean selectionAppliedOnPress;
    private boolean heightEditing;
    private String heightInput = "";
    private boolean embeddedInMaqan;
    private boolean hotkeyCaptureOpen;
    private boolean hotkeyCaptureArmed;
    private int hotkeyCaptureIndex;
    private int hotkeyCaptureScroll;
    private static boolean commandHotkeysLoaded;
    private static final String[] COMMAND_HOTKEY_IDS = {"stop", "hold", "patrol", "attack_move", "retreat", "stance", "formation", "create_squad", "appoint_leader", "release", "focus_selection", "camera_player", "cycle_profile", "formation_left", "formation_right", "group_1", "group_2", "group_3", "group_4", "group_5", "group_6", "group_7", "group_8", "group_9"};
    private static final String[] COMMAND_HOTKEY_LABELS = {"Остановить", "Удерживать", "Патруль", "Атака с продвижением", "Отступить", "Боевая стойка", "Следующий строй", "Создать / объединить отряд", "Назначить командира", "Освободить выбранных", "Камера на выделение", "Камера на игрока", "Следующий профиль управления", "Поворот строя влево", "Поворот строя вправо", "Группа 1 (Ctrl — сохранить)", "Группа 2 (Ctrl — сохранить)", "Группа 3 (Ctrl — сохранить)", "Группа 4 (Ctrl — сохранить)", "Группа 5 (Ctrl — сохранить)", "Группа 6 (Ctrl — сохранить)", "Группа 7 (Ctrl — сохранить)", "Группа 8 (Ctrl — сохранить)", "Группа 9 (Ctrl — сохранить)"};
    private static final int[] COMMAND_HOTKEY_DEFAULTS = {GLFW.GLFW_KEY_Z, GLFW.GLFW_KEY_X, GLFW.GLFW_KEY_P, GLFW.GLFW_KEY_A, GLFW.GLFW_KEY_T, GLFW.GLFW_KEY_M, GLFW.GLFW_KEY_C, GLFW.GLFW_KEY_F, GLFW.GLFW_KEY_K, GLFW.GLFW_KEY_DELETE, GLFW.GLFW_KEY_SPACE, GLFW.GLFW_KEY_HOME, GLFW.GLFW_KEY_TAB, GLFW.GLFW_KEY_Q, GLFW.GLFW_KEY_E, GLFW.GLFW_KEY_1, GLFW.GLFW_KEY_2, GLFW.GLFW_KEY_3, GLFW.GLFW_KEY_4, GLFW.GLFW_KEY_5, GLFW.GLFW_KEY_6, GLFW.GLFW_KEY_7, GLFW.GLFW_KEY_8, GLFW.GLFW_KEY_9};
    private static final Map<String, Integer> COMMAND_HOTKEYS = new HashMap<>();
    private String hoveredTooltipKey = "";
    private long hoveredTooltipSince;
    // Lightweight frame-time based easing for command-card hover states. This is
    // visual-only: it never changes button bounds, input timing, or simulation.
    private final Map<String, Float> dockHoverProgress = new HashMap<>();
    private String pressedCustomButtonKey = "";
    private final Set<String> activeCustomButtonKeys = new HashSet<>();
    private static final String[] EDITOR_BUTTON_STATES={"normal","hover","pressed","disabled","active"};
    private int editorButtonStateIndex;
    private long dockVisualFrameNanos;
    private float dockVisualDeltaSeconds = 1.0F / 60.0F;
    private float panelEntranceProgress;
    private String animationPreviewKey = "";
    private float animationPreviewProgress;
    private boolean animationPreviewRunning;
    private int animationPreviewDurationMs=180;
    public void setEmbeddedInMaqan(boolean embedded) { embeddedInMaqan = embedded; }
    private double dragX, dragY, mx, my;
    // Logical UI coordinates are distinct from the full game viewport used for world picking.
    private double hostedScreenOriginX, hostedScreenOriginY;
    private double hostedScreenScale = 1.0D;
    private Map<String, net.minecraft.world.entity.Entity> visibleEntityIndex = Map.of();
    private String visibleSelectionSignature = "";
    private long lastVisibleIndexTick = Long.MIN_VALUE;

    /** Called by PlatformShellScreen whenever the embedded command viewport changes. */
    public void setHostedInputTransform(double originX, double originY, double scale) {
        if (!Double.isFinite(originX) || !Double.isFinite(originY)
                || !Double.isFinite(scale) || scale <= 0.0D) return;
        hostedScreenOriginX = originX;
        hostedScreenOriginY = originY;
        hostedScreenScale = scale;
    }

    private double worldX(double logicalX) { return hostedScreenOriginX + logicalX * hostedScreenScale; }
    private double worldY(double logicalY) { return hostedScreenOriginY + logicalY * hostedScreenScale; }
    private double localWorldX(double screenX) { return (screenX - hostedScreenOriginX) / hostedScreenScale; }
    private double localWorldY(double screenY) { return (screenY - hostedScreenOriginY) / hostedScreenScale; }

    /** Project in the real Minecraft viewport, then map the point into the logical command canvas. */
    private double[] projectWorld(double x, double y, double z, int ignoredWidth, int ignoredHeight) {
        int screenWidth = minecraft == null ? width : minecraft.getWindow().getGuiScaledWidth();
        int screenHeight = minecraft == null ? height : minecraft.getWindow().getGuiScaledHeight();
        double[] point = Projection.project(CommandMode.vp, x, y, z, screenWidth, screenHeight);
        point[0] = localWorldX(point[0]);
        point[1] = localWorldY(point[1]);
        return point;
    }
    // стройка
    private record SquadCard(String id, String name, int count, String formation, double spacing,
                              int columns, double yaw, double rankSpacing, double depthScale,
                              double frontSpan, double centerX, double centerZ, String stance, String order,
                              int queuedOrders, String leader, boolean temporary,
                              String state, String reason, int loaded, int total,
                              int moving, int blocked, int waiting,
                              List<String> members, List<String> sourceSquads,
                              List<String> recipientDescriptions) {}
    private record HierarchySquad(String id, String name, int count, String formation,
                                   String stance, String order, double morale, boolean routed,
                                   double x, double z) {}
    private record HierarchyDivision(String id, String name, String commander,
                                      List<HierarchySquad> squads) {}
    private record HierarchyCorps(String id, String name, String commander,
                                  List<HierarchySquad> squads, List<HierarchyDivision> divisions) {}
    private record HierarchyArmy(String key, String name, String commander,
                                 List<HierarchyCorps> corps) {}
    private record HierarchyRow(String id, String label, int depth, String type,
                                String order, int count) {}
    private static volatile List<SquadCard> persistentSquadCards = List.of();
    /** Monotonic client revision of the latest server-authoritative squad-card payload. */
    private static volatile long squadPayloadRevision;
    private static volatile List<HierarchyArmy> hierarchyArmies = List.of();
    private static final Set<String> expandedHierarchyNodes = new HashSet<>();
    private static volatile String selectedHierarchyTarget = "";
    private boolean hierarchyCommandPage;
    private static volatile String selectedPersistentSquadId = "";
    /** Bounded client mirror of temporary group facing, keyed by sorted member UUIDs. */
    private static final LinkedHashMap<String, Double> TEMPORARY_FORMATION_YAWS =
            new LinkedHashMap<>(32, 0.75F, true) {
                @Override protected boolean removeEldestEntry(Map.Entry<String, Double> eldest) {
                    return size() > 96;
                }
            };
    private boolean persistentSquadPage;

    private static String formationSelectionKey(List<String> ids) {
        if (ids == null || ids.isEmpty()) return "";
        return ids.stream().filter(id -> id != null && !id.isBlank()).distinct().sorted()
                .collect(java.util.stream.Collectors.joining("|"));
    }

    private static synchronized void rememberFormationYaw(List<String> ids, double yaw) {
        String key = formationSelectionKey(ids);
        if (!key.isBlank() && Double.isFinite(yaw))
            TEMPORARY_FORMATION_YAWS.put(key, (double) net.minecraft.util.Mth.wrapDegrees((float) yaw));
    }

    private static synchronized double rememberedFormationYaw(List<String> ids, double fallback) {
        Double yaw = TEMPORARY_FORMATION_YAWS.get(formationSelectionKey(ids));
        return yaw != null && Double.isFinite(yaw) ? yaw : fallback;
    }

    private double currentFormationYaw(List<String> ids) {
        double fallback = CommandMode.RIG.yaw;
        String key = formationSelectionKey(ids);
        synchronized (CommandScreen.class) {
            Double remembered = TEMPORARY_FORMATION_YAWS.get(key);
            if (remembered != null && Double.isFinite(remembered)) return remembered;
        }
        if (!selectedPersistentSquadId.isBlank()) {
            SquadCard selected = persistentSquadCards.stream()
                    .filter(card -> card.id().equals(selectedPersistentSquadId)).findFirst().orElse(null);
            if (selected != null && Double.isFinite(selected.yaw())) return selected.yaw();
        }
        // Hybrid selections can contain several permanent squad objects. Resolve
        // only those selected IDs and use a circular mean, so 179° and -179°
        // remain aligned instead of incorrectly averaging to 0°.
        Map<String, List<String>> selectedSquads = CommandMode.selectedSquadMembers();
        if (selectedSquads != null && !selectedSquads.isEmpty()) {
            Set<String> selectedIds = selectedSquads.keySet();
            double sin = 0.0D, cos = 0.0D;
            int found = 0;
            for (SquadCard card : persistentSquadCards) {
                if (!selectedIds.contains(card.id()) || !Double.isFinite(card.yaw())) continue;
                double radians = Math.toRadians(card.yaw());
                sin += Math.sin(radians);
                cos += Math.cos(radians);
                found++;
            }
            if (found > 0 && Math.hypot(sin, cos) > 1.0e-6D)
                return Math.toDegrees(Math.atan2(sin, cos));
        }
        return fallback;
    }

    private static double formationYawFor(String squadId, Set<String> memberIds) {
        List<String> ids = memberIds == null ? List.of() : List.copyOf(memberIds);
        double fallback = CommandMode.RIG.yaw;
        if ("__temporary_selection__".equals(squadId)) {
            double remembered = rememberedFormationYaw(ids, Double.NaN);
            if (Double.isFinite(remembered)) return remembered;
            rememberFormationYaw(ids, fallback);
            return fallback;
        }
        SquadCard card = persistentSquadCards.stream()
                .filter(value -> value.id().equals(squadId)).findFirst().orElse(null);
        return card == null ? rememberedFormationYaw(ids, fallback)
                : rememberedFormationYaw(ids, card.yaw());
    }

    @SuppressWarnings("unchecked")
    public static void setSquadPayload(String payload) {
        try {
            Object parsed = Json.parse(payload == null ? "[]" : payload);
            Object squadRows = parsed;
            List<HierarchyArmy> nextArmies = new ArrayList<>();
            if (parsed instanceof Map<?, ?> root) {
                squadRows = root.get("squads");
                if (root.get("armies") instanceof List<?> armyRows) for (Object armyValue : armyRows) {
                    if (!(armyValue instanceof Map<?, ?> army)) continue;
                    List<HierarchyCorps> corpsList = new ArrayList<>();
                    if (army.get("corps") instanceof List<?> corpsRows) for (Object corpsValue : corpsRows) {
                        if (!(corpsValue instanceof Map<?, ?> corps)) continue;
                        List<HierarchySquad> corpsSquads = parseHierarchySquads(corps.get("squads"));
                        List<HierarchyDivision> divisions = new ArrayList<>();
                        if (corps.get("divisions") instanceof List<?> divisionRows) for (Object divisionValue : divisionRows) {
                            if (!(divisionValue instanceof Map<?, ?> division)) continue;
                            divisions.add(new HierarchyDivision(String.valueOf(division.get("id")),
                                    String.valueOf(division.get("name")), String.valueOf(division.get("commander")),
                                    parseHierarchySquads(division.get("squads"))));
                        }
                        corpsList.add(new HierarchyCorps(String.valueOf(corps.get("id")),
                                String.valueOf(corps.get("name")), String.valueOf(corps.get("commander")),
                                corpsSquads, divisions));
                    }
                    nextArmies.add(new HierarchyArmy(String.valueOf(army.get("key")),
                            String.valueOf(army.get("name")), String.valueOf(army.get("commander")), corpsList));
                }
            }
            List<SquadCard> next = new ArrayList<>();
            if (squadRows instanceof List<?> rows) for (Object value : rows) {
                if (!(value instanceof Map<?, ?> row)) continue;
                String id = String.valueOf(row.containsKey("id") ? row.get("id") : "");
                if (id.isBlank()) continue;
                next.add(new SquadCard(id, String.valueOf(row.containsKey("name") ? row.get("name") : "Отряд"),
                        row.get("n") instanceof Number n ? n.intValue() : 0,
                        String.valueOf(row.containsKey("formation") ? row.get("formation") : ""),
                        row.get("spacing") instanceof Number spacing ? spacing.doubleValue() : 1.7D,
                        row.get("columns") instanceof Number columns ? columns.intValue() : 0,
                        row.get("yaw") instanceof Number yaw && Double.isFinite(yaw.doubleValue())
                                ? net.minecraft.util.Mth.wrapDegrees(yaw.doubleValue()) : 0.0D,
                        row.get("rankSpacing") instanceof Number rankSpacing ? rankSpacing.doubleValue() : 1.7D,
                        row.get("depthScale") instanceof Number depthScale ? depthScale.doubleValue() : 1.0D,
                        row.get("frontSpan") instanceof Number frontSpan ? frontSpan.doubleValue() : 0.0D,
                        row.get("cx") instanceof Number centerX ? centerX.doubleValue() : 0.0D,
                        row.get("cz") instanceof Number centerZ ? centerZ.doubleValue() : 0.0D,
                        String.valueOf(row.containsKey("stance") ? row.get("stance") : ""),
                        String.valueOf(row.containsKey("order") ? row.get("order") : ""),
                        row.get("queueCount") instanceof Number queued ? Math.max(0, queued.intValue()) : 0,
                        String.valueOf(row.containsKey("leader") ? row.get("leader") : ""),
                        Boolean.TRUE.equals(row.get("transient")),
                        String.valueOf(row.containsKey("state") ? row.get("state") : "IDLE"),
                        String.valueOf(row.containsKey("reason") ? row.get("reason") : ""),
                        row.get("loaded") instanceof Number loaded ? Math.max(0, loaded.intValue()) : 0,
                        row.get("total") instanceof Number total ? Math.max(0, total.intValue()) : 0,
                        row.get("moving") instanceof Number moving ? Math.max(0, moving.intValue()) : 0,
                        row.get("blocked") instanceof Number blocked ? Math.max(0, blocked.intValue()) : 0,
                        row.get("waiting") instanceof Number waiting ? Math.max(0, waiting.intValue()) : 0,
                        row.get("members") instanceof List<?> members ? members.stream().map(String::valueOf).toList() : List.of(),
                        row.get("sourceSquads") instanceof List<?> sources ? sources.stream().map(String::valueOf).toList() : List.of(),
                        row.get("recipients") instanceof List<?> recipients ? recipients.stream()
                                .filter(Map.class::isInstance).map(recipientValue -> {
                                    Map<?, ?> recipient = (Map<?, ?>) recipientValue;
                                    String recipientId = String.valueOf(recipient.containsKey("id") ? recipient.get("id") : "");
                                    String kind = String.valueOf(recipient.containsKey("kind") ? recipient.get("kind") : "UNIT");
                                    String source = String.valueOf(recipient.containsKey("source") ? recipient.get("source") : "");
                                    return kind + " · " + recipientId + (source.isBlank() ? "" : " · " + source);
                                }).toList() : List.of()));
            }
            persistentSquadCards = List.copyOf(next);
            squadPayloadRevision++;
            hierarchyArmies = List.copyOf(nextArmies);
            expandedHierarchyNodes.retainAll(allHierarchyIds(hierarchyArmies));
        } catch (RuntimeException invalid) {
            org.slf4j.LoggerFactory.getLogger("wf_troops").warn("Squad card payload rejected", invalid);
        }
    }

    private static List<HierarchySquad> parseHierarchySquads(Object raw) {
        if (!(raw instanceof List<?> rows)) return List.of();
        List<HierarchySquad> result = new ArrayList<>();
        for (Object value : rows) if (value instanceof Map<?, ?> row) {
            result.add(new HierarchySquad(String.valueOf(row.get("id")), String.valueOf(row.get("name")),
                    row.get("n") instanceof Number n ? n.intValue() : 0,
                    String.valueOf(row.get("formation")), String.valueOf(row.get("stance")),
                    String.valueOf(row.get("order")),
                    row.get("morale") instanceof Number morale ? morale.doubleValue() : 0.0D,
                    Boolean.TRUE.equals(row.get("routed")),
                    row.get("x") instanceof Number x ? x.doubleValue() : 0.0D,
                    row.get("z") instanceof Number z ? z.doubleValue() : 0.0D));
        }
        return List.copyOf(result);
    }

    private static Set<String> allHierarchyIds(List<HierarchyArmy> armies) {
        Set<String> ids = new HashSet<>();
        for (HierarchyArmy army : armies) {
            ids.add("army:" + army.key());
            for (HierarchyCorps corps : army.corps()) {
                ids.add("corps:" + corps.id());
                for (HierarchyDivision division : corps.divisions()) ids.add("division:" + division.id());
            }
        }
        return ids;
    }

    private List<HierarchyRow> hierarchyRows() {
        List<HierarchyRow> rows = new ArrayList<>();
        for (HierarchyArmy army : hierarchyArmies) {
            String armyId = "army:" + army.key();
            rows.add(new HierarchyRow(armyId, "АРМИЯ · " + army.name(), 0, "army",
                    army.commander().isBlank() ? "Командир не назначен" : "Командир " + army.commander(), 0));
            if (!expandedHierarchyNodes.contains(armyId)) continue;
            for (HierarchyCorps corps : army.corps()) {
                String corpsId = "corps:" + corps.id();
                Set<String> divisionSquadIds = new HashSet<>();
                for (HierarchyDivision division : corps.divisions())
                    for (HierarchySquad squad : division.squads()) divisionSquadIds.add(squad.id());
                rows.add(new HierarchyRow(corpsId, "КОРПУС · " + corps.name(), 1, "corps",
                        corps.commander().isBlank() ? "Без командира" : "Командир " + corps.commander(),
                        corps.squads().size()));
                if (!expandedHierarchyNodes.contains(corpsId)) continue;
                for (HierarchyDivision division : corps.divisions()) {
                    String divisionId = "division:" + division.id();
                    rows.add(new HierarchyRow(divisionId, "ДИВИЗИЯ · " + division.name(), 2, "division",
                            division.commander().isBlank() ? "Без командира" : "Командир " + division.commander(),
                            division.squads().size()));
                    if (expandedHierarchyNodes.contains(divisionId))
                        for (HierarchySquad squad : division.squads())
                            rows.add(new HierarchyRow("squad:" + squad.id(),
                                    "ОТРЯД · " + squad.name(), 3, "squad",
                                    squad.order() + " · " + squad.formation() + " · " + squad.stance(),
                                    squad.count()));
                }
                for (HierarchySquad squad : corps.squads()) {
                    if (divisionSquadIds.contains(squad.id())) continue;
                    rows.add(new HierarchyRow("squad:" + squad.id(), "ОТРЯД · " + squad.name(), 2,
                            "squad", squad.order() + " · " + squad.formation() + " · " + squad.stance(),
                            squad.count()));
                }
            }
        }
        return rows;
    }

    private void toggleHierarchyNode(HierarchyRow row) {
        if (row == null) return;
        if ("squad".equals(row.type())) {
            String id = row.id().substring("squad:".length());
            SquadCard card = persistentSquadCards.stream().filter(value -> value.id().equals(id)).findFirst().orElse(null);
            if (card != null) {
                selectPersistentSquad(persistentSquadCards.indexOf(card));
                selectedHierarchyTarget = "";
            }
            return;
        }
        if (!expandedHierarchyNodes.add(row.id())) expandedHierarchyNodes.remove(row.id());
        selectedHierarchyTarget = row.id();
    }

    private double[] hierarchyCenter(String target) {
        double x = 0.0D, z = 0.0D;
        int count = 0;
        String[] parts = target.split(":", 2);
        if (parts.length != 2) return new double[]{0.0D, 0.0D};
        for (HierarchyArmy army : hierarchyArmies) {
            if ("army".equals(parts[0]) && !("army:" + army.key()).equals(target)) continue;
            for (HierarchyCorps corps : army.corps()) {
                if ("corps".equals(parts[0]) && !corps.id().equals(parts[1])) continue;
                if ("division".equals(parts[0])) {
                    for (HierarchyDivision division : corps.divisions()) {
                        if (!division.id().equals(parts[1])) continue;
                        for (HierarchySquad squad : division.squads()) {
                            x += squad.x(); z += squad.z(); count++;
                        }
                    }
                    continue;
                }
                for (HierarchySquad squad : corps.squads()) {
                    x += squad.x(); z += squad.z(); count++;
                }
            }
        }
        return count == 0 ? new double[]{0.0D, 0.0D} : new double[]{x / count, z / count};
    }

    private void sendHierarchyOrder(Squads.Kind kind, double x, double z, boolean queue) {
        String target = selectedHierarchyTarget;
        if (target.isBlank()) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Сначала выберите армию, корпус или дивизию"), true);
            return;
        }
        double[] center = hierarchyCenter(target);
        double destinationX = kind == Squads.Kind.MOVE || kind == Squads.Kind.RETREAT ? center[0] : x;
        double destinationZ = kind == Squads.Kind.MOVE || kind == Squads.Kind.RETREAT ? center[1] : z;
        CommandMode.send(new OrderPacket(OrderPacket.HIERARCHY_ORDER, List.of(), kind.ordinal(),
                destinationX, destinationZ, target, queue, 0));
    }

    public static String selectedPersistentSquadId() { return selectedPersistentSquadId; }

    public static void setSelectedSquad(String squadId) {
        selectedPersistentSquadId = squadId == null ? "" : squadId;
    }

    /** Manual Warcraft selection is a mixed temporary command layer, never scoped to the last Total War card. */
    private static void leavePersistentSquadCommandScope() {
        selectedPersistentSquadId = "";
    }

    private static void requestPersistentSquads() {
        CommandMode.send(new OrderPacket(OrderPacket.SQUAD_LIST, List.of(), 0, 0, 0, "", false, 0));
    }

    /** Refresh the visible squad catalogue after a successful create/split operation. */
    public static void refreshPersistentSquads() {
        requestPersistentSquads();
    }

    private void selectPersistentSquad(int index) {
        List<SquadCard> cards = persistentSquadCards;
        if (index < 0 || index >= cards.size()) {
            requestPersistentSquads();
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Список обновлён: отрядов " + cards.size()), true);
            return;
        }
        SquadCard card = cards.get(index);
        if (card.temporary()) {
            // A temporary group is an ephemeral selection lease, not a permanent
            // squad RPC target. Re-select its exact recipients without changing roster data.
            boolean additive = minecraft != null && minecraft.options.keyShift.isDown();
            CommandMode.setSelection(card.members(), additive);
            setSelectedSquad("");
            rememberFormationYaw(card.members(), card.yaw());
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Выбрана временная группа · участников: " + card.members().size()), true);
            return;
        }
        boolean additive = minecraft != null && minecraft.options.keyShift.isDown();
        CommandMode.formationSpacing = net.minecraft.util.Mth.clamp(
                Double.isFinite(card.spacing()) ? card.spacing() : 1.7D, 1.35D, 2.15D);
        CommandMode.send(new OrderPacket(OrderPacket.SQUAD_SELECT, List.of(), 0, 0, 0,
                card.id(), false, additive ? 1 : 0));
    }

    private static volatile Settlement incomingSettlement;
    private Settlement settlement = incomingSettlement;
    private boolean settlementOpen;
    private int conceptLeftPanel = -1;
    private int conceptRightPanel = -1;
    private boolean buildOpen;
    private boolean recruitOpen;
    private boolean npcCreateOpen;
    /** One shared authoring window switches between canonical people and troop squads. */
    private boolean creatorTroopsTab;
    private boolean creatorArmyTab;
    private String armyNameDraft = "Новая_армия";
    private String armyRequestId = java.util.UUID.randomUUID().toString().replace("-", "");
    private final java.util.LinkedHashMap<String,Integer> armyComposition = new java.util.LinkedHashMap<>();
    private static final String[][] STRATEGIC_ARMY_TYPES = {
            {"levy","Ополчение"},{"spear","Копейщики"},{"archer","Лучники"},
            {"cavalry","Конница"},{"knight","Рыцари"},{"siege","Осадные машины"}
    };
    /** Built-in wf_people profession IDs; custom datapack IDs remain editable in the profession field. */
    private static final String[] QUICK_PROFESSIONS = {
            "none","laborer","farmer","builder","lumberjack","porter","sawyer","stonemason",
            "rancher","shepherd","butcher","hunter","beekeeper","gardener","fisher","miller",
            "baker","tanner","weaver","jeweler","armorer","weaponsmith","alchemist","herbalist",
            "mage","priest","merchant","innkeeper","healer","sailor","shipwright","potter",
            "mint_worker","foundryman","metallurgist","siege_engineer","stablehand","administrator",
            "scribe","forester","trainer","miner","cook","salt_worker","brewer","smith","guard",

    };
    private String npcNameDraft = "Поселенец";
    private String npcProfessionDraft = "none";
    private String npcGenderDraft = "m";
    private String npcCultureDraft = "none";
    private String npcTraitsDraft = "none";
    private String npcAgeDraft = "25";
    private String npcOriginDraft = "creative_spawn";
    private final List<String> npcVisualProfiles = new ArrayList<>();
    private int npcVisualProfileIndex;
    private float npcPreviewYaw, npcPreviewZoom = 1.0F;
    private boolean npcPreviewDragging;
    private double npcPreviewLastX;
    private String npcCreateField = "name";
    /** The next keystroke replaces the selected field instead of appending to its default value. */
    private boolean npcFieldReplacePending;
    private int npcCreateCount = 1;
    private int recruitCount=1;
    private String selectedRecruitType="";
    /** Multi-archetype queue; each entry becomes its own persistent specialized squad. */
    private final java.util.LinkedHashMap<String,Integer> recruitBatch=new java.util.LinkedHashMap<>();
    private int recruitScroll;
    private record RecruitOption(String id,String name,String role,int cost,double upkeep,
                                 String building,Map<String,Integer> supply,String description) {}
    private final List<RecruitOption> recruitOptions=new ArrayList<>();
    private boolean workAreaDrag;
    /** Total-War right-drag: ground anchor to facing vector for physical unit formation. */
    private boolean formationDrag;
    private boolean formationDragMoved;
    private double formationDragMouseX, formationDragMouseY;
    private Vec3 formationDragStart, formationDragEnd;
    // Left-drag moves an already selected force using its last stretched footprint.
    private boolean formationMoveDragCandidate, formationMoveDragMoved;
    private double formationMoveMouseX, formationMoveMouseY;
    private Vec3 formationMoveDragStart, formationMoveDragEnd;
    private int lastDraggedColumns;
    private int lastDraggedType = -1;
    private double lastDraggedSpacing = 1.7D;
    private double formationDragDepthScale = 1.0D;
    private double lastDraggedDepthScale = 1.0D;
    /** Independent distance between ranks; defaults to lateral spacing for legacy layouts. */
    private double formationDragRankSpacing = 1.7D;
    private double lastDraggedRankSpacing = 1.7D;
    /** Last deployed front endpoints; handles edit this exact frontage without rotating it. */
    private Vec3 lastDraggedFrontLeft, lastDraggedFrontRight;
    private long lastRestoredSquadPayloadRevision = -1L;
    private List<String> lastDraggedFrontIds = List.of();
    private double lastDraggedFrontYaw;
    private boolean formationEdgeDrag, formationEdgeDragMoved;
    private boolean formationDepthDrag, formationDepthDragMoved;
    private double formationDepthMouseX, formationDepthMouseY;
    private double formationDepthStartScale = 1.0D;
    private Vec3 formationDepthStartPoint;
    private boolean formationRankDrag, formationRankDragMoved;
    private double formationRankMouseX, formationRankMouseY, formationRankStartSpacing = 1.7D;
    private Vec3 formationRankStartPoint;
    private boolean formationEdgeMoveLeft;
    private double formationEdgeMouseX, formationEdgeMouseY;
    private Vec3 formationEdgeDragPoint;
    private int workMode = -1;
    private int workOverlay = 2;    private boolean workPaletteOpen;
    /** The '+' command-card slot switches between unit orders and commander abilities. */
    private boolean commanderCommandPage;
    /** Third command-card page exposes selectable permanent squads. */
    private boolean controlGroupCommandPage;
    /** Fourth command-card page exposes NPC creation and mixed-squad authoring. */
    private boolean npcCommandPage;
    /** Fifth command-card page exposes all formation presets and facing controls. */
    private boolean formationCommandPage;
    private BlockPos cachedTreeOrigin;
    private TreeBounds cachedTreeBounds;
    private final java.util.LinkedHashMap<Long, TreeBounds> treeBoundsCache = new java.util.LinkedHashMap<>();
    private String treePreviewKey = "";
    private long treePreviewRefresh = Long.MIN_VALUE;
    private List<TreeBounds> treePreviewBounds = List.of();
    private record TreeBounds(int minX, int minY, int minZ, int maxX, int maxY, int maxZ, Set<Long> blocks, BlockPos trunk, Set<TreeEdge> edges) {}
    private record TreeEdge(long a,long b) {}
    private record TreeFaceEdge(long a,long b,int axis,int plane) {}
    private record TreeLine(int axis,int fixedA,int fixedB) {}
        /** Explicit forestry targets are trunk seeds; the server expands each to its connected tree. */
    private final LinkedHashMap<Long, BlockPos> selectedTreeSeeds = new LinkedHashMap<>();
    private final LinkedHashMap<Long, TreeBounds> selectedTreeBounds = new LinkedHashMap<>();
    /** Shift-clicked polygon vertices retain their individual surface heights. */
    private final List<Colony.WorkPoint> workPolygonPoints = new ArrayList<>();
    private int treeRenderBudget = 1200;
    private BlockPos workCornerA, workCornerB;
    private int workBoxMinY, workBoxMaxY;


    private Squads.Kind pendingOrderKind;
    private static final Map<Integer, CommandSelection.Snapshot> CONTROL_GROUPS = new HashMap<>();
    private final List<BuildGhost.Def> defs = new ArrayList<>();
    private record ConstructionGhost(int x, int y, int z, String block) {}
    private record PreviewBlock(int x, int y, int z, String block, Map<String, String> properties, boolean empty) {}
    private final List<ConstructionGhost> constructionGhosts = new ArrayList<>();
    private final Map<String, Integer> stock = new HashMap<>();
    private final List<BuildGhost.Rect> taken = new ArrayList<>();
    private int colX, colZ, scroll, refreshIn, squadRefreshIn;
    private String colName = "", buildError = "", cat = "";
    private int builderCount, builderSpecialists;
    private List<Map<String,Object>> constructionProgress=List.of();
    private BuildGhost.Def picked;
    private int[] ghostAt;
    private String ghostMsg = "";
    private final List<PreviewBlock> previewBlocks = new ArrayList<>();
    private int previewSx = 1, previewSy = 1, previewSz = 1;
    private int ghostRotation, ghostHeight;
    private String latestBuildRequestId = "";
    private int expectedPreviewOffset = 0;
    private int previewTotal = 0;
    private boolean previewAssemblyComplete = false;
    private boolean instantBuild, canInstantBuild;
    private String previewError = "";
    private int ghostAlpha = 92, ghostValidRgb = 0x55E69A, ghostInvalidRgb = 0xFF5555;
    private int ghostPalette;

    public CommandScreen() { super(Component.literal("Командный режим")); }

    @SuppressWarnings("unchecked")
    public static void setSettlementPayload(String payload) {
        try {
            Map<String, Object> m = (Map<String, Object>) Json.parse(payload);
            Defs defs = new Defs();
            if (m.get("defs") instanceof List<?> raw) for (Object o : raw) if (o instanceof String id) defs.add(id);
            incomingSettlement = Settlement.fromJson((String) m.get("s"), defs);
            CommandScreen screen = CommandMode.currentCommandView();
            if (screen != null) screen.setSettlement(incomingSettlement);
        } catch (RuntimeException ex) {
            org.slf4j.LoggerFactory.getLogger("wf_troops").error("Не удалось подключить модель поселения к общей RTS-панели", ex);
        }
    }
    public void setSettlement(Settlement model) { settlement = model; }

    /**
     * Maps the live mixed RTS selection back to canonical settlement worker IDs.
     * Physical entity UUIDs are intentionally resolved through WFWorker.workerId,
     * not guessed from Character UUIDs.
     */
    public static List<Integer> selectedSettlementWorkerIds() {
        CommandScreen screen = CommandMode.currentCommandView();
        if (screen == null || screen.settlement == null || screen.minecraft == null
                || screen.minecraft.level == null) return List.of();
        Set<String> selected = new HashSet<>(CommandMode.selected());
        if (selected.isEmpty()) return List.of();
        LinkedHashSet<Integer> ids = new LinkedHashSet<>();
        for (net.minecraft.world.entity.Entity entity : screen.minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living)
                    || !selected.contains(entity.getUUID().toString())
                    || !CommandMode.isWorkerEntity(living)) continue;
            try {
                java.lang.reflect.Field field = entity.getClass().getField("workerId");
                int workerId = field.getInt(entity);
                if (workerId > 0 && screen.settlement.worker(workerId) != null) ids.add(workerId);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                // An unloaded or non-settlement worker is not assignable to this colony.
            }
            if (ids.size() >= 200) break;
        }
        return List.copyOf(ids);
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }
    @Override public void removed() { CommandMode.onCommandViewRemoved(this); }

    double mouseX() { return mx; }
    double mouseY() { return my; }

    /** Мышь занята делом (рамка, вращение, панель) - край экрана не двигает камеру. */
    boolean busyWithMouse() { return dragging || midDrag || overPanel(mx, my); }

    // ---------- данные стройки ----------
    @SuppressWarnings("unchecked")
    void setBuilds(String json) {
        try {
            Map<String, Object> m = (Map<String, Object>) Json.parse(json);
            String responseRequestId = String.valueOf(m.getOrDefault("requestId", ""));
            int responseOffset = m.get("previewOffset") instanceof Number n ? n.intValue() : 0;
            // Reject delayed pages from an older selection/rotation and duplicate/out-of-order
            // pages from the current request. Only the exact expected page may mutate the ghost.
            if (latestBuildRequestId.isEmpty() || !latestBuildRequestId.equals(responseRequestId)
                    || previewAssemblyComplete || responseOffset != expectedPreviewOffset) return;
            if (responseOffset == 0) {
                defs.clear(); stock.clear(); taken.clear(); constructionGhosts.clear();
            }
            buildError = "";
            if (m.get("error") != null) buildError = String.valueOf(m.get("error"));
            colName = String.valueOf(m.getOrDefault("colony", ""));
            colX = ((Number) m.getOrDefault("cx", 0)).intValue();
            colZ = ((Number) m.getOrDefault("cz", 0)).intValue();
            builderCount = ((Number)m.getOrDefault("builderCount",0)).intValue();
            builderSpecialists = ((Number)m.getOrDefault("builderSpecialists",0)).intValue();
            constructionProgress=new ArrayList<>();
            if(m.get("constructionProgress") instanceof List<?> rows)for(Object row:rows)
                if(row instanceof Map<?,?> values){Map<String,Object> copy=new LinkedHashMap<>();for(var entry:values.entrySet())if(entry.getKey() instanceof String key)copy.put(key,entry.getValue());constructionProgress.add(copy);}
            defs.clear();
            defs.addAll(BuildGhost.parseDefs(m.get("defs")));
            recruitOptions.clear();
            if(m.get("units") instanceof List<?> unitRows)for(Object rawUnit:unitRows){
                if(!(rawUnit instanceof Map<?,?> unit))continue;
                Map<String,Integer> supply=new TreeMap<>();
                if(unit.get("supply") instanceof Map<?,?> costs)
                    for(var entry:costs.entrySet())if(entry.getValue() instanceof Number amount)
                        supply.put(String.valueOf(entry.getKey()),amount.intValue());
                recruitOptions.add(new RecruitOption(String.valueOf(unit.get("id")),
                        String.valueOf(unit.get("name")),String.valueOf(unit.get("role")),
                        unit.get("cost") instanceof Number cost?cost.intValue():0,
                        unit.get("upkeep") instanceof Number upkeep?upkeep.doubleValue():0.0,
                        String.valueOf(unit.get("building")),Map.copyOf(supply),
                        unit.get("description")==null?"":String.valueOf(unit.get("description"))));
            }
            if(selectedRecruitType.isBlank()&&!recruitOptions.isEmpty())
                selectedRecruitType=recruitOptions.get(0).id();
            stock.clear();
            if (m.get("stock") instanceof Map<?, ?> s) for (var e : s.entrySet()) stock.put(String.valueOf(e.getKey()), ((Number) e.getValue()).intValue());
            taken.clear();
            if (m.get("taken") instanceof List<?> l) for (Object o : l) {
                Map<String, Object> t = (Map<String, Object>) o;
                taken.add(new BuildGhost.Rect(((Number) t.get("x")).doubleValue(), ((Number) t.get("z")).doubleValue(), ((Number) t.get("sx")).intValue(), ((Number) t.get("sz")).intValue()));
            }
            if (responseOffset == 0) {
                previewBlocks.clear();
                previewTotal = m.get("previewTotal") instanceof Number total ? Math.max(0, total.intValue()) : 0;
            }
            previewError = m.get("previewError") == null ? "" : String.valueOf(m.get("previewError"));
            canInstantBuild = Boolean.TRUE.equals(m.get("canInstant"));
            if (m.get("previewSize") instanceof List<?> size && size.size() >= 3) {
                previewSx = ((Number) size.get(0)).intValue();
                previewSy = ((Number) size.get(1)).intValue();
                previewSz = ((Number) size.get(2)).intValue();
            }
            if (m.get("preview") instanceof List<?> preview) for (Object raw : preview) {
                if (!(raw instanceof Map<?, ?> row)) continue;
                Map<String, String> properties = new LinkedHashMap<>();
                if (row.get("properties") instanceof Map<?, ?> rawProperties)
                    for (var entry : rawProperties.entrySet())
                        properties.put(String.valueOf(entry.getKey()), String.valueOf(entry.getValue()));
                previewBlocks.add(new PreviewBlock(
                        ((Number) row.get("x")).intValue(), ((Number) row.get("y")).intValue(),
                        ((Number) row.get("z")).intValue(), String.valueOf(row.get("block")), Map.copyOf(properties),
                        Boolean.TRUE.equals(row.get("empty"))));
            }
            if (Boolean.TRUE.equals(m.get("previewTruncated"))) previewError = "Схема передана не полностью";
            int nextOffset = responseOffset + (m.get("preview") instanceof List<?> page ? page.size() : 0);
            if (Boolean.TRUE.equals(m.get("previewHasMore")) && nextOffset > responseOffset) {
                expectedPreviewOffset = nextOffset;
                sendBuildPreviewPage(nextOffset);
            } else {
                expectedPreviewOffset = 0;
                if (previewTotal > 0 && previewBlocks.size() != previewTotal)
                    previewError = "Получены не все ячейки чертежа: " + previewBlocks.size() + "/" + previewTotal;
                previewAssemblyComplete = true;
            }
            constructionGhosts.clear();
            if (m.get("construction") instanceof List<?> blocks) for (Object o : blocks) {
                if (!(o instanceof Map<?, ?> t)) continue;
                constructionGhosts.add(new ConstructionGhost(
                        ((Number) t.get("x")).intValue(), ((Number) t.get("y")).intValue(),
                        ((Number) t.get("z")).intValue(), (t.get("block") instanceof String block ? block : "minecraft:stone")));
            }
        } catch (RuntimeException ex) {
            buildError = "Не удалось прочитать список зданий";
        }
    }

    private void requestBuilds() {
        latestBuildRequestId = java.util.UUID.randomUUID().toString();
        expectedPreviewOffset = 0;
        previewTotal = 0;
        previewAssemblyComplete = false;
        previewBlocks.clear();
        sendBuildPreviewPage(0);
        refreshIn = 40;
    }

    private void sendBuildPreviewPage(int offset) {
        CommandMode.send(new OrderPacket(OrderPacket.BUILD_LIST, List.of(), ghostRotation,
                CommandMode.RIG.fx, CommandMode.RIG.fz, picked == null ? "" : picked.id(), false,
                Math.max(0, offset), latestBuildRequestId));
    }

    private void toggleBuild() {
        buildOpen = !buildOpen;
        // Reset selection before issuing the first request. Previously requestBuilds()
        // captured the previous panel's picked definition and only then cleared it,
        // so the accepted response could render a stale building ghost.
        picked = null;
        if (buildOpen) {
            recruitOpen = false;
            npcCreateOpen = false;
            conceptRightPanel = 3;
            requestBuilds();
        } else {
            // Invalidate in-flight responses after the panel closes; a late packet must
            // not repopulate hidden construction state or resurrect the previous ghost.
            latestBuildRequestId = "";
            previewAssemblyComplete = true;
            expectedPreviewOffset = 0;
            previewBlocks.clear();
            previewError = "";
            ghostAt = null;
            ghostMsg = "";
        }
    }
    private static final String[] WORK_LABELS = {"целые деревья", "камень", "руда", "расчистка", "выравнивание", "урожай", "мёд", "лекарственные растения", "снести указанный блок"};
    private void toggleWorkPalette() {
        workPaletteOpen = !workPaletteOpen;
        if (workPaletteOpen) { buildOpen = false; recruitOpen = false; npcCreateOpen = false; }
        else if (workMode >= 0) workMode = -1;
    }

    private int workPaletteX() { return Math.max(8, width / 2 - 144); }
    private int workPaletteY() { return Math.max(36, height - 196); }
    private boolean insideWorkPalette(double x, double y) {
        return workPaletteOpen && x >= workPaletteX() && x < workPaletteX() + 288
                && y >= workPaletteY() && y < workPaletteY() + 116;
    }
    private void chooseWorkMode(int mode) {
        workMode = mode >= 0 && mode < WORK_LABELS.length ? mode : -1;
        workPaletteOpen = false;
        workAreaDrag = false;
        selectedTreeSeeds.clear();
        selectedTreeBounds.clear();
        workPolygonPoints.clear();
        workCornerA = null; workCornerB = null;
        cachedTreeOrigin = null;
        cachedTreeBounds = null;
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                workMode < 0 ? "Выбор рабочих участков выключен"
                        : "Рабочая задача: " + WORK_LABELS[workMode] + " · протяните область ЛКМ или нажмите по дереву"), true);
    }

    private void cycleWorkMode() {
        workMode = (workMode + 1) % (WORK_LABELS.length + 1);
        if (workMode == WORK_LABELS.length) workMode = -1;
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                workMode < 0 ? "Режим выбора участков выключен" :
                        "Выделите участок для задачи: " + WORK_LABELS[workMode] + " · Y — сменить задачу · O — видимость"), true);
    }
    /** Maps the exact block under the rendered camera cursor to a worker task. */
    private int contextualWorkMode(BlockPos pos) {
        if (pos == null || minecraft == null || minecraft.level == null) return -1;
        BlockState state = minecraft.level.getBlockState(pos);
        if (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)) return 0; // axe
        if (state.is(BlockTags.COAL_ORES) || state.is(BlockTags.IRON_ORES)
                || state.is(BlockTags.COPPER_ORES) || state.is(BlockTags.GOLD_ORES)
                || state.is(BlockTags.REDSTONE_ORES) || state.is(BlockTags.LAPIS_ORES)
                || state.is(BlockTags.DIAMOND_ORES) || state.is(BlockTags.EMERALD_ORES)) return 2; // pickaxe / ore
        if (state.is(BlockTags.BASE_STONE_OVERWORLD) || state.is(BlockTags.STONE_ORE_REPLACEABLES)) return 1;
        if (state.is(BlockTags.BEEHIVES)) return 6;
        if (state.is(BlockTags.CROPS) || state.is(BlockTags.BEE_GROWABLES)) return 5;
        if (state.is(BlockTags.FLOWERS) || state.is(BlockTags.SMALL_FLOWERS)) return 7;
        if (state.is(BlockTags.SAPLINGS)) return 3;
        return -1;
    }

    private void sendContextualWork(BlockPos hit, int mode) {
        List<String> workers = selectedWorkerIds();
        if (workers.isEmpty() || hit == null || mode < 0) return;
        Vec3 a, b;
        int radius = 0;
        if (mode == 0) {
            TreeBounds tree = treeBounds(hit);
            BlockPos trunk = nearestTreeLog(hit);
            if (tree == null || trunk == null) {
                if (minecraft.player != null) minecraft.player.displayClientMessage(
                        Component.literal("Не удалось определить ствол дерева под курсором"), true);
                return;
            }
            // A single-tree click sends the exact trunk block, not the canopy bounding box.
            // The server expands this seed to the connected log component, so a nearby
            // tree cannot be accidentally included just because its crown overlaps.
            a = new Vec3(trunk.getX() + 0.5D, trunk.getY() + 0.5D, trunk.getZ() + 0.5D);
            b = a;
            radius = 0;
        } else {
            // The work zone is a single exact block column and exact Y level.
            Vec3 exactCenter = new Vec3(hit.getX() + 0.5D, hit.getY() + 0.5D, hit.getZ() + 0.5D);
            a = exactCenter;
            b = exactCenter;
        }
        int previous = workMode;
        workMode = mode;
        sendWorkArea(a, b, radius);
        workMode = previous;
        if (minecraft.player != null) minecraft.player.displayClientMessage(
                Component.literal("Контекстный приказ: " + WORK_LABELS[mode] + " · блок "
                        + hit.getX() + " " + hit.getY() + " " + hit.getZ()), true);
    }

    /** Draw a small in-world box around the exact voxel hit by the cursor ray. */
    private void drawExactBlockTarget(GuiGraphics g, BlockPos pos, int color, int w, int h) {
        if (pos == null || CommandMode.vp == null) return;
        double x=pos.getX(), y=pos.getY(), z=pos.getZ();
        double[][] c={
                {x,y,z},{x+1,y,z},{x+1,y,z+1},{x,y,z+1},
                {x,y+1,z},{x+1,y+1,z},{x+1,y+1,z+1},{x,y+1,z+1}
        };
        double[][] p=new double[8][];
        for(int i=0;i<8;i++) p[i]=projectWorld(c[i][0]-CommandMode.cam.x,
                c[i][1]-CommandMode.cam.y,c[i][2]-CommandMode.cam.z,w,h);
        int[][] edges={{0,1},{1,2},{2,3},{3,0},{4,5},{5,6},{6,7},{7,4},{0,4},{1,5},{2,6},{3,7}};
        for(int[] e:edges) if(p[e[0]][2]>0&&p[e[1]][2]>0)
            line(g,p[e[0]][0],p[e[0]][1],p[e[1]][0],p[e[1]][1],color);
    }


    /** Soft projected wireframe for the entity physically under the RTS cursor. */
    private void drawEntityTarget(GuiGraphics g, LivingEntity entity, int color, int w, int h) {
        if (entity == null || !entity.isAlive()) return;
        AABB box = entity.getBoundingBox().inflate(0.035D);
        double[][] corners = {
                {box.minX,box.minY,box.minZ},{box.maxX,box.minY,box.minZ},
                {box.maxX,box.minY,box.maxZ},{box.minX,box.minY,box.maxZ},
                {box.minX,box.maxY,box.minZ},{box.maxX,box.maxY,box.minZ},
                {box.maxX,box.maxY,box.maxZ},{box.minX,box.maxY,box.maxZ}
        };
        double[][] projected=new double[8][];
        for(int i=0;i<8;i++) projected[i]=projectWorld(corners[i][0]-CommandMode.cam.x,
                corners[i][1]-CommandMode.cam.y,corners[i][2]-CommandMode.cam.z,w,h);
        int[][] edges={{0,1},{1,2},{2,3},{3,0},{4,5},{5,6},{6,7},{7,4},{0,4},{1,5},{2,6},{3,7}};
        for(int[] edge:edges) if(projected[edge[0]][2]>0&&projected[edge[1]][2]>0)
            line(g,projected[edge[0]][0],projected[edge[0]][1],
                    projected[edge[1]][0],projected[edge[1]][1],color);
    }

    /** Context cursor uses actual vanilla item sprites, not hand-drawn weapon glyphs. */
    private void drawTargetCursor(GuiGraphics g, int x, int y, String label, boolean sword, int color) {
        int bx=Math.max(4,Math.min(width-126,x+14)), by=Math.max(4,Math.min(height-26,y+12));
        g.fill(bx-4,by-4,bx+120,by+18,0xB910141D);
        g.renderOutline(bx-4,by-4,124,22,(color & 0x00FFFFFF) | 0x77000000);
        net.minecraft.world.item.Item icon = sword
                ? net.minecraft.world.item.Items.IRON_SWORD : net.minecraft.world.item.Items.LEAD;
        g.renderItem(new ItemStack(icon),bx+1,by+1);
        g.drawString(font,label,bx+21,by+3,color,false);
    }

    /** Vanilla item icon communicates the required tool; no hand-drawn tool glyphs. */
    private void drawToolCursor(GuiGraphics g, int x, int y, int mode) {
        if (mode < 0 || mode >= WORK_LABELS.length) return;
        int color = mode == 8 ? 0xFFFF8A78 : 0xFFB9D8C5;
        int bx=Math.min(width-118,x+14), by=Math.min(height-30,y+12);
        g.fill(bx-4,by-4,bx+112,by+18,0xB910141D);
        g.renderOutline(bx-4,by-4,116,22,0x665F7184);
        net.minecraft.world.item.Item tool = switch (mode) {
            case 0 -> net.minecraft.world.item.Items.IRON_AXE;
            case 1, 2, 8 -> net.minecraft.world.item.Items.IRON_PICKAXE;
            case 3, 4 -> net.minecraft.world.item.Items.IRON_SHOVEL;
            case 5 -> net.minecraft.world.item.Items.IRON_HOE;
            case 6 -> net.minecraft.world.item.Items.GLASS_BOTTLE;
            case 7 -> net.minecraft.world.item.Items.SHEARS;
            default -> net.minecraft.world.item.Items.IRON_SHOVEL;
        };
        g.renderItem(new ItemStack(tool), bx, by - 1);
        String label = mode==0 ? "Рубка дерева" : mode==1 ? "Добыча камня"
                : mode==2 ? "Добыча руды" : mode==3 ? "Расчистка"
                : mode==5 ? "Сбор урожая" : mode==7 ? "Сбор растений"
                : mode==8 ? "Снос блока" : WORK_LABELS[mode];
        g.drawString(font,label,bx+20,by+3,color,false);
    }

    private void sendTreeSelection() {
        List<String> workers=selectedWorkerIds();
        if(workers.isEmpty()||selectedTreeSeeds.isEmpty())return;
        List<BlockPos> seeds=new ArrayList<>(selectedTreeSeeds.values());
        int minX=seeds.stream().mapToInt(BlockPos::getX).min().orElse(0);
        int maxX=seeds.stream().mapToInt(BlockPos::getX).max().orElse(0);
        int minZ=seeds.stream().mapToInt(BlockPos::getZ).min().orElse(0);
        int maxZ=seeds.stream().mapToInt(BlockPos::getZ).max().orElse(0);
        int centerX=(minX+maxX)/2,centerZ=(minZ+maxZ)/2;
        int halfX=Math.min(64,(maxX-minX+1)/2),halfZ=Math.min(64,(maxZ-minZ+1)/2);
        StringBuilder target=new StringBuilder(workOverlay+":0:"+halfX+":"+halfZ+"|trees");
        for(BlockPos seed:seeds)target.append(';').append(seed.getX()).append(',').append(seed.getY()).append(',').append(seed.getZ());
        CommandMode.send(new OrderPacket(OrderPacket.WORK_AREA,workers,0,centerX,centerZ,target.toString(),false,Math.max(halfX,halfZ)));
        CommandMode.marker=new Vec3(centerX,seeds.get(0).getY(),centerZ);
        CommandMode.markerUntil=System.currentTimeMillis()+1800;
        if(minecraft.player!=null)minecraft.player.displayClientMessage(
                Component.literal("Лесной приказ отправлен · деревьев: "+seeds.size()+" · рабочих: "+workers.size()),true);
        selectedTreeSeeds.clear();
        selectedTreeBounds.clear();
    }

    private void toggleTreeSeed(BlockPos hit) {
        BlockPos trunk=nearestTreeLog(hit);
        if(trunk==null||treeBounds(hit)==null)return;
        long key=trunk.asLong();
        if(selectedTreeSeeds.containsKey(key)){selectedTreeSeeds.remove(key);selectedTreeBounds.remove(key);}
        else if(selectedTreeSeeds.size()<48){selectedTreeSeeds.put(key,trunk.immutable());TreeBounds tree=treeBounds(trunk);if(tree!=null)selectedTreeBounds.put(key,tree);}
        if(minecraft.player!=null)minecraft.player.displayClientMessage(
                Component.literal("Выбрано деревьев: "+selectedTreeSeeds.size()+" · Shift+клик — добавить/убрать · Enter — назначить"),true);
    }

    private void addPolygonVertex(double x,double y) {
        Vec3 point=CommandMode.groundAt(minecraft,worldX(x),worldY(y));
        if(point==null)return;
        int px=(int)Math.floor(point.x),py=(int)Math.floor(point.y),pz=(int)Math.floor(point.z);
        if(workPolygonPoints.size()>=48)return;
        if(!workPolygonPoints.isEmpty()){
            Colony.WorkPoint last=workPolygonPoints.get(workPolygonPoints.size()-1);
            if(last.x()==px&&last.z()==pz)return;
        }
        workPolygonPoints.add(new Colony.WorkPoint(px,py,pz));
        if(minecraft.player!=null)minecraft.player.displayClientMessage(
                Component.literal("Вершин участка: "+workPolygonPoints.size()+" · высота "+py+" · Enter — завершить"),true);
    }

    private void sendPolygonWorkArea() {
        if(workPolygonPoints.size()<3||workMode<0)return;
        List<String> workers=selectedWorkerIds();
        if(workers.isEmpty()){
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal("Выделите рабочих поселения"),true);
            return;
        }
        int minX=workPolygonPoints.stream().mapToInt(Colony.WorkPoint::x).min().orElse(0);
        int maxX=workPolygonPoints.stream().mapToInt(Colony.WorkPoint::x).max().orElse(0);
        int minZ=workPolygonPoints.stream().mapToInt(Colony.WorkPoint::z).min().orElse(0);
        int maxZ=workPolygonPoints.stream().mapToInt(Colony.WorkPoint::z).max().orElse(0);
        if(maxX-minX>128||maxZ-minZ>128){
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal("Полигон слишком велик: максимальный размер 129×129 блоков"),true);
            return;
        }
        int centerX=(minX+maxX)/2,centerZ=(minZ+maxZ)/2;
        int halfX=Math.min(64,(maxX-minX+1)/2),halfZ=Math.min(64,(maxZ-minZ+1)/2);
        StringBuilder target=new StringBuilder(workOverlay+":0:"+halfX+":"+halfZ+"|polygon");
        for(Colony.WorkPoint point:workPolygonPoints)
            target.append(';').append(point.x()).append(',').append(point.y()).append(',').append(point.z());
        CommandMode.send(new OrderPacket(OrderPacket.WORK_AREA,workers,workMode,centerX,centerZ,
                target.toString(),false,Math.max(halfX,halfZ)));
        CommandMode.marker=new Vec3(centerX,workPolygonPoints.get(0).y(),centerZ);
        CommandMode.markerUntil=System.currentTimeMillis()+1800;
        if(minecraft.player!=null)minecraft.player.displayClientMessage(
                Component.literal("Полигональный участок назначен · вершин: "+workPolygonPoints.size()
                        +" · перепад высот: "+(workPolygonPoints.stream().mapToInt(Colony.WorkPoint::y).max().orElse(0)
                        -workPolygonPoints.stream().mapToInt(Colony.WorkPoint::y).min().orElse(0))+" бл."),true);
        workPolygonPoints.clear();
    }

    private void sendBlockWorkBox() {
        if(workCornerA==null||workCornerB==null||workMode<0)return;
        List<String> workers=selectedWorkerIds();
        if(workers.isEmpty()){
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal("Выделите рабочих поселения"),true);
            return;
        }
        int minX=Math.min(workCornerA.getX(),workCornerB.getX()),maxX=Math.max(workCornerA.getX(),workCornerB.getX());
        int minZ=Math.min(workCornerA.getZ(),workCornerB.getZ()),maxZ=Math.max(workCornerA.getZ(),workCornerB.getZ());
        int centerX=(minX+maxX)/2,centerZ=(minZ+maxZ)/2;
        int halfX=(maxX-minX+1)/2,halfZ=(maxZ-minZ+1)/2;
        int level=(workBoxMinY+workBoxMaxY)/2;
        String target=workOverlay+":"+level+":"+halfX+":"+halfZ+"|box;"
                +minX+","+workBoxMinY+","+minZ+";"+maxX+","+workBoxMaxY+","+maxZ;
        CommandMode.send(new OrderPacket(OrderPacket.WORK_AREA,workers,workMode,centerX,centerZ,target,false,Math.max(halfX,halfZ)));
        CommandMode.marker=new Vec3(centerX,level,centerZ);
        CommandMode.markerUntil=System.currentTimeMillis()+1800;
        if(minecraft.player!=null)minecraft.player.displayClientMessage(
                Component.literal("Блочная область назначена · "+(maxX-minX+1)+"×"+(maxZ-minZ+1)
                        +"×"+(workBoxMaxY-workBoxMinY+1)+" · Y "+workBoxMinY+"…"+workBoxMaxY),true);
        workCornerA=null;workCornerB=null;
    }

    private void sendWorkArea(Vec3 a, Vec3 b, int radius) {
        List<String> workers = selectedWorkerIds();
        if (workers.isEmpty()) {
            minecraft.player.displayClientMessage(Component.literal("Для добычи и земляных работ выделите рабочих поселения"), true);
            return;
        }
        double x = (a.x + b.x) * 0.5, z = (a.z + b.z) * 0.5;
        int y = (int) Math.floor((a.y + b.y) * 0.5);
        int halfX = Math.min(64, (int) Math.ceil(Math.abs(b.x - a.x) * 0.5));
        int halfZ = Math.min(64, (int) Math.ceil(Math.abs(b.z - a.z) * 0.5));
        int extent = Math.max(halfX, halfZ);
        CommandMode.send(new OrderPacket(OrderPacket.WORK_AREA, workers, workMode,
                x, z, workOverlay + ":" + y + ":" + halfX + ":" + halfZ, false, extent));
        CommandMode.marker = new Vec3(x, y, z);
        CommandMode.markerUntil = System.currentTimeMillis() + 1800;
    }

    private int zoomSliderX() { return width / 2 - 100; }
    private int zoomSliderY() { return height - 25; }
    private static final int ZOOM_SLIDER_W = 200;
    private static double activeCameraMaxZoom() {
        return CommandMode.RIG.view == CameraRig.View.HYBRID ? CameraRig.MAX_ZOOM : 96.0D;
    }
    private void setZoomFromMouse(double x) {
        double t = Math.max(0, Math.min(1, (x - zoomSliderX()) / ZOOM_SLIDER_W));
        CommandMode.RIG.setZoom(CameraRig.MIN_ZOOM + t * (activeCameraMaxZoom() - CameraRig.MIN_ZOOM));
    }
    private int heightWidgetX() { return Math.max(4, width - 174); }
    private int heightWidgetY() { return height - 54; }
    private boolean overHeightWidget(double x, double y) {
        return x >= heightWidgetX() && x <= width - 4 && y >= heightWidgetY() && y <= heightWidgetY()+22;
    }
    private void drawHeightWidget(GuiGraphics g) {
        int x = heightWidgetX(), y = heightWidgetY();
        CameraRig rig = CommandMode.RIG;
        boolean locked = rig.heightLockedFor(rig.view);
        g.fill(x, y, width - 4, y + 22, 0xD9101721);
        g.renderOutline(x, y, width - x - 4, 22, locked ? 0xFFCEB56E : 0xFF526D83);
        g.fill(x + 4, y + 4, x + 21, y + 18, 0xFF263747);
        g.drawCenteredString(font, "−", x + 12, y + 7, 0xFFE8EDF5);
        g.fill(x + 24, y + 4, x + 105, y + 18, 0xFF111C28);
        String value = heightEditing ? heightInput + "_" : String.format(Locale.ROOT, "%.0f", rig.heightAbovePlayer);
        g.drawCenteredString(font, value + " бл.", x + 64, y + 7, 0xFFE8EDF5);
        g.fill(x + 108, y + 4, x + 125, y + 18, 0xFF263747);
        g.drawCenteredString(font, "+", x + 116, y + 7, 0xFFE8EDF5);
        g.fill(x + 128, y + 4, x + 166, y + 18, locked ? 0xFF66532B : 0xFF263747);
        g.drawCenteredString(font, locked ? "FIX" : "LOCK", x + 147, y + 7, locked ? 0xFFFFE1A0 : 0xFFB9C8D8);
    }
    private boolean clickHeightWidget(double x, double y) {
        if (!overHeightWidget(x, y)) return false;
        int local = (int) x - heightWidgetX();
        CameraRig rig = CommandMode.RIG;
        if (local < 23) { heightEditing = false; rig.adjustHeight(-CameraRig.HEIGHT_STEP); }
        else if (local >= 106 && local < 127) { heightEditing = false; rig.adjustHeight(CameraRig.HEIGHT_STEP); }
        else if (local >= 127) { heightEditing = false; rig.setHeightLocked(!rig.heightLockedFor(rig.view)); }
        else { heightEditing = true; heightInput = String.format(Locale.ROOT, "%.0f", rig.heightAbovePlayer); }
        return true;
    }
    private void applyHeightInput() {
        try {
            double value = Double.parseDouble(heightInput);
            if (value >= CameraRig.MIN_HEIGHT && value <= CameraRig.MAX_HEIGHT)
                CommandMode.RIG.setHeightFromUser(value);
        } catch (NumberFormatException ignored) { }
        heightEditing = false;
    }

    private boolean onZoomSlider(double x, double y) {
        return x >= zoomSliderX() - 8 && x <= zoomSliderX() + ZOOM_SLIDER_W + 8
                && y >= zoomSliderY() - 8 && y <= zoomSliderY() + 8;
    }
    private void drawZoomSlider(GuiGraphics g) {
        int x = zoomSliderX(), y = zoomSliderY();
        double t = (CommandMode.RIG.zoom - CameraRig.MIN_ZOOM)
                / (activeCameraMaxZoom() - CameraRig.MIN_ZOOM);
        int knob = x + (int) Math.round(t * ZOOM_SLIDER_W);
        g.fill(x - 8, y - 10, x + ZOOM_SLIDER_W + 8, y + 11, 0xB910121A);
        g.drawString(font, "КАМЕРА", x - 7, y - 8, 0xFF9CCCFF, false);
        g.fill(x, y + 3, x + ZOOM_SLIDER_W, y + 6, 0xFF596273);
        g.fill(x, y + 3, knob, y + 6, 0xFF72C7FF);
        g.fill(knob - 4, y, knob + 5, y + 10, 0xFFFFFFFF);
        String value = String.format(java.util.Locale.ROOT, "%.0f бл.", CommandMode.RIG.zoom);
        g.drawString(font, value, x + ZOOM_SLIDER_W + 12, y - 8, 0xFFE6E8EE, false);
    }

    // ---------- раскладка ----------
    private record Btn(String label, int x, int y, int w, int h, boolean on, Runnable run) {
        boolean hit(double px, double py) { return px >= x && px < x + w && py >= y && py < y + h; }
    }

    /** One uniform transform shared by the authored skin, hitboxes and fallback panels. */
    private double uiScale() { return Math.max(0.01D, Math.min(width / 1368.0D, height / 760.0D)); }
    private int uiOffsetX() { return (int) Math.round((width - 1368.0D * uiScale()) * 0.5D); }
    private int uiOffsetY() { return (int) Math.round((height - 760.0D * uiScale()) * 0.5D); }
    private int ux(double value) { return uiOffsetX() + (int) Math.round(value * uiScale()); }
    private int uy(double value) { return uiOffsetY() + (int) Math.round(value * uiScale()); }
    private int us(double value) { return Math.max(0, (int) Math.round(value * uiScale())); }

    private static volatile String cachedSkin = "royal";
    private static volatile long skinCacheUntil;
    private record FactionCardSlot(String label, String tooltip, String action, String icon,
                                   String enabledWhen, String selectedWhen) { }
    private final Map<String, FactionCardSlot> factionCardSlots = new HashMap<>();
    private String pressedCardAction = "";
    private String pressedDockLabel = "";
    private long pressedDockAt;
    private final InspectorFocus inspectorFocus = new InspectorFocus();

    private String activeSkin() {
        long now = System.currentTimeMillis();
        if (now < skinCacheUntil) return cachedSkin;
        try {
            Class<?> manager = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value = manager.getMethod("selectedTheme").invoke(null);
            if (value instanceof String skin) cachedSkin = skin;
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            cachedSkin = "royal";
        }
        skinCacheUntil = now + 1000L;
        return cachedSkin;
    }

    /** Hitboxes use the exact concept coordinates and are clipped to the visible viewport without being shifted over neighbouring icons. */
    private Btn hotspot(String label, int x, int y, int w, int h, boolean on, Runnable action) {
        int left = Math.max(0, Math.min(1368, x - w / 2));
        int top = Math.max(0, Math.min(760, y - h / 2));
        int right = Math.max(left, Math.min(1368, x + (w + 1) / 2));
        int bottom = Math.max(top, Math.min(760, y + (h + 1) / 2));
        int visibleW = right - left, visibleH = bottom - top;
        if (visibleW <= 0 || visibleH <= 0) return new Btn(label, 0, 0, 0, 0, on, action);
        // Authored icon coordinates are centers, not top-left corners. Clip the
        // rectangle in reference space before applying the same uniform transform
        // used by the artwork; this prevents hitboxes and icons escaping the viewport.
        int scaledW = Math.max(1, us(visibleW));
        int scaledH = Math.max(1, us(visibleH));
        int scaledX = ux(left) + Math.max(0, (scaledW - us(visibleW)) / 2);
        int scaledY = uy(top) + Math.max(0, (scaledH - us(visibleH)) / 2);
        return new Btn(label, scaledX, scaledY, scaledW, scaledH, on, action);
    }

    // wf-rts owns the shared icon glyphs. Resolve it softly so wf-troops still runs
    // when the optional RTS addon is not installed.
    private static volatile java.lang.reflect.Method rtsIconDraw;
    private static volatile boolean rtsIconLookupDone;

    private static boolean drawRtsIcon(GuiGraphics graphics, String icon, int x, int y, int size, int color) {
        if (!rtsIconLookupDone) {
            synchronized (CommandScreen.class) {
                if (!rtsIconLookupDone) {
                    try {
                        Class<?> icons = Class.forName("dev.worldforge.rts.mc.client.RtsIcons", false,
                                CommandScreen.class.getClassLoader());
                        rtsIconDraw = icons.getMethod("draw", GuiGraphics.class, String.class,
                                int.class, int.class, int.class, int.class);
                    } catch (ReflectiveOperationException | LinkageError unavailable) {
                        rtsIconDraw = null;
                    }
                    rtsIconLookupDone = true;
                }
            }
        }
        java.lang.reflect.Method draw = rtsIconDraw;
        if (draw == null) return false;
        try {
            return Boolean.TRUE.equals(draw.invoke(null, graphics, icon, x, y, size, color));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    /** Persistent body, all five camera presets, and exit controls. */
    private List<Btn> buttons() {
        int x = ux(1000), y = uy(80), w = Math.max(1, us(42)), h = Math.max(1, us(30));
        List<Btn> out = new ArrayList<>();
        out.add(new Btn("Тело", x, y, w, h, false,
                () -> CommandMode.enterBodyCommand(minecraft)));
        CameraRig.View[] views = CameraRig.View.values();
        String[] labels = {"TW", "ISO", "RTS", "TOP", "GS"};
        for (int i = 0; i < views.length; i++) {
            final CameraRig.View view = views[i];
            out.add(new Btn(labels[i], x + w * (i + 1), y, w, h, CommandMode.RIG.view == view,
                    () -> CommandMode.RIG.transitionTo(view)));
        }
        out.add(new Btn("Выход", x + w * (views.length + 1), y, w, h, false,
                () -> CommandMode.exit(minecraft)));
        return out;
    }

    /** Invisible hit regions are aligned to the icons already baked into the four concept skins. */
    private List<Btn> chromeButtons() {
        String skin = activeSkin();
        int[] tx = switch (skin) {
            case "iron" -> new int[]{158,211,257,311,360,398,443,494,537};
            case "grim" -> new int[]{157,208,254,307,356,405,454,505,546};
            case "elf" -> new int[]{153,204,248,302,349,399,447,497,537};
            default -> new int[]{160,210,257,309,357,405,454,503,543};
        };
        int topY = "elf".equals(skin) ? 17 : 22;
        String[] topNames = {"Государство","Законы","Послания","Совет","Религия","Награды","Культура","Дипломатия","Хаос"};
        int[] topPanelIndex = {0,3,4,2,1,5,1,0,7};
        String[] topPanelSide = {"L","L","R","L","R","R","L","R","R"};
        List<Btn> out = new ArrayList<>();
        for (int i = 0; i < tx.length; i++) {
            final int index = i;
            Runnable action = () -> openConceptPanel(topPanelSide[index], topPanelIndex[index]);
            boolean on = "L".equals(topPanelSide[i]) ? conceptLeftPanel == topPanelIndex[i]
                    : conceptRightPanel == topPanelIndex[i];
            out.add(hotspot(topNames[i], tx[i], topY, 42, 36, on, action));
        }

        int[] leftY = switch (skin) {
            case "iron" -> new int[]{112,162,210,260,310,357,405};
            case "grim" -> new int[]{115,160,205,258,308,355,402};
            case "elf" -> new int[]{118,165,215,265,317,365,413};
            default -> new int[]{119,167,215,267,317,362,410};
        };
        int leftX = switch (skin) { case "iron" -> 37; case "grim" -> 36; case "elf" -> 30; default -> 31; };
        String[] leftNames = {"Государство","Вассалы","Совет","Законы","Экономика","Население","Владения"};
        for (int i = 0; i < leftY.length; i++) {
            final int index = i;
            out.add(hotspot(leftNames[i], leftX, leftY[i], 40, 42, conceptLeftPanel == index,
                    () -> openConceptPanel("L", index)));
        }

        int[] rightY = switch (skin) {
            case "iron" -> new int[]{148,192,238,284,330,378,428,478};
            case "grim" -> new int[]{142,187,235,283,328,378,425,472};
            case "elf" -> new int[]{145,190,240,288,335,380,425,468,515};
            default -> new int[]{148,192,238,288,335,383,432,482};
        };
        int rightX = switch (skin) { case "grim" -> 1342; case "elf" -> 1349; default -> 1352; };
        String[] rightNames = {"Дипломатия","Религия","Фракции","Армии","Архив","Награды","Послы","События","События"};
        for (int i = 0; i < rightY.length; i++) {
            final int index = i;
            out.add(hotspot(rightNames[i], rightX, rightY[i], 36, 42, conceptRightPanel == index,
                    () -> openConceptPanel("R", index)));
        }

        int mapButtonX = switch (skin) { case "iron" -> 260; case "grim" -> 253; default -> 249; };
        int[] mapButtonY = switch (skin) {
            case "iron" -> new int[]{595,632,668,706,742};
            case "grim" -> new int[]{595,632,667,704,738};
            case "elf" -> new int[]{595,632,668,708,742};
            default -> new int[]{585,622,661,698,733};
        };
        String[] mapNames = {"Политический слой","Слои карты","Рельеф","Отдалить","Приблизить"};
        for (int i = 0; i < mapButtonY.length; i++) {
            final int mapAction = i;
            Runnable action = switch (i) {
                case 0 -> () -> CommandMode.RIG.transitionTo(CameraRig.View.STRATEGIC);
                case 1 -> () -> openConceptPanel("L", 0);
                case 2 -> () -> openConceptPanel("R", 3);
                case 3 -> () -> CommandMode.RIG.zoomBy(-1);
                default -> () -> CommandMode.RIG.zoomBy(1);
            };
            out.add(hotspot(mapNames[i], mapButtonX, mapButtonY[i], 34, 34, false, action));
        }

        if (conceptLeftPanel >= 0 || settlementOpen) {
            int[] close = switch (skin) {
                case "iron" -> new int[]{264,141};
                case "grim" -> new int[]{319,126};
                case "elf" -> new int[]{299,141};
                default -> new int[]{301,134};
            };
            out.add(hotspot("Закрыть левое окно", close[0], close[1], 34, 34, false,
                    () -> { conceptLeftPanel = -1; settlementOpen = false; }));
        }
        if (conceptRightPanel >= 0 || buildOpen || recruitOpen || npcCreateOpen) {
            int[] close = switch (skin) {
                case "iron" -> new int[]{1305,139};
                case "grim" -> new int[]{1277,132};
                case "elf" -> new int[]{1300,141};
                default -> new int[]{1297,136};
            };
            out.add(hotspot("Закрыть правое окно", close[0], close[1], 34, 34, false,
                    () -> { conceptRightPanel = -1; buildOpen = false; recruitOpen = false; npcCreateOpen = false; }));
        }
        // Camera presets are view-only. The same command dock remains active in every view.
        CameraRig.View[] cameraViews = {CameraRig.View.FREE, CameraRig.View.HYBRID,
                CameraRig.View.TACTICS, CameraRig.View.TOP_DOWN, CameraRig.View.SKY,
                CameraRig.View.STRATEGIC};
        String[] cameraShort = {"Св", "Гб", "Так", "Верх", "Неб", "Стр"};
        String[] cameraNames = {"Камера: свободный обзор", "Камера: гибридный обзор",
                "Камера: тактический наклон", "Камера: вид сверху",
                "Камера: высокий обзор", "Камера: стратегический обзор"};
        for (int i = 0; i < cameraViews.length; i++) {
            final CameraRig.View view = cameraViews[i];
            out.add(hotspot(cameraNames[i] + " [" + cameraShort[i] + "]",
                    1350, 535 + i * 34, 42, 28, CommandMode.RIG.view == view,
                    () -> CommandMode.RIG.transitionTo(view)));
        }
        out.add(hotspot("Настройки", 1352, 21, 36, 36, false, this::toggleShellSettings));
        int[] speedX = {1217,1252,1283,1316};
        int[] speedValues = {0,1,2,4};
        String[] speedNames = {"Пауза","×1","×2","×4"};
        for (int i = 0; i < speedX.length; i++) {
            final int speed = speedValues[i];
            out.add(hotspot(speedNames[i], speedX[i], 21, 32, 32, false,
                    () -> toggleShellClock(speed == 0 ? "toggle" : "speed " + speed)));
        }
        return out;
    }

    private int[] manifestDockBounds(String group, int index) {
        if (!embeddedInMaqan) return null;
        try {
            Class<?> themes=Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value=themes.getMethod("rtsWolfDockButtonBounds",int.class,int.class,String.class,int.class)
                    .invoke(null,width,height,group,index);
            if(value instanceof int[] r && r.length==4 && r[2]>0 && r[3]>0) return r;
        } catch(ReflectiveOperationException | LinkageError ignored) { }
        return null;
    }

    private Btn dockHotspot(String label, String group, int index, boolean on, Runnable action,
                            int fallbackCenterX, int fallbackCenterY, int fallbackW, int fallbackH) {
        int[] rect=manifestDockBounds(group,index);
        if(rect!=null) return new Btn(label,rect[0],rect[1],rect[2],rect[3],on,action);
        return hotspot(label,fallbackCenterX,fallbackCenterY,fallbackW,fallbackH,on,action);
    }

    private boolean usesOrkConsoleDock() {
        if (!embeddedInMaqan) return false;
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            return Boolean.TRUE.equals(themes.getMethod("usesOrkConsole").invoke(null));
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    private List<Btn> dockButtons() {
        String skin = activeSkin();
        boolean orkDock = usesOrkConsoleDock();
        int fx = switch (skin) { case "iron" -> 3; case "grim" -> -8; case "elf" -> -2; default -> 0; };
        int fy = "grim".equals(skin) ? 1 : "elf".equals(skin) ? 7 : 0;
        int cx = switch (skin) { case "iron" -> 4; case "grim" -> -12; default -> 0; };
        int cy = switch (skin) { case "grim" -> 3; case "elf" -> 7; default -> 0; };
        int[] formationX = {808,857,905}, formationY = {630,672,716};
        String[] formationNames = {"Одиночный","Крест","Линия","Квадрат","Клин","Колонна","Рассыпной","Круг","Каре"};
        List<Btn> out = new ArrayList<>();
        Formations.Type[] formationTypes = {Formations.Type.LOOSE, Formations.Type.CROSS, Formations.Type.LINE,
                Formations.Type.SQUARE, Formations.Type.WEDGE, Formations.Type.COLUMN,
                Formations.Type.LOOSE, Formations.Type.CIRCLE, Formations.Type.BLOCK};
        if (!orkDock) for (int i = 0; i < 9; i++) {
            final int slot = i;
            int col = i % 3, row = i / 3;
            out.add(dockHotspot("Строй: " + formationNames[i], "formations", i,
                    formationTypes[i].ordinal() == CommandMode.formation,
                    () -> setFormationSlot(slot), formationX[col]+fx,formationY[row]+fy,44,40));
        }

        // Compact utility rail: these actions are available regardless of camera view.
        int utilityX = Math.max(8, width - 58);
        int utilityTop = Math.max(42, Math.min(height - 220, height / 2 - 96));
        String[] utilityLabels = {"Все войска", "Все NPC", "Рабочие", "СТОП", "Удерживать", "Сменить строй"};
        Runnable[] utilityActions = {
                this::selectAllTroops, this::selectAllNpcs, this::selectAllWorkers,
                () -> sendSelectedOrder(Squads.Kind.STOP),
                () -> sendSelectedOrder(Squads.Kind.HOLD), this::cycleSelectedFormation
        };
        for (int i = 0; i < utilityLabels.length; i++) {
            out.add(dockHotspot(utilityLabels[i], "utility", i, false, utilityActions[i],
                    utilityX, utilityTop + i * 34, 52, 28));
        }

        factionCardSlots.clear();
        if (!orkDock && !java.util.Arrays.asList("royal", "iron", "grim", "elf").contains(skin)) {
            // Every optional faction skin supplies its own command-card geometry
            // and presentation in layout.json. No hardcoded button coordinates.
            List<FactionCardSlot> slots = loadFactionCardSlots();
            String[] abilityNames = {"Командир: приказ","Смена строя","Стойка","Патруль",
                    "Следовать","Отступить","","+","Одиночный строй","Линия","Клин","Каре"};
            for (int i = 0; i < slots.size(); i++) {
                FactionCardSlot slot = slots.get(i);
                int[] rect = manifestCommandCardBounds(i);
                if (rect == null || "empty".equals(slot.action())) continue;
                String label = commanderCommandPage ? abilityNames[i] : slot.label();
                factionCardSlots.put(label, slot);
                final int cardIndex = i;
                out.add(new Btn(label, rect[0], rect[1], rect[2], rect[3],
                        factionActionActive(slot.selectedWhen()),
                        () -> {
                            if (cardIndex == 7) { commanderCommandPage = !commanderCommandPage; return; }
                            if (commanderCommandPage) runCommanderCardAction(cardIndex);
                            else runFactionAction(slot.action());
                        }));
            }
        } else {
            // Preserve the four built-in MAQAN command cards and their exact
            // legacy geometry/handlers.
            // Live 4x3 Warcraft command card. Slot order is row-major:
            // Attack / Stop / Defend / Move; Build / Repair / empty / Page;
            // Pickaxe / Shovel / Axe / Hammer.
            int[] slotX = {958,1005,1052,1099};
            int[] slotY = {628,672,716};
            String[] primaryNames = {"Атака","Стоп","Оборона","Движение",
                    "Строить","Ремонт","Создать отряд","+",
                    "Кирка","Лопата","Топор","Молот"};
            String[] abilityNames = {"Атака с приказом","Смена строя","Стойка","Патруль",
                    "Следовать","Отступить","Назначить командира","Группы →",
                    "Одиночный строй","Линия","Клин","Каре"};
            for (int i = 0; i < 12; i++) {
                final int slot = i;
                int group = slot <= 5 ? slot : slot - 2;
                List<SquadCard> cards = persistentSquadCards;
                SquadCard squadCard = persistentSquadPage && slot != 6 && slot != 7
                        ? (group >= 0 && group < cards.size() ? cards.get(group) : null) : null;
                String[] pageFormationNames = {"Рассыпной","Крест","Линия","Квадрат","Клин","Колонна","Круг","Каре"};
                String label = formationCommandPage
                        ? (slot < 8 ? "Строй: " + pageFormationNames[slot]
                        : slot == 8 ? "Фронт − интервал"
                        : slot == 9 ? "Ряды − интервал" : slot == 10 ? "Поворот −15°" : "Поворот +15°")
                        : npcCommandPage
                        ? (slot == 0 ? "Создать NPC" : slot == 1 ? "Выбрать NPC рядом"
                        : slot == 2 ? "Выбрать всех NPC" : slot == 3 ? "Создать смешанный отряд"
                        : slot == 4 ? "Отделить в отряд" : slot == 5 ? "Создать боевой отряд"
                        : slot == 6 ? "← Отряды" : "Строи →")
                        : hierarchyCommandPage
                        ? (slot == 7 ? "← Отряды" : slot == 6 ? "Обновить" : slot < 6
                            ? (group < hierarchyRows().size()
                                ? (expandedHierarchyNodes.contains(hierarchyRows().get(group).id()) ? "▾ " : "▸ ")
                                    + hierarchyRows().get(group).label() : "—")
                            : new String[]{"", "", "", "", "", "", "", "", "Движение", "Удерживать", "Стоп", "Отступить"}[slot])
                        : persistentSquadPage
                        ? (slot == 7 ? (hasShiftDown() ? "← Группы" : "Иерархия →") : slot == 6 ? "Обновить отряды"
                            : squadCard == null ? "Пусто" : (squadCard.temporary() ? "Группа " : "Отряд ")
                                     + (group + 1) + ": " + squadCard.name())
                        : controlGroupCommandPage
                        ? (slot == 7 ? (hasShiftDown() ? "← Командир" : "Отряды →") : slot == 6 ? "Объединить отряды" : "Группа " + (group == 9 ? "0" : Integer.toString(group + 1)))
                        : commanderCommandPage ? (slot == 7 && hasShiftDown() ? "← Основные"
                            : slot == 0 && hasShiftDown() ? "Атаковать позицию" : abilityNames[i])
                        : slot == 7 && hasShiftDown() ? "← Строи" : primaryNames[i];
                boolean active = formationCommandPage && slot < 8
                        ? Formations.Type.values()[Math.floorMod(CommandMode.formation, Formations.Type.values().length)]
                            == new Formations.Type[]{Formations.Type.LOOSE, Formations.Type.CROSS, Formations.Type.LINE,
                                Formations.Type.SQUARE, Formations.Type.WEDGE, Formations.Type.COLUMN,
                                Formations.Type.CIRCLE, Formations.Type.BLOCK}[slot]
                        : hierarchyCommandPage && slot < 6 && group < hierarchyRows().size()
                        ? hierarchyRows().get(group).id().equals(selectedHierarchyTarget)
                        : persistentSquadPage && squadCard != null
                        ? squadCard.id().equals(selectedPersistentSquadId)
                        : controlGroupCommandPage && slot != 7 && CONTROL_GROUPS.containsKey(group);
                Runnable action = () -> {
                    if (formationCommandPage) {
                        if (slot < 8) setFormationSlot(slot);
                        else if (slot == 8) adjustSelectedFormationSpacing(-0.10D);
                        else if (slot == 9) adjustSelectedRankSpacing(-0.10D);
                        else if (slot == 10) rotateSelectedFormation(-15.0D);
                        else if (slot == 11) rotateSelectedFormation(15.0D);
                        return;
                    }
                    if (npcCommandPage) {
                        switch (slot) {
                            case 0 -> { conceptLeftPanel = 5; toggleNpcCreator(); }
                            case 1 -> selectNearbyNpcs();
                            case 2 -> selectAllNpcs();
                            case 3 -> createOrMergeSquad();
                            case 4 -> {
                                if (minecraft.options.keyShift.isDown()) createOrMergeSquad();
                                else if (minecraft.player != null) minecraft.player.displayClientMessage(
                                        Component.literal("Выберите участников и удерживайте Shift для отделения в новый отряд"), true);
                            }
                            case 5 -> toggleRecruit();
                            case 6 -> { npcCommandPage = false; persistentSquadPage = true; requestPersistentSquads(); }
                            case 7 -> { npcCommandPage = false; formationCommandPage = true; }
                            default -> { }
                        }
                        return;
                    }
                    if (hierarchyCommandPage) {
                        if (slot == 7) { hierarchyCommandPage = false; persistentSquadPage = true; return; }
                        if (slot == 6) { requestPersistentSquads(); return; }
                        if (slot < 6) {
                            List<HierarchyRow> rows = hierarchyRows();
                            if (group < rows.size()) toggleHierarchyNode(rows.get(group));
                        } else if (slot == 8) sendHierarchyOrder(Squads.Kind.MOVE, CommandMode.cam.x, CommandMode.cam.z, false);
                        else if (slot == 9) sendHierarchyOrder(Squads.Kind.HOLD, 0, 0, false);
                        else if (slot == 10) sendHierarchyOrder(Squads.Kind.STOP, 0, 0, false);
                        else if (slot == 11) sendHierarchyOrder(Squads.Kind.RETREAT, CommandMode.cam.x, CommandMode.cam.z, false);
                        return;
                    }
                    if (slot == 7) {
                        boolean backwards = hasShiftDown();
                        if (persistentSquadPage) {
                            if (!backwards) { hierarchyCommandPage = true; requestPersistentSquads(); }
                            else { persistentSquadPage = false; controlGroupCommandPage = true; }
                        } else if (controlGroupCommandPage) {
                            if (backwards) { controlGroupCommandPage = false; commanderCommandPage = true; }
                            else { persistentSquadPage = true; requestPersistentSquads(); }
                        } else if (commanderCommandPage) {
                            if (backwards) commanderCommandPage = false;
                            else controlGroupCommandPage = true;
                        } else {
                            if (backwards) { formationCommandPage = true; npcCommandPage = false; }
                            else commanderCommandPage = true;
                        }
                        return;
                    }
                    if (persistentSquadPage) {
                        if (slot == 6) requestPersistentSquads();
                        else selectPersistentSquad(group);
                    } else if (controlGroupCommandPage && slot == 6) {
                        createOrMergeSquad();
                    } else if (controlGroupCommandPage) handleControlGroup(group);
                    else if (commanderCommandPage) runCommanderCardAction(slot);
                    else if (slot == 6) createOrMergeSquad();
                    else runLiveCommandCardAction(slot);
                };
                out.add(dockHotspot(label,"commands",i,active,action,
                        slotX[i % 4] + cx,slotY[i / 4] + cy,44,40));
            }
        }

        int sx = switch (skin) { case "iron" -> 503; case "grim" -> 511; case "elf" -> 505; default -> 502; };
        int[] slotY = switch (skin) {
            case "iron" -> new int[]{635,708};
            case "grim" -> new int[]{635,708};
            case "elf" -> new int[]{637,710};
            default -> new int[]{635,708};
        };
        if (!orkDock) for (int i = 0; i < 10; i++) {
            final int group = i;
            int col = i % 5, row = i / 5;
            out.add(dockHotspot("Группа " + (i == 9 ? "0" : Integer.toString(i + 1)),
                    "groups",i,CONTROL_GROUPS.containsKey(i),() -> handleControlGroup(group),
                    sx+51*col,slotY[row],48,64));
        }
        return out;
    }

    /** One shared center/facing packet keeps troop, NPC and worker adapters in the same mixed-squad frame. */
    private OrderPacket formationOrder(List<String> ids) {
        if (ids == null || ids.isEmpty() || minecraft.level == null) return null;
        Set<String> wanted = new HashSet<>(ids);
        double x = 0.0D, z = 0.0D;
        int count = 0;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!entity.isAlive() || !wanted.contains(entity.getUUID().toString())) continue;
            x += entity.getX();
            z += entity.getZ();
            count++;
        }
        if (count == 0) return null;
        restoreSelectedFormationFront();
        double yaw = currentFormationYaw(ids);
        rememberFormationYaw(ids, yaw);
        double lateralSpacing = lastDraggedSpacing > 0.0D ? lastDraggedSpacing : CommandMode.formationSpacing;
        double rankSpacing = lastDraggedRankSpacing > 0.0D ? lastDraggedRankSpacing : lateralSpacing;
        double frontSpan = lastDraggedFrontLeft != null && lastDraggedFrontRight != null
                && new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(ids))
                ? Math.hypot(lastDraggedFrontRight.x - lastDraggedFrontLeft.x,
                        lastDraggedFrontRight.z - lastDraggedFrontLeft.z)
                : Math.max(0, lastDraggedColumns - 1) * lateralSpacing;
        return new OrderPacket(OrderPacket.FORMATION, ids, 0, x / count, z / count,
                yaw + "|" + lateralSpacing + "|" + lastDraggedColumns + "|" + lastDraggedDepthScale
                        + "|" + rankSpacing + "|" + frontSpan,
                true, CommandMode.formation);
    }


    /**
     * Rotate the currently selected mixed formation in place, Total War style.
     * The server reuses the canonical squad slots; only the facing changes.
     */
    private void adjustSelectedFormationSpacing(double delta) {
        List<String> ids = selectedFormationIds();
        if (ids.isEmpty()) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Выберите подразделение для изменения плотности строя"), true);
            return;
        }
        CommandMode.adjustFormationSpacing(delta);
        OrderPacket order = formationOrder(ids);
        if (order != null) CommandMode.send(order);
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                "Плотность строя: " + String.format(java.util.Locale.ROOT, "%.2f", CommandMode.formationSpacing)
                        + " блока между местами"), true);
    }

    private void adjustSelectedRankSpacing(double delta) {
        List<String> ids = selectedFormationIds();
        if (ids.isEmpty()) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Выберите подразделение для изменения интервала между рядами"), true);
            return;
        }
        restoreSelectedFormationFront();
        lastDraggedRankSpacing = net.minecraft.util.Mth.clamp(
                (lastDraggedRankSpacing > 0.0D ? lastDraggedRankSpacing : CommandMode.formationSpacing) + delta,
                0.5D, 8.0D);
        lastDraggedRankSpacing = Math.round(lastDraggedRankSpacing * 100.0D) / 100.0D;
        OrderPacket order = formationOrder(ids);
        if (order != null) CommandMode.send(order);
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                "Интервал между рядами: " + String.format(java.util.Locale.ROOT, "%.2f", lastDraggedRankSpacing)
                        + " блока"), true);
    }

    private void adjustSelectedDepthScale(double delta) {
        List<String> ids = selectedFormationIds();
        if (ids.isEmpty()) return;
        restoreSelectedFormationFront();
        lastDraggedDepthScale = net.minecraft.util.Mth.clamp(lastDraggedDepthScale + delta, 0.5D, 3.0D);
        lastDraggedDepthScale = Math.round(lastDraggedDepthScale * 100.0D) / 100.0D;
        OrderPacket order = formationOrder(ids);
        if (order != null) CommandMode.send(order);
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                "Глубина строя: " + String.format(java.util.Locale.ROOT, "%.2f", lastDraggedDepthScale)), true);
    }

    private void adjustSelectedFormationColumns(int delta) {
        List<String> ids = selectedFormationIds();
        if (ids.isEmpty()) return;
        restoreSelectedFormationFront();
        lastDraggedColumns = net.minecraft.util.Mth.clamp(
                (lastDraggedColumns > 0 ? lastDraggedColumns
                        : Math.max(1, (int)Math.ceil(Math.sqrt(selectedFormationSize() * 1.4D)))) + delta,
                1, Math.max(1, selectedFormationSize()));
        OrderPacket order = formationOrder(ids);
        if (order != null) CommandMode.send(order);
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                "Колонн в строю: " + lastDraggedColumns), true);
    }

    private void rotateSelectedFormation(double degrees) {
        List<String> ids = selectedFormationIds();
        if (ids.isEmpty() || minecraft.level == null) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Выберите подразделение для поворота строя"), true);
            return;
        }
        Set<String> wanted = new HashSet<>(ids);
        double x = 0.0D, z = 0.0D;
        int count = 0;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!entity.isAlive() || !wanted.contains(entity.getUUID().toString())) continue;
            x += entity.getX();
            z += entity.getZ();
            count++;
        }
        if (count == 0) return;
        x /= count;
        z /= count;
        restoreSelectedFormationFront();
        double yaw = net.minecraft.util.Mth.wrapDegrees(currentFormationYaw(ids) + degrees);
        rememberFormationYaw(ids, yaw);
        double span = lastDraggedFrontLeft != null && lastDraggedFrontRight != null
                && new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(ids))
                ? Math.hypot(lastDraggedFrontRight.x - lastDraggedFrontLeft.x,
                        lastDraggedFrontRight.z - lastDraggedFrontLeft.z)
                : Math.max(0, lastDraggedColumns - 1) * CommandMode.formationSpacing;
        double axisX = -Math.cos(Math.toRadians(yaw));
        double axisZ = -Math.sin(Math.toRadians(yaw));
        lastDraggedFrontLeft = new Vec3(x - axisX * span * 0.5D,
                lastDraggedFrontLeft == null ? 0.0D : lastDraggedFrontLeft.y,
                z - axisZ * span * 0.5D);
        lastDraggedFrontRight = new Vec3(x + axisX * span * 0.5D,
                lastDraggedFrontRight == null ? 0.0D : lastDraggedFrontRight.y,
                z + axisZ * span * 0.5D);
        lastDraggedFrontYaw = yaw;
        lastDraggedFrontIds = List.copyOf(ids);
        double rankSpacing = lastDraggedRankSpacing > 0.0D ? lastDraggedRankSpacing : CommandMode.formationSpacing;
        CommandMode.send(new OrderPacket(OrderPacket.FORMATION, ids, 0, x, z,
                yaw + "|" + CommandMode.formationSpacing + "|" + lastDraggedColumns + "|"
                        + lastDraggedDepthScale + "|" + rankSpacing + "|" + span,
                true, CommandMode.formation));
        if (minecraft.player != null) minecraft.player.displayClientMessage(
                Component.literal("Строй повёрнут на " + (degrees > 0 ? "+" : "") + Math.round(degrees)
                        + "° · позиции отрядов сохранены"), true);
    }

    /** Compute a finite retreat rally point away from nearby visible hostiles. */
    private void retreatSelected(List<String> ids) {
        if (minecraft == null || minecraft.level == null || minecraft.player == null || ids.isEmpty()) return;
        Set<String> selected = new HashSet<>(ids);
        double cx = 0.0D, cz = 0.0D;
        int members = 0;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!selected.contains(entity.getUUID().toString()) || !entity.isAlive()) continue;
            cx += entity.getX();
            cz += entity.getZ();
            members++;
        }
        if (members == 0) return;
        cx /= members;
        cz /= members;
        double threatX = 0.0D, threatZ = 0.0D;
        int threats = 0;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive()
                    || selected.contains(entity.getUUID().toString())
                    || CommandMode.selectable(minecraft, living)
                    || !(living instanceof net.minecraft.world.entity.monster.Enemy)) continue;
            double dx = entity.getX() - cx, dz = entity.getZ() - cz;
            if (dx * dx + dz * dz > 48.0D * 48.0D) continue;
            threatX += entity.getX();
            threatZ += entity.getZ();
            threats++;
        }
        double awayX, awayZ;
        if (threats > 0) {
            awayX = cx - threatX / threats;
            awayZ = cz - threatZ / threats;
        } else {
            double radians = Math.toRadians(CommandMode.RIG.yaw);
            awayX = -Math.sin(radians);
            awayZ = Math.cos(radians);
        }
        double length = Math.hypot(awayX, awayZ);
        if (length < 0.001D) {
            double radians = Math.toRadians(CommandMode.RIG.yaw);
            awayX = -Math.sin(radians);
            awayZ = Math.cos(radians);
            length = 1.0D;
        }
        double destinationX = cx + awayX / length * 36.0D;
        double destinationZ = cz + awayZ / length * 36.0D;
        CommandMode.send(new OrderPacket(OrderPacket.ORDER, ids, Squads.Kind.RETREAT.ordinal(),
                destinationX, destinationZ, "", false, 0));
        CommandMode.clearCommandRoutes(ids);
        minecraft.player.displayClientMessage(Component.literal("Отступление · точка сбора назначена"), true);
    }

    private void setFormationSlot(int slot) {
        if (CommandMode.selected().isEmpty()) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal("Сначала выделите подразделение"), true);
            return;
        }
        Formations.Type[] mapping = {Formations.Type.LOOSE, Formations.Type.CROSS, Formations.Type.LINE,
                Formations.Type.SQUARE, Formations.Type.WEDGE, Formations.Type.COLUMN,
                Formations.Type.CIRCLE, Formations.Type.BLOCK};
        List<String> units = selectedFormationIds();
        if (units.isEmpty()) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal("Выберите принадлежащих игроку воинов или NPC"), true);
            return;
        }
        CommandMode.formation = mapping[Math.max(0, Math.min(mapping.length - 1, slot))].ordinal();
        OrderPacket order = formationOrder(units);
        if (order != null) CommandMode.send(order);
    }

    private List<FactionCardSlot> loadFactionCardSlots() {
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object raw = themes.getMethod("rtsCommandCardJson").invoke(null);
            if (!(raw instanceof String json) || json.isBlank()) return List.of();
            Object parsed = Json.parse(json);
            if (!(parsed instanceof Map<?, ?> root) || !(root.get("slots") instanceof List<?> rows))
                return List.of();
            List<FactionCardSlot> result = new ArrayList<>();
            for (Object value : rows) {
                if (!(value instanceof Map<?, ?> slot)) continue;
                String label = String.valueOf(slot.get("label"));
                String tooltip = String.valueOf(slot.get("tooltip"));
                String action = String.valueOf(slot.get("action"));
                String icon = String.valueOf(slot.get("icon"));
                String enabled = String.valueOf(slot.containsKey("enabledWhen") ? slot.get("enabledWhen") : "always");
                String selected = String.valueOf(slot.containsKey("selectedWhen") ? slot.get("selectedWhen") : "");
                if (!label.isBlank() && !tooltip.isBlank() && !icon.isBlank())
                    result.add(new FactionCardSlot(label, tooltip, action, icon, enabled, selected));
            }
            return result;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return List.of();
        }
    }

    private int[] manifestCommandCardBounds(int index) {
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value = themes.getMethod("rtsCommandCardBounds", int.class, int.class, int.class)
                    .invoke(null, width, height, index);
            if (value instanceof int[] rect && rect.length == 4 && rect[2] > 0 && rect[3] > 0)
                return rect;
        } catch (ReflectiveOperationException | LinkageError ignored) { }
        return null;
    }

    private boolean factionActionActive(String state) {
        return switch (state) {
            case "work_chop" -> workMode == 0;
            case "build" -> buildOpen;
            case "work_mine" -> workMode == 2;
            case "work_clear" -> workMode == 3 || workMode == 4 || workMode == 8;
            default -> false;
        };
    }

    private boolean factionActionEnabled(FactionCardSlot slot) {
        return switch (slot.enabledWhen()) {
            case "selection" -> !selectedTroopIds().isEmpty();
            // Work tools must not become available merely because a soldier is
            // selected; the selected set must contain an actual worker entity.
            case "workers" -> !selectedWorkerIds().isEmpty();
            default -> true;
        };
    }

    private void runFactionAction(String action) {
        FactionCardSlot slot = factionCardSlots.values().stream()
                .filter(candidate -> candidate.action().equals(action)).findFirst().orElse(null);
        if (slot != null && !factionActionEnabled(slot)) {
            if (minecraft.player != null)
                minecraft.player.displayClientMessage(Component.literal("Команда недоступна: " + slot.tooltip()), true);
            return;
        }
        switch (action) {
            case "attack" -> armOrder(hasShiftDown() ? Squads.Kind.ATTACK_POINT : Squads.Kind.ATTACK);
            case "move" -> armOrder(Squads.Kind.MOVE);
            case "defend" -> sendSelectedOrder(Squads.Kind.GUARD);
            case "stop" -> sendSelectedOrder(Squads.Kind.STOP);
            case "repair" -> {
                // Repair shares the settlement construction/maintenance workspace.
                // It never silently sends a movement or demolition order.
                buildOpen = true;
                recruitOpen = false;
                conceptRightPanel = 3;
                requestBuilds();
            }
            case "page" -> { commanderCommandPage = !commanderCommandPage; controlGroupCommandPage = false; }
            case "chop" -> chooseWorkMode(0);
            case "build" -> toggleBuild();
            case "mine" -> chooseWorkMode(2);
            case "clear" -> chooseWorkMode(3);
            default -> { }
        }
    }

    private void runLiveCommandCardAction(int slot) {
        switch (slot) {
            case 0 -> armOrder(hasShiftDown() ? Squads.Kind.ATTACK_POINT : Squads.Kind.ATTACK);
            case 1 -> sendSelectedOrder(Squads.Kind.STOP);
            case 2 -> sendSelectedOrder(Squads.Kind.GUARD);
            case 3 -> armOrder(Squads.Kind.MOVE);
            case 4 -> toggleBuild();
            case 5 -> {
                // Open the existing construction/maintenance workspace instead
                // of leaving a visible command-card button as a dead placeholder.
                buildOpen = true;
                recruitOpen = false;
                conceptRightPanel = 3;
                requestBuilds();
            }
            case 8 -> chooseWorkMode(2); // Leftmost bottom slot: pickaxe, mining.
            case 9 -> chooseWorkMode(3); // Shovel: clearing.
            case 10 -> chooseWorkMode(0); // Axe: forestry.
            case 11 -> toggleBuild(); // Rightmost bottom slot: hammer, construction catalogue.
            default -> { }
        }
    }

    private void runCommanderCardAction(int slot) {
        switch (slot) {
            case 0 -> armOrder(hasShiftDown() ? Squads.Kind.ATTACK_POINT : Squads.Kind.ATTACK);
            case 1 -> cycleSelectedFormation();
            case 2 -> cycleSelectedStance();
            case 3 -> armOrder(Squads.Kind.PATROL);
            case 4 -> sendSelectedOrder(Squads.Kind.FOLLOW);
            case 5 -> sendSelectedOrder(Squads.Kind.RETREAT);
            case 6 -> appointSelectedLeader(false);
            case 8 -> setFormationSlot(0);
            case 9 -> setFormationSlot(2);
            case 10 -> setFormationSlot(4);
            case 11 -> setFormationSlot(3);
            default -> { }
        }
    }

    /** UI action mirrors V / Ctrl+V and uses the existing canonical APPOINT server path. */
    private void appointSelectedLeader(boolean remove) {
        List<String> members = selectedFormationIds().stream()
                .filter(id -> minecraft.player == null || !minecraft.player.getUUID().toString().equals(id))
                .distinct().toList();
        if (members.isEmpty()) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                    "Выберите солдата или NPC из постоянного отряда"), true);
            return;
        }
        CommandMode.send(new OrderPacket(OrderPacket.APPOINT, members, 0, 0, 0, "", false, remove ? -1 : 1));
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                remove ? "Снятие командира отправлено" : "Назначение командира отправлено"), true);
    }

    private void createOrMergeSquad() {
        LinkedHashSet<String> members = new LinkedHashSet<>(selectedFormationIds());
        if (members.size() < 2) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                    "Выберите минимум двух участников: солдат, NPC или рабочих"), true);
            return;
        }
        if (members.size() > Squads.MAX_SIZE) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                    "В одном постоянном отряде может быть не больше " + Squads.MAX_SIZE + " участников"), true);
            return;
        }
        boolean split = minecraft.options.keyShift.isDown();
        CommandMode.send(new OrderPacket(split ? OrderPacket.SPLIT : OrderPacket.GROUP,
                new ArrayList<>(members), 0, 0, 0, "", false, 0));
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                split ? "Запрошено отделение выбранных участников в новый отряд"
                        : "Запрошено создание/объединение постоянного смешанного отряда"), true);
    }

    private void runCommandIcon(int command) {
        switch (command) {
            case 0 -> armOrder(hasShiftDown() ? Squads.Kind.ATTACK_POINT : Squads.Kind.ATTACK);
            case 1 -> sendSelectedOrder(Squads.Kind.GUARD);
            case 2 -> sendSelectedOrder(Squads.Kind.STOP);
            case 3 -> armOrder(Squads.Kind.MOVE);
            case 4 -> cancelPendingModes();
            case 5 -> sendSelectedOrder(Squads.Kind.RETREAT);
            case 6 -> toggleBuild();
            case 7 -> toggleWorkPalette();
            case 8 -> armOrder(Squads.Kind.PATROL);
            case 9 -> sendSelectedOrder(Squads.Kind.FOLLOW);
            default -> { }
        }
    }

    private void armOrder(Squads.Kind order) {
        if (CommandMode.selected().isEmpty()) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal("Сначала выделите подразделение"), true);
            return;
        }
        pendingOrderKind = order;
        if (minecraft.player != null) minecraft.player.displayClientMessage(
                Component.literal("Приказ «" + order.title + "»: ПКМ по цели или точке на карте"), true);
    }

    private void cancelPendingModes() {
        pendingOrderKind = null;
        picked = null;
        buildOpen = false;
        recruitOpen = false;
        npcCreateOpen = false;
        workMode = -1;
        selectedTreeSeeds.clear();
        selectedTreeBounds.clear();
        workPolygonPoints.clear();
        dragging = false;
        workAreaDrag = false;
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal("Текущий режим отменён"), true);
    }

    private void handleControlGroup(int group) {
        if (hasControlDown()) {
            CommandSelection.Snapshot snapshot = CommandMode.typedSelectionSnapshot();
            CONTROL_GROUPS.put(group, snapshot);
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Группа " + (group == 9 ? "0" : group + 1) + " сохранена: "
                            + (snapshot.squads().size() + snapshot.individuals().size()) + " объектов"), true);
            return;
        }
        CommandSelection.Snapshot stored = CONTROL_GROUPS.get(group);
        if (stored == null) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Контрольная группа не назначена"), true);
            return;
        }
        Set<String> loaded = new HashSet<>();
        if (minecraft.level != null) for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity.isAlive()) loaded.add(entity.getUUID().toString());
        if (minecraft.player != null && minecraft.player.isAlive())
            loaded.add(minecraft.player.getUUID().toString());
        // A permanent squad is a strategic object, not the currently loaded
        // subset of its physical members. Keep its full canonical roster in the
        // control group even when the army is off-screen or represented by a camp.
        // Standalone individuals still need a live entity before they can be recalled.
        Map<String, List<String>> validSquads = new LinkedHashMap<>(stored.squads());
        List<String> validIndividuals = stored.individuals().stream().filter(loaded::contains).toList();
        CommandMode.restoreTypedSelection(new CommandSelection.Snapshot(validSquads, validIndividuals));
        focusSelection();
        if (minecraft.player != null) minecraft.player.displayClientMessage(
                Component.literal(CommandMode.selectedCommandObjectCount() == 0
                        ? "Объекты группы сейчас не загружены"
                        : "Выбрана контрольная группа: " + CommandMode.selectedCommandObjectCount() + " объектов"), true);
    }

    private void openConceptPanel(String side, int index) {
        if ("L".equals(side)) {
            conceptLeftPanel = conceptLeftPanel == index ? -1 : index;
            settlementOpen = conceptLeftPanel == 0;
            if (conceptLeftPanel != 5) npcCreateOpen = false;
        } else {
            conceptRightPanel = conceptRightPanel == index ? -1 : index;
            if (conceptRightPanel >= 0) {
                buildOpen = false;
                recruitOpen = false;
                npcCreateOpen = false;
            }
        }
    }

    private void drawConceptPanelText(GuiGraphics g, boolean left, int index) {
        String[] leftNames = {"Государство","Вассалы","Совет","Законы","Экономика","Население","Владения"};
        String[] rightNames = {"Дипломатия","Религия","Фракции","Армии","Архив","Награды","Послы","События","События"};
        int[] rect = conceptWindowRect(left);
        drawConceptWindow(g, left ? "navigation" : "inspector");
        int x=rect[0], y=rect[1], w=rect[2], h=rect[3];
        // Blank frame artwork already supplies the panel surface; never paint an
        // opaque rectangle over its border, header, close control or corner details.
        g.drawString(font, left ? leftNames[index] : rightNames[index], x+30, y+7, 0xFFE6C875, false);
        int workers=0, troops=0, people=0;
        if (minecraft.level != null) for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && living.isAlive()) {
                if (CommandMode.isWorkerEntity(living)) workers++;
                else if ("wf_people:npc".equals(ForgeRegistries.ENTITY_TYPES.getKey(living.getType()).toString())) people++;
            }
            if (entity instanceof TroopEntity troop && troop.isAlive()) troops++;
        }
        String[] rows;
        if (left) rows = switch(index) {
            case 1 -> new String[]{"Население: " + workers, "Доступные жители: " + people, "Вассальные владения: —"};
            case 2 -> new String[]{"Канцлер: не назначен", "Маршал: не назначен", "Казначей: не назначен"};
            case 3 -> new String[]{"Рабочие зоны доступны через нижнюю консоль", "Роли и назначения задаются управлением поселения"};
            case 4 -> settlement == null ? new String[]{"Экономические данные поселения не загружены"}
                    : new String[]{"Ресурсов: " + settlement.defs.resourceNames.size(), "Зданий: " + settlement.buildings.size()};
            case 5 -> new String[]{"Рабочих в области: " + workers, "NPC в области: " + people,
                    "Жителей поселения: " + (settlement == null ? "—" : settlement.workers.size())};
            case 6 -> new String[]{"Зданий в поселении: " + (settlement == null ? "—" : settlement.buildings.size()),
                    "Каталог объектов — в нижней консоли"};
            default -> new String[]{"Данные мира загружаются из симуляции"};
        };
        else rows = switch(index) {
            case 0 -> new String[]{"Дипломатические отношения", "Доступны через политический слой"};
            case 1 -> new String[]{"Религиозные организации", "Данные религий не загружены"};
            case 2 -> new String[]{"Персонажей в области: " + people, "Рабочих: " + workers};
            case 3 -> new String[]{"Отрядов в области: " + troops, "Выделено: " + CommandMode.selected().size(),
                    "Найм и приказы — нижняя консоль"};
            case 4 -> new String[]{"Хроника мира", "События появятся по мере работы симуляции"};
            case 5 -> new String[]{"Награды и достижения", "Нет новых наград"};
            case 6 -> new String[]{"Послы и дипломатические миссии", "Нет активных миссий"};
            default -> new String[]{"События мира", "Нет новых уведомлений"};
        };
        int rowY=y+25;
        for (String row : rows) {
            if (rowY > y+h-12) break;
            g.drawString(font, font.plainSubstrByWidth(row, w-16), x+8, rowY, 0xFFD7DCE8, false);
            rowY += 14;
        }
        if (left && index == 5) {
            int bx=x+8, by=y+78, bw=Math.max(1,w-16), bh=20;
            g.fill(bx,by,bx+bw,by+bh,0xCC263B34);
            g.renderOutline(bx,by,bw,bh,0xFF8FBF91);
            g.drawCenteredString(font,"+ СОЗДАТЬ NPC",bx+bw/2,by+6,0xFFE5F2DE);
        }
    }

    private boolean npcAuthoringButtonHit(double px,double py) {
        if (conceptLeftPanel != 5) return false;
        int[] r=conceptWindowRect(true);
        return px>=r[0]+8 && px<r[0]+r[2]-8 && py>=r[1]+78 && py<r[1]+98;
    }

    private void toggleNpcCreator() {
        npcCreateOpen=!npcCreateOpen;
        if(npcCreateOpen){
            buildOpen=false;recruitOpen=false;creatorTroopsTab=false;creatorArmyTab=false;
            picked=null;conceptRightPanel=3;npcCreateField="name";
            if(recruitOptions.isEmpty())requestBuilds();
            npcVisualProfiles.clear();
            npcVisualProfiles.addAll(dev.worldforge.mod.client.WorldObjectModelPreview.modelProfiles());
            npcVisualProfileIndex=0;
            npcPreviewYaw=0.0F; npcPreviewZoom=1.0F;
        }
    }
    private void switchCreatorTab(int tab) {
        creatorTroopsTab=tab==1;
        creatorArmyTab=tab==2;
        npcCreateOpen=true;
        recruitOpen=false;
        buildOpen=false;
        if(tab>0&&recruitOptions.isEmpty())requestBuilds();
    }

    private boolean inNpcCreatePanel(double px,double py) {
        return npcCreateOpen && px>=panelX() && px<panelX()+panelW()
                && py>=panelY() && py<panelY()+panelH();
    }

    private void submitNpcCreation() {
        if(minecraft.player==null)return;
        if(!minecraft.player.isCreative()){
            minecraft.player.displayClientMessage(Component.literal("Создание NPC доступно в творческом режиме."),true);
            return;
        }
        if(!net.minecraftforge.fml.ModList.get().isLoaded("wf_people")){
            minecraft.player.displayClientMessage(Component.literal("Модуль wf_people не загружен."),true);
            return;
        }
        String name=npcNameDraft.trim(), profession=npcProfessionDraft.trim().toLowerCase(Locale.ROOT);
        String gender=npcGenderDraft.trim().toLowerCase(Locale.ROOT);
        String culture=npcCultureDraft.trim().toLowerCase(Locale.ROOT);
        String traits=npcTraitsDraft.trim().toLowerCase(Locale.ROOT);
        String origin=npcOriginDraft.trim().toLowerCase(Locale.ROOT);
        String visualProfile = npcVisualProfiles.isEmpty() ? "" :
                npcVisualProfiles.get(Math.floorMod(npcVisualProfileIndex, npcVisualProfiles.size()));
        int age;
        try { age=Integer.parseInt(npcAgeDraft.trim()); } catch(NumberFormatException invalid) { age=-1; }
        if(name.isBlank()||name.length()>64||!profession.matches("[a-z0-9_.-]{1,48}")
                || !java.util.Set.of("m","f","x").contains(gender)
                || !culture.matches("[a-z0-9_.-]{1,48}")
                || !traits.matches("[a-z0-9_.,-]{1,256}")
                || age<1||age>120||!origin.matches("[a-z0-9_.-]{1,48}")){
            minecraft.player.displayClientMessage(Component.literal("Проверьте имя, профессию, пол, культуру, черты, возраст 1–120 и происхождение."),true);
            return;
        }
        String escaped=name.replace("\\","\\\\").replace("\"","\\\"");
        minecraft.player.connection.sendCommand("wfpeople createvisual \""+escaped+"\" "+profession+" "+gender+" "+culture+" "+traits+" "+age+" "+origin+" "+(visualProfile.isBlank()?"none":visualProfile));
        minecraft.player.displayClientMessage(Component.literal("Запрос NPC: "+name+" · "+profession+" · "+gender+" · "+culture+" · "+age+" лет · "+npcCreateCount),true);
        npcCreateOpen=false;
    }

    private void npcCreatorClick(double px,double py) {
        int x=panelX(),y=panelY(),w=panelW(),h=panelH();
        if(py<y+24&&creatorTabHit(px,x,w)){switchCreatorTab(creatorTabAt(px,x,w));return;}
        if(py<y+24&&px>=x+w-28){npcCreateOpen=false;return;}
        if(py>=y+28&&py<y+50){npcCreateField="name";npcFieldReplacePending=true;return;}
        if(py>=y+62&&py<y+84){npcCreateField="profession";npcFieldReplacePending=true;return;}
        if(py>=y+326&&py<y+350){
            if(px<x+w/2)npcVisualProfileIndex=Math.floorMod(npcVisualProfileIndex-1,Math.max(1,npcVisualProfiles.size()));
            else npcVisualProfileIndex=Math.floorMod(npcVisualProfileIndex+1,Math.max(1,npcVisualProfiles.size()));
            return;
        }
        if(py>=y+293&&py<y+322){
            int at=java.util.Arrays.asList(QUICK_PROFESSIONS).indexOf(npcProfessionDraft);
            npcProfessionDraft=QUICK_PROFESSIONS[(Math.max(0,at)+1)%QUICK_PROFESSIONS.length];
            npcCreateField="profession";return;
        }
        if(py>=y+96&&py<y+118){npcCreateField="gender";npcFieldReplacePending=true;return;}
        if(py>=y+130&&py<y+152){npcCreateField="culture";npcFieldReplacePending=true;return;}
        if(py>=y+164&&py<y+186){npcCreateField="traits";npcFieldReplacePending=true;return;}
        if(py>=y+198&&py<y+220){npcCreateField="age";npcFieldReplacePending=true;return;}
        if(py>=y+232&&py<y+254){npcCreateField="origin";npcFieldReplacePending=true;return;}
        if(py>=y+266&&py<y+288){
            if(px>=x+w-108&&px<x+w-78)npcCreateCount=Math.max(1,npcCreateCount-1);
            else if(px>=x+w-24)npcCreateCount=Math.min(100,npcCreateCount+1);
            return;
        }
        if(py>=y+293&&py<y+322){
            int at=java.util.Arrays.asList(QUICK_PROFESSIONS).indexOf(npcProfessionDraft);
            npcProfessionDraft=QUICK_PROFESSIONS[(Math.max(0,at)+1)%QUICK_PROFESSIONS.length];
            npcCreateField="profession";return;
        }
        if(py>=y+h-25){submitNpcCreation();return;}
        if(py<y+24)npcCreateOpen=false;
    }

    private int armyCompositionTotal(){
        return armyComposition.values().stream().mapToInt(Integer::intValue).sum();
    }
    private void submitStrategicArmy(){
        if(minecraft.player==null||minecraft.player.connection==null)return;
        if(armyComposition.isEmpty()){
            minecraft.player.displayClientMessage(Component.literal("Добавьте хотя бы один тип войск."),true);return;
        }
        String composition=armyComposition.entrySet().stream()
                .map(e->e.getKey()+":"+e.getValue()).collect(java.util.stream.Collectors.joining(","));
        String name=armyNameDraft.trim().replace(' ','_');
        if(name.isBlank())name="Новая_армия";
        minecraft.player.connection.sendCommand("wftroops armyform "+name+" "+armyRequestId+" "+composition);
        minecraft.player.displayClientMessage(Component.literal("Отправлен запрос формирования армии · "+armyCompositionTotal()+" бойцов"),true);
        npcCreateOpen=false;
    }
    private void drawArmyCreatorPanel(GuiGraphics g,int mouseX,int mouseY){
        int x=panelX(),y=panelY(),w=panelW(),h=panelH();
        drawConceptWindow(g,"tools");
        if(!embeddedInMaqan){g.fill(x,y,x+w,y+h,0xE8101721);g.renderOutline(x,y,w,h,0xFF536D83);}
        g.drawString(font,"СОЗДАНИЕ · АРМИЯ",x+30,y+7,0xFFFFD88B,false);
        drawCreatorTabs(g,x,y,w,2);
        g.drawString(font,"Название армии · нажмите поле и введите",x+9,y+27,0xFFB9C6D4,false);
        g.fill(x+8,y+40,x+w-8,y+60,0xFF111923);
        g.renderOutline(x+8,y+40,w-16,20,npcCreateField.equals("armyName")?0xFFE6C875:0xFF536D83);
        g.drawString(font,font.plainSubstrByWidth(armyNameDraft,w-28),x+13,y+46,0xFFE7EDF5,false);
        g.drawString(font,"СОСТАВ · стратегические типы войск",x+9,y+69,0xFFFFD88B,false);
        int total=armyCompositionTotal(), rowY=y+84;
        int rowH=Math.max(23,Math.min(30,(h-142)/STRATEGIC_ARMY_TYPES.length));
        for(String[] type:STRATEGIC_ARMY_TYPES){
            int count=armyComposition.getOrDefault(type[0],0);
            boolean hover=mouseX>=x+7&&mouseX<x+w-7&&mouseY>=rowY&&mouseY<rowY+rowH-2;
            if(hover||count>0)g.fill(x+7,rowY,x+w-7,rowY+rowH-2,count>0?0x665B7045:0x443B5063);
            g.drawString(font,type[1],x+12,rowY+4,0xFFE3E8EF,false);
            String amount=count==0?"—":String.valueOf(count);
            g.drawString(font,amount,x+w-68-font.width(amount),rowY+4,count>0?0xFFBCE6A0:0xFF8F9EAD,false);
            g.drawString(font,"−",x+w-48,rowY+4,0xFFE6D7B8,false);
            g.drawString(font,"+",x+w-22,rowY+4,0xFFE6D7B8,false);
            rowY+=rowH;
        }
        g.drawString(font,"Итого: "+total+" бойцов · состав будет одной армией",x+9,y+h-34,0xFF9EC7B3,false);
        g.fill(x+8,y+h-22,x+w-8,y+h-5,0xFF315A46);
        g.drawCenteredString(font,"СФОРМИРОВАТЬ АРМИЮ · "+total,x+w/2,y+h-18,0xFFE9F4E9);
    }
    private void armyCreatorClick(double px,double py){
        int x=panelX(),y=panelY(),w=panelW(),h=panelH();
        if(py<y+24&&creatorTabHit(px,x,w)){switchCreatorTab(creatorTabAt(px,x,w));return;}
        if(py>=y+40&&py<y+61){npcCreateField="armyName";armyRequestId=java.util.UUID.randomUUID().toString().replace("-","");return;}
        int rowY=y+84,rowH=Math.max(23,Math.min(30,(h-142)/STRATEGIC_ARMY_TYPES.length));
        if(py>=rowY&&py<rowY+rowH*STRATEGIC_ARMY_TYPES.length){
            int row=(int)((py-rowY)/rowH);
            if(row<0||row>=STRATEGIC_ARMY_TYPES.length)return;
            String id=STRATEGIC_ARMY_TYPES[row][0];
            int current=armyComposition.getOrDefault(id,0);
            if(px>=x+w-55&&px<x+w-31){
                if(current>0)armyComposition.put(id,Math.max(0,current-10));
            }else if(px>=x+w-31){
                if(current<100000)armyComposition.put(id,Math.min(100000,current+10));
            }else if(current==0)armyComposition.put(id,10);
            else armyComposition.remove(id);
            if(armyComposition.getOrDefault(id,0)<=0)armyComposition.remove(id);
            armyRequestId=java.util.UUID.randomUUID().toString().replace("-","");
            return;
        }
        if(py>=y+h-24)submitStrategicArmy();
    }

    private void drawNpcField(GuiGraphics g,int x,int y,int w,String label,int offset,String field,String value) {
        int fy=y+offset;
        g.drawString(font,label,x+9,fy-10,0xFFB9C6D4,false);
        g.fill(x+8,fy,x+w-8,fy+19,0xFF111923);
        g.renderOutline(x+8,fy,w-16,19,field.equals(npcCreateField)?0xFFE6C875:0xFF536D83);
        g.drawString(font,font.plainSubstrByWidth(value,w-28),x+13,fy+6,0xFFE7EDF5,false);
    }

    private boolean creatorTabHit(double px,int x,int w){return px>=x+w-120&&px<x+w-18;}
    private int creatorTabAt(double px,int x,int w){
        int offset=(int)px-(x+w-120);
        return offset<34?0:offset<68?1:2;
    }
    private void drawCreatorTabs(GuiGraphics g,int x,int y,int w,int active){
        int left=x+w-120, top=y+4;
        String[] labels={"NPC","ОТР","АРМ"};
        for(int i=0;i<labels.length;i++){
            int bx=left+i*34; boolean selected=i==active;
            g.fill(bx,top,bx+31,top+16,selected?0xFF49613F:0xFF263747);
            g.renderOutline(bx,top,31,16,selected?0xFFB9D58C:0xFF536D83);
            g.drawCenteredString(font,labels[i],bx+15,top+4,selected?0xFFFFFFFF:0xFFB9C6D4);
        }
    }
    private void drawNpcCreatorPanel(GuiGraphics g,int mouseX,int mouseY) {
        int x=panelX(),y=panelY(),w=panelW(),h=panelH();
        drawConceptWindow(g,"tools");
        if(!embeddedInMaqan){g.fill(x,y,x+w,y+h,0xE8101721);g.renderOutline(x,y,w,h,0xFF536D83);}
        g.drawString(font,"СОЗДАНИЕ · ЖИТЕЛИ",x+30,y+7,0xFFFFD88B,false);
        drawCreatorTabs(g,x,y,w,creatorArmyTab?2:creatorTroopsTab?1:0);
        g.drawString(font,"×",x+w-18,y+7,0xFFE6D7B8,false);
        g.drawString(font,minecraft.player!=null&&minecraft.player.isCreative()
                ?"Творческий редактор · Character + физическое тело"
                :"Требуется творческий режим",x+8,y+20,0xFF9EAFC0,false);
        drawNpcField(g,x,y,w,"Имя персонажа",28,"name",npcNameDraft);
        drawNpcField(g,x,y,w,"Профессия · ID из каталога или свой",62,"profession",npcProfessionDraft);
        drawNpcField(g,x,y,w,"Пол (m / f / x)",96,"gender",npcGenderDraft);
        drawNpcField(g,x,y,w,"ID культуры",130,"culture",npcCultureDraft);
        drawNpcField(g,x,y,w,"Черты через запятую",164,"traits",npcTraitsDraft);
        drawNpcField(g,x,y,w,"Возраст (1–120)",198,"age",npcAgeDraft);
        drawNpcField(g,x,y,w,"Происхождение / ID",232,"origin",npcOriginDraft);
        int previewX=x+w-124, previewY=y+32, previewW=112, previewH=Math.min(188,h-100);
        g.fill(previewX,previewY,previewX+previewW,previewY+previewH,0xFF080D14);
        g.renderOutline(previewX,previewY,previewW,previewH,0xFF536D83);
        String visualProfile=npcVisualProfiles.isEmpty()?"Нет GLB-профилей":
                npcVisualProfiles.get(Math.floorMod(npcVisualProfileIndex,npcVisualProfiles.size()));
        if(!visualProfile.equals("Нет GLB-профилей")) {
            boolean drawn=dev.worldforge.mod.client.WorldObjectModelPreview.renderProfile(
                    g,visualProfile,previewX+3,previewY+3,previewW-6,previewH-6,
                    "FULL_BODY",npcPreviewYaw,npcPreviewZoom,0.0F);
            if(!drawn)g.drawCenteredString(font,"Модель не загружена",previewX+previewW/2,previewY+previewH/2,0xFFFF8888);
        } else g.drawCenteredString(font,"Добавьте GLB",previewX+previewW/2,previewY+previewH/2,0xFF8998A8);
        g.drawCenteredString(font,font.plainSubstrByWidth(visualProfile,previewW-8),previewX+previewW/2,previewY+previewH+3,0xFFB9C6D4);
        g.drawString(font,"Внешность: ◀ / ▶",x+9,y+326,0xFFB9C6D4,false);
        g.drawString(font,"Масштаб "+Math.round(npcPreviewZoom*100)+"%",x+9,y+340,0xFF8F9EAD,false);
        int countY=y+266;
        g.drawString(font,"Количество",x+9,countY+5,0xFFB9C6D4,false);
        g.fill(x+w-104,countY,x+w-82,countY+20,0xFF263747);g.drawCenteredString(font,"−",x+w-93,countY+6,0xFFE7EDF5);
        g.drawCenteredString(font,Integer.toString(npcCreateCount),x+w-52,countY+6,0xFFE7EDF5);
        g.fill(x+w-22,countY,x+w,countY+20,0xFF263747);g.drawCenteredString(font,"+",x+w-11,countY+6,0xFFE7EDF5);
        g.drawString(font,"Быстрый выбор профессии  ◀ / ▶",x+9,countY+27,0xFFB9C6D4,false);
        String quick=QUICK_PROFESSIONS[Math.max(0,java.util.Arrays.asList(QUICK_PROFESSIONS).indexOf(npcProfessionDraft))];
        g.drawString(font,font.plainSubstrByWidth("Каталог: "+quick+" · клик — следующая",w-18),x+9,countY+40,0xFF8F9EAD,false);
        g.drawString(font,"Можно вводить любой ID из /wfpeople professions",x+9,countY+53,0xFF8F9EAD,false);
        int by=y+h-24;
        g.fill(x+8,by,x+w-8,by+18,0xFF315A46);g.renderOutline(x+8,by,w-16,18,0xFF8FBF91);
        g.drawCenteredString(font,"СОЗДАТЬ "+npcCreateCount+" NPC",x+w/2,by+5,0xFFE9F4E9);
    }

    private void toggleShellPanel(String id) { invokeShell("toggleRtsOverlayPanel", new Class<?>[]{String.class}, id); }
    private void toggleShellSearch() { invokeShell("toggleRtsSearch", new Class<?>[0]); }
    private void toggleShellSettings() { invokeShell("toggleRtsSettings", new Class<?>[0]); }
    private void toggleShellNotifications() { invokeShell("toggleRtsNotifications", new Class<?>[0]); }
    private void toggleShellClock(String command) { invokeShell("commandRtsClock", new Class<?>[]{String.class}, command); }

    private void invokeShell(String methodName, Class<?>[] signature, Object... args) {
        try {
            Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
            shell.getMethod(methodName, signature).invoke(null, args);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Панель MAQAN недоступна: " + methodName), true);
        }
    }

    private void drawModeControl(GuiGraphics g, int mouseX, int mouseY) {
        List<Btn> mode = buttons();
        if (mode.isEmpty()) return;
        int x = mode.get(0).x, y = mode.get(0).y, w = mode.get(0).w * mode.size(), h = mode.get(0).h;
        g.fill(x, y, x + w, y + h, 0xEE0A0D14);
        g.renderOutline(x, y, w, h, 0xFFE6C068);
        for (Btn b : mode) button(g, b, mouseX, mouseY);
    }

    private void updateDockVisualClock() {
        long now = System.nanoTime();
        if (dockVisualFrameNanos != 0L) {
            dockVisualDeltaSeconds = Math.max(0.0F,
                    Math.min(0.05F, (now - dockVisualFrameNanos) / 1_000_000_000.0F));
        }
        dockVisualFrameNanos = now;
    }

    private float dockHoverAmount(String key, boolean hovered) {
        float current = dockHoverProgress.getOrDefault(key, 0.0F);
        float target = hovered ? 1.0F : 0.0F;
        // Exponential ease-out is frame-rate independent and has no timer/thread.
        float blend = 1.0F - (float) Math.exp(-dockVisualDeltaSeconds * 15.0F);
        float next = current + (target - current) * blend;
        if (next < 0.002F) next = 0.0F;
        if (next > 0.998F) next = 1.0F;
        dockHoverProgress.put(key, next);
        return next;
    }

    private void drawSkinHotspot(GuiGraphics g, Btn b, int mouseX, int mouseY) {
        boolean over = dockButtonHit(b, mouseX, mouseY);
        FactionCardSlot cardSlot = factionCardSlots.get(b.label);
        String icon = cardSlot == null || commanderCommandPage || controlGroupCommandPage
                ? actionIconForLabel(b.label) : cardSlot.icon();
        boolean enabled = cardSlot == null || factionActionEnabled(cardSlot);
        boolean pressed = (cardSlot != null && pressedCardAction.equals(cardSlot.action()))
                || (b.label.equals(pressedDockLabel) && System.currentTimeMillis() - pressedDockAt < 150L);
        float hover = dockHoverAmount(b.label, over && enabled);
        // The icon stays inside its original hit rectangle; only the surface treatment
        // animates. No scale transform can make the visible tile disagree with its hitbox.
        drawActionIcon(g, icon, b.x, b.y, b.w, b.h);
        drawLiveCommandGlyph(g, b, icon);
        drawDockHotkeyBadge(g, b);
        if (!enabled) {
            g.fill(b.x + 1, b.y + 1, b.x + b.w - 1, b.y + b.h - 1, 0x9905080D);
            g.renderOutline(b.x, b.y, b.w, b.h, 0xFF424A57);
        } else if (hover > 0.01F) {
            int alpha = Math.min(42, Math.max(0, Math.round(34.0F * hover)));
            g.fill(b.x + 2, b.y + 2, b.x + b.w - 2, b.y + b.h - 2,
                    (alpha << 24) | 0x00F4D58A);
            int edgeAlpha = Math.min(230, Math.max(0, Math.round(210.0F * hover)));
            g.renderOutline(b.x + 1, b.y + 1, Math.max(1,b.w - 2), Math.max(1,b.h - 2),
                    (edgeAlpha << 24) | 0x00FFE6A0);
        }
        if (pressed) {
            g.fill(b.x + 3, b.y + 3, b.x + b.w - 3, b.y + b.h - 3, 0x30FFFFFF);
            g.renderOutline(b.x + 2, b.y + 2, Math.max(1,b.w - 4), Math.max(1,b.h - 4), 0xFFE9E1D2);
        }
        if (b.on) {
            // A restrained, slow breathing accent distinguishes persistent state from hover.
            float pulse = 0.5F + 0.5F * (float) Math.sin(System.nanoTime() / 650_000_000.0D);
            int alpha = 20 + Math.round(12.0F * pulse);
            g.fill(b.x + 3, b.y + 3, b.x + b.w - 3, b.y + b.h - 3,
                    (alpha << 24) | 0x00E6C068);
            g.renderOutline(b.x + 1, b.y + 1, Math.max(1,b.w - 2), Math.max(1,b.h - 2), 0xFFFFD66E);
        }
        if (over && enabled) {
            if (!b.label.equals(hoveredTooltipKey)) {
                hoveredTooltipKey = b.label;
                hoveredTooltipSince = System.currentTimeMillis();
            }
            if (System.currentTimeMillis() - hoveredTooltipSince >= 140)
                g.renderTooltip(font, Component.literal(persistentSquadPage
                     && (b.label.startsWith("Отряд ") || b.label.startsWith("Группа "))
                     ? b.label + " · " + persistentSquadCards.stream()
                         .filter(card -> b.label.contains(card.name()))
                         .findFirst().map(card -> {
                             String state = switch (card.state()) {
                                 case "ACCEPTED" -> "Принят сервером";
                                 case "QUEUED" -> "В очереди";
                                 case "EXECUTING" -> "Выполняется";
                                 case "WAITING" -> "Ожидает загрузки";
                                 case "REPATH" -> "Ищет обходной маршрут";
                                 case "STUCK", "BLOCKED" -> "Застрял / заблокирован";
                                 case "COMPLETED" -> "Завершён";
                                 default -> "Ожидает приказа";
                             };
                             StringBuilder detail = new StringBuilder()
                                     .append(card.count()).append(" участников · ").append(card.formation())
                                     .append(" · ").append(card.stance()).append(" · ").append(card.order())
                                     .append(" · ").append(state);
                             if (card.total() > 0) detail.append(" · загружено ").append(card.loaded()).append('/').append(card.total());
                             if (card.moving() > 0) detail.append(" · движутся ").append(card.moving());
                             if (card.blocked() > 0) detail.append(" · заблокированы ").append(card.blocked());
                             if (card.waiting() > 0) detail.append(" · ожидают ").append(card.waiting());
                             if (card.queuedOrders() > 0) detail.append(" · в очереди ").append(card.queuedOrders());
                             if (!card.sourceSquads().isEmpty()) detail.append(" · исходные отряды: ").append(String.join(", ", card.sourceSquads()));
                             if (!card.reason().isBlank()) detail.append(" · причина: ").append(card.reason());
                             if (!card.members().isEmpty()) detail.append(" · получатели: ").append(card.members().size());
                             if (!card.recipientDescriptions().isEmpty()) {
                                 int shown = Math.min(4, card.recipientDescriptions().size());
                                 detail.append(" · адресаты: ").append(String.join("; ",
                                         card.recipientDescriptions().subList(0, shown)));
                                 if (card.recipientDescriptions().size() > shown)
                                     detail.append(" и ещё ").append(card.recipientDescriptions().size() - shown);
                             }
                             if (!card.leader().isBlank()) detail.append(" · командир ").append(card.leader());
                             return detail.toString();
                         }).orElse("")
                     : (cardSlot == null ? b.label : cardSlot.tooltip()) + dockHotkeyHint(b.label)), mouseX, mouseY);
        } else if (hoveredTooltipKey.equals(b.label)) {
            hoveredTooltipKey = "";
            hoveredTooltipSince = 0;
        }
    }

    /** Compact shortcut badge keeps discoverable commands visible without expanding the dock. */
    private void drawDockHotkeyBadge(GuiGraphics g, Btn b) {
        String key = dockHotkeyBadge(b.label);
        if (key.isEmpty() || b.w < 28 || b.h < 24) return;
        int textWidth = font.width(key);
        int badgeWidth = Math.min(b.w - 4, textWidth + 8);
        int x = b.x + b.w - badgeWidth - 3;
        int y = b.y + b.h - 13;
        g.fill(x, y, x + badgeWidth, y + 10, 0xCC101820);
        g.renderOutline(x, y, badgeWidth, 10, 0x997F9BAA);
        g.drawString(font, key, x + Math.max(3, (badgeWidth - textWidth) / 2), y + 1, 0xFFF4E8C8, false);
    }

    private String dockHotkeyBadge(String label) {
        if (label.startsWith("Группа ")) return label.substring("Группа ".length()).trim();
        if (label.startsWith("Строй: ")) return "Q/E";
        return switch (label) {
            case "Все войска" -> "Ctrl+A";
            case "СТОП" -> commandHotkeyName("stop");
            case "Удерживать" -> commandHotkeyName("hold");
            case "Патруль" -> commandHotkeyName("patrol");
            case "Атака", "Атаковать" -> commandHotkeyName("attack_move");
            case "Отступить" -> commandHotkeyName("retreat");
            case "Стойка" -> commandHotkeyName("stance");
            case "Строй", "Сменить строй", "Следующий строй" -> commandHotkeyName("formation");
            case "Создать отряд", "Отделить в отряд" -> commandHotkeyName("create_squad");
            case "Командир: приказ" -> commandHotkeyName("appoint_leader");
            default -> "";
        };
    }

    private String dockHotkeyHint(String label) {
        if (label.startsWith("Группа ")) {
            String number = label.substring("Группа ".length()).trim();
            return " · " + number + " — выбрать группу; Ctrl+" + number + " — сохранить выделение";
        }
        if (label.startsWith("Строй: ")) return " · Q / E — поворот строя на 15°";
        if (label.equals("Фронт − интервал")) return " · уменьшить боковой интервал; колесо — изменить, Shift — колонны";
        if (label.equals("Ряды − интервал")) return " · уменьшить расстояние между рядами; Alt+колесо — изменить";
        if (label.equals("Поворот −15°")) return " · повернуть построение против часовой стрелки на 15°";
        if (label.equals("Поворот +15°")) return " · повернуть построение по часовой стрелке на 15°";
        return switch (label) {
            case "Все войска" -> " · Ctrl+A — выбрать все доступные подразделения";
            case "Все NPC", "Выбрать всех NPC" -> " · выберите NPC; отдельная горячая клавиша не назначена";
            case "Рабочие" -> " · выбрать рабочих";
            case "СТОП" -> " · " + commandHotkeyName("stop") + " — остановить выбранные подразделения";
            case "Удерживать" -> " · " + commandHotkeyName("hold") + " / J — удерживать текущую позицию";
            case "Строй", "Сменить строй", "Следующий строй" -> " · C — сменить строй; Q / E — повернуть на 15°";
            case "Патруль" -> " · " + commandHotkeyName("patrol") + " — задать точку патруля; Shift — добавить приказ в очередь";
            case "Атака", "Атаковать" -> " · " + commandHotkeyName("attack_move") + " — атака с продвижением к точке под курсором";
            case "Отступить" -> " · " + commandHotkeyName("retreat") + " — отступление выбранных подразделений";
            case "Стойка" -> " · " + commandHotkeyName("stance") + " — сменить боевую стойку";

            case "Создать отряд", "Отделить в отряд" -> " · " + commandHotkeyName("create_squad") + " — создать постоянный отряд";
            case "Командир: приказ" -> " · " + commandHotkeyName("appoint_leader") + " — назначить командира";
            case "Фокус", "Центрировать" -> " · " + commandHotkeyName("focus_selection") + " — центрировать камеру на выделении";
            case "Выход" -> " · Esc — закрыть командный экран";
            default -> "";
        };
    }

    /** Crisp code-drawn glyphs for actions that intentionally have no bitmap asset yet. */
    private void drawLiveCommandGlyph(GuiGraphics g, Btn b, String icon) {
        // These command-card entries deliberately use crisp code glyphs until
        // dedicated bitmap artwork is supplied; do not let their semantic icon
        // keys suppress the fallback drawing.
        if (icon != null && !java.util.Set.of("move", "repair", "page", "empty").contains(icon)) return;
        String glyph = switch (b.label) {
            case "Движение" -> "➜";
            case "Строить" -> "⌂";
            case "Ремонт" -> "⚒";
            case "+", "−" -> b.label;
            case "Патруль" -> "⌖";
            case "Следовать" -> "➤";
            case "Отступить" -> "↶";
            case "Командир: приказ" -> "★";
            case "Смена строя" -> "▦";
            case "Стойка" -> "⬟";
            case "Группы →", "Отряды →", "NPC →", "Строи →" -> "➜";
            case "← Отряды", "← NPC", "← Группы", "← Командир", "← Основные", "← Строи" -> "←";
            case "Основные →" -> "➜";
            case "Следующий строй" -> "↻";
            case "Поворот −15°" -> "↶";
            case "Поворот +15°" -> "↷";
            case "Создать NPC" -> "✚";
            case "Выбрать NPC", "Выбрать NPC рядом", "Выбрать всех NPC" -> "♟";
            case "Создать смешанный отряд", "Отделить в отряд" -> "⚑";
            case "Военный набор" -> "⚔";
            case "Команды →", "Назад →" -> "←";
            case "Обновить отряды" -> "↻";
            default -> b.label.startsWith("Группа ") ? b.label.substring("Группа ".length())
                    : b.label.startsWith("Отряд ") ? b.label.substring(0, Math.min(2, b.label.length())) : "";
        };
        if (glyph.isEmpty()) return;
        int color = b.label.equals("+") ? 0xFFFFD36B : 0xFFF2E4C4;
        int textWidth = font.width(glyph);
        g.drawString(font, Component.literal(glyph), b.x + (b.w - textWidth) / 2,
                b.y + (b.h - 9) / 2, color, true);
    }

    private List<String> selectedTroopIds() {
        List<String> ids = new ArrayList<>();
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof TroopEntity troop && CommandMode.SEL.isSelected(troop.getUUID().toString()))
                ids.add(troop.getUUID().toString());
        return ids;
    }

    private List<String> selectedFormationIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>(selectedTroopIds());
        ids.addAll(selectedNpcIds());
        ids.addAll(selectedWorkerIds());
        return new ArrayList<>(ids);
    }

    private List<String> selectedWorkerIds() {
        List<String> ids = new ArrayList<>();
        if (minecraft.level == null) return ids;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof LivingEntity living && CommandMode.isWorkerEntity(living)
                    && CommandMode.SEL.isSelected(entity.getUUID().toString())
                    && CommandMode.selectable(minecraft, living))
                ids.add(entity.getUUID().toString());
        return ids;
    }

    private List<String> selectedNpcIds() {
        List<String> ids = new ArrayList<>();
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof LivingEntity living && CommandMode.isOwnedNpcEntity(living)
                    && CommandMode.SEL.isSelected(entity.getUUID().toString()))
                ids.add(entity.getUUID().toString());
        return ids;
    }

    /** Selects only owned NPC bodies in the immediate command area. */
    private void selectNearbyNpcs() {
        if (minecraft.player == null || minecraft.level == null) return;
        List<String> ids = new ArrayList<>();
        double radiusSqr = 48.0D * 48.0D;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive()
                    || !CommandMode.isOwnedNpcEntity(living)
                    || !CommandMode.selectable(minecraft, living)
                    || entity.distanceToSqr(minecraft.player) > radiusSqr) continue;
            ids.add(entity.getUUID().toString());
            if (ids.size() >= 200) break;
        }
        leavePersistentSquadCommandScope();
        CommandMode.setSelection(ids);
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                ids.isEmpty() ? "В радиусе 48 блоков нет подконтрольных NPC"
                        : "Выбрано NPC рядом: " + ids.size()), true);
    }

    private void selectAllNpcs() {
        List<String> ids = new ArrayList<>();
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof LivingEntity living && CommandMode.isOwnedNpcEntity(living)
                    && CommandMode.selectable(minecraft, living))
                ids.add(entity.getUUID().toString());
        leavePersistentSquadCommandScope();
        CommandMode.setSelection(ids);
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                ids.isEmpty() ? "В загруженной области нет доступных NPC" : "Выбрано NPC: " + ids.size()), true);
    }

    private void addNpcs() {
        if (minecraft.player == null) return;
        if (!minecraft.player.isCreative()) {
            minecraft.player.displayClientMessage(Component.literal(
                    "Создание тестовых NPC доступно в творческом режиме; обычное население создаётся поселениями."), true);
            return;
        }
        if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_people")) {
            minecraft.player.displayClientMessage(Component.literal("Модуль wf_people не загружен."), true);
            return;
        }
        // Keep the request to one unquoted Brigadier token. The server defaults this
        // authoring command to four bodies; this also remains compatible with older
        // wf_people builds whose command accepted only a name.
        minecraft.player.connection.sendCommand("wfpeople spawn Поселенец");
        minecraft.player.displayClientMessage(Component.literal(
                "Запрошено создание NPC. После появления выберите их кнопкой «NPC»."), true);
    }
    private void selectPlayerBody(){
        if(minecraft.player==null)return;
        leavePersistentSquadCommandScope();
        CommandMode.setSelection(List.of(minecraft.player.getUUID().toString()));
        minecraft.player.displayClientMessage(Component.literal("Выбрано ваше тело. ПКМ — движение/атака, X — добыча, Ctrl+ПКМ — строительство."),true);
    }

    private void addWorkers(){
        if(minecraft.player==null)return;
        if(!minecraft.player.isCreative()){
            minecraft.player.displayClientMessage(Component.literal(
                    "В обычном режиме население растёт через жильё, еду и настроение. Ручное создание жителей — творческий инструмент."),true);
            return;
        }
        minecraft.player.connection.sendCommand("wfsettle workers add 4");
    }

    private void selectAllWorkers(){
        List<String> ids=new ArrayList<>();
        for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
            if(entity instanceof LivingEntity living&&CommandMode.isWorkerEntity(living)
                    &&CommandMode.selectable(minecraft,living))ids.add(entity.getUUID().toString());
        leavePersistentSquadCommandScope();
        CommandMode.setSelection(ids);
        if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                ids.isEmpty()?"В загруженной области нет доступных рабочих":"Выбрано рабочих: "+ids.size()),true);
    }

    private void selectAllTroops(){
        List<String> ids=new ArrayList<>();
        for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
            if(entity instanceof TroopEntity troop&&CommandMode.selectable(minecraft,troop))
                ids.add(troop.getUUID().toString());
        leavePersistentSquadCommandScope();
        CommandMode.setSelection(ids);
        if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                ids.isEmpty()?"В загруженной области нет доступных войск":"Выбрано бойцов: "+ids.size()),true);
    }

    private void sendSelectedOrder(Squads.Kind order){
        List<String> ids=CommandMode.selected();
        if(ids.isEmpty()){
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal("Сначала выделите рабочих или войска"),true);
            return;
        }
        double guardX = order == Squads.Kind.GUARD && minecraft.player != null
                ? minecraft.player.getX() : 0.0D;
        double guardZ = order == Squads.Kind.GUARD && minecraft.player != null
                ? minecraft.player.getZ() : 0.0D;
        CommandMode.send(new OrderPacket(OrderPacket.ORDER, ids, order.ordinal(),
                guardX, guardZ, "", false, 0));
        if (order == Squads.Kind.STOP || order == Squads.Kind.HOLD) CommandMode.clearCommandRoutes(ids);
    }

    private void cycleSelectedFormation(){
        List<String> units = selectedFormationIds();
        if(units.isEmpty()) {
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal("Выберите принадлежащих игроку воинов или NPC"),true);
            return;
        }
        CommandMode.formation=(CommandMode.formation+1)%Formations.Type.values().length;
        OrderPacket order = formationOrder(units);
        if (order != null) CommandMode.send(order);
    }

    private void cycleSelectedStance(){
        // A selected permanent mixed squad is addressed by its canonical squad ID
        // in CommandMode.send(). Do not require a loaded TroopEntity here: a squad
        // containing only Characters/workers (or whose soldiers are unloaded) still
        // owns one server-authoritative stance for its complete roster.
        boolean permanentSquadSelected = !selectedPersistentSquadId.isBlank();
        List<String> recipients = permanentSquadSelected ? selectedFormationIds() : selectedTroopIds();
        if(recipients.isEmpty()) {
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                    permanentSquadSelected ? "В выбранном отряде нет загруженных участников"
                            : "Стойка доступна только для военных отрядов"),true);
            return;
        }
        CommandMode.stance=(CommandMode.stance+1)%Squads.Stance.values().length;
        CommandMode.send(new OrderPacket(OrderPacket.STANCE,recipients,0,0,0,"",false,CommandMode.stance));
    }

    private Object themeCall(String method, Class<?>[] signature, Object... args) {
        try {
            Class<?> manager=Class.forName("dev.maqan.platform.client.ThemeManager");
            return manager.getMethod(method,signature).invoke(null,args);
        } catch (ReflectiveOperationException | LinkageError unavailable) { return null; }
    }

    private int customPanelCount() {
        Object value=themeCall("customPanelCount",new Class<?>[0]);
        return value instanceof Integer n?n:0;
    }

    private String customPanelString(String method,String id,int index) {
        Object value=themeCall(method,new Class<?>[]{String.class,int.class},id,index);
        return value instanceof String text?text:"";
    }

    private int[] customPanelRect(String method,String id,int index) {
        Object value;
        if("customPanelBounds".equals(method))
            value=themeCall(method,new Class<?>[]{String.class,int.class,int.class},id,width,height);
        else
            value=themeCall(method,new Class<?>[]{String.class,int.class,int.class,int.class},id,index,width,height);
        return value instanceof int[] rect&&rect.length==4?rect:new int[]{0,0,0,0};
    }

    private String editorSelectedPanelId() {
        if(layoutEditorSelected.startsWith("panel:"))return layoutEditorSelected.substring(6);
        if(layoutEditorSelected.startsWith("button:")){String[] p=layoutEditorSelected.split(":");return p.length==3?p[1]:"";}
        return "";
    }
    private int editorSelectedButtonIndex() {
        if(!layoutEditorSelected.startsWith("button:"))return -1;
        String[] p=layoutEditorSelected.split(":");if(p.length!=3)return -1;
        try{return Integer.parseInt(p[2]);}catch(NumberFormatException e){return -1;}
    }
    private void editorDuplicateSelected() {
        String id=editorSelectedPanelId();if(id.isBlank())return;
        boolean ok=layoutEditorSelected.startsWith("panel:")
                ?Boolean.TRUE.equals(themeCall("editorDuplicatePanel",new Class<?>[]{String.class},id))
                :Boolean.TRUE.equals(themeCall("editorDuplicatePanelButton",new Class<?>[]{String.class,int.class},id,editorSelectedButtonIndex()));
        editorNotify(ok?"Элемент дублирован":"Не удалось дублировать элемент");
    }
    private void editorDeleteSelected() {
        String id=editorSelectedPanelId();if(id.isBlank())return;
        boolean ok=layoutEditorSelected.startsWith("panel:")
                ?Boolean.TRUE.equals(themeCall("editorRemovePanel",new Class<?>[]{String.class},id))
                :Boolean.TRUE.equals(themeCall("editorRemovePanelButton",new Class<?>[]{String.class,int.class},id,editorSelectedButtonIndex()));
        if(ok)layoutEditorSelected="";
        editorNotify(ok?"Элемент удалён":"Не удалось удалить элемент");
    }
    private void editorCycleSelectedAction() {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();if(id.isBlank()||index<0)return;
        boolean ok=Boolean.TRUE.equals(themeCall("editorCycleButtonAction",new Class<?>[]{String.class,int.class},id,index));
        editorNotify(ok?"Действие кнопки изменено":"Не удалось изменить действие");
    }

    private void editorCycleButtonState() {
        editorButtonStateIndex=(editorButtonStateIndex+1)%EDITOR_BUTTON_STATES.length;
        editorNotify("Состояние кнопки: "+EDITOR_BUTTON_STATES[editorButtonStateIndex]);
    }

    private void editorAdjustSelectedStateStyle(String field,int delta) {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();
        if(id.isBlank()||index<0){editorNotify("Сначала выберите пользовательскую кнопку");return;}
        String state=EDITOR_BUTTON_STATES[editorButtonStateIndex];
        boolean ok;
        if("normal".equals(state)) {
            ok=Boolean.TRUE.equals(themeCall("editorAdjustCustomButtonStyle",
                    new Class<?>[]{String.class,int.class,String.class,int.class},id,index,field,delta));
        } else {
            ok=Boolean.TRUE.equals(themeCall("editorAdjustCustomButtonStateStyle",
                    new Class<?>[]{String.class,int.class,String.class,String.class,int.class},id,index,state,field,delta));
        }
        editorNotify(ok?"Настройка "+state+" изменена":"Не удалось изменить настройку "+state);
    }

    private void editorAdjustSelectedButtonPalette(String field,int delta) {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();
        if(id.isBlank()||index<0){editorNotify("Сначала выберите пользовательскую кнопку");return;}
        boolean ok=Boolean.TRUE.equals(themeCall("editorAdjustCustomButtonStyle",
                new Class<?>[]{String.class,int.class,String.class,int.class},id,index,field,delta));
        editorNotify(ok?"Оформление кнопки изменено":"Не удалось изменить оформление");
    }

    private void editorAdjustSelectedButtonStyle(String field,int delta) {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();
        if(id.isBlank()||index<0){editorNotify("Сначала выберите пользовательскую кнопку");return;}
        boolean ok=Boolean.TRUE.equals(themeCall("editorAdjustCustomButtonStyle",
                new Class<?>[]{String.class,int.class,String.class,int.class},id,index,field,delta));
        editorNotify(ok?"Параметр кнопки изменён":"Параметр достиг предела");
    }

    private void editorCycleSelectedFont(int delta) {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();
        if(id.isBlank()||index<0){editorNotify("Сначала выберите пользовательскую кнопку");return;}
        boolean ok=Boolean.TRUE.equals(themeCall("editorCycleCustomButtonFont",
                new Class<?>[]{String.class,int.class,int.class},id,index,delta));
        editorNotify(ok?"Шрифт кнопки изменён":"Шрифт не изменён: нет доступных шрифтов или список исчерпан");
    }

    private void editorCycleSelectedIcon() {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();if(id.isBlank()||index<0)return;
        boolean ok=Boolean.TRUE.equals(themeCall("editorCycleButtonIcon",new Class<?>[]{String.class,int.class},id,index));
        editorNotify(ok?"Иконка кнопки изменена":"Не удалось изменить иконку");
    }

    private void editorOpenIconPicker() {
        if(editorSelectedButtonIndex()<0||editorSelectedPanelId().isBlank()) {
            editorNotify("Сначала выберите пользовательскую кнопку");return;
        }
        Object value=themeCall("editorAvailablePngIcons",new Class<?>[0]);
        layoutEditorAvailableIcons=value instanceof String[] icons?icons:new String[0];
        layoutEditorIconPickerOffset=0;layoutEditorIconPickerOpen=true;
        editorNotify(layoutEditorAvailableIcons.length+" PNG-иконок в активных ресурсах");
    }

    private void editorChoosePngIcon(int index) {
        String id=editorSelectedPanelId();int button=editorSelectedButtonIndex();
        if(id.isBlank()||button<0||index<0||index>=layoutEditorAvailableIcons.length)return;
        String icon=layoutEditorAvailableIcons[index];
        boolean ok=Boolean.TRUE.equals(themeCall("editorSetCustomButtonIcon",
                new Class<?>[]{String.class,int.class,String.class},id,button,icon));
        if(ok){layoutEditorIconPickerOpen=false;editorNotify("Иконка назначена: "+icon);}
        else editorNotify("Не удалось назначить PNG: проверьте ресурс");
    }
    private void editorNotify(String message) {
        if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(message),true);
    }
    private void editorExportTheme() {
        boolean ok=Boolean.TRUE.equals(themeCall("exportCustomTheme",new Class<?>[]{String.class},"my_theme"));
        editorNotify(ok?"Тема экспортирована: config/maqan/themes/my_theme.json":"Экспорт не выполнен: добавьте панели");
    }
    private void editorImportTheme() {
        boolean ok=Boolean.TRUE.equals(themeCall("importCustomTheme",new Class<?>[]{String.class},"my_theme"));
        editorNotify(ok?"Тема импортирована: my_theme":"Импорт не выполнен: проверьте my_theme.json");
    }
    private void editorSetCustomPanelBounds(String id,int[] r) {
        themeCall("editorSetCustomPanelBounds",new Class<?>[]{String.class,int.class,int.class,int.class,int.class,int.class,int.class},
                id,width,height,r[0],r[1],r[2],r[3]);
    }

    private void editorSetCustomButtonBounds(String id,int index,int[] r) {
        themeCall("editorSetCustomButtonBounds",new Class<?>[]{String.class,int.class,int.class,int.class,int.class,int.class,int.class,int.class},
                id,index,width,height,r[0],r[1],r[2],r[3]);
    }

    private record CustomEditorTarget(String panelId,int buttonIndex,boolean panel) {}
    private CustomEditorTarget customEditorTargetAt(double x,double y) {
        for(int p=customPanelCount()-1;p>=0;p--) {
            Object idValue=themeCall("customPanelId",new Class<?>[]{int.class},p);
            if(!(idValue instanceof String id)||id.isBlank())continue;
            Object nValue=themeCall("customPanelButtonCount",new Class<?>[]{String.class},id);
            int n=nValue instanceof Integer count?count:0;
            for(int b=n-1;b>=0;b--) {
                int[] r=customPanelRect("customPanelButtonBounds",id,b);
                if(r[2]>0&&x>=r[0]&&x<r[0]+r[2]&&y>=r[1]&&y<r[1]+r[3])
                    return new CustomEditorTarget(id,b,false);
            }
            int[] r=customPanelRect("customPanelBounds",id,-1);
            if(r[2]>0&&x>=r[0]&&x<r[0]+r[2]&&y>=r[1]&&y<r[1]+r[3])
                return new CustomEditorTarget(id,-1,true);
        }
        return null;
    }

    private void editorCreateDefaultPanel() {
        String id="custom_"+(customPanelCount()+1);
        boolean created=Boolean.TRUE.equals(themeCall("editorCreatePanel",
                new Class<?>[]{String.class,String.class,int.class,int.class,int.class,int.class},
                id,"Новая панель",420,220,360,190));
        if(created) {
            themeCall("editorAddPanelButton",new Class<?>[]{String.class,String.class,String.class,String.class,
                    int.class,int.class,int.class,int.class},id,"Стоп","stop","stop",14,38,64,64);
            themeCall("editorAddPanelButton",new Class<?>[]{String.class,String.class,String.class,String.class,
                    int.class,int.class,int.class,int.class},id,"Движение","move","move",88,38,64,64);
            if(minecraft.player!=null)minecraft.player.displayClientMessage(
                    Component.literal("Создана пользовательская панель "+id+" · Ctrl+S для сохранения"),true);
        } else if(minecraft.player!=null) minecraft.player.displayClientMessage(
                Component.literal("Не удалось создать панель (проверьте лимит или ID)"),true);
    }

    private void editorAddDefaultButton() {
        if(customPanelCount()==0){editorCreateDefaultPanel();return;}
        Object idValue=themeCall("customPanelId",new Class<?>[]{int.class},customPanelCount()-1);
        if(!(idValue instanceof String id))return;
        Object countValue=themeCall("customPanelButtonCount",new Class<?>[]{String.class},id);
        int n=countValue instanceof Integer value?value:0;
        String[] actions={"select_player","select_npcs","select_workers","select_troops","hold","formation","stance","build","recruit"};
        String action=actions[n%actions.length];
        boolean added=Boolean.TRUE.equals(themeCall("editorAddPanelButton",
                new Class<?>[]{String.class,String.class,String.class,String.class,int.class,int.class,int.class,int.class},
                id,action,action,action,14+(n%4)*72,38+(n/4)*72,64,64));
        if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                added?"Добавлена кнопка: "+action:"Не удалось добавить кнопку"),true);
    }

    private static float approach(float current,float target,float amount) {
        return current<target?Math.min(target,current+amount):Math.max(target,current-amount);
    }

    private void drawCustomPanels(GuiGraphics g,int mouseX,int mouseY) {
        panelEntranceProgress=approach(panelEntranceProgress,1.0F,Math.min(1.0F,dockVisualDeltaSeconds*1000.0F/260.0F));
        if(animationPreviewRunning) {
            animationPreviewProgress=Math.min(1.0F,animationPreviewProgress+dockVisualDeltaSeconds*1000.0F/Math.max(60,animationPreviewDurationMs));
            if(animationPreviewProgress>=1.0F)animationPreviewRunning=false;
        }
        int count=customPanelCount();
        for(int p=0;p<count;p++) {
            Object idValue=themeCall("customPanelId",new Class<?>[]{int.class},p);
            if(!(idValue instanceof String id)||id.isBlank())continue;
            int[] r=customPanelRect("customPanelBounds",id,-1);
            if(r[2]<=0||r[3]<=0)continue;
            String panelHoverKey="custom-panel:"+id;
            float panelHover=dockHoverProgress.getOrDefault(panelHoverKey,0.0F);
            boolean hovered=mouseX>=r[0]&&mouseX<r[0]+r[2]&&mouseY>=r[1]&&mouseY<r[1]+r[3];
            panelHover=approach(panelHover,hovered?1.0F:0.0F,Math.min(1.0F,dockVisualDeltaSeconds*12.0F));
            dockHoverProgress.put(panelHoverKey,panelHover);
            int panelAlpha=Math.max(0,Math.min(255,Math.round((0xD0+panelHover*0x18)*panelEntranceProgress)));
            g.fill(r[0],r[1],r[0]+r[2],r[1]+r[3],(panelAlpha<<24)|0x00101721);
            int edgeAlpha=Math.max(0,Math.min(255,Math.round(255*panelEntranceProgress)));
            int edgeColor=(edgeAlpha<<24)|(panelHover>0.02F?0x00FFD98A:0x00E6C068);
            g.fill(r[0],r[1],r[0]+r[2],r[1]+2,edgeColor);
            g.renderOutline(r[0],r[1],r[2],r[3],(edgeAlpha<<24)|(panelHover>0.02F?0x00E6C068:0x0069798B));
            Object titleValue=themeCall("customPanelTitle",new Class<?>[]{String.class},id);
            String title=titleValue instanceof String t?t:"";
            g.drawString(font,font.plainSubstrByWidth(title,Math.max(1,r[2]-16)),r[0]+8,r[1]+7,(edgeAlpha<<24)|0x00FFD88B,false);
            Object buttonCount=themeCall("customPanelButtonCount",new Class<?>[]{String.class},id);
            int buttons=buttonCount instanceof Integer n?n:0;
            for(int b=0;b<buttons;b++) {
                int[] br=customPanelRect("customPanelButtonBounds",id,b);
                if(br[2]<=0||br[3]<=0)continue;
                String icon=customPanelString("customPanelButtonIcon",id,b);
                String label=customPanelString("customPanelButtonLabel",id,b);
                int[] baseStyle=customButtonStyle(id,b);
                boolean over=customIconHit(icon,br,mouseX,mouseY,baseStyle);
                String buttonHoverKey="custom-button:"+id+":"+b;
                String action=customPanelString("customPanelButtonAction",id,b);
                String state=pressedCustomButtonKey.equals(buttonHoverKey)?"pressed"
                        :activeCustomButtonKeys.contains(buttonHoverKey)?"active"
                        :over?"hover":(action.isBlank()||"none".equalsIgnoreCase(action)?"disabled":"normal");
                int[] style=customButtonStateStyle(id,b,state);
                if(animationPreviewRunning&&animationPreviewKey.equals(buttonHoverKey)) {
                    float pulse=1.0F+0.18F*(float)Math.sin(animationPreviewProgress*Math.PI);
                    style=style.clone();style[0]=Math.max(40,Math.min(160,Math.round(style[0]*pulse)));
                    style[3]=Math.max(0,Math.min(100,Math.round(style[3]*(0.72F+0.28F*animationPreviewProgress))));
                }
                float buttonHover=dockHoverProgress.getOrDefault(buttonHoverKey,0.0F);
                int[] animation=customButtonAnimation(id,b);
                float animationStep=Math.min(1.0F,dockVisualDeltaSeconds*1000.0F/Math.max(60,animation[0]));
                buttonHover=approach(buttonHover,over?1.0F:0.0F,animationStep);
                float easedHover=easeButtonProgress(buttonHover,animation[1]);
                dockHoverProgress.put(buttonHoverKey,buttonHover);
                int baseBackground=style[4];
                int baseAlpha=(baseBackground>>>24)&0xFF;
                int configuredAlpha=Math.max(0,Math.min(255,baseAlpha*style[3]/100));
                int hoverAlpha=Math.min(255,configuredAlpha+(int)(easedHover*36));
                int background=(baseBackground&0x00FFFFFF)|(hoverAlpha<<24);
                if(hoverAlpha>0)g.fill(br[0],br[1],br[0]+br[2],br[1]+br[3],background);
                if(!icon.isBlank()&&actionIcon(icon)!=null)drawCustomStyledIcon(g,icon,br,style);
                else {
                    String fontId=customPanelButtonFont(id,b);
                    ResourceLocation fontLocation=ResourceLocation.tryParse(fontId);
                    Component styled=Component.literal(font.plainSubstrByWidth(label,Math.max(1,br[2]-6)))
                            .withStyle(textStyle->textStyle.withFont(fontLocation==null?ResourceLocation.withDefaultNamespace("default"):fontLocation));
                    g.drawCenteredString(font,styled,br[0]+br[2]/2,br[1]+(br[3]-9)/2,customPanelButtonTextColor(id,b));
                }
                if(easedHover>0.01F)g.renderOutline(br[0]+1,br[1]+1,Math.max(1,br[2]-2),Math.max(1,br[3]-2),style[5]);
            }
        }
    }

    private String customPanelButtonFont(String id,int index) {
        Object value=themeCall("customPanelButtonFont",new Class<?>[]{String.class,int.class},id,index);
        return value instanceof String fontId?fontId:"minecraft:default";
    }

    private int customPanelButtonTextColor(String id,int index) {
        Object value=themeCall("customPanelButtonTextColor",new Class<?>[]{String.class,int.class},id,index);
        return value instanceof Integer color?color:0xFFE8E0D0;
    }

    private int[] customButtonStyle(String id,int index) {
        Object value=themeCall("customPanelButtonStyle",new Class<?>[]{String.class,int.class},id,index);
        return value instanceof int[] style&&style.length==7?style:new int[]{100,0,0,100,0x354B6073,0xFFE6C068,0};
    }

    private int[] customButtonAnimation(String id,int index) {
        Object value=themeCall("customPanelButtonAnimation",new Class<?>[]{String.class,int.class},id,index);
        return value instanceof int[] a&&a.length>=2?a:new int[]{180,3};
    }

    private float easeButtonProgress(float value,int easing) {
        float t=Math.max(0.0F,Math.min(1.0F,value));
        return switch(Math.floorMod(easing,4)) {
            case 1 -> t*t;
            case 2 -> 1.0F-(1.0F-t)*(1.0F-t);
            case 3 -> t*t*(3.0F-2.0F*t);
            default -> t;
        };
    }

    private void editorPreviewSelectedButtonAnimation() {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();
        if(id.isBlank()||index<0){editorNotify("Выберите кнопку для предпросмотра");return;}
        int[] timing=customButtonAnimation(id,index);
        animationPreviewKey="custom-button:"+id+":"+index;
        animationPreviewDurationMs=Math.max(60,timing[0]);
        animationPreviewProgress=0.0F;animationPreviewRunning=true;
        editorNotify("Предпросмотр анимации запущен");
    }

    private void editorAdjustSelectedButtonAnimation(String field,int delta) {
        String id=editorSelectedPanelId();int index=editorSelectedButtonIndex();
        if(id.isBlank()||index<0){editorNotify("Сначала выберите пользовательскую кнопку");return;}
        boolean ok=Boolean.TRUE.equals(themeCall("editorAdjustCustomButtonAnimation",
                new Class<?>[]{String.class,int.class,String.class,int.class},id,index,field,delta));
        editorNotify(ok?"Параметр анимации изменён":"Параметр анимации достиг предела");
    }

    private int[] customButtonStateStyle(String id,int index,String state) {
        Object value=themeCall("customPanelButtonStateStyle",new Class<?>[]{String.class,int.class,String.class},id,index,state);
        return value instanceof int[] style&&style.length==7?style:customButtonStyle(id,index);
    }

    private void drawCustomStyledIcon(GuiGraphics g,String icon,int[] bounds,int[] style) {
        int scale=Math.max(40,Math.min(160,style[0]));
        int w=Math.max(1,bounds[2]*scale/100),h=Math.max(1,bounds[3]*scale/100);
        int x=bounds[0]+(bounds[2]-w)/2+style[1],y=bounds[1]+(bounds[3]-h)/2+style[2];
        float alpha=Math.max(0,Math.min(1,style[3]/100.0F));
        g.setColor(1.0F,1.0F,1.0F,alpha);
        try { drawActionIcon(g,icon,x,y,w,h); }
        finally { g.setColor(1.0F,1.0F,1.0F,1.0F); }
    }

    private boolean customIconHit(String icon,int[] bounds,double x,double y) {
        return customIconHit(icon,bounds,x,y,new int[]{100,0,0,100,0x354B6073,0xFFE6C068,0});
    }

    private boolean customIconHit(String icon,int[] bounds,double x,double y,int[] style) {
        if(bounds[2]<=0||bounds[3]<=0||x<bounds[0]||y<bounds[1]
                ||x>=bounds[0]+bounds[2]||y>=bounds[1]+bounds[3])return false;
        if(icon==null||icon.isBlank()||actionIcon(icon)==null)return true;
        int[] size=ACTION_ICON_SIZES.get(icon);
        if(size==null)return false;
        int insetX=Math.round(size[0]*0.125F),insetY=Math.round(size[1]*0.125F);
        int sourceW=Math.max(1,size[0]-insetX*2),sourceH=Math.max(1,size[1]-insetY*2);
        int iconScale=style.length>0?Math.max(40,Math.min(160,style[0])):100;
        int iconW=Math.max(1,bounds[2]*iconScale/100),iconH=Math.max(1,bounds[3]*iconScale/100);
        int iconX=bounds[0]+(bounds[2]-iconW)/2+(style.length>1?style[1]:0);
        int iconY=bounds[1]+(bounds[3]-iconH)/2+(style.length>2?style[2]:0);
        int destInsetX=Math.max(5,iconW/8),destInsetY=Math.max(5,iconH/8);
        int maxW=Math.max(1,iconW-destInsetX*2),maxH=Math.max(1,iconH-destInsetY*2);
        float fit=Math.min(maxW/(float)sourceW,maxH/(float)sourceH);
        int drawW=Math.max(1,Math.round(sourceW*fit)),drawH=Math.max(1,Math.round(sourceH*fit));
        int drawX=iconX+(iconW-drawW)/2,drawY=iconY+(iconH-drawH)/2;
        int dx=(int)Math.floor(x-drawX),dy=(int)Math.floor(y-drawY);
        if(dx<0||dy<0||dx>=drawW||dy>=drawH)return false;
        int sx=insetX+Math.min(sourceW-1,Math.max(0,(int)(dx/(float)drawW*sourceW)));
        int sy=insetY+Math.min(sourceH-1,Math.max(0,(int)(dy/(float)drawH*sourceH)));
        int shape=style.length>6?style[6]:0;
        if(shape==1)return true;
        double nx=(x-(drawX+drawW*0.5D))/Math.max(1.0D,drawW*0.46D);
        double ny=(y-(drawY+drawH*0.5D))/Math.max(1.0D,drawH*0.46D);
        if(shape==2)return nx*nx+ny*ny<=1.0D;
        AlphaMask mask=ACTION_ICON_MASKS.get(icon);
        if(mask!=null)return mask.opaqueAt(sx,sy);
        return nx*nx+ny*ny<=1.0D;
    }

    private boolean clickCustomPanel(double x,double y) {
        int count=customPanelCount();
        for(int p=count-1;p>=0;p--) {
            Object idValue=themeCall("customPanelId",new Class<?>[]{int.class},p);
            if(!(idValue instanceof String id)||id.isBlank())continue;
            Object buttonCount=themeCall("customPanelButtonCount",new Class<?>[]{String.class},id);
            int buttons=buttonCount instanceof Integer n?n:0;
            for(int b=buttons-1;b>=0;b--) {
                int[] r=customPanelRect("customPanelButtonBounds",id,b);
                String icon=customPanelString("customPanelButtonIcon",id,b);
                String action=customPanelString("customPanelButtonAction",id,b);
                int[] style=customButtonStyle(id,b);
                String buttonKey="custom-button:"+id+":"+b;
                String state=pressedCustomButtonKey.equals(buttonKey)?"pressed":"normal";
                style=customButtonStateStyle(id,b,state);
                if(r[2]>0&&customIconHit(icon,r,x,y,style)) {
                    pressedCustomButtonKey=buttonKey;
                    if("toggle".equalsIgnoreCase(action)) {
                        if(!activeCustomButtonKeys.add(buttonKey))activeCustomButtonKeys.remove(buttonKey);
                    }
                    executeCustomPanelAction(action);
                    return true;
                }
            }
            int[] panel=customPanelRect("customPanelBounds",id,-1);
            if(panel[2]>0&&x>=panel[0]&&x<panel[0]+panel[2]&&y>=panel[1]&&y<panel[1]+panel[3])return true;
        }
        return false;
    }

    /** Only explicitly supported, existing RTS operations may be bound by custom buttons. */
    private void executeCustomPanelAction(String action) {
        switch(action) {
            case "select_player" -> selectPlayerBody();
            case "select_npcs" -> selectAllNpcs();
            case "select_workers" -> selectAllWorkers();
            case "select_troops" -> selectAllTroops();
            case "stop" -> sendSelectedOrder(Squads.Kind.STOP);
            case "hold" -> sendSelectedOrder(Squads.Kind.HOLD);
            case "move" -> sendSelectedOrder(Squads.Kind.MOVE);
            case "formation" -> cycleSelectedFormation();
            case "stance" -> cycleSelectedStance();
            case "build" -> { buildOpen=!buildOpen; if(buildOpen)recruitOpen=false; }
            case "recruit" -> toggleRecruit();
            case "toggle_minimap" -> invokeShell("toggleRtsOverlayPanel",new Class<?>[]{String.class},"minimap");
            default -> { if(minecraft.player!=null)minecraft.player.displayClientMessage(
                    Component.literal("Неизвестное действие пользовательской кнопки: "+action),true); }
        }
    }

    private void drawCommandDock(GuiGraphics g, int mouseX, int mouseY) {
        // The shared utility rail and bottom command card stay visible in every camera view.
        if (embeddedInMaqan) {
            int railX = Math.max(4, width - 62);
            int railTop = Math.max(36, Math.min(height - 224, height / 2 - 102));
            g.fill(railX - 4, railTop - 22, width - 4, railTop + 6 * 34 - 2, 0xB910141B);
            g.renderOutline(railX - 4, railTop - 22, Math.max(1, width - railX), 6 * 34 + 24, 0x805C7185);
            g.drawString(font, Component.literal("КОМАНДЫ"), railX - 1, railTop - 16, 0xFFE6EAF0, false);
        }
        for (Btn button : dockButtons()) {
            drawSkinHotspot(g, button, mouseX, mouseY);
            boolean squadCard = (persistentSquadPage
                    && (button.label().startsWith("Отряд ") || button.label().startsWith("Группа ")))
                    || (hierarchyCommandPage && button.label().startsWith("ОТРЯД · "));
            if (squadCard && !button.label().endsWith("Пусто")) {
                float fit = Math.min(button.w() / (float) UNIT_FRAME_WIDTH,
                        button.h() / (float) UNIT_FRAME_HEIGHT);
                int frameW = Math.max(1, Math.round(UNIT_FRAME_WIDTH * fit));
                int frameH = Math.max(1, Math.round(UNIT_FRAME_HEIGHT * fit));
                // Paint the decorative frame last so its native rim remains visible
                // above the card glyph; the transparent center leaves the glyph readable.
                drawUnitFrame(g, button.x() + (button.w() - frameW) / 2,
                        button.y() + (button.h() - frameH) / 2, frameW, frameH);
            }
        }
        drawCustomPanels(g,mouseX,mouseY);
        if (!embeddedInMaqan) {
            for (Btn button : chromeButtons()) drawSkinHotspot(g, button, mouseX, mouseY);
            drawModeControl(g, mouseX, mouseY);
        }
    }

    private void toggleRecruit(){
        // The old military entry point now opens the shared creator directly.
        // NPC and troop authoring remain one window with two tabs.
        switchCreatorTab(1);
        picked=null;
    }

    private int recruitPanelX(){return panelX();}
    private int recruitPanelY(){return panelY();}
    private int recruitPanelH(){return panelH();}
    private boolean inRecruitPanel(double x,double y){
        return (recruitOpen||(npcCreateOpen&&creatorTroopsTab))
                &&x>=recruitPanelX()&&x<recruitPanelX()+panelW()
                &&y>=recruitPanelY()&&y<recruitPanelY()+recruitPanelH();
    }
    private void drawRecruitPanel(GuiGraphics g,int mouseX,int mouseY){
        int x=recruitPanelX(),y=recruitPanelY(),w=panelW(),h=recruitPanelH();
        drawConceptWindow(g, "tools");
        if (!embeddedInMaqan) {
            g.fill(x,y,x+w,y+h,0xE8101721);
            g.renderOutline(x,y,w,h,0xFF536D83);
        }
        g.drawString(font,"СОЗДАНИЕ · ОТРЯДЫ",x+30,y+7,0xFFFFD88B,false);
        drawCreatorTabs(g,x,y,w,creatorArmyTab?2:1);
        int selectedCount=recruitBatch.getOrDefault(selectedRecruitType,recruitCount);
        g.drawString(font,font.plainSubstrByWidth(minecraft.player!=null&&minecraft.player.isCreative()
                ?"Творческий режим · без зданий и ресурсов"
                :"Здание + инструктор · склад + золото",w-104),x+8,y+23,0xFF9EAFC0,false);
        g.drawString(font,"−",x+w-78,y+23,0xFFE6D7B8,false);
        g.drawString(font,String.valueOf(selectedCount),x+w-52,y+23,0xFFFFFFFF,false);
        g.drawString(font,"+",x+w-24,y+23,0xFFE6D7B8,false);
        int rowY=y+39,shown=0;
        int visibleRows=Math.max(1,(h-39-34)/23);
        recruitScroll=Math.max(0,Math.min(recruitScroll,Math.max(0,recruitOptions.size()-visibleRows)));
        for(int optionIndex=recruitScroll;optionIndex<recruitOptions.size()&&shown<visibleRows;optionIndex++){
            RecruitOption option=recruitOptions.get(optionIndex);
            boolean active=option.id().equals(selectedRecruitType);
            boolean queued=recruitBatch.containsKey(option.id());
            boolean hover=mouseX>=x+5&&mouseX<x+w-5&&mouseY>=rowY&&mouseY<rowY+22;
            if(active||queued||hover)g.fill(x+5,rowY,x+w-5,rowY+21,
                    queued?0x665B7045:active?0x664C778D:0x443B5063);
            String title=font.plainSubstrByWidth(option.name(),w-86);
            g.drawString(font,title,x+10,rowY+3,active?0xFFFFE4A5:0xFFE3E8EF,false);
            String meta=recruitRoleName(option.role())+" · "+option.cost()+" зол.";
            g.drawString(font,font.plainSubstrByWidth(meta,w-86),x+10,rowY+12,0xFF93A6B8,false);
            String queuedCount=queued?"×"+recruitBatch.get(option.id()):"";
            if(!queuedCount.isEmpty())g.drawString(font,queuedCount,x+w-35,rowY+6,0xFFBCE6A0,false);
            else if(active)g.drawString(font,"◆",x+w-19,rowY+6,0xFFFFD36A,false);
            rowY+=23;shown++;
        }
        if(recruitOptions.isEmpty())
            g.drawString(font,buildError.isBlank()?"Получение списка войск…":buildError,x+8,y+54,0xFFFFB77A,false);
        RecruitOption selected=recruitOptions.stream().filter(o->o.id().equals(selectedRecruitType)).findFirst().orElse(null);
        int batchMen=recruitBatch.values().stream().mapToInt(Integer::intValue).sum();
        if(!recruitBatch.isEmpty()){
            g.drawString(font,"Очередь: "+recruitBatch.size()+" типов · "+batchMen+" бойцов",x+8,y+h-31,0xFF9EC7B3,false);
            g.fill(x+8,y+h-20,x+w-8,y+h-5,0xFF315A46);
            g.drawCenteredString(font,"СОЗДАТЬ ОТРЯДЫ · "+batchMen,x+w/2,y+h-17,0xFFE9F4E9);
        } else if(selected!=null){
            String supply=selected.supply().entrySet().stream().map(e->e.getKey()+" "+e.getValue()*recruitCount)
                    .collect(java.util.stream.Collectors.joining(" · "));
            g.drawString(font,font.plainSubstrByWidth("Снабжение: "+supply,w-16),x+8,y+h-31,0xFF9EC7B3,false);
            g.fill(x+8,y+h-20,x+w-8,y+h-5,0xFF315A46);
            g.drawCenteredString(font,"НАНЯТЬ "+recruitCount+" · "+selected.id(),x+w/2,y+h-17,0xFFE9F4E9);
        }
    }
    private static String recruitRoleName(String role){
        return switch(role){
            case "ranged" -> "Стрелки";
            case "cavalry" -> "Конница";
            case "support" -> "Поддержка";
            case "siege" -> "Осадные";
            default -> "Пехота";
        };
    }
    private void recruitPanelClick(double x,double y){
        int px=recruitPanelX(),py=recruitPanelY(),w=panelW(),h=panelH();
        if(y<py+24&&creatorTabHit(x,px,w)){switchCreatorTab(creatorTabAt(x,px,w));return;}
        if(y>=py+20&&y<py+39){
            int current=recruitBatch.getOrDefault(selectedRecruitType,recruitCount);
            int next=current;
            if(x>=px+w-86&&x<px+w-62)next=Math.max(1,current-1);
            else if(x>=px+w-42&&x<px+w-10)next=Math.min(minecraft.player!=null&&minecraft.player.isCreative()?1000:Squads.MAX_SIZE,current+1);
            else return;
            recruitCount=next;
            if(recruitBatch.containsKey(selectedRecruitType))recruitBatch.put(selectedRecruitType,next);
            return;
        }
        if(y>=py+39&&y<py+h-34){
            int row=(int)((y-(py+39))/23);
            int visibleRows=Math.max(1,(h-39-34)/23);
            if(row>=0&&row<visibleRows){
                int index=recruitScroll+row;
                if(index>=0&&index<recruitOptions.size()){
                    selectedRecruitType=recruitOptions.get(index).id();
                    if(recruitBatch.containsKey(selectedRecruitType))recruitBatch.remove(selectedRecruitType);
                    else recruitBatch.put(selectedRecruitType,recruitCount);
                }
            }
            return;
        }
        if(y>=py+h-22){
            if(minecraft.player==null||minecraft.player.connection==null)return;
            if(!recruitBatch.isEmpty()){
                // Every archetype is validated independently by the server-side raise transaction.
                for(var entry:recruitBatch.entrySet())
                    minecraft.player.connection.sendCommand("wftroops raise "+entry.getKey()+" "+entry.getValue());
                recruitBatch.clear();
            } else {
                RecruitOption chosen=recruitOptions.stream().filter(o->o.id().equals(selectedRecruitType)).findFirst().orElse(null);
                if(chosen==null)return;
                minecraft.player.connection.sendCommand("wftroops raise "+chosen.id()+" "+recruitCount);
            }
            recruitOpen=false;
        }
    }

    /** Standalone settlement summary stays inside the current game viewport. */
    private int settlementSummaryHeight() {
        return Math.max(72, Math.min(220, height - 42));
    }

    private int panelW() { return embeddedInMaqan ? conceptWindowRect(false)[2] : Math.max(1, Math.min(npcCreateOpen && !creatorTroopsTab && !creatorArmyTab ? 340 : PANEL_W, width - 8)); }
    private int panelX() { return embeddedInMaqan ? conceptWindowRect(false)[0] : Math.max(0, width - panelW() - 4); }
    private int panelY() { return embeddedInMaqan ? conceptWindowRect(false)[1] : 26; }
    private int panelH() { return embeddedInMaqan ? conceptWindowRect(false)[3] : Math.max(3, height - panelY() - 56); }

    private boolean inBuildPanel(double px, double py) { return buildOpen && px >= panelX() && px < panelX() + panelW() && py >= panelY() && py < panelY() + panelH(); }

    private boolean inSelPanel(double px, double py) { return !embeddedInMaqan && px < 192 && py > height - 90; }

    private int[] miniMapBounds() {
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            boolean orkConsole = Boolean.TRUE.equals(themes.getMethod("usesOrkConsole").invoke(null));
            if (orkConsole) {
                Object ork = themes.getMethod("rtsOrkMinimapBounds", int.class, int.class)
                        .invoke(null, width, height);
                if (ork instanceof int[] r && r.length == 4 && r[2] > 40 && r[3] > 40) return r;
                // Never fall back to the unrelated legacy minimap rectangle while
                // the Ork console is active. A missing well must not spawn a second map.
                return new int[]{0, 0, 0, 0};
            }
            Object value = themes.getMethod("elementBounds", int.class, int.class, String.class)
                    .invoke(null, width, height, "mm");
            if (value instanceof int[] r && r.length == 4 && r[2] > 40 && r[3] > 40) return r;
        } catch (ReflectiveOperationException | LinkageError ignored) { }
        return new int[]{8, height - 104, 146, 96};
    }
    private int miniMapInset() {
        // The Ork artwork bounds already describe the recessed map viewport,
        // not an outer legacy frame. Applying the old inset here shrinks and
        // shifts the live map a second time.
        if (usesOrkConsoleDock()) return 0;
        int[] bounds=miniMapBounds();
        return Math.max(2,Math.min(8,Math.min(bounds[2],bounds[3])/24));
    }
    private int miniMapX() { return miniMapBounds()[0]+miniMapInset(); }
    private int miniMapY() { return miniMapBounds()[1]+miniMapInset(); }
    // Never impose a desktop-sized minimum on a scaled frame: at GUI Scale 3-4
    // the minimap must shrink with its own artwork instead of spilling off-screen.
    private int miniMapW() { return Math.max(1,miniMapBounds()[2]-miniMapInset()*2); }
    private int miniMapH() { return Math.max(1,miniMapBounds()[3]-miniMapInset()*2); }
    private boolean overThemeButton(double x,double y) {
        if (!settlementOpen) return false;
        int bx=miniMapX()+miniMapW()-58, by=miniMapY()+2;
        return x>=bx&&x<bx+54&&y>=by&&y<by+16;
    }
    private void cycleInterfaceTheme() {
        try {
            Class<?> themes=Class.forName("dev.maqan.platform.client.ThemeManager");
            themes.getMethod("nextTheme").invoke(null);
            cachedSkin=""; skinCacheUntil=0;
        } catch(ReflectiveOperationException | LinkageError error) {
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal("Не удалось переключить тему интерфейса"),true);
        }
    }
    private boolean overMiniMap(double x, double y) {
        return embeddedInMaqan && x >= miniMapX() && x < miniMapX()+miniMapW()
                && y >= miniMapY() && y < miniMapY()+miniMapH();
    }

    boolean overPanel(double px, double py) {        if (insideWorkPalette(px, py) || overThemeButton(px, py) || overMiniMap(px, py)) return true;

        if (!embeddedInMaqan) {
            for (Btn button : buttons()) if (button.hit(px, py)) return true;
            for (Btn button : chromeButtons()) if (button.hit(px, py)) return true;
        }
        for (Btn button : dockButtons()) if (button.hit(px, py)) return true;
        if (!embeddedInMaqan && overHeightWidget(px, py)) return true;
        if (!embeddedInMaqan && py >= height - 28 && py < height - 2) return true;
        if (!embeddedInMaqan && onZoomSlider(px, py)) return true;
        if (settlementOpen && settlement != null) {
            int[] rect = embeddedInMaqan ? conceptWindowRect(true)
                    : new int[]{4,34,250,settlementSummaryHeight()};
            if (px >= rect[0] && px < rect[0] + rect[2]
                    && py >= rect[1] && py < rect[1] + rect[3]) return true;
        }
        if (conceptLeftPanel > 0) {
            int[] left = conceptWindowRect(true);
            if (px >= left[0] && px < left[0] + left[2] && py >= left[1] && py < left[1] + left[3]) return true;
        }
        if (conceptRightPanel >= 0 && !buildOpen && !recruitOpen && !npcCreateOpen) {
            int[] right = conceptWindowRect(false);
            if (px >= right[0] && px < right[0] + right[2] && py >= right[1] && py < right[1] + right[3]) return true;
        }
        if (insideUnitSlotArea(px, py) || insideRtsConsole(px, py)) return true;
        return inBuildPanel(px, py) || inRecruitPanel(px, py) || inNpcCreatePanel(px, py) || inSelPanel(px, py);
    }

    private List<String> categories() {
        List<String> out = new ArrayList<>();
        for (String[] c : CATS) for (BuildGhost.Def d : defs) if (d.category().equals(c[0])) { out.add(c[0]); break; }
        return out;
    }

    private static String catName(String id) { for (String[] c : CATS) if (c[0].equals(id)) return c[1]; return id; }

    private List<BuildGhost.Def> visibleDefs() {
        List<BuildGhost.Def> l = new ArrayList<>();
        for (BuildGhost.Def d : defs) if (cat.isEmpty() || d.category().equals(cat)) l.add(d);
        return l;
    }

    private int categoryRowCount() {
        int left = panelX() + 6, right = panelX() + panelW() - 4;
        int cursor = left, rows = 0;
        List<String> chips = new ArrayList<>();
        chips.add("");
        chips.addAll(categories());
        for (String category : chips) {
            String label = category.isEmpty() ? "Все" : catName(category);
            int chipWidth = font.width(label) + 8;
            if (cursor + chipWidth > right) { cursor = left; rows++; }
            cursor += chipWidth + 3;
        }
        return rows + 1;
    }

    private int buildListY() { return panelY() + 40 + categoryRowCount() * 12 + 4; }

    private int rowsFit() {
        return Math.max(0, (panelY() + panelH() - buildListY() - 20) / ROW);
    }

    // ---------- two-row central unit roster, framed by Ork-Unit.png ----------
    private static final int UNIT_SLOT_COUNT = 4;
    private static net.minecraft.server.packs.resources.ResourceManager unitFrameManager;
    private static ResourceLocation unitFrameTexture;
    private static final int UNIT_FRAME_WIDTH = 128;
    private static final int UNIT_FRAME_HEIGHT = 171;

    private static ResourceLocation unitFrameTexture() {
        var manager = Minecraft.getInstance().getResourceManager();
        if (unitFrameManager != manager) {
            unitFrameManager = manager;
            unitFrameTexture = null;
        }
        if (unitFrameTexture != null) return unitFrameTexture;
        ResourceLocation candidate = ResourceLocation.tryBuild("maqan",
                "textures/gui/rts/icons/unit/ork-unit.png");
        if (manager.getResource(candidate).isEmpty()) return null;
        unitFrameTexture = candidate;
        return unitFrameTexture;
    }

    private void drawUnitFrame(GuiGraphics g, int x, int y, int w, int h) {
        ResourceLocation texture = unitFrameTexture();
        if (texture == null) return;
        // Preserve the asset's native 128x171 aspect ratio; never crop it to 128x128.
        g.blit(texture, x, y, w, h, 0.0F, 0.0F,
                UNIT_FRAME_WIDTH, UNIT_FRAME_HEIGHT, UNIT_FRAME_WIDTH, UNIT_FRAME_HEIGHT);
    }

    private int unitSlotCount() {
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value = themes.getMethod("rtsUnitSlotCount", int.class, int.class)
                    .invoke(null, width, height);
            if (value instanceof Number count && count.intValue() > 0)
                return Math.min(UNIT_SLOT_COUNT, count.intValue());
        } catch (ReflectiveOperationException | LinkageError ignored) { }
        return UNIT_SLOT_COUNT;
    }

    private int[] unitSlotBounds(int index) {
        if (index < 0 || index >= unitSlotCount()) return new int[]{0, 0, 0, 0};
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value = themes.getMethod("rtsUnitSlotBounds", int.class, int.class, int.class)
                    .invoke(null, width, height, index);
            if (value instanceof int[] rect && rect.length == 4 && rect[2] > 0 && rect[3] > 0) return rect;
        } catch (ReflectiveOperationException | LinkageError ignored) { }
        int col = index % 4, row = index / 4;
        return new int[]{ux(820 + col * 126), uy(666 + row * 38),
                Math.max(1, us(112)), Math.max(1, us(150))};
    }

    private int unitSlotAt(double x, double y) {
        for (int i = 0; i < unitSlotCount(); i++) {
            int[] r = unitSlotBounds(i);
            if (x >= r[0] && x < r[0] + r[2] && y >= r[1] && y < r[1] + r[3]) return i;
        }
        return -1;
    }

    private boolean insideUnitSlotArea(double x, double y) {
        return unitSlotAt(x, y) >= 0;
    }

    /** The entire visible bottom console is UI; blank texture areas must never issue world orders. */
    private boolean insideRtsConsole(double x, double y) {
        if (!embeddedInMaqan) return false;
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value = themes.getMethod("rtsConsoleBounds", int.class, int.class)
                    .invoke(null, width, height);
            if (value instanceof int[] r && r.length == 4 && r[2] > 0 && r[3] > 0)
                return x >= r[0] && x < r[0] + r[2] && y >= r[1] && y < r[1] + r[3];
        } catch (ReflectiveOperationException | LinkageError ignored) { }
        return y >= height - 176 && x >= 304 && x < 1150;
    }

    /** Small AI badge on the existing unit card cycles the server-persisted combat profile. */
    private boolean cycleExternalMobProfileAt(double x, double y) {
        if (minecraft == null || minecraft.player == null) return false;
        List<String> ids = CommandMode.selected();
        int shown = Math.min(ids.size(), unitSlotCount());
        for (int i = 0; i < shown; i++) {
            int[] slot = unitSlotBounds(i);
            int bx = slot[0] + slot[2] - 29, by = slot[1] + 5;
            if (x < bx || x >= bx + 25 || y < by || y >= by + 13) continue;
            net.minecraft.world.entity.Entity entity = selectedEntity(ids.get(i));
            if (!(entity instanceof Mob mob) || !mob.isAlive()) return true;
            TroopsMod.NET.sendToServer(new OrderPacket(OrderPacket.MOB_PROFILE,
                    List.of(mob.getUUID().toString()), 0, 0, 0, "", false, 0));
            minecraft.player.displayClientMessage(Component.literal(
                    "Запрошено подтверждение боевого профиля: " + mob.getDisplayName().getString()), true);
            return true;
        }
        return false;
    }

    private boolean inspectAt(double x, double y) {
        if (!insideUnitSlotArea(x, y)) return false;
        int index = unitSlotAt(x, y);
        List<String> ids = CommandMode.selected();
        if (index >= 0 && index < ids.size()) {
            net.minecraft.world.entity.Entity entity = selectedEntity(ids.get(index));
            if (entity != null) {
                // Focus is presentation state only: do not mutate persistent squad scope,
                // mixed recipients, queued orders, or the RTS camera target.
                inspectorFocus.focus(ids.get(index), ids);
                conceptRightPanel = 3;
            }
        }
        return true;
    }

    private void drawConceptWindow(GuiGraphics g, String panelId) {
        if (!embeddedInMaqan) return;
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            String side = "navigation".equals(panelId) ? "left" : "right";
            themes.getMethod("renderConceptPanel", GuiGraphics.class, int.class, int.class, String.class)
                    .invoke(null, g, width, height, side);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Standalone troop screens retain their local panels without MAQAN Platform.
        }
    }

    /** Bounds are sourced from the exact active theme manifest rectangle used to paint lp/rp. */
    private int[] conceptWindowRect(boolean left) {
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value = themes.getMethod("conceptPanelBounds", int.class, int.class, String.class)
                    .invoke(null, width, height, left ? "left" : "right");
            if (value instanceof int[] rect && rect.length == 4 && rect[2] > 0 && rect[3] > 0)
                return rect;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // WorldForge remains standalone when the optional Platform is absent.
        }
        int[] rect = left ? new int[]{58,60,336,522} : new int[]{1028,60,1328,522};
        return new int[]{ux(rect[0]), uy(rect[1]), ux(rect[2]-rect[0]), uy(rect[3]-rect[1])};
    }

    private void drawSettlementPanel(GuiGraphics g) {
        if (!settlementOpen) return;
        if (settlement == null) { drawConceptPanelText(g, true, 0); return; }
        int[] leftRect = embeddedInMaqan ? conceptWindowRect(true) : new int[]{4,34,250,settlementSummaryHeight()};
        int x = leftRect[0], y = leftRect[1], w = leftRect[2], h = leftRect[3];
        drawConceptWindow(g, "navigation");
        if (!embeddedInMaqan) {
            g.fill(x, y, x + w, y + h, 0xD910121A);
            g.fill(x, y, x + w, y + 1, 0xFF8A7040);
        }
        g.drawString(font, "ПОСЕЛЕНИЕ · " + settlement.name, x + 30, y + 7, 0xFFE6C875, false);
        String pop = "Жители " + settlement.workers.size() + " / жильё " + settlement.housing()
                + " · настроение " + settlement.approval() + " · здания " + settlement.buildings.size();
        g.drawString(font, font.plainSubstrByWidth(pop, w - 12), x + 6, y + 17, 0xFFD7DCE8, false);
        if (h < 60) return;
        int rx = x + 6, ry = y + 31, col = 0;
        for (var entry : settlement.defs.resourceNames.entrySet()) {
            String text = entry.getValue() + " " + (int) settlement.amount(entry.getKey());
            int tw = font.width(text) + 12;
            if (rx + tw > x + w - 4) { rx = x + 6; ry += 14; col++; }
            if (ry > y + h - 12) break;
            g.drawString(font, text, rx, ry, 0xFFB8D8A0, false);
            rx += tw;
        }
        g.drawString(font, "Рабочие, армия, стройка и приказы — в этом командном пространстве", x + 6, y + h - 11, 0xFF9EA4B5, false);
    }

    private void refreshVisibleEntityIndex() {
        if (minecraft == null || minecraft.level == null) {
            visibleEntityIndex = Map.of();
            visibleSelectionSignature = "";
            lastVisibleIndexTick = Long.MIN_VALUE;
            return;
        }
        List<String> selected = CommandMode.selected();
        String focus = inspectorFocus.id();
        if (selected.isEmpty() && focus.isBlank()) {
            visibleEntityIndex = Map.of();
            visibleSelectionSignature = "";
            lastVisibleIndexTick = minecraft.level.getGameTime();
            return;
        }
        String signature = String.join("|", selected) + "|focus:" + focus;
        long tick = minecraft.level.getGameTime();
        if (signature.equals(visibleSelectionSignature)
                && lastVisibleIndexTick != Long.MIN_VALUE && tick - lastVisibleIndexTick < 5L) return;
        java.util.Set<String> wanted = new java.util.HashSet<>(selected);
        if (!focus.isBlank()) wanted.add(focus);
        Map<String, net.minecraft.world.entity.Entity> index = new HashMap<>();
        if (minecraft.player != null && wanted.remove(minecraft.player.getUUID().toString()))
            index.put(minecraft.player.getUUID().toString(), minecraft.player);
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            String id = entity.getUUID().toString();
            if (wanted.remove(id)) index.put(id, entity);
            if (wanted.isEmpty()) break;
        }
        visibleEntityIndex = Map.copyOf(index);
        visibleSelectionSignature = signature;
        lastVisibleIndexTick = tick;
    }

    private net.minecraft.world.entity.Entity selectedEntity(String id) {
        if (id == null || minecraft == null || minecraft.level == null) return null;
        net.minecraft.world.entity.Entity entity = visibleEntityIndex.get(id);
        if (entity != null) return entity;
        if (minecraft.player != null && minecraft.player.getUUID().toString().equals(id)) return minecraft.player;
        return null;
    }

    private String unitDetailText(net.minecraft.world.entity.Entity entity) {
        if (entity == null) return "";
        List<String> details = new ArrayList<>();
        String type = ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()).toString();
        if (entity instanceof Mob && !(entity instanceof TroopEntity))
            details.add("Модель / EntityType: " + type);
        String[] methods = "wf_people:npc".equals(type)
                ? new String[]{"inspectorProfession", "inspectorRace", "inspectorCulture", "inspectorTraits"}
                : "wf_settle:worker".equals(type)
                ? new String[]{"professionId", "statusLabel", "workAreaLabel"}
                : entity instanceof TroopEntity ? new String[]{"unitId", "moralePct"} : new String[0];
        if (entity instanceof Mob) {
            UUID uuid = entity.getUUID();
            dev.worldforge.people.mc.client.ClientProfileCache.request(uuid);
            Map<String, Object> profile = dev.worldforge.people.mc.client.ClientProfileCache.get(uuid);
            if (!profile.isEmpty()) {
                String profession = dev.worldforge.people.mc.client.ClientProfileCache.text(uuid, "profession");
                String globalName = dev.worldforge.people.mc.client.ClientProfileCache.text(uuid, "name");
                if (!globalName.isBlank()) details.add("Персонаж: " + globalName);
                if (!profession.isBlank()) details.add("Профессия: " + profession);
                Object level = profile.get("level");
                if (level instanceof Number number) details.add("Уровень: " + number.intValue());
                int command = dev.worldforge.people.mc.client.ClientProfileCache.number(uuid, "skills", "command");
                int archery = dev.worldforge.people.mc.client.ClientProfileCache.number(uuid, "skills", "archery");
                if (command > 0 || archery > 0) details.add("Командование " + command + " · Стрельба " + archery);
                Object abilities = profile.get("abilities");
                if (abilities instanceof List<?> list && !list.isEmpty()) {
                    List<String> names = new ArrayList<>();
                    for (Object raw : list) if (raw instanceof Map<?, ?> ability) {
                        Object name = ability.get("name");
                        if (name != null && names.size() < 3) names.add(String.valueOf(name));
                    }
                    if (!names.isEmpty()) details.add("Способности: " + String.join(", ", names));
                }
            }
        }
        for (String method : methods) {
            try {
                Object value = entity.getClass().getMethod(method).invoke(entity);
                if (value == null) continue;
                String text = value.toString().trim();
                if (!text.isEmpty() && !"unassigned".equalsIgnoreCase(text) && !"0".equals(text))
                    details.add(method + ": " + text);
            } catch (ReflectiveOperationException | RuntimeException ignored) { }
        }
        if (entity instanceof LivingEntity living) {
            ItemStack mainHand = living.getMainHandItem();
            ItemStack offHand = living.getOffhandItem();
            if (!mainHand.isEmpty()) details.add("Правая рука: " + mainHand.getHoverName().getString());
            if (!offHand.isEmpty()) details.add("Левая рука: " + offHand.getHoverName().getString());
            List<String> armor = new ArrayList<>();
            for (ItemStack stack : living.getArmorSlots())
                if (!stack.isEmpty()) armor.add(stack.getHoverName().getString());
            if (!armor.isEmpty()) details.add("Экипировка: " + String.join(", ", armor));
        }
        return String.join(" · ", details);
    }

    /** Live combat values only; absent attributes stay explicitly unavailable. */
    private String unitCombatStats(net.minecraft.world.entity.Entity entity) {
        if (!(entity instanceof LivingEntity living)) return "Нет загруженной боевой сущности";
        List<String> values = new ArrayList<>();
        values.add(String.format(Locale.ROOT, "HP %.1f/%.1f", living.getHealth(), living.getMaxHealth()));
        net.minecraft.world.entity.ai.attributes.AttributeInstance armor =
                living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR);
        net.minecraft.world.entity.ai.attributes.AttributeInstance toughness =
                living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ARMOR_TOUGHNESS);
        net.minecraft.world.entity.ai.attributes.AttributeInstance damage =
                living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
        net.minecraft.world.entity.ai.attributes.AttributeInstance attackSpeed =
                living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED);
        net.minecraft.world.entity.ai.attributes.AttributeInstance movement =
                living.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (armor != null) values.add(String.format(Locale.ROOT, "Броня %.1f", armor.getValue()));
        if (toughness != null && toughness.getValue() > 0)
            values.add(String.format(Locale.ROOT, "Твёрдость %.1f", toughness.getValue()));
        if (damage != null) values.add(String.format(Locale.ROOT, "Урон %.1f", damage.getValue()));
        if (attackSpeed != null) values.add(String.format(Locale.ROOT, "Скорость атаки %.2f", attackSpeed.getValue()));
        if (movement != null) values.add(String.format(Locale.ROOT, "Скорость %.3f", movement.getValue()));
        if (living instanceof Mob mob) {
            values.add("AI " + (mob.isNoAi() ? "отключён" : "активен"));
            dev.worldforge.people.mc.client.ClientProfileCache.request(living.getUUID());
            Map<String, Object> profile = dev.worldforge.people.mc.client.ClientProfileCache.get(living.getUUID());
            Object mana = profile.get("mana");
            if (mana instanceof Number number)
                values.add(String.format(Locale.ROOT, "Мана %.1f", number.doubleValue()));
        }
        return String.join(" · ", values);
    }

    private boolean drawCanonicalUnitPortrait(GuiGraphics g, net.minecraft.world.entity.Entity entity,
                                                int x, int y, int width, int height, float partialTick) {
        if (entity == null) return false;
        String type = ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()).toString();
        String key = "unit", value = "";
        if ("wf_people:npc".equals(type)) {
            key = "profession";
            try { value = String.valueOf(entity.getClass().getMethod("inspectorProfession").invoke(entity)); }
            catch (ReflectiveOperationException | RuntimeException ignored) { return false; }
        } else if ("wf_settle:worker".equals(type)) {
            key = "profession";
            try { value = String.valueOf(entity.getClass().getMethod("professionId").invoke(entity)); }
            catch (ReflectiveOperationException | RuntimeException ignored) { return false; }
        } else if (entity instanceof TroopEntity troop) {
            value = troop.unitId();
        } else return false;
        return !value.isBlank() && dev.worldforge.mod.client.WorldObjectModelPreview.renderByTag(
                g, key, value, x, y, width, height, "HEAD", partialTick);
    }

    /** Render live unit models, then the ornamental frame and readable health/name overlays. */
    private void drawHybridSelectionSummary(GuiGraphics g) {
        if (CommandMode.RIG.view != CameraRig.View.HYBRID) return;
        int[] first = unitSlotBounds(0);
        int squads = CommandMode.selectedCommandSquadCount();
        int individuals = CommandMode.selectedCommandIndividualCount();
        int objects = squads + individuals;
        String label = "ОБЪЕКТЫ " + objects + "  ·  ОТРЯДЫ " + squads + "  ·  ОДИНОЧНЫЕ " + individuals;
        int x = first[0];
        int y = Math.max(3, first[1] - 15);
        int width = font.width(label);
        g.fill(x - 3, y - 2, x + width + 3, y + 10, 0xB910141D);
        g.drawString(font, label, x, y, 0xFFFFD98A, false);
    }

    private void drawUnitInspector(GuiGraphics g, float partialTick) {
        List<String> ids = CommandMode.selected();
        if (buildOpen || recruitOpen || npcCreateOpen) return;
        String playerId = minecraft != null && minecraft.player != null
                ? minecraft.player.getUUID().toString() : "";
        String commanderId = "";
        if (!selectedPersistentSquadId.isBlank()) {
            SquadCard squad = persistentSquadCards.stream()
                    .filter(card -> card.id().equals(selectedPersistentSquadId)).findFirst().orElse(null);
            if (squad != null && !squad.leader().isBlank() && ids.contains(squad.leader()))
                commanderId = squad.leader();
        }
        String focusedUnitId = inspectorFocus.update(ids, playerId, commanderId,
                id -> selectedEntity(id) != null);
        if (ids.isEmpty() && focusedUnitId.isBlank()) return;
        drawHybridSelectionSummary(g);
        int shown = Math.min(ids.size(), unitSlotCount());
        for (int i = 0; i < shown; i++) {
            String id = ids.get(i);
            int[] slot = unitSlotBounds(i);
            int x = slot[0], y = slot[1], w = slot[2], h = slot[3];
            int centerX = x + w / 2;
            net.minecraft.world.entity.Entity entity = selectedEntity(id);
            int hp = 0;
            String unitName = "—";
            String unitKind = "НЕТ СВЯЗИ";
            if (entity instanceof LivingEntity living && living.isAlive()) {
                unitName = living.getDisplayName().getString();
                String registryId = String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()));
                unitKind = entity instanceof TroopEntity ? "ВОИН"
                        : "wf_people:npc".equals(registryId) ? "NPC"
                        : "wf_settle:worker".equals(registryId) ? "РАБОЧИЙ"
                        : entity instanceof Mob ? "ВНЕШНИЙ МОБ" : "ЮНИТ";
                hp = living.getMaxHealth() > 0
                        ? Math.max(0, Math.min(100, Math.round(100 * living.getHealth() / living.getMaxHealth()))) : 0;
                int portraitTop = y + Math.round(h * 0.19F);
                int portraitBottom = y + Math.round(h * 0.76F);
                g.enableScissor(x + Math.round(w * 0.15F), portraitTop,
                        x + w - Math.round(w * 0.15F), portraitBottom);
                try {
                    boolean modelPortrait = drawCanonicalUnitPortrait(g, entity,
                            x + Math.round(w * 0.15F), portraitTop,
                            w - Math.round(w * 0.30F), portraitBottom - portraitTop, partialTick);
                    if (!modelPortrait) {
                        InventoryScreen.renderEntityInInventoryFollowsMouse(g, centerX, portraitBottom,
                                Math.max(12, Math.round(h * 0.46F)),
                                (float) (mx - centerX), (float) (my - (y + h / 2)), living);
                    }
                } catch (RuntimeException ignored) {
                    g.drawCenteredString(font, "●", centerX, portraitTop + 4, 0xFFE6C875);
                } finally {
                    g.disableScissor();
                }
            }
            // The category is readable on the face of every card; detailed
            // profile and live combat values remain available on hover.
            g.drawCenteredString(font, font.plainSubstrByWidth(unitKind, Math.max(1, w - 16)),
                    centerX, y + 8, entity instanceof LivingEntity && entity.isAlive()
                            ? 0xFFFFDFA0 : 0xFFFF8888);
            // The frame overlays the 3D model so its decorative rim is never obscured.
            if (entity instanceof Mob && entity.isAlive()) {
                int bx = x + w - 29, by = y + 5;
                g.fill(bx, by, bx + 25, by + 13, 0xE91C2934);
                g.renderOutline(bx, by, 25, 13, 0xFFD6B36F);
                String profile = CONFIRMED_MOB_PROFILES.getOrDefault(entity.getUUID().toString(), "AI↻");
                String badge = switch (profile) {
                    case "balanced" -> "BAL";
                    case "aggressive" -> "AGG";
                    case "defensive" -> "DEF";
                    case "passive" -> "PAS";
                    default -> profile;
                };
                g.drawCenteredString(font, badge, bx + 12, by + 3, 0xFFFFE0A0);
            }
            // Individual units use square Warcraft-style portrait tiles. The
            // tall Ork ornamental frame is reserved for squad cards below.
            g.fill(x + 2, y + 2, x + w - 2, y + h - 2, 0xC9161B24);
            g.renderOutline(x, y, w, h, 0xFF806A45);
            String name = font.plainSubstrByWidth(unitName, Math.max(1, w - 24));
            g.drawCenteredString(font, name, centerX, y + h - Math.round(h * 0.205F), 0xFFF2E7D0);
            int barX = x + Math.round(w * 0.22F), barRight = x + w - Math.round(w * 0.22F);
            int barY = y + h - Math.round(h * 0.105F);
            g.fill(barX, barY, barRight, barY + 3, 0xFF241B1B);
            if (entity instanceof LivingEntity living && living.isAlive())
                g.fill(barX, barY, barX + Math.max(0, (barRight - barX) * hp / 100), barY + 3,
                        hp > 60 ? 0xFF69B75B : hp > 25 ? 0xFFD6A33F : 0xFFC94743);

            boolean over = mx >= x && mx < x + w && my >= y && my < y + h;
            if (id.equals(inspectorFocus.id())) {
                g.renderOutline(x, y, w, h, 0xFFFFD36B);
                g.renderOutline(x + 1, y + 1, Math.max(1,w - 2), Math.max(1,h - 2), 0x88FFE8A0);
            } else if (over) {
                g.fill(x + 2, y + 2, x + w - 2, y + h - 2, 0x18FFE7A0);
                g.renderOutline(x, y, w, h, 0xFFFFE6A0);
                String details = unitDetailText(entity);
                String combat = unitCombatStats(entity);
                String status = "UUID " + id + (details.isBlank() ? "" : " · " + details)
                        + (combat.isBlank() ? "" : " · " + combat);
                g.renderTooltip(font, Component.literal(unitName + " · " + hp + "% HP · " + status), (int) mx, (int) my);
            }
        }
        if (ids.size() > shown && shown > 0) {
            int[] last = unitSlotBounds(shown - 1);
            int bx = last[0] + last[2] - 17, by = last[1] + 5;
            g.fill(bx - 7, by - 3, bx + 15, by + 10, 0xE9101117);
            g.renderOutline(bx - 7, by - 3, 22, 13, 0xFFFFD36B);
            g.drawCenteredString(font, "+" + (ids.size() - shown), bx + 4, by, 0xFFFFD36B);
        }
        drawFocusedUnitInspector(g, partialTick);
    }

    /** Large individual inspector. It reads the focus UUID, never the command recipient list. */
    private void drawFocusedUnitInspector(GuiGraphics g, float partialTick) {
        String focusedUnitId = inspectorFocus.id();
        if (focusedUnitId.isBlank() || conceptRightPanel != 3
                || buildOpen || recruitOpen || npcCreateOpen) return;
        net.minecraft.world.entity.Entity entity = selectedEntity(focusedUnitId);
        int[] rect = conceptWindowRect(false);
        if (rect[2] < 100 || rect[3] < 120) return;
        int x = rect[0], y = rect[1], w = rect[2], h = rect[3];
        drawConceptWindow(g, "inspector");
        g.drawString(font, "ИНДИВИДУАЛЬНЫЙ ИНСПЕКТОР", x + 30, y + 7, 0xFFE6C875, false);
        if (!(entity instanceof LivingEntity living)) {
            g.drawString(font, "Участник не загружен или недоступен", x + 12, y + 34, 0xFFFFA0A0, false);
            g.drawString(font, "UUID: " + focusedUnitId, x + 12, y + 50, 0xFFBFC7D5, false);
            return;
        }
        int portraitX = x + 18, portraitY = y + 30;
        int portraitW = Math.max(48, w - 36), portraitH = Math.max(72, Math.min(190, h / 3));
        g.enableScissor(portraitX, portraitY, portraitX + portraitW, portraitY + portraitH);
        try {
            boolean canonical = drawCanonicalUnitPortrait(g, entity, portraitX, portraitY,
                    portraitW, portraitH, partialTick);
            if (!canonical) InventoryScreen.renderEntityInInventoryFollowsMouse(g,
                    portraitX + portraitW / 2, portraitY + portraitH - 4,
                    Math.max(24, Math.min(92, portraitH / 2)),
                    (float) (mx - (portraitX + portraitW / 2)),
                    (float) (my - (portraitY + portraitH / 2)), living);
        } catch (RuntimeException ignored) {
            g.drawCenteredString(font, "МОДЕЛЬ НЕДОСТУПНА", portraitX + portraitW / 2,
                    portraitY + portraitH / 2, 0xFFFFA0A0);
        } finally {
            g.disableScissor();
        }
        int rowY = portraitY + portraitH + 8;
        int lineHeight = 12;
        String name = living.getDisplayName().getString();
        g.drawString(font, font.plainSubstrByWidth(name, w - 24), x + 12, rowY, 0xFFFFE5B0, false);
        rowY += lineHeight + 2;
        String kind = entity instanceof TroopEntity ? "Воин"
                : CommandMode.isWorkerEntity(living) ? "Рабочий"
                : "wf_people:npc".equals(String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType())))
                    ? "Персонаж" : entity instanceof Mob ? "Внешний моб" : "Сущность";
        g.drawString(font, kind + " · " + (living.isAlive() ? "Жив" : "Погиб"), x + 12, rowY, 0xFFD7DCE8, false);
        rowY += lineHeight + 2;
        String combat = unitCombatStats(entity);
        for (String part : combat.split(" · ")) {
            if (rowY > y + h - 16) break;
            g.drawString(font, font.plainSubstrByWidth(part, w - 24), x + 12, rowY, 0xFFB8D8A0, false);
            rowY += lineHeight;
        }
        String details = unitDetailText(entity);
        if (!details.isBlank() && rowY <= y + h - 16) {
            rowY += 3;
            g.drawString(font, "ПРОФИЛЬ И СПОСОБНОСТИ", x + 12, rowY, 0xFFE6C875, false);
            rowY += lineHeight;
            for (String part : details.split(" · ")) {
                if (rowY > y + h - 16) break;
                g.drawString(font, font.plainSubstrByWidth(part, w - 24), x + 12, rowY, 0xFFD7DCE8, false);
                rowY += lineHeight;
            }
        }
        if (rowY <= y + h - 16)
            g.drawString(font, "UUID " + focusedUnitId, x + 12, y + h - 14, 0xFF8E98A8, false);
    }

    private int[] layoutEditorBounds(String key) {
        try {
            Class<?> manager=Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value=manager.getMethod("editorBounds",String.class,int.class,int.class)
                    .invoke(null,key,width,height);
            if(value instanceof int[] r && r.length==4 && r[2]>0 && r[3]>0)return r;
        } catch(ReflectiveOperationException | LinkageError ignored) { }
        return new int[]{0,0,0,0};
    }

    private void layoutEditorSet(String key,int x,int y,int w,int h) {
        try {
            Class<?> manager=Class.forName("dev.maqan.platform.client.ThemeManager");
            manager.getMethod("editorSetBounds",String.class,int.class,int.class,int.class,int.class,int.class,int.class)
                    .invoke(null,key,width,height,x,y,w,h);
        } catch(ReflectiveOperationException | LinkageError ignored) { }
    }

    private void layoutEditorSave() {
        try {
            Class<?> manager=Class.forName("dev.maqan.platform.client.ThemeManager");
            Object saved=manager.getMethod("saveUserLayout").invoke(null);
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                    Boolean.TRUE.equals(saved)?"Раскладка сохранена: config/maqan/ui_layout.json":"Не удалось сохранить раскладку"),true);
        } catch(ReflectiveOperationException | LinkageError ignored) { }
    }

    private void layoutEditorUndo() {
        try {
            Class<?> manager=Class.forName("dev.maqan.platform.client.ThemeManager");
            boolean undone=Boolean.TRUE.equals(manager.getMethod("editorUndo").invoke(null));
            if(!undone && minecraft.player!=null)minecraft.player.displayClientMessage(
                    Component.literal("История изменений пуста"),true);
        } catch(ReflectiveOperationException | LinkageError ignored) { }
    }

    private void layoutEditorReset() {
        try {
            Class<?> manager=Class.forName("dev.maqan.platform.client.ThemeManager");
            manager.getMethod("editorReset").invoke(null);
        } catch(ReflectiveOperationException | LinkageError ignored) { }
    }

    private void drawEditorButton(GuiGraphics g,int x,int y,int w,String label,boolean accent) {
        int fill=accent?0xFF59452A:0xFF202A35;
        int edge=accent?0xFFE4BD72:0xFF596B7A;
        g.fill(x,y,x+w,y+18,fill); g.renderOutline(x,y,w,18,edge);
        g.drawCenteredString(font,label,x+w/2,y+5,accent?0xFFFFE6B0:0xFFE3EAF0);
    }

    private boolean layoutEditorClick(double x,double y) {
        if(layoutEditorIconPickerOpen) {
            int px=Math.max(8,width-264),py=34;
            if(x>=px+6&&x<px+250&&y>=py+24&&y<py+132) {
                int row=((int)y-(py+24))/18;
                int index=layoutEditorIconPickerOffset+row;
                if(row>=0&&row<6)editorChoosePngIcon(index);
                return true;
            }
            layoutEditorIconPickerOpen=false;
        }
        if(y>=62&&y<84) {
            if(x>=18&&x<88){layoutEditorUndo();return true;}
            if(x>=94&&x<174){layoutEditorSave();return true;}
            if(x>=180&&x<260){layoutEditorReset();return true;}
            if(x>=266&&x<346){layoutEditorGrid=!layoutEditorGrid;return true;}
            if(x>=354&&x<432){editorCreateDefaultPanel();return true;}
            if(x>=438&&x<528){editorAddDefaultButton();return true;}
        }
        if (hotkeyCaptureOpen) {
            int left = Math.max(18, width / 2 - 190), top = Math.max(136, height / 2 - 170);
            if (x >= left + 8 && x < left + 372 && y >= top + 34 && y < top + 34 + 10 * 22) {
                hotkeyCaptureIndex = Math.min(COMMAND_HOTKEY_IDS.length - 1, hotkeyCaptureScroll + ((int)y - top - 34) / 22);
                hotkeyCaptureArmed = true;
                return true;
            }
            if (x >= left + 12 && x < left + 190 && y >= top + 300 && y < top + 324) {
                COMMAND_HOTKEYS.put(COMMAND_HOTKEY_IDS[hotkeyCaptureIndex], COMMAND_HOTKEY_DEFAULTS[hotkeyCaptureIndex]);
                saveCommandHotkeys(); hotkeyCaptureArmed = false; return true;
            }
            if (x >= left + 198 && x < left + 368 && y >= top + 300 && y < top + 324) {
                hotkeyCaptureOpen = false; hotkeyCaptureArmed = false; return true;
            }
            return true;
        }
        if(y>=96&&y<118) {
            if(x>=18&&x<92){editorDuplicateSelected();return true;}
            if(x>=98&&x<172){editorDeleteSelected();return true;}
            if(x>=178&&x<272){editorCycleSelectedAction();return true;}
            if(x>=278&&x<374){editorExportTheme();return true;}
            if(x>=380&&x<476){editorImportTheme();return true;}
            if(x>=480&&x<528){editorOpenIconPicker();return true;}
            if(x>=536&&x<594){editorAdjustSelectedButtonStyle("hit",1);return true;}
            if(x>=598&&x<656){editorAdjustSelectedButtonPalette("bg",1);return true;}
            if(x>=660&&x<718){editorAdjustSelectedButtonPalette("outline",1);return true;}
            if(x>=722&&x<812){hotkeyCaptureOpen=true;hotkeyCaptureArmed=false;hotkeyCaptureIndex=0;return true;}
        }
        if(layoutEditorIconPickerOpen) {
            int px=Math.max(8,width-264),py=34;
            if(x>=px+6&&x<px+250&&y>=py+24&&y<py+132) {
                int row=((int)y-(py+24))/18;
                int index=layoutEditorIconPickerOffset+row;
                if(row>=0&&row<6)editorChoosePngIcon(index);
                return true;
            }
            layoutEditorIconPickerOpen=false;
        }
        if(y>=62&&y<84&&x>=536&&x<594){editorAdjustSelectedButtonStyle("scale",-1);return true;}
        if(y>=62&&y<84&&x>=598&&x<656){editorAdjustSelectedButtonStyle("scale",1);return true;}
        if(y>=62&&y<84&&x>=660&&x<718){editorAdjustSelectedButtonStyle("opacity",-1);return true;}
        if(y>=62&&y<84&&x>=722&&x<780){editorAdjustSelectedButtonStyle("opacity",1);return true;}
        CustomEditorTarget custom=customEditorTargetAt(x,y);
        if(custom!=null) {
            layoutEditorSelected=custom.panel()?"panel:"+custom.panelId():"button:"+custom.panelId()+":"+custom.buttonIndex();
            layoutEditorStartBounds=custom.panel()
                    ?customPanelRect("customPanelBounds",custom.panelId(),-1)
                    :customPanelRect("customPanelButtonBounds",custom.panelId(),custom.buttonIndex());
            themeCall("editorBeginEdit",new Class<?>[0]);
            layoutEditorStartX=x;layoutEditorStartY=y;
            int[] r=layoutEditorStartBounds;
            int left=(int)x-r[0],right=r[0]+r[2]-(int)x,top=(int)y-r[1],bottom=r[1]+r[3]-(int)y;
            boolean nearLeft=left<=12,nearRight=right<=12,nearTop=top<=12,nearBottom=bottom<=12;
            layoutEditorResizing=(nearLeft||nearRight)&&(nearTop||nearBottom);
            layoutEditorResizeCorner=nearTop?(nearLeft?0:1):(nearLeft?2:3);
            layoutEditorDragging=!layoutEditorResizing;
            return true;
        }
        for(int i=LAYOUT_EDITOR_KEYS.length-1;i>=0;i--) {
            String key=LAYOUT_EDITOR_KEYS[i]; int[] r=layoutEditorBounds(key);
            if(r[2]<=0||x<r[0]||x>=r[0]+r[2]||y<r[1]||y>=r[1]+r[3])continue;
            layoutEditorSelected=key; layoutEditorStartBounds=r.clone();
            try {
                Class<?> manager=Class.forName("dev.maqan.platform.client.ThemeManager");
                manager.getMethod("editorBeginEdit").invoke(null);
            } catch(ReflectiveOperationException | LinkageError ignored) { }
            layoutEditorStartX=x; layoutEditorStartY=y;
            int left=(int)x-r[0], right=r[0]+r[2]-(int)x;
            int top=(int)y-r[1], bottom=r[1]+r[3]-(int)y;
            boolean nearLeft=left<=12, nearRight=right<=12;
            boolean nearTop=top<=12, nearBottom=bottom<=12;
            layoutEditorResizing=(nearLeft||nearRight)&&(nearTop||nearBottom);
            layoutEditorResizeCorner=nearTop?(nearLeft?0:1):(nearLeft?2:3);
            layoutEditorDragging=!layoutEditorResizing;
            return true;
        }
        layoutEditorSelected="";
        return true;
    }

    private void drawLayoutEditor(GuiGraphics g) {
        if(!layoutEditorOpen)return;
        if(layoutEditorGrid) {
            for(int x=0;x<width;x+=16)g.fill(x,0,x+1,height,0x227A9AB8);
            for(int y=0;y<height;y+=16)g.fill(0,y,width,y+1,0x227A9AB8);
        }
        int panelW=Math.min(width-16,Math.max(536,Math.min(850,width-16)));
        g.fill(8,8,8+panelW,128,0xF00B111A);
        g.fill(8,8,8+panelW,10,0xFFE0B86F);
        g.renderOutline(8,8,panelW,120,0xFF8D7751);
        g.drawString(font,"MAQAN  /  РЕДАКТОР РАСКЛАДКИ",18,18,0xFFFFD995);
        g.drawString(font,"F8 — закрыть   ·   перетаскивание — переместить",18,33,0xFFE0E7EF);
        g.drawString(font,"Углы — размер   ·   Ctrl+Z — отмена   ·   Ctrl+S — сохранить",18,46,0xFFB6C3D0);
        g.drawString(font,"Выберите кнопку: A — действие · I — иконка",18,56,0xFFB6C3D0);
        g.drawString(font,"Выбор кнопки: [ / ] — размер · стрелки — сдвиг · O — прозрачность · H — форма клика",18,68,0xFFB6C3D0);
        g.drawString(font,"Состояние: "+EDITOR_BUTTON_STATES[editorButtonStateIndex]+" · V — сменить · B — фон · N — контур",18,80,0xFFE6C068);
        g.drawString(font,"Анимация: T — длительность · E — easing · R — предпросмотр",18,92,0xFFB6C3D0);
        g.drawString(font,"Текст: C — цвет · F — шрифт (Shift — назад)",18,104,0xFFB6C3D0);
        int timelineX=536,timelineY=18,timelineW=Math.max(90,Math.min(220,panelW-548));
        g.fill(timelineX,timelineY,timelineX+timelineW,timelineY+7,0xFF263442);
        g.fill(timelineX,timelineY,timelineX+Math.round(timelineW*(animationPreviewRunning?animationPreviewProgress:0.0F)),timelineY+7,0xFFE6BD72);
        g.renderOutline(timelineX,timelineY,timelineW,7,0xFF718396);
        g.drawString(font,animationPreviewRunning?"PREVIEW":"TIMELINE",timelineX,timelineY+10,0xFFB6C3D0);
        drawEditorButton(g,18,62,70,"ОТМЕНА",false);
        drawEditorButton(g,94,62,80,"СОХРАНИТЬ",true);
        drawEditorButton(g,180,62,80,"СБРОСИТЬ",false);
        drawEditorButton(g,266,62,80,layoutEditorGrid?"СЕТКА ✓":"СЕТКА",false);
        drawEditorButton(g,354,62,78,"+ ПАНЕЛЬ",true);
        drawEditorButton(g,438,62,90,"+ КНОПКА",false);
        drawEditorButton(g,18,96,74,"ДУБЛЬ",false);
        drawEditorButton(g,98,96,74,"УДАЛИТЬ",false);
        drawEditorButton(g,178,96,94,"ДЕЙСТВИЕ",false);
        drawEditorButton(g,278,96,96,"ЭКСПОРТ",true);
        drawEditorButton(g,380,96,96,"ИМПОРТ",false);
        drawEditorButton(g,480,96,48,"PNG",false);
        drawEditorButton(g,536,62,58,"− SIZE",false);
        drawEditorButton(g,598,62,58,"+ SIZE",false);
        drawEditorButton(g,660,62,58,"− ALPHA",false);
        drawEditorButton(g,722,62,58,"+ ALPHA",false);
        drawEditorButton(g,536,96,58,"HITBOX",false);
        drawEditorButton(g,598,96,58,"ФОН",false);
        drawEditorButton(g,660,96,58,"КОНТУР",false);
        drawEditorButton(g,722,96,90,"КЛАВИШИ",true);
        if (hotkeyCaptureOpen) {
            int left = Math.max(18, width / 2 - 190), top = Math.max(136, height / 2 - 170);
            g.fill(left, top, left + 380, top + 334, 0xF00B111A);
            g.fill(left, top, left + 380, top + 3, 0xFFE0B86F);
            g.renderOutline(left, top, 380, 334, 0xFF8D7751);
            g.drawString(font, "НАСТРОЙКА ГОРЯЧИХ КЛАВИШ", left + 12, top + 10, 0xFFFFD995);
            g.drawString(font, "Выберите действие, затем нажмите клавишу или сочетание Ctrl/Shift/Alt", left + 12, top + 22, 0xFFB6C3D0);
            for (int row = 0; row < 10; row++) {
                int i = hotkeyCaptureScroll + row;
                if (i >= COMMAND_HOTKEY_IDS.length) break;
                int y = top + 34 + row * 22;
                boolean selected = i == hotkeyCaptureIndex;
                g.fill(left + 8, y, left + 372, y + 21, selected ? 0xAA70552C : 0x553B5265);
                g.drawString(font, COMMAND_HOTKEY_LABELS[i], left + 16, y + 6, selected ? 0xFFFFD995 : 0xFFE5EAF0);
                String keyName = commandHotkeyName(COMMAND_HOTKEY_IDS[i]);
                g.drawString(font, selected && hotkeyCaptureArmed ? "НАЖМИТЕ…" : keyName, left + 260, y + 6, selected ? 0xFFFFD995 : 0xFFB6C3D0);
            }
            g.drawString(font, (hotkeyCaptureScroll + 1) + "–" + Math.min(COMMAND_HOTKEY_IDS.length, hotkeyCaptureScroll + 10) + " / " + COMMAND_HOTKEY_IDS.length + "  ·  ↑/↓ прокрутка", left + 12, top + 264, 0xFFB6C3D0);
            drawEditorButton(g, left + 12, top + 300, 178, "СБРОСИТЬ ВЫБРАННУЮ", false);
            drawEditorButton(g, left + 198, top + 300, 170, "ЗАКРЫТЬ", true);
        }
        if(layoutEditorIconPickerOpen) {
            int px=Math.max(8,width-264),py=34;
            g.fill(px,py,px+256,py+136,0xF00B111A);
            g.fill(px,py,px+256,py+2,0xFFE0B86F);
            g.renderOutline(px,py,256,136,0xFF8D7751);
            g.drawString(font,"PNG / АКТИВНЫЕ РЕСУРСЫ",px+8,py+8,0xFFFFD995);
            for(int row=0;row<6;row++) {
                int index=layoutEditorIconPickerOffset+row,ry=py+26+row*18;
                if(index>=layoutEditorAvailableIcons.length)break;
                String resource=layoutEditorAvailableIcons[index];
                g.fill(px+6,ry-2,px+250,ry+14,0x553B5265);
                if(actionIcon(resource)!=null)drawActionIcon(g,resource,px+8,ry-1,16,16);
                g.drawString(font,font.plainSubstrByWidth(resource,214),px+29,ry,0xFFE5EAF0);
            }
            g.drawString(font,"Клик по ресурсу — назначить",px+8,py+122,0xFFB6C3D0);
        }
        for(int p=0;p<customPanelCount();p++) {
            Object idValue=themeCall("customPanelId",new Class<?>[]{int.class},p);
            if(!(idValue instanceof String id)||id.isBlank())continue;
            int[] pr=customPanelRect("customPanelBounds",id,-1);
            if(pr[2]>0&&pr[3]>0) {
                int color=layoutEditorSelected.equals("panel:"+id)?0xFFFFD36B:0xFF79C7E8;
                g.renderOutline(pr[0],pr[1],pr[2],pr[3],color);
                g.fill(pr[0]+pr[2]-8,pr[1]+pr[3]-8,pr[0]+pr[2],pr[1]+pr[3],color);
                g.drawString(font,"panel:"+id,pr[0]+4,pr[1]+4,color);
            }
            Object countValue=themeCall("customPanelButtonCount",new Class<?>[]{String.class},id);
            int count=countValue instanceof Integer n? n:0;
            for(int b=0;b<count;b++) {
                int[] br=customPanelRect("customPanelButtonBounds",id,b);
                if(br[2]<=0||br[3]<=0)continue;
                int color=layoutEditorSelected.equals("button:"+id+":"+b)?0xFFFFD36B:0xFF70B8D5;
                g.renderOutline(br[0],br[1],br[2],br[3],color);
                g.fill(br[0]+br[2]-8,br[1]+br[3]-8,br[0]+br[2],br[1]+br[3],color);
            }
        }
        for(String key:LAYOUT_EDITOR_KEYS) {
            int[] r=layoutEditorBounds(key); if(r[2]<=0||r[3]<=0)continue;
            boolean selected=key.equals(layoutEditorSelected);
            int color=selected?0xFFFFD36B:0xAA74C7E8;
            g.fill(r[0],r[1],r[0]+r[2],r[1]+1,color);
            g.fill(r[0],r[1]+r[3]-1,r[0]+r[2],r[1]+r[3],color);
            g.fill(r[0],r[1],r[0]+1,r[1]+r[3],color);
            g.fill(r[0]+r[2]-1,r[1],r[0]+r[2],r[1]+r[3],color);
            g.fill(r[0]+r[2]-7,r[1]+r[3]-7,r[0]+r[2],r[1]+r[3],color);
            g.drawString(font,key,r[0]+3,r[1]+3,color);
        }
    }

    // ---------- ввод ----------
    @Override
    public boolean mouseClicked(double x, double y, int button) {
        mx = x; my = y;
        if (button == 0 && npcCreateOpen && !creatorTroopsTab && !creatorArmyTab
                && x >= panelX() + panelW() - 124 && x < panelX() + panelW() - 12
                && y >= panelY() + 32 && y < panelY() + 220) {
            npcPreviewDragging = true; npcPreviewLastX = x; return true;
        }
        if(layoutEditorOpen) {
            if(button==0)return layoutEditorClick(x,y);
            return true;
        }
        if (workPaletteOpen) {
            if (button == 0) {
                if (insideWorkPalette(x, y)) {
                    int col = Math.max(0, Math.min(2, (int) ((x - workPaletteX() - 8) / 90)));
                    int row = Math.max(0, Math.min(2, (int) ((y - workPaletteY() - 30) / 26)));
                    int mode = row * 3 + col;
                    if (x >= workPaletteX() + 8 && y >= workPaletteY() + 30 && mode < WORK_LABELS.length)
                        chooseWorkMode(mode);
                    else if (y < workPaletteY() + 28) workPaletteOpen = false;
                } else workPaletteOpen = false;
                return true;
            }
            if (button == 1 || button == 2) return true;
        }

        boolean shift = hasShiftDown(), ctrl = hasControlDown();
        if (button == 0 && x >= 10 && x <= 390 && y >= 10 && y <= 47) {
            CommandMode.cycleControlProfile(minecraft);
            return true;
        }
        if (!embeddedInMaqan && clickHeightWidget(x, y)) return true;

        if(!embeddedInMaqan && button==0&&onZoomSlider(x,y)){zoomDragging=true;setZoomFromMouse(x);return true;}
        if (button == 0) {
            if (beginFormationDepthDrag(x, y)) return true;
            if (beginFormationRankDrag(x, y)) return true;
            if (beginFormationEdgeDrag(x, y)) return true;
            if (overThemeButton(x,y)) { cycleInterfaceTheme(); return true; }
            if (overMiniMap(x,y)) { focusMiniMap(x,y); return true; }
            // Command-card hitboxes take priority over the broad selected-unit
            // strip below. The old order let inspectAt() consume these clicks
            // whenever the bottom-right command slots overlapped the unit strip,
            // making the visible RTS buttons appear completely dead.
            if(clickCustomPanel(x,y))return true;
            if (cycleExternalMobProfileAt(x, y)) return true;
            for (Btn b : dockButtons()) if (dockButtonHit(b, x, y)) {
                FactionCardSlot cardSlot = factionCardSlots.get(b.label());
                if (cardSlot != null) pressedCardAction = cardSlot.action();
                pressedDockLabel = b.label();
                pressedDockAt = System.currentTimeMillis();
                b.run().run(); return true;
            }
            if (npcCreateOpen && creatorArmyTab && inNpcCreatePanel(x,y)) { armyCreatorClick(x,y); return true; }
            if (npcCreateOpen && creatorTroopsTab && inRecruitPanel(x,y)) { recruitPanelClick(x,y); return true; }
            if (npcCreateOpen && !creatorTroopsTab && !creatorArmyTab && inNpcCreatePanel(x,y)) { npcCreatorClick(x,y); return true; }
            if (npcAuthoringButtonHit(x,y)) { toggleNpcCreator(); return true; }
            if (inspectAt(x,y)) return true;
            if (!embeddedInMaqan) {
                for (Btn b : chromeButtons()) if (b.hit(x, y)) { b.run().run(); return true; }
                for (Btn b : buttons()) if (b.hit(x, y)) { b.run().run(); return true; }
            }
            if (recruitOpen && inRecruitPanel(x,y)) { recruitPanelClick(x,y); return true; }
            if (buildOpen && inBuildPanel(x, y)) { panelClick(x, y); return true; }
            if (inSelPanel(x, y)) return true;
            // Consume clicks on every remaining UI surface before issuing world orders.
            if (overPanel(x, y)) return true;
            if (picked != null) { place(shift); return true; }
            if (workMode == 0 && shift) {
                BlockPos treeHit=CommandMode.blockAt(minecraft,worldX(x),worldY(y));
                if(treeHit!=null){toggleTreeSeed(treeHit);return true;}
            }
            if (workMode > 0) {
                BlockPos point=CommandMode.blockAt(minecraft,worldX(x),worldY(y));
                if(point==null)return true;
                if(workCornerA==null||workCornerB!=null) {
                    workCornerA=point.immutable(); workCornerB=null;
                    workBoxMinY=workBoxMaxY=point.getY();
                    if(minecraft.player!=null)minecraft.player.displayClientMessage(
                            Component.literal("Первый угол: "+point.getX()+", "+point.getY()+", "+point.getZ()+" · выберите противоположный угол"),true);
                } else {
                    workCornerB=point.immutable();
                    workBoxMinY=Math.min(workCornerA.getY(),workCornerB.getY());
                    workBoxMaxY=Math.max(workCornerA.getY(),workCornerB.getY());
                    if(minecraft.player!=null)minecraft.player.displayClientMessage(
                            Component.literal("Область задана · Enter — назначить · колёсико — изменить высоту"),true);
                }
                return true;
            }
            if (workMode == 0) { workAreaDrag = true; dragging = true; dragX = x; dragY = y; return true; }
            if (formationDrag && !CommandMode.selected().isEmpty()
                    && minecraft != null && minecraft.level != null && minecraft.player != null) {
                CommandMode.CursorDebug pick = CommandMode.cursorDebugAt(minecraft, worldX(x), worldY(y));
                if (pick != null && pick.target() instanceof net.minecraft.world.phys.EntityHitResult hit
                        && CommandMode.selected().contains(hit.getEntity().getUUID().toString())) {
                    double cx = 0.0D, cz = 0.0D; int count = 0;
                    Set<String> selectedIds = new HashSet<>(selectedFormationIds());
                    for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
                        if (entity.isAlive() && selectedIds.contains(entity.getUUID().toString())) {
                            cx += entity.getX(); cz += entity.getZ(); count++;
                        }
                    if (count > 0) {
                        formationMoveDragCandidate = true; formationMoveDragMoved = false;
                        formationMoveMouseX = x; formationMoveMouseY = y;
                        formationMoveDragStart = new Vec3(cx / count, hit.getEntity().getY(), cz / count);
                        formationMoveDragEnd = formationMoveDragStart;
                        return true;
                    }
                }
            }
            dragging = true; dragX = x; dragY = y;
            selectionAppliedOnPress = false;
            // Do the world-space pick immediately. Selection previously depended only
            // on mouseReleased, which is fragile when this screen is hosted in the shell.
            if (minecraft != null && minecraft.level != null && minecraft.player != null) {
                CommandMode.CursorDebug clickPick =
                        CommandMode.cursorDebugAt(minecraft, worldX(x), worldY(y));
                if (clickPick != null && clickPick.target() instanceof net.minecraft.world.phys.BlockHitResult clearanceHit
                        && clearanceHit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK
                        && CommandMode.selectConstructionClearance(clearanceHit.getBlockPos())) {
                    return true;
                }
                setSelectedSquad("");
                boolean selected = CommandMode.selectTarget(minecraft,
                        clickPick == null ? null : clickPick.target(), shift);
                selectionAppliedOnPress = true;
                minecraft.player.displayClientMessage(Component.literal(selected
                        ? "Выбрано подразделений: " + CommandMode.selected().size()
                        : (shift ? "Подразделение под курсором не найдено" : "Выделение снято · наведите курсор на своё подразделение")),
                        true);
            }
            return true;
        }
        if (button == 2) {
            if (overPanel(x, y)) return true;
            midDrag = true;
            return true;
        }
        if (button == 1) {
            if (picked != null) { picked = null; pendingOrderKind = null; return true; }
            // A short RMB click remains the normal RTS order. Only a real hold+drag
            // becomes a Total-War deployment gesture and previews a formation ghost.
            boolean hybridFormationGesture = CommandMode.RIG.view == CameraRig.View.HYBRID && hasShiftDown();
            if ((CommandMode.RIG.view.formationDrag || hybridFormationGesture)
                    && !overPanel(x, y) && !CommandMode.selected().isEmpty()) {
                CommandMode.CursorDebug gesturePick =
                        CommandMode.cursorDebugAt(minecraft, worldX(x), worldY(y));
                boolean hitEntity = gesturePick != null
                        && gesturePick.target() instanceof net.minecraft.world.phys.EntityHitResult;
                Vec3 anchor = hitEntity ? null : formationGroundAt(x, y);
                if (anchor != null) {
                    formationDrag = true;
                    formationDragMoved = false;
                    formationDragMouseX = x;
                    formationDragMouseY = y;
                    formationDragStart = anchor;
                    formationDragEnd = anchor;
                    formationDragRankSpacing = lastDraggedRankSpacing > 0.0D
                            ? lastDraggedRankSpacing : CommandMode.formationSpacing;
                    // A new drag derives its width from its own front segment;
                    // do not leak the previous deployment's manually adjusted width.
                    lastDraggedColumns = 0;
                    return true;
                }
            }
            return handleRightClickOrder(x, y);
        }
        return true;
    }

    /**
     * Formation-only ground resolver. Reuses the RTS cursor ray/occlusion logic,
     * then snaps the returned X/Z to the same loaded-world heightmap used by the
     * server slot resolver. A wall-face intersection can therefore never become
     * a below-ground formation anchor or facing endpoint.
     */
    private Vec3 formationGroundAt(double screenX, double screenY) {
        if (minecraft == null || minecraft.level == null) return null;
        Vec3 point = CommandMode.groundAt(minecraft, worldX(screenX), worldY(screenY));
        if (point == null || !Double.isFinite(point.x) || !Double.isFinite(point.z)) return null;
        int blockX = net.minecraft.util.Mth.floor(point.x);
        int blockZ = net.minecraft.util.Mth.floor(point.z);
        BlockPos column = new BlockPos(blockX, minecraft.level.getMinBuildHeight() + 1, blockZ);
        if (minecraft.level.getChunk(blockX >> 4, blockZ >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null) return null;
        // Use the very same resolved cursor point that RTS hover/highlight uses.
        // Replacing its Y with a second heightmap query made the formation anchor
        // jump to a different block column (often below an overhang or onto a trunk).
        int feetY = net.minecraft.util.Mth.floor(point.y + 1.0e-4D);
        if (feetY <= minecraft.level.getMinBuildHeight()
                || feetY >= minecraft.level.getMaxBuildHeight() - 2) return null;
        BlockPos feet = new BlockPos(blockX, feetY, blockZ);
        BlockPos floor = feet.below();
        net.minecraft.world.level.block.state.BlockState support = minecraft.level.getBlockState(floor);
        if (support.is(net.minecraft.tags.BlockTags.LOGS)
                || support.is(net.minecraft.tags.BlockTags.LEAVES)
                || !support.isFaceSturdy(minecraft.level, floor, net.minecraft.core.Direction.UP)
                || !minecraft.level.getBlockState(feet).getCollisionShape(minecraft.level, feet).isEmpty()
                || !minecraft.level.getBlockState(feet.above()).getCollisionShape(minecraft.level, feet.above()).isEmpty())
            return null;
        return new Vec3(point.x, feetY, point.z);
    }

    /** Execute the ordinary RTS context order after a short RMB click (or an entity click). */
    private boolean handleRightClickOrder(double x, double y) {
        boolean shift = hasShiftDown(), ctrl = hasControlDown();
        if (overPanel(x, y)) return true;
        if(ctrl&&minecraft.player!=null&&!CommandMode.SEL.selected().isEmpty()){
            net.minecraft.core.BlockPos target=CommandMode.blockAt(minecraft,worldX(x),worldY(y));
            if(target!=null){
                String coordinates=target.getX()+","+target.getY()+","+target.getZ();
                if(CommandMode.SEL.isSelected(minecraft.player.getUUID().toString()))
                    CommandMode.send(new OrderPacket(OrderPacket.PLAYER_BODY,List.of(minecraft.player.getUUID().toString()),
                            0,0,0,coordinates,false,OrderPacket.BODY_BUILD));
                List<String> npcs=new ArrayList<>();
                for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
                    if(entity instanceof LivingEntity living&&CommandMode.isOwnedNpcEntity(living)
                            &&CommandMode.selectable(minecraft,living)&&CommandMode.SEL.isSelected(entity.getUUID().toString()))
                        npcs.add(entity.getUUID().toString());
                if(!npcs.isEmpty())CommandMode.send(new OrderPacket(OrderPacket.NPC_TASK,npcs,0,0,0,coordinates,false,2));
                minecraft.player.displayClientMessage(Component.literal("Приказ: построить из имеющихся блоков"),true);
                return true;
            }
        }
        CommandMode.CursorDebug clickPick =
                CommandMode.cursorDebugAt(minecraft, worldX(x), worldY(y));
        net.minecraft.world.phys.HitResult cursorHit =
                clickPick == null ? null : clickPick.target();
        LivingEntity resident = CommandMode.SEL.selected().isEmpty()
                && cursorHit instanceof net.minecraft.world.phys.EntityHitResult residentHit
                && residentHit.getEntity() instanceof LivingEntity living
                && CommandMode.isWorkerEntity(living) ? living : null;
        if (resident != null && minecraft.player != null) {
            minecraft.player.connection.sendCommand("wfresident open " + resident.getUUID());
            return true;
        }
        if (CommandMode.SEL.selected().isEmpty()) {
            if (minecraft.player != null)
                minecraft.player.displayClientMessage(Component.literal("Приказ не отправлен: сначала выделите своё подразделение (ЛКМ или рамкой)"), true);
            return true;
        }
        TroopsMod.LOGGER.debug("RTS right-click input: view={}, local=({}, {}), viewport=({}, {}), selected={}",
                CommandMode.RIG.view, x, y, worldX(x), worldY(y), CommandMode.selected().size());
        // Reuse the resolved cursor hit for target classification and the order.
        LivingEntity cursorEntity = cursorHit instanceof net.minecraft.world.phys.EntityHitResult entityHit
                && entityHit.getEntity() instanceof LivingEntity living ? living : null;
        LivingEntity friendlyTarget = cursorEntity != null
                && CommandMode.selectable(minecraft, cursorEntity) ? cursorEntity : null;
        LivingEntity hostileTarget = cursorEntity != null && friendlyTarget == null
                ? cursorEntity : null;
        if (friendlyTarget != null && !CommandMode.selected().isEmpty()
                && !CommandMode.selected().contains(friendlyTarget.getUUID().toString())
                && friendlyTarget.getHealth() < friendlyTarget.getMaxHealth() * 0.80F) {
            CommandMode.send(new OrderPacket(OrderPacket.HEAL_ASSIGN, CommandMode.selected(),
                    0, 0, 0, friendlyTarget.getUUID().toString(), false, 0));
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Приказ: выделенные лекари — лечить выбранного раненого"), true);
            return true;
        }
        if (friendlyTarget != null && !CommandMode.selected().isEmpty()
                && !CommandMode.selected().contains(friendlyTarget.getUUID().toString())) {
            CommandMode.send(new OrderPacket(OrderPacket.ORDER, CommandMode.selected(),
                    Squads.Kind.FOLLOW.ordinal(), friendlyTarget.getX(), friendlyTarget.getZ(),
                    friendlyTarget.getUUID().toString(), shift, 0));
            CommandMode.recordMoveOrders(CommandMode.selected(), friendlyTarget.position(), shift);
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Приказ: следовать за выбранным союзником"), true);
            return true;
        }
        if (hostileTarget != null && !CommandMode.selected().isEmpty()) {
            CommandMode.send(new OrderPacket(OrderPacket.ORDER, CommandMode.selected(),
                    Squads.Kind.ATTACK.ordinal(), 0, 0, hostileTarget.getUUID().toString(), shift, 0));
            CommandMode.recordMoveOrders(CommandMode.selected(), hostileTarget.position(), shift);
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Приказ: атаковать выбранную цель"), true);
            return true;
        }
        BlockPos exactBlock = cursorHit instanceof net.minecraft.world.phys.BlockHitResult blockHit
                && blockHit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK
                ? blockHit.getBlockPos() : null;
        // A right-click on the persistent construction ghost is a contextual work
        // order, not a MOVE order to the floor behind the ghost. Resolve the full
        // footprint from the authoritative client snapshot and send selected IDs.
        if (minecraft.player != null && !CommandMode.selected().isEmpty()) {
            Vec3 groundPoint = clickPick == null ? null : clickPick.point();
            int targetX = exactBlock != null ? exactBlock.getX()
                    : groundPoint == null ? Integer.MIN_VALUE : Mth.floor(groundPoint.x);
            int targetZ = exactBlock != null ? exactBlock.getZ()
                    : groundPoint == null ? Integer.MIN_VALUE : Mth.floor(groundPoint.z);
            SettlePreviewRenderer.Site site = targetX == Integer.MIN_VALUE ? null
                    : SettlePreviewRenderer.siteAtColumn(targetX, targetZ);
            if (site != null) {
                int targetY = site.y() + Math.max(0, site.sy() / 2);
                CommandMode.send(new OrderPacket(OrderPacket.CONSTRUCTION_SITE,
                        CommandMode.selected(), 0, targetX + 0.5D, targetZ + 0.5D,
                        Integer.toString(site.uid()), shift, targetY));
                pendingOrderKind = null;
                return true;
            }
        }
        List<String> contextWorkers = selectedWorkerIds();
        List<String> contextNpcs = selectedNpcIds();
        int contextMode = shift && exactBlock != null ? 8 : contextualWorkMode(exactBlock);
        if (contextMode >= 0 && (workMode < 0 || workMode == 0) && !ctrl && pendingOrderKind == null) {
            boolean dispatched = false;
            if (!contextWorkers.isEmpty()) {
                sendContextualWork(exactBlock, contextMode);
                dispatched = true;
            }
            // WFNpc bodies use their direct block-work adapter; settlement workers
            // receive the area order above. Both target the same cursor-resolved tree.
            if (contextMode == 0 && !contextNpcs.isEmpty()) {
                String target = exactBlock.getX() + "," + exactBlock.getY() + "," + exactBlock.getZ();
                CommandMode.send(new OrderPacket(OrderPacket.NPC_TASK, contextNpcs,
                        0, 0, 0, target, false, 1));
                if (minecraft.player != null) minecraft.player.displayClientMessage(
                        Component.literal("Приказ NPC: постепенно срубить выбранное дерево"), true);
                dispatched = true;
            }
            if (dispatched) {
                pendingOrderKind = null;
                return true;
            }
        }
        LivingEntity foe = hostileTarget;
        Vec3 g = foe == null && exactBlock == null
                ? (clickPick == null ? null : clickPick.point())
                : (exactBlock != null ? new Vec3(exactBlock.getX() + 0.5D,
                        exactBlock.getY() + 0.5D, exactBlock.getZ() + 0.5D) : null);
        if (foe != null) {
            Squads.Kind selectedOrder = pendingOrderKind == null ? Squads.Kind.ATTACK : pendingOrderKind;
            if (selectedOrder == Squads.Kind.ATTACK_POINT) {
                CommandMode.send(new OrderPacket(OrderPacket.ORDER, CommandMode.selected(), selectedOrder.ordinal(),
                        foe.getX(), foe.getY(), foe.getZ(), "", shift, 0));
                CommandMode.recordMoveOrders(CommandMode.selected(), foe.position(), shift);
            } else {
                CommandMode.send(new OrderPacket(OrderPacket.ORDER, CommandMode.selected(), selectedOrder.ordinal(),
                        0, 0, foe.getUUID().toString(), shift, 0));
                if (selectedOrder == Squads.Kind.STOP) CommandMode.clearCommandRoutes(CommandMode.selected());
                else CommandMode.recordMoveOrders(CommandMode.selected(), foe.position(), shift);
            }
        } else if (g != null) {
            // The single ORDER packet is routed by the server to workers and troops independently.
            Squads.Kind selectedOrder = pendingOrderKind == null
                    ? (ctrl ? Squads.Kind.ATTACK_MOVE : Squads.Kind.MOVE) : pendingOrderKind;
            if (selectedOrder == Squads.Kind.ATTACK) selectedOrder = Squads.Kind.ATTACK_MOVE;
            CommandMode.send(new OrderPacket(OrderPacket.ORDER, CommandMode.selected(), selectedOrder.ordinal(),
                    g.x, g.y, g.z, "", shift, 0, java.util.UUID.randomUUID().toString()));
            if (selectedOrder == Squads.Kind.STOP) CommandMode.clearCommandRoutes(CommandMode.selected());
            else if (selectedOrder == Squads.Kind.MOVE || selectedOrder == Squads.Kind.ATTACK_MOVE
                    || selectedOrder == Squads.Kind.ATTACK_POINT || selectedOrder == Squads.Kind.PATROL)
                CommandMode.recordMoveOrders(CommandMode.selected(), g, shift);
            CommandMode.marker = g;
            CommandMode.markerUntil = System.currentTimeMillis() + 1500;
        } else if (minecraft.player != null) {
            TroopsMod.LOGGER.warn("RTS right-click produced no target: view={}, camera={}, inverseMatrix={}, selected={}",
                    CommandMode.RIG.view, CommandMode.cam, CommandMode.invVp != null,
                    CommandMode.selected().size());
            minecraft.player.displayClientMessage(Component.literal(
                    CommandMode.invVp == null
                            ? "Приказ не отправлен: матрица камеры отсутствует; проверьте лог RTS cursor"
                            : "Приказ не отправлен: луч камеры не пересёк цель"), true);
        }
        pendingOrderKind = null;
        return true;
    }
    private void panelClick(double x, double y) {
        int px = panelX() + 6, cy = panelY() + 40;
        if (picked != null && y >= panelY() + 27 && y < panelY() + 41) {
            if (x >= panelX() + 8 && x < panelX() + 88) { ghostRotation = (ghostRotation + 1) & 3; requestBuilds(); return; }
            if (x >= panelX() + 92 && x < panelX() + 164) { ghostHeight = Math.min(64, ghostHeight + 1); return; }
            if (x >= panelX() + 164 && x < panelX() + 220) { ghostHeight = Math.max(-64, ghostHeight - 1); return; }
            if (canInstantBuild && x >= panelX() + panelW() - 116) { instantBuild = !instantBuild; return; }
        }
        List<String> cats = categories();
        int cx = px;
        int row = 0;
        // чипы разделов: «Все» и найденные
        List<String> chips = new ArrayList<>();
        chips.add("");
        chips.addAll(cats);
        for (String c : chips) {
            String label = c.isEmpty() ? "Все" : catName(c);
            int w = font.width(label) + 8;
            if (cx + w > panelX() + panelW() - 4) { cx = px; row++; }
            int yy = cy + row * 12;
            if (x >= cx && x < cx + w && y >= yy && y < yy + 11) { cat = c; scroll = 0; picked = null; return; }
            cx += w + 3;
        }
        int listY = buildListY();
        List<BuildGhost.Def> vis = visibleDefs();
        int i = (int) ((y - listY) / ROW) + scroll;
        if (y >= listY && i >= 0 && i < vis.size() && (y - listY) / ROW < rowsFit()) {
            picked = vis.get(i);
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                    "Чертёж выбран: "+picked.name()+" · наведите курсор на площадку и нажмите ЛКМ для размещения"),true);
        }
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        mx = x; my = y;
        if (button == 0 && npcPreviewDragging) { npcPreviewDragging = false; return true; }
        if (button == 0 && formationRankDrag) {
            formationRankDrag = false;
            formationRankStartPoint = null;
            if (formationRankDragMoved) {
                OrderPacket rankOrder = formationOrder(selectedFormationIds());
                if (rankOrder != null) CommandMode.send(rankOrder);
            }
            formationRankDragMoved = false;
            return true;
        }
        if (button == 0 && formationDepthDrag) {
            formationDepthDrag = false;
            formationDepthStartPoint = null;
            if (formationDepthDragMoved) {
                OrderPacket depthOrder = formationOrder(selectedFormationIds());
                if (depthOrder != null) CommandMode.send(depthOrder);
            }
            formationDepthDragMoved = false;
            return true;
        }
        if (button == 0 && formationEdgeDrag) {
            boolean moved = formationEdgeDragMoved;
            formationEdgeDrag = false;
            formationEdgeDragMoved = false;
            Vec3 movedPoint = formationGroundAt(x, y);
            if (movedPoint == null) movedPoint = formationEdgeDragPoint;
            if (moved && movedPoint != null && lastDraggedFrontLeft != null && lastDraggedFrontRight != null) {
                int count = Math.max(1, selectedFormationSize());
                Formations.FrontEdit current = Formations.frontEdit(lastDraggedFrontLeft.x, lastDraggedFrontLeft.z,
                        lastDraggedFrontRight.x, lastDraggedFrontRight.z, count,
                        Math.max(0.5D, lastDraggedSpacing), lastDraggedFrontYaw);
                Formations.FrontEdit resized = Formations.resizeFront(current, movedPoint.x, movedPoint.z,
                        formationEdgeMoveLeft, count, Math.max(0.5D, lastDraggedSpacing));
                if (formationEdgeMoveLeft) lastDraggedFrontLeft = new Vec3(resized.leftX(), movedPoint.y, resized.leftZ());
                else lastDraggedFrontRight = new Vec3(resized.rightX(), movedPoint.y, resized.rightZ());
                double centerY = (lastDraggedFrontLeft.y + lastDraggedFrontRight.y) * 0.5D;
                lastDraggedFrontYaw = resized.yaw();
                lastDraggedColumns = resized.columns();
                CommandMode.send(new OrderPacket(OrderPacket.FORMATION, selectedFormationIds(), 0,
                        resized.centerX(), resized.centerZ(),
                        resized.yaw() + "|" + lastDraggedSpacing + "|" + resized.columns() + "|"
                                + lastDraggedDepthScale + "|" + lastDraggedRankSpacing + "|"
                                + Math.hypot(lastDraggedFrontRight.x - lastDraggedFrontLeft.x,
                                        lastDraggedFrontRight.z - lastDraggedFrontLeft.z), true,
                        lastDraggedType >= 0 ? lastDraggedType : CommandMode.formation));
                if (minecraft.player != null) minecraft.player.displayClientMessage(
                        Component.literal("Фронт перестроен · противоположный край зафиксирован"), true);
            }
            formationEdgeDragPoint = null;
            return true;
        }
        if (button == 0 && formationMoveDragCandidate) {
            boolean moved = formationMoveDragMoved;
            formationMoveDragCandidate = false;
            formationMoveDragMoved = false;
            if (moved && formationMoveDragStart != null && formationMoveDragEnd != null) {
                double translateX = formationMoveDragEnd.x - formationMoveDragStart.x;
                double translateZ = formationMoveDragEnd.z - formationMoveDragStart.z;
                if (lastDraggedFrontLeft != null && lastDraggedFrontRight != null) {
                    lastDraggedFrontLeft = lastDraggedFrontLeft.add(translateX, 0.0D, translateZ);
                    lastDraggedFrontRight = lastDraggedFrontRight.add(translateX, 0.0D, translateZ);
                }
                int count = selectedFormationSize();
                int columns = lastDraggedColumns > 0 ? lastDraggedColumns
                        : Math.max(1, Math.min(count, (int)Math.ceil(Math.sqrt(count * 1.4D))));
                double yaw = Math.hypot(formationMoveDragEnd.x - formationMoveDragStart.x,
                        formationMoveDragEnd.z - formationMoveDragStart.z) < 0.75D
                        ? CommandMode.RIG.yaw
                        : Formations.yawTo(formationMoveDragStart.x, formationMoveDragStart.z,
                                formationMoveDragEnd.x, formationMoveDragEnd.z) - 90.0D;
                int type = lastDraggedType >= 0 ? lastDraggedType : CommandMode.formation;
                double spacing = lastDraggedSpacing > 0 ? lastDraggedSpacing : CommandMode.formationSpacing;
                double depthScale = lastDraggedDepthScale;
                double rankSpacing = lastDraggedRankSpacing > 0.0D ? lastDraggedRankSpacing : spacing;
                rememberFormationYaw(selectedFormationIds(), yaw);
                CommandMode.send(new OrderPacket(OrderPacket.FORMATION, selectedFormationIds(), 0,
                        formationMoveDragEnd.x, formationMoveDragEnd.z,
                        yaw + "|" + spacing + "|" + columns + "|" + depthScale + "|" + rankSpacing, true, type));
                if (minecraft.player != null) minecraft.player.displayClientMessage(
                        Component.literal("Перемещение строем · сохранена растянутая формация"), true);
            }
            formationMoveDragStart = null; formationMoveDragEnd = null;
            return true;
        }
        if(button==0)pressedCustomButtonKey="";
        if(layoutEditorOpen) {
            if(button==0){
                boolean changed=layoutEditorDragging||layoutEditorResizing;
                layoutEditorDragging=false;layoutEditorResizing=false;layoutEditorStartBounds=null;
                if(changed)layoutEditorSave();
            }
            return true;
        }
        if (button == 1 && formationDrag) {
            formationDrag = false;
            boolean deployFormation = formationDragMoved;
            formationDragMoved = false;
            Vec3 end = formationGroundAt(x, y);
            if (end == null) end = formationDragEnd == null ? formationDragStart : formationDragEnd;
            if (deployFormation && formationDragStart != null && end != null) {
                formationDragEnd = end;
                int formationSize = selectedFormationSize();
                Formations.Drag drag = Formations.drag(formationDragStart.x, formationDragStart.z,
                        end.x, end.z, Math.max(1, formationSize), CommandMode.formationSpacing,
                        CommandMode.RIG.yaw);
                lastDraggedColumns = drag.columns();
                lastDraggedType = CommandMode.formation;
                lastDraggedSpacing = CommandMode.formationSpacing;
                lastDraggedDepthScale = formationDragDepthScale;
                lastDraggedRankSpacing = formationDragRankSpacing;
                lastDraggedFrontLeft = formationDragStart;
                lastDraggedFrontRight = end;
                lastDraggedFrontYaw = drag.yaw();
                lastDraggedFrontIds = List.copyOf(selectedFormationIds());
                int columns = lastDraggedColumns > 0 ? lastDraggedColumns : drag.columns();
                rememberFormationYaw(selectedFormationIds(), drag.yaw());
                CommandMode.send(new OrderPacket(OrderPacket.FORMATION, selectedFormationIds(),
                        0, drag.centerX(), drag.centerZ(),
                        drag.yaw() + "|" + CommandMode.formationSpacing + "|" + columns + "|" + formationDragDepthScale + "|" + formationDragRankSpacing + "|" + Math.hypot(end.x - formationDragStart.x, end.z - formationDragStart.z),
                        true, CommandMode.formation));
                minecraft.player.displayClientMessage(Component.literal(
                        "Построение задано · направление " + Math.round(drag.yaw()) + "°"), true);
            }
            formationDragStart = null;
            formationDragEnd = null;
            if (!deployFormation) return handleRightClickOrder(x, y);
            return true;
        }
        if (button == 2) midDrag = false;
        if (button == 0) { zoomDragging = false; pressedCardAction = ""; }
        if (button == 0 && dragging) {
            dragging = false;
            if (workAreaDrag) {
                workAreaDrag = false;
                boolean areaSelection = UnitSelection.isBox(dragX, dragY, x, y);
                if (!areaSelection) {
                    BlockPos block = CommandMode.blockAt(minecraft, worldX(x), worldY(y));
                    if (block != null) {
                        if (workMode == 0) {
                            // Reuse the exact camera-hit/tree-bounds path used by contextual RMB.
                            if (treeBounds(block) != null) {
                                sendContextualWork(block, 0);
                                return true;
                            }
                        }
                        Vec3 exact = new Vec3(block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5);
                        sendWorkArea(exact, exact, 0);
                        return true;
                    }
                }
                Vec3 a = CommandMode.groundAt(minecraft, worldX(dragX), worldY(dragY));
                Vec3 b = CommandMode.groundAt(minecraft, worldX(x), worldY(y));
                if (a != null && b != null) {
                    if(workMode==0&&areaSelection) {
                        selectedTreeSeeds.clear();
                        selectedTreeBounds.clear();
                        for(BlockPos seed:collectTreesInSelection(a,b)) {
                            TreeBounds tree=treeBounds(seed);
                            if(tree!=null){selectedTreeSeeds.put(seed.asLong(),seed);selectedTreeBounds.put(seed.asLong(),tree);}
                        }
                        if(minecraft.player!=null)minecraft.player.displayClientMessage(
                                Component.literal("В рамке найдено деревьев: "+selectedTreeSeeds.size()+" · Enter — назначить · Shift+клик — добавить/убрать"),true);
                    } else if(workMode==0) {
                        BlockPos hit=CommandMode.blockAt(minecraft,worldX(x),worldY(y));
                        if(hit!=null)toggleTreeSeed(hit);
                    }
                }
                return true;
            }
            boolean shift = hasShiftDown();
            double wx1 = worldX(dragX), wy1 = worldY(dragY);
            double wx2 = worldX(x), wy2 = worldY(y);
            if (UnitSelection.isBox(wx1, wy1, wx2, wy2)) {
                // Marquee selection composes temporary RTS units with persistent squads.
                leavePersistentSquadCommandScope();
                List<UnitSelection.Screen> all = CommandMode.screenList(minecraft);
                if (CommandMode.wholeSquadSelection()
                        || CommandMode.RIG.view == CameraRig.View.HYBRID) {
                    if (!shift) {
                        CommandMode.clearTypedCommandSelection();
                    }
                    // Total War and Hybrid resolve each intersected body server-side.
                    // In Hybrid, squad members expand to one persistent squad object while
                    // standalone bodies remain individual command recipients.
                    // Server responses use arg=2 (idempotent union), so a squad with
                    // several visible members is never accidentally toggled off.
                    Set<String> requested = new LinkedHashSet<>();
                    double minX = Math.min(wx1, wx2), maxX = Math.max(wx1, wx2);
                    double minY = Math.min(wy1, wy2), maxY = Math.max(wy1, wy2);
                    for (UnitSelection.Screen unit : all) {
                        if (!unit.visible() || unit.id() == null || !requested.add(unit.id())) continue;
                        double nx = Math.max(minX, Math.min(maxX, unit.x()));
                        double ny = Math.max(minY, Math.min(maxY, unit.y()));
                        double dx = unit.x() - nx, dy = unit.y() - ny;
                        if (dx * dx + dy * dy > Math.max(0.0D, unit.radius()) * Math.max(0.0D, unit.radius())) {
                            requested.remove(unit.id());
                            continue;
                        }
                        if (requested.size() <= 200) CommandMode.send(new OrderPacket(
                                OrderPacket.SQUAD_SELECT, List.of(), 0, 0, 0,
                                "unit:" + unit.id(), false, 2));
                    }
                } else {
                    CommandMode.SEL.box(all, wx1, wy1, wx2, wy2, shift);
                }
            } else if (!selectionAppliedOnPress) {
                // Fallback for synthetic/hosted input paths that deliver release without press.
                CommandMode.selectAt(minecraft, wx2, wy2, shift);
            }
            selectionAppliedOnPress = false;
        }
        return true;
    }

    private void focusMiniMap(double x, double y) {
        double mapScale = Math.min((miniMapW()-16)/128.0,(miniMapH()-24)/88.0);
        if (settlement == null) {
            if (minecraft.player == null) return;
            double centerX = CommandMode.RIG.fx;
            double centerZ = CommandMode.RIG.fz;
            double targetX = centerX + (x - (miniMapX()+miniMapW()*0.5)) / Math.max(0.01, mapScale);
            double targetZ = centerZ + (y - (miniMapY()+miniMapH()*0.5)) / Math.max(0.01, mapScale);
            CommandMode.RIG.focusOn(targetX, targetZ);
            return;
        }
        MiniMapBounds bounds = settlementMiniMapBounds();
        mapScale=Math.min((miniMapW()-16)/136.0,(miniMapH()-24)/94.0);
        double lx = bounds.centerX + ((x - (miniMapX()+8) - 60) / mapScale) / bounds.scale;
        double lz = bounds.centerZ + ((y - (miniMapY()+18) - 38) / mapScale) / bounds.scale;
        CommandMode.RIG.focusOn(colX + lx, colZ + lz);
    }

    private record MiniMapBounds(double centerX, double centerZ, double scale) {}
    private MiniMapBounds settlementMiniMapBounds() {
        double minX=-24,maxX=24,minZ=-24,maxZ=24;
        if (settlement != null) {
            for (Building building : settlement.buildings) {
                minX=Math.min(minX,building.x-building.def.sizeX/2.0-8); maxX=Math.max(maxX,building.x+building.def.sizeX/2.0+8);
                minZ=Math.min(minZ,building.z-building.def.sizeZ/2.0-8); maxZ=Math.max(maxZ,building.z+building.def.sizeZ/2.0+8);
            }
            for (var worker : settlement.workers) {
                minX=Math.min(minX,worker.x-8); maxX=Math.max(maxX,worker.x+8);
                minZ=Math.min(minZ,worker.z-8); maxZ=Math.max(maxZ,worker.z+8);
            }
        }
        double spanX=Math.max(32,maxX-minX),spanZ=Math.max(32,maxZ-minZ);
        return new MiniMapBounds((minX+maxX)*0.5,(minZ+maxZ)*0.5,Math.min(120/spanX,76/spanZ));
    }

    private static String minimapBuildingItem(String category) {
        if (category == null) return "minecraft:compass";
        return switch (category.toLowerCase(Locale.ROOT)) {
            case "housing" -> "minecraft:oak_door";
            case "food" -> "minecraft:wheat";
            case "industry" -> "minecraft:furnace";
            case "storage" -> "minecraft:chest";
            case "military" -> "minecraft:iron_sword";
            case "trade" -> "minecraft:emerald";
            case "civic" -> "minecraft:bell";
            default -> "minecraft:compass";
        };
    }

    private int[] terrainMiniMapColors;
    private long terrainMiniMapSampleTick = Long.MIN_VALUE;

    private void drawMiniMapFrame(GuiGraphics g) {
        // Ork-theme.png already supplies the map well and its metal rim.
        // Never paint the unrelated legacy minimap plate over that artwork.
        if (usesOrkConsoleDock()) return;
        try {
            Class<?> themes=Class.forName("dev.maqan.platform.client.ThemeManager");
            themes.getMethod("renderMinimapFrame",GuiGraphics.class,int.class,int.class)
                    .invoke(null,g,width,height);
        } catch(ReflectiveOperationException | LinkageError ignored) { }
    }

    private void drawMiniMap(GuiGraphics g) {
        boolean orkDock = usesOrkConsoleDock();
        int[] bounds = miniMapBounds();
        if (bounds[2] <= 40 || bounds[3] <= 40) return;
        // Ork bounds already describe the exact recessed viewport from the
        // console artwork. A second inset shrinks the live map away from its
        // carved edge and makes the minimap look undersized.
        int inset = orkDock ? 0 : miniMapInset();
        int x = bounds[0] + inset, y = bounds[1] + inset;
        int w = Math.max(1, bounds[2] - inset * 2), h = Math.max(1, bounds[3] - inset * 2);
        if (!orkDock) {
            g.fill(x-3,y-3,x+w+3,y+h+3,0xD810151D);
            g.fill(x,y,x+w,y+h,0xFF101820);
            g.renderOutline(x,y,w,h,0xFF668091);
            g.drawString(font,settlement==null?"МИНИКАРТА":"ПОСЕЛЕНИЕ",x+6,y+4,0xFF8FDDF0,false);
        }
        int pad = orkDock ? 2 : 8;
        int header = orkDock ? 2 : 18;
        int contentLeft = x + pad, contentTop = y + header;
        int contentRight = x + w - pad, contentBottom = y + h - pad;
        if (contentRight <= contentLeft || contentBottom <= contentTop) return;
        g.enableScissor(contentLeft, contentTop, contentRight, contentBottom);
        if(settlement==null){
            if(minecraft.level!=null){
                int cols=32, rows=20;
                int mapX=contentLeft, mapY=contentTop;
                int mapW=contentRight-contentLeft, mapH=contentBottom-contentTop;
                long sampleTick=minecraft.level.getGameTime();
                if(terrainMiniMapColors==null || sampleTick-terrainMiniMapSampleTick>=20){
                    int[] sampled=new int[cols*rows];
                    double centerX=CommandMode.RIG.fx, centerZ=CommandMode.RIG.fz;
                    for(int row=0;row<rows;row++) for(int col=0;col<cols;col++){
                        int bx=(int)Math.floor(centerX+(col-cols/2)*4.0D);
                        int bz=(int)Math.floor(centerZ+(row-rows/2)*4.0D);
                        BlockPos probe=new BlockPos(bx,minecraft.level.getMinBuildHeight(),bz);
                        if(!isChunkLoaded(minecraft.level, probe)){
                            sampled[row*cols+col]=0xFF202A32;
                            continue;
                        }
                        int surfaceY=minecraft.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.WORLD_SURFACE,bx,bz);
                        BlockState surface=minecraft.level.getBlockState(new BlockPos(bx,surfaceY-1,bz));
                        sampled[row*cols+col]=!surface.getFluidState().isEmpty()?0xFF315F82
                                :surface.is(BlockTags.LEAVES)?0xFF315B3C
                                :surface.is(BlockTags.BASE_STONE_OVERWORLD)?0xFF77766D:0xFF587A45;
                    }
                    terrainMiniMapColors=sampled;
                    terrainMiniMapSampleTick=sampleTick;
                }
                for(int row=0;row<rows;row++) for(int col=0;col<cols;col++){
                    int color=terrainMiniMapColors[row*cols+col];
                    int left=mapX+(col*mapW)/cols, top=mapY+(row*mapH)/rows;
                    int right=mapX+((col+1)*mapW)/cols, bottom=mapY+((row+1)*mapH)/rows;
                    g.fill(left,top,right,bottom,color);
                }
                int cx=mapX+mapW/2, cz=mapY+mapH/2;
                g.fill(cx-3,cz-1,cx+4,cz+2,0xFF66D9FF);
                g.fill(cx-1,cz-3,cx+2,cz+4,0xFF66D9FF);
            } else g.drawCenteredString(font,"МИР НЕ ЗАГРУЖЕН",x+w/2,y+h/2,0xFF788A98);
            // Prefer the shared political atlas when available. It follows the player
            // only inside this minimap; the strategic map camera remains independent.
            try {
                Class<?> politicalMiniMap=Class.forName("dev.worldforge.mod.client.MiniMap");
                politicalMiniMap.getMethod("renderInto",GuiGraphics.class,int.class,int.class,int.class,int.class)
                        .invoke(null,g,contentLeft,contentTop,contentRight-contentLeft,contentBottom-contentTop);
            } catch(ReflectiveOperationException | LinkageError ignored) { }
            g.disableScissor();
            if (!orkDock) {
                g.renderOutline(x,y,w,h,0xFF668091);
                drawMiniMapFrame(g);
            }
            if (overMiniMap(mx, my)) {
                if (!orkDock) g.renderOutline(x - 2, y - 2, w + 4, h + 4, 0xFFFFD36B);
                g.renderTooltip(font, Component.literal("Клик — переместить камеру"), (int) mx, (int) my);
            }
            return;
        }
        MiniMapBounds settlementBounds=settlementMiniMapBounds();
        int mapW=contentRight-contentLeft, mapH=contentBottom-contentTop;
        double mapScale=Math.min(mapW/136.0,mapH/94.0);
        int centerMapX=contentLeft+mapW/2, centerMapY=contentTop+mapH/2;
        for(Building building:settlement.buildings) {
            int bx=centerMapX+(int)Math.round((building.x-settlementBounds.centerX)*settlementBounds.scale*mapScale);
            int bz=centerMapY+(int)Math.round((building.z-settlementBounds.centerZ)*settlementBounds.scale*mapScale);
            int bw=Math.max(2,(int)Math.round(building.def.sizeX*settlementBounds.scale*mapScale));
            int bh=Math.max(2,(int)Math.round(building.def.sizeZ*settlementBounds.scale*mapScale));
            g.fill(bx-bw/2-1,bz-bh/2-1,bx+bw/2+2,bz+bh/2+2,0xC8081018);
            String itemId = minimapBuildingItem(building.def.category);
            ResourceLocation item = ResourceLocation.tryParse(itemId);
            ItemStack stack = item == null ? ItemStack.EMPTY
                    : new ItemStack(ForgeRegistries.ITEMS.getValue(item));
            if (!stack.isEmpty()) {
                int iconSize = Math.max(6, Math.min(12, Math.max(bw, bh)));
                g.pose().pushPose();
                g.pose().translate(bx - iconSize / 2.0F, bz - iconSize / 2.0F, 0.0F);
                float itemScale = iconSize / 16.0F;
                g.pose().scale(itemScale, itemScale, 1.0F);
                g.renderItem(stack, 0, 0);
                g.pose().popPose();
            } else {
                g.fill(bx-bw/2,bz-bh/2,bx+bw/2+1,bz+bh/2+1,
                        building.state==Building.State.DONE?0xFFB9A36A:0xFF687987);
            }
            if (building.state != Building.State.DONE)
                g.renderOutline(bx-bw/2-1,bz-bh/2-1,Math.max(3,bw+2),Math.max(3,bh+2),0xFF79C9F2);
        }
        for(var worker:settlement.workers) {
            int wx=centerMapX+(int)Math.round((worker.x-settlementBounds.centerX)*settlementBounds.scale*mapScale);
            int wz=centerMapY+(int)Math.round((worker.z-settlementBounds.centerZ)*settlementBounds.scale*mapScale);
            g.fill(wx-1,wz-1,wx+2,wz+2,0xFF65D69A);
        }
        int cx=centerMapX+(int)Math.round((CommandMode.RIG.fx-colX-settlementBounds.centerX)*settlementBounds.scale*mapScale);
        int cz=centerMapY+(int)Math.round((CommandMode.RIG.fz-colZ-settlementBounds.centerZ)*settlementBounds.scale*mapScale);
        g.fill(cx-3,cz-1,cx+4,cz+2,0xFF66D9FF);
        g.fill(cx-1,cz-3,cx+2,cz+4,0xFF66D9FF);
        g.disableScissor();
        if (!orkDock) {
            g.renderOutline(x,y,w,h,0xFF668091);
            drawMiniMapFrame(g);
        }
        if (overMiniMap(mx, my)) {
            if (!orkDock) g.renderOutline(x - 2, y - 2, w + 4, h + 4, 0xFFFFD36B);
            g.renderTooltip(font, Component.literal("Клик — центрировать камеру"), (int) mx, (int) my);
        }
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        mx = x; my = y;
        if (npcPreviewDragging && button == 0) {
            npcPreviewYaw += (float) (x - npcPreviewLastX) * 1.2F;
            npcPreviewLastX = x;
            return true;
        }
        if(layoutEditorOpen && button==0 && (layoutEditorDragging||layoutEditorResizing)
                && layoutEditorStartBounds!=null
                && !(layoutEditorSelected.startsWith("panel:")||layoutEditorSelected.startsWith("button:"))) {
            int sx=(int)Math.round(x-layoutEditorStartX), sy=(int)Math.round(y-layoutEditorStartY);
            int[] r=layoutEditorStartBounds;
            if(layoutEditorResizing) {
                int nx=r[0], ny=r[1], nw=r[2], nh=r[3];
                if(layoutEditorResizeCorner==0){nx=r[0]+sx;ny=r[1]+sy;nw=r[2]-sx;nh=r[3]-sy;}
                else if(layoutEditorResizeCorner==1){ny=r[1]+sy;nw=r[2]+sx;nh=r[3]-sy;}
                else if(layoutEditorResizeCorner==2){nx=r[0]+sx;nw=r[2]-sx;nh=r[3]+sy;}
                else {nw=r[2]+sx;nh=r[3]+sy;}
                if(layoutEditorGrid){nx=Math.round(nx/16.0F)*16;ny=Math.round(ny/16.0F)*16;
                    nw=Math.max(24,Math.round(nw/16.0F)*16);nh=Math.max(24,Math.round(nh/16.0F)*16);}
                if(nw>=24&&nh>=24)layoutEditorSet(layoutEditorSelected,nx,ny,nw,nh);
            } else {
                int nx=r[0]+sx, ny=r[1]+sy;
                if(layoutEditorGrid){nx=Math.round(nx/16.0F)*16;ny=Math.round(ny/16.0F)*16;}
                layoutEditorSet(layoutEditorSelected,nx,ny,r[2],r[3]);
            }
            return true;
        }
        if(layoutEditorOpen && button==0 && (layoutEditorDragging||layoutEditorResizing)
                && layoutEditorStartBounds!=null && (layoutEditorSelected.startsWith("panel:")||layoutEditorSelected.startsWith("button:"))) {
            int sx=(int)Math.round(x-layoutEditorStartX),sy=(int)Math.round(y-layoutEditorStartY);
            int[] r=layoutEditorStartBounds;int nx=r[0],ny=r[1],nw=r[2],nh=r[3];
            if(layoutEditorResizing) {
                if(layoutEditorResizeCorner==0){nx+=sx;ny+=sy;nw-=sx;nh-=sy;}
                else if(layoutEditorResizeCorner==1){ny+=sy;nw+=sx;nh-=sy;}
                else if(layoutEditorResizeCorner==2){nx+=sx;nw-=sx;nh+=sy;}
                else {nw+=sx;nh+=sy;}
            } else {nx+=sx;ny+=sy;}
            if(layoutEditorGrid){nx=Math.round(nx/16.0F)*16;ny=Math.round(ny/16.0F)*16;
                nw=Math.max(24,Math.round(nw/16.0F)*16);nh=Math.max(24,Math.round(nh/16.0F)*16);}
            if(nw>=24&&nh>=24) {
                if(layoutEditorSelected.startsWith("panel:"))editorSetCustomPanelBounds(layoutEditorSelected.substring(6),new int[]{nx,ny,nw,nh});
                else {
                    String[] parts=layoutEditorSelected.split(":");
                    if(parts.length==3)try{editorSetCustomButtonBounds(parts[1],Integer.parseInt(parts[2]),new int[]{nx,ny,nw,nh});}
                    catch(NumberFormatException ignored){}
                }
            }
            return true;
        }
        if(layoutEditorOpen)return true;
        if (button == 0 && formationRankDrag) {
            formationRankDragMoved |= Math.hypot(x - formationRankMouseX, y - formationRankMouseY) >= 4.0D;
            if (formationRankDragMoved) updateFormationRankFromPointer(x, y);
            return true;
        }
        if (button == 0 && formationDepthDrag) {
            formationDepthDragMoved |= Math.hypot(x - formationDepthMouseX, y - formationDepthMouseY) >= 4.0D;
            if (formationDepthDragMoved) updateFormationDepthFromPointer(x, y);
            return true;
        }
        if (button == 0 && formationEdgeDrag) {
            formationEdgeDragMoved |= Math.hypot(x - formationEdgeMouseX, y - formationEdgeMouseY) >= 6.0D;
            Vec3 point = formationGroundAt(x, y);
            if (point != null) formationEdgeDragPoint = point;
            return true;
        }
        if (button == 0 && formationMoveDragCandidate) {
            formationMoveDragMoved |= Math.hypot(x - formationMoveMouseX, y - formationMoveMouseY) >= 6.0D;
            if (formationMoveDragMoved) {
                formationMoveDragEnd = formationGroundAt(x, y);
                if (formationMoveDragEnd == null) formationMoveDragEnd = formationMoveDragStart;
            }
            return true;
        }
        if (button == 1 && formationDrag) {
            formationDragMoved |= Math.hypot(x - formationDragMouseX, y - formationDragMouseY) >= 6.0D;
            formationDragEnd = formationGroundAt(x, y);
            if (formationDragEnd == null) formationDragEnd = formationDragStart;
            return true;
        }
        if (button == 2 && !midDrag) return false;
        if (button == 2 && midDrag) {
            if (hasShiftDown()) {
                // Shift + middle drag pans the tactical map in screen space;
                // plain middle drag remains the free-look orbit gesture.
                CommandMode.RIG.pan(-dy * 0.01, -dx * 0.01, 1.0 / 60.0, false);
                CommandMode.RIG.clamp(minecraft.player.getX(), minecraft.player.getZ());
            } else {
                double orbitSensitivity = CommandMode.RIG.view == CameraRig.View.HYBRID ? 0.52D
                        : CommandMode.RIG.view == CameraRig.View.FREE ? 0.40D : 0.30D;
                double tiltSensitivity = CommandMode.RIG.view == CameraRig.View.HYBRID ? 0.38D
                        : CommandMode.RIG.view == CameraRig.View.FREE ? 0.28D : 0.22D;
                CommandMode.RIG.rotate(dx * orbitSensitivity, dy * tiltSensitivity);
            }
        }
        if (button == 0 && zoomDragging) setZoomFromMouse(x);
        return true;
    }

    @Override
    public void mouseMoved(double x, double y) { mx = x; my = y; }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if (formationDrag) {
            int count = Math.max(1, selectedFormationSize());
            if (hasShiftDown()) {
                Formations.Drag current = Formations.drag(formationDragStart.x, formationDragStart.z,
                        formationDragEnd == null ? formationDragStart.x : formationDragEnd.x,
                        formationDragEnd == null ? formationDragStart.z : formationDragEnd.z,
                        count, CommandMode.formationSpacing, CommandMode.RIG.yaw);
                int base = lastDraggedColumns > 0 ? lastDraggedColumns : current.columns();
                lastDraggedColumns = net.minecraft.util.Mth.clamp(base + (delta > 0 ? 1 : -1), 1, count);
            } else if (hasAltDown()) {
                formationDragRankSpacing = net.minecraft.util.Mth.clamp(
                        formationDragRankSpacing + (delta > 0 ? -0.10D : 0.10D), 0.5D, 8.0D);
                formationDragRankSpacing = Math.round(formationDragRankSpacing * 100.0D) / 100.0D;
            } else if (hasControlDown()) {
                formationDragDepthScale = net.minecraft.util.Mth.clamp(
                        formationDragDepthScale + (delta > 0 ? -0.10D : 0.10D), 0.5D, 3.0D);
                formationDragDepthScale = Math.round(formationDragDepthScale * 100.0D) / 100.0D;
            } else {
                CommandMode.adjustFormationSpacing(delta > 0 ? -0.10D : 0.10D);
            }
            formationDragEnd = formationGroundAt(mx, my);
            if (formationDragEnd == null) formationDragEnd = formationDragStart;
            return true;
        }
        if (!overPanel(x, y) && mouseOverFormationDepthHandle(x, y)) {
            adjustSelectedDepthScale(delta > 0 ? -0.10D : 0.10D);
            return true;
        }
        if (formationCommandPage && !overPanel(x, y) && !selectedFormationIds().isEmpty()) {
            double step = delta > 0 ? -0.10D : 0.10D;
            if (hasShiftDown()) adjustSelectedFormationColumns(delta > 0 ? 1 : -1);
            else if (hasControlDown()) adjustSelectedDepthScale(step);
            else if (hasAltDown()) adjustSelectedRankSpacing(step);
            else adjustSelectedFormationSpacing(step);
            return true;
        }
        if(layoutEditorOpen&&layoutEditorIconPickerOpen) {
            int px=Math.max(8,width-264),py=34;
            if(x>=px&&x<px+256&&y>=py&&y<py+136) {
                int max=Math.max(0,layoutEditorAvailableIcons.length-6);
                layoutEditorIconPickerOffset=Math.max(0,Math.min(max,layoutEditorIconPickerOffset+(delta<0?3:-3)));
                return true;
            }
        }
        if(layoutEditorOpen)return true;
        if (npcCreateOpen && !creatorTroopsTab && !creatorArmyTab
                && x >= panelX() + panelW() - 124 && x < panelX() + panelW() - 12
                && y >= panelY() + 32 && y < panelY() + 220) {
            npcPreviewZoom = Math.max(0.45F, Math.min(3.0F, npcPreviewZoom + (delta > 0 ? 0.12F : -0.12F)));
            return true;
        }
        if(npcCreateOpen&&inNpcCreatePanel(x,y))return true;
        if(recruitOpen&&inRecruitPanel(x,y)){
            int visibleRows=Math.max(1,(recruitPanelH()-39-34)/23);
            recruitScroll=Math.max(0,Math.min(Math.max(0,recruitOptions.size()-visibleRows),
                    recruitScroll+(delta<0?1:-1)));
            return true;
        }
        if (picked != null && !overPanel(x, y) && !overHeightWidget(x, y)) {
            ghostHeight = Math.max(-64, Math.min(64, ghostHeight + (delta > 0 ? 1 : -1)));
            return true;
        }
        if (buildOpen && inBuildPanel(x, y)) {
            int max = Math.max(0, visibleDefs().size() - rowsFit());
            scroll = Math.max(0, Math.min(max, scroll + (delta < 0 ? 1 : -1)));
        } else if (overHeightWidget(x, y)) {
            return true;
        } else if(workMode>0&&workCornerA!=null&&workCornerB!=null) {
            int step=delta>0?1:-1;
            if(hasShiftDown())workBoxMinY+=step; else workBoxMaxY+=step;
            if(workBoxMinY>workBoxMaxY){int swap=workBoxMinY;workBoxMinY=workBoxMaxY;workBoxMaxY=swap;}
            workBoxMinY=Math.max(minecraft.level.getMinBuildHeight(),workBoxMinY);
            workBoxMaxY=Math.min(minecraft.level.getMaxBuildHeight()-1,workBoxMaxY);
            return true;
        } else if (overPanel(x, y)) {
            return true; // UI surfaces consume the wheel; do not zoom the world behind them.
        } else if (hasControlDown()
                || GLFW.glfwGetMouseButton(Minecraft.getInstance().getWindow().getWindow(),
                        GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS) {
            CommandMode.RIG.adjustHeight(Math.signum(delta) * CameraRig.HEIGHT_STEP);
        } else {
            CommandMode.zoomAtCursor(minecraft, worldX(x), worldY(y), delta);
        }
        return true;
    }

    private static void loadCommandHotkeys() {
        if (commandHotkeysLoaded) return;
        commandHotkeysLoaded = true;
        for (int i = 0; i < COMMAND_HOTKEY_IDS.length; i++) COMMAND_HOTKEYS.put(COMMAND_HOTKEY_IDS[i], COMMAND_HOTKEY_DEFAULTS[i]);
        try {
            java.nio.file.Path file = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("maqan").resolve("command_hotkeys.properties");
            if (java.nio.file.Files.isRegularFile(file)) {
                java.util.Properties p = new java.util.Properties();
                try (java.io.InputStream in = java.nio.file.Files.newInputStream(file)) { p.load(in); }
                for (String id : COMMAND_HOTKEY_IDS) {
                    String raw = p.getProperty(id);
                    if (raw == null) continue;
                    int stored = Integer.parseInt(raw);
                    int key = stored & 0xFFFF;
                    int modifierMask = (stored >>> 16) & 0x7;
                    if (key > GLFW.GLFW_KEY_UNKNOWN && key <= GLFW.GLFW_KEY_LAST && modifierMask <= 7) COMMAND_HOTKEYS.put(id, stored);
                }
            }
        } catch (Exception ignored) { }
    }

    private static void saveCommandHotkeys() {
        try {
            java.nio.file.Path file = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("maqan").resolve("command_hotkeys.properties");
            java.nio.file.Files.createDirectories(file.getParent());
            java.util.Properties p = new java.util.Properties();
            COMMAND_HOTKEYS.forEach((id, key) -> p.setProperty(id, Integer.toString(key)));
            try (java.io.OutputStream out = java.nio.file.Files.newOutputStream(file)) { p.store(out, "MAQAN command hotkeys"); }
        } catch (Exception ignored) { }
    }

    private static int commandModifierMask() {
        long window = Minecraft.getInstance().getWindow().getWindow();
        int mask = 0;
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_SHIFT) == GLFW.GLFW_PRESS || GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_SHIFT) == GLFW.GLFW_PRESS) mask |= 1;
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_CONTROL) == GLFW.GLFW_PRESS || GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_CONTROL) == GLFW.GLFW_PRESS) mask |= 2;
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_LEFT_ALT) == GLFW.GLFW_PRESS || GLFW.glfwGetKey(window, GLFW.GLFW_KEY_RIGHT_ALT) == GLFW.GLFW_PRESS) mask |= 4;
        return mask;
    }
    private static int packCommandHotkey(int key, int modifierMask) { return (modifierMask << 16) | (key & 0xFFFF); }
    private static boolean commandHotkey(String id, int key) {
        loadCommandHotkeys();
        int binding = COMMAND_HOTKEYS.getOrDefault(id, GLFW.GLFW_KEY_UNKNOWN);
        return (binding & 0xFFFF) == key && ((binding >>> 16) & 0x7) == commandModifierMask();
    }
    private static String commandHotkeyName(String id) {
        loadCommandHotkeys();
        int binding = COMMAND_HOTKEYS.getOrDefault(id, GLFW.GLFW_KEY_UNKNOWN);
        int key = binding & 0xFFFF, mask = (binding >>> 16) & 0x7;
        String name = key == GLFW.GLFW_KEY_UNKNOWN ? "—" : GLFW.glfwGetKeyName(key, 0);
        String keyName = name == null || name.isBlank() ? (key == GLFW.GLFW_KEY_UNKNOWN ? "—" : "KEY " + key) : name.toUpperCase(java.util.Locale.ROOT);
        String prefix = ((mask & 2) != 0 ? "CTRL+" : "") + ((mask & 1) != 0 ? "SHIFT+" : "") + ((mask & 4) != 0 ? "ALT+" : "");
        return prefix + keyName;
    }
    private void hotkeyCaptureMessage() {
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal("Настройка клавиш: " + COMMAND_HOTKEY_LABELS[hotkeyCaptureIndex] + " · ←/→ выбор · нажмите сочетание Ctrl/Shift/Alt · Backspace — стандартная · Esc — выход"), true);
    }
    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        loadCommandHotkeys();
        if (hotkeyCaptureOpen) {
            if (key == GLFW.GLFW_KEY_ESCAPE) { hotkeyCaptureOpen = false; hotkeyCaptureArmed = false; return true; }
            if (key == GLFW.GLFW_KEY_UP || key == GLFW.GLFW_KEY_DOWN) {
                hotkeyCaptureIndex = Math.max(0, Math.min(COMMAND_HOTKEY_IDS.length - 1, hotkeyCaptureIndex + (key == GLFW.GLFW_KEY_DOWN ? 1 : -1)));
                hotkeyCaptureScroll = Math.max(0, Math.min(COMMAND_HOTKEY_IDS.length - 10, hotkeyCaptureIndex - 5));
                hotkeyCaptureArmed = false; return true;
            }
            if (key == GLFW.GLFW_KEY_LEFT || key == GLFW.GLFW_KEY_RIGHT) { hotkeyCaptureIndex = Math.floorMod(hotkeyCaptureIndex + (key == GLFW.GLFW_KEY_RIGHT ? 1 : -1), COMMAND_HOTKEY_IDS.length); hotkeyCaptureScroll = Math.max(0, Math.min(COMMAND_HOTKEY_IDS.length - 10, hotkeyCaptureIndex - 5)); hotkeyCaptureArmed = false; return true; }
            if (key == GLFW.GLFW_KEY_BACKSPACE) { COMMAND_HOTKEYS.put(COMMAND_HOTKEY_IDS[hotkeyCaptureIndex], COMMAND_HOTKEY_DEFAULTS[hotkeyCaptureIndex]); saveCommandHotkeys(); hotkeyCaptureArmed = false; return true; }
            if (hotkeyCaptureArmed && key > GLFW.GLFW_KEY_UNKNOWN && key <= GLFW.GLFW_KEY_LAST && key != GLFW.GLFW_KEY_LEFT_SHIFT && key != GLFW.GLFW_KEY_RIGHT_SHIFT && key != GLFW.GLFW_KEY_LEFT_CONTROL && key != GLFW.GLFW_KEY_RIGHT_CONTROL && key != GLFW.GLFW_KEY_LEFT_ALT && key != GLFW.GLFW_KEY_RIGHT_ALT) {
                int modifierMask = ((mods & GLFW.GLFW_MOD_SHIFT) != 0 ? 1 : 0)
                        | ((mods & GLFW.GLFW_MOD_CONTROL) != 0 ? 2 : 0)
                        | ((mods & GLFW.GLFW_MOD_ALT) != 0 ? 4 : 0);
                int packed = packCommandHotkey(key, modifierMask);
                boolean conflict = false;
                for (int i = 0; i < COMMAND_HOTKEY_IDS.length; i++) {
                    int existing = COMMAND_HOTKEYS.getOrDefault(COMMAND_HOTKEY_IDS[i], COMMAND_HOTKEY_DEFAULTS[i]);
                    if (i != hotkeyCaptureIndex && (existing & 0xFFFF) == key && ((existing >>> 16) & 0x7) == modifierMask) { conflict = true; break; }
                }
                if (conflict) { if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal("Это сочетание уже назначено другой команде"), true); return true; }
                COMMAND_HOTKEYS.put(COMMAND_HOTKEY_IDS[hotkeyCaptureIndex], packed); saveCommandHotkeys(); hotkeyCaptureArmed = false; return true;
            }
            return true;
        }
        if (picked != null && key == GLFW.GLFW_KEY_R) { ghostRotation = (ghostRotation + 1) & 3; requestBuilds(); return true; }
        if (picked != null && key == GLFW.GLFW_KEY_Z) { ghostHeight = Math.max(-64, ghostHeight - 1); return true; }
        if (picked != null && key == GLFW.GLFW_KEY_X) { ghostHeight = Math.min(64, ghostHeight + 1); return true; }
        if (picked != null && key == GLFW.GLFW_KEY_O) {
            ghostAlpha = ghostAlpha >= 208 ? 32 : ghostAlpha + 32;
            return true;
        }
        if (picked != null && key == GLFW.GLFW_KEY_C) {
            ghostPalette = (ghostPalette + 1) % 4;
            int[][] palettes = {{0x55E69A,0xFF5555},{0x65C8FF,0xFFB34D},
                    {0xA8E66B,0xFF6BCB},{0xE6D36B,0xE66B6B}};
            ghostValidRgb = palettes[ghostPalette][0];
            ghostInvalidRgb = palettes[ghostPalette][1];
            return true;
        }
        if(embeddedInMaqan && key==GLFW.GLFW_KEY_F8) {
            layoutEditorOpen=!layoutEditorOpen;
            layoutEditorDragging=false;layoutEditorResizing=false;layoutEditorSelected="";
            return true;
        }
        if(layoutEditorOpen) {
            if(key==GLFW.GLFW_KEY_ESCAPE||key==GLFW.GLFW_KEY_F8){layoutEditorOpen=false;return true;}
            if(key==GLFW.GLFW_KEY_G){layoutEditorGrid=!layoutEditorGrid;return true;}
            if(hasControlDown()&&key==GLFW.GLFW_KEY_S){layoutEditorSave();return true;}
            if(hasControlDown()&&key==GLFW.GLFW_KEY_Z){layoutEditorUndo();return true;}
            if(hasControlDown()&&key==GLFW.GLFW_KEY_R){layoutEditorReset();return true;}
            if(hasControlDown()&&key==GLFW.GLFW_KEY_D){editorDuplicateSelected();return true;}
            if(key==GLFW.GLFW_KEY_DELETE||key==GLFW.GLFW_KEY_BACKSPACE){editorDeleteSelected();return true;}
            if(key==GLFW.GLFW_KEY_A){editorCycleSelectedAction();return true;}
            if(key==GLFW.GLFW_KEY_I){editorCycleSelectedIcon();return true;}
            if(key==GLFW.GLFW_KEY_P){if(layoutEditorIconPickerOpen)layoutEditorIconPickerOpen=false;else editorOpenIconPicker();return true;}
            if(key==GLFW.GLFW_KEY_V){editorCycleButtonState();return true;}
            if(key==GLFW.GLFW_KEY_R){editorPreviewSelectedButtonAnimation();return true;}
            if(key==GLFW.GLFW_KEY_T){editorAdjustSelectedButtonAnimation("duration",hasShiftDown()?-1:1);return true;}
            if(key==GLFW.GLFW_KEY_E){editorAdjustSelectedButtonAnimation("easing",1);return true;}
            if(key==GLFW.GLFW_KEY_LEFT_BRACKET){editorAdjustSelectedStateStyle("scale",-1);return true;}
            if(key==GLFW.GLFW_KEY_RIGHT_BRACKET){editorAdjustSelectedStateStyle("scale",1);return true;}
            if(key==GLFW.GLFW_KEY_O){editorAdjustSelectedStateStyle("opacity",hasShiftDown()?1:-1);return true;}
            if(key==GLFW.GLFW_KEY_H){editorAdjustSelectedButtonStyle("hit",1);return true;}
            if(key==GLFW.GLFW_KEY_B){editorAdjustSelectedStateStyle("bg",1);return true;}
            if(key==GLFW.GLFW_KEY_N){editorAdjustSelectedStateStyle("outline",1);return true;}
            if(key==GLFW.GLFW_KEY_C){editorAdjustSelectedButtonStyle("textColor",hasShiftDown()?-1:1);return true;}
            if(key==GLFW.GLFW_KEY_F){editorCycleSelectedFont(hasShiftDown()?-1:1);return true;}
            if(key==GLFW.GLFW_KEY_LEFT){editorAdjustSelectedStateStyle("x",-1);return true;}
            if(key==GLFW.GLFW_KEY_RIGHT){editorAdjustSelectedStateStyle("x",1);return true;}
            if(key==GLFW.GLFW_KEY_UP){editorAdjustSelectedStateStyle("y",-1);return true;}
            if(key==GLFW.GLFW_KEY_DOWN){editorAdjustSelectedStateStyle("y",1);return true;}
            if(hasControlDown()&&key==GLFW.GLFW_KEY_E){editorExportTheme();return true;}
            if(hasControlDown()&&key==GLFW.GLFW_KEY_I){editorImportTheme();return true;}
            return true;
        }
        if (npcCreateOpen) {
            if(key==GLFW.GLFW_KEY_ESCAPE){npcCreateOpen=false;return true;}
            if(key==GLFW.GLFW_KEY_ENTER||key==GLFW.GLFW_KEY_KP_ENTER){
                if(creatorArmyTab)submitStrategicArmy();
                else if(creatorTroopsTab)recruitPanelClick(panelX()+panelW()/2,panelY()+panelH()-8);
                else submitNpcCreation();
                return true;
            }
            if(key==GLFW.GLFW_KEY_TAB){
                String[] fields={"name","profession","gender","culture","traits","age","origin"};
                int at=java.util.Arrays.asList(fields).indexOf(npcCreateField);
                npcCreateField=fields[(at+1)%fields.length];
                npcFieldReplacePending=true;
                return true;
            }
            if(key==GLFW.GLFW_KEY_BACKSPACE){
                if (npcFieldReplacePending) {
                    switch (npcCreateField) {
                        case "name" -> npcNameDraft = "";
                        case "profession" -> npcProfessionDraft = "";
                        case "gender" -> npcGenderDraft = "";
                        case "culture" -> npcCultureDraft = "";
                        case "traits" -> npcTraitsDraft = "";
                        case "age" -> npcAgeDraft = "";
                        case "origin" -> npcOriginDraft = "";
                        default -> { }
                    }
                    npcFieldReplacePending = false;
                    return true;
                }
                if(npcCreateField.equals("armyName")){
                    if(!armyNameDraft.isEmpty()){armyNameDraft=armyNameDraft.substring(0,armyNameDraft.length()-1);armyRequestId=java.util.UUID.randomUUID().toString().replace("-","");}
                    return true;
                }
                switch(npcCreateField){
                    case "name" -> {if(!npcNameDraft.isEmpty())npcNameDraft=npcNameDraft.substring(0,npcNameDraft.length()-1);}
                    case "profession" -> {if(!npcProfessionDraft.isEmpty())npcProfessionDraft=npcProfessionDraft.substring(0,npcProfessionDraft.length()-1);}
                    case "gender" -> {if(!npcGenderDraft.isEmpty())npcGenderDraft=npcGenderDraft.substring(0,npcGenderDraft.length()-1);}
                    case "culture" -> {if(!npcCultureDraft.isEmpty())npcCultureDraft=npcCultureDraft.substring(0,npcCultureDraft.length()-1);}
                    case "traits" -> {if(!npcTraitsDraft.isEmpty())npcTraitsDraft=npcTraitsDraft.substring(0,npcTraitsDraft.length()-1);}
                    case "age" -> {if(!npcAgeDraft.isEmpty())npcAgeDraft=npcAgeDraft.substring(0,npcAgeDraft.length()-1);}
                    case "origin" -> {if(!npcOriginDraft.isEmpty())npcOriginDraft=npcOriginDraft.substring(0,npcOriginDraft.length()-1);}
                    default -> { }
                }
            }
            return true;
        }
        if (!heightEditing) {
            int group = key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9
                    ? key - GLFW.GLFW_KEY_1 : key == GLFW.GLFW_KEY_0 ? 9 : -1;
            if (group >= 0) {
                handleControlGroup(group);
                return true;
            }
        }
        if (heightEditing) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { applyHeightInput(); return true; }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                if (!heightInput.isEmpty()) heightInput = heightInput.substring(0, heightInput.length() - 1);
                return true;
            }
            if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) {
                if (heightInput.length() < 3) heightInput += (char) ('0' + key - GLFW.GLFW_KEY_0);
                return true;
            }
            if (key == GLFW.GLFW_KEY_ESCAPE) { heightEditing = false; return true; }
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (pendingOrderKind != null || picked != null || workMode >= 0 || buildOpen || recruitOpen) {
                cancelPendingModes();
            } else {
                CommandMode.exit(minecraft);
            }
            return true;
        }
        if (CommandMode.TOGGLE.matches(key, scan)) { CommandMode.exit(minecraft); return true; }
        boolean ctrl = hasControlDown();
        if (commandHotkey("cycle_profile", key)) { CommandMode.cycleControlProfile(minecraft); return true; }
        if (key == GLFW.GLFW_KEY_X && minecraft.player!=null
                &&!CommandMode.SEL.selected().isEmpty()) {
            net.minecraft.core.BlockPos target=CommandMode.blockAt(minecraft,worldX(mx),worldY(my));
            if(target!=null){
                String coordinates=target.getX()+","+target.getY()+","+target.getZ();
                boolean workOrderIssued = false;
                if(CommandMode.SEL.isSelected(minecraft.player.getUUID().toString())) {
                    CommandMode.send(new OrderPacket(OrderPacket.PLAYER_BODY,List.of(minecraft.player.getUUID().toString()),
                            0,0,0,coordinates,false,OrderPacket.BODY_CHOP));
                    workOrderIssued = true;
                }
                List<String> npcs=new ArrayList<>();
                for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
                    if(entity instanceof LivingEntity living&&CommandMode.isOwnedNpcEntity(living)
                            &&CommandMode.selectable(minecraft,living)&&CommandMode.SEL.isSelected(entity.getUUID().toString()))
                        npcs.add(entity.getUUID().toString());
                if(!npcs.isEmpty()) {
                    CommandMode.send(new OrderPacket(OrderPacket.NPC_TASK,npcs,0,0,0,coordinates,false,1));
                    workOrderIssued = true;
                }
                if(workOrderIssued) {
                    minecraft.player.displayClientMessage(Component.literal("Приказ: рубить/добывать выбранным телам"),true);
                    return true;
                }
            }
        }
        if (key == GLFW.GLFW_KEY_B) { toggleBuild(); return true; }
        if (key == GLFW.GLFW_KEY_N) { toggleRecruit(); return true; }
        if (key == GLFW.GLFW_KEY_H) {
            settlementOpen = !settlementOpen;
            if (settlement == null && minecraft.player != null) minecraft.player.connection.sendCommand("wfsettle view hud");
            return true;
        }
        if (key == GLFW.GLFW_KEY_Y) { toggleWorkPalette(); return true; }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) {
            if(workMode==0&&!selectedTreeSeeds.isEmpty()){sendTreeSelection();return true;}
            if(workMode>0&&workCornerA!=null&&workCornerB!=null){sendBlockWorkBox();return true;}
        }
        if (key == GLFW.GLFW_KEY_BACKSPACE && workMode>0) {
            if(workCornerB!=null)workCornerB=null; else workCornerA=null;
            return true;
        }
        if (key == GLFW.GLFW_KEY_V) {
            showUnitOverlays = !showUnitOverlays;
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                    "Маркеры и траектории: " + (showUnitOverlays ? "включены" : "выключены")), true);
            return true;
        }
        if (key == GLFW.GLFW_KEY_O) {
            workOverlay = (workOverlay + 1) % 3;
            if (!CommandMode.SEL.selected().isEmpty()) {
                CommandMode.send(new OrderPacket(OrderPacket.WORK_AREA, selectedWorkerIds(), 0,
                        0, 0, workOverlay + ":0", false, -1));
            }
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                    "Видимость рабочих зон: " + (workOverlay == 0 ? "выключена" : workOverlay == 1 ? "слабая" : "яркая")), true);
            return true;
        }
        if (commandHotkey("camera_player", key) && minecraft.player != null) { CommandMode.RIG.focusOn(minecraft.player.getX(), minecraft.player.getZ()); return true; }
        if (commandHotkey("focus_selection", key)) { focusSelection(); return true; }
        if (ctrl && key == GLFW.GLFW_KEY_A) {
            selectForce(hasShiftDown());
            return true;
        }
        // Create a permanent mixed squad directly from the current selection.
        // Shift+Ctrl+G uses the same validated split path as the command card.
        if (ctrl && key == GLFW.GLFW_KEY_G) {
            createOrMergeSquad();
            return true;
        }
        int group = -1;
        for (int i = 0; i < 9; i++) {
            int binding = COMMAND_HOTKEYS.getOrDefault("group_" + (i + 1), COMMAND_HOTKEY_DEFAULTS[15 + i]);
            int requiredModifiers = ((binding >>> 16) & 0x7) | (ctrl ? 2 : 0);
            if ((binding & 0xFFFF) == key && requiredModifiers == commandModifierMask()) { group = i + 1; break; }
        }
        if (group > 0) {
            int n = group;
            if (ctrl) {
                CommandMode.SEL.saveGroup(n);
                minecraft.player.displayClientMessage(Component.literal("Группа " + n + ": " + CommandMode.SEL.selected().size()), true);
            } else {
                Set<String> alive = new HashSet<>();
                for (net.minecraft.world.entity.Entity en : minecraft.level.entitiesForRendering()) if (en.isAlive()) alive.add(en.getUUID().toString());
                if (CommandMode.SEL.recallGroup(n, alive)) focusSelection();
            }
            return true;
        }
        if (CommandMode.SEL.selected().isEmpty()) return true;
        // Q/E rotate the selected formation without changing its center or
        // canonical member slots. Right-drag remains available for free facing.
        if (commandHotkey("formation_left", key)) { rotateSelectedFormation(-15.0D); return true; }
        if (commandHotkey("formation_right", key)) { rotateSelectedFormation(15.0D); return true; }
        List<String> sel = CommandMode.selected();
        if (commandHotkey("attack_move", key)) {
            Vec3 destination = CommandMode.groundAt(minecraft, worldX(mx), worldY(my));
            if (destination == null) {
                minecraft.player.displayClientMessage(Component.literal("Атака с продвижением: наведите курсор на землю"), true);
            } else {
                CommandMode.send(new OrderPacket(OrderPacket.ORDER, sel, Squads.Kind.ATTACK_MOVE.ordinal(),
                        destination.x, destination.y, destination.z, "", hasShiftDown(), 0,
                        java.util.UUID.randomUUID().toString()));
                minecraft.player.displayClientMessage(Component.literal("Атака с продвижением · точка назначена"), true);
            }
            return true;
        }
        if (commandHotkey("retreat", key)) {
            retreatSelected(sel);
            return true;
        }
        if (commandHotkey("hold", key) || key == GLFW.GLFW_KEY_J) {
            CommandMode.send(new OrderPacket(OrderPacket.ORDER, sel, Squads.Kind.HOLD.ordinal(),
                    0, 0, "", false, 0));
            CommandMode.clearCommandRoutes(sel);
            minecraft.player.displayClientMessage(Component.literal("Удерживать позицию"), true);
            return true;
        }
        // Formation, stance, squad grouping and appointment are military-squad
        // operations. Never send a mixed NPC/worker/player selection to the troop-only
        // server adapter: that produced "no player-owned squads" for visible selections.
        List<String> troopSelection = selectedTroopIds();
        List<String> commandableFormationSelection = selectedFormationIds().stream()
                .filter(id -> !minecraft.player.getUUID().toString().equals(id)).toList();
        if (commandHotkey("stop", key)) {
            CommandMode.send(new OrderPacket(OrderPacket.ORDER, sel, Squads.Kind.STOP.ordinal(), 0, 0, "", false, 0));
            CommandMode.clearCommandRoutes(sel);
            return true;
        }
        if (commandHotkey("stance", key)) {
            List<String> recipients = !selectedPersistentSquadId.isBlank() ? commandableFormationSelection : troopSelection;
            if (recipients.isEmpty()) {
                minecraft.player.displayClientMessage(Component.literal("Стойка доступна для военных подразделений и выбранных постоянных отрядов"), true);
                return true;
            }
            CommandMode.stance = (CommandMode.stance + 1) % Squads.Stance.values().length;
            CommandMode.send(new OrderPacket(OrderPacket.STANCE, recipients, 0, 0, 0, "", false, CommandMode.stance));
            return true;
        }
        if (commandHotkey("patrol", key) && !overPanel(mx, my)) {
            Vec3 patrol = CommandMode.groundAt(minecraft, worldX(mx), worldY(my));
            if (patrol != null) {
                CommandMode.send(new OrderPacket(OrderPacket.ORDER, sel, Squads.Kind.PATROL.ordinal(), patrol.x, patrol.z, "", hasShiftDown(), 0));
                CommandMode.recordMoveOrders(sel, patrol, hasShiftDown());
                CommandMode.marker = patrol;
                CommandMode.markerUntil = System.currentTimeMillis() + 1500;
            }
            return true;
        }
        if (commandHotkey("formation", key)) {
            if (commandableFormationSelection.isEmpty()) {
                minecraft.player.displayClientMessage(Component.literal("Выберите подразделения для построения"), true);
                return true;
            }
            CommandMode.formation = (CommandMode.formation + 1) % Formations.Type.values().length;
            OrderPacket formation = formationOrder(commandableFormationSelection);
            if (formation != null) CommandMode.send(formation);
            return true;
        }
        if (commandHotkey("create_squad", key)) { createOrMergeSquad(); return true; }
        if (commandHotkey("appoint_leader", key)) { appointSelectedLeader(ctrl); return true; }
        if (commandHotkey("release", key)) { CommandMode.send(new OrderPacket(OrderPacket.RELEASE, sel, 0, 0, 0, "", false, 0)); return true; }
        return true;
    }

    @Override public boolean keyReleased(int key, int scan, int mods) { return true; }
    @Override public boolean charTyped(char c, int mods) {
        if(npcCreateOpen&&!java.lang.Character.isISOControl(c)){
            if(creatorArmyTab&&npcCreateField.equals("armyName")){
                if(armyNameDraft.length()<48&&(java.lang.Character.isLetterOrDigit(c)||c=='_'||c=='-')){
                    armyNameDraft+=c;
                    armyRequestId=java.util.UUID.randomUUID().toString().replace("-","");
                }
                return true;
            }
            boolean idChar=(c>='a'&&c<='z'||c>='A'&&c<='Z'||c>='0'&&c<='9'||c=='_'||c=='-'||c=='.');
            if (npcFieldReplacePending) {
                switch (npcCreateField) {
                    case "name" -> npcNameDraft = "";
                    case "profession" -> npcProfessionDraft = "";
                    case "gender" -> npcGenderDraft = "";
                    case "culture" -> npcCultureDraft = "";
                    case "traits" -> npcTraitsDraft = "";
                    case "age" -> npcAgeDraft = "";
                    case "origin" -> npcOriginDraft = "";
                    default -> { }
                }
                npcFieldReplacePending = false;
            }
            switch(npcCreateField){
                case "name" -> {if(npcNameDraft.length()<64&&(java.lang.Character.isLetterOrDigit(c)||java.lang.Character.isWhitespace(c)||c=='_'||c=='-'||c=='\''))npcNameDraft+=c;}
                case "profession" -> {if(npcProfessionDraft.length()<48&&idChar)npcProfessionDraft+=java.lang.Character.toLowerCase(c);}
                case "gender" -> {if(npcGenderDraft.length()<1&&(c=='m'||c=='f'||c=='x'||c=='M'||c=='F'||c=='X'))npcGenderDraft+=java.lang.Character.toLowerCase(c);}
                case "culture" -> {if(npcCultureDraft.length()<48&&idChar)npcCultureDraft+=java.lang.Character.toLowerCase(c);}
                case "traits" -> {if(npcTraitsDraft.length()<256&&(idChar||c==','))npcTraitsDraft+=java.lang.Character.toLowerCase(c);}
                case "age" -> {if(npcAgeDraft.length()<3&&c>='0'&&c<='9')npcAgeDraft+=c;}
                case "origin" -> {if(npcOriginDraft.length()<48&&idChar)npcOriginDraft+=java.lang.Character.toLowerCase(c);}
                default -> { }
            }
            return true;
        }
        return true;
    }

    /** Ctrl+A selects every controllable body; Ctrl+Shift+A selects the selected army or settlement population. */
    private void selectForce(boolean currentGroupOnly) {
        if (minecraft.level == null) return;
        net.minecraft.world.entity.Entity anchor = null;
        if (currentGroupOnly) {
            for (String selected : CommandMode.selected()) {
                if (minecraft.player != null && minecraft.player.getUUID().toString().equals(selected)) {
                    anchor = minecraft.player;
                    break;
                }
                for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
                    if (entity.getUUID().toString().equals(selected)) { anchor = entity; break; }
                }
                if (anchor != null) break;
            }
        }
        List<String> ids = new ArrayList<>();
        int armyId = anchor instanceof TroopEntity troop ? troop.armyId : 0;
        String squadId = anchor instanceof TroopEntity troop ? troop.squadId() : "";
        String colonyId = anchor instanceof LivingEntity living && CommandMode.isWorkerEntity(living)
                ? CommandMode.workerString(living, "syncedColonyId") : "";
        if (minecraft.player != null && minecraft.player.isAlive()
                && (!currentGroupOnly || !(anchor instanceof TroopEntity) && !(anchor instanceof LivingEntity selectedWorker
                && CommandMode.isWorkerEntity(selectedWorker)))) {
            ids.add(minecraft.player.getUUID().toString());
        }
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive() || !CommandMode.selectable(minecraft, living)) continue;
            if (currentGroupOnly && anchor instanceof TroopEntity) {
                if (!(living instanceof TroopEntity troop)) continue;
                if (armyId > 0 ? troop.armyId != armyId : !squadId.equals(troop.squadId())) continue;
            } else if (currentGroupOnly && anchor instanceof LivingEntity selectedWorker
                    && CommandMode.isWorkerEntity(selectedWorker)) {
                if (!CommandMode.isWorkerEntity(living)
                        || !colonyId.equals(CommandMode.workerString(living, "syncedColonyId"))) continue;
            }
            ids.add(entity.getUUID().toString());
            if (ids.size() >= 200) break;
        }
        CommandMode.setSelection(ids);
        focusSelection();
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                currentGroupOnly ? "Выделена армия/поселение: " + ids.size() : "Все подконтрольные: " + ids.size()), true);
    }

    private void focusSelection() {
        double sx = 0, sz = 0;
        int n = 0;
        if (minecraft.player != null && CommandMode.SEL.isSelected(minecraft.player.getUUID().toString())) {
            sx += minecraft.player.getX(); sz += minecraft.player.getZ(); n++;
        }
        for (net.minecraft.world.entity.Entity en : minecraft.level.entitiesForRendering()) {
            if (en instanceof LivingEntity le && le != minecraft.player
                    && CommandMode.SEL.isSelected(le.getUUID().toString())) { sx += le.getX(); sz += le.getZ(); n++; }
        }
        if (n > 0) CommandMode.RIG.focusOn(sx / n, sz / n);
    }

    private void place(boolean keep) {
        if (ghostAt == null || picked == null) return;
        // Never submit a placement while the server is still streaming the voxel
        // preview, or after a page/registry error. A partial client ghost must not
        // be mistaken for an authoritative, fully inspected building volume.
        if (!previewAssemblyComplete || !previewError.isBlank()
                || (previewTotal > 0 && previewBlocks.size() != previewTotal)) {
            minecraft.player.displayClientMessage(Component.literal(
                    "Размещение заблокировано: чертёж ещё загружается или получен не полностью"), true);
            return;
        }
        if (!ghostMsg.isEmpty()) { minecraft.player.displayClientMessage(Component.literal("Здесь нельзя: " + ghostMsg), true); return; }
        CommandMode.send(new OrderPacket(OrderPacket.BUILD, selectedWorkerIds(),
                ghostRotation, ghostAt[0], ghostAt[1], picked.id(), instantBuild, ghostHeight));
        if (!keep) { picked = null; instantBuild = false; ghostHeight = 0; ghostRotation = 0; }
        requestBuilds();
    }

    @Override
    public void tick() {
        if (buildOpen && --refreshIn <= 0) requestBuilds();
        // Poll only while the command workspace is open; this is a small owner-scoped
        // snapshot and does not trigger entity scans or path recalculation.
        if (CommandMode.active && --squadRefreshIn <= 0) {
            requestPersistentSquads();
            squadRefreshIn = 10;
        }
    }

    // ---------- рисование ----------
    private static void line(GuiGraphics g, double x1, double y1, double x2, double y2, int c) {
        int n = (int) Math.min(2500, Math.max(Math.abs(x2 - x1), Math.abs(y2 - y1)));
        for (int i = 0; i <= n; i++) {
            double t = n == 0 ? 0 : (double) i / n;
            int x = (int) (x1 + (x2 - x1) * t), y = (int) (y1 + (y2 - y1) * t);
            g.fill(x, y, x + 2, y + 2, c);
        }
    }

    private void button(GuiGraphics g, Btn b, int mouseX, int mouseY) {
        boolean over = b.hit(mouseX, mouseY);
        int fill = b.on ? 0xFFE6C068 : over ? 0xFF3A4050 : 0xFF151A24;
        g.fill(b.x + 1, b.y + 1, b.x + b.w - 1, b.y + b.h - 1, fill);
        g.drawCenteredString(font, b.label, b.x + b.w / 2, b.y + Math.max(2, (b.h - 9) / 2),
                b.on ? 0xFF111318 : 0xFFEADCB8);
        if (over) g.renderTooltip(font, Component.literal(
                b.label.equals("Карта") ? "Выйти из управления RTS" : "Активный режим управления RTS"), mouseX, mouseY);
    }

    @Override
    public void render(GuiGraphics g, int mxi, int myi, float pt) {
        updateDockVisualClock();
        mx = mxi; my = myi;
        Minecraft mc = minecraft;
        if (mc.level == null || mc.player == null) return;
        refreshVisibleEntityIndex();
        int w = width, h = height;
        CommandMode.CursorDebug cursorDebug = !overPanel(mxi, myi)
                ? CommandMode.cursorDebugAt(mc, worldX(mxi), worldY(myi)) : null;
        net.minecraft.world.phys.HitResult cursorHit = cursorDebug == null ? null : cursorDebug.target();
        if (CommandMode.vp != null && !overPanel(mxi, myi))
            drawConstructionTaskHover(g, cursorHit, mxi, myi, w, h);
        if (CommandMode.vp != null) {
            // Only explicitly selected entities receive the RTS ground ring and name label.
            if (CommandMode.marker != null && System.currentTimeMillis() < CommandMode.markerUntil) {
                double[] p = projectWorld( CommandMode.marker.x - CommandMode.cam.x, CommandMode.marker.y - CommandMode.cam.y, CommandMode.marker.z - CommandMode.cam.z, w, h);
                if (p[2] > 0) { int x = (int) p[0], y = (int) p[1]; g.fill(x - 6, y - 1, x + 6, y + 1, 0xFFFFFF55); g.fill(x - 1, y - 6, x + 1, y + 6, 0xFFFFFF55); }
            }
            drawGhost(g, mxi, myi, w, h);
            drawTaken(g, w, h);
            drawWorkAreas(g, w, h);
            drawSelectedUnitMarkers(g, w, h);
            drawSelectedSquadMarker(g, w, h);
            drawHoveredSquadContour(g, w, h, cursorHit);
            drawFormationDragPreview(g, w, h);
            drawFormationEdgeHandles(g, w, h);
            drawFormationMetrics(g, w, h);
            if (!overPanel(mxi,myi) && workMode < 0 && picked == null) {
                // Hover is driven by one raycast result, just like a click. Never
                // ask separate friendly/enemy/block pickers to reinterpret the pixel.
                if (cursorHit instanceof net.minecraft.world.phys.EntityHitResult entityHit
                        && entityHit.getEntity() instanceof LivingEntity target) {
                    if (CommandMode.selectable(mc, target)
                            && !CommandMode.selected().contains(target.getUUID().toString())) {
                        drawEntityTarget(g,target,0x6678E6A3,w,h);
                        drawTargetCursor(g,mxi,myi,"Следовать за союзником",false,0xFF78E6A3);
                    } else if (!CommandMode.selectable(mc, target)) {
                        drawEntityTarget(g,target,0x66E7A06D,w,h);
                        drawTargetCursor(g,mxi,myi,"Атаковать цель",true,0xFFE7A06D);
                    }
                } else if (cursorHit instanceof net.minecraft.world.phys.BlockHitResult blockHit
                        && blockHit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
                    BlockPos cursorBlock = blockHit.getBlockPos();
                    int mode = contextualWorkMode(cursorBlock);
                    // Preserve the original exact voxel highlight for every task.
                    // Contextual tree highlighting is an additional overlay, never a replacement.
                    drawExactBlockTarget(g,cursorBlock,0x5578E6A3,w,h);
                    if (mode == 0) {
                        TreeBounds tree = treeBounds(cursorBlock);
                        if (tree != null) drawTreeBounds(g, tree, w, h);
                    }
                    if (mode >= 0) drawToolCursor(g,mxi,myi,mode);
                }
            }
            drawCommandTrajectories(g, w, h);
            drawConstructionGhosts(g, w, h, mxi, myi);
        }

        if (dragging) {
            int x1 = (int) Math.min(dragX, mx), x2 = (int) Math.max(dragX, mx), y1 = (int) Math.min(dragY, my), y2 = (int) Math.max(dragY, my);
            g.fill(x1, y1, x2, y2, 0x2266FF66);
            g.fill(x1, y1, x2, y1 + 1, 0xFF66FF66); g.fill(x1, y2 - 1, x2, y2, 0xFF66FF66);
            g.fill(x1, y1, x1 + 1, y2, 0xFF66FF66); g.fill(x2 - 1, y1, x2, y2, 0xFF66FF66);
        }
        // The unit inspector is the detailed selection surface. Suppress the legacy
        // aggregate box while units are selected so the two panels cannot overlap.
        if (!embeddedInMaqan && CommandMode.selected().isEmpty()) drawSelection(g, h);
        if (settlementOpen) drawSettlementPanel(g);
        if (conceptLeftPanel > 0) drawConceptPanelText(g, true, conceptLeftPanel);
        if (conceptRightPanel >= 0 && conceptRightPanel != 3 && !buildOpen && !recruitOpen)
            drawConceptPanelText(g, false, conceptRightPanel);
        if (conceptRightPanel == 3 && CommandMode.selected().isEmpty() && !buildOpen && !recruitOpen)
            drawConceptPanelText(g, false, 3);
        drawUnitInspector(g, pt);
        if (!embeddedInMaqan) drawZoomSlider(g);
        if (!embeddedInMaqan) drawHeightWidget(g);
        if (buildOpen) drawBuildPanel(g, mxi, myi);
        if (recruitOpen || (npcCreateOpen&&creatorTroopsTab)) drawRecruitPanel(g,mxi,myi);
        if (npcCreateOpen&&creatorArmyTab) drawArmyCreatorPanel(g,mxi,myi);
        if (npcCreateOpen&&!creatorTroopsTab&&!creatorArmyTab) drawNpcCreatorPanel(g,mxi,myi);
        drawCommandDock(g,mxi,myi);
        drawControlProfileBadge(g);
        if (embeddedInMaqan) drawMiniMap(g);
        drawWorkPalette(g);
        drawWorldCursorReticle(g, mxi, myi, cursorDebug);
        drawLayoutEditor(g);
        if (layoutEditorOpen) return; // Editor chrome is the topmost modal layer; world hints must not paint over it.

        if (workMode >= 0 || picked != null) {
            String hint = workMode >= 0
                    ? "Участок: " + WORK_LABELS[workMode] + " · выделите область ЛКМ"
                    : "Строительство: ЛКМ — разместить · Shift — повторить · ПКМ — отмена";
            int hintWidth = Math.min(width - 20, font.width(hint) + 18);
            int hintX = (width - hintWidth) / 2, hintY = Math.max(uy(70), height - uy(205));
            g.fill(hintX, hintY, hintX + hintWidth, hintY + uy(20), 0xCC0A0D14);
            g.renderOutline(hintX, hintY, hintWidth, uy(20), 0x99E6C068);
            g.drawCenteredString(font, font.plainSubstrByWidth(hint, hintWidth - 12),
                    width / 2, hintY + uy(6), 0xFFEADCB8);
        }
    }

    /**
     * Always draw a screen-space reticle at the actual mouse coordinate. World
     * target outlines are additional feedback; they must never be the only visible
     * indication of where the pointer is aiming (especially when the ray misses).
     */
    private void drawControlProfileBadge(GuiGraphics g) {
        String profile = CommandMode.controlProfileName();
        String camera = switch (CommandMode.RIG.view) {
            case SKY, TOP_DOWN, STRATEGIC, TACTICS -> "RTS · рамка / Shift / группы";
            case FREE -> "АРМИЯ · отряды / построения";
            case HYBRID -> "СВОБОДА · юниты + отряды";
        };
        String hint = switch (CommandMode.RIG.view) {
            case HYBRID -> "Alt+клик — весь отряд · Shift+клик — добавить отряд · СКМ — обзор · Shift+ПКМ — строй";
            case FREE -> "Клик по плашке / Tab — профиль · ПКМ протянуть — строй · СКМ — обзор";
            default -> "Клик по плашке / Tab — профиль · WASD / края — обзор · Q/E — поворот";
        };
        int x = 10, y = 10;
        int width = Math.max(font.width(profile), Math.max(font.width(camera), font.width(hint))) + 18;
        width = Math.min(width, Math.max(120, this.width - 20));
        g.fill(x, y, x + width, y + 37, 0xD910141D);
        int edge = CommandMode.RIG.view == CameraRig.View.HYBRID ? 0xFF70D7B0
                : CommandMode.RIG.view == CameraRig.View.FREE ? 0xFFFFD36B : 0xFF78BDEB;
        g.renderOutline(x, y, width, 37, edge);
        g.drawString(font, font.plainSubstrByWidth(profile, width - 12), x + 7, y + 4, edge, false);
        g.drawString(font, font.plainSubstrByWidth(camera, width - 12), x + 7, y + 14, 0xFFE5EAF0, false);
        g.drawString(font, font.plainSubstrByWidth(hint, width - 12), x + 7, y + 25, 0xFF9EADBF, false);
    }

    private void drawWorldCursorReticle(GuiGraphics g, int mouseX, int mouseY,
                                         CommandMode.CursorDebug debug) {
        if (!CommandMode.active || overPanel(mouseX, mouseY) || minecraft == null
                || minecraft.level == null) return;
        int x = mouseX, y = mouseY;
        int color = 0xFFF4D58A;
        g.fill(x - 8, y, x - 3, y + 1, color);
        g.fill(x + 3, y, x + 8, y + 1, color);
        g.fill(x, y - 8, x + 1, y - 3, color);
        g.fill(x, y + 3, x + 1, y + 8, color);
        g.fill(x - 1, y - 1, x + 2, y + 2, 0xCC101820);

        String targetText;
        int targetColor = 0xFFF4D58A;
        Vec3 point = debug == null ? null : debug.point();
        if (debug == null) {
            targetText = "ЛУЧ НЕДОСТУПЕН · нет кадра камеры";
            targetColor = 0xFFFF7777;
        } else if (debug.target() instanceof net.minecraft.world.phys.EntityHitResult entityHit) {
            targetText = "NPC/МОБ: " + entityHit.getEntity().getName().getString()
                    + " · " + coord(point);
            targetColor = 0xFF78E6A3;
        } else if (debug.target() instanceof net.minecraft.world.phys.BlockHitResult blockHit
                && blockHit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            BlockPos block = blockHit.getBlockPos();
            targetText = "БЛОК: " + block.getX() + " " + block.getY() + " " + block.getZ()
                    + " · hit " + coord(point);
        } else if (point != null) {
            targetText = "ЗЕМЛЯ: " + coord(point);
            targetColor = 0xFF78E6A3;
        } else {
            targetText = "ПРОМАХ: поверхность не найдена / чанк не загружен";
            targetColor = 0xFFFF7777;
        }
        String cameraText = debug == null ? "CAM: нет данных" : "CAM "
                + coord(debug.camera()) + " · DIR " + coord(debug.direction())
                + " · RAY-END " + coord(debug.rayEnd()) + " · RANGE " + (int) debug.range() + "м";
        String viewportText = debug == null ? "MOUSE: нет данных" : "MOUSE "
                + String.format(java.util.Locale.ROOT, "%.1f %.1f", debug.screenX(), debug.screenY())
                + " / VIEW " + debug.viewportWidth() + "x" + debug.viewportHeight()
                + " · HIT " + (debug.point() == null ? "NONE" : coord(debug.point()))
                + " · SURFACE " + debug.surfaceSource();
        int tw = Math.max(font.width(targetText), Math.max(font.width(cameraText), font.width(viewportText)));
        int tx = Math.max(4, Math.min(width - tw - 8, x + 12));
        int ty = Math.max(4, Math.min(height - 35, y + 10));
        g.fill(tx - 3, ty - 3, tx + tw + 4, ty + 30, 0xD910141D);
        g.renderOutline(tx - 3, ty - 3, tw + 7, 33, 0x886F8198);
        g.drawString(font, targetText, tx, ty, targetColor, false);
        g.drawString(font, cameraText, tx, ty + 10, 0xFFB8C4D4, false);
        g.drawString(font, viewportText, tx, ty + 20, 0xFF9EADBF, false);

        // A small projected world marker reveals where the ray actually intersects,
        // independent of the screen-space cursor glyph.
        if (point != null && CommandMode.vp != null) {
            double[] projected = projectWorld(point.x - CommandMode.cam.x,
                    point.y - CommandMode.cam.y, point.z - CommandMode.cam.z, width, height);
            if (projected[2] > 0) {
                int px = (int) Math.round(projected[0]), py = (int) Math.round(projected[1]);
                int markerColor = targetColor;
                g.fill(px - 5, py, px + 6, py + 1, markerColor);
                g.fill(px, py - 5, px + 1, py + 6, markerColor);
            }
        }
    }

    private String coord(Vec3 point) {
        return point == null ? "—" : String.format(java.util.Locale.ROOT, "%.1f %.1f %.1f",
                point.x, point.y, point.z);
    }

    /** Занятые места поселения на земле: тонкие рамки, видно, где уже стоят здания, пока открыто меню стройки. */
    /** Selection rings are projected around actual entities, not detached screen-space icons. */
    private void drawSelectedUnitMarkers(GuiGraphics g, int w, int h) {
        if (!showUnitOverlays) return;
        Set<String> squadMembers = new HashSet<>();
        if (CommandMode.RIG.view == CameraRig.View.HYBRID) {
            CommandMode.selectedSquadMembers().values().forEach(squadMembers::addAll);
            // A temporary multi-unit command group is one tactical object too:
            // suppress per-member rings and draw one shared footprint below.
            if (CommandMode.selectedCommandIndividualCount() > 1)
                squadMembers.addAll(CommandMode.selected());
        } else if (!selectedPersistentSquadId.isBlank() || CommandMode.selected().size() > 1) {
            // A persistent squad or an assembled temporary group is represented
            // by one formation frame, never a stack of individual selection rings.
            squadMembers.addAll(CommandMode.selected());
        }
        int drawn = 0;
        for (String id : CommandMode.selected()) {
            if (drawn >= 64) break;
            if (squadMembers.contains(id)) continue;
            net.minecraft.world.entity.Entity entity = selectedEntity(id);
            if (!(entity instanceof LivingEntity living) || !living.isAlive()) continue;
            double radius = Math.max(0.42D, living.getBbWidth() * 0.72D);
            double y = living.getY() + 0.08D;
            double[] center = projectWorld(living.getX() - CommandMode.cam.x, y - CommandMode.cam.y,
                    living.getZ() - CommandMode.cam.z, w, h);
            if (center[2] <= 0) continue;
            int color = entity instanceof TroopEntity ? 0xFFFFD36B
                    : CommandMode.isWorkerEntity(living) ? 0xFF8BE28B : 0xFF69D7FF;
            double ringRadius = radius * 1.08D;
            int ringColor = (color & 0x00FFFFFF) | 0x77000000;
            double px = Double.NaN, py = Double.NaN;
            for (int i = 0; i <= 32; i++) {
                double angle = Math.PI * 2.0D * i / 32.0D;
                double[] point = projectWorld(living.getX() + Math.cos(angle) * ringRadius - CommandMode.cam.x,
                        y - CommandMode.cam.y,
                        living.getZ() + Math.sin(angle) * ringRadius - CommandMode.cam.z, w, h);
                if (point[2] <= 0) { px = Double.NaN; py = Double.NaN; continue; }
                if (i > 0 && Double.isFinite(px) && Double.isFinite(py))
                    line(g, px, py, point[0], point[1], ringColor);
                px = point[0]; py = point[1];
            }
            String label = living.getDisplayName().getString();
            g.drawCenteredString(font, font.plainSubstrByWidth(label, 112),
                    (int) center[0], (int) center[1] - 18, 0xFF101820);
            g.drawCenteredString(font, font.plainSubstrByWidth(label, 112),
                    (int) center[0], (int) center[1] - 19, color);
            drawn++;
        }
    }

    private int selectedFormationSize() {
        // A temporary multi-squad selection is one battle group. Never inflate
        // its preview with the unselected members of every source squad.
        return selectedFormationIds().stream().filter(id -> id != null && !id.isBlank())
                .collect(java.util.stream.Collectors.toCollection(LinkedHashSet::new)).size();
    }

    /**
     * Live Total-War deployment preview while RMB is held and dragged.
     * The preview uses the same deterministic slot geometry and 1.6-block spacing
     * as the authoritative server formation planner; it is only a client ghost,
     * never a second order or a mutation of the squad roster.
     */
    private void drawFormationDragPreview(GuiGraphics g, int w, int h) {
        boolean previewRmb = formationDrag && formationDragMoved;
        boolean previewLeftMove = formationMoveDragCandidate && formationMoveDragMoved;
        if ((!previewRmb && !previewLeftMove) || formationDragStart == null && formationMoveDragStart == null
                || minecraft == null || minecraft.level == null || CommandMode.vp == null) return;
        Vec3 previewStart = previewRmb ? formationDragStart : formationMoveDragStart;
        Vec3 previewEnd = previewRmb ? formationDragEnd : formationMoveDragEnd;
        if (previewStart == null) return;
        List<String> members = selectedFormationIds();
        if (members.isEmpty()) return;

        Vec3 end = previewEnd == null ? previewStart : previewEnd;
        double dx = end.x - previewStart.x;
        double dz = end.z - previewStart.z;
        int formationSize = selectedFormationSize();
        int requestedColumns = previewRmb
                ? Formations.drag(previewStart.x, previewStart.z, end.x, end.z,
                        Math.max(1, formationSize), CommandMode.formationSpacing, CommandMode.RIG.yaw).columns()
                : (lastDraggedColumns > 0 ? lastDraggedColumns
                        : Math.max(1, Math.min(formationSize, (int)Math.ceil(Math.sqrt(formationSize * 1.4D)))));
        double yaw = previewRmb
                ? Formations.drag(previewStart.x, previewStart.z, end.x, end.z,
                        Math.max(1, formationSize), CommandMode.formationSpacing, CommandMode.RIG.yaw).yaw()
                : (Math.hypot(dx, dz) < 0.75D ? CommandMode.RIG.yaw
                        : Formations.yawTo(previewStart.x, previewStart.z, end.x, end.z) - 90.0D);
        Formations.Type type = Formations.Type.values()[Math.floorMod(
                previewRmb ? CommandMode.formation : (lastDraggedType >= 0 ? lastDraggedType : CommandMode.formation),
                Formations.Type.values().length)];
        double previewSpacing = previewRmb ? CommandMode.formationSpacing : lastDraggedSpacing;
        double previewDepthScale = previewRmb ? formationDragDepthScale : lastDraggedDepthScale;
        double previewRankSpacing = previewRmb ? formationDragRankSpacing
                : (lastDraggedRankSpacing > 0.0D ? lastDraggedRankSpacing : previewSpacing);
        if (previewRmb && lastDraggedColumns > 0) requestedColumns = lastDraggedColumns;
        double previewCenterX = previewRmb ? (previewStart.x + end.x) * 0.5D : end.x;
        double previewCenterZ = previewRmb ? (previewStart.z + end.z) * 0.5D : end.z;
        double previewFrontSpan = 0.0D;
        if (!previewRmb && lastDraggedFrontLeft != null && lastDraggedFrontRight != null
                && new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(selectedFormationIds())))
            previewFrontSpan = Math.hypot(lastDraggedFrontRight.x - lastDraggedFrontLeft.x,
                    lastDraggedFrontRight.z - lastDraggedFrontLeft.z);
        else if (previewRmb) previewFrontSpan = Math.hypot(dx, dz);
        List<Formations.Slot> slots = Formations.slotsWithSpacing(type, formationSize,
                previewSpacing, previewRankSpacing, requestedColumns, previewDepthScale, previewFrontSpan);
        List<double[]> desiredSlots = Formations.place(slots, previewCenterX, previewCenterZ, yaw);
        List<double[]> worldSlots = new ArrayList<>(desiredSlots.size());
        List<FormationSlotAvailability.Failure> failures = new ArrayList<>(desiredSlots.size());
        List<double[]> reservedSlots = new ArrayList<>();
        int exactSlots = 0, adjustedSlots = 0, unavailableSlots = 0;
        for (double[] desired : desiredSlots) {
            FormationSlotAvailability.Resolution resolution =
                    FormationSlotAvailability.resolveDetailed(minecraft.level, desired, reservedSlots);
            double[] safe = resolution.position();
            worldSlots.add(safe);
            failures.add(resolution.failure());
            if (safe == null) unavailableSlots++;
            else {
                reservedSlots.add(safe);
                if (resolution.exact()) exactSlots++; else adjustedSlots++;
            }
        }
        double[][] projected = new double[worldSlots.size()][];
        final int shadow = 0xC8F5D47A;
        final int outline = 0xFFF7D98C;

        for (int i = 0; i < worldSlots.size(); i++) {
            double[] slot = worldSlots.get(i);
            if (!FormationSlotAvailability.usable(slot)) {
                double[] desired = desiredSlots.get(i);
                int bx = net.minecraft.util.Mth.floor(desired[0]);
                int bz = net.minecraft.util.Mth.floor(desired[1]);
                if (minecraft.level.getChunk(bx >> 4, bz >> 4,
                        net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null) {
                    projected[i] = new double[]{0.0D, 0.0D, -1.0D};
                    continue;
                }
                int surface = minecraft.level.getHeight(
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                double[] marker = projectWorld(desired[0] - CommandMode.cam.x,
                        surface + 0.08D - CommandMode.cam.y,
                        desired[1] - CommandMode.cam.z, w, h);
                projected[i] = marker;
                if (marker[2] > 0) {
                    int px = (int) marker[0], py = (int) marker[1];
                    int red = 0xFFFF514D;
                    line(g, px - 5, py - 5, px + 5, py + 5, red);
                    line(g, px - 5, py + 5, px + 5, py - 5, red);
                }
                continue;
            }
            int bx = net.minecraft.util.Mth.floor(slot[0]);
            int bz = net.minecraft.util.Mth.floor(slot[1]);
            double y = (slot.length >= 3 ? slot[2]
                    : minecraft.level.getHeight(
                            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                            bx, bz)) + 0.045D;
            projected[i] = projectWorld(slot[0] - CommandMode.cam.x,
                    y - CommandMode.cam.y, slot[1] - CommandMode.cam.z, w, h);
            if (projected[i][2] <= 0) continue;
            int slotColor = failures.get(i) == FormationSlotAvailability.Failure.NONE
                    ? (adjustedSlots > 0 && !isExactFormationSlot(slot, desiredSlots.get(i))
                        ? 0xFFFFC45E : outline)
                    : 0xFFFF514D;
            g.fill((int) projected[i][0] - 3, (int) projected[i][1] - 2,
                    (int) projected[i][0] + 4, (int) projected[i][1] + 3, shadow);
            double px = Double.NaN, py = Double.NaN;
            for (int edge = 0; edge <= 12; edge++) {
                double angle = Math.PI * 2.0D * edge / 12.0D;
                double[] point = projectWorld(slot[0] + Math.cos(angle) * 0.43D - CommandMode.cam.x,
                        y - CommandMode.cam.y,
                        slot[1] + Math.sin(angle) * 0.43D - CommandMode.cam.z, w, h);
                if (point[2] > 0 && Double.isFinite(px))
                    line(g, px, py, point[0], point[1], slotColor);
                px = point[2] > 0 ? point[0] : Double.NaN;
                py = point[2] > 0 ? point[1] : Double.NaN;
            }
        }

        // Connect every visible rank; the foremost rank is emphasized as the
        // actual front edge, independent of individual entity look directions.
        double frontDepth = slots.stream().mapToDouble(Formations.Slot::z).max().orElse(0.0D);
        double rearDepth = slots.stream().mapToDouble(Formations.Slot::z).min().orElse(0.0D);
        double rankTolerance = 0.001D;
        List<Integer> frontRank = new ArrayList<>(), rearRank = new ArrayList<>();
        for (int i = 0; i < slots.size(); i++) {
            Formations.Slot slot = slots.get(i);
            if (Math.abs(slot.z() - frontDepth) <= rankTolerance) frontRank.add(i);
            if (Math.abs(slot.z() - rearDepth) <= rankTolerance) rearRank.add(i);
            for (int j = i + 1; j < slots.size(); j++) {
                Formations.Slot other = slots.get(j);
                if (Math.abs(slot.z() - other.z()) > rankTolerance) continue;
                if (projected[i] != null && projected[j] != null
                        && projected[i][2] > 0 && projected[j][2] > 0)
                    line(g, projected[i][0], projected[i][1],
                            projected[j][0], projected[j][1], 0x8876D7A5);
            }
        }
        drawFormationRankEdge(g, projected, frontRank, 0xFFFFE7A0);
        drawFormationRankEdge(g, projected, rearRank, 0xFFB7C9DD);

        double[] origin = projectWorld(previewStart.x - CommandMode.cam.x,
                previewStart.y + 0.16D - CommandMode.cam.y,
                previewStart.z - CommandMode.cam.z, w, h);
        double[] tip = projectWorld(end.x - CommandMode.cam.x,
                end.y + 0.16D - CommandMode.cam.y, end.z - CommandMode.cam.z, w, h);
        if (origin[2] > 0 && tip[2] > 0 && Math.hypot(dx, dz) >= 0.75D) {
            line(g, origin[0], origin[1], tip[0], tip[1], 0xFFFFE6A0);
            double angle = Math.atan2(tip[1] - origin[1], tip[0] - origin[0]);
            for (double side : new double[]{-0.55D, 0.55D}) {
                double a = angle + Math.PI + side;
                line(g, tip[0], tip[1], tip[0] + Math.cos(a) * 10.0D,
                        tip[1] + Math.sin(a) * 10.0D, 0xFFFFE6A0);
            }
        }

        Map<FormationSlotAvailability.Failure, Integer> failureCounts =
                new java.util.EnumMap<>(FormationSlotAvailability.Failure.class);
        for (FormationSlotAvailability.Failure failure : failures)
            if (failure != FormationSlotAvailability.Failure.NONE)
                failureCounts.merge(failure, 1, Integer::sum);
        String failureSummary = unavailableSlots == 0 ? "все места доступны"
                : unavailableSlots + " недоступно";
        String failureReason = failureCounts.entrySet().stream()
                .map(entry -> switch (entry.getKey()) {
                    case UNLOADED_CHUNK -> "чанк не загружен ×" + entry.getValue();
                    case NO_STANDABLE_SURFACE -> "нет опоры ×" + entry.getValue();
                    case BLOCKED_BODY -> "перекрыт проход/высота ×" + entry.getValue();
                    case OVERLAPPING_SLOT -> "слоты пересекаются ×" + entry.getValue();
                    case INVALID_COORDINATES -> "ошибка координат ×" + entry.getValue();
                    default -> "";
                }).filter(value -> !value.isBlank()).collect(java.util.stream.Collectors.joining(" · "));
        String label = (previewLeftMove ? "ПЕРЕМЕЩЕНИЕ СТРОЕМ · " : "ПРЕДПРОСМОТР СТРОЯ · ") + formationSize
                + " · " + type.title + " · фронт " + frontRank.size()
                + " · " + exactSlots + " точно / " + adjustedSlots + " смещено / " + failureSummary
                + (failureReason.isBlank() ? "" : " · " + failureReason)
                + " · " + Math.round(yaw) + "°";
        int tx = (int) mx + 14, ty = (int) my + 14;
        int tw = font.width(label) + 12;
        g.fill(tx - 4, ty - 3, tx + tw, ty + 13, 0xDD101820);
        g.renderOutline(tx - 4, ty - 3, tw + 4, 16, 0xFFE6C875);
        g.drawString(font, label, tx + 2, ty, 0xFFFFE6A0, false);
    }

    /** Rehydrates frontage handles from the server-owned canonical squad card after screen/world reload. */
    private void restoreSelectedFormationFront() {
        List<String> selected = selectedFormationIds();
        if (selected.isEmpty()) return;
        if (lastDraggedFrontLeft != null && new LinkedHashSet<>(lastDraggedFrontIds)
                .equals(new LinkedHashSet<>(selected))
                && lastRestoredSquadPayloadRevision == squadPayloadRevision) return;
        Set<String> selectedSet = new LinkedHashSet<>(selected);
        SquadCard match = persistentSquadCards.stream()
                .filter(card -> new LinkedHashSet<>(card.members()).equals(selectedSet))
                .sorted(Comparator.comparing(SquadCard::temporary))
                .findFirst().orElse(null);
        if (match == null) return;
        double span = match.frontSpan() > 0.0D ? match.frontSpan()
                : Math.max(0, match.columns() - 1) * match.spacing();
        double yaw = match.yaw();
        double axisX = -Math.cos(Math.toRadians(yaw));
        double axisZ = -Math.sin(Math.toRadians(yaw));
        double leftX = match.centerX() - axisX * span * 0.5D;
        double leftZ = match.centerZ() - axisZ * span * 0.5D;
        double rightX = match.centerX() + axisX * span * 0.5D;
        double rightZ = match.centerZ() + axisZ * span * 0.5D;
        double leftY = minecraft != null && minecraft.level != null
                ? minecraft.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        net.minecraft.util.Mth.floor(leftX), net.minecraft.util.Mth.floor(leftZ)) : 0.0D;
        double rightY = minecraft != null && minecraft.level != null
                ? minecraft.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        net.minecraft.util.Mth.floor(rightX), net.minecraft.util.Mth.floor(rightZ)) : 0.0D;
        lastDraggedFrontLeft = new Vec3(leftX, leftY, leftZ);
        lastDraggedFrontRight = new Vec3(rightX, rightY, rightZ);
        lastDraggedFrontYaw = yaw;
        lastDraggedSpacing = match.spacing();
        lastDraggedRankSpacing = match.rankSpacing();
        lastDraggedDepthScale = match.depthScale();
        lastDraggedColumns = match.columns();
        lastDraggedFrontIds = List.copyOf(selected);
        lastRestoredSquadPayloadRevision = squadPayloadRevision;
    }

    /** Starts a frontage-handle drag only while the exact deployed group remains selected. */
    private boolean beginFormationDepthDrag(double x, double y) {
        if (!mouseOverFormationDepthHandle(x, y)) return false;
        formationDepthDrag = true;
        formationDepthDragMoved = false;
        formationDepthMouseX = x;
        formationDepthMouseY = y;
        formationDepthStartScale = lastDraggedDepthScale;
        formationDepthStartPoint = formationDepthHandleWorldPoint();
        return formationDepthStartPoint != null;
    }

    private boolean beginFormationRankDrag(double x, double y) {
        if (!mouseOverFormationRankHandle(x, y)) return false;
        formationRankDrag = true;
        formationRankDragMoved = false;
        formationRankMouseX = x;
        formationRankMouseY = y;
        formationRankStartSpacing = lastDraggedRankSpacing > 0.0D
                ? lastDraggedRankSpacing : CommandMode.formationSpacing;
        formationRankStartPoint = formationRankHandleWorldPoint();
        return formationRankStartPoint != null;
    }

    private void updateFormationRankFromPointer(double x, double y) {
        Vec3 pointer = formationGroundAt(x, y);
        Vec3 handle = formationRankStartPoint;
        if (pointer == null || handle == null) return;
        int count = Math.max(1, selectedFormationSize());
        int columns = Math.max(1, lastDraggedColumns > 0 ? lastDraggedColumns : count);
        int rows = (int)Math.ceil(count / (double)columns);
        double yaw = Math.toRadians(lastDraggedFrontYaw);
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double delta = (pointer.x - handle.x) * fx + (pointer.z - handle.z) * fz;
        lastDraggedRankSpacing = net.minecraft.util.Mth.clamp(
                formationRankStartSpacing + delta / Math.max(1, rows - 1), 0.5D, 8.0D);
        lastDraggedRankSpacing = Math.round(lastDraggedRankSpacing * 100.0D) / 100.0D;
    }

    private void updateFormationDepthFromPointer(double x, double y) {
        Vec3 pointer = formationGroundAt(x, y);
        Vec3 handle = formationDepthStartPoint;
        if (pointer == null || handle == null) return;
        int count = Math.max(1, selectedFormationSize());
        int columns = Math.max(1, lastDraggedColumns > 0 ? lastDraggedColumns : count);
        int rows = (int)Math.ceil(count / (double)columns);
        double baseDepth = Math.max(1.0D, (rows - 1) * Math.max(0.5D, lastDraggedRankSpacing));
        double yaw = Math.toRadians(lastDraggedFrontYaw);
        double fx = -Math.sin(yaw), fz = Math.cos(yaw);
        double delta = (pointer.x - handle.x) * fx + (pointer.z - handle.z) * fz;
        lastDraggedDepthScale = net.minecraft.util.Mth.clamp(
                formationDepthStartScale + delta / baseDepth, 0.5D, 3.0D);
        lastDraggedDepthScale = Math.round(lastDraggedDepthScale * 100.0D) / 100.0D;
    }

    private boolean beginFormationEdgeDrag(double x, double y) {
        restoreSelectedFormationFront();
        if (lastDraggedFrontLeft == null || lastDraggedFrontRight == null
                || lastDraggedFrontIds.isEmpty() || minecraft == null || minecraft.level == null
                || CommandMode.cam == null
                || !new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(selectedFormationIds())))
            return false;
        double[] left = projectFormationHandle(lastDraggedFrontLeft, width, height);
        double[] right = projectFormationHandle(lastDraggedFrontRight, width, height);
        boolean hitLeft = left[2] > 0.0D && Math.hypot(x - left[0], y - left[1]) <= 13.0D;
        boolean hitRight = right[2] > 0.0D && Math.hypot(x - right[0], y - right[1]) <= 13.0D;
        if (!hitLeft && !hitRight) return false;
        formationEdgeMoveLeft = hitLeft;
        formationEdgeDrag = true;
        formationEdgeDragMoved = false;
        formationEdgeMouseX = x;
        formationEdgeMouseY = y;
        formationEdgeDragPoint = hitLeft ? lastDraggedFrontLeft : lastDraggedFrontRight;
        return true;
    }

    private double[] projectFormationHandle(Vec3 point, int w, int h) {
        return projectWorld(point.x - CommandMode.cam.x,
                point.y + 0.22D - CommandMode.cam.y,
                point.z - CommandMode.cam.z, w, h);
    }

    /** Persistent front-edge handles for the currently selected deployed formation. */
    private void drawFormationEdgeHandles(GuiGraphics g, int w, int h) {
        if (lastDraggedFrontLeft == null || lastDraggedFrontRight == null
                || lastDraggedFrontIds.isEmpty() || minecraft == null || CommandMode.cam == null
                || !new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(selectedFormationIds())))
            return;
        Vec3 leftPoint = formationEdgeDrag && formationEdgeMoveLeft && formationEdgeDragPoint != null
                ? formationEdgeDragPoint : lastDraggedFrontLeft;
        Vec3 rightPoint = formationEdgeDrag && !formationEdgeMoveLeft && formationEdgeDragPoint != null
                ? formationEdgeDragPoint : lastDraggedFrontRight;
        double[] left = projectFormationHandle(leftPoint, w, h);
        double[] right = projectFormationHandle(rightPoint, w, h);
        if (left[2] <= 0.0D || right[2] <= 0.0D) return;
        line(g, left[0], left[1], right[0], right[1], 0xFFFFD36B);
        drawFormationEdgeHandle(g, left[0], left[1], formationEdgeDrag && formationEdgeMoveLeft);
        drawFormationEdgeHandle(g, right[0], right[1], formationEdgeDrag && !formationEdgeMoveLeft);
    }

    private void drawFormationEdgeHandle(GuiGraphics g, double x, double y, boolean active) {
        int px = (int) Math.round(x), py = (int) Math.round(y);
        int color = active ? 0xFFFFF1B8 : 0xFFFFC65A;
        g.fill(px - 6, py - 6, px + 7, py + 7, 0xCC101820);
        g.renderOutline(px - 6, py - 6, 13, 13, color);
        g.fill(px - 2, py - 2, px + 3, py + 3, color);
    }

    /** Compact live readout and rear depth handle for the currently selected formation. */
    private Vec3 formationDepthHandleWorldPoint() {
        List<String> ids = selectedFormationIds();
        if (ids.isEmpty() || minecraft == null || minecraft.level == null) return null;
        restoreSelectedFormationFront();
        double cx = 0.0D, cz = 0.0D, y = 0.0D;
        int count = 0;
        Set<String> selected = new HashSet<>(ids);
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && living.isAlive()
                    && selected.contains(entity.getUUID().toString())) {
                cx += living.getX(); cz += living.getZ(); y += living.getY(); count++;
            }
        }
        if (count == 0) return null;
        cx /= count; cz /= count; y /= count;
        double yaw = lastDraggedFrontYaw;
        double fx = -Math.sin(Math.toRadians(yaw));
        double fz = Math.cos(Math.toRadians(yaw));
        int columns = Math.max(1, lastDraggedColumns > 0 ? lastDraggedColumns : count);
        int rows = (int)Math.ceil(count / (double)columns);
        double rank = lastDraggedRankSpacing > 0.0D ? lastDraggedRankSpacing : CommandMode.formationSpacing;
        double depth = Math.max(1.0D, (rows - 1) * rank * lastDraggedDepthScale);
        return new Vec3(cx - fx * depth * 0.5D, y + 0.35D, cz - fz * depth * 0.5D);
    }

    private Vec3 formationRankHandleWorldPoint() {
        Vec3 center = formationDepthHandleWorldPoint();
        if (center == null) return null;
        double yaw = Math.toRadians(lastDraggedFrontYaw);
        double rx = -Math.cos(yaw), rz = -Math.sin(yaw);
        double span = lastDraggedFrontLeft != null && lastDraggedFrontRight != null
                ? Math.hypot(lastDraggedFrontRight.x - lastDraggedFrontLeft.x,
                        lastDraggedFrontRight.z - lastDraggedFrontLeft.z) : 2.0D;
        return new Vec3(center.x + rx * (span * 0.5D + 1.8D), center.y, center.z + rz * (span * 0.5D + 1.8D));
    }

    private double[] formationRankHandleScreenPoint() {
        if (lastDraggedFrontIds.isEmpty()
                || !new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(selectedFormationIds()))
                || CommandMode.cam == null) return null;
        Vec3 point = formationRankHandleWorldPoint();
        if (point == null) return null;
        double[] projected = projectWorld(point.x - CommandMode.cam.x, point.y - CommandMode.cam.y,
                point.z - CommandMode.cam.z, width, height);
        return projected[2] > 0.0D ? projected : null;
    }

    private boolean mouseOverFormationRankHandle(double x, double y) {
        double[] point = formationRankHandleScreenPoint();
        return point != null && Math.hypot(x - point[0], y - point[1]) <= 15.0D;
    }

    private double[] formationDepthHandleScreenPoint() {
        if (lastDraggedFrontIds.isEmpty()
                || !new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(selectedFormationIds()))
                || CommandMode.cam == null) return null;
        Vec3 point = formationDepthHandleWorldPoint();
        if (point == null) return null;
        double[] projected = projectWorld(point.x - CommandMode.cam.x, point.y - CommandMode.cam.y,
                point.z - CommandMode.cam.z, width, height);
        return projected[2] > 0.0D ? projected : null;
    }

    private boolean mouseOverFormationDepthHandle(double x, double y) {
        double[] point = formationDepthHandleScreenPoint();
        return point != null && Math.hypot(x - point[0], y - point[1]) <= 15.0D;
    }

    private void drawFormationMetrics(GuiGraphics g, int w, int h) {
        // Reconcile against the newest server payload before drawing cached client handles.
        restoreSelectedFormationFront();
        if (selectedFormationIds().isEmpty() || lastDraggedFrontIds.isEmpty()
                || !new LinkedHashSet<>(lastDraggedFrontIds).equals(new LinkedHashSet<>(selectedFormationIds())))
            return;
        double lateral = lastDraggedSpacing > 0.0D ? lastDraggedSpacing : CommandMode.formationSpacing;
        double rank = lastDraggedRankSpacing > 0.0D ? lastDraggedRankSpacing : lateral;
        String values = "Юнитов " + selectedFormationSize() + "  ·  фронт " + String.format(java.util.Locale.ROOT, "%.1f", lateral)
                + "  ·  ряды " + String.format(java.util.Locale.ROOT, "%.1f", rank)
                + "  ·  глубина ×" + String.format(java.util.Locale.ROOT, "%.2f", lastDraggedDepthScale)
                + "  ·  колонн " + lastDraggedColumns;
        double midX = (lastDraggedFrontLeft.x + lastDraggedFrontRight.x) * 0.5D;
        double midZ = (lastDraggedFrontLeft.z + lastDraggedFrontRight.z) * 0.5D;
        double midY = (lastDraggedFrontLeft.y + lastDraggedFrontRight.y) * 0.5D + 0.65D;
        double[] front = projectWorld(midX - CommandMode.cam.x, midY - CommandMode.cam.y,
                midZ - CommandMode.cam.z, w, h);
        if (front[2] > 0.0D) {
            int tw = font.width(values), tx = Math.max(4, Math.min(w - tw - 12, (int)front[0] - tw / 2));
            int ty = Math.max(4, (int)front[1] - 23);
            g.fill(tx - 5, ty - 3, tx + tw + 5, ty + 12, 0xE510141D);
            g.renderOutline(tx - 5, ty - 3, tw + 10, 15, 0xFFD6B36F);
            g.drawString(font, values, tx, ty, 0xFFFFE7A5, false);
        }
        double[] rankHandle = formationRankHandleScreenPoint();
        if (rankHandle != null) {
            int rx = (int)Math.round(rankHandle[0]), ry = (int)Math.round(rankHandle[1]);
            g.fill(rx - 8, ry - 8, rx + 9, ry + 9, 0xE510141D);
            g.renderOutline(rx - 8, ry - 8, 17, 17, 0xFFFFC46B);
            line(g, rx - 4, ry, rx + 4, ry, 0xFFFFC46B);
            line(g, rx, ry - 4, rx, ry + 4, 0xFFFFC46B);
            String rankHint = "ИНТЕРВАЛ РЯДОВ · " + String.format(java.util.Locale.ROOT, "%.2f", lastDraggedRankSpacing);
            int rankWidth = font.width(rankHint);
            g.fill(rx + 11, ry - 7, rx + 17 + rankWidth, ry + 8, 0xD910141D);
            g.drawString(font, rankHint, rx + 14, ry - 4, 0xFFFFD99A, false);
        }
        double[] depth = formationDepthHandleScreenPoint();
        if (depth != null) {
            int x = (int)Math.round(depth[0]), y = (int)Math.round(depth[1]);
            g.fill(x - 8, y - 8, x + 9, y + 9, 0xE510141D);
            g.renderOutline(x - 8, y - 8, 17, 17, 0xFF78D9E8);
            line(g, x - 4, y, x + 4, y, 0xFF78D9E8);
            line(g, x, y - 4, x, y + 4, 0xFF78D9E8);
            String hint = "ГЛУБИНА · Ctrl+колесо";
            int tw = font.width(hint);
            g.fill(x + 11, y - 7, x + 17 + tw, y + 8, 0xD910141D);
            g.drawString(font, hint, x + 14, y - 4, 0xFFB7F0F4, false);
        }
    }

    private static boolean isExactFormationSlot(double[] resolved, double[] desired) {
        return resolved != null && desired != null
                && Math.abs(resolved[0] - (Math.floor(desired[0]) + 0.5D)) < 1.0e-6D
                && Math.abs(resolved[1] - (Math.floor(desired[1]) + 0.5D)) < 1.0e-6D;
    }

    private void drawFormationRankEdge(GuiGraphics g, double[][] projected,
                                       List<Integer> rank, int color) {
        if (rank == null || rank.size() < 2) return;
        List<Integer> visible = new ArrayList<>();
        for (int index : rank)
            if (index >= 0 && index < projected.length && projected[index] != null
                    && projected[index][2] > 0) visible.add(index);
        visible.sort(Comparator.comparingDouble(index -> projected[index][0]));
        for (int i = 1; i < visible.size(); i++) {
            double[] a = projected[visible.get(i - 1)], b = projected[visible.get(i)];
            line(g, a[0], a[1], b[0], b[1], color);
        }
    }

    /** One Total-War footprint per selected permanent squad, never one per member or per army. */
    private void drawSelectedSquadMarker(GuiGraphics g, int w, int h) {
        if (!showUnitOverlays || minecraft == null || minecraft.level == null) return;
        if (CommandMode.RIG.view == CameraRig.View.HYBRID) {
            for (Map.Entry<String, List<String>> entry : CommandMode.selectedSquadMembers().entrySet())
                drawSquadContour(g, w, h, entry.getKey(), new HashSet<>(entry.getValue()));
            if (CommandMode.selectedCommandIndividualCount() > 1)
                drawSquadContour(g, w, h, "__temporary_selection__", new HashSet<>(CommandMode.selected()));
            return;
        }
        String squadId = selectedPersistentSquadId;
        if (squadId != null && !squadId.isBlank()) {
            drawSquadContour(g, w, h, squadId, new HashSet<>(CommandMode.selected()));
        } else if (CommandMode.selected().size() > 1) {
            drawSquadContour(g, w, h, "__temporary_selection__", new HashSet<>(CommandMode.selected()));
        }
    }

    /** Hovering a member shows one collective contour and one live headcount for the group. */
    private void drawHoveredSquadContour(GuiGraphics g, int w, int h,
                                         net.minecraft.world.phys.HitResult cursorHit) {
        if (!(cursorHit instanceof net.minecraft.world.phys.EntityHitResult entityHit)
                || !(entityHit.getEntity() instanceof LivingEntity living) || !living.isAlive()) return;
        String hoveredId = living.getUUID().toString();

        Set<String> selected = new LinkedHashSet<>(CommandMode.selected());
        if (selected.contains(hoveredId)) {
            if (selected.size() > 1) {
                drawSquadContour(g, w, h, "__temporary_selection__", selected);
                drawSquadCountBadge(g, w, h, selected);
                return;
            }
            SquadCard selectedCard = persistentSquadCards.stream()
                    .filter(value -> !value.temporary() && value.members().contains(hoveredId))
                    .findFirst().orElse(null);
            if (selectedCard != null) {
                Set<String> members = new LinkedHashSet<>(selectedCard.members());
                drawSquadCountBadge(g, w, h, members);
                return;
            }
            drawSquadCountBadge(g, w, h, selected);
            return;
        }

        SquadCard card = persistentSquadCards.stream()
                .filter(value -> !value.temporary() && value.members().contains(hoveredId))
                .findFirst().orElse(null);
        if (card == null) return;
        Set<String> members = new LinkedHashSet<>(card.members());
        drawSquadContour(g, w, h, card.id(), members);
        drawSquadCountBadge(g, w, h, members);
    }

    /** A single count badge is anchored to the live centroid of the whole group. */
    private void drawSquadCountBadge(GuiGraphics g, int w, int h, Set<String> memberIds) {
        if (minecraft == null || minecraft.level == null || memberIds == null || memberIds.isEmpty()) return;
        double x = 0.0D, y = 0.0D, z = 0.0D;
        int count = 0;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && living.isAlive()
                    && memberIds.contains(entity.getUUID().toString())) {
                x += living.getX();
                y += living.getY() + living.getBbHeight() + 0.35D;
                z += living.getZ();
                count++;
            }
        }
        if (count == 0) return;
        double[] point = projectWorld(x / count - CommandMode.cam.x, y / count - CommandMode.cam.y,
                z / count - CommandMode.cam.z, w, h);
        if (point[2] <= 0.0D) return;
        String label = Integer.toString(count);
        int tw = font.width(label), bw = Math.max(22, tw + 12);
        int bx = net.minecraft.util.Mth.clamp((int)Math.round(point[0] - bw * 0.5D), 3, Math.max(3, w - bw - 3));
        int by = net.minecraft.util.Mth.clamp((int)Math.round(point[1] - 19.0D), 3, Math.max(3, h - 17));
        g.fill(bx, by, bx + bw, by + 15, 0xE5101720);
        g.renderOutline(bx, by, bw, 15, 0xFF63D8C2);
        g.drawString(font, label, bx + (bw - tw) / 2, by + 3, 0xFFFFFFFF, false);
    }

    private record SquadGroundPoint(double x, double z) {}

    private static double squadCross(SquadGroundPoint origin, SquadGroundPoint a, SquadGroundPoint b) {
        return (a.x() - origin.x()) * (b.z() - origin.z())
                - (a.z() - origin.z()) * (b.x() - origin.x());
    }

    private static List<SquadGroundPoint> squadHull(List<SquadGroundPoint> points) {
        List<SquadGroundPoint> sorted = points.stream()
                .distinct()
                .sorted(Comparator.comparingDouble(SquadGroundPoint::x)
                        .thenComparingDouble(SquadGroundPoint::z)).toList();
        if (sorted.size() <= 2) return sorted;
        List<SquadGroundPoint> lower = new ArrayList<>();
        for (SquadGroundPoint point : sorted) {
            while (lower.size() >= 2 && squadCross(lower.get(lower.size() - 2),
                    lower.get(lower.size() - 1), point) <= 0) lower.remove(lower.size() - 1);
            lower.add(point);
        }
        List<SquadGroundPoint> upper = new ArrayList<>();
        for (int i = sorted.size() - 1; i >= 0; i--) {
            SquadGroundPoint point = sorted.get(i);
            while (upper.size() >= 2 && squadCross(upper.get(upper.size() - 2),
                    upper.get(upper.size() - 1), point) <= 0) upper.remove(upper.size() - 1);
            upper.add(point);
        }
        lower.remove(lower.size() - 1);
        upper.remove(upper.size() - 1);
        lower.addAll(upper);
        return lower;
    }

    /** Stable high-contrast squad palette: different selected groups remain visually distinct. */
    private static int squadContourColor(String squadId) {
        if ("__temporary_selection__".equals(squadId)) return 0xFF63D8C2;
        int[] palette = {
                0xFFFFD36B, 0xFF78C8FF, 0xFFFF8F87, 0xFFB89BFF,
                0xFF8FE09A, 0xFFFFA85C, 0xFF65D7E8, 0xFFE7A5D8
        };
        return palette[Math.floorMod(squadId == null ? 0 : squadId.hashCode(), palette.length)];
    }

    private void drawSquadContour(GuiGraphics g, int w, int h, String squadId, Set<String> memberIds) {
        List<LivingEntity> members = new ArrayList<>();
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && living.isAlive()
                    && memberIds.contains(entity.getUUID().toString())) members.add(living);
        }
        if (members.isEmpty()) return;
        double cx = 0.0D, cz = 0.0D, ground = 0.0D;
        List<SquadGroundPoint> footprint = new ArrayList<>(members.size() * 4);
        for (LivingEntity member : members) {
            cx += member.getX();
            cz += member.getZ();
            ground += member.getY() + 0.06D;
            double half = Math.max(0.42D, member.getBbWidth() * 0.55D) + 0.48D;
            footprint.add(new SquadGroundPoint(member.getX() - half, member.getZ() - half));
            footprint.add(new SquadGroundPoint(member.getX() - half, member.getZ() + half));
            footprint.add(new SquadGroundPoint(member.getX() + half, member.getZ() - half));
            footprint.add(new SquadGroundPoint(member.getX() + half, member.getZ() + half));
        }
        cx /= members.size();
        cz /= members.size();
        ground /= members.size();
        List<SquadGroundPoint> hull = squadHull(footprint);
        if (hull.isEmpty()) return;
        int color = squadContourColor(squadId);
        double[] center = projectWorld(cx - CommandMode.cam.x, ground - CommandMode.cam.y,
                cz - CommandMode.cam.z, w, h);
        if (center[2] <= 0) return;
        // Rebuild the footprint from live entity positions every render. Project each
        // hull vertex at the height of its nearest loaded member so the frame follows
        // slopes and uneven terrain instead of floating on one squad-wide average Y.
        double previousX = Double.NaN, previousY = Double.NaN;
        for (int i = 0; i <= hull.size(); i++) {
            SquadGroundPoint vertex = hull.get(i % hull.size());
            LivingEntity nearest = null;
            double nearestDistance = Double.POSITIVE_INFINITY;
            for (LivingEntity member : members) {
                double dx = member.getX() - vertex.x();
                double dz = member.getZ() - vertex.z();
                double distance = dx * dx + dz * dz;
                if (distance < nearestDistance) {
                    nearestDistance = distance;
                    nearest = member;
                }
            }
            double edgeY = nearest == null ? ground : nearest.getY() + 0.08D;
            double[] point = projectWorld(vertex.x() - CommandMode.cam.x, edgeY - CommandMode.cam.y,
                    vertex.z() - CommandMode.cam.z, w, h);
            if (point[2] <= 0) {
                previousX = Double.NaN;
                previousY = Double.NaN;
                continue;
            }
            if (Double.isFinite(previousX) && Double.isFinite(previousY)) {
                // Three-layer tactical edge: dark separation, squad identity colour,
                // then a fine luminous inner edge. It remains readable over grass,
                // snow, stone, water and other unit markers without per-unit rings.
                line(g, previousX, previousY, point[0], point[1], 0xF20A1018);
                line(g, previousX, previousY, point[0], point[1], color);
                line(g, previousX, previousY + 1.0D, point[0], point[1] + 1.0D,
                        (color & 0x00FFFFFF) | 0x99000000);
            }
            previousX = point[0];
            previousY = point[1];
        }
        // Tactical formation layer: derive a stable front axis from the average
        // facing of the living members. The perimeter remains the actual ground hull;
        // these marks explain orientation and rank depth without individual unit rings.
        // Front orientation is canonical squad state set by formation deployment,
        // not a mean of combat look vectors (which turn independently while fighting).
        SquadCard squadCard = persistentSquadCards.stream()
                .filter(value -> value.id().equals(squadId)).findFirst().orElse(null);
        // Temporary groups use their last commanded facing, keyed by member UUIDs.
        // Camera orbit and individual combat look controls never rotate the formation.
        double formationYaw = formationYawFor(squadId, memberIds);
        double facingRadians = Math.toRadians(formationYaw);
        double facingX = -Math.sin(facingRadians);
        double facingZ = Math.cos(facingRadians);
        final double fx = facingX, fz = facingZ;
        double minDepth = Double.POSITIVE_INFINITY, maxDepth = Double.NEGATIVE_INFINITY;
        double minSide = Double.POSITIVE_INFINITY, maxSide = Double.NEGATIVE_INFINITY;
        List<double[]> tacticalMembers = new ArrayList<>(members.size());
        for (LivingEntity member : members) {
            double dx = member.getX() - cx, dz = member.getZ() - cz;
            double depth = dx * fx + dz * fz;
            double side = dx * -fz + dz * fx;
            tacticalMembers.add(new double[]{side, depth, member.getY() + 0.10D});
            minDepth = Math.min(minDepth, depth);
            maxDepth = Math.max(maxDepth, depth);
            minSide = Math.min(minSide, side);
            maxSide = Math.max(maxSide, side);
        }
        // Front and rear edges are sampled from the actual outermost rank, not
        // guessed from a rectangular bounding box (important for wedges and circles).
        double rankTolerance = Math.max(0.55D, (maxDepth - minDepth) * 0.10D);
        drawTacticalRankEdge(g, cx, cz, ground, fx, fz, minSide, maxSide,
                tacticalMembers, maxDepth, rankTolerance, w, h, color, true);
        drawTacticalRankEdge(g, cx, cz, ground, fx, fz, minSide, maxSide,
                tacticalMembers, minDepth, rankTolerance, w, h, color, false);
        // Direction chevron at the center of the front rank.
        double frontX = cx + fx * (maxDepth + 0.35D);
        double frontZ = cz + fz * (maxDepth + 0.35D);
        double[] arrowBase = projectWorld(frontX - fx * 0.55D - CommandMode.cam.x,
                ground - CommandMode.cam.y, frontZ - fz * 0.55D - CommandMode.cam.z, w, h);
        double[] arrowTip = projectWorld(frontX + fx * 0.65D - CommandMode.cam.x,
                ground - CommandMode.cam.y, frontZ + fz * 0.65D - CommandMode.cam.z, w, h);
        if (arrowBase[2] > 0 && arrowTip[2] > 0) {
            line(g, arrowBase[0], arrowBase[1], arrowTip[0], arrowTip[1], 0xF20A1018);
            line(g, arrowBase[0], arrowBase[1], arrowTip[0], arrowTip[1], 0xFFF5F1D0);
            double ax = arrowTip[0] - arrowBase[0], ay = arrowTip[1] - arrowBase[1];
            double al = Math.max(1.0D, Math.hypot(ax, ay));
            double ux = ax / al, uy = ay / al;
            line(g, arrowTip[0], arrowTip[1], arrowTip[0] - ux * 5 - uy * 3,
                    arrowTip[1] - uy * 5 + ux * 3, 0xFFF5F1D0);
            line(g, arrowTip[0], arrowTip[1], arrowTip[0] - ux * 5 + uy * 3,
                    arrowTip[1] - uy * 5 - ux * 3, 0xFFF5F1D0);
        }
        // Rank separators are subtle and only appear when the group has real depth.
        if (members.size() >= 6 && maxDepth - minDepth >= 2.0D) {
            drawTacticalRankSeparator(g, cx, cz, ground, fx, fz, tacticalMembers,
                    minDepth + (maxDepth - minDepth) / 3.0D, w, h, color);
            drawTacticalRankSeparator(g, cx, cz, ground, fx, fz, tacticalMembers,
                    minDepth + (maxDepth - minDepth) * 2.0D / 3.0D, w, h, color);
        }
        SquadCard card = squadCard;
        String label = (card != null ? card.name()
                : "__temporary_selection__".equals(squadId) ? "ВРЕМЕННАЯ ГРУППА" : "ОТРЯД")
                + " · " + members.size() + (card == null ? "" : " / " + card.count());
        int labelY = (int) Math.round(center[1] - 14.0D);
        int labelWidth = font.width(label);
        int labelX = (int) Math.round(center[0] - labelWidth * 0.5D);
        g.fill(labelX - 5, labelY - 3, labelX + labelWidth + 5, labelY + 11, 0xE510141D);
        g.renderOutline(labelX - 5, labelY - 3, labelWidth + 10, 14,
                (color & 0x00FFFFFF) | 0xDD000000);
        g.drawCenteredString(font, label, (int) Math.round(center[0]), labelY, color);
    }

    private void drawTacticalRankEdge(GuiGraphics g, double cx, double cz, double ground,
                                      double fx, double fz, double minSide, double maxSide,
                                      List<double[]> members, double depth, double tolerance,
                                      int w, int h, int color, boolean front) {
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY, y = 0.0D;
        int count = 0;
        for (double[] member : members) {
            if (Math.abs(member[1] - depth) > tolerance) continue;
            low = Math.min(low, member[0]);
            high = Math.max(high, member[0]);
            y += member[2];
            count++;
        }
        if (count == 0) return;
        y /= count;
        double offset = front ? 0.22D : -0.22D;
        double x1 = cx - fz * (low - 0.25D) + fx * (depth + offset);
        double z1 = cz + fx * (low - 0.25D) + fz * (depth + offset);
        double x2 = cx - fz * (high + 0.25D) + fx * (depth + offset);
        double z2 = cz + fx * (high + 0.25D) + fz * (depth + offset);
        double[] a = projectWorld(x1 - CommandMode.cam.x, y - CommandMode.cam.y,
                z1 - CommandMode.cam.z, w, h);
        double[] b = projectWorld(x2 - CommandMode.cam.x, y - CommandMode.cam.y,
                z2 - CommandMode.cam.z, w, h);
        if (a[2] <= 0 || b[2] <= 0) return;
        int edge = front ? 0xFFF8F0CF : (color & 0x00FFFFFF) | 0xDD000000;
        line(g, a[0], a[1], b[0], b[1], 0xF20A1018);
        line(g, a[0], a[1], b[0], b[1], edge);
    }

    private void drawTacticalRankSeparator(GuiGraphics g, double cx, double cz, double ground,
                                           double fx, double fz, List<double[]> members,
                                           double depth, int w, int h, int color) {
        double low = Double.POSITIVE_INFINITY, high = Double.NEGATIVE_INFINITY, y = 0.0D;
        int count = 0;
        for (double[] member : members) {
            if (Math.abs(member[1] - depth) > 0.65D) continue;
            low = Math.min(low, member[0]);
            high = Math.max(high, member[0]);
            y += member[2];
            count++;
        }
        if (count < 2 || high - low < 0.8D) return;
        y /= count;
        double x1 = cx - fz * low + fx * depth;
        double z1 = cz + fx * low + fz * depth;
        double x2 = cx - fz * high + fx * depth;
        double z2 = cz + fx * high + fz * depth;
        double[] a = projectWorld(x1 - CommandMode.cam.x, y - CommandMode.cam.y,
                z1 - CommandMode.cam.z, w, h);
        double[] b = projectWorld(x2 - CommandMode.cam.x, y - CommandMode.cam.y,
                z2 - CommandMode.cam.z, w, h);
        if (a[2] <= 0 || b[2] <= 0) return;
        line(g, a[0], a[1], b[0], b[1], 0x990A1018);
        line(g, a[0], a[1], b[0], b[1], (color & 0x00FFFFFF) | 0x77000000);
    }

    /** Draw routes for every commanded unit; selection only changes route emphasis. */
    private void drawCommandTrajectories(GuiGraphics g, int w, int h) {
        if (!showUnitOverlays) return;
        Map<String, List<Vec3>> routes = CommandMode.commandRoutesSnapshot();
        java.util.Set<String> selected = new java.util.HashSet<>(CommandMode.selected());
        int drawn = 0;
        for (Map.Entry<String, List<Vec3>> entry : routes.entrySet()) {
            if (drawn >= 64) break;
            net.minecraft.world.entity.Entity entity = selectedEntity(entry.getKey());
            List<Vec3> route = entry.getValue();
            if (route.isEmpty() || entity == null || !entity.isAlive()) continue;
            double sx = entity.getX(), sy = entity.getY() + 0.12D, sz = entity.getZ();
            boolean focused = selected.contains(entry.getKey());
            int color = entity instanceof TroopEntity
                    ? (focused ? 0xFFFFD36B : 0x887FAEDE)
                    : (focused ? 0xFF72D8FF : 0x886FC2DD);
            for (Vec3 target : route) {
                double targetY = target.y;
                double[] a = projectWorld(sx - CommandMode.cam.x, sy - CommandMode.cam.y,
                        sz - CommandMode.cam.z, w, h);
                double[] b = projectWorld(target.x - CommandMode.cam.x, targetY - CommandMode.cam.y,
                        target.z - CommandMode.cam.z, w, h);
                if (a[2] > 0 && b[2] > 0) {
                    // Dark underlay keeps route legible over grass, snow, roofs and water.
                    line(g, a[0], a[1], b[0], b[1], (color & 0x00FFFFFF) | 0x66000000);
                    double dx = b[0] - a[0], dy = b[1] - a[1], length = Math.max(1.0D, Math.hypot(dx, dy));
                    double ux = dx / length, uy = dy / length;
                    int routeColor = (color & 0x00FFFFFF) | 0x77000000;
                    line(g, b[0], b[1], b[0] - ux * 6 - uy * 2.5, b[1] - uy * 6 + ux * 2.5, routeColor);
                    line(g, b[0], b[1], b[0] - ux * 6 + uy * 2.5, b[1] - uy * 6 - ux * 2.5, routeColor);
                    g.fill((int) b[0] - 2, (int) b[1] - 2, (int) b[0] + 3, (int) b[1] + 3, 0x55101820);
                }
                sx = target.x; sy = targetY + 0.12D; sz = target.z;
            }
            drawn++;
        }
    }

    private void drawTaken(GuiGraphics g, int w, int h) {
        if (!buildOpen || picked == null) return;
        for (BuildGhost.Rect r : taken) outline(g, (int) Math.floor(r.cx()), (int) Math.floor(r.cz()), r.sx(), r.sz(), groundYFor(r.cx(), r.cz()), 0x88BBBBBB, w, h);
    }

    private void drawConstructionTaskHover(GuiGraphics g, net.minecraft.world.phys.HitResult hit,
                                          int mouseX, int mouseY, int screenW, int screenH) {
        CommandMode.ConstructionClearanceMarker task = null;
        String title = null, subtitle = null;
        if (hit instanceof net.minecraft.world.phys.BlockHitResult blockHit
                && blockHit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK) {
            task = CommandMode.clearanceAt(blockHit.getBlockPos());
            if (task != null) {
                title = task.block() + " · препятствие";
                subtitle = task.worker() + " · " + task.role() + " · " + task.progress() + "% · приоритет " + task.priority();
                drawExactBlockTarget(g, blockHit.getBlockPos(), 0xAAFF5148, screenW, screenH);
            }
        } else if (hit instanceof net.minecraft.world.phys.EntityHitResult entityHit
                && entityHit.getEntity() instanceof LivingEntity entity) {
            String physicalUuid = entity.getUUID().toString();
            for (CommandMode.ConstructionClearanceMarker candidate : CommandMode.constructionClearanceMarkers()) {
                if (!candidate.workerUuid().isBlank() && candidate.workerUuid().equals(physicalUuid)) {
                    task = candidate;
                    break;
                }
            }
            if (task != null) {
                title = task.worker() + " · " + task.role();
                subtitle = "Сейчас: " + task.mode() + " · " + task.block() + " · " + task.progress() + "%";
            } else {
                for (CommandMode.ConstructionBuilderMarker builder : CommandMode.constructionBuilderMarkers()) {
                    if (!builder.workerUuid().isBlank() && builder.workerUuid().equals(entity.getUUID().toString())) {
                        title = builder.worker() + " · " + builder.role();
                        subtitle = "Строит · следующий блок: " + (int) builder.targetX() + " "
                                + (int) builder.targetY() + " " + (int) builder.targetZ();
                        break;
                    }
                }
            }
        }
        BlockPos selected = CommandMode.selectedConstructionClearance();
        if (task == null && selected != null) task = CommandMode.clearanceAt(selected);
        if (task != null && title == null) {
            title = task.block() + " · выбранное препятствие";
            subtitle = task.worker() + " · " + task.role() + " · " + task.progress() + "%";
        }
        if (title == null) return;
        int width = Math.min(screenW - 16, Math.max(font.width(title), font.width(subtitle)) + 16);
        int x = Math.max(8, Math.min(screenW - width - 8, mouseX + 14));
        int y = Math.max(28, Math.min(screenH - 42, mouseY + 12));
        g.fill(x, y, x + width, y + 34, 0xE5101720);
        g.renderOutline(x, y, width, 34, 0xCC78D6A5);
        g.drawString(font, font.plainSubstrByWidth(title, width - 12), x + 6, y + 5, 0xFFFFE2A0, false);
        g.drawString(font, font.plainSubstrByWidth(subtitle, width - 12), x + 6, y + 19, 0xFFE6EDF4, false);
        if (task != null) {
            int barW = Math.max(1, width - 12);
            g.fill(x + 6, y + 30, x + 6 + barW, y + 32, 0xFF34404A);
            g.fill(x + 6, y + 30, x + 6 + barW * Mth.clamp(task.progress(), 0, 100) / 100,
                    y + 32, 0xFF55D98A);
        }
    }

    private void drawConstructionGhosts(GuiGraphics g, int w, int h, int mouseX, int mouseY) {
        if (constructionGhosts.isEmpty() || CommandMode.vp == null || minecraft.level == null) return;
        int visible = 0;
        for (ConstructionGhost ghost : constructionGhosts) {
            double[] p = projectWorld(
                    ghost.x() + 0.5 - CommandMode.cam.x,
                    ghost.y() + 0.5 - CommandMode.cam.y,
                    ghost.z() + 0.5 - CommandMode.cam.z, w, h);
            if (p[2] <= 0 || p[2] > 180) continue;
            int x = (int) p[0], y = (int) p[1];
            int size = Math.max(2, Math.min(6, (int) (18 / p[2])));
            g.fill(x - size, y - size, x + size + 1, y + size + 1, 0x6638CFFF);
            g.fill(x - 1, y - 1, x + 2, y + 2, 0xFF9BE8FF);
            if (Math.hypot(mouseX - x, mouseY - y) <= Math.max(8, size + 3)) {
                String label = ghost.block() + " · " + ghost.x() + " " + ghost.y() + " " + ghost.z();
                int tx = Math.min(w - font.width(label) - 8, mouseX + 12), ty = Math.max(28, mouseY + 10);
                g.fill(tx - 3, ty - 2, tx + font.width(label) + 4, ty + 11, 0xDD101820);
                g.drawString(font, label, tx, ty, 0xFF9BE8FF, false);
            }
            visible++;
        }
        if (visible > 0) {
            String label = "Чертёж · недостающих блоков: " + constructionGhosts.size() + " · в кадре: " + visible;
            g.fill(6, height - 34, 6 + font.width(label) + 12, height - 19, 0xCC101018);
            g.drawString(font, label, 12, height - 30, 0xFF9BE8FF, false);
        }
    }

    private void drawWorkAreas(GuiGraphics g, int w, int h) {
        drawWorkSelectionPreview(g, w, h);

        if (CommandMode.vp == null || minecraft.level == null) return;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !CommandMode.SEL.isSelected(entity.getUUID().toString())
                    || !CommandMode.isWorkerEntity(living)) continue;
            String data = CommandMode.workerString(living, "workAreaLabel");
            if (data.isBlank()) continue;
            String[] p = data.split("\\|");
            if (p.length < 6) continue;
            try {
                int x = Integer.parseInt(p[1]), z = Integer.parseInt(p[2]);
                int radius = Math.max(0, Math.min(64, Integer.parseInt(p[3])));
                int level = Integer.parseInt(p[4]), visibility = Integer.parseInt(p[5]);
                int halfX = p.length > 6 ? Math.max(0, Math.min(64, Integer.parseInt(p[6]))) : radius;
                int halfZ = p.length > 7 ? Math.max(0, Math.min(64, Integer.parseInt(p[7]))) : radius;
                if (visibility == 0) continue;
                double y = level > minecraft.level.getMinBuildHeight() && level < minecraft.level.getMaxBuildHeight()
                        ? level + 0.15 : groundYFor(x, z);
                int color = visibility == 1 ? 0x6688CCFF : 0xDD55DFFF;
                outline(g, x, z, Math.max(1, halfX * 2 + 1), Math.max(1, halfZ * 2 + 1), y, color, w, h);
                if (visibility == 2) {
                    double[] center = projectWorld( x - CommandMode.cam.x, y - CommandMode.cam.y, z - CommandMode.cam.z, w, h);
                    if (center[2] > 0) g.drawString(font, p[0] + " · r" + radius, (int) center[0] + 4, (int) center[1] - 8, color, true);
                }
            } catch (NumberFormatException ignored) { }
        }
    }

    private double groundYFor(double x, double z) {
        return minecraft.level.getHeight(
                net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                (int) Math.floor(x), (int) Math.floor(z)) + 0.1D;
    }

    /** Resolve a clicked leaf to the closest log in its connected tree component. */
    private BlockPos nearestTreeLog(BlockPos clicked) {
        if (minecraft == null || minecraft.level == null || clicked == null) return null;
        TreeBounds cached = treeBoundsCache.get(clicked.asLong());
        if (cached != null) return cached.trunk();
        BlockState state = minecraft.level.getBlockState(clicked);
        if (state.is(BlockTags.LOGS)) return clicked.immutable();
        if (!state.is(BlockTags.LEAVES)) return null;
        double best = Double.MAX_VALUE;
        BlockPos nearest = null;
        // A leaf belongs to a nearby trunk; avoid the former 4,335 block scan per cursor frame.
        for (int dy = -3; dy <= 7; dy++) for (int dx = -6; dx <= 6; dx++)
            for (int dz = -6; dz <= 6; dz++) {
                BlockPos candidate = clicked.offset(dx, dy, dz);
                if (!isChunkLoaded(minecraft.level, candidate)
                        || !minecraft.level.getBlockState(candidate).is(BlockTags.LOGS)) continue;
                double distance = dx * dx + dy * dy + dz * dz;
                if (distance < best) { best = distance; nearest = candidate.immutable(); }
            }
        return nearest;
    }

    private TreeBounds treeBounds(BlockPos clicked) {
        if (minecraft == null || minecraft.level == null) return null;
        BlockState hit = minecraft.level.getBlockState(clicked);
        if (!hit.is(BlockTags.LOGS) && !hit.is(BlockTags.LEAVES)) return null;
        if (clicked.equals(cachedTreeOrigin)) return cachedTreeBounds;

        BlockPos seed = clicked.immutable();
        TreeBounds known = treeBoundsCache.get(clicked.asLong());
        if (known != null) {
            cachedTreeOrigin = clicked.immutable();
            cachedTreeBounds = known;
            return known;
        }
        if (hit.is(BlockTags.LEAVES)) {
            double best = Double.MAX_VALUE;
            BlockPos nearest = null;
            for (int dy = -4; dy <= 10; dy++) for (int dx = -8; dx <= 8; dx++)
                for (int dz = -8; dz <= 8; dz++) {
                    BlockPos p = clicked.offset(dx, dy, dz);
                    if (!isChunkLoaded(minecraft.level, p) || !minecraft.level.getBlockState(p).is(BlockTags.LOGS)) continue;
                    double d = dx * dx + dy * dy + dz * dz;
                    if (d < best) { best = d; nearest = p.immutable(); }
                }
            if (nearest == null) { cachedTreeOrigin = clicked.immutable(); cachedTreeBounds = null; return null; }
            seed = nearest;
        }
        TreeBounds byTrunk = treeBoundsCache.get(seed.asLong());
        if (byTrunk != null) {
            treeBoundsCache.put(clicked.asLong(), byTrunk);
            cachedTreeOrigin = clicked.immutable();
            cachedTreeBounds = byTrunk;
            return byTrunk;
        }

        java.util.ArrayDeque<BlockPos> queue = new java.util.ArrayDeque<>();
        java.util.HashSet<Long> seen = new java.util.HashSet<>();
        List<BlockPos> trunkLogs = new ArrayList<>();
        queue.add(seed);
        int minX=seed.getX(), maxX=minX, minY=seed.getY(), maxY=minY, minZ=seed.getZ(), maxZ=minZ;
        int visited=0;
        while (!queue.isEmpty() && visited < 256) {
            BlockPos p = queue.removeFirst();
            long key = p.asLong();
            if (!seen.add(key)) continue;
            if (Math.abs(p.getX()-seed.getX())>8 || Math.abs(p.getZ()-seed.getZ())>8
                    || Math.abs(p.getY()-seed.getY())>24 || !isChunkLoaded(minecraft.level, p)
                    || !minecraft.level.getBlockState(p).is(BlockTags.LOGS)) continue;
            visited++;
            trunkLogs.add(p.immutable());
            minX=Math.min(minX,p.getX()); maxX=Math.max(maxX,p.getX());
            minY=Math.min(minY,p.getY()); maxY=Math.max(maxY,p.getY());
            minZ=Math.min(minZ,p.getZ()); maxZ=Math.max(maxZ,p.getZ());
            for (int dx=-1;dx<=1;dx++) for(int dy=-1;dy<=1;dy++) for(int dz=-1;dz<=1;dz++)
                if(dx!=0||dy!=0||dz!=0) queue.addLast(p.offset(dx,dy,dz).immutable());
        }
        if (visited == 0) return null;

        // Flood only through real, face/edge-connected leaf voxels starting at this
        // trunk component. This avoids scanning a 9x9x9 cube for every log and never
        // includes air, vines, grass or other neighbouring blocks.
        int leafMinX=minX, leafMaxX=maxX, leafMinZ=minZ, leafMaxZ=maxZ, leafMinY=minY, leafMaxY=maxY;
        java.util.ArrayDeque<BlockPos> leafQueue=new java.util.ArrayDeque<>();
        java.util.HashSet<Long> leafSeen=new java.util.HashSet<>();
        for(BlockPos log:trunkLogs)for(int dx=-1;dx<=1;dx++)for(int dy=-1;dy<=1;dy++)for(int dz=-1;dz<=1;dz++){
            if(dx==0&&dy==0&&dz==0)continue;
            BlockPos leaf=log.offset(dx,dy,dz);
            if(Math.abs(leaf.getX()-seed.getX())>12||Math.abs(leaf.getY()-seed.getY())>28
                    ||Math.abs(leaf.getZ()-seed.getZ())>12||!isChunkLoaded(minecraft.level, leaf)
                    ||!minecraft.level.getBlockState(leaf).is(BlockTags.LEAVES))continue;
            if(leafSeen.add(leaf.asLong()))leafQueue.addLast(leaf.immutable());
        }
        while(!leafQueue.isEmpty()&&leafSeen.size()<512){
            BlockPos leaf=leafQueue.removeFirst();
            if(Math.abs(leaf.getX()-seed.getX())>12||Math.abs(leaf.getY()-seed.getY())>28
                    ||Math.abs(leaf.getZ()-seed.getZ())>12)continue;
            leafMinX=Math.min(leafMinX,leaf.getX());leafMaxX=Math.max(leafMaxX,leaf.getX());
            leafMinY=Math.min(leafMinY,leaf.getY());leafMaxY=Math.max(leafMaxY,leaf.getY());
            leafMinZ=Math.min(leafMinZ,leaf.getZ());leafMaxZ=Math.max(leafMaxZ,leaf.getZ());
            for(int dx=-1;dx<=1;dx++)for(int dy=-1;dy<=1;dy++)for(int dz=-1;dz<=1;dz++){
                if(dx==0&&dy==0&&dz==0)continue;
                BlockPos next=leaf.offset(dx,dy,dz);
                if(leafSeen.contains(next.asLong())||Math.abs(next.getX()-seed.getX())>12
                        ||Math.abs(next.getY()-seed.getY())>28||Math.abs(next.getZ()-seed.getZ())>12
                        ||!isChunkLoaded(minecraft.level, next)||!minecraft.level.getBlockState(next).is(BlockTags.LEAVES))continue;
                leafSeen.add(next.asLong());
                if(leafSeen.size()<512)leafQueue.addLast(next.immutable());
            }
        }
        java.util.LinkedHashSet<Long> occupied=new java.util.LinkedHashSet<>();
        for(BlockPos log:trunkLogs)occupied.add(log.asLong());
        occupied.addAll(leafSeen);
        Set<Long> immutableVoxels=Set.copyOf(occupied);
        Set<TreeEdge> edges=buildTreeEdges(immutableVoxels);
        cachedTreeOrigin=clicked.immutable();
        cachedTreeBounds=new TreeBounds(leafMinX,leafMinY,leafMinZ,leafMaxX,leafMaxY,leafMaxZ,
                immutableVoxels,seed.immutable(),edges);
        for(long voxel:occupied)treeBoundsCache.put(voxel,cachedTreeBounds);
        treeBoundsCache.put(seed.asLong(), cachedTreeBounds);
        treeBoundsCache.put(clicked.asLong(), cachedTreeBounds);
        while (treeBoundsCache.size() > 32768) {
            Long eldest = treeBoundsCache.keySet().iterator().next();
            treeBoundsCache.remove(eldest);
        }
        return cachedTreeBounds;
    }

    /** One-shot bounded scan when the user finishes the shared unit-selection rectangle. */
    private List<BlockPos> collectTreesInSelection(Vec3 a, Vec3 b) {
        if (minecraft == null || minecraft.level == null || a == null || b == null) return List.of();
        int minX=(int)Math.floor(Math.min(a.x,b.x)), maxX=(int)Math.floor(Math.max(a.x,b.x));
        int minZ=(int)Math.floor(Math.min(a.z,b.z)), maxZ=(int)Math.floor(Math.max(a.z,b.z));
        long columns=(long)(maxX-minX+1)*(long)(maxZ-minZ+1);
        if (columns > 4096L) {
            if (minecraft.player != null) minecraft.player.displayClientMessage(
                    Component.literal("Лесная область слишком велика: максимум 64×64 блока"), true);
            return List.of();
        }
        LinkedHashMap<Long,BlockPos> found=new LinkedHashMap<>();
        for(int x=minX;x<=maxX;x++) for(int z=minZ;z<=maxZ;z++) {
            int top=minecraft.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z)-1;
            BlockPos candidate=new BlockPos(x,top,z);
            if(!isChunkLoaded(minecraft.level, candidate) || !minecraft.level.getBlockState(candidate).is(BlockTags.LOGS)) continue;
            TreeBounds tree=treeBounds(candidate);
            if(tree!=null) found.putIfAbsent(tree.trunk().asLong(),tree.trunk());
            if(found.size()>=48) break;
        }
        return List.copyOf(found.values());
    }

    private void drawWorkSelectionPreview(GuiGraphics g, int w, int h) {
        treeRenderBudget = 1200;
        if (workMode < 0 || minecraft == null || minecraft.level == null) return;
        if (workAreaDrag) {
            Vec3 a=CommandMode.groundAt(minecraft,worldX(dragX),worldY(dragY));
            Vec3 b=CommandMode.groundAt(minecraft,worldX(mx),worldY(my));
            if(a!=null&&b!=null) {
                int cx=(int)Math.floor((a.x+b.x)*0.5D), cz=(int)Math.floor((a.z+b.z)*0.5D);
                int halfX=Math.min(64,(int)Math.ceil(Math.abs(b.x-a.x)*0.5D));
                int halfZ=Math.min(64,(int)Math.ceil(Math.abs(b.z-a.z)*0.5D));
                int sx=halfX*2+1, sz=halfZ*2+1;
                double y=Math.floor((a.y+b.y)*0.5D)+0.18D;
                int color=workMode==8?0xFFFF6655:workMode==0?0xFF70DFA0:0xFFFFD36B;
                // Forestry reuses the exact same screen-space drag frame as unit selection.
                // Do not add a second world-space rectangle around the trees.
                if(workMode!=0) outline(g,cx,cz,sx,sz,y,color,w,h);
                if(workMode==0) {
                    for(TreeBounds tree:selectedTreeBounds.values()) drawTreeBounds(g,tree,w,h);
                }
                double[] center=projectWorld(cx-CommandMode.cam.x,y-CommandMode.cam.y,cz-CommandMode.cam.z,w,h);
                if(center[2]>0)g.drawString(font,WORK_LABELS[workMode]+" · "+sx+"×"+sz,
                        (int)center[0]+6,(int)center[1]-12,color,true);
            }
        } else if (workCornerA != null) {
            int color=0xFF79C8E8;
            BlockPos a=workCornerA, b=workCornerB==null
                    ? CommandMode.blockAt(minecraft,worldX(mx),worldY(my)) : workCornerB;
            if(b==null)b=a;
            int minX=Math.min(a.getX(),b.getX()),maxX=Math.max(a.getX(),b.getX());
            int minZ=Math.min(a.getZ(),b.getZ()),maxZ=Math.max(a.getZ(),b.getZ());
            int sx=maxX-minX+1,sz=maxZ-minZ+1;
            int minY=workBoxMinY,maxY=workBoxMaxY;
            double[][] corners={{minX,minY,minZ},{maxX+1,minY,minZ},{maxX+1,minY,maxZ+1},{minX,minY,maxZ+1},
                    {minX,maxY+1,minZ},{maxX+1,maxY+1,minZ},{maxX+1,maxY+1,maxZ+1},{minX,maxY+1,maxZ+1}};
            int[][] edges={{0,1},{1,2},{2,3},{3,0},{4,5},{5,6},{6,7},{7,4},{0,4},{1,5},{2,6},{3,7}};
            double[][] projected=new double[8][];
            for(int i=0;i<8;i++)projected[i]=projectWorld(corners[i][0]-CommandMode.cam.x,
                    corners[i][1]-CommandMode.cam.y,corners[i][2]-CommandMode.cam.z,w,h);
            for(int[] edge:edges)if(projected[edge[0]][2]>0&&projected[edge[1]][2]>0)
                line(g,projected[edge[0]][0],projected[edge[0]][1],projected[edge[1]][0],projected[edge[1]][1],color);
            double[] label=projectWorld(minX-CommandMode.cam.x,maxY+1-CommandMode.cam.y,minZ-CommandMode.cam.z,w,h);
            String summary="Область "+sx+"×"+sz+" · Y "+minY+"…"+maxY
                    +(workCornerB==null?" · выберите второй угол":" · колёсико: верх · Shift+колёсико: низ · Enter");
            if(label[2]>0)g.drawString(font,font.plainSubstrByWidth(summary,Math.max(80,w-24)),
                    (int)label[0]+5,(int)label[1]-12,color,true);
        } else if (workMode==0) {
            for(TreeBounds selectedTree:selectedTreeBounds.values())drawTreeBounds(g,selectedTree,w,h);
            BlockPos hit=CommandMode.blockAt(minecraft,worldX(mx),worldY(my));
            if(hit!=null) {
                TreeBounds tree=treeBounds(hit);
                if(tree!=null&&!selectedTreeSeeds.containsKey(tree.trunk().asLong())) drawTreeBounds(g,tree,w,h);
            }
            if(!selectedTreeSeeds.isEmpty()&&minecraft.player!=null){
                String label="Выбрано деревьев: "+selectedTreeSeeds.size()+" · Enter: назначить";
                g.drawString(font,label,8,h-28,0xFF9BE8B7,true);
            }
        } else if (workMode==8) {
            BlockPos hit=CommandMode.blockAt(minecraft,worldX(mx),worldY(my));
            if(hit!=null) drawExactBlockTarget(g,hit,0xFFFF6655,w,h);
        } else if (workMode > 0) {
            BlockPos hit=CommandMode.blockAt(minecraft,worldX(mx),worldY(my));
            if(hit!=null) drawExactBlockTarget(g,hit,0xFFFFD36B,w,h);
        }
    }

    /** Build only the true outer edges of the union of occupied log/leaf cubes. */
    private Set<TreeEdge> buildTreeEdges(Set<Long> voxels) {
        Map<TreeFaceEdge,Integer> faceEdges=new HashMap<>();
        int[][] neighbors={{0,-1,0},{0,1,0},{0,0,-1},{0,0,1},{-1,0,0},{1,0,0}};
        int[][][] faces={
            {{0,0,0},{1,0,0},{1,0,1},{0,0,1}},{{0,1,0},{1,1,0},{1,1,1},{0,1,1}},
            {{0,0,0},{1,0,0},{1,1,0},{0,1,0}},{{0,0,1},{1,0,1},{1,1,1},{0,1,1}},
            {{0,0,0},{0,0,1},{0,1,1},{0,1,0}},{{1,0,0},{1,0,1},{1,1,1},{1,1,0}}
        };
        int[] planeAxis={1,1,2,2,0,0};
        for(long packed:voxels){
            BlockPos p=BlockPos.of(packed);
            for(int side=0;side<6;side++){
                if(voxels.contains(p.offset(neighbors[side][0],neighbors[side][1],neighbors[side][2]).asLong()))continue;
                int plane=switch(planeAxis[side]){
                    case 0 -> p.getX()+(side==5?1:0);
                    case 1 -> p.getY()+(side==1?1:0);
                    default -> p.getZ()+(side==3?1:0);
                };
                long[] corners=new long[4];
                for(int i=0;i<4;i++){
                    int[] c=faces[side][i];
                    corners[i]=BlockPos.asLong(p.getX()+c[0],p.getY()+c[1],p.getZ()+c[2]);
                }
                for(int i=0;i<4;i++){
                    long a=corners[i],b=corners[(i+1)&3];
                    if(a>b){long t=a;a=b;b=t;}
                    faceEdges.merge(new TreeFaceEdge(a,b,planeAxis[side],plane),1,Integer::sum);
                }
            }
        }
        Map<TreeLine,java.util.TreeSet<Integer>> lines=new HashMap<>();
        for(var entry:faceEdges.entrySet()){
            if((entry.getValue()&1)==0)continue;
            BlockPos a=BlockPos.of(entry.getKey().a()),b=BlockPos.of(entry.getKey().b());
            int axis=a.getX()!=b.getX()?0:a.getY()!=b.getY()?1:2;
            int from=axis==0?Math.min(a.getX(),b.getX()):axis==1?Math.min(a.getY(),b.getY()):Math.min(a.getZ(),b.getZ());
            int fixedA=axis==0?a.getY():axis==1?a.getX():a.getX();
            int fixedB=axis==0?a.getZ():axis==1?a.getZ():a.getY();
            lines.computeIfAbsent(new TreeLine(axis,fixedA,fixedB),k->new java.util.TreeSet<>()).add(from);
        }
        Set<TreeEdge> merged=new java.util.LinkedHashSet<>();
        for(var entry:lines.entrySet()){
            TreeLine line=entry.getKey();
            int runStart=Integer.MIN_VALUE,previous=Integer.MIN_VALUE;
            for(int value:entry.getValue()){
                if(runStart==Integer.MIN_VALUE){runStart=previous=value;continue;}
                if(value==previous+1){previous=value;continue;}
                merged.add(treeEdge(line,runStart,previous+1));runStart=previous=value;
            }
            if(runStart!=Integer.MIN_VALUE)merged.add(treeEdge(line,runStart,previous+1));
        }
        return Set.copyOf(merged);
    }

    private TreeEdge treeEdge(TreeLine line,int from,int to){
        long a,b;
        if(line.axis()==0){a=BlockPos.asLong(from,line.fixedA(),line.fixedB());b=BlockPos.asLong(to,line.fixedA(),line.fixedB());}
        else if(line.axis()==1){a=BlockPos.asLong(line.fixedA(),from,line.fixedB());b=BlockPos.asLong(line.fixedA(),to,line.fixedB());}
        else {a=BlockPos.asLong(line.fixedA(),line.fixedB(),from);b=BlockPos.asLong(line.fixedA(),line.fixedB(),to);}
        return new TreeEdge(a,b);
    }

    /** Render cached true block contours. Only endpoints are projected; no per-frame voxel scan. */
    private void drawTreeBounds(GuiGraphics g,TreeBounds tree,int w,int h){
        if(tree==null||tree.edges().isEmpty()||treeRenderBudget<=0)return;
        Map<Long,double[]> points=new HashMap<>();
        int inspected=0;
        for(TreeEdge edge:tree.edges()){
            if(treeRenderBudget<=0||inspected++>=2400)break;
            double[] a=points.computeIfAbsent(edge.a(),key->{
                BlockPos p=BlockPos.of(key);
                return projectWorld(p.getX()-CommandMode.cam.x,p.getY()-CommandMode.cam.y,
                        p.getZ()-CommandMode.cam.z,w,h);
            });
            double[] b=points.computeIfAbsent(edge.b(),key->{
                BlockPos p=BlockPos.of(key);
                return projectWorld(p.getX()-CommandMode.cam.x,p.getY()-CommandMode.cam.y,
                        p.getZ()-CommandMode.cam.z,w,h);
            });
            if(a[2]>0&&b[2]>0){
                line(g,a[0],a[1],b[0],b[1],0x662D744B);
                line(g,a[0],a[1],b[0],b[1],0xD58FE7A8);
                treeRenderBudget--;
            }
        }
    }

    private void drawWorkToolGlyph(GuiGraphics g, int x, int y, int mode, int color) {
        String icon = switch (mode) {
            case 0 -> "axe";
            case 1, 2 -> "pickaxe";
            case 3, 4, 8 -> "shovel";
            default -> null;
        };
        if (icon != null) {
            ResourceLocation texture = actionIcon(icon);
            if (texture != null) {
                drawActionIcon(g, icon, x, y, 16, 16);
                return;
            }
        }
        net.minecraft.world.item.Item tool = switch (mode) {
            case 0 -> net.minecraft.world.item.Items.IRON_AXE;
            case 1, 2, 8 -> net.minecraft.world.item.Items.IRON_PICKAXE;
            case 3, 4 -> net.minecraft.world.item.Items.IRON_SHOVEL;
            case 5 -> net.minecraft.world.item.Items.IRON_HOE;
            case 6 -> net.minecraft.world.item.Items.GLASS_BOTTLE;
            case 7 -> net.minecraft.world.item.Items.SHEARS;
            default -> net.minecraft.world.item.Items.IRON_SHOVEL;
        };
        g.renderItem(new ItemStack(tool), x, y);
    }

    private void drawWorkPalette(GuiGraphics g) {
        if(!workPaletteOpen)return;
        int x=workPaletteX(),y=workPaletteY();
        g.fill(x,y,x+288,y+116,0xF00A0D14);
        g.renderOutline(x,y,288,116,0xFFE6C068);
        g.drawString(font,"Рабочие задачи",x+9,y+8,0xFFFFD36B,false);
        for(int i=0;i<WORK_LABELS.length;i++){
            int bx=x+8+(i%3)*90,by=y+30+(i/3)*26;
            boolean active=workMode==i;
            g.fill(bx,by,bx+84,by+22,active?0xFFE6C068:0xFF202938);
            g.renderOutline(bx,by,84,22,active?0xFFFFE6A0:0xFF68758A);
            int glyphColor=active?0xFF111318:(i==0?0xFF78E0A0:i==8?0xFFFF7068:0xFFFFD36B);
            String toolIcon = switch (i) {
                case 0 -> "axe";
                case 1, 2 -> "pickaxe";
                case 3, 4, 8 -> "shovel";
                default -> null;
            };
            ResourceLocation toolTexture = actionIcon(toolIcon);
            if (toolTexture != null) {
                drawActionIcon(g, toolIcon, bx + 4, by + 3, 16, 16);
            } else {
                drawWorkToolGlyph(g,bx+5,by+4,i,glyphColor);
            }
            String label=font.plainSubstrByWidth(WORK_LABELS[i],62);
            g.drawString(font,label,bx+24,by+7,active?0xFF111318:0xFFEADCB8,false);
        }
    }

    private void outline(GuiGraphics g, int cx, int cz, int sx, int sz, double y, int color, int w, int h) {
        double[][] cs = BuildGhost.corners(cx, cz, sx, sz);
        double[][] pr = new double[4][];
        for (int i = 0; i < 4; i++) {
            pr[i] = projectWorld( cs[i][0] - CommandMode.cam.x, y - CommandMode.cam.y, cs[i][1] - CommandMode.cam.z, w, h);
            if (pr[i][2] <= 0) return;
        }
        for (int i = 0; i < 4; i++) line(g, pr[i][0], pr[i][1], pr[(i + 1) % 4][0], pr[(i + 1) % 4][1], color);
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BlockState applyGhostProperty(BlockState state,
            net.minecraft.world.level.block.state.properties.Property property, String value) {
        java.util.Optional parsed = property.getValue(value);
        return parsed.isPresent() ? state.setValue(property, (Comparable) parsed.get()) : state;
    }

    private void drawGhost(GuiGraphics g, int mxi, int myi, int w, int h) {
        ghostAt = null;
        CommandMode.setConstructionGhost(List.of(), true);
        if (picked == null || overPanel(mxi, myi)) return;
        Vec3 gp = CommandMode.groundAt(minecraft, worldX(mxi), worldY(myi));
        if (gp == null) return;
        int sx = (ghostRotation & 1) == 0 ? picked.sx() : picked.sz();
        int sz = (ghostRotation & 1) == 0 ? picked.sz() : picked.sx();
        ghostAt = BuildGhost.snap(gp.x, gp.z);
        ghostMsg = BuildGhost.check(new BuildGhost.Def(picked.id(), picked.name(), picked.category(), sx, sz,
                picked.cost(), picked.desc()), ghostAt[0], ghostAt[1], colX, colZ, taken, stock);
        String miss = BuildGhost.missing(picked, stock);
        int color = !ghostMsg.isEmpty() ? 0xFFFF5555 : miss.isEmpty() ? 0xFF55FF55 : 0xFFFFDD55;
        // The ray supplies the horizontal anchor only. The authoritative construction
        // anchor is the heightmap at the footprint centre (BuildControl.place uses the
        // same rule); using the hit Y here made previews drift on slopes and in tilted
        // camera modes, then the server placed the building at a different elevation.
        BlockPos anchorProbe = new BlockPos(ghostAt[0], 64, ghostAt[1]);
        if (!isChunkLoaded(minecraft.level, anchorProbe)) {
            ghostMsg = "Чанк площадки ещё не загружен";
            CommandMode.setConstructionGhost(List.of(), false);
            return;
        }
        int groundY = minecraft.level.getHeight(
                net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                ghostAt[0], ghostAt[1]);
        int baseY = Math.max(minecraft.level.getMinBuildHeight() + 1,
                groundY - 1 + Math.max(-64, Math.min(64, ghostHeight)));
        outline(g, ghostAt[0], ghostAt[1], sx, sz, baseY + 1.02D, color, w, h);
        int originX = ghostAt[0] - sx / 2, originZ = ghostAt[1] - sz / 2;
        int visible = 0, obstruction = 0;
        List<CommandMode.BuildGhostBlock> worldGhost = new ArrayList<>();
        if (!previewBlocks.isEmpty() && minecraft.level != null) {
            int budget = previewBlocks.size();
            for (int i = 0; i < budget; i++) {
                PreviewBlock block = previewBlocks.get(i);
                int wx = originX + block.x(), wy = (int) Math.floor(baseY) + block.y(), wz = originZ + block.z();
                BlockPos pos = new BlockPos(wx, wy, wz);
                Block blockType = ForgeRegistries.BLOCKS.getValue(ResourceLocation.tryParse(block.block()));
                String missingBlockId = blockType == null && !block.empty() ? block.block() : "";
                // A missing optional mod must remain visible in the preview. Barrier is used
                // only as a local wireframe carrier; the unresolved registry ID is retained
                // separately and is never sent to the server as a placement state.
                BlockState ghostState = blockType == null
                        ? Blocks.BARRIER.defaultBlockState() : blockType.defaultBlockState();
                for (var property : block.properties().entrySet()) {
                    net.minecraft.world.level.block.state.properties.Property<?> stateProperty =
                            ghostState.getBlock().getStateDefinition().getProperty(property.getKey());
                    if (stateProperty != null)
                        ghostState = applyGhostProperty(ghostState, stateProperty, property.getValue());
                }

                boolean loaded = isChunkLoaded(minecraft.level, pos);
                // Empty voxels visualize intentional room/arch/window voids; they are not
                // placement instructions and never count as terrain obstructions.
                boolean blocked = !loaded && !block.empty();
                if (loaded && !block.empty()) {
                    BlockState existing = minecraft.level.getBlockState(pos);
                    boolean exactMatch = existing.equals(ghostState);
                    boolean clear = existing.isAir() || existing.canBeReplaced()
                            || existing.is(BlockTags.LEAVES) || existing.is(BlockTags.DIRT)
                            || existing.is(BlockTags.SAND) || existing.is(BlockTags.BASE_STONE_OVERWORLD)
                            || existing.is(Blocks.GRAVEL) || existing.is(Blocks.SNOW);
                    // Same registry ID is not enough: facing, half, axis, waterlogged and every
                    // other BlockState property must match before the cell is considered complete.
                    blocked = !exactMatch && !clear;

                    if (!blocked && !exactMatch) {
                        var collision = ghostState.getCollisionShape(minecraft.level, pos);
                        if (!collision.isEmpty()) {
                            for (AABB localBox : collision.toAabbs()) {
                                AABB worldBox = localBox.move(pos);
                                boolean occupied = !minecraft.level.getEntities((net.minecraft.world.entity.Entity) null, worldBox,
                                        entity -> entity.isAlive() && !entity.isSpectator()).isEmpty();
                                if (occupied) {
                                    blocked = true;
                                    break;
                                }
                            }
                        }
                    }
                }
                if (blocked) obstruction++;
                worldGhost.add(new CommandMode.BuildGhostBlock(pos.immutable(), ghostState, blocked || !missingBlockId.isEmpty(), block.empty(), missingBlockId));
                int outlineRgb = blocked ? ghostInvalidRgb : ghostValidRgb;
                drawExactBlockTarget(g, pos, ((Math.max(32, ghostAlpha) & 255) << 24) | outlineRgb, w, h);
                visible++;
            }
        }
        CommandMode.setConstructionAppearance(ghostAlpha, ghostValidRgb, ghostInvalidRgb);
        CommandMode.setConstructionGhost(worldGhost, obstruction == 0 && ghostMsg.isEmpty());
        if (obstruction > 0) ghostMsg = "Препятствий в видимой части схемы: " + obstruction;
        if (previewBlocks.size() > 8192) previewError = "Объём предпросмотра ограничен транспортным лимитом";
        if (ghostMsg.isEmpty() && !miss.isEmpty()) ghostMsg = "Не хватает ресурсов: " + miss;
        String label = picked.name() + " " + sx + "×" + sz + "×" + previewSy;
        String sub = !ghostMsg.isEmpty() ? ghostMsg
                : instantBuild ? "МГНОВЕННО (админ)" : "NPC построят физически · " + visible + " блоков в предпросмотре";
        int tx = Math.min(w - font.width(label) - 8, mxi + 14), ty = Math.max(24, myi + 10);
        g.fill(tx - 3, ty - 2, tx + Math.max(font.width(label), font.width(sub)) + 4, ty + 21, 0xCC101018);
        g.drawString(font, label, tx, ty, 0xFFFFFFFF, false);
        g.drawString(font, sub, tx, ty + 10, color, false);
        if (!previewError.isBlank()) g.drawString(font, font.plainSubstrByWidth(previewError, w - 16), 8, h - 44, 0xFFFFAA55, false);
    }

    /** Compact bottom unit frames share the exact canonical UUID selection used by world picking and orders. */
    private void drawSelection(GuiGraphics g, int h) {
        Minecraft mc = minecraft;
        if (mc == null || mc.level == null) return;
        List<String> selected = CommandMode.selected();
        if (selected.isEmpty()) return;

        Map<String, LivingEntity> visible = new HashMap<>();
        for (net.minecraft.world.entity.Entity entity : mc.level.entitiesForRendering()) {
            if (entity instanceof LivingEntity living && living.isAlive())
                visible.put(entity.getUUID().toString(), living);
        }
        if (mc.player != null && mc.player.isAlive())
            visible.put(mc.player.getUUID().toString(), mc.player);

        final int cardW = 82, cardH = 42, gap = 4, left = 8;
        int maxCards = Math.max(1, (mc.getWindow().getGuiScaledWidth() - left * 2 + gap) / (cardW + gap));
        int shown = Math.min(Math.min(selected.size(), 12), maxCards);
        int totalW = shown * cardW + Math.max(0, shown - 1) * gap;
        int x = Math.max(left, (mc.getWindow().getGuiScaledWidth() - totalW) / 2);
        int y = h - cardH - 8;

        int moraleSum = 0, moraleCount = 0;
        for (String id : selected) {
            LivingEntity selectedEntity = visible.get(id);
            if (selectedEntity instanceof Mob)
                dev.worldforge.people.mc.client.ClientProfileCache.request(selectedEntity.getUUID());
        }
        for (int i = 0; i < shown; i++) {
            String id = selected.get(i);
            LivingEntity entity = visible.get(id);
            int bx = x + i * (cardW + gap);
            boolean present = entity != null;
            g.fill(bx, y, bx + cardW, y + cardH, present ? 0xDD111923 : 0xAA3A2020);
            g.renderOutline(bx, y, cardW, cardH, present ? 0xFFB58A45 : 0xFF8A4545);
            String kind;
            String name;
            if (!present) {
                kind = "Нет связи";
                name = id.length() > 8 ? id.substring(0, 8) : id;
            } else if (entity == mc.player) {
                kind = "Персонаж";
                name = "Вы";
            } else if (entity instanceof TroopEntity troop) {
                kind = "Военный";
                name = troop.def() != null ? troop.def().name() : troop.unitId();
                moraleSum += troop.moralePct();
                moraleCount++;
            } else {
                String registryId = String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()));
                if ("wf_people:npc".equals(registryId)) kind = "NPC";
                else if ("wf_settle:worker".equals(registryId)) kind = "Рабочий";
                else kind = "Союзник";
                name = entity.getName().getString();
            }
            g.drawString(font, font.plainSubstrByWidth(kind, cardW - 8), bx + 4, y + 4,
                    present ? 0xFFE6C875 : 0xFFFF8888, false);
            g.drawString(font, font.plainSubstrByWidth(name, cardW - 8), bx + 4, y + 15,
                    0xFFF0F0F0, false);
            if (present) {
                if (entity instanceof Mob) {
                    Map<String, Object> profile = dev.worldforge.people.mc.client.ClientProfileCache.get(entity.getUUID());
                    String profession = dev.worldforge.people.mc.client.ClientProfileCache.text(entity.getUUID(), "profession");
                    Object level = profile.get("level");
                    String detail = profession.isBlank() ? "" : profession;
                    if (level instanceof Number number) detail += (detail.isBlank() ? "" : " · ") + "ур. " + number.intValue();
                    if (!detail.isBlank())
                        g.drawString(font, font.plainSubstrByWidth(detail, cardW - 8), bx + 4, y + 25, 0xFF9FC7E8, false);
                }
                float health = entity.getMaxHealth() <= 0 ? 0
                        : Mth.clamp(entity.getHealth() / entity.getMaxHealth(), 0.0F, 1.0F);
                g.fill(bx + 4, y + 36, bx + cardW - 4, y + 40, 0xFF3A3030);
                g.fill(bx + 4, y + 36, bx + 4 + Math.round((cardW - 8) * health), y + 40,
                        health > 0.5F ? 0xFF65B875 : health > 0.2F ? 0xFFD5A34B : 0xFFD65A55);
            } else {
                g.drawString(font, "Не загружен", bx + 4, y + 30, 0xFFFF8888, false);
            }
        }
        if (selected.size() > shown) {
            String overflow = "+" + (selected.size() - shown);
            int bx = x + shown * (cardW + gap);
            g.fill(bx, y, bx + 34, y + cardH, 0xDD111923);
            g.renderOutline(bx, y, 34, cardH, 0xFFB58A45);
            g.drawString(font, overflow, bx + 5, y + 16, 0xFFE6C875, false);
        }
        if (moraleCount > 0) {
            String morale = "Мораль " + (moraleSum / moraleCount) + "%";
            int tx = mc.getWindow().getGuiScaledWidth() - font.width(morale) - 10;
            g.drawString(font, morale, tx, y - 11, 0xFFE6C875, false);
        }
    }

    private void drawBuildPanel(GuiGraphics g, int mxi, int myi) {
        int x = panelX(), y = panelY(), pw = panelW(), ph = panelH();
        drawConceptWindow(g, "tools");
        if (!embeddedInMaqan) {
            g.fill(x, y, x + pw, y + ph, 0xDD101018);
            g.fill(x, y, x + pw, y + 1, 0xFF6A5A30);
        }
        g.enableScissor(x + 8, y + 26, x + pw - 8, y + ph - 8);
        g.drawString(font, buildError.isEmpty() ? "Стройка: " + (colName.isEmpty() ? "…" : colName) : buildError, x + 6, y + 5, buildError.isEmpty() ? 0xFFE6C875 : 0xFFFF8888, false);
        if(buildError.isEmpty())g.drawString(font,"ЛКМ — площадка · R — поворот · колесо — высота",x+6,y+26,0xFF9DB7C8,false);
        if (picked != null) {
            String rotation = "Поворот " + (ghostRotation * 90) + "°";
            g.drawString(font, rotation, x + 8, y + 39, 0xFFE6C875, false);
            g.drawString(font, "Высота " + (ghostHeight >= 0 ? "+" : "") + ghostHeight, x + 92, y + 39, 0xFF9DB7C8, false);
            String appearance = "Прозр. " + ghostAlpha + " · O смена · C цвет " + (ghostPalette + 1);
            g.drawString(font, font.plainSubstrByWidth(appearance, pw - 16), x + 8, y + 51, 0xFF9DB7C8, false);
            if (canInstantBuild) {
                String mode = instantBuild ? "Мгновенно: ВКЛ" : "Мгновенно: выкл";
                g.fill(x + pw - 116, y + 27, x + pw - 8, y + 40, instantBuild ? 0xFF7A3C28 : 0xFF263C2E);
                g.drawString(font, mode, x + pw - 112, y + 29, 0xFFFFFFFF, false);
            }
        }
        if (!buildError.isEmpty()) { g.disableScissor(); return; }
        StringBuilder st = new StringBuilder();
        for (var e : new TreeMap<>(stock).entrySet()) if (e.getValue() > 0 && st.length() < 60) st.append(st.length() > 0 ? " " : "").append(RES.getOrDefault(e.getKey(), e.getKey())).append(' ').append(e.getValue());
        String stockLine=(st.length()==0?"Склад пуст":st.toString())+" · Строители: "+builderCount+" (профи: "+builderSpecialists+")";
        g.drawString(font,font.plainSubstrByWidth(stockLine,pw-12),x+6,y+16,0xFFAAAAAA,false);
        int px = x + 6, cy = y + 40, cx = px, row = 0;
        List<String> chips = new ArrayList<>();
        chips.add("");
        chips.addAll(categories());
        for (String c : chips) {
            String label = c.isEmpty() ? "Все" : catName(c);
            int cw = font.width(label) + 8;
            if (cx + cw > x + pw - 4) { cx = px; row++; }
            int yy = cy + row * 12;
            boolean on = c.equals(cat);
            g.fill(cx, yy, cx + cw, yy + 11, on ? 0xFF3A5A2A : 0xFF22222E);
            g.drawString(font, label, cx + 4, yy + 2, on ? 0xFFDDFFCC : 0xFFBBBBBB, false);
            cx += cw + 3;
        }
        int listY = buildListY();
        List<BuildGhost.Def> vis = visibleDefs();
        int fit = rowsFit();
        BuildGhost.Def hover = null;
        for (int i = 0; i < fit && i + scroll < vis.size(); i++) {
            BuildGhost.Def d = vis.get(i + scroll);
            int yy = listY + i * ROW;
            boolean over = mxi >= x && mxi < x + pw && myi >= yy && myi < yy + ROW;
            if (over) hover = d;
            boolean on = picked != null && picked.id().equals(d.id());
            if (on || over) g.fill(x + 3, yy, x + pw - 3, yy + ROW, on ? 0xFF3A5A2A : 0x66444466);
            boolean afford = BuildGhost.missing(d, stock).isEmpty();
            g.drawString(font, font.plainSubstrByWidth(d.name(), pw - 50), x + 6, yy + 2, afford ? 0xFFE8E8E8 : 0xFFB0A080, false);
            String sz = d.sx() + "×" + d.sz();
            g.drawString(font, sz, x + pw - 6 - font.width(sz), yy + 2, 0xFF888899, false);
        }
        BuildGhost.Def info = hover != null ? hover : picked;
        if(!constructionProgress.isEmpty()){
            Map<String,Object> current=constructionProgress.get(0);
            String progressText=String.valueOf(current.getOrDefault("name","Стройка"))+" "
                    +current.getOrDefault("percent",0)+"% · "+current.getOrDefault("placed",0)+"/"+current.getOrDefault("total",0)
                    +" блоков · бригада "+current.getOrDefault("builders",0);
            g.drawString(font,font.plainSubstrByWidth(progressText,pw-12),x+6,y+ph-24,0xFF9FD3A4,false);
            Object wait=current.get("wait");
            if(wait instanceof String value&&!value.isBlank())
                g.drawString(font,font.plainSubstrByWidth("Материал: "+value,pw-12),x+6,y+ph-12,0xFFE6C875,false);
        } else if (info != null) {
            StringBuilder c = new StringBuilder("Цена: ");
            for (var e : info.cost().entrySet()) c.append(RES.getOrDefault(e.getKey(), e.getKey())).append(' ').append(e.getValue()).append("  ");
            g.drawString(font, font.plainSubstrByWidth(c.toString(), pw - 12), x + 6, y + ph - 12, 0xFFE6C875, false);
        }
        g.disableScissor();
    }
}
