package dev.worldforge.people.mc.client;

import net.minecraftforge.eventbus.api.Event;

/**
 * Client-only registration event for optional visual integrations.
 * Fired once during wf-people client setup. Subscribers may register either a generic
 * renderer adapter or a mod-owned GeckoLib model provider.
 */
public final class NpcVisualAdapterRegisterEvent extends Event {
    public boolean register(NpcVisualAdapter adapter) {
        return NpcVisualAdapterRegistry.register(adapter);
    }

    public boolean registerGeckoLibProvider(GeckoLibModelProvider provider) {
        return GeckoLibModelProviderRegistry.register(provider);
    }
}
