package dev.worldforge.people.mc.client;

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
}
