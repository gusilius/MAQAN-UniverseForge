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
import java.io.ByteArrayInputStream;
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
            ResourceLocation.fromNamespaceAndPath("wf_people", "textures/misc/model_preview_white");
    private static boolean textureReady;
    private static final ThreadLocal<Integer> ACTIVE_LIGHT =
            ThreadLocal.withInitial(() -> LightTexture.FULL_BRIGHT);
    private static final Map<String, ResourceLocation> TEXTURES = new ConcurrentHashMap<>();
    private static volatile long textureGeneration = -1L;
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
        return renderProfileInternal(graphics, modelId, resolveModel(modelId), x, y, width, height,
                view, yawDegrees, zoom, null);
    }

    private static boolean renderProfileInternal(GuiGraphics graphics, String modelId,
                                                  GlbModelLoader.Model model,
                                                  int x, int y, int width, int height, View view,
                                                  float yawDegrees, float zoom,
                                                  GlbAnimationSampler.Pose animationPose) {
        return renderProfileInternal(graphics, modelId, model, x, y, width, height,
                view, yawDegrees, zoom, animationPose, java.util.Set.of());
    }

    private static boolean renderProfileInternal(GuiGraphics graphics, String modelId,
                                                  GlbModelLoader.Model model,
                                                  int x, int y, int width, int height, View view,
                                                  float yawDegrees, float zoom,
                                                  GlbAnimationSampler.Pose animationPose,
                                                  java.util.Set<String> hiddenNodes) {
        if (model == null || model.meshes().isEmpty() || width < 12 || height < 12) return false;
        Minecraft minecraft = Minecraft.getInstance();
        if (!RenderSystem.isOnRenderThread()) return false;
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
        renderModelNodes(pose, buffers, modelId, model, animationPose, hiddenNodes);
        renderExternalBodyParts(pose, buffers, modelId, model, animationPose);
        buffers.endBatch();
        pose.popPose();
        graphics.disableScissor();
        RenderSystem.enableDepthTest();
        return true;
    }

    /** Animated preview entry point. Time is deterministic and supplied by the caller. */
    public static boolean renderAnimated(GuiGraphics graphics, String modelId,
                                         int x, int y, int width, int height, View view,
                                         float yaw, float zoom, String clip, float seconds,
                                         boolean loop, float partialTick) {
        return renderAnimated(graphics, modelId, x, y, width, height, view, yaw, zoom, clip, seconds, loop, partialTick, java.util.Set.of());
    }

    public static boolean renderAnimated(GuiGraphics graphics, String modelId,
                                         int x, int y, int width, int height, View view,
                                         float yaw, float zoom, String clip, float seconds,
                                         boolean loop, float partialTick, java.util.Set<String> hiddenNodes) {
        GlbModelLoader.Model model = resolveModel(modelId);
        if (model == null || model.meshes().isEmpty() || !RenderSystem.isOnRenderThread()) return false;
        GlbAnimationSampler.Pose animationPose = null;
        if (clip != null && !clip.isBlank()) {
            try { animationPose = GlbAnimationSampler.sample(model, clip, seconds, loop); }
            catch (RuntimeException ignored) { animationPose = null; }
        }
        return renderProfileInternal(graphics, modelId, model, x, y, width, height,
                view, yaw, zoom, animationPose, hiddenNodes);
    }

    /** Preview-only morph override used by the NPC editor; does not mutate cached model data. */
    public static boolean renderMorphPreview(GuiGraphics graphics, String modelId,
                                             int x, int y, int width, int height, View view,
                                             float yaw, float zoom, String clip, float seconds,
                                             boolean loop, float partialTick, Set<String> hiddenNodes,
                                             float[] weights) {
        GlbModelLoader.Model model = resolveModel(modelId);
        if (model == null || model.meshes().isEmpty() || !RenderSystem.isOnRenderThread()) return false;
        GlbAnimationSampler.Pose pose = null;
        if (clip != null && !clip.isBlank()) {
            try { pose = GlbAnimationSampler.sample(model, clip, seconds, loop); }
            catch (RuntimeException ignored) { pose = null; }
        }
        if (weights != null && weights.length > 0) {
            Map<Integer, float[]> overrides = new java.util.LinkedHashMap<>();
            for (int i = 0; i < model.nodes().size(); i++) {
                GlbModelLoader.Node node = model.nodes().get(i);
                if (node.mesh() < 0 || node.mesh() >= model.meshes().size()) continue;
                int count = model.meshes().get(node.mesh()).weights().length;
                if (count == weights.length) overrides.put(i, weights.clone());
            }
            Map<Integer, GlbAnimationSampler.Transform> transforms = pose == null ? Map.of() : pose.nodes();
            pose = new GlbAnimationSampler.Pose(transforms, overrides,
                    pose == null ? seconds : pose.timeSeconds(), pose == null ? 0 : pose.durationSeconds());
        }
        return renderProfileInternal(graphics, modelId, model, x, y, width, height,
                view, yaw, zoom, pose, hiddenNodes == null ? Set.of() : hiddenNodes);
    }

    /**
     * Draws external modular parts after the base model. A component is resolved only
     * through the existing catalog, so resource reload, decoding and texture ownership
     * remain centralized. Missing optional components never hide the base body.
     */
    private static void renderExternalBodyParts(PoseStack pose, MultiBufferSource buffers,
                                                String baseId, GlbModelLoader.Model baseModel,
                                                GlbAnimationSampler.Pose basePose) {
        renderExternalBodyParts(pose, buffers, baseId, baseModel, basePose, null);
    }

    private static void renderExternalBodyParts(PoseStack pose, MultiBufferSource buffers,
                                                String baseId, GlbModelLoader.Model baseModel,
                                                GlbAnimationSampler.Pose basePose, String expressedOrgans) {
        renderExternalBodyParts(pose, buffers, baseId, baseModel, basePose, expressedOrgans, null, 18);
    }

    private static void renderExternalBodyParts(PoseStack pose, MultiBufferSource buffers,
                                                String baseId, GlbModelLoader.Model baseModel,
                                                GlbAnimationSampler.Pose basePose, String expressedOrgans,
                                                String encodedPotential, int ageYears) {
        NpcModelCatalog.Definition definition = NpcModelCatalog.find(baseId).orElse(null);
        if (definition == null || definition.bodyParts().isEmpty() || baseModel.nodes().isEmpty()) return;
        Map<String, Matrix4f> anchors = new java.util.HashMap<>();
        Map<Integer, Matrix4f> globals = new java.util.HashMap<>();
        Set<Integer> children = new HashSet<>();
        for (GlbModelLoader.Node node : baseModel.nodes())
            for (int child : node.children())
                if (child >= 0 && child < baseModel.nodes().size()) children.add(child);
        for (int i = 0; i < baseModel.nodes().size(); i++)
            if (!children.contains(i)) buildGlobal(baseModel, i, new Matrix4f(), globals, basePose, new HashSet<>(), 0);
        for (int i = 0; i < baseModel.nodes().size(); i++) {
            GlbModelLoader.Node node = baseModel.nodes().get(i);
            Matrix4f matrix = globals.get(i);
            if (matrix != null && node.name() != null)
                anchors.putIfAbsent(node.name().toLowerCase(java.util.Locale.ROOT), matrix);
        }
        Set<String> activeOrgans = parseOrganProfile(expressedOrgans);
        for (NpcModelCatalog.BodyPart part : definition.bodyParts().values()) {
            if (!organSlotEnabled(part.slot(), activeOrgans)) continue;
            if (part.sourceModel() == null) continue;
            String componentId = NpcModelCatalog.findDecodedProfileByModel(part.sourceModel()).orElse(null);
            if (componentId == null) continue;
            GlbModelLoader.Model component = NpcModelCatalog.decoded(componentId).orElse(null);
            if (component == null || component.meshes().isEmpty()) continue;
            Matrix4f anchor = part.attachment().equals("root") ? new Matrix4f()
                    : anchors.get(part.attachment().toLowerCase(java.util.Locale.ROOT));
            if (anchor == null) continue;
            float[] t = part.translation(), r = part.rotation(), s = part.scale();
            String organId = organIdForSlot(part.slot());
            double potential = organId == null ? 1.0D : organPotential(encodedPotential, organId);
            float growth = organId == null ? 1.0F : organGrowth(ageYears, potential);
            pose.pushPose();
            pose.last().pose().mul(anchor);
            pose.translate(t[0], t[1], t[2]);
            pose.mulPose(new Quaternionf().rotationXYZ(
                    (float) Math.toRadians(r[0]), (float) Math.toRadians(r[1]), (float) Math.toRadians(r[2])));
            pose.scale(s[0] * growth, s[1] * growth, s[2] * growth);
            pose.last().normal().set(new Matrix3f(pose.last().pose()).invert().transpose());
            GlbAnimationSampler.Pose componentPose = retargetPoseByNodeName(baseModel, basePose, component, part.attachment());
            renderModelNodes(pose, buffers, componentId, component, componentPose, java.util.Set.of());
            pose.popPose();
        }
    }

    private static Set<String> parseOrganProfile(String encoded) {
        if (encoded == null || encoded.isBlank()) return Set.of();
        Set<String> result = new HashSet<>();
        for (String token : encoded.split("\\|", -1)) {
            String value = token.trim().toLowerCase(java.util.Locale.ROOT);
            if (value.matches("[a-z0-9_]{1,32}")) result.add(value);
        }
        return Set.copyOf(result);
    }

    private static String organIdForSlot(String rawSlot) {
        String slot = rawSlot == null ? "" : rawSlot.trim().toLowerCase(java.util.Locale.ROOT);
        return switch (slot) {
            case "wing", "wings" -> "wings";
            case "tail", "tails" -> "tail";
            case "horn", "horns" -> "horns";
            case "extra_arm", "extra_arms", "extra_limbs" -> "extra_arms";
            case "fin", "fins" -> "fins";
            case "antenna", "antennae" -> "antennae";
            case "tusk", "tusks", "fangs" -> "tusks";
            default -> null;
        };
    }

    private static boolean organSlotEnabled(String rawSlot, Set<String> activeOrgans) {
        String organ = organIdForSlot(rawSlot);
        // Ordinary cosmetic/body slots are not genetic organ gates.
        return organ == null || activeOrgans.contains(organ);
    }

    private static double organPotential(String encoded, String organ) {
        if (encoded == null || encoded.isBlank()) return 1.0D;
        for (String entry : encoded.split("\\|", -1)) {
            int separator = entry.indexOf(':');
            if (separator <= 0 || !entry.substring(0, separator).equals(organ)) continue;
            try {
                double value = Double.parseDouble(entry.substring(separator + 1));
                return Double.isFinite(value) ? Math.max(0.25D, Math.min(1.0D, value)) : 1.0D;
            } catch (NumberFormatException ignored) { return 1.0D; }
        }
        return 1.0D;
    }

    /** Organ growth is a phenotype-only multiplier; it never mutates the saved genome. */
    private static float organGrowth(int ageYears, double potential) {
        double age = Math.max(0, Math.min(10_000, ageYears));
        double maturity = Math.max(0.08D, Math.min(1.0D, age / 18.0D));
        // Adult organs retain their size; late-life shrinkage is deliberately subtle.
        double senescence = age <= 70.0D ? 1.0D : Math.max(0.88D, 1.0D - (age - 70.0D) * 0.0015D);
        double geneticScale = 0.70D + 0.30D * Math.max(0.25D, Math.min(1.0D, potential));
        return (float) Math.max(0.08D, Math.min(1.15D, maturity * senescence * geneticScale));
    }

    /**
     * Retargets the currently sampled base-body pose onto a modular component by
     * stable glTF node names. Only unambiguous names present in both models are
     * transferred; unmatched component nodes retain their own bind/rest transforms.
     * This lets independently authored wings, tails and limbs inherit the base
     * skeleton's local bone motion without forcing the component to share node indices.
     */
    private static GlbAnimationSampler.Pose retargetPoseByNodeName(
            GlbModelLoader.Model baseModel, GlbAnimationSampler.Pose basePose,
            GlbModelLoader.Model component, String attachmentName) {
        if (basePose == null || baseModel.nodes().isEmpty() || component.nodes().isEmpty()) return null;
        // Skinned components must describe the same joint set and parent topology.
        // Otherwise their inverse-bind matrices would deform vertices against a different rig.
        if (!skinRigDiagnosticsForModels(baseModel, component).isEmpty()) return null;
        if (!compatibleSkinRig(baseModel, component, attachmentName)) return null;
        Map<String, Integer> baseIndices = new java.util.HashMap<>();
        Set<String> duplicateBaseNames = new HashSet<>();
        for (int i = 0; i < baseModel.nodes().size(); i++) {
            String name = baseModel.nodes().get(i).name();
            if (name == null || name.isBlank()) continue;
            String key = name.trim().toLowerCase(java.util.Locale.ROOT);
            if (baseIndices.putIfAbsent(key, i) != null) duplicateBaseNames.add(key);
        }
        duplicateBaseNames.forEach(baseIndices::remove);

        Map<String, Integer> componentIndices = new java.util.HashMap<>();
        Set<String> duplicateComponentNames = new HashSet<>();
        for (int i = 0; i < component.nodes().size(); i++) {
            String name = component.nodes().get(i).name();
            if (name == null || name.isBlank()) continue;
            String key = name.trim().toLowerCase(java.util.Locale.ROOT);
            if (componentIndices.putIfAbsent(key, i) != null) duplicateComponentNames.add(key);
        }
        duplicateComponentNames.forEach(componentIndices::remove);

        Map<Integer, GlbAnimationSampler.Transform> mapped = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, Integer> entry : componentIndices.entrySet()) {
            if (attachmentName != null && !attachmentName.equalsIgnoreCase("root")
                    && entry.getKey().equals(attachmentName.trim().toLowerCase(java.util.Locale.ROOT))) continue;
            Integer sourceIndex = baseIndices.get(entry.getKey());
            if (sourceIndex == null) continue;
            GlbAnimationSampler.Transform transform = basePose.nodes().get(sourceIndex);
            if (transform != null) mapped.put(entry.getValue(), transform);
        }
        // A single coincidental name is not enough to treat two assets as sharing a rig.
        if (mapped.size() < 2) return null;
        return new GlbAnimationSampler.Pose(mapped, basePose.timeSeconds(), basePose.durationSeconds());
    }

    /** Human-readable validation for the editor; does not mutate either model. */
    public static java.util.List<String> skinRigDiagnostics(String baseId, String componentId) {
        GlbModelLoader.Model base = NpcModelCatalog.decoded(baseId).orElse(null);
        GlbModelLoader.Model component = NpcModelCatalog.decoded(componentId).orElse(null);
        if (base == null) return java.util.List.of("base_model_not_decoded");
        if (component == null) return java.util.List.of("component_model_not_decoded");
        if (component.skins().isEmpty()) return java.util.List.of();
        java.util.List<String> issues = new java.util.ArrayList<>();
        Map<String, Integer> baseNames = uniqueNodeNames(base);
        for (int skinIndex = 0; skinIndex < component.skins().size(); skinIndex++) {
            GlbModelLoader.Skin skin = component.skins().get(skinIndex);
            if (skin.joints().length == 0) { issues.add("skin[" + skinIndex + "]:empty_joint_list"); continue; }
            float[] inverse = skin.inverseBindMatrices();
            if (inverse.length != 0 && inverse.length < skin.joints().length * 16)
                issues.add("skin[" + skinIndex + "]:inverse_bind_count_mismatch");
            for (int j = 0; j < skin.joints().length; j++) {
                int nodeIndex = skin.joints()[j];
                if (nodeIndex < 0 || nodeIndex >= component.nodes().size()) {
                    issues.add("skin[" + skinIndex + "]:joint_index_out_of_range:" + j); continue;
                }
                GlbModelLoader.Node node = component.nodes().get(nodeIndex);
                String name = node.name() == null ? "#" + nodeIndex : node.name();
                String key = name.trim().toLowerCase(java.util.Locale.ROOT);
                Integer baseIndex = baseNames.get(key);
                if (baseIndex == null) { issues.add("joint_missing_or_ambiguous:" + name); continue; }
                if (!matrixNear(localMatrix(node, null, nodeIndex), localMatrix(base.nodes().get(baseIndex), null, baseIndex), 1.0e-3F))
                    issues.add("rest_pose_mismatch:" + name);
                if (inverse.length >= (j + 1) * 16) {
                    for (int k = 0; k < 16; k++) if (!Float.isFinite(inverse[j * 16 + k])) {
                        issues.add("inverse_bind_non_finite:" + name); break;
                    }
                }
            }
        }
        return issues.stream().distinct().limit(64).toList();
    }

    private static boolean matrixNear(Matrix4f a, Matrix4f b, float epsilon) {
        float[] av = new float[16], bv = new float[16]; a.get(av); b.get(bv);
        for (int i = 0; i < 16; i++) if (!Float.isFinite(av[i]) || !Float.isFinite(bv[i])
                || Math.abs(av[i] - bv[i]) > epsilon) return false;
        return true;
    }

    private static java.util.List<String> skinRigDiagnosticsForModels(
            GlbModelLoader.Model base, GlbModelLoader.Model component) {
        if (component.skins().isEmpty()) return java.util.List.of();
        Map<String, Integer> baseNames = uniqueNodeNames(base);
        java.util.List<String> issues = new java.util.ArrayList<>();
        for (GlbModelLoader.Skin skin : component.skins()) {
            float[] inverse = skin.inverseBindMatrices();
            if (inverse.length != 0 && inverse.length < skin.joints().length * 16) return java.util.List.of("inverse_bind_count_mismatch");
            for (int j = 0; j < skin.joints().length; j++) {
                int index = skin.joints()[j];
                if (index < 0 || index >= component.nodes().size()) return java.util.List.of("joint_index_out_of_range");
                GlbModelLoader.Node node = component.nodes().get(index);
                if (node.name() == null) return java.util.List.of("joint_name_missing");
                Integer baseIndex = baseNames.get(node.name().trim().toLowerCase(java.util.Locale.ROOT));
                if (baseIndex == null) return java.util.List.of("joint_missing_or_ambiguous:" + node.name());
                if (!matrixNear(localMatrix(node, null, index), localMatrix(base.nodes().get(baseIndex), null, baseIndex), 1.0e-3F))
                    return java.util.List.of("rest_pose_mismatch:" + node.name());
                if (inverse.length >= (j + 1) * 16)
                    for (int k = 0; k < 16; k++) if (!Float.isFinite(inverse[j * 16 + k]))
                        return java.util.List.of("inverse_bind_non_finite:" + node.name());
            }
        }
        return issues;
    }

    private static boolean compatibleSkinRig(GlbModelLoader.Model base,
                                              GlbModelLoader.Model component,
                                              String attachmentName) {
        if (component.skins().isEmpty()) return true;
        Map<String, Integer> baseByName = uniqueNodeNames(base);
        Map<String, Integer> componentByName = uniqueNodeNames(component);
        if (baseByName.isEmpty() || componentByName.isEmpty()) return false;
        for (GlbModelLoader.Skin skin : component.skins()) {
            if (skin.joints().length == 0) return false;
            for (int jointIndex : skin.joints()) {
                if (jointIndex < 0 || jointIndex >= component.nodes().size()) return false;
                GlbModelLoader.Node joint = component.nodes().get(jointIndex);
                if (joint.name() == null || joint.name().isBlank()) return false;
                String key = joint.name().trim().toLowerCase(java.util.Locale.ROOT);
                Integer baseJointIndex = baseByName.get(key);
                if (baseJointIndex == null) return false;
                String componentParent = uniqueParentName(component, jointIndex);
                String baseParent = uniqueParentName(base, baseJointIndex);
                boolean isAttachment = attachmentName != null && !attachmentName.equalsIgnoreCase("root")
                        && key.equals(attachmentName.trim().toLowerCase(java.util.Locale.ROOT));
                if (!isAttachment && !componentParent.equals(baseParent)) return false;
            }
        }
        return true;
    }

    private static Map<String, Integer> uniqueNodeNames(GlbModelLoader.Model model) {
        Map<String, Integer> result = new java.util.HashMap<>();
        Set<String> duplicates = new HashSet<>();
        for (int i = 0; i < model.nodes().size(); i++) {
            String name = model.nodes().get(i).name();
            if (name == null || name.isBlank()) continue;
            String key = name.trim().toLowerCase(java.util.Locale.ROOT);
            if (result.putIfAbsent(key, i) != null) duplicates.add(key);
        }
        duplicates.forEach(result::remove);
        return result;
    }

    private static String uniqueParentName(GlbModelLoader.Model model, int childIndex) {
        String parentName = "";
        for (GlbModelLoader.Node candidate : model.nodes()) {
            for (int child : candidate.children()) {
                if (child != childIndex) continue;
                if (!parentName.isEmpty()) return "#ambiguous";
                parentName = candidate.name() == null ? "" : candidate.name().trim().toLowerCase(java.util.Locale.ROOT);
            }
        }
        return parentName;
    }

    private static void renderModelNodes(PoseStack pose, MultiBufferSource buffers,
                                         String modelId, GlbModelLoader.Model model,
                                         GlbAnimationSampler.Pose animationPose,
                                         java.util.Set<String> hiddenNodes) {
        if (model.nodes().isEmpty()) {
            for (GlbModelLoader.Mesh mesh : model.meshes())
                emitMesh(buffers, modelId, pose.last().pose(), pose.last().normal(), mesh, model, mesh.weights());
            return;
        }
        Map<Integer, Matrix4f> globals = new java.util.HashMap<>();
        Set<Integer> children = new HashSet<>();
        for (GlbModelLoader.Node node : model.nodes())
            for (int child : node.children()) if (child >= 0 && child < model.nodes().size()) children.add(child);
        for (int i = 0; i < model.nodes().size(); i++)
            if (!children.contains(i)) buildGlobal(model, i, new Matrix4f(), globals, animationPose, new HashSet<>(), 0);
        for (int i = 0; i < model.nodes().size(); i++)
            if (!globals.containsKey(i)) buildGlobal(model, i, new Matrix4f(), globals, animationPose, new HashSet<>(), 0);
        Set<Integer> visited = new HashSet<>();
        for (int i = 0; i < model.nodes().size(); i++)
            if (!children.contains(i)) renderNode(pose, buffers, modelId, model, i, visited, 0, animationPose, globals, hiddenNodes);
        for (int i = 0; i < model.nodes().size(); i++)
            if (!visited.contains(i)) renderNode(pose, buffers, modelId, model, i, visited, 0, animationPose, globals, hiddenNodes);
    }

    private static Matrix4f localMatrix(GlbModelLoader.Node node, GlbAnimationSampler.Pose animationPose,
                                         int nodeIndex) {
        GlbAnimationSampler.Transform animated = animationPose == null ? null : animationPose.nodes().get(nodeIndex);
        if (animated == null && node.matrix().length == 16) return new Matrix4f().set(node.matrix());
        float[] t = animated == null ? node.translation() : animated.translation();
        float[] r = animated == null ? node.rotation() : animated.rotation();
        float[] sc = animated == null ? node.scale() : animated.scale();
        return new Matrix4f().translationRotateScale(
                new org.joml.Vector3f(t[0], t[1], t[2]),
                new Quaternionf(r[0], r[1], r[2], r[3]),
                new org.joml.Vector3f(sc[0], sc[1], sc[2]));
    }

    private static void buildGlobal(GlbModelLoader.Model model, int index, Matrix4f parent,
                                    Map<Integer, Matrix4f> globals, GlbAnimationSampler.Pose animationPose,
                                    Set<Integer> path, int depth) {
        if (index < 0 || index >= model.nodes().size() || depth > 128 || !path.add(index)) return;
        GlbModelLoader.Node node = model.nodes().get(index);
        Matrix4f global = new Matrix4f(parent).mul(localMatrix(node, animationPose, index));
        globals.put(index, global);
        for (int child : node.children()) buildGlobal(model, child, global, globals, animationPose, path, depth + 1);
        path.remove(index);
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

    /**
     * GL textures are owned by TextureManager, not by the CPU model catalog.
     * Drop the previous generation when resource reload replaces decoded GLBs;
     * otherwise every reload leaves all prior DynamicTextures registered forever.
     * This method is render-thread-only, like the preview draw path.
     */
    private static void ensureTextureGeneration(Minecraft minecraft) {
        if (!RenderSystem.isOnRenderThread()) return;
        long generation = NpcModelCatalog.generation();
        if (textureGeneration == generation) return;
        synchronized (GlbPreviewRenderer.class) {
            if (textureGeneration == generation) return;
            for (ResourceLocation texture : TEXTURES.values())
                minecraft.getTextureManager().release(texture);
            TEXTURES.clear();
            if (textureReady) minecraft.getTextureManager().release(WHITE_TEXTURE);
            textureReady = false;
            textureGeneration = generation;
        }
    }

    /** Explicit cleanup hook for client shutdown and preview lifecycle owners. */
    public static void releaseCachedTextures() {
        if (!RenderSystem.isOnRenderThread()) return;
        Minecraft minecraft = Minecraft.getInstance();
        synchronized (GlbPreviewRenderer.class) {
            for (ResourceLocation texture : TEXTURES.values())
                minecraft.getTextureManager().release(texture);
            TEXTURES.clear();
            if (textureReady) minecraft.getTextureManager().release(WHITE_TEXTURE);
            textureReady = false;
            textureGeneration = -1L;
        }
    }

    private static ResourceLocation textureFor(Minecraft minecraft, String modelId, int materialIndex) {
        ensureTextureGeneration(minecraft);
        ensureWhiteTexture(minecraft);
        NpcModelCatalog.Definition definition = NpcModelCatalog.find(modelId).orElse(null);
        if (definition == null) return WHITE_TEXTURE;
        String key = modelId + "@" + NpcModelCatalog.generation() + "#material:" + materialIndex;
        ResourceLocation cached = TEXTURES.get(key);
        if (cached != null) return cached;
        try {
            // An explicit manifest texture overrides the GLB material texture.
            if (definition.texture() != null) {
                java.util.Optional<Resource> resource = minecraft.getResourceManager().getResource(definition.texture());
                if (resource.isPresent()) try (InputStream stream = resource.get().open()) {
                    NativeImage image = NativeImage.read(stream);
                    ResourceLocation textureId = previewTextureId(key);
                    minecraft.getTextureManager().register(textureId, new DynamicTexture(image));
                    TEXTURES.put(key, textureId);
                    return textureId;
                }
            }
            GlbModelLoader.Model model = NpcModelCatalog.decoded(modelId).orElse(null);
            if (model == null || materialIndex < 0 || materialIndex >= model.materials().size())
                return WHITE_TEXTURE;
            int textureIndex = model.materials().get(materialIndex).baseColorTexture();
            if (textureIndex < 0 || textureIndex >= model.textures().size()) return WHITE_TEXTURE;
            int imageIndex = model.textures().get(textureIndex).source();
            if (imageIndex < 0 || imageIndex >= model.images().size()) return WHITE_TEXTURE;
            GlbModelLoader.ImageAsset asset = model.images().get(imageIndex);
            try (ByteArrayInputStream stream = new ByteArrayInputStream(asset.data())) {
                NativeImage image = NativeImage.read(stream);
                ResourceLocation textureId = previewTextureId(key + "#image:" + imageIndex);
                minecraft.getTextureManager().register(textureId, new DynamicTexture(image));
                TEXTURES.put(key, textureId);
                return textureId;
            }
        } catch (Exception failure) {
            // Invalid optional images do not prevent the geometry from rendering.
        }
        return WHITE_TEXTURE;
    }

    private static Minecraft minecraft() { return Minecraft.getInstance(); }

    private static ResourceLocation previewTextureId(String key) {
        return ResourceLocation.fromNamespaceAndPath("wf_people",
                "preview/" + Integer.toUnsignedString(key.hashCode(), 36));
    }

    /**
     * World-entity render entry point. Uses the entity's existing pose, buffers and light;
     * never creates/replaces an Entity and never owns the buffer batch lifecycle.
     */
    public static boolean renderEntity(PoseStack pose, MultiBufferSource buffers, String modelId,
                                       float entityYaw, float entityHeight, int packedLight) {
        return renderEntity(pose, buffers, modelId, entityYaw, entityHeight, packedLight, "", 0.0F);
    }

    /** Backward-compatible semantic state entry point for older integrations. */
    public static boolean renderEntity(PoseStack pose, MultiBufferSource buffers, String modelId,
                                       float entityYaw, float entityHeight, int packedLight,
                                       String animationState, float animationSeconds) {
        NpcAnimationMapping.Playback playback = NpcAnimationMapping.resolvePlayback(
                animationState, NpcModelCatalog.find(modelId).map(definition ->
                        NpcAnimationMapping.serialize(definition.animations())).orElse(""))
                .orElseGet(() -> new NpcAnimationMapping.Playback(
                        animationState == null || animationState.isBlank() ? "idle" : animationState,
                        1.0F, NpcAnimationMapping.defaultLoop(animationState),
                        NpcAnimationMapping.priority(animationState)));
        return renderEntity(pose, buffers, modelId, entityYaw, entityHeight, packedLight,
                playback, animationSeconds);
    }

    /** Playback-aware world renderer: explicit clip, speed and loop mode. */
    public static boolean renderEntity(PoseStack pose, MultiBufferSource buffers, String modelId,
                                       float entityYaw, float entityHeight, int packedLight,
                                       NpcAnimationMapping.Playback playback, float animationSeconds) {
        return renderEntity(pose, buffers, modelId, entityYaw, entityHeight, packedLight,
                playback, animationSeconds, null);
    }

    /** World-render path with the NPC's expressed inherited-organ profile. */
    public static boolean renderEntity(PoseStack pose, MultiBufferSource buffers, String modelId,
                                       float entityYaw, float entityHeight, int packedLight,
                                       NpcAnimationMapping.Playback playback, float animationSeconds,
                                       String expressedOrgans) {
        return renderEntity(pose, buffers, modelId, entityYaw, entityHeight, packedLight,
                playback, animationSeconds, expressedOrgans, null, 18);
    }

    public static boolean renderEntity(PoseStack pose, MultiBufferSource buffers, String modelId,
                                       float entityYaw, float entityHeight, int packedLight,
                                       NpcAnimationMapping.Playback playback, float animationSeconds,
                                       String expressedOrgans, String encodedPotential, int ageYears) {
        if (modelId == null || modelId.isBlank() || pose == null || buffers == null
                || !RenderSystem.isOnRenderThread()) return false;
        GlbModelLoader.Model model = resolveModel(modelId);
        if (model == null || model.meshes().isEmpty()) return false;
        float[] bounds = bounds(model);
        float height = bounds[4] - bounds[1];
        float width = Math.max(bounds[3] - bounds[0], bounds[5] - bounds[2]);
        if (!Float.isFinite(height) || height < 1.0e-6F || !Float.isFinite(width)) return false;
        NpcModelCatalog.Definition definition = NpcModelCatalog.find(modelId).orElse(null);
        float configuredScale = definition == null ? 1.0F : definition.scale();
        float targetHeight = Math.max(0.25F, Math.min(8.0F, entityHeight));
        float scale = targetHeight / height * Math.max(0.05F, Math.min(8.0F, configuredScale));
        if (!Float.isFinite(scale) || scale <= 0.0F || scale > 64.0F) return false;

        GlbAnimationSampler.Pose animationPose = null;
        if (playback != null && playback.clip() != null && !playback.clip().isBlank()) {
            float playbackSeconds = animationSeconds * playback.speed();
            // An explicit profile clip wins; otherwise resolve semantic names against common
            // Blockbench/glTF aliases (for example attack -> attack_1, work -> stand_work_1).
            String clip = NpcAnimationController.resolveClip(definition, model, playback.clip());
            if (clip == null && model.animations().stream()
                    .anyMatch(animation -> animation.name().equals(playback.clip())))
                clip = playback.clip();
            if (clip != null) try {
                animationPose = GlbAnimationSampler.sample(model, clip,
                        playbackSeconds, playback.loop());
            } catch (RuntimeException invalidClip) {
                // A bad or stale optional clip must never make the NPC invisible.
            }
        }

        pose.pushPose();
        // glTF convention is +Y up; Minecraft entity origin is at the feet.
        pose.translate(0.0D, 0.0D, 0.0D);
        // LivingEntityRenderer has already applied the body's world rotation to this pose.
        // Apply only the glTF-to-Minecraft forward-axis conversion here.
        pose.scale(scale, scale, scale);
        pose.translate(-(bounds[0] + bounds[3]) * 0.5F, -bounds[1], -(bounds[2] + bounds[5]) * 0.5F);
        int previousLight = ACTIVE_LIGHT.get();
        ACTIVE_LIGHT.set(packedLight);
        try {
            renderModelNodes(pose, buffers, modelId, model, animationPose, java.util.Set.of());
            renderExternalBodyParts(pose, buffers, modelId, model, animationPose,
                    expressedOrgans, encodedPotential, ageYears);
        } finally {
            ACTIVE_LIGHT.set(previousLight);
            pose.popPose();
        }
        return true;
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

    private static void renderNode(PoseStack pose, MultiBufferSource buffers, String modelId,
                                   GlbModelLoader.Model model, int nodeIndex,
                                   Set<Integer> visited, int depth,
                                   GlbAnimationSampler.Pose animationPose,
                                   Map<Integer, Matrix4f> globals,
                                   java.util.Set<String> hiddenNodes) {
        if (nodeIndex < 0 || nodeIndex >= model.nodes().size()
                || depth > 128 || !visited.add(nodeIndex)) return;
        GlbModelLoader.Node node = model.nodes().get(nodeIndex);
        if (hiddenNodes.contains(node.name().toLowerCase(java.util.Locale.ROOT))) return;
        pose.pushPose();
        pose.last().pose().mul(localMatrix(node, animationPose, nodeIndex));
        pose.last().normal().set(new Matrix3f(pose.last().pose()).invert().transpose());
        if (node.mesh() >= 0 && node.mesh() < model.meshes().size()) {
            GlbModelLoader.Mesh mesh = model.meshes().get(node.mesh());
            if (node.skin() >= 0 && node.skin() < model.skins().size())
                emitSkinnedMesh(buffers, modelId, pose.last().pose(), pose.last().normal(),
                        mesh, model, model.skins().get(node.skin()), globals.get(nodeIndex), globals,
                        effectiveMorphWeights(node, mesh, animationPose, nodeIndex));
            else emitMesh(buffers, modelId, pose.last().pose(), pose.last().normal(), mesh, model,
                    effectiveMorphWeights(node, mesh, animationPose, nodeIndex));
        }
        for (int child : node.children())
            renderNode(pose, buffers, modelId, model, child, visited, depth + 1, animationPose, globals, hiddenNodes);
        pose.popPose();
    }

    /** CPU skinning fallback for preview meshes; final vertices are still submitted through the GPU buffer. */
    private static void emitSkinnedMesh(MultiBufferSource buffers, String modelId,
                                        Matrix4f modelPose, Matrix3f modelNormal,
                                        GlbModelLoader.Mesh mesh, GlbModelLoader.Model model,
                                        GlbModelLoader.Skin skin, Matrix4f meshGlobal,
                                        Map<Integer, Matrix4f> globals, float[] morphWeights) {
        if (meshGlobal == null || skin.joints().length == 0) {
            emitMesh(buffers, modelId, modelPose, modelNormal, mesh, model, morphWeights); return;
        }
        Matrix4f inverseMesh = new Matrix4f(meshGlobal).invert();
        Matrix4f[] jointMatrices = new Matrix4f[skin.joints().length];
        Matrix3f[] jointNormalMatrices = new Matrix3f[skin.joints().length];
        for (int j = 0; j < jointMatrices.length; j++) {
            Matrix4f joint = globals.get(skin.joints()[j]);
            if (joint == null) joint = new Matrix4f();
            Matrix4f inverseBind = skin.inverseBindMatrices().length >= (j + 1) * 16
                    ? new Matrix4f().set(java.util.Arrays.copyOfRange(skin.inverseBindMatrices(), j * 16, (j + 1) * 16))
                    : new Matrix4f();
            jointMatrices[j] = new Matrix4f(inverseMesh).mul(joint).mul(inverseBind);
            // The normal matrix is constant for this joint during this preview draw.
            jointNormalMatrices[j] = new Matrix3f(jointMatrices[j]).invert().transpose();
        }
        for (GlbModelLoader.Primitive primitive : mesh.primitives()) {
            int[] joints = primitive.joints(); float[] weights = primitive.weights();
            if (joints.length == 0 || weights.length == 0) {
                GlbModelLoader.Primitive morphed = new GlbModelLoader.Primitive(
                        applyMorph(primitive.positions(), primitive.morphTargets(), morphWeights, false),
                        applyMorph(primitive.normals(), primitive.morphTargets(), morphWeights, true),
                        primitive.uv(), primitive.indices(), primitive.joints(), primitive.weights(),
                        primitive.joints1(), primitive.weights1(), primitive.material());
                emitPrimitive(buffers.getBuffer(RenderType.entityCutoutNoCull(
                        textureFor(minecraft(), modelId, primitive.material()))),
                        modelPose, modelNormal, morphed, model.materials()); continue;
            }
            float[] positions = applyMorph(primitive.positions(), primitive.morphTargets(), morphWeights, false);
            float[] normals = applyMorph(primitive.normals(), primitive.morphTargets(), morphWeights, true);
            float[] uv = primitive.uv();
            int[] indices = primitive.indices();
            int[] joints0 = primitive.joints(), joints1 = primitive.joints1();
            float[] weights0 = primitive.weights(), weights1 = primitive.weights1();
            float[] deformed = new float[positions.length], deformedNormals = new float[normals.length];
            for (int vertex = 0; vertex < positions.length / 3; vertex++) {
                org.joml.Vector3f p = new org.joml.Vector3f(), n = new org.joml.Vector3f();
                float total = 0;
                for (int influence = 0; influence < 8; influence++) {
                    boolean secondary = influence >= 4;
                    int lane = influence & 3;
                    int at = vertex * 4 + lane;
                    int jointIndex = secondary ? (joints1.length > at ? joints1[at] : -1)
                            : (joints0.length > at ? joints0[at] : -1);
                    float weight = secondary ? (weights1.length > at ? weights1[at] : 0.0F)
                            : (weights0.length > at ? weights0[at] : 0.0F);
                    if (weight <= 0 || jointIndex < 0 || jointIndex >= jointMatrices.length) continue;
                    Matrix4f jm = jointMatrices[jointIndex];
                    p.add(jm.transformPosition(positions[vertex*3], positions[vertex*3+1], positions[vertex*3+2],
                            new org.joml.Vector3f()).mul(weight));
                    if (normals.length >= vertex*3+3)
                        n.add(jointNormalMatrices[jointIndex].transform(normals[vertex*3], normals[vertex*3+1],
                                normals[vertex*3+2], new org.joml.Vector3f()).mul(weight));
                    total += weight;
                }
                if (total <= 1.0e-6F) {
                    p.set(positions[vertex*3], positions[vertex*3+1], positions[vertex*3+2]);
                    if (normals.length >= vertex*3+3) n.set(normals[vertex*3],normals[vertex*3+1],normals[vertex*3+2]);
                } else { p.div(total); if (n.lengthSquared() > 1.0e-8F) n.normalize(); }
                deformed[vertex*3]=p.x;deformed[vertex*3+1]=p.y;deformed[vertex*3+2]=p.z;
                if (deformedNormals.length >= vertex*3+3) {
                    deformedNormals[vertex*3]=n.x;deformedNormals[vertex*3+1]=n.y;deformedNormals[vertex*3+2]=n.z;
                }
            }
            GlbModelLoader.Primitive skinned = new GlbModelLoader.Primitive(
                    deformed, deformedNormals, uv, indices, new int[0], new float[0], primitive.material());
            emitPrimitive(buffers.getBuffer(RenderType.entityCutoutNoCull(
                    textureFor(minecraft(), modelId, skinned.material()))),
                    modelPose, modelNormal, skinned, model.materials());
        }
    }

    private static void emitMesh(MultiBufferSource buffers, String modelId,
                                 Matrix4f matrix, Matrix3f normalMatrix,
                                 GlbModelLoader.Mesh mesh, GlbModelLoader.Model model, float[] morphWeights) {
        for (GlbModelLoader.Primitive primitive : mesh.primitives()) {
            VertexConsumer vertices = buffers.getBuffer(RenderType.entityCutoutNoCull(
                    textureFor(Minecraft.getInstance(), modelId, primitive.material())));
            GlbModelLoader.Primitive morphed = new GlbModelLoader.Primitive(
                    applyMorph(primitive.positions(), primitive.morphTargets(), morphWeights, false),
                    applyMorph(primitive.normals(), primitive.morphTargets(), morphWeights, true),
                    primitive.uv(), primitive.indices(), primitive.joints(), primitive.weights(),
                    primitive.joints1(), primitive.weights1(), primitive.material());
            emitPrimitive(vertices, matrix, normalMatrix, morphed, model.materials());
        }
    }

    private static float[] effectiveMorphWeights(GlbModelLoader.Node node, GlbModelLoader.Mesh mesh,
                                                    GlbAnimationSampler.Pose pose, int nodeIndex) {
        float[] defaults = node.weights().length == 0 ? mesh.weights() : node.weights();
        if (pose == null || pose.morphWeights().get(nodeIndex) == null) return defaults;
        return pose.morphWeights().get(nodeIndex);
    }

    private static float[] applyMorph(float[] base, java.util.List<GlbModelLoader.MorphTarget> targets,
                                      float[] weights, boolean normals) {
        if (base.length == 0 || targets.isEmpty() || weights == null || weights.length == 0) return base;
        float[] out = base.clone();
        int count = Math.min(targets.size(), weights.length);
        for (int targetIndex = 0; targetIndex < count; targetIndex++) {
            float weight = weights[targetIndex];
            if (!Float.isFinite(weight) || Math.abs(weight) < 1.0e-7F) continue;
            float[] delta = normals ? targets.get(targetIndex).normals() : targets.get(targetIndex).positions();
            if (delta.length != out.length) continue;
            for (int i = 0; i < out.length; i++) out[i] += delta[i] * weight;
        }
        if (normals) for (int i = 0; i + 2 < out.length; i += 3) {
            float length = (float)Math.sqrt(out[i]*out[i] + out[i+1]*out[i+1] + out[i+2]*out[i+2]);
            if (length > 1.0e-7F) { out[i] /= length; out[i+1] /= length; out[i+2] /= length; }
        }
        return out;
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
                .uv2(ACTIVE_LIGHT.get())
                .normal(normalPose, nx, ny, nz)
                .endVertex();
    }
}
