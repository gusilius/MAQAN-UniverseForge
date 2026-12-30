package dev.worldforge.people.mc.client;

import dev.worldforge.people.mc.WFNpc;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;

/**
 * Optional integration point for addons that provide a visual asset format or renderer.
 *
 * Implementations must not create entities or Character records. The physical entity and
 * canonical Character remain owned by MAQAN; an adapter only describes visual capabilities.
 */
public interface NpcVisualAdapter {
    /** Stable adapter ID, normally the owning mod namespace, e.g. "example:geckolib". */
    ResourceLocation id();

    /** Human-readable label for the visual catalog. */
    String displayName();

    /** Whether this adapter can handle the supplied namespaced asset/profile identifier. */
    boolean supports(ResourceLocation visualId);

    /** Whether the backing mod/runtime is currently available in this client. */
    boolean isAvailable();

    /** Short user-facing reason when unavailable; empty when available. */
    default String unavailableReason() {
        return isAvailable() ? "" : "Требуемый визуальный мод или ресурс недоступен";
    }

    /** Describes the current integration state without claiming a renderer is active. */
    default String integrationStatus() {
        return isAvailable() ? "API доступен" : unavailableReason();
    }

    /** User-facing list of capabilities and current limitations. */
    default String capabilitySummary() {
        return "Не указаны";
    }

    /** True only when this adapter can actually render this profile in the world. */
    default boolean canRenderInWorld(ResourceLocation visualId) {
        return false;
    }

    /**
     * Draws this profile for the existing MAQAN WFNpc entity. Return true only after a
     * complete draw; false leaves the next compatible provider or vanilla/GLB fallback free
     * to render. Implementations must not spawn entities or change AI/combat state.
     */
    default boolean renderEntity(WFNpc npc, ResourceLocation visualId, PoseStack poseStack,
                                 MultiBufferSource buffer, float netHeadYaw, int packedLight,
                                 String animationState, float animationSeconds) {
        return false;
    }

    /** Playback-aware path; legacy adapters receive the selected clip and speed-adjusted time. */
    default boolean renderEntity(WFNpc npc, ResourceLocation visualId, PoseStack poseStack,
                                 MultiBufferSource buffer, float netHeadYaw, int packedLight,
                                 NpcAnimationMapping.Playback playback, float animationSeconds) {
        if (playback == null) return false;
        return renderEntity(npc, visualId, poseStack, buffer, netHeadYaw, packedLight,
                playback.clip(), animationSeconds * playback.speed());
    }
}
