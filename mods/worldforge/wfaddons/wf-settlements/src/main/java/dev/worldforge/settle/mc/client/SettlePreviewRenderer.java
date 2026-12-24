package dev.worldforge.settle.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.settle.mc.SettleWand;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Server-authored block-by-block preview for the existing settlement wand. */
public final class SettlePreviewRenderer {
    private record Cell(int x, int y, int z, BlockState state) {}
    private record Preview(String dimension, int sx, int sy, int sz, int heightOffset, List<Cell> cells) {}
    public record Site(int uid, String name, String state, int progress, int placed, int total,
                       int builders, int x, int y, int z, int sx, int sy, int sz, boolean paused) {
        public AABB bounds() { return new AABB(x, y, z, x + sx, y + sy, z + sz); }
    }
    private static volatile List<Site> sites = List.of();
    private static volatile Site hoveredSite;
    private static volatile net.minecraft.world.phys.Vec3 hoveredPoint;
    private static volatile Preview preview = new Preview("", 0, 0, 0, 0, List.of());
    private static final Object SETTINGS_LOCK = new Object();
    private static final Path SETTINGS_FILE = net.minecraftforge.fml.loading.FMLPaths.CONFIGDIR.get()
            .resolve("worldforge").resolve("settlement-preview.properties");
    private static volatile boolean settingsLoaded;
    private static volatile int ghostAlpha = 72;
    private static volatile int obstacleAlpha = 190;
    private static volatile int palette = 0;

    private SettlePreviewRenderer() {}

    private static void loadSettings() {
        if (settingsLoaded) return;
        synchronized (SETTINGS_LOCK) {
            if (settingsLoaded) return;
            Properties properties = new Properties();
            try {
                if (Files.isRegularFile(SETTINGS_FILE))
                    try (var input = Files.newInputStream(SETTINGS_FILE)) { properties.load(input); }
                ghostAlpha = clamp(properties.getProperty("ghost_alpha"), 72, 20, 180);
                obstacleAlpha = clamp(properties.getProperty("obstacle_alpha"), 190, 40, 255);
                palette = clamp(properties.getProperty("palette"), 0, 0, 2);
            } catch (Exception error) {
                dev.worldforge.settle.mc.SettleMod.LOGGER.warn("wf_settle: preview settings load failed: {}", error.toString());
            }
            settingsLoaded = true;
        }
    }

    private static int clamp(String raw, int fallback, int min, int max) {
        try { return Math.max(min, Math.min(max, Integer.parseInt(raw))); }
        catch (RuntimeException ignored) { return fallback; }
    }

    private static void saveSettings() {
        Properties properties = new Properties();
        properties.setProperty("ghost_alpha", Integer.toString(ghostAlpha));
        properties.setProperty("obstacle_alpha", Integer.toString(obstacleAlpha));
        properties.setProperty("palette", Integer.toString(palette));
        try {
            Files.createDirectories(SETTINGS_FILE.getParent());
            try (var output = Files.newOutputStream(SETTINGS_FILE)) {
                properties.store(output, "MAQAN settlement blueprint preview");
            }
        } catch (Exception error) {
            dev.worldforge.settle.mc.SettleMod.LOGGER.warn("wf_settle: preview settings save failed: {}", error.toString());
        }
    }

    public static String settingsLabel() {
        loadSettings();
        return "Призрак " + (ghostAlpha * 100 / 255) + "% · помехи " + (obstacleAlpha * 100 / 255)
                + "% · палитра " + (palette + 1);
    }

    public static void cycleGhostAlpha() {
        loadSettings();
        ghostAlpha = ghostAlpha >= 160 ? 40 : ghostAlpha + 20;
        saveSettings();
    }

    public static void cycleObstacleAlpha() {
        loadSettings();
        obstacleAlpha = obstacleAlpha >= 240 ? 60 : obstacleAlpha + 30;
        saveSettings();
    }

    public static void cyclePalette() {
        loadSettings();
        palette = (palette + 1) % 3;
        saveSettings();
    }

    @SuppressWarnings("unchecked")
    public static void accept(String payload) {
        try {
            Map<String, Object> root = (Map<String, Object>) Json.parse(payload);
            Minecraft mc = Minecraft.getInstance();
            if (mc.level == null) return;
            String dimension = String.valueOf(root.getOrDefault("dimension", ""));
            int sx = number(root.get("sx")), sy = number(root.get("sy")), sz = number(root.get("sz"));
            int heightOffset = Math.max(-64, Math.min(64, number(root.get("height_offset"))));
            List<Cell> cells = new ArrayList<>();
            Object raw = root.get("blocks");
            if (raw instanceof List<?> blocks) for (Object value : blocks) {
                if (!(value instanceof Map<?, ?> row)) continue;
                String stateText = row.get("state") instanceof String s ? s : "";
                if (stateText.isBlank()) continue;
                BlockState state = BlockStateParser.parseForBlock(
                        mc.level.registryAccess().lookupOrThrow(Registries.BLOCK), stateText, false).blockState();
                cells.add(new Cell(number(row.get("x")), number(row.get("y")),
                        number(row.get("z")), state));
            }
            preview = new Preview(dimension, sx, sy, sz, heightOffset, List.copyOf(cells));
        } catch (Exception error) {
            preview = new Preview("", 0, 0, 0, 0, List.of());
            dev.worldforge.settle.mc.SettleMod.LOGGER.warn("wf_settle: preview decode failed: {}", error.toString());
        }
    }

    private static int number(Object value) { return value instanceof Number n ? n.intValue() : 0; }

    @SuppressWarnings("unchecked")
    public static void acceptSites(String payload) {
        try {
            Map<String, Object> root = (Map<String, Object>) Json.parse(payload);
            Object raw = root.get("construction_sites");
            List<Site> next = new ArrayList<>();
            if (raw instanceof List<?> rows) for (Object value : rows) {
                if (!(value instanceof Map<?, ?> row)) continue;
                int sx = Math.max(1, number(row.get("sx"))), sy = Math.max(1, number(row.get("sy")));
                int sz = Math.max(1, number(row.get("sz")));
                next.add(new Site(number(row.get("uid")),
                        String.valueOf(row.containsKey("name") ? row.get("name") : "Здание"),
                        String.valueOf(row.containsKey("state") ? row.get("state") : "—"),
                        number(row.get("progress")), number(row.get("placed")), number(row.get("total")),
                        number(row.get("builders")), number(row.get("x")), number(row.get("y")),
                        number(row.get("z")), sx, sy, sz, Boolean.TRUE.equals(row.get("paused"))));
            }
            sites = List.copyOf(next);
        } catch (RuntimeException error) {
            dev.worldforge.settle.mc.SettleMod.LOGGER.warn("wf_settle: site snapshot decode failed: {}", error.toString());
        }
    }

    public static Site hoveredSite() { return hoveredSite; }

    /** RTS ground-click resolver for the complete horizontal footprint of a persistent ghost. */
    public static Site siteAtColumn(int blockX, int blockZ) {
        Site best = null;
        for (Site site : sites) {
            if (blockX < site.x() || blockX >= site.x() + site.sx()
                    || blockZ < site.z() || blockZ >= site.z() + site.sz()) continue;
            if (best == null || site.y() > best.y()) best = site;
        }
        return best;
    }

    public static void updateHover() {
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.screen != null) {
            hoveredSite = null; hoveredPoint = null; return;
        }
        net.minecraft.world.phys.Vec3 start = mc.player.getEyePosition(1.0F);
        net.minecraft.world.phys.Vec3 end = start.add(mc.player.getViewVector(1.0F).scale(8.0D));
        Site best = null;
        net.minecraft.world.phys.Vec3 bestPoint = null;
        double bestDistance = Double.MAX_VALUE;
        String dimension = mc.level.dimension().location().toString();
        for (Site site : sites) {
            if (!site.bounds().intersects(new AABB(start, end).inflate(0.01D))) continue;
            var hit = site.bounds().clip(start, end);
            if (hit.isEmpty()) continue;
            double distance = start.distanceToSqr(hit.get());
            if (distance < bestDistance) { best = site; bestPoint = hit.get(); bestDistance = distance; }
        }
        hoveredSite = best;
        hoveredPoint = bestPoint;
    }

    public static void clickHoveredSite() {
        Site site = hoveredSite;
        net.minecraft.world.phys.Vec3 point = hoveredPoint;
        if (site == null || point == null) return;
        dev.worldforge.mod.client.ClientViews.command("wfsettle inspect "
                + net.minecraft.util.Mth.floor(point.x) + " "
                + net.minecraft.util.Mth.floor(point.y) + " "
                + net.minecraft.util.Mth.floor(point.z));
    }

    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null) return;
        Site selected = hoveredSite;
        if (selected != null) {
            var camera = event.getCamera().getPosition();
            PoseStack highlightPose = event.getPoseStack();
            highlightPose.pushPose();
            highlightPose.translate(-camera.x, -camera.y, -camera.z);
            VertexConsumer outline = mc.renderBuffers().bufferSource().getBuffer(RenderType.lines());
            AABB bounds = selected.bounds().inflate(0.025D);
            LevelRenderer.renderLineBox(highlightPose, outline, bounds, 1.0F, 0.82F, 0.25F, 1.0F);
            mc.renderBuffers().bufferSource().endBatch(RenderType.lines());
            highlightPose.popPose();
        }
        if (mc.hitResult == null) return;
        if (!(mc.player.getMainHandItem().getItem() instanceof SettleWand)
                && !(mc.player.getOffhandItem().getItem() instanceof SettleWand)) return;
        Preview current = preview;
        if (current.cells().isEmpty() || !current.dimension().equals(mc.level.dimension().location().toString())) return;
        if (!(mc.hitResult instanceof BlockHitResult blockHit) || mc.hitResult.getType() != HitResult.Type.BLOCK) return;

        BlockPos anchor = blockHit.getBlockPos();
        int baseY = anchor.getY() + (blockHit.getDirection() == net.minecraft.core.Direction.UP ? 1 : 0)
                + current.heightOffset();
        int minX = dev.worldforge.settle.mc.Blueprints.anchorMin(anchor.getX(), current.sx());
        int minZ = dev.worldforge.settle.mc.Blueprints.anchorMin(anchor.getZ(), current.sz());
        var cameraPos = event.getCamera().getPosition();
        loadSettings();
        PoseStack pose = event.getPoseStack();
        pose.pushPose();
        pose.translate(-cameraPos.x, -cameraPos.y, -cameraPos.z);
        RenderSystem.enableBlend();
        RenderSystem.defaultBlendFunc();
        RenderSystem.disableCull();
        RenderSystem.depthMask(false);
        var buffers = mc.renderBuffers().bufferSource();
        VertexConsumer fill = buffers.getBuffer(RenderType.debugFilledBox());
        VertexConsumer lines = buffers.getBuffer(RenderType.lines());
        List<Cell> clearCells = new ArrayList<>(), blockedCells = new ArrayList<>();
        for (Cell cell : current.cells()) {
            BlockPos pos = new BlockPos(minX + cell.x(), baseY + cell.y(), minZ + cell.z());
            if (cameraPos.distanceToSqr(pos.getCenter()) > 64.0D * 64.0D || !mc.level.hasChunkAt(pos)) continue;
            boolean clear = clearCell(mc, pos, cell.state());
            (clear ? clearCells : blockedCells).add(cell);
            float red = clear ? (palette == 2 ? 0.35F : 0.18F) : (palette == 1 ? 1.0F : 1.0F);
            float green = clear ? (palette == 1 ? 0.85F : 1.0F) : (palette == 2 ? 0.30F : 0.12F);
            float blue = clear ? (palette == 1 ? 1.0F : 0.18F) : (palette == 0 ? 0.18F : 0.35F);
            float alpha = (clear ? ghostAlpha : obstacleAlpha) / 255.0F;
            float x0 = pos.getX() + 0.025F, y0 = pos.getY() + 0.025F, z0 = pos.getZ() + 0.025F;
            float x1 = pos.getX() + 0.975F, y1 = pos.getY() + 0.975F, z1 = pos.getZ() + 0.975F;
            drawCube(fill, pose.last(), x0,y0,z0,x1,y1,z1, red,green,blue,alpha * 0.42F);
            LevelRenderer.renderLineBox(pose, lines, new AABB(x0,y0,z0,x1,y1,z1),
                    red,green,blue,Math.min(1.0F, alpha + 0.25F));
        }
        buffers.endBatch(RenderType.debugFilledBox());
        buffers.endBatch(RenderType.lines());

        // Render the actual baked block models, not generic cubes. This preserves stairs,
        // slabs, fences, modded geometry and each block's own model/texture.
        renderModels(mc, pose, buffers, clearCells, minX, baseY, minZ, cameraPos, true);
        renderModels(mc, pose, buffers, blockedCells, minX, baseY, minZ, cameraPos, false);

        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
        pose.popPose();
    }

    private static void renderModels(Minecraft mc, PoseStack pose,
                                     net.minecraft.client.renderer.MultiBufferSource.BufferSource buffers,
                                     List<Cell> cells, int minX, int baseY, int minZ,
                                     net.minecraft.world.phys.Vec3 cameraPos, boolean clear) {
        if (cells.isEmpty()) return;
        if (clear) RenderSystem.setShaderColor(palette == 2 ? 0.45F : 0.72F,
                palette == 1 ? 0.88F : 1.0F, palette == 1 ? 1.0F : 0.72F,
                ghostAlpha / 255.0F);
        else RenderSystem.setShaderColor(1.0F, palette == 2 ? 0.28F : 0.18F, 0.18F,
                obstacleAlpha / 255.0F);
        for (Cell cell : cells) {
            BlockPos pos = new BlockPos(minX + cell.x(), baseY + cell.y(), minZ + cell.z());
            pose.pushPose();
            pose.translate(pos.getX(), pos.getY(), pos.getZ());
            mc.getBlockRenderer().renderSingleBlock(cell.state(), pose, buffers,
                    LightTexture.FULL_BRIGHT, OverlayTexture.NO_OVERLAY);
            pose.popPose();
        }
        buffers.endBatch();
        RenderSystem.setShaderColor(1.0F, 1.0F, 1.0F, 1.0F);
    }

    private static boolean clearCell(Minecraft mc, BlockPos pos, BlockState expected) {
        BlockState current = mc.level.getBlockState(pos);
        boolean replaceable = current.isAir() || current.canBeReplaced()
                || current.is(net.minecraft.tags.BlockTags.LEAVES)
                || current.is(net.minecraft.tags.BlockTags.DIRT)
                || current.is(net.minecraft.tags.BlockTags.SAND)
                || current.is(net.minecraft.tags.BlockTags.BASE_STONE_OVERWORLD)
                || current.is(Blocks.GRAVEL) || current.is(Blocks.SNOW) || current.equals(expected);
        if (!replaceable && (mc.level.getBlockEntity(pos) != null || current.getDestroySpeed(mc.level, pos) < 0.0F)) return false;
        if (!expected.getCollisionShape(mc.level, pos).isEmpty()
                && !mc.level.getEntities((Entity) null, new AABB(pos),
                entity -> entity.isAlive() && !entity.isSpectator()).isEmpty()) return false;
        return true;
    }

    private static void drawCube(VertexConsumer out, PoseStack.Pose pose,
                                 float x0,float y0,float z0,float x1,float y1,float z1,
                                 float r,float g,float b,float a) {
        face(out,pose,r,g,b,a,x0,y0,z0, x0,y1,z0, x1,y1,z0, x1,y0,z0);
        face(out,pose,r,g,b,a,x0,y0,z1, x1,y0,z1, x1,y1,z1, x0,y1,z1);
        face(out,pose,r,g,b,a,x0,y0,z0, x1,y0,z0, x1,y0,z1, x0,y0,z1);
        face(out,pose,r,g,b,a,x0,y1,z0, x0,y1,z1, x1,y1,z1, x1,y1,z0);
        face(out,pose,r,g,b,a,x0,y0,z0, x0,y0,z1, x0,y1,z1, x0,y1,z0);
        face(out,pose,r,g,b,a,x1,y0,z0, x1,y1,z0, x1,y1,z1, x1,y0,z1);
    }

    private static void face(VertexConsumer out, PoseStack.Pose pose, float r,float g,float b,float a,float... xyz) {
        for (int i=0;i<xyz.length;i+=3)
            out.vertex(pose.pose(),xyz[i],xyz[i+1],xyz[i+2]).color(r,g,b,a).endVertex();
    }
}
