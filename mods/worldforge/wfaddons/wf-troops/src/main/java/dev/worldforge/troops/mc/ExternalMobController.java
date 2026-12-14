package dev.worldforge.troops.mc;

import dev.worldforge.troops.Squads;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.entity.ai.goal.Goal;
import java.util.EnumSet;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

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
    private static final Map<UUID, CommandGoal> COMMAND_GOALS = new ConcurrentHashMap<>();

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
        if (mob == null || mob.level().isClientSide || !mob.isAlive()
                || owner == null || owner.isBlank() || squadId == null || squadId.isBlank()) return false;
        Squads.Squad squad = TroopsMod.SQUADS.get(squadId);
        if (squad == null || !owner.equals(squad.owner) || squad.transientSelection) return false;
        var data = mob.getPersistentData().getCompound(ROOT);
        String previousOwner = data.getString(OWNER);
        String currentSquad = data.getString(SQUAD);
        if ((!previousOwner.isBlank() && !previousOwner.equals(owner))
                || (!currentSquad.isBlank() && !currentSquad.equals(squadId))) return false;
        Squads.MemberRef ref = new Squads.MemberRef(
                Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString());
        if (!TroopsMod.SQUADS.addMember(squadId, ref)) return false;
        data.putString(OWNER, owner);
        data.putString(SQUAD, squadId);
        data.putString(ROLE, normalizeRole(role));
        mob.getPersistentData().put(ROOT, data);
        mob.setPersistenceRequired();
        return true;
    }

    /** Drop cached controller references when an entity unloads; UUID is stable across reloads. */
    static void forget(Entity entity) {
        if (!(entity instanceof Mob mob)) return;
        CommandGoal goal = COMMAND_GOALS.remove(mob.getUUID());
        if (goal != null && goal.isRunning()) goal.stop();
    }

    static void clear() {
        for (CommandGoal goal : COMMAND_GOALS.values()) {
            if (goal.isRunning()) goal.stop();
        }
        COMMAND_GOALS.clear();
    }

    static void step(MinecraftServer server, Squads.Squad squad) {
        if (server == null || squad == null || squad.transientSelection) return;
        Squads.Order order = squad.current();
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
            CommandGoal goal = COMMAND_GOALS.computeIfAbsent(mob.getUUID(), ignored -> {
                CommandGoal created = new CommandGoal(mob);
                mob.goalSelector.addGoal(0, created);
                return created;
            });
            goal.update(order, data.getString(ROLE), squad.owner);
            if (order == null) {
                mob.getNavigation().stop();
                if (goal.isRunning()) goal.stop();
                continue;
            }
            if (order.kind() == Squads.Kind.ATTACK && mob.tickCount % 5 == 0)
                executeAttack(mob, order);
        }
    }

    /**
     * Priority-zero movement lease. While a WorldForge order is active this goal owns
     * MOVE/LOOK, so ordinary wander/follow/avoidance goals cannot pull the mob away.
     * When the order ends, the goal stops and the original mod AI resumes unchanged.
     */
    private static final class CommandGoal extends Goal {
        private final Mob mob;
        private Squads.Order order;
        private String role = "general";
        private String owner = "";
        private UUID attackTarget;
        private int repathDelay;

        private CommandGoal(Mob mob) {
            this.mob = mob;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        private void update(Squads.Order next, String assignedRole, String assignedOwner) {
            this.order = next;
            this.role = normalizeRole(assignedRole);
            this.owner = assignedOwner == null ? "" : assignedOwner;
            if (next != null && next.kind() == Squads.Kind.ATTACK)
                this.attackTarget = parseUuid(next.target());
            else this.attackTarget = null;
        }

        @Override public boolean canUse() {
            return order != null && order.kind() != Squads.Kind.ATTACK;
        }

        @Override public boolean canContinueToUse() { return canUse(); }

        @Override public void start() { repathDelay = 0; }

        @Override public void stop() {
            mob.getNavigation().stop();
            order = null;
        }

        @Override public void tick() {
            Squads.Order active = order;
            if (active == null) return;
            PathNavigation navigation = mob.getNavigation();
            switch (active.kind()) {
                case MOVE, REFORM, RETREAT, PATROL, ATTACK_MOVE -> {
                    if (--repathDelay <= 0 || navigation.isDone()) {
                        double x = active.x(), z = active.z();
                        repathDelay = 10;
                        navigation.moveTo(x, mob.getY(), z, movementSpeed());
                    }
                    mob.getLookControl().setLookAt(active.x(), mob.getY(), active.z());
                }
                case FOLLOW, GUARD -> {
                    UUID followId = parseUuid(active.target().isBlank() ? owner : active.target());
                    Entity followed = TroopsMod.find(followId);
                    if (followed != null && followed != mob && mob.distanceToSqr(followed) > 16.0
                            && (--repathDelay <= 0 || navigation.isDone())) {
                        repathDelay = 10;
                        navigation.moveTo(followed, movementSpeed());
                    } else if (followed == null || followed == mob) navigation.stop();
                    if (followed != null) mob.getLookControl().setLookAt(followed, 30.0F, 30.0F);
                }
                case HOLD, STOP -> {
                    navigation.stop();
                    if (active.kind() == Squads.Kind.STOP) mob.setTarget(null);
                }
                default -> { }
            }
        }

        private double movementSpeed() {
            double base = mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
            if (!Double.isFinite(base) || base <= 0.0) base = 0.25;
            // Roles influence marching pace without replacing species-specific movement.
            // PathNavigation.moveTo expects a relative speed modifier, not blocks/tick
            // or the raw MOVEMENT_SPEED attribute. Keep species speed as the base.
            return switch (role) {
                case "scout", "cavalry" -> 1.10;
                case "heavy_infantry", "siege" -> 0.90;
                default -> 1.0;
            };
        }
    }

    private static void executeAttack(Mob mob, Squads.Order order) {
        UUID targetId = parseUuid(order.target());
        Entity target = targetId == null ? null : TroopsMod.find(targetId);
        if (target instanceof LivingEntity living && living.isAlive()) {
            // Keep the original entity's combat goals and weapon logic active.
            // Reasserting the assigned target prevents its target selector from
            // permanently diverting it while preserving mod-specific attack behavior.
            mob.setTarget(living);
        } else {
            mob.setTarget(null);
            mob.getNavigation().stop();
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
