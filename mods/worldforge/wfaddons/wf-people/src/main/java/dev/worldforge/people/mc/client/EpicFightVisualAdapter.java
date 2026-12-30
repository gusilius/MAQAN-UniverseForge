package dev.worldforge.people.mc.client;

import dev.worldforge.people.mc.EpicFightIntegration;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

/**
 * Describes MAQAN's existing optional Epic Fight integration.
 * It does not install a second patch, renderer or combat controller.
 */
public final class EpicFightVisualAdapter implements NpcVisualAdapter {
    private static final ResourceLocation ID =
            ResourceLocation.fromNamespaceAndPath("wf_people", "epicfight");

    @Override public ResourceLocation id() { return ID; }
    @Override public String displayName() { return "Epic Fight · MAQAN bridge"; }
    @Override public boolean supports(ResourceLocation visualId) {
        return visualId != null && visualId.getNamespace().equals("epicfight");
    }
    @Override public boolean isAvailable() { return ModList.get().isLoaded("epicfight"); }
    @Override public boolean canRenderInWorld(ResourceLocation visualId) {
        return isAvailable() && supports(visualId);
    }
    @Override public String integrationStatus() {
        return isAvailable()
                ? "Установлен: используется существующий WFNpcEpicFightPatch и patched renderer"
                : "Не установлен: MAQAN использует штатную боевую и визуальную систему";
    }
    @Override public String capabilitySummary() {
        return "Боевые действия и humanoid-анимации через существующий EpicFightIntegration; MAQAN сохраняет выбор целей, приказы и движение.";
    }
}
