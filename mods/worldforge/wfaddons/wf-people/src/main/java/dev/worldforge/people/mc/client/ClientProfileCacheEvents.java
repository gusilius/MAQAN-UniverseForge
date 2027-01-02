package dev.worldforge.people.mc.client;

import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/** World-scoped profile cache lifecycle; never persists client projections between worlds. */
@Mod.EventBusSubscriber(modid = "wf_people", value = Dist.CLIENT, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class ClientProfileCacheEvents {
    private ClientProfileCacheEvents() { }

    @SubscribeEvent
    public static void onLogout(ClientPlayerNetworkEvent.LoggingOut event) {
        ClientProfileCache.clear();
    }
}
