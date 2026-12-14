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
import net.minecraft.server.packs.resources.Resource;
import dev.worldforge.people.Character;
import java.io.InputStream;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.texture.OverlayTexture;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;

import java.util.HashSet;
import java.util.Set;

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
    private static final Map<String, ResourceLocation> TEXTURES = new ConcurrentHashMap<>();
    public enum View { FULL_BODY, BUST, HEAD }

    private GlbPreviewRenderer() {}

    public static boolean isDecoded(String modelId) {
        return NpcModelCatalog.decoded(modelId).isPresent();
    }

    public static boolean render(GuiGraphics graphics, String modelId,
                                 int x, int y, int width, int height, float partialTick) {
        return renderProfile(graphics, modelId, x, y, width, height, View.FULL_BODY, 0.0F, 1.0F, partialTick);
    }

    /** String-based bridge signature keeps optional addons independent from this enum type. */
    public static boolean renderProfile(GuiGraphics graphics, String modelId,
                                        int x, int y, int width, int height, String view,
                                        float yawDegrees, float zoom, float partialTick) {
        View parsed;
        try { parsed = View.valueOf(view == null ? "FULL_BODY" : view.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { parsed = View.FULL_BODY; }
        return renderProfile(graphics, modelId, x, y, width, height, parsed, yawDegrees, zoom, partialTick);
    }

    public static boolean renderProfile(GuiGraphics graphics, String modelId,
                                        int x, int y, int width, int height, View view,
                                        float yawDegrees, float zoom, float partialTick) {
        GlbModelLoader.Model model = resolveModel(modelId);
        if (model == null || model.meshes().isEmpty() || width < 12 || height < 12) return false;
        Minecraft minecraft = Minecraft.getInstance();
        if (!RenderSystem.isOnRenderThread()) return false;
        ResourceLocation texture = textureFor(minecraft, modelId);
        float[] bounds = bounds(model);
        float fullHeight = bounds[4] - bounds[1];
        float modelWidth = bounds[3] - bounds[0];
        if (!Float.isFinite(fullHeight) || !Float.isFinite(modelWidth)
                || fullHeight < 1.0e-6F || modelWidth < 1.0e-6F) return false;

        float cropBottom = bounds[1], cropTop = bounds[4];
        if (view == View.BUST) cropBottom = bounds[1] + fullHeight * 0.42F;
        else if (view == View.HEAD) cropBottom = bounds[1] + fullHeight * 0.66F;
        float cropHeight = cropTop - cropBottom;
        float centerY = (cropBottom + cropTop) * 0.5F;
        float centerX = (bounds[0] + bounds[3]) * 0.5F;
        float centerZ = (bounds[2] + bounds[5]) * 0.5F;
        float depth = Math.max(1.0e-5F, bounds[5] - bounds[2]);
        float fit = Math.min(width / Math.max(modelWidth, depth), height / cropHeight) * 0.78F;
        fit *= Math.max(0.45F, Math.min(3.0F, zoom));
        if (!Float.isFinite(fit)) return false;

        PoseStack pose = graphics.pose();
        graphics.enableScissor(x, y, x + width, y + height);
        pose.pushPose();
        pose.translate(x + width * 0.5F, y + height * 0.53F, 180.0F);
        pose.scale(fit, -fit, fit);
        pose.mulPose(Axis.YP.rotationDegrees(yawDegrees));
        pose.mulPose(Axis.XP.rotationDegrees(view == View.FULL_BODY ? -7.0F : -3.0F));
        pose.translate(-centerX, -centerY, -centerZ);

        MultiBufferSource.BufferSource buffers = minecraft.renderBuffers().bufferSource();
        RenderType renderType = RenderType.entityCutoutNoCull(texture);
        VertexConsumer vertices = buffers.getBuffer(renderType);
        if (model.nodes().isEmpty()) {
            for (GlbModelLoader.Mesh mesh : model.meshes())
                emitMesh(vertices, pose.last().pose(), pose.last().normal(), mesh, model);
        } else {
            Set<Integer> visited = new HashSet<>();
            for (int node = 0; node < model.nodes().size(); node++) {
                boolean child = false;
                for (GlbModelLoader.Node candidate : model.nodes()) {
                    for (int childIndex : candidate.children()) {
                        if (childIndex == node) { child = true; break; }
                    }
                    if (child) break;
                }
                if (!child) renderNode(pose, vertices, model, node, visited, 0);
            }
            for (int node = 0; node < model.nodes().size(); node++)
                if (!visited.contains(node)) renderNode(pose, vertices, model, node, visited, 0);
        }
        buffers.endBatch(renderType);
        pose.popPose();
        graphics.disableScissor();
        RenderSystem.enableDepthTest();
        return true;
    }

    public static boolean renderCharacter(GuiGraphics graphics, Character character,
                                          int x, int y, int width, int height,
                                          View view, float yaw, float zoom, float partialTick) {
        if (character == null) return false;
        Object raw = character.props.get("visual.model_profile");
        String profile = raw instanceof String value ? value.trim() : "";
        if (profile.isBlank()) {
            Object profession = character.props.get("profession");
            if (profession instanceof String value)
                profile = NpcModelCatalog.findByTag("profession", value).orElse("");
        }
        if (profile.isBlank()) profile = NpcModelCatalog.findByTag("role",
                view == View.HEAD ? "portrait" : "character").orElse("");
        return renderProfile(graphics, profile, x, y, width, height, view, yaw, zoom, partialTick);
    }

    public static boolean renderByTag(GuiGraphics graphics, String key, String value,
                                      int x, int y, int width, int height,
                                      String view, float partialTick) {
        View parsed;
        try { parsed = View.valueOf(view == null ? "FULL_BODY" : view.trim().toUpperCase(java.util.Locale.ROOT)); }
        catch (IllegalArgumentException invalid) { parsed = View.FULL_BODY; }
        return renderByTag(graphics, key, value, x, y, width, height, parsed, partialTick);
    }

    public static boolean renderByTag(GuiGraphics graphics, String key, String value,
                                      int x, int y, int width, int height,
                                      View view, float partialTick) {
        String profile = NpcModelCatalog.findByTag(key, value).orElse("");
        return renderProfile(graphics, profile, x, y, width, height, view, 0.0F, 1.0F, partialTick);
    }

    private static ResourceLocation textureFor(Minecraft minecraft, String modelId) {
        ensureWhiteTexture(minecraft);
        NpcModelCatalog.Definition definition = NpcModelCatalog.find(modelId).orElse(null);
        if (definition == null || definition.texture() == null) return WHITE_TEXTURE;
        String key = modelId + "@" + NpcModelCatalog.generation();
        ResourceLocation cached = TEXTURES.get(key);
        if (cached != null) return cached;
        try {
            java.util.Optional<Resource> resource = minecraft.getResourceManager().getResource(definition.texture());
            if (resource.isEmpty()) return WHITE_TEXTURE;
            ResourceLocation textureId = new ResourceLocation("wf_people",
                    "preview/" + Integer.toUnsignedString(key.hashCode(), 36));
            try (InputStream stream = resource.get().open()) {
                NativeImage image = NativeImage.read(stream);
                minecraft.getTextureManager().register(textureId, new DynamicTexture(image));
            }
            TEXTURES.put(key, textureId);
            return textureId;
        } catch (Exception failure) {
            return WHITE_TEXTURE;
        }
    }

    private static GlbModelLoader.Model resolveModel(String id) {
        if (id == null || id.isBlank()) return null;
        GlbModelLoader.Model direct = NpcModelCatalog.decoded(id).orElse(null);
        if (direct != null) return direct;
        ResourceLocation resource = ResourceLocation.tryParse(id);
        if (resource == null) return null;
        for (Map.Entry<String, NpcModelCatalog.Definition> entry : NpcModelCatalog.snapshot().entrySet()) {
            if (resource.equals(entry.getValue().model()))
                return NpcModelCatalog.decoded(entry.getKey()).orElse(null);
        }
        return null;
    }

    private static void renderNode(PoseStack pose, VertexConsumer vertices,
                                   GlbModelLoader.Model model, int nodeIndex,
                                   Set<Integer> visited, int depth) {
        if (nodeIndex < 0 || nodeIndex >= model.nodes().size()
                || depth > 128 || !visited.add(nodeIndex)) return;
        GlbModelLoader.Node node = model.nodes().get(nodeIndex);
        pose.pushPose();
        float[] matrix = node.matrix();
        if (matrix.length == 16) {
            pose.last().pose().mul(new Matrix4f().set(matrix));
            pose.last().normal().set(new Matrix3f(pose.last().pose()).invert().transpose());
        } else {
            float[] translation = node.translation();
            float[] rotation = node.rotation();
            float[] scale = node.scale();
            if (translation.length >= 3) pose.translate(translation[0], translation[1], translation[2]);
            if (rotation.length >= 4) pose.mulPose(new Quaternionf(rotation[0], rotation[1], rotation[2], rotation[3]));
            if (scale.length >= 3) pose.scale(scale[0], scale[1], scale[2]);
        }
        if (node.mesh() >= 0 && node.mesh() < model.meshes().size())
            emitMesh(vertices, pose.last().pose(), pose.last().normal(),
                    model.meshes().get(node.mesh()), model);
        for (int child : node.children())
            renderNode(pose, vertices, model, child, visited, depth + 1);
        pose.popPose();
    }

    private static void emitMesh(VertexConsumer vertices, Matrix4f matrix, Matrix3f normalMatrix,
                                 GlbModelLoader.Mesh mesh, GlbModelLoader.Model model) {
        for (GlbModelLoader.Primitive primitive : mesh.primitives())
            emitPrimitive(vertices, matrix, normalMatrix, primitive, model.materials());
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
        float[] uv = primitive.uv();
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
            float[] face = faceNormal(positions, ia, ib, ic);
            emitVertex(out, pose, normalPose, positions, normals, uv, ia, face, red, green, blue, alpha);
            emitVertex(out, pose, normalPose, positions, normals, uv, ib, face, red, green, blue, alpha);
            emitVertex(out, pose, normalPose, positions, normals, uv, ic, face, red, green, blue, alpha);
            emitVertex(out, pose, normalPose, positions, normals, uv, ic, face, red, green, blue, alpha);
        }
    }

    private static float[] faceNormal(float[] positions, int ia, int ib, int ic) {
        float ax = positions[ib * 3] - positions[ia * 3];
        float ay = positions[ib * 3 + 1] - positions[ia * 3 + 1];
        float az = positions[ib * 3 + 2] - positions[ia * 3 + 2];
        float bx = positions[ic * 3] - positions[ia * 3];
        float by = positions[ic * 3 + 1] - positions[ia * 3 + 1];
        float bz = positions[ic * 3 + 2] - positions[ia * 3 + 2];
        float nx = ay * bz - az * by, ny = az * bx - ax * bz, nz = ax * by - ay * bx;
        float length = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
        if (length > 1.0e-7F) { nx /= length; ny /= length; nz /= length; }
        return new float[]{nx, ny, nz};
    }

    private static void emitVertex(VertexConsumer out, Matrix4f pose, Matrix3f normalPose,
                                   float[] positions, float[] normals, float[] uv, int index,
                                   float[] faceNormal, float red, float green, float blue, float alpha) {
        int offset = index * 3;
        float nx = normals.length >= offset + 3 ? normals[offset] : faceNormal[0];
        float ny = normals.length >= offset + 3 ? normals[offset + 1] : faceNormal[1];
        float nz = normals.length >= offset + 3 ? normals[offset + 2] : faceNormal[2];
        float u = uv.length >= index * 2 + 2 ? uv[index * 2] : 0.5F;
        float v = uv.length >= index * 2 + 2 ? 1.0F - uv[index * 2 + 1] : 0.5F;
        out.vertex(pose, positions[offset], positions[offset + 1], positions[offset + 2])
                .color(red, green, blue, alpha)
                .uv(u, v)
                .overlayCoords(OverlayTexture.NO_OVERLAY)
                .uv2(LightTexture.FULL_BRIGHT)
                .normal(normalPose, nx, ny, nz)
                .endVertex();
    }
}
