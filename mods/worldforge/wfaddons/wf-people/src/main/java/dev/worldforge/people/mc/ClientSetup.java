package dev.worldforge.people.mc;

import dev.worldforge.people.mc.client.NpcModelCatalog;
import dev.worldforge.people.mc.client.GlbPreviewRenderer;
import dev.worldforge.people.mc.client.NpcCreationScreen;
import dev.worldforge.people.mc.client.NpcVisualAdapterRegistry;
import dev.worldforge.people.mc.client.NpcAnimationMapping;
import dev.worldforge.mod.client.ClientViews;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import org.lwjgl.glfw.GLFW;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.EntityRenderersEvent;
import net.minecraftforge.client.event.RegisterClientReloadListenersEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** Только клиент: vanilla fallback renderer и ресурсный реестр пользовательских NPC-моделей. */
@Mod.EventBusSubscriber(modid = PeopleMod.ID, bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ClientSetup {
    private ClientSetup() {}

    /** Client-only clock: restart one-shot clips on state transitions without persistent entity data. */
    private static final java.util.Map<WFNpc, AnimationClock> ANIMATION_CLOCKS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

    private static final class AnimationClock {
        private String state = "";
        private int startedAtTick;

        float advance(WFNpc npc, String nextState, float partialTick) {
            if (!nextState.equals(state)) {
                state = nextState;
                startedAtTick = npc.tickCount;
            }
            return Math.max(0.0F, (npc.tickCount - startedAtTick + partialTick) / 20.0F);
        }
    }

    private static final KeyMapping CREATE_NPC = new KeyMapping(
            "key.wf_people.create_npc", GLFW.GLFW_KEY_F6, "key.categories.worldforge");

    @SubscribeEvent
    public static void keys(RegisterKeyMappingsEvent event) { event.register(CREATE_NPC); }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            ClientViews.register("wf_people:npc_create", NpcCreationScreen::open);
            // Optional render addons attach here without becoming hard dependencies of wf-people.
            MinecraftForge.EVENT_BUS.post(new dev.worldforge.people.mc.client.NpcVisualAdapterRegisterEvent());
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent tick) -> {
            if (tick.phase != TickEvent.Phase.END) return;
            while (CREATE_NPC.consumeClick()) {
                Minecraft minecraft = Minecraft.getInstance();
                if (minecraft.player != null && minecraft.screen == null)
                    minecraft.setScreen(new NpcCreationScreen());
            }
        });
    }

    @SubscribeEvent
    public static void renderers(EntityRenderersEvent.RegisterRenderers e) {
        e.registerEntityRenderer(PeopleMod.NPC.get(), NpcRenderer::new);
    }

    @SubscribeEvent
    public static void registerReloadListeners(RegisterClientReloadListenersEvent event) {
        event.registerReloadListener(new NpcModelCatalog());
    }

    static final class NpcRenderer extends HumanoidMobRenderer<WFNpc, HumanoidModel<WFNpc>> {
        private static final ResourceLocation MALE = ResourceLocation.withDefaultNamespace("textures/entity/player/wide/steve.png");
        private static final ResourceLocation FEMALE = ResourceLocation.withDefaultNamespace("textures/entity/player/wide/alex.png");

        NpcRenderer(EntityRendererProvider.Context ctx) {
            super(ctx, new HumanoidModel<>(ctx.bakeLayer(ModelLayers.PLAYER)), 0.5F);
        }

        @Override
        protected void renderModel(WFNpc npc, com.mojang.blaze3d.vertex.PoseStack poseStack,
                                   com.mojang.blaze3d.vertex.VertexConsumer vertexConsumer,
                                   int packedLight, float limbSwing, float limbSwingAmount,
                                   float partialTick, float ageInTicks, float netHeadYaw, float headPitch) {
            net.minecraft.client.renderer.MultiBufferSource.BufferSource buffer =
                    net.minecraft.client.Minecraft.getInstance().renderBuffers().bufferSource();
            String visualProfile = npc.visualProfileId();
            String animationState;
            if (npc.deathTime > 0) animationState = "death";
            else if (npc.hurtTime > 0) animationState = "hurt";
            else if (npc.swinging) animationState = "attack";
            else if (npc.visualWorking()) animationState = "work";
            else if (npc.getDeltaMovement().horizontalDistanceSqr() > 0.0064D) animationState = "run";
            else if (npc.getDeltaMovement().horizontalDistanceSqr() > 0.0004D) animationState = "walk";
            else animationState = "idle";

            AnimationClock clock = ANIMATION_CLOCKS.computeIfAbsent(npc, ignored -> new AnimationClock());
            float animationSeconds = clock.advance(npc, animationState, partialTick);
            NpcAnimationMapping.Playback playback = NpcAnimationMapping.resolvePlayback(
                    animationState, npc.visualAnimationMapping()).orElseGet(() ->
                    new NpcAnimationMapping.Playback(animationState, 1.0F,
                            NpcAnimationMapping.defaultLoop(animationState),
                            NpcAnimationMapping.priority(animationState)));
            ResourceLocation visualId = ResourceLocation.tryParse(visualProfile);
            if (visualId != null && dev.worldforge.people.mc.client.GeckoLibModelProviderRegistry.render(
                    npc, visualId, poseStack, buffer, netHeadYaw, packedLight, playback, animationSeconds)) return;
            if (visualId != null && NpcVisualAdapterRegistry.renderEntity(npc, visualId, poseStack,
                    buffer, netHeadYaw, packedLight, playback, animationSeconds)) return;
            if (!visualProfile.isBlank() && GlbPreviewRenderer.renderEntity(
                    poseStack, buffer, visualProfile, netHeadYaw, npc.getBbHeight(), packedLight,
                    playback, animationSeconds)) {
                return;
            }
            // Missing/unsupported optional visual assets safely retain the vanilla humanoid renderer.
            buffer.endBatch();
            super.renderModel(npc, poseStack, vertexConsumer, packedLight, limbSwing,
                    limbSwingAmount, partialTick, ageInTicks, netHeadYaw, headPitch);
        }

        @Override
        public ResourceLocation getTextureLocation(WFNpc npc) {
            return npc.variant() == 1 ? FEMALE : MALE;
        }
    }
}
