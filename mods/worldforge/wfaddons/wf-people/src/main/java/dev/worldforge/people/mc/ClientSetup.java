package dev.worldforge.people.mc;

import dev.worldforge.people.mc.client.NpcModelCatalog;
import dev.worldforge.people.mc.client.GlbPreviewRenderer;
import dev.worldforge.people.mc.client.NpcCreationScreen;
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

    private static final KeyMapping CREATE_NPC = new KeyMapping(
            "key.wf_people.create_npc", GLFW.GLFW_KEY_F6, "key.categories.worldforge");

    @SubscribeEvent
    public static void keys(RegisterKeyMappingsEvent event) { event.register(CREATE_NPC); }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> ClientViews.register("wf_people:npc_create", NpcCreationScreen::open));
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
        protected void renderModel(WFNpc npc, float limbSwing, float limbSwingAmount,
                                   float partialTick, float netHeadYaw, float headPitch,
                                   com.mojang.blaze3d.vertex.PoseStack poseStack,
                                   net.minecraft.client.renderer.MultiBufferSource buffer,
                                   int packedLight) {
            String visualProfile = npc.visualProfileId();
            boolean moving = npc.getDeltaMovement().horizontalDistanceSqr() > 0.0004D;
            String animationState = moving ? "walk" : "idle";
            float animationSeconds = (npc.tickCount + partialTick) / 20.0F;
            if (!visualProfile.isBlank() && GlbPreviewRenderer.renderEntity(
                    poseStack, buffer, visualProfile, netHeadYaw, npc.getBbHeight(), packedLight,
                    animationState, animationSeconds)) {
                return;
            }
            // Missing/unsupported optional visual assets safely retain the vanilla humanoid renderer.
            super.renderModel(npc, limbSwing, limbSwingAmount, partialTick, netHeadYaw, headPitch,
                    poseStack, buffer, packedLight);
        }

        @Override
        public ResourceLocation getTextureLocation(WFNpc npc) {
            return npc.variant() == 1 ? FEMALE : MALE;
        }
    }
}
