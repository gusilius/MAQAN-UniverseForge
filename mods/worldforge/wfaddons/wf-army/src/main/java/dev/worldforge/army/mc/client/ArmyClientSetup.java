package dev.worldforge.army.mc.client;

import dev.worldforge.mod.client.ClientViews;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import org.lwjgl.glfw.GLFW;

/** Клиент wf_army: окно армий и экономики (клавиша L). */
@Mod.EventBusSubscriber(modid = "wf_army", bus = Mod.EventBusSubscriber.Bus.MOD, value = Dist.CLIENT)
public final class ArmyClientSetup {
    public static final KeyMapping KEY = new KeyMapping("key.wf_army.screen", GLFW.GLFW_KEY_L, "key.categories.worldforge");
    public static final KeyMapping ADMIN_ARMY = new KeyMapping("key.wf_army.admin_army", GLFW.GLFW_KEY_F8, "key.categories.worldforge");

    private ArmyClientSetup() {}

    @SubscribeEvent
    public static void keys(RegisterKeyMappingsEvent e) { e.register(KEY); e.register(ADMIN_ARMY); }

    @SubscribeEvent
    public static void setup(FMLClientSetupEvent e) {
        e.enqueueWork(ArmyClient::register);
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent t) -> {
            if (t.phase != TickEvent.Phase.END) return;
            var mc = net.minecraft.client.Minecraft.getInstance();
            while (KEY.consumeClick()) if (mc.player != null && mc.screen == null) ClientViews.command("wfarmy screen");
            while (ADMIN_ARMY.consumeClick()) if (mc.player != null && mc.screen == null && mc.player.hasPermissions(2)) ClientViews.command("wfarmy admin screen");
        });
    }
}
