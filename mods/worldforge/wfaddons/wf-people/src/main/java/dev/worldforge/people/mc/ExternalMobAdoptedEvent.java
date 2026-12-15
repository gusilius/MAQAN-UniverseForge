package dev.worldforge.people.mc;

import net.minecraft.world.entity.Mob;
import net.minecraftforge.eventbus.api.Event;

/**
 * Cross-addon hand-off after a canonical Character has been bound to its original Mob body.
 * wf-people owns identity; wf-troops may attach the body to an existing permanent squad.
 */
public final class ExternalMobAdoptedEvent extends Event {
    private final Mob mob;
    private final String ownerUuid;
    private final String characterGlobalId;
    private final String squadId;
    private final String role;
    private final String behaviorProfile;
    private boolean handled;
    private boolean accepted;
    private String rejectionReason = "";

    public ExternalMobAdoptedEvent(Mob mob, String ownerUuid, String characterGlobalId,
                                   String squadId, String role, String behaviorProfile) {
        this.mob = mob;
        this.ownerUuid = ownerUuid == null ? "" : ownerUuid;
        this.characterGlobalId = characterGlobalId == null ? "" : characterGlobalId;
        this.squadId = squadId == null ? "" : squadId;
        this.role = role == null || role.isBlank() ? "general" : role;
        this.behaviorProfile = behaviorProfile == null || behaviorProfile.isBlank()
                ? "balanced" : behaviorProfile;
    }

    public Mob mob() { return mob; }
    public String ownerUuid() { return ownerUuid; }
    public String characterGlobalId() { return characterGlobalId; }
    public String squadId() { return squadId; }
    public String role() { return role; }
    public String behaviorProfile() { return behaviorProfile; }
    public boolean handled() { return handled; }
    public boolean accepted() { return accepted; }
    public String rejectionReason() { return rejectionReason; }
    public void accept() { handled = true; accepted = true; rejectionReason = ""; }
    public void reject(String reason) { handled = true; accepted = false; rejectionReason = reason == null ? "integration rejected" : reason; }
}
