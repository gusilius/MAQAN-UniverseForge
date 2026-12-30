package dev.worldforge.people.mc.client;

import dev.worldforge.people.mc.WFNpc;
import net.minecraft.client.gui.GuiGraphics;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;

import java.util.List;
import java.util.Map;

/**
 * Optional GeckoLib bridge implemented by a mod-specific integration.
 *
 * The provider owns its GeoModel/GeoRenderer implementation and maps the supplied semantic
 * MAQAN animation state to its own GeckoLib controllers. It must render the supplied WFNpc;
 * it must never create a replacement entity or mutate its Character, AI, equipment or orders.
 *
 * This SPI intentionally contains no GeckoLib types, so wf-people does not link GeckoLib.
 */
public interface GeckoLibModelProvider {
    /** A selectable visual profile exposed to the MAQAN editor. */
    record VisualProfile(ResourceLocation id, String displayName, String description) {
        public VisualProfile {
            if (id == null) throw new IllegalArgumentException("visual profile id is required");
            displayName = displayName == null || displayName.isBlank() ? id.toString() : displayName;
            description = description == null ? "" : description;
        }
    }

    /** Stable provider ID, normally the contributing mod namespace. */
    ResourceLocation id();

    /** Whether this provider owns the requested model/profile identifier. */
    boolean supports(ResourceLocation visualId);

    /** Profiles this provider explicitly exposes; no reflective guessing of private mod models. */
    default List<VisualProfile> profiles() { return List.of(); }

    /** True only when the provider's renderer/model resources are ready on this client. */
    boolean isReady();

    /** Short diagnostic shown in the NPC visual catalog. */
    default String status() {
        return isReady() ? "Geckolib renderer ready" : "Provider registered; resources unavailable";
    }

    /**
     * Render the provider's model in the NPC editor. Providers should use their native
     * GeoRenderer/GeoModel path and the supplied semantic clip name; no world entity is spawned.
     */
    default boolean renderPreview(GuiGraphics graphics, ResourceLocation visualId,
                                  int x, int y, int width, int height, float yaw,
                                  float scale, String animationState, float animationSeconds) {
        return false;
    }

    /** Playback-aware editor preview; providers can honor one-shot and speed settings. */
    default boolean renderPreview(GuiGraphics graphics, ResourceLocation visualId,
                                  int x, int y, int width, int height, float yaw,
                                  float scale, NpcAnimationMapping.Playback playback,
                                  float animationSeconds) {
        if (playback == null) return false;
        return renderPreview(graphics, visualId, x, y, width, height, yaw, scale,
                playback.clip(), animationSeconds * playback.speed());
    }

    /** Optional provider defaults: semantic state to native clip identifier. */
    default Map<String, String> defaultAnimationMappings(ResourceLocation visualId) { return Map.of(); }

    /** Available clip names for this profile, used by the editor's animation mapper. */
    default List<String> animationClips(ResourceLocation visualId) { return List.of(); }

    /** Native clip duration in game ticks; return zero when the provider cannot report it. */
    default int animationDurationTicks(ResourceLocation visualId, String clipName) { return 0; }

    /**
     * Render the existing WFNpc using the provider's GeckoLib model and animation controllers.
     * Return true only after a complete render. Returning false permits the normal fallback.
     */
    boolean render(WFNpc npc, ResourceLocation visualId, PoseStack poseStack,
                   MultiBufferSource buffer, float netHeadYaw, int packedLight,
                   String animationState, float animationSeconds);

    /** New providers can honor once/loop; legacy providers remain source-compatible. */
    default boolean render(WFNpc npc, ResourceLocation visualId, PoseStack poseStack,
                           MultiBufferSource buffer, float netHeadYaw, int packedLight,
                           NpcAnimationMapping.Playback playback, float animationSeconds) {
        if (playback == null) return false;
        return render(npc, visualId, poseStack, buffer, netHeadYaw, packedLight,
                playback.clip(), animationSeconds * playback.speed());
    }
}
