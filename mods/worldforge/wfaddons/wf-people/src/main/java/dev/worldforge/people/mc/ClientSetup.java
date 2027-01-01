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

    /** Weak client-side presentation state; authoritative combat remains owned by WFNpc/MAQAN. */
    private static final java.util.Map<WFNpc, dev.worldforge.people.mc.client.NpcAnimationStateMachine>
            ANIMATION_STATES = java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());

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
        public void render(WFNpc npc, float entityYaw, float partialTick,
                           com.mojang.blaze3d.vertex.PoseStack poseStack,
                           net.minecraft.client.renderer.MultiBufferSource buffer, int packedLight) {
            float ageInTicks = npc.tickCount + partialTick;
            float bodyYaw = net.minecraft.util.Mth.rotLerp(partialTick, npc.yBodyRotO, npc.yBodyRot);
            float netHeadYaw = net.minecraft.util.Mth.rotLerp(partialTick, npc.yHeadRotO, npc.yHeadRot) - bodyYaw;
            poseStack.pushPose();
            this.setupRotations(npc, poseStack, ageInTicks, bodyYaw, partialTick);
            poseStack.scale(-1.0F, -1.0F, 1.0F);
            this.scale(npc, poseStack, partialTick);
            poseStack.translate(0.0D, -1.501F, 0.0D);
            String visualProfile = npc.visualProfileId();
            if (visualProfile.isBlank())
                visualProfile = NpcModelCatalog.findByBiology(npc.visualBiologyProfile()).orElse("");
            dev.worldforge.people.mc.client.NpcAnimationStateMachine machine =
                    ANIMATION_STATES.computeIfAbsent(npc,
                            ignored -> new dev.worldforge.people.mc.client.NpcAnimationStateMachine());
            String configuredMapping = npc.visualAnimationMapping();
            if (configuredMapping.isBlank())
                configuredMapping = NpcModelCatalog.animationMapping(visualProfile);
            int attackDuration = dev.worldforge.people.mc.client.NpcAnimationController.durationTicks(
                    visualProfile, "attack", configuredMapping);
            int hurtDuration = dev.worldforge.people.mc.client.NpcAnimationController.durationTicks(
                    visualProfile, "hurt", configuredMapping);
            int hitDuration = dev.worldforge.people.mc.client.NpcAnimationController.durationTicks(
                    visualProfile, "attack_hit", configuredMapping);
            int stunDuration = dev.worldforge.people.mc.client.NpcAnimationController.durationTicks(
                    visualProfile, "stun", configuredMapping);
            ResourceLocation animationVisualId = ResourceLocation.tryParse(visualProfile);
            if (animationVisualId != null) {
                var attackPlayback = NpcAnimationMapping.resolvePlayback("attack", configuredMapping)
                        .orElse(new NpcAnimationMapping.Playback("attack", 1.0F, false, 80));
                var hitPlayback = NpcAnimationMapping.resolvePlayback("attack_hit", configuredMapping)
                        .orElse(new NpcAnimationMapping.Playback("attack_hit", 1.0F, false, 85));
                var hurtPlayback = NpcAnimationMapping.resolvePlayback("hurt", configuredMapping)
                        .orElse(new NpcAnimationMapping.Playback("hurt", 1.0F, false, 90));
                var stunPlayback = NpcAnimationMapping.resolvePlayback("stun", configuredMapping)
                        .orElse(new NpcAnimationMapping.Playback("stun", 1.0F, false, 95));
                int geckoAttack = dev.worldforge.people.mc.client.GeckoLibModelProviderRegistry
                        .animationDurationTicks(animationVisualId, attackPlayback.clip());
                int geckoHit = dev.worldforge.people.mc.client.GeckoLibModelProviderRegistry
                        .animationDurationTicks(animationVisualId, hitPlayback.clip());
                int geckoHurt = dev.worldforge.people.mc.client.GeckoLibModelProviderRegistry
                        .animationDurationTicks(animationVisualId, hurtPlayback.clip());
                int geckoStun = dev.worldforge.people.mc.client.GeckoLibModelProviderRegistry
                        .animationDurationTicks(animationVisualId, stunPlayback.clip());
                if (geckoAttack > 0) attackDuration = geckoAttack;
                if (geckoHit > 0) hitDuration = geckoHit;
                if (geckoHurt > 0) hurtDuration = geckoHurt;
                if (geckoStun > 0) stunDuration = geckoStun;
            }
            dev.worldforge.people.mc.client.NpcAnimationStateMachine.Frame frame = machine.updateEvents(
                    npc.tickCount, npc.deathTime > 0 || !npc.isAlive(), npc.visualStunned(),
                    npc.hurtTime > 0, npc.attackSequence(), npc.confirmedHitSequence(),
                    npc.combatStunSequence(), npc.visualWorking(),
                    npc.getDeltaMovement().horizontalDistanceSqr(), attackDuration, hitDuration,
                    stunDuration, hurtDuration);
            String animationState = frame.semanticId();
            float animationSeconds = Math.max(0.0F, (frame.elapsedTicks() + partialTick) / 20.0F);
            NpcAnimationMapping.Playback playback = NpcAnimationMapping.resolvePlayback(
                    animationState, npc.visualAnimationMapping()).orElseGet(() ->
                    new NpcAnimationMapping.Playback(animationState, 1.0F,
                            NpcAnimationMapping.defaultLoop(animationState),
                            NpcAnimationMapping.priority(animationState)));
            ResourceLocation visualId = ResourceLocation.tryParse(visualProfile);
            if (visualId != null && dev.worldforge.people.mc.client.GeckoLibModelProviderRegistry.render(
                    npc, visualId, poseStack, buffer, netHeadYaw, packedLight, playback, animationSeconds)) {
                poseStack.popPose();
                return;
            }
            if (visualId != null && NpcVisualAdapterRegistry.renderEntity(npc, visualId, poseStack,
                    buffer, netHeadYaw, packedLight, playback, animationSeconds)) {
                poseStack.popPose();
                return;
            }
            if (!visualProfile.isBlank() && GlbPreviewRenderer.renderEntity(
                    poseStack, buffer, visualProfile, netHeadYaw, npc.getBbHeight(), packedLight,
                    playback, animationSeconds)) {
                poseStack.popPose();
                return;
            }
            // Missing/unsupported optional visual assets safely retain the vanilla humanoid renderer.
            poseStack.popPose();
            super.render(npc, entityYaw, partialTick, poseStack, buffer, packedLight);
            return;
        }

        @Override
        public ResourceLocation getTextureLocation(WFNpc npc) {
            return npc.variant() == 1 ? FEMALE : MALE;
        }
    }
}
