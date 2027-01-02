package dev.worldforge.people.mc.client;

import dev.worldforge.people.mc.WFNpc;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Small extension registry for optional visual integrations.
 *
 * This is intentionally separate from Character/profile storage. Addons register their
 * adapter during client setup; duplicate IDs are rejected rather than silently replacing
 * another integration. The built-in GLB adapter describes the existing MAQAN asset path.
 */
public final class NpcVisualAdapterRegistry {
    private static final Map<ResourceLocation, NpcVisualAdapter> ADAPTERS = new LinkedHashMap<>();

    static {
        register(new EpicFightVisualAdapter());
        register(new GeckoLibVisualAdapter());
        register(new NpcVisualAdapter() {
            private final ResourceLocation id = ResourceLocation.fromNamespaceAndPath("wf_people", "gltf2");

            @Override public ResourceLocation id() { return id; }
            @Override public String displayName() { return "glTF 2.0 / GLB"; }
            @Override public boolean supports(ResourceLocation visualId) {
                return NpcModelCatalog.find(visualId.toString()).isPresent();
            }
            @Override public boolean isAvailable() { return true; }
            @Override public boolean canRenderInWorld(ResourceLocation visualId) {
                return supports(visualId) && NpcModelCatalog.decoded(visualId.toString()).isPresent()
                        && !net.minecraftforge.fml.ModList.get().isLoaded("epicfight");
            }
            @Override public String integrationStatus() {
                if (net.minecraftforge.fml.ModList.get().isLoaded("epicfight"))
                    return "GLB загружен, но WFNpc renderer принадлежит Epic Fight; совместный world-render bridge ещё не подключён";
                return "GLB декодирован; доступен обычный WFNpc renderer";
            }
            @Override public String capabilitySummary() {
                return "GLB-модель, анимация и наследуемые модульные органы из body_parts";
            }
            @Override public boolean renderEntity(WFNpc npc, ResourceLocation visualId,
                                                  PoseStack poseStack, MultiBufferSource buffer,
                                                  float netHeadYaw, int packedLight,
                                                  String animationState, float animationSeconds) {
                if (npc == null) return false;
                NpcAnimationMapping.Playback playback = NpcAnimationMapping.resolvePlayback(
                        animationState, NpcModelCatalog.animationMapping(visualId.toString()))
                        .orElseGet(() -> new NpcAnimationMapping.Playback(
                                animationState == null || animationState.isBlank() ? "idle" : animationState,
                                1.0F, NpcAnimationMapping.defaultLoop(animationState),
                                NpcAnimationMapping.priority(animationState)));
                return GlbPreviewRenderer.renderEntity(poseStack, buffer, visualId.toString(),
                        netHeadYaw, npc.getBbHeight(), packedLight, playback, animationSeconds,
                        npc.visualOrganProfile(), npc.visualOrganPotential(), npc.inspectorAge());
            }
            @Override public boolean renderEntity(WFNpc npc, ResourceLocation visualId,
                                                  PoseStack poseStack, MultiBufferSource buffer,
                                                  float netHeadYaw, int packedLight,
                                                  NpcAnimationMapping.Playback playback, float animationSeconds) {
                return npc != null && GlbPreviewRenderer.renderEntity(poseStack, buffer, visualId.toString(),
                        netHeadYaw, npc.getBbHeight(), packedLight, playback, animationSeconds,
                        npc.visualOrganProfile(), npc.visualOrganPotential(), npc.inspectorAge());
            }
        });
    }

    private NpcVisualAdapterRegistry() {}

    /** Register an optional addon adapter. Safe to call repeatedly for the same instance. */
    public static synchronized boolean register(NpcVisualAdapter adapter) {
        if (adapter == null || adapter.id() == null || adapter.displayName() == null
                || adapter.displayName().isBlank()) return false;
        NpcVisualAdapter existing = ADAPTERS.get(adapter.id());
        if (existing == adapter) return true;
        if (existing != null) return false;
        ADAPTERS.put(adapter.id(), adapter);
        return true;
    }

    public static synchronized Optional<NpcVisualAdapter> find(ResourceLocation id) {
        return Optional.ofNullable(ADAPTERS.get(id));
    }

    public static synchronized Optional<NpcVisualAdapter> findFor(ResourceLocation visualId) {
        if (visualId == null) return Optional.empty();
        return ADAPTERS.values().stream()
                .filter(adapter -> adapter.isAvailable() && adapter.supports(visualId))
                .sorted(Comparator.comparing(adapter -> adapter.id().toString()))
                .findFirst();
    }

    /** Includes unavailable providers so the editor can explain why a saved profile cannot render. */
    /** Selects only an adapter that can actually draw this profile in the current client runtime. */
    public static synchronized Optional<NpcVisualAdapter> findRenderableFor(ResourceLocation visualId) {
        if (visualId == null) return Optional.empty();
        return ADAPTERS.values().stream()
                .filter(adapter -> adapter.isAvailable() && adapter.supports(visualId)
                        && adapter.canRenderInWorld(visualId))
                .sorted(Comparator.comparing(adapter -> adapter.id().toString()))
                .findFirst();
    }

    public static synchronized Optional<NpcVisualAdapter> findAnyFor(ResourceLocation visualId) {
        if (visualId == null) return Optional.empty();
        return ADAPTERS.values().stream()
                .filter(adapter -> adapter.supports(visualId))
                .sorted(Comparator.comparing(adapter -> adapter.id().toString()))
                .findFirst();
    }

    public static synchronized List<NpcVisualAdapter> snapshot() {
        return List.copyOf(ADAPTERS.values());
    }

    /** Dispatches to optional providers in stable ID order; broken providers never crash NPC rendering. */
    public static boolean renderEntity(WFNpc npc, ResourceLocation visualId, PoseStack poseStack,
                                       MultiBufferSource buffer, float netHeadYaw, int packedLight,
                                       String animationState, float animationSeconds) {
        if (npc == null || visualId == null) return false;
        List<NpcVisualAdapter> providers;
        synchronized (NpcVisualAdapterRegistry.class) {
            providers = ADAPTERS.values().stream()
                    .filter(adapter -> adapter.isAvailable() && adapter.supports(visualId)
                            && adapter.canRenderInWorld(visualId))
                    .sorted(Comparator.comparing(adapter -> adapter.id().toString()))
                    .toList();
        }
        for (NpcVisualAdapter provider : providers) {
            try {
                if (provider.renderEntity(npc, visualId, poseStack, buffer, netHeadYaw, packedLight,
                        animationState, animationSeconds)) return true;
            } catch (RuntimeException | LinkageError failure) {
                dev.worldforge.people.mc.PeopleMod.LOGGER.warn(
                        "NPC visual provider {} failed for {}: {}", provider.id(), visualId,
                        failure.getClass().getSimpleName());
            }
        }
        return false;
    }

    /** Playback-aware renderer dispatch with legacy adapter fallback. */
    public static boolean renderEntity(WFNpc npc, ResourceLocation visualId, PoseStack poseStack,
                                       MultiBufferSource buffer, float netHeadYaw, int packedLight,
                                       NpcAnimationMapping.Playback playback, float animationSeconds) {
        if (npc == null || visualId == null || playback == null) return false;
        List<NpcVisualAdapter> providers;
        synchronized (NpcVisualAdapterRegistry.class) {
            providers = ADAPTERS.values().stream()
                    .filter(adapter -> adapter.isAvailable() && adapter.supports(visualId)
                            && adapter.canRenderInWorld(visualId))
                    .sorted(Comparator.comparing(adapter -> adapter.id().toString()))
                    .toList();
        }
        for (NpcVisualAdapter provider : providers) {
            try {
                if (provider.renderEntity(npc, visualId, poseStack, buffer, netHeadYaw, packedLight,
                        playback, animationSeconds)) return true;
            } catch (RuntimeException | LinkageError failure) {
                dev.worldforge.people.mc.PeopleMod.LOGGER.warn(
                        "NPC visual provider {} failed for {}: {}", provider.id(), visualId,
                        failure.getClass().getSimpleName());
            }
        }
        return false;
    }

    /** Concise diagnostics for the editor; unavailable providers remain visible instead of disappearing. */
    public static String describeVisual(ResourceLocation visualId) {
        if (visualId == null) return "Выберите модель для проверки renderer.";
        List<NpcVisualAdapter> matching;
        synchronized (NpcVisualAdapterRegistry.class) {
            matching = ADAPTERS.values().stream().filter(adapter -> {
                try { return adapter.supports(visualId); }
                catch (RuntimeException | LinkageError failure) { return false; }
            }).sorted(Comparator.comparing(adapter -> adapter.id().toString())).toList();
        }
        if (matching.isEmpty()) return "Нет адаптера для " + visualId + "; будет штатный fallback.";
        List<String> states = new ArrayList<>();
        for (NpcVisualAdapter adapter : matching) {
            try {
                boolean available = adapter.isAvailable();
                boolean renderable = available && adapter.canRenderInWorld(visualId);
                states.add(adapter.displayName() + (renderable ? " · renderer активен"
                        : available ? " · API есть, renderer не подключён"
                        : " · недоступен"));
            } catch (RuntimeException | LinkageError failure) {
                states.add(adapter.displayName() + " · ошибка проверки");
            }
        }
        return String.join(" | ", states);
    }

    public static synchronized Collection<ResourceLocation> adapterIds() {
        return List.copyOf(ADAPTERS.keySet());
    }
}
