package dev.worldforge.settle.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.settle.mc.SettleWand;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.LevelRenderer;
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

/** Server-authored block-by-block preview for the existing settlement wand. */
public final class SettlePreviewRenderer {
    private record Cell(int x, int y, int z, BlockState state) {}
    private record Preview(String dimension, int sx, int sy, int sz, int heightOffset, List<Cell> cells) {}
    private static volatile Preview preview = new Preview("", 0, 0, 0, 0, List.of());

    private SettlePreviewRenderer() {}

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

    public static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.player == null || mc.hitResult == null) return;
        if (!(mc.player.getMainHandItem().getItem() instanceof SettleWand)
                && !(mc.player.getOffhandItem().getItem() instanceof SettleWand)) return;
        Preview current = preview;
        if (current.cells().isEmpty() || !current.dimension().equals(mc.level.dimension().location().toString())) return;
        if (!(mc.hitResult instanceof BlockHitResult blockHit) || mc.hitResult.getType() != HitResult.Type.BLOCK) return;

        BlockPos anchor = blockHit.getBlockPos();
        int baseY = mc.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                anchor.getX(), anchor.getZ()) - 1 + current.heightOffset();
        int minX = dev.worldforge.settle.mc.Blueprints.anchorMin(anchor.getX(), current.sx());
        int minZ = dev.worldforge.settle.mc.Blueprints.anchorMin(anchor.getZ(), current.sz());
        var cameraPos = event.getCamera().getPosition();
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
        for (Cell cell : current.cells()) {
            BlockPos pos = new BlockPos(minX + cell.x(), baseY + cell.y(), minZ + cell.z());
            if (cameraPos.distanceToSqr(pos.getCenter()) > 64.0D * 64.0D || !mc.level.hasChunkAt(pos)) continue;
            boolean clear = clearCell(mc, pos, cell.state());
            float red = clear ? 0.18F : 1.0F, green = clear ? 1.0F : 0.12F, blue = 0.18F;
            float x0 = pos.getX() + 0.025F, y0 = pos.getY() + 0.025F, z0 = pos.getZ() + 0.025F;
            float x1 = pos.getX() + 0.975F, y1 = pos.getY() + 0.975F, z1 = pos.getZ() + 0.975F;
            drawCube(fill, pose.last(), x0,y0,z0,x1,y1,z1, red,green,blue,0.24F);
            LevelRenderer.renderLineBox(pose, lines, new AABB(x0,y0,z0,x1,y1,z1), red,green,blue,0.82F);
        }
        buffers.endBatch(RenderType.debugFilledBox());
        buffers.endBatch(RenderType.lines());
        RenderSystem.depthMask(true);
        RenderSystem.enableCull();
        RenderSystem.disableBlend();
        pose.popPose();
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
