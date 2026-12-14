package dev.worldforge.people.mc.client;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.math.Axis;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.inventory.InventoryMenu;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared, render-thread GLB preview for WorldForge workbenches.
 *
 * The CPU loader owns parsing and validation; this class owns only transient GPU
 * preview rendering. It does not create entities or alter canonical world-object IDs.
 */
public final class GlbPreviewRenderer {
    private static final ResourceLocation WHITE_TEXTURE =
            new ResourceLocation("wf_people", "textures/misc/model_preview_white");
    private static boolean textureReady;

    private GlbPreviewRenderer() {}

    public static boolean isDecoded(String modelId) {
        return NpcModelCatalog.decoded(modelId).isPresent();
    }

    public static boolean render(GuiGraphics graphics, String modelId,
                                 int x, int y, int width, int height, float partialTick) {
        GlbModelLoader.Model model = NpcModelCatalog.decoded(modelId).orElse(null);
        if (model == null || model.meshes().isEmpty() || width < 12 || height < 12) return false;
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null || !RenderSystem.isOnRenderThread()) return false;
        ensureWhiteTexture(minecraft);

        float[] bounds = bounds(model);
        float extent = Math.max(bounds[3] - bounds[0],
                Math.max(bounds[4] - bounds[1], bounds[5] - bounds[2]));
        if (!Float.isFinite(extent) || extent < 1.0e-6F) return false;

        PoseStack pose = graphics.pose();
        pose.pushPose();
        pose.translate(x + width * 0.5F, y + height * 0.5F, 180.0F);
        float fit = Math.min(width, height) * 0.39F / extent;
        pose.scale(fit, -fit, fit);
        pose.mulPose(Axis.YP.rotationDegrees((minecraft.level.getGameTime() + partialTick) * 1.15F));
        pose.mulPose(Axis.XP.rotationDegrees(-13.0F));
        pose.translate(-(bounds[0] + bounds[3]) * 0.5F,
                -(bounds[1] + bounds[4]) * 0.5F,
                -(bounds[2] + bounds[5]) * 0.5F);

        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        RenderType renderType = RenderType.entityCutoutNoCull(WHITE_TEXTURE);
        VertexConsumer vertices = buffers.getBuffer(renderType);
        Matrix4f matrix = pose.last().pose();
        Matrix3f normalMatrix = pose.last().normal();

        for (GlbModelLoader.Mesh mesh : model.meshes()) {
            for (GlbModelLoader.Primitive primitive : mesh.primitives()) {
                emitPrimitive(vertices, matrix, normalMatrix, primitive, model.materials());
            }
        }
        buffers.endBatch(renderType);
        pose.popPose();
        RenderSystem.enableDepthTest();
        return true;
    }

    private static void ensureWhiteTexture(Minecraft minecraft) {
        if (textureReady) return;
        NativeImage pixels = new NativeImage(1, 1, false);
        pixels.setPixelRGBA(0, 0, 0xFFFFFFFF);
        DynamicTexture texture = new DynamicTexture(pixels);
        minecraft.getTextureManager().register(WHITE_TEXTURE, texture);
        textureReady = true;
    }

    private static float[] bounds(GlbModelLoader.Model model) {
        float minX = Float.POSITIVE_INFINITY, minY = Float.POSITIVE_INFINITY, minZ = Float.POSITIVE_INFINITY;
        float maxX = Float.NEGATIVE_INFINITY, maxY = Float.NEGATIVE_INFINITY, maxZ = Float.NEGATIVE_INFINITY;
        for (GlbModelLoader.Mesh mesh : model.meshes()) {
            for (GlbModelLoader.Primitive primitive : mesh.primitives()) {
                float[] p = primitive.positions();
                for (int i = 0; i + 2 < p.length; i += 3) {
                    minX = Math.min(minX, p[i]); maxX = Math.max(maxX, p[i]);
                    minY = Math.min(minY, p[i + 1]); maxY = Math.max(maxY, p[i + 1]);
                    minZ = Math.min(minZ, p[i + 2]); maxZ = Math.max(maxZ, p[i + 2]);
                }
            }
        }
        return new float[]{minX, minY, minZ, maxX, maxY, maxZ};
    }

    private static void emitPrimitive(VertexConsumer out, Matrix4f pose, Matrix3f normalPose,
                                      GlbModelLoader.Primitive primitive,
                                      java.util.List<GlbModelLoader.Material> materials) {
        float[] positions = primitive.positions();
        float[] normals = primitive.normals();
        int[] indices = primitive.indices();
        float red = 0.82F, green = 0.84F, blue = 0.88F, alpha = 1.0F;
        int materialIndex = primitive.material();
        if (materialIndex >= 0 && materialIndex < materials.size()) {
            float[] color = materials.get(materialIndex).baseColor();
            if (color.length >= 4) {
                red = color[0]; green = color[1]; blue = color[2]; alpha = color[3];
            }
        }
        for (int i = 0; i + 2 < indices.length; i += 3) {
            int ia = indices[i], ib = indices[i + 1], ic = indices[i + 2];
            float nx = 0, ny = 1, nz = 0;
            if (normals.length >= (Math.max(ia, Math.max(ib, ic)) + 1) * 3) {
                nx = normals[ia * 3]; ny = normals[ia * 3 + 1]; nz = normals[ia * 3 + 2];
            } else {
                float ax = positions[ib * 3] - positions[ia * 3];
                float ay = positions[ib * 3 + 1] - positions[ia * 3 + 1];
                float az = positions[ib * 3 + 2] - positions[ia * 3 + 2];
                float bx = positions[ic * 3] - positions[ia * 3];
                float by = positions[ic * 3 + 1] - positions[ia * 3 + 1];
                float bz = positions[ic * 3 + 2] - positions[ia * 3 + 2];
                nx = ay * bz - az * by; ny = az * bx - ax * bz; nz = ax * by - ay * bx;
                float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
                if (length > 1.0e-7F) { nx /= length; ny /= length; nz /= length; }
            }
            // entityCutoutNoCull consumes quads. A repeated fourth vertex closes each triangle
            // without introducing a second surface or requiring a custom shader pipeline.
            vertex(out, pose, normalPose, positions, ia, nx, ny, nz, red, green, blue, alpha);
            vertex(out, pose, normalPose, positions, ib, nx, ny, nz, red, green, blue, alpha);
            vertex(out, pose, normalPose, positions, ic, nx, ny, nz, red, green, blue, alpha);
            vertex(out, pose, normalPose, positions, ic, nx, ny, nz, red, green, blue, alpha);
        }
    }

    private static void vertex(VertexConsumer out, Matrix4f pose, Matrix3f normalPose,
                               float[] positions, int index, float nx, float ny, float nz,
                               float red, float green, float blue, float alpha) {
        out.vertex(pose, positions[index * 3], positions[index * 3 + 1], positions[index * 3 + 2])
                .color(red, green, blue, alpha)
                .uv(0.5F, 0.5F)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(LightTexture.FULL_BRIGHT)
                .normal(normalPose, nx, ny, nz)
                .endVertex();
    }
}
