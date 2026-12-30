package dev.worldforge.people.mc.client;

import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

/**
 * Optional GeckoLib capability descriptor and extension point.
 * GeckoLib is not linked from common signatures; an addon may register a concrete renderer
 * provider through NpcVisualAdapterRegistry when its API is present.
 */
public final class GeckoLibVisualAdapter implements NpcVisualAdapter {
    private static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("wf_people", "geckolib");

    @Override public ResourceLocation id() { return ID; }
    @Override public String displayName() { return "GeckoLib · optional provider"; }
    @Override public boolean supports(ResourceLocation visualId) {
        return visualId != null && visualId.getNamespace().equals("geckolib");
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
    @Override public String integrationStatus() {
        return isAvailable()
                ? "API обнаружен: для конкретной модели требуется зарегистрированный GeckoLib provider"
                : "GeckoLib отсутствует или его renderer API недоступен; зависимость не обязательна";
    }
    @Override public String capabilitySummary() {
        return "Точка расширения для GeoModel, GeoRenderer и animation controllers. Универсальный GeoEntity не навязывается WFNpc.";
    }
}
