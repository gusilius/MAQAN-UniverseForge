package dev.worldforge.people.mc.client;

import dev.worldforge.people.mc.PeopleMod;
import dev.worldforge.people.mc.WFNpc;
import net.minecraft.resources.ResourceLocation;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Client-side registry of mod-owned GeckoLib model providers. */
public final class GeckoLibModelProviderRegistry {
    private static final Map<ResourceLocation, GeckoLibModelProvider> PROVIDERS = new LinkedHashMap<>();

    private GeckoLibModelProviderRegistry() {}

    public static synchronized boolean register(GeckoLibModelProvider provider) {
        if (provider == null || provider.id() == null) return false;
        GeckoLibModelProvider existing = PROVIDERS.get(provider.id());
        if (existing == provider) return true;
        if (existing != null) {
            PeopleMod.LOGGER.warn("Duplicate GeckoLib model provider id {}; keeping existing provider",
                    provider.id());
            return false;
        }
        PROVIDERS.put(provider.id(), provider);
        return true;
    }

    public static synchronized List<GeckoLibModelProvider> matching(ResourceLocation visualId) {
        if (visualId == null) return List.of();
        return PROVIDERS.values().stream()
                .filter(provider -> {
                    try { return provider.supports(visualId); }
                    catch (RuntimeException | LinkageError failure) { return false; }
                })
                .sorted(Comparator.comparing(provider -> provider.id().toString()))
                .toList();
    }

    /** Stable, de-duplicated list of selectable profiles from all registered model providers. */
    public static List<GeckoLibModelProvider.VisualProfile> visualProfiles() {
        Map<ResourceLocation, GeckoLibModelProvider.VisualProfile> profiles = new LinkedHashMap<>();
        for (GeckoLibModelProvider provider : snapshot()) {
            try {
                for (GeckoLibModelProvider.VisualProfile profile : provider.profiles()) {
                    if (profile == null || profile.id() == null) continue;
                    GeckoLibModelProvider.VisualProfile previous = profiles.putIfAbsent(profile.id(), profile);
                    if (previous != null && !previous.equals(profile))
                        PeopleMod.LOGGER.warn("Duplicate GeckoLib visual profile {}; keeping first provider entry", profile.id());
                }
            } catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} profile enumeration failed: {}",
                        provider.id(), failure.getClass().getSimpleName());
            }
        }
        return profiles.values().stream()
                .sorted(Comparator.comparing(profile -> profile.id().toString())).toList();
    }

    public static boolean canRender(ResourceLocation visualId) {
        for (GeckoLibModelProvider provider : matching(visualId)) {
            try {
                if (provider.isReady()) return true;
            } catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} readiness check failed: {}",
                        provider.id(), failure.getClass().getSimpleName());
            }
        }
        return false;
    }

    public static int animationDurationTicks(ResourceLocation visualId, String clipName) {
        if (visualId == null || clipName == null || clipName.isBlank()) return 0;
        for (GeckoLibModelProvider provider : matching(visualId)) {
            try {
                if (!provider.isReady()) continue;
                int ticks = provider.animationDurationTicks(visualId, clipName);
                if (ticks > 0) return Math.min(1200, ticks);
            } catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} duration lookup failed: {}",
                        provider.id(), failure.getClass().getSimpleName());
            }
        }
        return 0;
    }

    public static List<String> animationClips(ResourceLocation visualId) {
        java.util.LinkedHashSet<String> clips = new java.util.LinkedHashSet<>();
        for (GeckoLibModelProvider provider : matching(visualId)) {
            try { clips.addAll(provider.animationClips(visualId)); }
            catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} animation discovery failed: {}",
                        provider.id(), failure.getClass().getSimpleName());
            }
        }
        return List.copyOf(clips);
    }

    public static boolean renderPreview(net.minecraft.client.gui.GuiGraphics graphics,
                                        ResourceLocation visualId, int x, int y, int width, int height,
                                        float yaw, float scale, String animationState, float seconds) {
        for (GeckoLibModelProvider provider : matching(visualId)) {
            try {
                if (provider.isReady() && provider.renderPreview(graphics, visualId, x, y, width, height,
                        yaw, scale, animationState, seconds)) return true;
            } catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} preview failed for {}: {}",
                        provider.id(), visualId, failure.getClass().getSimpleName());
            }
        }
        return false;
    }

    public static boolean render(WFNpc npc, ResourceLocation visualId,
                                 com.mojang.blaze3d.vertex.PoseStack poseStack,
                                 net.minecraft.client.renderer.MultiBufferSource buffer,
                                 float netHeadYaw, int packedLight,
                                 String animationState, float animationSeconds) {
        for (GeckoLibModelProvider provider : matching(visualId)) {
            try {
                if (provider.isReady() && provider.render(npc, visualId, poseStack, buffer,
                        netHeadYaw, packedLight, animationState, animationSeconds)) return true;
            } catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} failed rendering {}: {}",
                        provider.id(), visualId, failure.getClass().getSimpleName());
            }
        }
        return false;
    }

    public static boolean render(WFNpc npc, ResourceLocation visualId,
                                 com.mojang.blaze3d.vertex.PoseStack poseStack,
                                 net.minecraft.client.renderer.MultiBufferSource buffer,
                                 float netHeadYaw, int packedLight,
                                 NpcAnimationMapping.Playback playback, float animationSeconds) {
        if (npc == null || visualId == null || playback == null) return false;
        for (GeckoLibModelProvider provider : matching(visualId)) {
            try {
                if (provider.isReady() && provider.render(npc, visualId, poseStack, buffer,
                        netHeadYaw, packedLight, playback, animationSeconds)) return true;
            } catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} failed rendering {}: {}",
                        provider.id(), visualId, failure.getClass().getSimpleName());
            }
        }
        return false;
    }

    public static boolean renderPreview(net.minecraft.client.gui.GuiGraphics graphics,
                                        ResourceLocation visualId, int x, int y, int width, int height,
                                        float yaw, float scale, NpcAnimationMapping.Playback playback,
                                        float animationSeconds) {
        if (graphics == null || visualId == null || playback == null) return false;
        for (GeckoLibModelProvider provider : matching(visualId)) {
            try {
                if (provider.isReady() && provider.renderPreview(graphics, visualId, x, y, width, height,
                        yaw, scale, playback, animationSeconds)) return true;
            } catch (RuntimeException | LinkageError failure) {
                PeopleMod.LOGGER.warn("GeckoLib provider {} preview failed for {}: {}",
                        provider.id(), visualId, failure.getClass().getSimpleName());
            }
        }
        return false;
    }

    public static List<GeckoLibModelProvider> snapshot() {
        synchronized (GeckoLibModelProviderRegistry.class) {
            return List.copyOf(PROVIDERS.values());
        }
    }
}
