package dev.worldforge.people.mc;

import net.minecraft.world.entity.Mob;
import net.minecraftforge.eventbus.api.Event;

/**
 * Cross-addon hand-off after a canonical Character has been bound to its original Mob body.
 * wf-people owns identity; wf-troops may adopt the body into its existing participant controller.
 */
public final class ExternalMobAdoptedEvent extends Event {
    private final Mob mob;
    private final String ownerUuid;
    private final String characterGlobalId;

    public ExternalMobAdoptedEvent(Mob mob, String ownerUuid, String characterGlobalId) {
        this.mob = mob;
        this.ownerUuid = ownerUuid == null ? "" : ownerUuid;
        this.characterGlobalId = characterGlobalId == null ? "" : characterGlobalId;
    }

    public Mob mob() { return mob; }
    public String ownerUuid() { return ownerUuid; }
    public String characterGlobalId() { return characterGlobalId; }
}
