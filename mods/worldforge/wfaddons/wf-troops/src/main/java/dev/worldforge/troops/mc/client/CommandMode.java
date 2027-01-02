package dev.worldforge.troops.mc.client;

import com.mojang.blaze3d.platform.InputConstants;
import dev.worldforge.mod.client.ClientViews;
import dev.worldforge.mod.client.PlatformWorkspaceBridge;
import dev.worldforge.troops.CameraRig;
import dev.worldforge.troops.Projection;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.UnitSelection;
import dev.worldforge.troops.mc.OrderPacket;
import dev.worldforge.troops.mc.TroopEntity;
import dev.worldforge.troops.mc.TroopsMod;
import net.minecraft.client.CameraType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.phys.AABB;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.LevelRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.InputEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderGuiOverlayEvent;
import net.minecraftforge.client.event.RenderHandEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.gui.overlay.VanillaGuiOverlay;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.lwjgl.glfw.GLFW;

import java.util.ArrayList;
import java.util.List;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.prefs.Preferences;
import java.util.prefs.BackingStoreException;

/**
 * Командный режим (R): камера отвязывается от игрока и летает над миром как в стратегии (вид «Сверху» и «Тактика»; Tab - переключить),
 * курсор свободен. Ввод и интерфейс - в {@link CommandScreen} (экран перехватывает клавиши, и игра не машет предметами и не ходит).
 * Здесь: клавиша входа, камера-сущность, матрицы для выбора мышкой, служебные события.
 */
@Mod.EventBusSubscriber(modid = TroopsMod.MOD_ID, value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class CommandMode {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level,
                                         net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    private CommandMode() {}

    static final KeyMapping TOGGLE = new KeyMapping("key.wf_troops.command", GLFW.GLFW_KEY_R, "key.categories.wf_troops");
    /** Switch between the RTS command workspace and direct control of the player's own body. */
    static final KeyMapping CONTROL_SUBJECT = new KeyMapping("key.wf_troops.control_subject", GLFW.GLFW_KEY_V, "key.categories.wf_troops");
    /** One Tab cycle switches the control profile while preserving the persistent army and orders. */
    static final KeyMapping MODE_CYCLE = new KeyMapping("key.wf_troops.mode_cycle", GLFW.GLFW_KEY_TAB, "key.categories.wf_troops");
    /** Explicit opt-out for including the physical player body in group orders. */
    static final KeyMapping PLAYER_BODY_TOGGLE = new KeyMapping("key.wf_troops.player_body_toggle", GLFW.GLFW_KEY_P, "key.categories.wf_troops");
    /** Hold Alt to open the contextual radial order wheel while in first-person command mode. */
    static final KeyMapping RADIAL_COMMAND = new KeyMapping("key.wf_troops.radial_command", GLFW.GLFW_KEY_LEFT_ALT, "key.categories.wf_troops");
    /** Opens the unified campaign, siege and prisoner management workspace. */
    static final KeyMapping CAMPAIGN_MANAGEMENT = new KeyMapping("key.wf_troops.campaign_management", GLFW.GLFW_KEY_F6, "key.categories.wf_troops");
    static boolean firstPersonCommand;
    static boolean active;
    private static java.util.UUID directUnitId;
    private static Marker directCamera;
    private static float directCameraYaw;
    private static float directCameraPitch = 32.0F;
    private static float lastPlayerMouseYaw;
    private static float lastPlayerMousePitch;
    private static long lastDirectInputTick;
    private static dev.worldforge.troops.mc.DirectCombatStatePacket directCombatState;
    private static final KeyMapping[] DIRECT_ABILITIES = {
            new KeyMapping("key.wf_troops.direct_ability_1", GLFW.GLFW_KEY_1, "key.categories.wf_troops"),
            new KeyMapping("key.wf_troops.direct_ability_2", GLFW.GLFW_KEY_2, "key.categories.wf_troops"),
            new KeyMapping("key.wf_troops.direct_ability_3", GLFW.GLFW_KEY_3, "key.categories.wf_troops"),
            new KeyMapping("key.wf_troops.direct_ability_4", GLFW.GLFW_KEY_4, "key.categories.wf_troops")
    };
    static final KeyMapping DIRECT_DODGE = new KeyMapping(
            "key.wf_troops.direct_dodge", GLFW.GLFW_KEY_LEFT_CONTROL, "key.categories.wf_troops");
    static final KeyMapping DIRECT_HEAVY = new KeyMapping(
            "key.wf_troops.direct_heavy", GLFW.GLFW_KEY_H, "key.categories.wf_troops");
    static final KeyMapping DIRECT_PARRY = new KeyMapping(
            "key.wf_troops.direct_parry", GLFW.GLFW_KEY_R, "key.categories.wf_troops");
    static final KeyMapping DIRECT_RANGED = new KeyMapping(
            "key.wf_troops.direct_ranged", GLFW.GLFW_KEY_G, "key.categories.wf_troops");
    static final KeyMapping DIRECT_RELOAD = new KeyMapping(
            "key.wf_troops.direct_reload", GLFW.GLFW_KEY_T, "key.categories.wf_troops");
    static final KeyMapping DIRECT_FIRE_SELECT = new KeyMapping(
            "key.wf_troops.direct_fire_select", GLFW.GLFW_KEY_B, "key.categories.wf_troops");
    static final KeyMapping DIRECT_AIM_MODE = new KeyMapping(
            "key.wf_troops.direct_aim_mode", GLFW.GLFW_KEY_M, "key.categories.wf_troops");
    private static boolean directPointAimMode = true;
    private static boolean playerBodyParticipating = true;
    private static boolean playerBodyOrderIssued;
    private static boolean manualTakeoverLatched;
    private static CommandScreen hostedCommandView;
    private static boolean radialSuppressed;
    /** Optional settlement addon data is bridged reflectively so wf_troops remains loadable without wf_settle. */
    public record ConstructionSiteTarget(int uid, int y, int sy) {}
    public static ConstructionSiteTarget constructionSiteAtColumn(int blockX, int blockZ) {
        if (!ModList.get().isLoaded("wf_settle")) return null;
        try {
            Class<?> renderer = Class.forName("dev.worldforge.settle.mc.client.SettlePreviewRenderer");
            Object site = renderer.getMethod("siteAtColumn", int.class, int.class).invoke(null, blockX, blockZ);
            if (site == null) return null;
            Class<?> type = site.getClass();
            return new ConstructionSiteTarget(
                    ((Number) type.getMethod("uid").invoke(site)).intValue(),
                    ((Number) type.getMethod("y").invoke(site)).intValue(),
                    ((Number) type.getMethod("sy").invoke(site)).intValue());
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    static final UnitSelection SEL = new UnitSelection();
    private static final CommandSelection TYPED_SELECTION = new CommandSelection();
    static final CameraRig RIG = new CameraRig();
    static double[] vp, invVp, invProjection, projection;
    static Vec3 cam = Vec3.ZERO;
    // Camera basis captured from the same rendered frame as the projection matrix.
    private static Vec3 cameraRightBasis = Vec3.ZERO, cameraUpBasis = Vec3.ZERO, cameraForwardBasis = Vec3.ZERO;
    /** True only after a render-stage event captured the camera used for the displayed frame. */
    private static boolean renderedCameraValid;
    static int formation, stance = 1;
    /** Shared compact/loose spacing used by preview and authoritative server formation planning. */
    static double formationSpacing = 1.7D;
    static void adjustFormationSpacing(double delta) {
        formationSpacing = net.minecraft.util.Mth.clamp(formationSpacing + delta, 1.35D, 2.15D);
        formationSpacing = Math.round(formationSpacing * 100.0D) / 100.0D;
    }
    static Vec3 marker;
    static long markerUntil;
    record BuildGhostBlock(BlockPos pos, BlockState state, boolean obstructed, boolean empty,
                          String missingBlockId) {
        BuildGhostBlock(BlockPos pos, BlockState state) { this(pos, state, false, false, ""); }
        BuildGhostBlock(BlockPos pos, BlockState state, boolean obstructed) { this(pos, state, obstructed, false, ""); }
        BuildGhostBlock(BlockPos pos, BlockState state, boolean obstructed, boolean empty) {
            this(pos, state, obstructed, empty, "");
        }
    }
    private static volatile List<BuildGhostBlock> BUILD_GHOST = List.of();
    private static volatile boolean BUILD_GHOST_VALID = true;
    private static volatile int BUILD_GHOST_ALPHA = 92;
    private static volatile int BUILD_GHOST_VALID_RGB = 0x55E69A;
    private static volatile int BUILD_GHOST_INVALID_RGB = 0xFF5555;
    /** Server-authored clearance tasks mirrored into the RTS world overlay. */
    public record ConstructionClearanceMarker(int x, int y, int z, String worker,
                                              String role, String mode, int progress,
                                              double workerX, double workerY, double workerZ,
                                              int priority, String block, int siteUid, String workerUuid) {}
    private static volatile List<ConstructionClearanceMarker> CONSTRUCTION_CLEARANCE = List.of();
    private static volatile BlockPos SELECTED_CLEARANCE = null;
    public static List<ConstructionClearanceMarker> constructionClearanceMarkers() { return CONSTRUCTION_CLEARANCE; }
    public static ConstructionClearanceMarker clearanceAt(BlockPos pos) {
        if (pos == null) return null;
        for (ConstructionClearanceMarker task : CONSTRUCTION_CLEARANCE)
            if (task.x() == pos.getX() && task.y() == pos.getY() && task.z() == pos.getZ()) return task;
        return null;
    }
    public static boolean selectConstructionClearance(BlockPos pos) {
        if (clearanceAt(pos) == null) return false;
        SELECTED_CLEARANCE = pos.immutable();
        return true;
    }
    public static BlockPos selectedConstructionClearance() { return SELECTED_CLEARANCE; }
    public static List<ConstructionBuilderMarker> constructionBuilderMarkers() { return CONSTRUCTION_BUILDERS; }
    public static void setConstructionClearanceMarkers(List<?> rawMarkers) {
        if (rawMarkers == null || rawMarkers.isEmpty()) {
            CONSTRUCTION_CLEARANCE = List.of();
            return;
        }
        List<ConstructionClearanceMarker> parsed = new ArrayList<>();
        for (Object raw : rawMarkers) {
            if (!(raw instanceof Map<?, ?> row)
                    || !(row.get("x") instanceof Number x) || !(row.get("y") instanceof Number y)
                    || !(row.get("z") instanceof Number z)) continue;
            int bx = x.intValue(), by = y.intValue(), bz = z.intValue();
            if (Math.abs(bx) > 30_000_000 || Math.abs(bz) > 30_000_000 || by < -2048 || by > 4096) continue;
            String worker = row.get("worker") instanceof String value ? value : "Рабочий";
            String role = row.get("role") instanceof String value ? value : "специалист";
            String mode = row.get("mode") instanceof String value ? value : "расчистка";
            int progress = row.get("progress") instanceof Number value
                    ? net.minecraft.util.Mth.clamp(value.intValue(), 0, 100) : 0;
            double wx = row.get("worker_x") instanceof Number value ? value.doubleValue() : bx + 0.5D;
            double wy = row.get("worker_y") instanceof Number value ? value.doubleValue() : by;
            double wz = row.get("worker_z") instanceof Number value ? value.doubleValue() : bz + 0.5D;
            if (!Double.isFinite(wx) || !Double.isFinite(wy) || !Double.isFinite(wz)
                    || Math.abs(wx - bx) > 256 || Math.abs(wz - bz) > 256 || Math.abs(wy - by) > 128) {
                wx = bx + 0.5D; wy = by; wz = bz + 0.5D;
            }
            int priority = row.get("priority") instanceof Number value
                    ? net.minecraft.util.Mth.clamp(value.intValue(), 1, 9) : 5;
            String block = row.get("block") instanceof String value ? value : "препятствие";
            int siteUid = row.get("site_uid") instanceof Number value ? value.intValue() : 0;
            String workerUuid = row.get("worker_uuid") instanceof String value ? value : "";
            parsed.add(new ConstructionClearanceMarker(bx, by, bz, worker, role, mode, progress, wx, wy, wz, priority, block, siteUid, workerUuid));
            if (parsed.size() >= 128) break;
        }
        CONSTRUCTION_CLEARANCE = List.copyOf(parsed);
    }
    public record ConstructionBuilderMarker(String worker, String role,
                                             double x, double y, double z,
                                             double targetX, double targetY, double targetZ, String workerUuid) {}
    private static volatile List<ConstructionBuilderMarker> CONSTRUCTION_BUILDERS = List.of();
    public static void setConstructionBuilderMarkers(List<?> rawBuilders) {
        if (rawBuilders == null || rawBuilders.isEmpty()) {
            CONSTRUCTION_BUILDERS = List.of();
            return;
        }
        List<ConstructionBuilderMarker> parsed = new ArrayList<>();
        for (Object raw : rawBuilders) {
            if (!(raw instanceof Map<?, ?> row)
                    || !(row.get("x") instanceof Number x) || !(row.get("y") instanceof Number y)
                    || !(row.get("z") instanceof Number z)) continue;
            double tx = row.get("target_x") instanceof Number value ? value.doubleValue() : x.doubleValue();
            double ty = row.get("target_y") instanceof Number value ? value.doubleValue() : y.doubleValue();
            double tz = row.get("target_z") instanceof Number value ? value.doubleValue() : z.doubleValue();
            if (!Double.isFinite(x.doubleValue()) || !Double.isFinite(y.doubleValue()) || !Double.isFinite(z.doubleValue())
                    || !Double.isFinite(tx) || !Double.isFinite(ty) || !Double.isFinite(tz)
                    || Math.abs(tx - x.doubleValue()) > 256 || Math.abs(tz - z.doubleValue()) > 256
                    || Math.abs(ty - y.doubleValue()) > 128) continue;
            String worker = row.get("worker") instanceof String value ? value : "Строитель";
            String role = row.get("role") instanceof String value ? value : "builder";
            String workerUuid = row.get("worker_uuid") instanceof String value ? value : "";
            parsed.add(new ConstructionBuilderMarker(worker, role, x.doubleValue(), y.doubleValue(), z.doubleValue(), tx, ty, tz, workerUuid));
            if (parsed.size() >= 64) break;
        }
        CONSTRUCTION_BUILDERS = List.copyOf(parsed);
    }
    static void setConstructionGhost(List<BuildGhostBlock> blocks, boolean valid) {
        BUILD_GHOST = blocks == null || blocks.isEmpty() ? List.of() : List.copyOf(blocks);
        BUILD_GHOST_VALID = valid;
    }
    static void setConstructionAppearance(int alpha, int validRgb, int invalidRgb) {
        BUILD_GHOST_ALPHA = net.minecraft.util.Mth.clamp(alpha, 16, 224);
        BUILD_GHOST_VALID_RGB = validRgb & 0xFFFFFF;
        BUILD_GHOST_INVALID_RGB = invalidRgb & 0xFFFFFF;
    }
    /** Client mirror of active player-issued movement orders, keyed by canonical entity UUID. */
    private static final Map<String, java.util.ArrayDeque<Vec3>> COMMAND_ROUTES = new java.util.HashMap<>();
    private static final Map<String, Long> COMMAND_ROUTE_ISSUED = new java.util.HashMap<>();
    private static long lastRouteEntityScanTick = Long.MIN_VALUE;

    /**
     * Legacy call sites may still request a local preview, but it is intentionally not
     * rendered as an order route. Only OrderResultPacket can publish a confirmed destination.
     */
    static void recordMoveOrders(List<String> ids, Vec3 destination, boolean append) {
        // The server receipt installs the authoritative destination after durable execution.
    }

    /** Apply a terminal server receipt on the client thread and publish only accepted destinations. */
    public static void handleOrderResult(dev.worldforge.troops.mc.OrderResultPacket result) {
        Minecraft mc = Minecraft.getInstance();
        if (result == null || mc.player == null) return;
        if (result.action() == OrderPacket.MOB_PROFILE) {
            String entityId = result.ids().isEmpty() ? "" : result.ids().get(0);
            CommandScreen.acceptMobProfileResult(entityId, result.accepted(), result.target(), result.message());
            return;
        }
        if (result.action() == OrderPacket.CAMPAIGN_BATTLE_LIST || result.action() == OrderPacket.CAMPAIGN_PRISONER_LIST || result.action() == OrderPacket.CAMPAIGN_FORT_LIST) {
            CampaignManagementScreen.acceptPayload(result.action(), result.target(), result.message());
            return;
        }
        if (result.action() == OrderPacket.CAMPAIGN_FORT_CREATE) {
            FortCreationScreen.acceptActionResult(result.accepted(), result.message());
            return;
        }
        if (result.action() == OrderPacket.CAMPAIGN_FORT_GARRISON) {
            GarrisonRecruitmentScreen.acceptActionResult(result.accepted(), result.message());
            return;
        }
        if (result.action() == OrderPacket.CAMPAIGN_BATTLE_CHOOSE) {
            CampaignDeploymentScreen.acceptActionResult(result.accepted(), result.message());
            CampaignManagementScreen.acceptActionResult(result.accepted(), result.message());
            if (currentCommandView() == null && mc.screen != null
                    && !(mc.screen instanceof CampaignDeploymentScreen))
                mc.player.displayClientMessage(Component.literal(result.message()), true);
            return;
        }
        if (result.action() == OrderPacket.CAMPAIGN_PRISONER_RELEASE) {
            CampaignManagementScreen.acceptActionResult(result.accepted(), result.message());
            if (currentCommandView() == null)
                mc.player.displayClientMessage(Component.literal(result.message()), true);
            return;
        }
        if (result.action() == OrderPacket.SQUAD_LIST) {
            CommandScreen.setSquadPayload(result.target());
            mc.player.displayClientMessage(Component.literal(result.message()), true);
            return;
        }
        if (result.action() == OrderPacket.HIERARCHY_ORDER) {
            if (mc.player != null) mc.player.displayClientMessage(
                    Component.literal(result.accepted() ? result.message()
                            : "Приказ иерархии отклонён: " + result.message()), true);
            if (!result.accepted()) TroopsMod.LOGGER.warn(
                    "RTS hierarchy order rejected: request={}, target={}, reason={}",
                    result.requestId(), result.target(), result.message());
            return;
        }
        if (!result.accepted()) {
            String reason = result.message().isBlank() ? "Сервер отклонил приказ" : result.message();
            mc.player.displayClientMessage(Component.literal("Приказ отклонён: " + reason), true);
            TroopsMod.LOGGER.warn("RTS order receipt rejected: request={}, action={}, reason={}",
                    result.requestId(), result.action(), reason);
            return;
        }

        if (result.action() == OrderPacket.SQUAD_SELECT) {
            TYPED_SELECTION.applyResolved(result.target(), result.ids(), result.arg());
            pinPlayerBody(mc);
            // Keep the selected permanent squad as the active Total-War command scope.
            // Hybrid can contain several squad objects, so its typed selection remains
            // authoritative and must not collapse to the last clicked squad.
            CommandScreen.setSelectedSquad(RIG.view == CameraRig.View.FREE
                    && TYPED_SELECTION.squadIds().size() == 1
                    ? TYPED_SELECTION.squadIds().get(0) : "");
            mc.player.displayClientMessage(Component.literal(result.message()
                    + " · объектов: " + TYPED_SELECTION.objectCount()), true);
            return;
        }
        boolean stop = result.action() == OrderPacket.ORDER
                && (result.kind() == Squads.Kind.STOP.ordinal() || result.kind() == Squads.Kind.HOLD.ordinal());
        stop |= result.action() == OrderPacket.PLAYER_BODY
                && (result.arg() == OrderPacket.BODY_STOP || result.arg() == OrderPacket.BODY_HOLD);
        stop |= result.action() == OrderPacket.WORK_STOP || result.action() == OrderPacket.WORK_HOLD;
        if (stop) {
            clearCommandRoutes(result.ids());
        } else if (isConfirmedMovement(result)) {
            Vec3 destination = new Vec3(result.x(), result.y(), result.z());
            if (Double.isFinite(destination.x) && Double.isFinite(destination.y)
                    && Double.isFinite(destination.z)) {
                for (String id : result.ids()) {
                    if (id == null || id.isBlank()) continue;
                    java.util.ArrayDeque<Vec3> route =
                            COMMAND_ROUTES.computeIfAbsent(id, ignored -> new java.util.ArrayDeque<>());
                    if (!result.queue()) route.clear();
                    if (route.isEmpty() || route.peekLast().distanceToSqr(destination) > 0.25D)
                        route.addLast(destination);
                    while (route.size() > 32) route.removeFirst();
                    COMMAND_ROUTE_ISSUED.put(id, System.currentTimeMillis());
                }
            }
        }
        String detail = result.message().isBlank() ? "приказ сохранён и принят сервером" : result.message();
        mc.player.displayClientMessage(Component.literal("Сервер подтвердил: " + detail), true);
        TroopsMod.LOGGER.info("RTS order receipt accepted: request={}, action={}, units={}",
                result.requestId(), result.action(), result.ids().size());
    }

    private static boolean isConfirmedMovement(dev.worldforge.troops.mc.OrderResultPacket result) {
        if (result.action() == OrderPacket.ORDER)
            return result.kind() == Squads.Kind.MOVE.ordinal()
                    || result.kind() == Squads.Kind.ATTACK_MOVE.ordinal()
                    || result.kind() == Squads.Kind.PATROL.ordinal()
                    || result.kind() == Squads.Kind.ATTACK.ordinal();
        if (result.action() == OrderPacket.PLAYER_BODY)
            return result.arg() == OrderPacket.BODY_MOVE || result.arg() == OrderPacket.BODY_ATTACK;
        return result.action() == OrderPacket.WORK;
    }

    /**
     * Until a server route-sync packet is available, render only the issued destination
     * as a straight order vector. A client-side navigation preview is not the path
     * the authoritative server accepted and must not be presented as one.
     */
    private static List<Vec3> previewNavigationPath(String id, Vec3 destination) {
        Minecraft mc = Minecraft.getInstance();
        net.minecraft.world.entity.Entity entity = entityByUuid(mc, id);
        // Mob navigation can be previewed against the currently loaded client world.
        // It is explicitly a preview: only a server route acknowledgement can make it authoritative.
        if (entity instanceof Mob mob && mob.isAlive() && mob.level() == mc.level) {
            try {
                net.minecraft.world.level.pathfinder.Path path = mob.getNavigation().createPath(
                        BlockPos.containing(destination.x, destination.y, destination.z), 0);
                if (path != null && path.getNodeCount() > 0) {
                    List<Vec3> points = new ArrayList<>();
                    for (int i = 0; i < path.getNodeCount() && points.size() < 32; i++) {
                        net.minecraft.world.level.pathfinder.Node node = path.getNode(i);
                        points.add(new Vec3(node.x + 0.5D, node.y, node.z + 0.5D));
                    }
                    if (points.isEmpty() || points.get(points.size() - 1).distanceToSqr(destination) > 1.0D)
                        points.add(destination);
                    return List.copyOf(points);
                }
            } catch (RuntimeException ignored) {
                // Missing client-side navigation data falls back to the issued destination vector.
            }
        }
        return List.of(destination);
    }

    static void clearCommandRoutes(List<String> ids) {
        if (ids == null) return;
        for (String id : ids) { COMMAND_ROUTES.remove(id); COMMAND_ROUTE_ISSUED.remove(id); }
    }

    static Map<String, List<Vec3>> commandRoutesSnapshot() {
        Map<String, List<Vec3>> copy = new java.util.LinkedHashMap<>();
        COMMAND_ROUTES.forEach((id, route) -> copy.put(id, List.copyOf(route)));
        return Map.copyOf(copy);
    }

    private static net.minecraft.world.entity.Entity entityByUuid(Minecraft mc, String id) {
        if (mc == null || mc.level == null || id == null) return null;
        if (mc.player != null && mc.player.getUUID().toString().equals(id)) return mc.player;
        for (net.minecraft.world.entity.Entity entity : mc.level.entitiesForRendering())
            if (entity.getUUID().toString().equals(id)) return entity;
        return null;
    }

    private static void updateCommandRoutes(Minecraft mc) {
        if (COMMAND_ROUTES.isEmpty()) return;
        long gameTick = mc.level.getGameTime();
        if (lastRouteEntityScanTick != Long.MIN_VALUE && gameTick - lastRouteEntityScanTick < 5L) return;
        lastRouteEntityScanTick = gameTick;
        long now = System.currentTimeMillis();
        Map<String, net.minecraft.world.entity.Entity> entities = new java.util.HashMap<>();
        for (net.minecraft.world.entity.Entity entity : mc.level.entitiesForRendering())
            entities.put(entity.getUUID().toString(), entity);
        if (mc.player != null) entities.put(mc.player.getUUID().toString(), mc.player);
        var iterator = COMMAND_ROUTES.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            net.minecraft.world.entity.Entity entity = entities.get(entry.getKey());
            Long issued = COMMAND_ROUTE_ISSUED.get(entry.getKey());
            if (entity == null || !entity.isAlive() || issued == null || now - issued > 180_000L) {
                COMMAND_ROUTE_ISSUED.remove(entry.getKey());
                iterator.remove();
                continue;
            }
            java.util.ArrayDeque<Vec3> route = entry.getValue();
            while (!route.isEmpty()) {
                Vec3 target = route.peekFirst();
                double dx = target.x - entity.getX(), dz = target.z - entity.getZ();
                if (dx * dx + dz * dz > 2.25D) break;
                route.removeFirst();
            }
            if (route.isEmpty()) {
                COMMAND_ROUTE_ISSUED.remove(entry.getKey());
                iterator.remove();
            }
        }
    }
    private static CameraType prevCamera = CameraType.FIRST_PERSON;
    private static Marker camEntity;
    private static boolean cameraPositionInitialized;
    private static double cameraSmoothX, cameraSmoothY, cameraSmoothZ;
    private static long lastFrame;
    private static CameraRig.View lastView = CameraRig.View.SKY;
    private static final Preferences CAMERA_PREFS =
            Preferences.userNodeForPackage(CommandMode.class).node("camera-state");
    private static long lastCameraPersistNanos;
    private static final long CAMERA_PERSIST_INTERVAL_NANOS = 10_000_000_000L;
    private static String lastWorkspaceSelection = "";
    private static String lastWorkspaceProvider = "";

    /** Mirror the exact RTS selection into the shared map/inspector context without duplicating Character identity. */
    private static void publishWorkspaceSelection(Minecraft mc) {
        List<String> ids = SEL.selected().stream().filter(id -> id != null && !id.isBlank()).distinct().sorted().toList();
        String signature = String.join("|", ids);
        boolean unchanged = signature.equals(lastWorkspaceSelection);
        if (ids.isEmpty()) {
            if (!lastWorkspaceProvider.isBlank()) PlatformWorkspaceBridge.clear(lastWorkspaceProvider);
            lastWorkspaceProvider = "";
            lastWorkspaceSelection = "";
            return;
        }
        if (ids.size() == 1) {
            String physicalId = ids.get(0);
            LivingEntity selected = null;
            for (net.minecraft.world.entity.Entity candidate : mc.level.entitiesForRendering()) {
                if (candidate instanceof LivingEntity living && physicalId.equals(candidate.getUUID().toString())) {
                    selected = living;
                    break;
                }
            }
            if (selected != null) {
                String provider = selected instanceof TroopEntity ? "wf_troops"
                        : isWorkerEntity(selected) ? "wf_settle"
                        : isOwnedNpcEntity(selected) ? "wf_people" : "wf_troops";
                String characterId = selected instanceof TroopEntity troop ? troop.syncedCharacterId()
                        : isWorkerEntity(selected) ? workerString(selected, "characterId")
                        : invokeCharacterId(selected);
                String entityId = characterId.isBlank() ? physicalId : characterId;
                if (unchanged && provider.equals(lastWorkspaceProvider)
                        && PlatformWorkspaceBridge.isCurrentSelection(provider, entityId)) return;
                String type = selected instanceof TroopEntity ? "TROOP"
                        : isWorkerEntity(selected) ? "WORKER"
                        : isOwnedNpcEntity(selected) ? "NPC" : "CHARACTER";
                String summary = "Physical entity UUID: " + physicalId
                        + (characterId.isBlank() ? "" : " · canonical Character UUID: " + characterId);
                summary += " · HP: " + Math.round(selected.getHealth()) + "/" + Math.round(selected.getMaxHealth());
                String dossier = invokeEntityString(selected, "inspectorSummary");
                if (!dossier.isBlank()) summary += " · " + dossier;
                if (isOwnedNpcEntity(selected)) summary += " · Принадлежит игроку";
                if (!lastWorkspaceProvider.isBlank() && !lastWorkspaceProvider.equals(provider))
                    PlatformWorkspaceBridge.clear(lastWorkspaceProvider);
                lastWorkspaceProvider = provider;
                lastWorkspaceSelection = signature;
                PlatformWorkspaceBridge.publish(provider, entityId, type, selected.getName().getString(), summary);
                return;
            }
        }
        String aggregateId = "selection:" + java.util.UUID.nameUUIDFromBytes(
                signature.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        if (unchanged && "wf_troops".equals(lastWorkspaceProvider)
                && PlatformWorkspaceBridge.isCurrentSelection("wf_troops", aggregateId)) return;
        if (!lastWorkspaceProvider.isBlank() && !lastWorkspaceProvider.equals("wf_troops"))
            PlatformWorkspaceBridge.clear(lastWorkspaceProvider);
        lastWorkspaceProvider = "wf_troops";
        lastWorkspaceSelection = signature;
        PlatformWorkspaceBridge.publish("wf_troops", aggregateId, "UNIT_SELECTION",
                "Выбрано объектов: " + ids.size(), "Общая тактическая выборка · " + ids.size() + " физических сущностей");
    }

    private static String invokeCharacterId(LivingEntity entity) {
        try {
            Object value = entity.getClass().getMethod("globalCharacterId").invoke(entity);
            return value instanceof String text ? text : "";
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return "";
        }
    }

    private static String invokeEntityString(LivingEntity entity, String method) {
        try {
            Object value = entity.getClass().getMethod(method).invoke(entity);
            return value instanceof String text ? text : "";
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return "";
        }
    }

    private static String cameraDimension(Minecraft mc) {
        return mc.level == null ? "" : mc.level.dimension().location().toString();
    }

    private static String cameraKey(String dimension) {
        return "d." + Integer.toUnsignedString(dimension.hashCode(), 16);
    }

    private static boolean restoreCamera(Minecraft mc) {
        String dimension = cameraDimension(mc);
        if (dimension.isBlank()) return false;
        String key = cameraKey(dimension);
        if (!dimension.equals(CAMERA_PREFS.get("dimension." + key, ""))) return false;
        try {
            CameraRig.View view = CameraRig.View.valueOf(CAMERA_PREFS.get("view." + key, ""));
            CameraRig.Snapshot saved = new CameraRig.Snapshot(view,
                    CAMERA_PREFS.getDouble("fx." + key, Double.NaN),
                    CAMERA_PREFS.getDouble("fz." + key, Double.NaN),
                    CAMERA_PREFS.getDouble("yaw." + key, Double.NaN),
                    CAMERA_PREFS.getDouble("pitch." + key, Double.NaN),
                    CAMERA_PREFS.getDouble("zoom." + key, Double.NaN),
                    CAMERA_PREFS.getDouble("leash." + key, Double.NaN));
            if (!RIG.restore(saved)) return false;
            for (CameraRig.View cameraView : CameraRig.View.values()) {
                RIG.restoreHeight(cameraView,
                        CAMERA_PREFS.getDouble("height." + key + "." + cameraView.name(), Double.NaN),
                        CAMERA_PREFS.getBoolean("height.lock." + key + "." + cameraView.name(), false));
            }
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static void persistCamera(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return;
        String dimension = cameraDimension(mc);
        if (dimension.isBlank()) return;
        CameraRig.Snapshot saved = RIG.snapshot();
        String key = cameraKey(dimension);
        CAMERA_PREFS.put("dimension." + key, dimension);
        CAMERA_PREFS.put("view." + key, saved.view().name());
        CAMERA_PREFS.putDouble("fx." + key, saved.fx());
        CAMERA_PREFS.putDouble("fz." + key, saved.fz());
        CAMERA_PREFS.putDouble("yaw." + key, saved.yaw());
        CAMERA_PREFS.putDouble("pitch." + key, saved.pitch());
        CAMERA_PREFS.putDouble("zoom." + key, saved.zoom());
        CAMERA_PREFS.putDouble("leash." + key, saved.leash());
        for (CameraRig.View cameraView : CameraRig.View.values()) {
            CAMERA_PREFS.putDouble("height." + key + "." + cameraView.name(), RIG.heightFor(cameraView));
            CAMERA_PREFS.putBoolean("height.lock." + key + "." + cameraView.name(), RIG.heightLockedFor(cameraView));
        }
        try {
            CAMERA_PREFS.flush();
            lastCameraPersistNanos = System.nanoTime();
        }
        catch (BackingStoreException ignored) {
            // A failed preference write must never interrupt camera restoration or gameplay.
        }
    }

    @SubscribeEvent
    public static void keys(RegisterKeyMappingsEvent e) {
        e.register(TOGGLE);
        e.register(CONTROL_SUBJECT);
        for (KeyMapping ability : DIRECT_ABILITIES) e.register(ability);
        e.register(DIRECT_DODGE);
        e.register(DIRECT_HEAVY);
        e.register(DIRECT_PARRY);
        e.register(DIRECT_RANGED);
        e.register(DIRECT_RELOAD);
        e.register(DIRECT_FIRE_SELECT);
        e.register(DIRECT_AIM_MODE);
        e.register(MODE_CYCLE);
        e.register(PLAYER_BODY_TOGGLE);
        e.register(RADIAL_COMMAND);
        e.register(CAMPAIGN_MANAGEMENT);
        MinecraftForge.EVENT_BUS.register(new Runtime());
    }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent e) {
        e.enqueueWork(() -> ClientViews.register(CommandScreen.BUILD_VIEW, payload -> {
            CommandScreen screen = currentCommandView();
            if (screen != null) screen.setBuilds(payload);
        }));
    }

    static CommandScreen currentCommandView() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof CommandScreen screen) return screen;
        return isHostedCommandViewActive(mc) ? hostedCommandView : null;
    }

    /** Public bridge for MAQAN's shell-level camera controls. */
    public static boolean isCommandCameraActive() { return active && camEntity != null; }

    public static String commandCameraView() { return RIG.view.name(); }

    public static void setCommandCameraView(String name) {
        if (!active || name == null) return;
        try {
            RIG.transitionTo(CameraRig.View.valueOf(name.trim().toUpperCase(java.util.Locale.ROOT)));
            frame(Minecraft.getInstance());
        } catch (IllegalArgumentException ignored) {
            // Ignore stale or unsupported toolbar actions.
        }
    }

    static void send(OrderPacket p) {
        if (p == null) return;
        if (RIG.view == CameraRig.View.HYBRID
                && !TYPED_SELECTION.entityIds().equals(selected())) {
            TYPED_SELECTION.replaceIndividuals(selected());
        }
        if (RIG.view == CameraRig.View.HYBRID && !TYPED_SELECTION.isEmpty()
                && (p.action() == OrderPacket.ORDER || p.action() == OrderPacket.FORMATION
                || p.action() == OrderPacket.STANCE)) {
            dispatchHybridSelection(p);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        String squadId = CommandScreen.selectedPersistentSquadId();
        if (!squadId.isBlank()) {
            if (p.action() == OrderPacket.ORDER) {
                boolean playerAlsoSelected = mc.player != null && p.ids() != null
                        && p.ids().contains(mc.player.getUUID().toString());
                if (playerAlsoSelected) {
                    // A pinned player body changes this from a canonical squad order into
                    // one ephemeral mixed selection. Troops, NPCs, workers, external mobs
                    // and the player then share one command generation and one executor.
                    sendDirect(new OrderPacket(OrderPacket.ORDER, p.ids(), p.kind(),
                            p.x(), p.y(), p.z(), p.target(), p.queue(), 0, p.requestId()));
                } else {
                    OrderPacket squadOrder = new OrderPacket(OrderPacket.SQUAD_ORDER, List.of(squadId), p.kind(),
                            p.x(), p.y(), p.z(), p.target(), p.queue(), 0, p.requestId());
                    TroopsMod.NET.sendToServer(squadOrder);
                }
                return;
            } else if (p.action() == OrderPacket.FORMATION) {
                boolean playerAlsoSelected = mc.player != null && p.ids() != null
                        && p.ids().contains(mc.player.getUUID().toString());
                if (playerAlsoSelected) {
                    sendDirect(new OrderPacket(OrderPacket.FORMATION, p.ids(), p.kind(),
                            p.x(), p.y(), p.z(), p.target(), p.queue(), p.arg(), p.requestId()));
                    return;
                }
                p = new OrderPacket(OrderPacket.SQUAD_ORDER, List.of(squadId), p.arg(),
                        p.x(), p.z(), p.target(), p.queue(), 1, p.requestId());
            } else if (p.action() == OrderPacket.STANCE)
                p = new OrderPacket(OrderPacket.SQUAD_ORDER, List.of(squadId), p.arg(),
                        p.x(), p.z(), p.target(), p.queue(), 2, p.requestId());
        }
        int count = p.ids() == null ? 0 : (int) p.ids().stream()
                .filter(id -> id != null && !id.isBlank()).distinct().count();
        // BUILD_LIST is a read-only catalogue query and intentionally has no unit IDs.
        // Every state-changing order must identify at least one selected entity.
        if (count == 0 && p.action() != OrderPacket.BUILD_LIST
                && p.action() != OrderPacket.SQUAD_LIST && p.action() != OrderPacket.SQUAD_SELECT
                && p.action() != OrderPacket.HIERARCHY_ORDER) {
            TroopsMod.LOGGER.warn("RTS client dispatch skipped: request={}, action={}, reason=empty-selection",
                    p.requestId(), p.action());
            if (mc.player != null)
                mc.player.displayClientMessage(Component.literal("Приказ не отправлен: нет выбранных подразделений"), true);
            return;
        }
        if (p.action() == OrderPacket.BUILD_LIST) {
            TroopsMod.LOGGER.debug("RTS client query: request={}, action=BUILD_LIST", p.requestId());
        } else {
            TroopsMod.LOGGER.info("RTS client dispatch: request={}, action={}, kind={}, units={}, target=({}, {})",
                    p.requestId(), p.action(), p.kind(), count, p.x(), p.z());
        }
        trackPlayerBodyOrder(p, mc);
        TroopsMod.NET.sendToServer(p);
    }

    private static void trackPlayerBodyOrder(OrderPacket packet, Minecraft mc) {
        if (packet == null || mc == null || mc.player == null || packet.ids() == null
                || !packet.ids().contains(mc.player.getUUID().toString())) return;
        if (packet.action() == OrderPacket.ORDER || packet.action() == OrderPacket.FORMATION) {
            playerBodyOrderIssued = packet.action() != OrderPacket.ORDER
                    || packet.kind() != Squads.Kind.STOP.ordinal();
        }
    }

    private static void dispatchHybridSelection(OrderPacket command) {
        Minecraft mc = Minecraft.getInstance();
        Vec3 selectionCenter = command.action() == OrderPacket.FORMATION
                ? centerOfSelection(mc, TYPED_SELECTION.entityIds()) : null;
        for (String squadId : TYPED_SELECTION.squadIds()) {
            int operation = command.action() == OrderPacket.ORDER ? 0
                    : command.action() == OrderPacket.FORMATION ? 1 : 2;
            int kind = operation == 0 ? command.kind() : command.arg();
            double x = command.x(), z = command.z();
            if (operation == 1 && selectionCenter != null) {
                Vec3 squadCenter = centerOfSelection(mc,
                        TYPED_SELECTION.squads().getOrDefault(squadId, List.of()));
                if (squadCenter != null) {
                    x += squadCenter.x - selectionCenter.x;
                    z += squadCenter.z - selectionCenter.z;
                }
            }
            send(new OrderPacket(OrderPacket.SQUAD_ORDER, List.of(squadId), kind,
                    x, command.y(), z, command.target(), command.queue(), operation));
        }
        List<String> individuals = TYPED_SELECTION.individualIds();
        if (command.action() == OrderPacket.STANCE && !individuals.isEmpty()
                && TYPED_SELECTION.squadIds().isEmpty()) {
            if (mc.player != null) mc.player.displayClientMessage(Component.literal(
                    "Постоянная стойка задаётся отрядам; одиночные NPC остаются самостоятельными"), true);
            return;
        }
        if (!individuals.isEmpty()) {
            if (command.action() == OrderPacket.ORDER) {
                sendDirect(new OrderPacket(OrderPacket.ORDER, individuals, command.kind(),
                        command.x(), command.y(), command.z(), command.target(), command.queue(), 0));
            } else if (command.action() == OrderPacket.FORMATION) {
                double x = command.x(), z = command.z();
                if (selectionCenter != null) {
                    Vec3 individualCenter = centerOfSelection(mc, individuals);
                    if (individualCenter != null) {
                        x += individualCenter.x - selectionCenter.x;
                        z += individualCenter.z - selectionCenter.z;
                    }
                }
                sendDirect(new OrderPacket(OrderPacket.FORMATION, individuals, 0,
                        x, command.y(), z, command.target(), command.queue(), command.arg()));
            }
        }
    }

    /** Mean position of currently materialized members; absent strategic participants are never loaded. */
    private static Vec3 centerOfSelection(Minecraft mc, List<String> ids) {
        if (mc == null || mc.level == null || ids == null || ids.isEmpty()) return null;
        double x = 0.0D, y = 0.0D, z = 0.0D;
        int count = 0;
        for (String id : ids) {
            net.minecraft.world.entity.Entity entity = entityByUuid(mc, id);
            if (entity == null || !entity.isAlive() || entity.level() != mc.level) continue;
            x += entity.getX();
            y += entity.getY();
            z += entity.getZ();
            count++;
        }
        return count == 0 ? null : new Vec3(x / count, y / count, z / count);
    }

    /**
     * Sends one already-routed leg of a hybrid command. It must bypass send()'s
     * hybrid dispatcher: otherwise the unchanged typed selection would route the
     * individual leg recursively instead of delivering it to the selected UUIDs.
     */
    private static void sendDirect(OrderPacket packet) {
        if (packet == null || packet.ids() == null || packet.ids().stream()
                .noneMatch(id -> id != null && !id.isBlank())) return;
        Minecraft mc = Minecraft.getInstance();
        trackPlayerBodyOrder(packet, mc);
        TroopsMod.LOGGER.info("RTS hybrid dispatch: request={}, action={}, kind={}, recipients={}",
                packet.requestId(), packet.action(), packet.kind(), packet.ids().size());
        TroopsMod.NET.sendToServer(packet);
    }

    static void suppressRadialUntilRelease() { radialSuppressed = true; }

    private static boolean down(long window, int key) { return InputConstants.isKeyDown(window, key); }

    /** First-person uses the center pixel of the rendered player camera; RTS uses the free cursor pixel. */
    private static void firstPersonInput(Minecraft mc, InputEvent.InteractionKeyMappingTriggered event) {
        if (!firstPersonCommand || active || mc.player == null || mc.level == null || mc.screen != null) return;
        boolean attack = event.isAttack();
        boolean use = event.isUseItem();
        if (!attack && !use) return;
        if (directUnitId != null) {
            event.setCanceled(true);
            event.setSwingHand(false);
            if (attack) {
                HitResult directHit = mc.hitResult;
                if (directFirearmActive() && directPointAimMode && directHit != null
                        && directHit.getType() != HitResult.Type.MISS) {
                    Vec3 point = directHit.getLocation();
                    sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                            OrderPacket.DIRECT_FIRE_POINT, point.x, point.y, point.z, "", false, directPointAimMode ? 0 : 1));
                } else if (directHit instanceof EntityHitResult entityHit
                        && entityHit.getEntity() instanceof LivingEntity target
                        && target.isAlive() && !target.getUUID().equals(directUnitId)) {
                    sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                            OrderPacket.DIRECT_ATTACK, 0, 0, 0, target.getUUID().toString(), false, 0));
                } else if (directFirearmActive() && directHit != null) {
                    Vec3 point = directHit.getLocation();
                    sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                            OrderPacket.DIRECT_FIRE_POINT, point.x, point.y, point.z, "", false, 0));
                } else {
                    mc.player.displayClientMessage(Component.literal("Наведитесь на цель и нажмите ЛКМ"), true);
                }
            } else {
                HitResult directHit = mc.hitResult;
                if (directHit instanceof BlockHitResult blockHit) {
                    BlockPos pos = blockHit.getBlockPos();
                    if (!mc.level.getBlockState(pos).isAir()) {
                        sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                                OrderPacket.DIRECT_INTERACT, 0, 0, 0,
                                pos.getX() + "," + pos.getY() + "," + pos.getZ(), false, 0));
                    }
                }
            }
            return;
        }
        CursorDebug cursor = cursorDebugAt(mc,
                mc.getWindow().getGuiScaledWidth() * 0.5D,
                mc.getWindow().getGuiScaledHeight() * 0.5D);
        HitResult hitResult = cursor == null ? null : cursor.target();

        // Bannerlord-style body control remains real Minecraft combat/interactions.
        // Only friendly selection is consumed; hostile left-clicks still swing and hit.
        if (use) {
            if (hitResult instanceof EntityHitResult residentHit
                    && residentHit.getEntity() instanceof LivingEntity resident && isWorkerEntity(resident)) {
                event.setCanceled(true);
                event.setSwingHand(false);
                mc.player.connection.sendCommand("wfresident open " + resident.getUUID());
                return;
            }
            if (SEL.selected().isEmpty()) return;
            if (hitResult instanceof EntityHitResult entityHit
                    && entityHit.getEntity() instanceof LivingEntity target && target.isAlive()
                    && selectable(mc, target) && target.getHealth() < target.getMaxHealth() * 0.80F) {
                event.setCanceled(true);
                event.setSwingHand(false);
                send(new OrderPacket(OrderPacket.HEAL_ASSIGN, selected(), 0, 0, 0,
                        target.getUUID().toString(), false, 0));
                return;
            }
            if (hitResult instanceof EntityHitResult entityHit
                    && entityHit.getEntity() instanceof LivingEntity target && target.isAlive()
                    && !selectable(mc, target)) {
                event.setCanceled(true);
                event.setSwingHand(false);
                send(new OrderPacket(OrderPacket.ORDER, selected(), Squads.Kind.ATTACK.ordinal(),
                        0, 0, target.getUUID().toString(), false, 0));
                return;
            }
            // A selected crew can be sent to the persistent construction ghost from
            // first-person command mode as well as the RTS map. Vanilla interaction is
            // consumed only when a known site footprint is actually under the cursor.
            if (cursor != null && cursor.point() != null && !selected().isEmpty()) {
                int blockX = hitResult instanceof BlockHitResult blockHit
                        ? blockHit.getBlockPos().getX() : net.minecraft.util.Mth.floor(cursor.point().x);
                int blockZ = hitResult instanceof BlockHitResult blockHit
                        ? blockHit.getBlockPos().getZ() : net.minecraft.util.Mth.floor(cursor.point().z);
                ConstructionSiteTarget site = constructionSiteAtColumn(blockX, blockZ);
                if (site != null) {
                    event.setCanceled(true);
                    event.setSwingHand(false);
                    int targetY = site.y() + Math.max(0, site.sy() / 2);
                    send(new OrderPacket(OrderPacket.CONSTRUCTION_SITE, selected(), 0,
                            blockX + 0.5D, blockZ + 0.5D, Integer.toString(site.uid()), false, targetY));
                    return;
                }
            }
            // Explicit first-person command mode assigns RMB to movement orders.
            // Outside this mode, vanilla item/block interaction is untouched.
            if (cursor != null && cursor.point() != null) {
                event.setCanceled(true);
                event.setSwingHand(false);
                Vec3 point = cursor.point();
                boolean queue = down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_LEFT_SHIFT)
                        || down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_RIGHT_SHIFT);
                send(new OrderPacket(OrderPacket.ORDER, selected(), Squads.Kind.MOVE.ordinal(),
                        point.x, point.y, point.z, "", queue, 0, java.util.UUID.randomUUID().toString()));
            }
            return;
        }
        if (attack && hitResult instanceof EntityHitResult hit
                && hit.getEntity() instanceof LivingEntity target && target.isAlive()
                && selectable(mc, target)) {
            event.setCanceled(true);
            event.setSwingHand(false);
            boolean shift = down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_LEFT_SHIFT)
                    || down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_RIGHT_SHIFT);
            String id = target.getUUID().toString();
            if (wholeSquadSelection() || (RIG.view == CameraRig.View.HYBRID
                    && (down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_LEFT_ALT)
                    || down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_RIGHT_ALT)))) {
                send(new OrderPacket(OrderPacket.SQUAD_SELECT, List.of(), 0, 0, 0,
                        "unit:" + id, false, shift ? 1 : 0));
            } else {
                selectIndividual(id, shift);
            }
        }
        // Enemy combat, block breaking and ordinary use-item actions are not intercepted.
    }

    static String typeOf(LivingEntity e) { return ForgeRegistries.ENTITY_TYPES.getKey(e.getType()).toString() + (e instanceof TroopEntity t ? ":" + t.unitId() : ""); }

    private static final Map<Class<?>,Map<String,Method>> OPTIONAL_WORKER_METHODS=new ConcurrentHashMap<>();
    static boolean isWorkerEntity(LivingEntity e){
        return e!=null&&"wf_settle:worker".equals(ForgeRegistries.ENTITY_TYPES.getKey(e.getType()).toString());
    }
    static boolean isOwnedNpcEntity(LivingEntity e){
        return e!=null&&"wf_people:npc".equals(ForgeRegistries.ENTITY_TYPES.getKey(e.getType()).toString());
    }
    private static String npcControllerId(LivingEntity entity){
        if(!isOwnedNpcEntity(entity))return "";
        try{
            String controller=String.valueOf(entity.getClass().getMethod("controllerId").invoke(entity));
            if(!controller.isBlank())return controller;
        }catch(ReflectiveOperationException|RuntimeException ignored){}
        try{return String.valueOf(entity.getClass().getMethod("ownerId").invoke(entity));}
        catch(ReflectiveOperationException|RuntimeException ignored){return "";}
    }

    private static Object workerValue(LivingEntity e,String method){
        if(!isWorkerEntity(e))return null;
        try{
            Map<String,Method> methods=OPTIONAL_WORKER_METHODS.computeIfAbsent(e.getClass(),k->new ConcurrentHashMap<>());
            Method accessor=methods.get(method);
            if(accessor==null){accessor=e.getClass().getMethod(method);methods.put(method,accessor);}
            return accessor.invoke(e);
        }catch(ReflectiveOperationException|RuntimeException ignored){return null;}
    }
    static String workerString(LivingEntity e,String method){
        Object value=workerValue(e,method);return value instanceof String text?text:"";
    }
    static int workerInt(LivingEntity e,String method){
        Object value=workerValue(e,method);return value instanceof Number number?number.intValue():0;
    }

    /** Мои солдаты и рабочие поселений: то, что можно выделить. */
    static boolean selectable(Minecraft mc, LivingEntity e) {
        if (mc == null || mc.player == null || e == null) return false;
        if(e==mc.player)return true;
        String owner=mc.player.getUUID().toString();
        if (e instanceof TroopEntity t) return owner.equals(t.ownerId());
        if(isWorkerEntity(e)){
            String workerOwner=workerString(e,"ownerId");
            return owner.equals(workerOwner)||mc.hasSingleplayerServer();
        }
        if (isOwnedNpcEntity(e)) {
            String authority = npcControllerId(e);
            return owner.equals(authority) || (mc.hasSingleplayerServer() && authority.isBlank());
        }
        return false;
    }

    static List<UnitSelection.Screen> screenList(Minecraft mc) {
        List<UnitSelection.Screen> out = new ArrayList<>();
        if (vp == null) return out;
        int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
        java.util.Set<String> added = new java.util.HashSet<>();
        for (net.minecraft.world.entity.Entity en : mc.level.entitiesForRendering()) {
            if (!(en instanceof LivingEntity le) || !le.isAlive() || !selectable(mc, le)) continue;
            double[] p = Projection.project(vp, le.getX() - cam.x, le.getY() + le.getBbHeight() * 0.5 - cam.y, le.getZ() - cam.z, w, h);
            double scale = p[2] > 0 ? Math.max(7, 90 / p[2]) : 0;
            out.add(new UnitSelection.Screen(le.getUUID().toString(), typeOf(le), p[0], p[1], scale, p[2] > 0));
            added.add(le.getUUID().toString());
        }
        if (mc.player != null && mc.player.isAlive() && added.add(mc.player.getUUID().toString())) {
            LivingEntity player = mc.player;
            double[] p = Projection.project(vp, player.getX() - cam.x,
                    player.getY() + player.getBbHeight() * 0.5 - cam.y,
                    player.getZ() - cam.z, w, h);
            double scale = p[2] > 0 ? Math.max(9, 96 / p[2]) : 0;
            out.add(new UnitSelection.Screen(player.getUUID().toString(), typeOf(player), p[0], p[1], scale, p[2] > 0));
        }
        return out;
    }

    /** Strategic range for a detached camera; first-person remains at normal interaction reach. */
    static double pickRange() { return RIG.view.pickRange; }
    static double orderRange() { return RIG.view.orderRange; }
    private static double cursorRange(Minecraft mc) { return active ? orderRange() : 6.0D; }

    /** Ray information from the exact camera pose that rendered the current frame. */
    private record TerrainPick(Vec3 point, String reason) {}
    private record CursorPick(Vec3 origin, Vec3 direction, Vec3 end,
                              BlockHitResult blockHit, Vec3 surfacePoint, String surfaceSource) {}
    record CursorDebug(Vec3 camera, Vec3 direction, Vec3 rayEnd, HitResult target,
                       Vec3 point, double range, double screenX, double screenY,
                       int viewportWidth, int viewportHeight, String surfaceSource) {}

    private static double[] cursorRay(Minecraft mc, double sx, double sy) {
        if (mc == null || mc.getWindow() == null || invProjection == null || !renderedCameraValid) return null;
        int width = mc.getWindow().getGuiScaledWidth();
        int height = mc.getWindow().getGuiScaledHeight();
        if (width <= 0 || height <= 0 || !Double.isFinite(sx) || !Double.isFinite(sy)
                || sx < 0 || sy < 0 || sx >= width || sy >= height) return null;

        // Unproject through PROJECTION ONLY, then rotate the camera-space ray with
        // the exact right/up/look basis captured from the rendered Minecraft camera.
        // This avoids building a second approximate view matrix for picking.
        double[] local = Projection.ray(invProjection, sx, sy, width, height);
        if (local == null || local.length < 3 || !Double.isFinite(local[0])
                || !Double.isFinite(local[1]) || !Double.isFinite(local[2])) return null;

        // Perspective unprojection can return either depth ordering depending on the
        // active renderer projection (normal-Z or reversed-Z). The camera-forward
        // half-space is always local -Z, so normalize that convention before rotating.
        if (local[2] > 0.0D) local[2] = -local[2];
        Vec3 world = cameraRightBasis.scale(-local[0])
                .add(cameraUpBasis.scale(-local[1]))
                .add(cameraForwardBasis.scale(-local[2]));
        if (!Double.isFinite(world.x) || !Double.isFinite(world.y)
                || !Double.isFinite(world.z) || world.lengthSqr() < 1.0e-10D) return null;
        Vec3 normalized = world.normalize();
        return new double[]{normalized.x, normalized.y, normalized.z};
    }

    private static Vec3 cameraOrigin(Minecraft mc) {
        if (mc == null || !renderedCameraValid || cam == null
                || !Double.isFinite(cam.x) || !Double.isFinite(cam.y) || !Double.isFinite(cam.z)) return null;
        // Never substitute player eyes or a predicted rig position for the camera that rendered the pixel.
        return cam;
    }

    /**
     * If block clipping misses, intersect a downward ray with loaded terrain height.
     * Never invent player-Y coordinates for unloaded chunks: an unresolved surface is a MISS.
     */
    private static TerrainPick terrainSurfaceAt(Minecraft mc, Vec3 origin, Vec3 direction, double range) {
        if (direction.y >= -1.0e-5D) return new TerrainPick(null, "RAY_NOT_DOWNWARD");
        double distance = 0.0D;
        for (int i = 0; i < 24; i++) {
            if (distance > range) return new TerrainPick(null, "NO_SURFACE_WITHIN_RANGE");
            double x = origin.x + direction.x * distance;
            double z = origin.z + direction.z * distance;
            int bx = net.minecraft.util.Mth.floor(x), bz = net.minecraft.util.Mth.floor(z);
            BlockPos sample = new BlockPos(bx, mc.level.getMinBuildHeight() + 1, bz);
            if (!isChunkLoaded(mc.level, sample))
                return new TerrainPick(null, "UNLOADED_CHUNK " + (bx >> 4) + " " + (bz >> 4));
            int surfaceY = mc.level.getHeight(
                    net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
            double nextDistance = (surfaceY - origin.y) / direction.y;
            if (!(nextDistance > 0.0D && nextDistance <= range))
                return new TerrainPick(null, "NO_HEIGHT_INTERSECTION");
            Vec3 next = origin.add(direction.scale(nextDistance));
            if (Math.abs(next.x - x) < 0.20D && Math.abs(next.z - z) < 0.20D) {
                // Resolve a real standing column below foliage/overhangs. The heightmap
                // is only a candidate; require sturdy non-log ground and two collision-free
                // blocks for the unit. Never anchor a formation to a tree canopy.
                int firstFeetY = Math.min(surfaceY, mc.level.getMaxBuildHeight() - 2);
                int lowestFeetY = Math.max(mc.level.getMinBuildHeight() + 1, firstFeetY - 12);
                for (int feetY = firstFeetY; feetY >= lowestFeetY; feetY--) {
                    BlockPos feet = new BlockPos(bx, feetY, bz);
                    BlockPos floor = feet.below();
                    net.minecraft.world.level.block.state.BlockState support = mc.level.getBlockState(floor);
                    if (support.is(net.minecraft.tags.BlockTags.LOGS)
                            || support.is(net.minecraft.tags.BlockTags.LEAVES)
                            || !support.isFaceSturdy(mc.level, floor, net.minecraft.core.Direction.UP)
                            || !mc.level.getBlockState(feet).getCollisionShape(mc.level, feet).isEmpty()
                            || !mc.level.getBlockState(feet.above()).getCollisionShape(mc.level, feet.above()).isEmpty())
                        continue;
                    return new TerrainPick(new Vec3(next.x, feetY, next.z), "WALKABLE_HEIGHTMAP");
                }
                return new TerrainPick(null, "NO_WALKABLE_SURFACE");
            }
            distance = nextDistance;
        }
        return new TerrainPick(null, "HEIGHTMAP_DID_NOT_CONVERGE");
    }

    private static CursorPick cursorPick(Minecraft mc, double sx, double sy) {
        if (mc == null || mc.level == null || mc.player == null) return null;
        double[] ray = cursorRay(mc, sx, sy);
        Vec3 origin = cameraOrigin(mc);
        if (ray == null || origin == null) return null;
        Vec3 direction = new Vec3(ray[0], ray[1], ray[2]);
        if (!Double.isFinite(direction.x) || !Double.isFinite(direction.y)
                || !Double.isFinite(direction.z) || direction.lengthSqr() < 1.0e-10D) return null;
        double reach = cursorRange(mc);
        Vec3 end = origin.add(direction.scale(reach));
        BlockHitResult blockHit = mc.level.clip(new ClipContext(
                origin, end, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
        TerrainPick terrain = blockHit.getType() == HitResult.Type.MISS
                ? terrainSurfaceAt(mc, origin, direction, reach)
                : new TerrainPick(blockHit.getLocation(), "BLOCK");
        return new CursorPick(origin, direction, end, blockHit, terrain.point(), terrain.reason());
    }

    static Vec3 groundAt(Minecraft mc, double sx, double sy) {
        CursorPick cursor = cursorPick(mc, sx, sy);
        if (cursor == null || cursor.surfacePoint() == null) return null;
        if (cursor.blockHit().getType() != HitResult.Type.MISS) {
            // Formation/work ground points must be selected from above. A side-face
            // intersection is a wall coordinate, not a walkable terrain target.
            // Do not silently replace its height with the top of an unrelated column.
            if (cursor.blockHit().getDirection() != net.minecraft.core.Direction.UP) return null;
            Vec3 hit = cursor.blockHit().getLocation();
            return new Vec3(hit.x, hit.y, hit.z);
        }
        return cursor.surfacePoint();
    }

    private static HitResult resolveTarget(Minecraft mc, CursorPick cursor,
                                           java.util.function.Predicate<net.minecraft.world.entity.Entity> filter) {
        if (cursor == null) return null;
        Vec3 origin = cursor.origin(), end = cursor.end();
        double reach = cursorRange(mc);
        BlockHitResult blockHit = cursor.blockHit();
        // The terrain heightmap fallback is also an occluding surface. Without this
        // distance bound, an entity behind a terrain column could win the entity ray
        // merely because the vanilla collider clip missed that column.
        double nearestBlockDistance = blockHit.getType() != HitResult.Type.MISS
                ? origin.distanceToSqr(blockHit.getLocation())
                : cursor.surfacePoint() != null
                ? origin.distanceToSqr(cursor.surfacePoint()) : reach * reach;
        EntityHitResult entityHit = ProjectileUtil.getEntityHitResult(
                mc.player, origin, end, new AABB(origin, end).inflate(1.0D),
                entity -> entity != mc.player && entity.isPickable() && filter.test(entity),
                nearestBlockDistance);
        EntityHitResult selfHit = null;
        if (filter.test(mc.player) && mc.player.isPickable()) {
            java.util.Optional<Vec3> selfIntersection = mc.player.getBoundingBox().inflate(0.08D).clip(origin, end);
            if (selfIntersection.isPresent()
                    && (blockHit.getType() == HitResult.Type.MISS
                    || origin.distanceToSqr(selfIntersection.get()) < nearestBlockDistance))
                selfHit = new EntityHitResult(mc.player, selfIntersection.get());
        }
        double entityDistance = entityHit == null ? Double.POSITIVE_INFINITY
                : origin.distanceToSqr(entityHit.getLocation());
        double selfDistance = selfHit == null ? Double.POSITIVE_INFINITY
                : origin.distanceToSqr(selfHit.getLocation());
        if (selfDistance < entityDistance) return selfHit;
        if (entityHit != null && entityDistance < nearestBlockDistance) return entityHit;
        if (selfHit != null) return selfHit;
        return blockHit;
    }

    private static HitResult pickAt(Minecraft mc, double sx, double sy,
                                    java.util.function.Predicate<net.minecraft.world.entity.Entity> filter) {
        return resolveTarget(mc, cursorPick(mc, sx, sy), filter);
    }

    static CursorDebug cursorDebugAt(Minecraft mc, double sx, double sy) {
        CursorPick cursor = cursorPick(mc, sx, sy);
        if (cursor == null) return null;
        HitResult target = resolveTarget(mc, cursor, entity ->
                entity instanceof LivingEntity living
                        && (!(entity instanceof net.minecraft.world.entity.player.Player) || entity == mc.player));
        Vec3 point = target instanceof EntityHitResult entityHit ? entityHit.getLocation()
                : target instanceof BlockHitResult blockHit && blockHit.getType() == HitResult.Type.BLOCK
                ? blockHit.getLocation() : cursor.surfacePoint();
        return new CursorDebug(cursor.origin(), cursor.direction(), cursor.end(), target, point,
                cursorRange(mc), sx, sy, mc.getWindow().getGuiScaledWidth(),
                mc.getWindow().getGuiScaledHeight(),
                cursor.surfaceSource());
    }

    /**
     * Zoom around the world point currently under the cursor. The view direction
     * is unchanged by dolly zoom, so intersect its screen ray with the anchor
     * plane after changing distance and shift the focus by the resulting delta.
     */
    static void zoomAtCursor(Minecraft mc, double sx, double sy, double steps) {
        if (mc == null || mc.level == null || mc.player == null || invVp == null
                || !Double.isFinite(steps) || Math.abs(steps) < 1.0e-6) {
            if (Double.isFinite(steps)) RIG.zoomBy(steps);
            return;
        }
        Vec3 anchor = groundAt(mc, sx, sy);
        if (anchor == null) {
            RIG.zoomBy(steps);
            frame(mc);
            return;
        }
        double[] ray = Projection.ray(invVp, sx, sy,
                mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
        Vec3 direction = new Vec3(ray[0], ray[1], ray[2]);
        RIG.zoomBy(steps);
        double[] desired = RIG.positionRelativeToPlayer(mc.player.getY());
        Vec3 origin = new Vec3(desired[0], desired[1], desired[2]);
        if (Math.abs(direction.y) > 1.0e-5) {
            double distance = (anchor.y - origin.y) / direction.y;
            if (distance > 0.0 && distance < orderRange()) {
                Vec3 after = origin.add(direction.scale(distance));
                RIG.focusOn(RIG.fx + anchor.x - after.x, RIG.fz + anchor.z - after.z);
            }
        }
        RIG.clamp(mc.player.getX(), mc.player.getZ());
        frame(mc);
    }

    /** Exact block under the cursor; used for single-tree/single-vein orders rather than a nearby surface point. */
    static BlockPos blockAt(Minecraft mc, double sx, double sy) {
        if (mc == null || mc.level == null || mc.player == null) return null;
        CursorPick cursor = cursorPick(mc, sx, sy);
        if (cursor == null) return null;
        BlockHitResult block = cursor.blockHit();
        return block.getType() == HitResult.Type.BLOCK ? block.getBlockPos() : null;
    }

    /**
     * The single resolved target beneath the cursor. Entity and block selection,
     * hover feedback and RMB orders all consume this result instead of rebuilding
     * different target queries for the same screen coordinate.
     */
    static HitResult targetAt(Minecraft mc, double sx, double sy) {
        return pickAt(mc, sx, sy, entity ->
                entity instanceof LivingEntity living
                        && (!(entity instanceof net.minecraft.world.entity.player.Player) || entity == mc.player));
    }

    /** Friendly/owned living unit under the exact RTS camera ray, with terrain occlusion. */
    static LivingEntity friendlyAt(Minecraft mc, double sx, double sy) {
        HitResult hit = pickAt(mc, sx, sy,
                entity -> entity instanceof LivingEntity living && selectable(mc, living));
        return hit instanceof EntityHitResult entityHit
                && entityHit.getEntity() instanceof LivingEntity living ? living : null;
    }

    /** Hostile unit under the cursor only when the camera ray hits it before terrain. */
    static LivingEntity enemyAt(Minecraft mc, double sx, double sy) {
        // A player may explicitly order an attack against any non-owned living mob,
        // not only entities implementing Enemy (which excluded passive/neutral mobs).
        HitResult hit = pickAt(mc, sx, sy, entity ->
                entity instanceof LivingEntity living
                        && living != mc.player
                        && !(living instanceof net.minecraft.world.entity.player.Player)
                        && !selectable(mc, living));
        return hit instanceof EntityHitResult entityHit
                && entityHit.getEntity() instanceof LivingEntity living ? living : null;
    }

    /** Select only the controllable entity physically intersected by the active camera ray. */
    static boolean selectAt(Minecraft mc, double sx, double sy, boolean shift) {
        return selectTarget(mc, targetAt(mc, sx, sy), shift);
    }

    /** Apply selection from the exact hit result already resolved for this input frame. */
    static boolean selectTarget(Minecraft mc, HitResult hit, boolean shift) {
        String id = hit instanceof EntityHitResult entityHit
                && entityHit.getEntity() instanceof LivingEntity living && selectable(mc, living)
                ? entityHit.getEntity().getUUID().toString() : null;
        if (id == null) {
            if (!shift) { TYPED_SELECTION.clear(); SEL.clear(); pinPlayerBody(mc); CommandScreen.setSelectedSquad(""); }
            return false;
        }
        boolean alt = down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_LEFT_ALT)
                || down(mc.getWindow().getWindow(), GLFW.GLFW_KEY_RIGHT_ALT);
        if (wholeSquadSelection() || (RIG.view == CameraRig.View.HYBRID && alt)) {
            // Total War always selects the permanent roster; Hybrid exposes the same action as Alt-click.
            send(new OrderPacket(OrderPacket.SQUAD_SELECT, List.of(), 0, 0, 0,
                    "unit:" + id, false, shift ? 1 : 0));
        } else {
            // Warcraft mode keeps the clicked entity as an independent tactical unit.
            selectIndividual(id, shift);
        }
        return true;
    }

    /** In RTS camera mode the player's physical body is a pinned command recipient by default. */
    private static void pinPlayerBody(Minecraft mc) {
        if (!playerBodyParticipating || mc == null || mc.player == null || !mc.player.isAlive()) return;
        TYPED_SELECTION.addIndividuals(List.of(mc.player.getUUID().toString()));
        SEL.set(TYPED_SELECTION.entityIds());
    }

    private static void selectIndividual(String id, boolean additive) {
        if (id == null || id.isBlank()) return;
        TYPED_SELECTION.selectIndividual(id, additive);
        pinPlayerBody(Minecraft.getInstance());
        CommandScreen.setSelectedSquad("");
    }

    private static void togglePlayerBodyParticipation(Minecraft mc) {
        if (mc == null || mc.player == null) return;
        playerBodyParticipating = !playerBodyParticipating;
        String playerId = mc.player.getUUID().toString();
        if (playerBodyParticipating) TYPED_SELECTION.addIndividuals(List.of(playerId));
        else TYPED_SELECTION.removeIndividual(playerId);
        SEL.set(TYPED_SELECTION.entityIds());
        mc.player.displayClientMessage(Component.literal(playerBodyParticipating
                ? "Тело игрока участвует в групповых приказах (P — отключить)"
                : "Тело игрока исключено из новых групповых приказов; текущий приказ не отменён (P — включить)"), true);
    }

    /** Three camera/control profiles cycle together without touching army membership, selection or orders. */
    private static long lastProfileCycleTick = Long.MIN_VALUE;

    static String controlProfileName() {
        return switch (RIG.view) {
            case SKY, TOP_DOWN, STRATEGIC, TACTICS -> "WARCRAFT III";
            case FREE -> "TOTAL WAR II";
            case HYBRID -> "СОВМЕЩЁННЫЙ";
        };
    }

    static void cycleControlProfile(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null
                || (!active && !firstPersonCommand)) return;
        long tick = mc.level.getGameTime();
        if (lastProfileCycleTick != Long.MIN_VALUE && tick - lastProfileCycleTick < 2L) return;
        lastProfileCycleTick = tick;
        if (!active) enter(mc);
        CameraRig.View next = switch (RIG.view) {
            case SKY, TOP_DOWN, STRATEGIC, TACTICS -> CameraRig.View.FREE;
            case FREE -> CameraRig.View.HYBRID;
            case HYBRID -> CameraRig.View.SKY;
        };
        RIG.transitionTo(next);
        String description = switch (next) {
            case SKY -> "Warcraft III · RTS-выделение и команды";
            case FREE -> "Total War II · постоянные отряды и построения";
            case HYBRID -> "Совмещённый · свободная камера и оба уровня управления";
            default -> next.title;
        };
        mc.player.displayClientMessage(Component.literal(description + " · выделение и приказы сохранены"), true);
    }

    /** Only the dedicated Total War profile expands selection to the whole persistent squad. */
    static boolean wholeSquadSelection() {
        return active && RIG.view == CameraRig.View.FREE;
    }

    static void clearTypedCommandSelection() {
        TYPED_SELECTION.clear();
        SEL.clear();
        CommandScreen.setSelectedSquad("");
    }

    static int selectedCommandObjectCount() { return TYPED_SELECTION.objectCount(); }
    static CommandSelection.Snapshot typedSelectionSnapshot() {
        if (RIG.view != CameraRig.View.HYBRID || !TYPED_SELECTION.entityIds().equals(selected()))
            return new CommandSelection.Snapshot(Map.of(), selected());
        return TYPED_SELECTION.snapshot();
    }

    static void restoreTypedSelection(CommandSelection.Snapshot snapshot) {
        TYPED_SELECTION.restore(snapshot);
        pinPlayerBody(Minecraft.getInstance());
        SEL.set(TYPED_SELECTION.entityIds());
        CommandScreen.setSelectedSquad("");
    }

    static int selectedCommandSquadCount() { return TYPED_SELECTION.squadIds().size(); }
    static int selectedCommandIndividualCount() { return TYPED_SELECTION.individualIds().size(); }
    static Map<String, List<String>> selectedSquadMembers() { return TYPED_SELECTION.squads(); }

    static void setSelection(List<String> ids) {
        setSelection(ids, false);
    }

    static void setSelection(List<String> ids, boolean additive) {
        if (additive) {
            TYPED_SELECTION.addIndividuals(ids);
        } else {
            TYPED_SELECTION.replaceIndividuals(ids);
        }
        pinPlayerBody(Minecraft.getInstance());
        SEL.set(TYPED_SELECTION.entityIds());
        CommandScreen.setSelectedSquad("");
    }

    static List<String> selected() { return new ArrayList<>(SEL.selected()); }

    /** Friendly resident under the cursor, selected by the same physical ray as block commands. */
    static LivingEntity residentAt(Minecraft mc, double sx, double sy) {
        HitResult hit = pickAt(mc, sx, sy,
                entity -> entity instanceof LivingEntity living && isWorkerEntity(living));
        return hit instanceof EntityHitResult entityHit
                && entityHit.getEntity() instanceof LivingEntity living ? living : null;
    }


    // ---- вход и выход ----

    /** Public entry point used by the settlement HUD bridge; all management opens the same command workspace. */
    public static void openUnified() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null) return;
        // Opening RTS from the MAQAN workspace happens while a Screen is already
        // installed. The old null-screen guard silently ignored that legitimate path,
        // leaving a decorative RTS page with no camera controller behind it.
        if (!active) {
            firstPersonCommand = false;
            enter(mc);
            return;
        }
        if (!(mc.screen instanceof CommandScreen) && !isHostedCommandViewActive(mc))
            openCommandView(mc, new CommandScreen());
    }

    /** Public bridge for global workspace map-mode switching. */
    public static void closeUnified() {
        Minecraft mc = Minecraft.getInstance();
        if (active) exit(mc);
        firstPersonCommand = false;
    }

    private static boolean isPlatformWorkspace(Screen screen) {
        return screen != null && screen.getClass().getName().equals("dev.maqan.platform.client.PlatformShellScreen");
    }

    private static boolean isHostedCommandViewActive(Minecraft mc) {
        if (hostedCommandView == null || !isPlatformWorkspace(mc.screen)) return false;
        try {
            Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
            return Boolean.TRUE.equals(shell.getMethod("isHostedProviderViewActive", Screen.class)
                    .invoke(null, hostedCommandView));
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            return false;
        }
    }

    /**
     * Host the existing RTS command screen inside MAQAN's shared workspace when
     * Platform is installed. The troop addon remains optional and keeps its
     * standalone screen when the host is absent.
     */
    private static void openCommandView(Minecraft mc, CommandScreen view) {
        hostedCommandView = view;
        try {
            Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
            shell.getMethod("openProviderView", String.class, Screen.class)
                    .invoke(null, "wf_troops", view);
        } catch (ReflectiveOperationException | LinkageError unavailable) {
            mc.setScreen(view);
        }
    }

    static void enter(Minecraft mc) {
        if (active || mc.level == null || mc.player == null) return;
        boolean preserveSelection=firstPersonCommand;
        firstPersonCommand=false;
        active = true;
        // Never let a new RTS session reuse the previous world's last rendered ray.
        vp = null;
        invVp = null;
        invProjection = null;
        projection = null;
        renderedCameraValid = false;
        if(!preserveSelection){
            SEL.clear();
            // Player is the default controllable unit in RTS camera modes.
            selectIndividual(mc.player.getUUID().toString(), false);
            prevCamera = mc.options.getCameraType();
        }
        mc.options.setCameraType(CameraType.FIRST_PERSON);
        RIG.start(mc.player.getX(), mc.player.getZ(), mc.player.getYRot(), lastView);
        if (!restoreCamera(mc)) RIG.focusOn(mc.player.getX(), mc.player.getZ());
        lastView = RIG.view;
        cameraPositionInitialized = false;
        camEntity = new Marker(EntityType.MARKER, mc.level);                  // камера смотрит из этой сущности; игрок остаётся на месте
        lastFrame = System.nanoTime();
        frame(mc);
        mc.setCameraEntity(camEntity);
        openCommandView(mc, new CommandScreen());
        if (ModList.get().isLoaded("wf_settle")) mc.player.connection.sendCommand("wfsettle view hud");
    }

    private static boolean enterSelectedUnit(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null) return false;
        for (String raw : selected()) {
            java.util.UUID id;
            try { id = java.util.UUID.fromString(raw); } catch (RuntimeException invalid) { continue; }
            net.minecraft.world.entity.Entity entity = entityByUuid(mc, raw);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) continue;
            directUnitId = id;
            directCamera = new Marker(EntityType.MARKER, mc.level);
            directCameraYaw = mc.player.getYRot();
            lastPlayerMouseYaw = mc.player.getYRot();
            directCameraPitch = 32.0F;
            lastPlayerMousePitch = mc.player.getXRot();
            mc.options.setCameraType(CameraType.FIRST_PERSON);
            mc.setCameraEntity(directCamera);
            firstPersonCommand = true;
            active = false;
            updateDirectCamera(mc, mob);
            mc.player.displayClientMessage(Component.literal(
                    "Прямое управление юнитом: WASD · мышь — обзор/атака · ЛКМ — атака цели · 1–4 — способности · V — вернуться к армии"), false);
            sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(id.toString()),
                    OrderPacket.DIRECT_MOVE, 0, 0, 0, "", false, 0));
            return true;
        }
        return false;
    }

    private static void updateDirectCamera(Minecraft mc, Mob mob) {
        if (mc == null || mob == null || directCamera == null) return;
        double yaw = Math.toRadians(directCameraYaw);
        double distance = 7.5D;
        double x = mob.getX() - Math.sin(yaw) * distance;
        double z = mob.getZ() + Math.cos(yaw) * distance;
        directCamera.setPos(x, mob.getY() + 5.2D, z);
        directCamera.setYRot(directCameraYaw);
        directCamera.setXRot(directCameraPitch);
        mc.setCameraEntity(directCamera);
    }

    private static void leaveDirectUnit(Minecraft mc, boolean returnToRts) {
        if (directUnitId == null) return;
        String id = directUnitId.toString();
        sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(id),
                OrderPacket.DIRECT_RELEASE, 0, 0, 0, "", false, 0));
        directUnitId = null;
        directCombatState = null;
        directCamera = null;
        if (mc != null && mc.player != null) {
            mc.setCameraEntity(mc.player);
            mc.options.setCameraType(prevCamera);
        }
        if (returnToRts && mc != null && mc.player != null) {
            firstPersonCommand = false;
            enter(mc);
        } else if (mc != null && mc.player != null) {
            firstPersonCommand = true;
            mc.options.setCameraType(prevCamera);
        }
    }

    /** Accept only the currently controlled unit's server-authored combat snapshot. */
    public static void acceptDirectCombatState(dev.worldforge.troops.mc.DirectCombatStatePacket packet) {
        if (packet == null || directUnitId == null || !directUnitId.toString().equals(packet.unitId())) return;
        directCombatState = packet;
    }

    private static boolean directFirearmActive() {
        if (directCombatState == null) return false;
        String profile = directCombatState.weaponProfile();
        return profile != null && (profile.toLowerCase(java.util.Locale.ROOT).contains("tacz")
                || profile.toLowerCase(java.util.Locale.ROOT).contains("огнестрел")
                || profile.toLowerCase(java.util.Locale.ROOT).contains("firearm"));
    }

    /**
     * Isometric shooter aiming guide: a tether from the controlled unit's
     * lower screen anchor to a precise centre reticle. The actual hit target
     * remains Minecraft's camera ray result and is sent to the server by UUID.
     */
    private static void renderDirectFirearmReticle(net.minecraft.client.gui.GuiGraphics g, Minecraft mc) {
        if (g == null || mc == null || mc.player == null || directUnitId == null
                || active || !firstPersonCommand || !directFirearmActive()) return;
        int cx = mc.getWindow().getGuiScaledWidth() / 2;
        int cy = mc.getWindow().getGuiScaledHeight() / 2;
        boolean target = mc.hitResult instanceof EntityHitResult hit
                && hit.getEntity() instanceof LivingEntity living
                && !living.getUUID().equals(directUnitId)
                && (directPointAimMode || living.isAlive());
        int color = target ? 0xFFFF6655 : 0xFFE7F4FF;
        // Four-part reticle with a central point; no full-screen darkening.
        g.fill(cx - 1, cy - 9, cx + 2, cy - 3, color);
        g.fill(cx - 1, cy + 3, cx + 2, cy + 9, color);
        g.fill(cx - 9, cy - 1, cx - 3, cy + 2, color);
        g.fill(cx + 3, cy - 1, cx + 9, cy + 2, color);
        g.fill(cx - 1, cy - 1, cx + 2, cy + 2, target ? 0xFFFF4433 : 0xFF8BEAFF);
        if (target) {
            g.drawString(mc.font, "ЦЕЛЬ", cx + 13, cy - 4, 0xFFFF8A78, false);
        }
        g.drawString(mc.font, directPointAimMode ? "ТОЧКА" : "ЦЕЛЬ",
                cx + 13, cy + 8, 0xFFB9D5F0, false);
    }

    private static void renderDirectCombatHud(net.minecraft.client.gui.GuiGraphics graphics, Minecraft mc) {
        if (graphics == null || mc == null || mc.font == null || directUnitId == null
                || directCombatState == null || !directUnitId.toString().equals(directCombatState.unitId())) return;
        int width = mc.getWindow().getGuiScaledWidth();
        int height = mc.getWindow().getGuiScaledHeight();
        int panelW = 184, panelH = 58;
        int x = 10, y = height - 24 - panelH;
        graphics.fill(x, y, x + panelW, y + panelH, 0xB9000000);
        graphics.fill(x, y, x + panelW, y + 2, 0xFFB88A45);
        var state = directCombatState;
        String profile = state.controlProfile() + " · " + state.weaponProfile();
        graphics.drawString(mc.font, profile, x + 7, y + 5, 0xFFE8D5A8, false);
        int barX = x + 7, barW = 112, barH = 5;
        int healthY = y + 19;
        graphics.drawString(mc.font, "HP", barX, healthY - 1, 0xFFFF7777, false);
        graphics.fill(barX + 19, healthY + 1, barX + 19 + barW, healthY + 1 + barH, 0xFF3C2424);
        graphics.fill(barX + 19, healthY + 1,
                barX + 19 + (int)(barW * Math.max(0.0F, Math.min(1.0F, state.health() / state.maxHealth()))),
                healthY + 1 + barH, 0xFFCF4F4F);
        int staminaY = y + 31;
        graphics.drawString(mc.font, "ST", barX, staminaY - 1, 0xFFFFD36A, false);
        graphics.fill(barX + 19, staminaY + 1, barX + 19 + barW, staminaY + 1 + barH, 0xFF39301D);
        if (state.maxStamina() > 0)
            graphics.fill(barX + 19, staminaY + 1,
                    barX + 19 + (int)(barW * Math.max(0.0D, Math.min(1.0D, state.stamina() / state.maxStamina()))),
                    staminaY + 1 + barH, 0xFFE2B84D);
        int manaY = y + 43;
        graphics.drawString(mc.font, "MP", barX, manaY - 1, 0xFF78AFFF, false);
        graphics.fill(barX + 19, manaY + 1, barX + 19 + barW, manaY + 1 + barH, 0xFF202B42);
        if (state.maxMana() > 0)
            graphics.fill(barX + 19, manaY + 1,
                    barX + 19 + (int)(barW * Math.max(0.0D, Math.min(1.0D, state.mana() / state.maxMana()))),
                    manaY + 1 + barH, 0xFF568FE8);
        int abilityX = x + 145;
        for (int slot = 0; slot < 4; slot++) {
            int ay = y + 17 + slot * 10;
            graphics.fill(abilityX, ay - 2, abilityX + 29, ay + 8, 0xFF30343B);
            graphics.drawString(mc.font, Integer.toString(slot + 1), abilityX + 3, ay - 1, 0xFFFFFFFF, false);
            int cooldown = slot < state.cooldowns().size() ? state.cooldowns().get(slot) : 0;
            String label = slot < state.abilities().size() ? state.abilities().get(slot) : "—";
            String shortLabel = label.length() > 7 ? label.substring(0, 7) : label;
            graphics.drawString(mc.font, cooldown > 0 ? Integer.toString((cooldown + 19) / 20) + "s" : shortLabel,
                    abilityX + 33, ay - 1, cooldown > 0 ? 0xFFFFB66D : 0xFFD9E1EC, false);
        }
        if (!state.effects().isEmpty()) {
            String effects = "Эффекты: " + String.join(", ", state.effects());
            graphics.drawString(mc.font, mc.font.plainSubstrByWidth(effects, panelW - 12),
                    x + 7, y - 10, 0xFFB9D5F0, false);
        }
    }

    private static void tickDirectUnit(Minecraft mc) {
        if (directUnitId == null || mc == null || mc.player == null || mc.level == null) return;
        net.minecraft.world.entity.Entity raw = entityByUuid(mc, directUnitId.toString());
        if (!(raw instanceof Mob mob) || !mob.isAlive()) {
            leaveDirectUnit(mc, false);
            mc.player.displayClientMessage(Component.literal("Прямое управление завершено: юнит недоступен"), true);
            return;
        }
        // Keep the player's physical body stationary; the controlled Mob receives the input packet.
        mc.player.input.forwardImpulse = 0.0F;
        mc.player.input.leftImpulse = 0.0F;
        mc.player.input.jumping = false;
        mc.player.setDeltaMovement(Vec3.ZERO);
        // Minecraft routes mouse look through the local player even while the
        // camera entity is detached. Read its deltas but do not rotate/move its body.
        float mouseYaw = mc.player.getYRot();
        float mousePitch = mc.player.getXRot();
        directCameraYaw += net.minecraft.util.Mth.wrapDegrees(mouseYaw - lastPlayerMouseYaw);
        directCameraPitch = net.minecraft.util.Mth.clamp(directCameraPitch
                + net.minecraft.util.Mth.wrapDegrees(mousePitch - lastPlayerMousePitch), -5.0F, 65.0F);
        lastPlayerMouseYaw = mouseYaw;
        lastPlayerMousePitch = mousePitch;
        updateDirectCamera(mc, mob);
        while (DIRECT_HEAVY.consumeClick()) {
            if (mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof LivingEntity target)
                sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                        OrderPacket.DIRECT_HEAVY, 0, 0, 0, target.getUUID().toString(), false, 0));
        }
        while (DIRECT_PARRY.consumeClick())
            sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                    OrderPacket.DIRECT_PARRY, 0, 0, 0, "", false, 0));
        while (DIRECT_RELOAD.consumeClick())
            sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                    OrderPacket.DIRECT_RELOAD, 0, 0, 0, "", false, 0));
        while (DIRECT_FIRE_SELECT.consumeClick())
            sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                    OrderPacket.DIRECT_FIRE_SELECT, 0, 0, 0, "", false, 0));
        while (DIRECT_AIM_MODE.consumeClick()) {
            directPointAimMode = !directPointAimMode;
            mc.player.displayClientMessage(Component.literal(directPointAimMode
                    ? "Прицеливание: точечное" : "Прицеливание: по существу"), true);
        }
        while (DIRECT_RANGED.consumeClick()) {
            if (mc.hitResult instanceof EntityHitResult hit && hit.getEntity() instanceof LivingEntity target)
                sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                        OrderPacket.DIRECT_RANGED, 0, 0, 0, target.getUUID().toString(), false, 0));
        }
        for (int slot = 0; slot < DIRECT_ABILITIES.length; slot++) {
            while (DIRECT_ABILITIES[slot].consumeClick()) {
                HitResult hit = mc.hitResult;
                String target = hit instanceof EntityHitResult entityHit
                        && entityHit.getEntity() instanceof LivingEntity living
                        ? living.getUUID().toString() : "";
                sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                        OrderPacket.DIRECT_ABILITY, 0, 0, 0, target, false, slot));
            }
        }
        long tick = mc.level.getGameTime();
        if (tick - lastDirectInputTick < 2L) return;
        lastDirectInputTick = tick;
        double forward = (mc.options.keyUp.isDown() ? 1.0D : 0.0D)
                - (mc.options.keyDown.isDown() ? 1.0D : 0.0D);
        double strafe = (mc.options.keyLeft.isDown() ? 1.0D : 0.0D)
                - (mc.options.keyRight.isDown() ? 1.0D : 0.0D);
        double radians = Math.toRadians(directCameraYaw);
        double x = -Math.sin(radians) * forward - Math.cos(radians) * strafe;
        double z = Math.cos(radians) * forward - Math.sin(radians) * strafe;
        double length = Math.hypot(x, z);
        if (length > 1.0D) { x /= length; z /= length; }
        int flags = 0;
        if (mc.options.keySprint.isDown()) flags |= OrderPacket.DIRECT_SPRINT;
        if (mc.options.keyShift.isDown()) flags |= OrderPacket.DIRECT_CROUCH;
        if (mc.options.keyJump.consumeClick()) flags |= OrderPacket.DIRECT_JUMP;
        if (DIRECT_DODGE.isDown()) flags |= OrderPacket.DIRECT_DODGE;
        if (GLFW.glfwGetMouseButton(mc.getWindow().getWindow(), GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS)
            flags |= OrderPacket.DIRECT_BLOCK;
        sendDirect(new OrderPacket(OrderPacket.DIRECT_CONTROL, List.of(directUnitId.toString()),
                OrderPacket.DIRECT_MOVE, x, net.minecraft.util.Mth.wrapDegrees(directCameraYaw), z, "", false, flags));
    }

    /** Leave the RTS camera and return control to the player's body without discarding the current selection. */
    static void enterBodyCommand(Minecraft mc) {
        if (!active || mc == null || mc.player == null) return;
        if (!selected().contains(mc.player.getUUID().toString()) && enterSelectedUnit(mc)) {
            CommandScreen hosted = hostedCommandView;
            boolean inShell = isHostedCommandViewActive(mc);
            hostedCommandView = null;
            if (inShell && hosted != null) {
                try {
                    Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
                    shell.getMethod("closeEmbeddedProviderView", Screen.class).invoke(null, hosted);
                } catch (ReflectiveOperationException | LinkageError ignored) { }
            } else if (mc.screen instanceof CommandScreen) mc.setScreen(null);
            return;
        }
        persistCamera(mc);
        lastView = RIG.view;
        active = false; // Set first: removing the hosted view calls removed() synchronously.
        CommandScreen hosted = hostedCommandView;
        boolean inShell = isHostedCommandViewActive(mc);
        hostedCommandView = null;
        camEntity = null;
        mc.setCameraEntity(mc.player);
        mc.options.setCameraType(prevCamera);
        firstPersonCommand = true;
        if (inShell && hosted != null) {
            try {
                Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
                shell.getMethod("closeEmbeddedProviderView", Screen.class).invoke(null, hosted);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // Keep the MAQAN shell alive if its optional host bridge is unavailable.
            }
        } else if (mc.screen instanceof CommandScreen) {
            mc.setScreen(null);
        }
        mc.player.displayClientMessage(Component.literal(
                "Управление персонажем: WASD/мышь · ЛКМ выбрать · Shift+ЛКМ добавить · ПКМ приказ · Alt — круг команд · R вернуться в RTS"), false);
    }

    static void exit(Minecraft mc) {
        if (!active) return;
        cancelPlayerBodyOrder(mc);
        active = false; // Set first: removing the hosted view calls removed() synchronously.
        vp = null;
        invVp = null;
        invProjection = null;
        persistCamera(mc);
        lastView = RIG.view;
        TYPED_SELECTION.clear();
        SEL.clear();
        CommandScreen hosted = hostedCommandView;
        boolean inShell = isHostedCommandViewActive(mc);
        hostedCommandView = null;
        camEntity = null;
        if (mc.player != null) mc.setCameraEntity(mc.player);
        mc.options.setCameraType(prevCamera);
        if (inShell && hosted != null) {
            try {
                Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
                shell.getMethod("closeEmbeddedProviderView", Screen.class).invoke(null, hosted);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // The shell may have been removed already; camera restoration is still complete.
            }
        } else if (mc.screen instanceof CommandScreen) {
            mc.setScreen(null);
        }
    }

    /** A provider screen may be removed while another provider replaces it. Only the
     * currently hosted command view owns the camera lifecycle. */
    static void onCommandViewRemoved(CommandScreen view) {
        if (view == null || hostedCommandView != view || !active) return;
        Minecraft mc = Minecraft.getInstance();
        cancelPlayerBodyOrder(mc);
        active = false;
        vp = null;
        invVp = null;
        persistCamera(mc);
        cameraPositionInitialized = false;
        lastView = RIG.view;
        TYPED_SELECTION.clear();
        SEL.clear();
        hostedCommandView = null;
        camEntity = null;
        if (mc.player != null) mc.setCameraEntity(mc.player);
        mc.options.setCameraType(prevCamera);
    }

    /** Покадровое движение камеры: WASD / края экрана - сдвиг, Q/E - поворот, стрелки - поворот и наклон, Shift - быстрее. */
    static void frame(Minecraft mc) {
        if (!active || camEntity == null || mc.player == null || mc.level == null) return;
        long now = System.nanoTime();
        if (now - lastCameraPersistNanos >= CAMERA_PERSIST_INTERVAL_NANOS) persistCamera(mc);
        double dt = Math.min(0.1, (now - lastFrame) / 1e9);
        lastFrame = now;
        RIG.updateTransition(dt);
        long win = mc.getWindow().getWindow();
        // Resolve the actual embedded command view; mc.screen is the MAQAN shell.
        CommandScreen commandScreen = mc.screen instanceof CommandScreen standalone
                ? standalone : isHostedCommandViewActive(mc) ? hostedCommandView : null;
        boolean ui = commandScreen != null;
        double fwd = 0, right = 0;
        if (ui) {
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_W)) fwd += 1;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_S)) fwd -= 1;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_D)) right += 1;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_A)) right -= 1;
            double yaw = 0, pitch = 0;
            double rotationRate = RIG.view == CameraRig.View.HYBRID ? 120.0D
                    : RIG.view == CameraRig.View.FREE ? 105.0D : 75.0D;
            double pitchRate = RIG.view == CameraRig.View.HYBRID ? 75.0D : 42.0D;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_Q) || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT)) yaw -= rotationRate * dt;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_E) || InputConstants.isKeyDown(win, GLFW.GLFW_KEY_RIGHT)) yaw += rotationRate * dt;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_UP)) pitch -= pitchRate * dt;
            if (InputConstants.isKeyDown(win, GLFW.GLFW_KEY_DOWN)) pitch += pitchRate * dt;
            if (yaw != 0 || pitch != 0) RIG.rotate(yaw, pitch);
            if (mc.isWindowActive() && !commandScreen.busyWithMouse()) {
                double[] es = CameraRig.edgeScroll(commandScreen.mouseX(), commandScreen.mouseY(),
                        commandScreen.width, commandScreen.height);
                right += es[0]; fwd += es[1];
            }
        }
        boolean fast = InputConstants.isKeyDown(win, GLFW.GLFW_KEY_LEFT_SHIFT);
        RIG.pan(fwd, right, dt, fast);
        RIG.clamp(mc.player.getX(), mc.player.getZ());
        // Vertical camera placement is anchored to the live player position.
        // Terrain height at the map focus must never redefine the camera's Y coordinate.
        double[] p = RIG.positionRelativeToPlayer(mc.player.getY());
        if (!Double.isFinite(p[0]) || !Double.isFinite(p[1]) || !Double.isFinite(p[2])) return;

        // Keep the requested player-relative height exact. Obstruction/terrain
        // correction used to silently push the camera upward or underground.
        cameraSmoothX = p[0];
        cameraSmoothY = p[1];
        cameraSmoothZ = p[2];
        cameraPositionInitialized = true;

        camEntity.setPos(cameraSmoothX, cameraSmoothY, cameraSmoothZ);
        camEntity.xo = cameraSmoothX; camEntity.yo = cameraSmoothY; camEntity.zo = cameraSmoothZ;
        camEntity.xOld = cameraSmoothX; camEntity.yOld = cameraSmoothY; camEntity.zOld = cameraSmoothZ;
        camEntity.setYRot((float) RIG.yaw); camEntity.setXRot((float) RIG.pitch);
        camEntity.yRotO = (float) RIG.yaw; camEntity.xRotO = (float) RIG.pitch;
    }

    private static void drawFirstPersonCursorDebug(net.minecraft.client.gui.GuiGraphics g, Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null || mc.getWindow() == null) return;
        int w = mc.getWindow().getGuiScaledWidth(), h = mc.getWindow().getGuiScaledHeight();
        CursorDebug debug = cursorDebugAt(mc, w * 0.5D, h * 0.5D);
        int x = w / 2 + 12, y = h / 2 + 10;
        String target;
        int color = 0xFFF4D58A;
        if (debug == null) target = "ЛУЧ НЕДОСТУПЕН · камера ещё не захвачена";
        else if (debug.target() instanceof EntityHitResult entityHit) {
            var entity = entityHit.getEntity();
            target = "ЦЕЛЬ " + entity.getName().getString() + " · "
                    + fmt(debug.point().x) + " " + fmt(debug.point().y) + " " + fmt(debug.point().z);
            color = 0xFF78E6A3;
        } else if (debug.target() instanceof BlockHitResult blockHit
                && blockHit.getType() == HitResult.Type.BLOCK) {
            BlockPos pos = blockHit.getBlockPos();
            target = "БЛОК " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
        } else if (debug.point() != null) {
            target = "ПОВЕРХНОСТЬ " + fmt(debug.point().x) + " " + fmt(debug.point().y)
                    + " " + fmt(debug.point().z);
        } else target = "ПРОМАХ · поверхность не найдена / чанк не загружен";
        String camera = debug == null ? "CAM: нет данных" : "CAM "
                + fmt(debug.camera().x) + " " + fmt(debug.camera().y) + " " + fmt(debug.camera().z)
                + " · DIR " + fmt(debug.direction().x) + " " + fmt(debug.direction().y)
                + " " + fmt(debug.direction().z) + " · END "
                + fmt(debug.rayEnd().x) + " " + fmt(debug.rayEnd().y) + " " + fmt(debug.rayEnd().z);
        int width = Math.max(mc.font.width(target), mc.font.width(camera));
        g.fill(x - 4, y - 3, Math.min(w - 3, x + width + 4), y + 21, 0xCC101820);
        g.drawString(mc.font, target, x, y, color, false);
        g.drawString(mc.font, camera, x, y + 10, 0xFFB8C4D4, false);
    }

    private static String fmt(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    /** Stops only the physical player recipient; the rest of a mixed army keeps its current order. */
    private static void cancelPlayerBodyOrder(Minecraft mc) {
        if (mc == null || mc.player == null || !playerBodyOrderIssued) return;
        String id = mc.player.getUUID().toString();
        sendDirect(new OrderPacket(OrderPacket.ORDER, List.of(id), Squads.Kind.STOP.ordinal(),
                mc.player.getX(), mc.player.getZ(), "", false, 0));
        playerBodyOrderIssued = false;
        manualTakeoverLatched = false;
    }

    static final class Runtime {
        @SubscribeEvent
        public void matrices(RenderLevelStageEvent e) {
            if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
            float[] p = new float[16];
            e.getProjectionMatrix().get(p);
            double[] pm = new double[16];
            for (int i = 0; i < 16; i++) pm[i] = p[i];
            projection = pm.clone();
            // Capture the actual rendered camera orientation. Camera#getLookVector()
            // is the camera's local +Z axis (the view matrix's backward axis) on
            // Minecraft's camera quaternion; the entity view vector is the authoritative
            // forward direction. Align the rendered axis to it instead of assuming sign.
            org.joml.Vector3f renderedUp = e.getCamera().getUpVector();
            org.joml.Vector3f renderedLook = e.getCamera().getLookVector();
            Vec3 upAxis = new Vec3(renderedUp.x(), renderedUp.y(), renderedUp.z()).normalize();
            Vec3 lookAxis = new Vec3(renderedLook.x(), renderedLook.y(), renderedLook.z()).normalize();
            Minecraft mc = Minecraft.getInstance();
            net.minecraft.world.entity.Entity cameraEntity = mc.getCameraEntity();
            Vec3 entityForward = cameraEntity == null ? Vec3.ZERO : cameraEntity.getViewVector(1.0F).normalize();
            if (entityForward.lengthSqr() > 0.99D && lookAxis.dot(entityForward) < 0.0D)
                lookAxis = lookAxis.scale(-1.0D);
            // Keep the renderer's up direction, but orthogonalize the basis so that
            // projection, hover, selection and orders share one right-handed frame.
            Vec3 rightAxis = lookAxis.cross(upAxis).normalize();
            upAxis = rightAxis.cross(lookAxis).normalize();
            double[] view = Projection.viewFromCameraAxes(
                    rightAxis.x, rightAxis.y, rightAxis.z,
                    upAxis.x, upAxis.y, upAxis.z,
                    lookAxis.x, lookAxis.y, lookAxis.z);
            if (view == null || rightAxis.lengthSqr() < 0.99D || upAxis.lengthSqr() < 0.99D
                    || lookAxis.lengthSqr() < 0.99D) {
                vp = null;
                invVp = null;
                invProjection = null;
                renderedCameraValid = false;
                return;
            }
            vp = Projection.mul(pm, view);
            invVp = Projection.invert(vp);
            invProjection = Projection.invert(pm);
            cameraRightBasis = rightAxis;
            cameraUpBasis = upAxis;
            cameraForwardBasis = lookAxis;
            cam = e.getCamera().getPosition();
            renderedCameraValid = invVp != null && invProjection != null && cam != null
                    && Double.isFinite(cam.x) && Double.isFinite(cam.y) && Double.isFinite(cam.z)
                    && cameraRightBasis.lengthSqr() > 0.99D && cameraUpBasis.lengthSqr() > 0.99D
                    && cameraForwardBasis.lengthSqr() > 0.99D;
            renderConstructionGhost(e);
            renderDirectFirearmWorldGuide(e);
        }

        /** Draws the actual world-space shot guide from the controlled unit to the camera ray impact. */
        private void renderDirectFirearmWorldGuide(RenderLevelStageEvent event) {
            Minecraft mc = Minecraft.getInstance();
            if (directUnitId == null || !firstPersonCommand || active || !directFirearmActive()
                    || mc.level == null || !renderedCameraValid || mc.hitResult == null
                    || mc.hitResult.getType() == HitResult.Type.MISS) return;
            net.minecraft.world.entity.Entity raw = entityByUuid(mc, directUnitId.toString());
            if (!(raw instanceof Mob controlled) || !controlled.isAlive()) return;
            Vec3 from = controlled.getEyePosition(event.getPartialTick());
            Vec3 to = mc.hitResult.getLocation();
            if (from.distanceToSqr(to) < 0.01D) return;
            PoseStack pose = event.getPoseStack();
            Vec3 camera = event.getCamera().getPosition();
            pose.pushPose();
            pose.translate(-camera.x, -camera.y, -camera.z);
            VertexConsumer lines = mc.renderBuffers().bufferSource().getBuffer(RenderType.lines());
            boolean entityTarget = mc.hitResult instanceof EntityHitResult entityHit
                    && entityHit.getEntity() instanceof LivingEntity living
                    && living.isAlive() && !living.getUUID().equals(directUnitId);
            ghostLine(lines, pose.last().pose(), entityTarget ? 1.0F : 0.25F,
                    entityTarget ? 0.28F : 0.85F, entityTarget ? 0.22F : 1.0F,
                    210, (float) from.x, (float) from.y, (float) from.z,
                    (float) to.x, (float) to.y, (float) to.z);
            pose.popPose();
            mc.renderBuffers().bufferSource().endBatch(RenderType.lines());
        }

        /** Render the selected schematic as translucent world-space block volumes, not a 2D map overlay. */
        private void renderConstructionGhost(RenderLevelStageEvent event) {
            Minecraft mc = Minecraft.getInstance();
            List<BuildGhostBlock> blocks = BUILD_GHOST;
            List<ConstructionClearanceMarker> clearance = CONSTRUCTION_CLEARANCE;
            List<ConstructionBuilderMarker> builders = CONSTRUCTION_BUILDERS;
            if (!active || mc.level == null || !renderedCameraValid
                    || (blocks.isEmpty() && clearance.isEmpty() && builders.isEmpty())) return;
            PoseStack pose = event.getPoseStack();
            Vec3 camera = event.getCamera().getPosition();
            var buffers = mc.renderBuffers().bufferSource();
            RenderType type = RenderType.debugQuads();
            VertexConsumer vertices = buffers.getBuffer(type);
            VertexConsumer lineVertices = buffers.getBuffer(RenderType.lines());
            int alpha = BUILD_GHOST_ALPHA;
            pose.pushPose();
            pose.translate(-camera.x, -camera.y, -camera.z);
            int drawn = 0;
            for (BuildGhostBlock ghost : blocks) {
                BlockPos pos = ghost.pos();
                if (!isChunkLoaded(mc.level, pos)) continue;
                pose.pushPose();
                pose.translate(pos.getX(), pos.getY(), pos.getZ());
                // Use the actual block state's collision shape: stairs, slabs, walls,
                // fences and other non-cubic blocks no longer appear as full cubes.
                int rgb = ghost.obstructed() ? BUILD_GHOST_INVALID_RGB : BUILD_GHOST_VALID_RGB;
                float red = ((rgb >> 16) & 255) / 255.0F;
                float green = ((rgb >> 8) & 255) / 255.0F;
                float blue = (rgb & 255) / 255.0F;
                if (ghost.empty()) {
                    // Empty voxel is a wireframe volume, not a fake solid block.
                    drawGhostWireBox(lineVertices, pose.last().pose(), 0.25F, 0.82F, 1.0F,
                            Math.max(48, alpha / 2), 0.03, 0.03, 0.03, 0.97, 0.97, 0.97);
                } else if (!ghost.missingBlockId().isEmpty()) {
                    // Preserve the missing registry ID and make the unresolved cell obvious.
                    drawGhostWireBox(lineVertices, pose.last().pose(), 1.0F, 0.12F, 0.82F,
                            Math.max(96, alpha), 0.02, 0.02, 0.02, 0.98, 0.98, 0.98);
                } else {
                    var shape = ghost.state().getShape(mc.level, pos);
                    List<AABB> boxes = shape.toAabbs();
                    if (boxes.isEmpty()) {
                        drawGhostBox(vertices, pose.last().pose(), red, green, blue, alpha,
                                0, 0, 0, 1, 1, 1);
                    } else {
                        int shapeParts = Math.min(12, boxes.size());
                        for (int part = 0; part < shapeParts; part++) {
                            AABB box = boxes.get(part);
                            drawGhostBox(vertices, pose.last().pose(), red, green, blue, alpha,
                                    box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ);
                        }
                    }
                }
                pose.popPose();
                // Match the server's bounded preview payload. The old 1024 cap silently
                // hid most of a valid 8192-voxel blueprint even when the client had received it.
                if (++drawn >= 8192) break;
            }
            // Obstruction markers are anchored to the exact world block being cleared.
            // Red volume marks the obstacle; a green strip shows the worker's persisted progress.
            int marked = 0;
            for (ConstructionClearanceMarker task : clearance) {
                BlockPos pos = new BlockPos(task.x(), task.y(), task.z());
                if (!isChunkLoaded(mc.level, pos) || mc.level.getBlockState(pos).isAir()) {
                    if (pos.equals(SELECTED_CLEARANCE)) SELECTED_CLEARANCE = null;
                    continue;
                }
                pose.pushPose();
                pose.translate(task.x(), task.y(), task.z());
                drawGhostBox(vertices, pose.last().pose(), 1.0F, 0.16F, 0.12F, 105,
                        0.04, 0.04, 0.04, 0.96, 0.96, 0.96);
                float progress = net.minecraft.util.Mth.clamp(task.progress(), 0, 100) / 100.0F;
                if (progress > 0.0F) drawGhostBox(vertices, pose.last().pose(), 0.20F, 0.95F, 0.48F, 210,
                        0.06, 1.02, 0.06, 0.06 + 0.88 * progress, 1.08, 0.94);
                pose.popPose();

                // Worker-to-obstacle route hint: a lightweight dotted world-space guide.
                double dx = task.x() + 0.5D - task.workerX();
                double dy = task.y() + 0.5D - task.workerY();
                double dz = task.z() + 0.5D - task.workerZ();
                double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                int segments = Math.min(32, Math.max(1, (int) Math.ceil(distance / 1.5D)));
                for (int segment = 0; segment <= segments; segment += 2) {
                    double t = segment / (double) segments;
                    double rx = task.workerX() + dx * t - camera.x;
                    double ry = task.workerY() + dy * t - camera.y;
                    double rz = task.workerZ() + dz * t - camera.z;
                    pose.pushPose();
                    pose.translate(task.workerX() + dx * t, task.workerY() + dy * t, task.workerZ() + dz * t);
                    drawGhostBox(vertices, pose.last().pose(), 0.24F, 0.82F, 1.0F, 190,
                            -0.07, -0.07, -0.07, 0.07, 0.07, 0.07);
                    pose.popPose();
                }
                pose.pushPose();
                pose.translate(task.workerX(), task.workerY(), task.workerZ());
                drawGhostBox(vertices, pose.last().pose(), 0.24F, 0.82F, 1.0F, 210,
                        -0.22, 0.02, -0.22, 0.22, 1.85, 0.22);
                pose.popPose();
                if (++marked >= 128) break;
            }
            // Active building crew and their current next blueprint block.
            int builderCount = 0;
            for (ConstructionBuilderMarker builder : builders) {
                BlockPos workerPos = BlockPos.containing(builder.x(), builder.y(), builder.z());
                BlockPos targetPos = BlockPos.containing(builder.targetX(), builder.targetY(), builder.targetZ());
                if (!isChunkLoaded(mc.level, workerPos) || !isChunkLoaded(mc.level, targetPos)) continue;
                double dx = builder.targetX() + 0.5D - builder.x();
                double dy = builder.targetY() + 0.5D - builder.y();
                double dz = builder.targetZ() + 0.5D - builder.z();
                double distance = Math.sqrt(dx * dx + dy * dy + dz * dz);
                int segments = Math.min(24, Math.max(1, (int) Math.ceil(distance / 1.5D)));
                for (int segment = 0; segment <= segments; segment += 2) {
                    double t = segment / (double) segments;
                    pose.pushPose();
                    pose.translate(builder.x() + dx * t, builder.y() + dy * t, builder.z() + dz * t);
                    drawGhostBox(vertices, pose.last().pose(), 0.24F, 0.82F, 1.0F, 185,
                            -0.055, -0.055, -0.055, 0.055, 0.055, 0.055);
                    pose.popPose();
                }
                pose.pushPose();
                pose.translate(builder.x(), builder.y(), builder.z());
                drawGhostBox(vertices, pose.last().pose(), 0.15F, 0.72F, 1.0F, 220,
                        -0.20, 0.02, -0.20, 0.20, 1.75, 0.20);
                pose.popPose();
                pose.pushPose();
                pose.translate(builder.targetX(), builder.targetY(), builder.targetZ());
                drawGhostBox(vertices, pose.last().pose(), 0.25F, 0.95F, 0.48F, 220,
                        0.05, 0.05, 0.05, 0.95, 0.95, 0.95);
                pose.popPose();
                if (++builderCount >= 64) break;
            }
            pose.popPose();
            buffers.endBatch(type);
            buffers.endBatch(RenderType.lines());
        }

        private static void drawGhostWireBox(VertexConsumer out, org.joml.Matrix4f matrix,
                                                float r, float g, float b, int a,
                                                double minX, double minY, double minZ,
                                                double maxX, double maxY, double maxZ) {
            float x0=(float)minX, y0=(float)minY, z0=(float)minZ;
            float x1=(float)maxX, y1=(float)maxY, z1=(float)maxZ;
            ghostLine(out,matrix,r,g,b,a,x0,y0,z0,x1,y0,z0); ghostLine(out,matrix,r,g,b,a,x1,y0,z0,x1,y0,z1);
            ghostLine(out,matrix,r,g,b,a,x1,y0,z1,x0,y0,z1); ghostLine(out,matrix,r,g,b,a,x0,y0,z1,x0,y0,z0);
            ghostLine(out,matrix,r,g,b,a,x0,y1,z0,x1,y1,z0); ghostLine(out,matrix,r,g,b,a,x1,y1,z0,x1,y1,z1);
            ghostLine(out,matrix,r,g,b,a,x1,y1,z1,x0,y1,z1); ghostLine(out,matrix,r,g,b,a,x0,y1,z1,x0,y1,z0);
            ghostLine(out,matrix,r,g,b,a,x0,y0,z0,x0,y1,z0); ghostLine(out,matrix,r,g,b,a,x1,y0,z0,x1,y1,z0);
            ghostLine(out,matrix,r,g,b,a,x1,y0,z1,x1,y1,z1); ghostLine(out,matrix,r,g,b,a,x0,y0,z1,x0,y1,z1);
        }

        private static void ghostLine(VertexConsumer out, org.joml.Matrix4f matrix,
                                      float r,float g,float b,int a,
                                      float x1,float y1,float z1,float x2,float y2,float z2) {
            out.vertex(matrix,x1,y1,z1).color(r,g,b,a).normal(0.0F,1.0F,0.0F).endVertex();
            out.vertex(matrix,x2,y2,z2).color(r,g,b,a).normal(0.0F,1.0F,0.0F).endVertex();
        }

        private static void drawGhostBox(VertexConsumer out, org.joml.Matrix4f matrix,
                                          float r, float g, float b, int a,
                                          double minX, double minY, double minZ,
                                          double maxX, double maxY, double maxZ) {
            float x0=(float)minX, y0=(float)minY, z0=(float)minZ;
            float x1=(float)maxX, y1=(float)maxY, z1=(float)maxZ;
            ghostQuad(out, matrix, r,g,b,a, x0,y0,z0, x1,y0,z0, x1,y0,z1, x0,y0,z1);
            ghostQuad(out, matrix, r,g,b,a, x0,y1,z0, x0,y1,z1, x1,y1,z1, x1,y1,z0);
            ghostQuad(out, matrix, r,g,b,a, x0,y0,z0, x0,y1,z0, x1,y1,z0, x1,y0,z0);
            ghostQuad(out, matrix, r,g,b,a, x0,y0,z1, x1,y0,z1, x1,y1,z1, x0,y1,z1);
            ghostQuad(out, matrix, r,g,b,a, x0,y0,z0, x0,y0,z1, x0,y1,z1, x0,y1,z0);
            ghostQuad(out, matrix, r,g,b,a, x1,y0,z0, x1,y1,z0, x1,y1,z1, x1,y0,z1);
        }

        private static void ghostQuad(VertexConsumer out, org.joml.Matrix4f matrix,
                                      float r,float g,float b,int a,
                                      float x1,float y1,float z1,float x2,float y2,float z2,
                                      float x3,float y3,float z3,float x4,float y4,float z4) {
            out.vertex(matrix,x1,y1,z1).color(r,g,b,a).endVertex();
            out.vertex(matrix,x2,y2,z2).color(r,g,b,a).endVertex();
            out.vertex(matrix,x3,y3,z3).color(r,g,b,a).endVertex();
            out.vertex(matrix,x4,y4,z4).color(r,g,b,a).endVertex();
        }

        @SubscribeEvent
        public void renderTick(TickEvent.RenderTickEvent e) {
            if (e.phase == TickEvent.Phase.START && active) frame(Minecraft.getInstance());
        }

        @SubscribeEvent
        public void hand(RenderHandEvent e) { if (active) e.setCanceled(true); }

        @SubscribeEvent
        public void overlay(RenderGuiOverlayEvent.Pre e) {
            if (!e.getOverlay().id().equals(VanillaGuiOverlay.CROSSHAIR.id())) return;
            if (active) {
                e.setCanceled(true);
                return;
            }
            if (firstPersonCommand) drawFirstPersonCursorDebug(e.getGuiGraphics(), Minecraft.getInstance());
        }

        @SubscribeEvent
        public void directCombatHud(RenderGuiOverlayEvent.Post e) {
            if (directUnitId == null || active || !firstPersonCommand) return;
            if (e.getOverlay().id().equals(VanillaGuiOverlay.HOTBAR.id())) {
                Minecraft mc = Minecraft.getInstance();
                renderDirectCombatHud(e.getGuiGraphics(), mc);
                renderDirectFirearmReticle(e.getGuiGraphics(), mc);
            }
        }

        @SubscribeEvent
        public void logout(ClientPlayerNetworkEvent.LoggingOut e) {
            if (active) persistCamera(Minecraft.getInstance());
            active = false; firstPersonCommand = false; directCombatState = null; directUnitId = null; camEntity = null; renderedCameraValid = false;
            playerBodyOrderIssued = false; manualTakeoverLatched = false;
            invProjection = null;
            cameraPositionInitialized = false;
            hostedCommandView = null; TYPED_SELECTION.clear(); SEL.clear();
            COMMAND_ROUTES.clear(); COMMAND_ROUTE_ISSUED.clear();
        }

        @SubscribeEvent
        public void interaction(InputEvent.InteractionKeyMappingTriggered e) {
            firstPersonInput(Minecraft.getInstance(), e);
        }

    /** Manual first-person movement takes authority back from an outstanding RTS body order. */
    private static void takeBackPlayerBodyControl(Minecraft mc) {
        if (mc == null || mc.player == null || mc.level == null || active || mc.screen != null) {
            manualTakeoverLatched = false;
            return;
        }
        boolean moving = mc.options.keyUp.isDown() || mc.options.keyDown.isDown()
                || mc.options.keyLeft.isDown() || mc.options.keyRight.isDown()
                || mc.options.keyJump.isDown();
        if (!moving) {
            manualTakeoverLatched = false;
            return;
        }
        if (manualTakeoverLatched || !playerBodyOrderIssued) return;
        manualTakeoverLatched = true;
        String id = mc.player.getUUID().toString();
        sendDirect(new OrderPacket(OrderPacket.ORDER, List.of(id), Squads.Kind.STOP.ordinal(),
                mc.player.getX(), mc.player.getZ(), "", false, 0));
        mc.player.displayClientMessage(Component.literal(
                "Обычное управление возвращено; приказ тела остановлен"), true);
    }

        @SubscribeEvent
        public void tick(TickEvent.ClientTickEvent e) {
            if (e.phase != TickEvent.Phase.END) return;
            Minecraft mc = Minecraft.getInstance();
            if (mc.player == null || mc.level == null) {
                if (!lastWorkspaceProvider.isBlank()) PlatformWorkspaceBridge.clear(lastWorkspaceProvider);
                lastWorkspaceProvider = "";
                lastWorkspaceSelection = "";
                active = false;
                firstPersonCommand = false;
                camEntity = null;
                renderedCameraValid = false;
                invProjection = null;
                return;
            }
            publishWorkspaceSelection(mc);
            if (directUnitId != null) tickDirectUnit(mc);
            takeBackPlayerBodyControl(mc);
            while (CAMPAIGN_MANAGEMENT.consumeClick()) {
                if (mc.screen == null || mc.screen instanceof CommandScreen)
                    mc.setScreen(new CampaignManagementScreen());
            }
            updateCommandRoutes(mc);
            boolean radialHeld = RADIAL_COMMAND.isDown();
            if (!radialHeld) radialSuppressed = false;
            if (mc.screen instanceof RadialCommandScreen radial) {
                if (!radialHeld) {
                    radial.commit();
                    mc.setScreen(null);
                }
            } else if (firstPersonCommand && !active && mc.screen == null
                    && radialHeld && !radialSuppressed && !SEL.selected().isEmpty()) {
                mc.setScreen(new RadialCommandScreen());
            }
            while (PLAYER_BODY_TOGGLE.consumeClick()) {
                if (active || firstPersonCommand) togglePlayerBodyParticipation(mc);
            }
            while (MODE_CYCLE.consumeClick()) {
                // Tab is reserved for the active command profile only; normal gameplay
                // keeps Minecraft's scoreboard binding untouched.
                if (firstPersonCommand && (mc.screen == null || isPlatformWorkspace(mc.screen))
                        || active && isHostedCommandViewActive(mc))
                    cycleControlProfile(mc);
            }
            while (CONTROL_SUBJECT.consumeClick()) {
                if (mc.screen != null && !isPlatformWorkspace(mc.screen)) continue;
                if (active) {
                    if (enterSelectedUnit(mc)) {
                        CommandScreen hosted = hostedCommandView;
                        boolean inShell = isHostedCommandViewActive(mc);
                        hostedCommandView = null;
                        if (inShell && hosted != null) {
                            try {
                                Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
                                shell.getMethod("closeEmbeddedProviderView", Screen.class).invoke(null, hosted);
                            } catch (ReflectiveOperationException | LinkageError ignored) { }
                        } else if (mc.screen instanceof CommandScreen) mc.setScreen(null);
                    } else if (selected().contains(mc.player.getUUID().toString())) {
                        enterBodyCommand(mc);
                    } else {
                        mc.player.displayClientMessage(Component.literal(
                                "Выберите доступного вам юнита или своё тело в RTS"), true);
                    }
                } else if (directUnitId != null) {
                    leaveDirectUnit(mc, true);
                } else if (firstPersonCommand) {
                    enter(mc);
                } else if (mc.screen == null) {
                    mc.player.displayClientMessage(Component.literal(
                            "Сначала откройте RTS клавишей R, затем выберите себя или добавьте своё тело в выделение"), true);
                }
            }
            while (TOGGLE.consumeClick()) if (mc.screen == null && !active) {
                enter(mc);
            }
            if (active && !(mc.screen instanceof CommandScreen) && !isHostedCommandViewActive(mc))
                exit(mc); // Exit only when the embedded command view is no longer active.
            if (active) {
                java.util.Set<String> alive = new java.util.HashSet<>();
                for (net.minecraft.world.entity.Entity en : mc.level.entitiesForRendering())
                    if (en.isAlive()) alive.add(en.getUUID().toString());
                // The local player may not be in entitiesForRendering() while the
                // detached RTS camera is active; never prune their own body from selection.
                if (mc.player.isAlive()) alive.add(mc.player.getUUID().toString());
                SEL.retain(alive);
            }
        }
    }
}
