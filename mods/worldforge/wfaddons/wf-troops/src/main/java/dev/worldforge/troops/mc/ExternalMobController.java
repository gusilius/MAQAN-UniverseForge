package dev.worldforge.troops.mc;

import dev.worldforge.troops.Squads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;

import java.util.UUID;

/**
 * Adapter for existing vanilla and third-party Mob instances.
 *
 * It never replaces an entity with TroopEntity: the original EntityType, renderer,
 * attributes, equipment, AI goals, capabilities and UUID remain owned by its mod.
 * Only entities explicitly adopted into a WorldForge roster are commanded here.
 */
final class ExternalMobController {
    private static final String ROOT = "wf_army_member";
    private static final String OWNER = "owner";
    private static final String SQUAD = "squad";
    private static final String ROLE = "role";
    private static final String LAST_ORDER = "last_order";

    private ExternalMobController() {}

    /** Adopt an existing modded mob without changing its physical identity or type. */
    static boolean adopt(Mob mob, String owner, String role) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive()
                || owner == null || owner.isBlank()) return false;
        var data = mob.getPersistentData().getCompound(ROOT);
        String previousOwner = data.getString(OWNER);
        if (!previousOwner.isBlank() && !previousOwner.equals(owner)) return false;
        data.putString(OWNER, owner);
        data.putString(ROLE, normalizeRole(role));
        mob.getPersistentData().put(ROOT, data);
        mob.setPersistenceRequired();
        return true;
    }

    /** Attach an adopted entity UUID to a permanent mixed squad roster. */
    static boolean enlist(Mob mob, String owner, String squadId, String role) {
        if (!adopt(mob, owner, role) || squadId == null || squadId.isBlank()) return false;
        var data = mob.getPersistentData().getCompound(ROOT);
        String currentSquad = data.getString(SQUAD);
        if (!currentSquad.isBlank() && !currentSquad.equals(squadId)) return false;
        Squads.MemberRef ref = new Squads.MemberRef(
                Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString());
        if (!TroopsMod.SQUADS.addMember(squadId, ref)
                && TroopsMod.SQUADS.memberSquadOf(ref) == null) return false;
        data.putString(SQUAD, squadId);
        data.putString(ROLE, normalizeRole(role));
        mob.getPersistentData().put(ROOT, data);
        return true;
    }

    static void step(MinecraftServer server, Squads.Squad squad) {
        if (server == null || squad == null || squad.transientSelection) return;
        Squads.Order order = squad.current();
        if (order == null) return;
        for (Squads.MemberRef member : TroopsMod.SQUADS.rosterOf(squad.id)) {
            if (member.kind() != Squads.MemberKind.EXTERNAL_MOB) continue;
            UUID id;
            try { id = UUID.fromString(member.id()); }
            catch (IllegalArgumentException invalid) { continue; }
            Entity entity = TroopsMod.find(id);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) continue;
            var data = mob.getPersistentData().getCompound(ROOT);
            if (!squad.id.equals(data.getString(SQUAD))
                    || !squad.owner.equals(data.getString(OWNER))) continue;
            execute(mob, order, squad);
        }
    }

    private static void execute(Mob mob, Squads.Order order, Squads.Squad squad) {
        PathNavigation navigation = mob.getNavigation();
        switch (order.kind()) {
            case MOVE, REFORM, RETREAT, PATROL -> {
                double x = order.x();
                double z = order.z();
                int slot = TroopsMod.SQUADS.formationSlot(squad.id,
                        new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString()));
                // A stable small offset prevents every adopted mob from pathing to the
                // exact same point while retaining its permanent roster slot.
                if (slot >= 0) {
                    int column = slot % 5;
                    int row = slot / 5;
                    x += (column - 2) * 1.35;
                    z += row * 1.35;
                }
                if (mob.tickCount % 10 == 0 || navigation.isDone())
                    navigation.moveTo(x, mob.getY(), z, Math.max(0.1, mob.getAttributeValue(
                            net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED)));
            }
            case ATTACK -> {
                UUID targetId;
                try { targetId = UUID.fromString(order.target()); }
                catch (RuntimeException invalid) { navigation.stop(); return; }
                Entity target = TroopsMod.find(targetId);
                if (target instanceof LivingEntity living && living.isAlive()) {
                    mob.setTarget(living);
                    if (mob.tickCount % 10 == 0) navigation.moveTo(living, 1.0);
                } else {
                    mob.setTarget(null);
                    navigation.stop();
                }
            }
            case ATTACK_MOVE -> {
                if (mob.getTarget() == null || !mob.getTarget().isAlive()) {
                    mob.setTarget(null);
                    if (mob.tickCount % 10 == 0 || navigation.isDone())
                        navigation.moveTo(order.x(), mob.getY(), order.z(), 1.0);
                }
            }
            case FOLLOW, GUARD -> {
                Entity owner = TroopsMod.find(parseUuid(order.target().isBlank() ? squad.owner : order.target()));
                if (owner != null && owner != mob && mob.distanceToSqr(owner) > 16.0
                        && (mob.tickCount % 10 == 0 || navigation.isDone()))
                    navigation.moveTo(owner, 1.0);
            }
            case HOLD, STOP -> {
                navigation.stop();
                if (order.kind() == Squads.Kind.STOP) mob.setTarget(null);
            }
            default -> { }
        }
    }

    private static UUID parseUuid(String value) {
        try { return UUID.fromString(value); }
        catch (RuntimeException ignored) { return new UUID(0L, 0L); }
    }

    private static String normalizeRole(String role) {
        if (role == null || role.isBlank()) return "general";
        String normalized = role.trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.matches("[a-z0-9_.-]{1,32}") ? normalized : "general";
    }
}
