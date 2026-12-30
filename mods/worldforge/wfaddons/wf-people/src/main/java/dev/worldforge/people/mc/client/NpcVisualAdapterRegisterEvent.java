package dev.worldforge.people.mc.client;

import net.minecraftforge.eventbus.api.Event;

/**
 * Client-only Forge event allowing optional mods to contribute real NPC visual renderers.
 * Subscribe on MinecraftForge.EVENT_BUS; this event is fired once during wf-people client setup.
 */
public final class NpcVisualAdapterRegisterEvent extends Event {
    public boolean register(NpcVisualAdapter adapter) {
        return NpcVisualAdapterRegistry.register(adapter);
    }
}
