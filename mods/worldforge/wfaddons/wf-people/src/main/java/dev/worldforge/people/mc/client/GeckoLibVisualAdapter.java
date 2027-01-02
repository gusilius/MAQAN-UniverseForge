package dev.worldforge.people.mc.client;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

/**
 * GeckoLib capability descriptor. Model IDs remain in their owning mod namespaces;
 * actual rendering is supplied by registered GeckoLibModelProvider implementations.
 */
public final class GeckoLibVisualAdapter implements NpcVisualAdapter {
    private static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("wf_people", "geckolib");

    @Override public ResourceLocation id() { return ID; }
    @Override public String displayName() { return "GeckoLib · optional provider"; }

    @Override public boolean supports(ResourceLocation visualId) {
        return visualId != null && GeckoLibModelProviderRegistry.matching(visualId).size() > 0;
    }

    @Override public boolean isAvailable() {
        if (!ModList.get().isLoaded("geckolib")) return false;
        try {
            Class.forName("software.bernie.geckolib.renderer.GeoEntityRenderer", false,
                    GeckoLibVisualAdapter.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError unavailable) {
            return false;
        }
    }

    @Override public boolean canRenderInWorld(ResourceLocation visualId) {
        return isAvailable() && GeckoLibModelProviderRegistry.canRender(visualId);
    }

    @Override public boolean renderEntity(dev.worldforge.people.mc.WFNpc npc,
                                          ResourceLocation visualId,
                                          com.mojang.blaze3d.vertex.PoseStack poseStack,
                                          net.minecraft.client.renderer.MultiBufferSource buffer,
                                          float netHeadYaw, int packedLight,
                                          String animationState, float animationSeconds) {
        return isAvailable() && GeckoLibModelProviderRegistry.render(npc, visualId, poseStack,
                buffer, netHeadYaw, packedLight, animationState, animationSeconds);
    }

    @Override public String integrationStatus() {
        if (!ModList.get().isLoaded("geckolib"))
            return "GeckoLib отсутствует; обычные модели и renderer остаются доступны";
        return "GeckoLib API " + (GeckoLibModelProviderRegistry.snapshot().isEmpty()
                ? "обнаружен, но модовые providers ещё не зарегистрированы"
                : "обнаружен; providers: " + GeckoLibModelProviderRegistry.snapshot().size());
    }

    @Override public String capabilitySummary() {
        return "Модовые GeoModel/GeoRenderer подключаются через GeckoLibModelProvider; идентификаторы сохраняют namespace исходного мода.";
    }
}
