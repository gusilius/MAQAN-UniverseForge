package dev.worldforge.troops.mc;

import dev.worldforge.mod.api.ActionResult;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.FormationSlotAvailability;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Optional bridge to player-owned wf_people bodies; reflection keeps wf_people optional. */
final class NpcBodyOrders {
    private static final String FORMATION_TARGET = "worldforge_npc_formation_target";

    private NpcBodyOrders() {}

    private static boolean isNpc(Entity entity) {
        return entity != null && "wf_people:npc".equals(
                ForgeRegistries.ENTITY_TYPES.getKey(entity.getType()).toString());
    }

    private static String owner(Entity entity) {
        if (!isNpc(entity)) return "";
        try {
            return String.valueOf(entity.getClass().getMethod("ownerId").invoke(entity));
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return "";
        }
    }

    private static String controller(Entity entity) {
        if (!isNpc(entity)) return "";
        try {
            String value = String.valueOf(entity.getClass().getMethod("controllerId").invoke(entity));
            if (!value.isBlank()) return value;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // Older saved/loaded NPC classes fall back to their owner identity.
        }
        return owner(entity);
    }

    private static boolean owned(ServerPlayer player, Entity entity) {
        if (!isNpc(entity) || entity.level() != player.serverLevel()) return false;
        // Permanent ownership always wins over a nearby-player materialization lease.
        // NpcSpawner may assign controllerId to ambient generated people; that must never
        // transfer a deliberately player-created NPC to whoever happens to be nearby.
        String permanentOwner = owner(entity);
        String authority = controller(entity);
        if (permanentOwner != null && !permanentOwner.isBlank()) {
            try {
                // Older saves sometimes stored a Character/local ID in wf_owner.
                // Only a syntactically valid player UUID is permanent ownership.
                authority = UUID.fromString(permanentOwner).toString();
            } catch (IllegalArgumentException legacyCharacterIdentity) {
                // Preserve the old scoped controller lease for legacy generated NPCs.
            }
        }
        return player.getUUID().toString().equals(authority)
                || (authority.isBlank() && player.getServer() != null && player.getServer().isSingleplayer());
    }

    /** Publishes the canonical RTS stance for optional combat/ability adapters. */
    private static void publishTacticalOrder(Entity entity, Squads.Kind kind, long generation) {
        if (entity == null) return;
        net.minecraft.nbt.CompoundTag data = entity.getPersistentData();
        data.putString("wf_troops_tactical_order", kind == null ? "" : kind.name());
        data.putLong("wf_troops_tactical_order_generation", Math.max(0L, generation));
    }

    private static boolean mayFollowTarget(ServerPlayer player, Entity target) {
        if (target == player) return true;
        if (!(target instanceof net.minecraft.world.entity.LivingEntity living)
                || !living.isAlive() || target.level() != player.serverLevel()) return false;
        if (isNpc(target)) return owned(player, target);
        if (target instanceof TroopEntity troop) return player.getUUID().toString().equals(troop.ownerId());
        // Settlement worker entities expose their settlement ownership through ownerId
        // when the optional settlement addon is present.
        try {
            String ownerId = String.valueOf(target.getClass().getMethod("ownerId").invoke(target));
            return player.getUUID().toString().equals(ownerId);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return false;
        }
    }

    /** Returns a diagnostic reason instead of silently swallowing missing or rejected command APIs. */
    private static String invoke(Entity entity, String method, Class<?>[] types, Object... args) {
        try {
            Method target = entity.getClass().getMethod(method, types);
            Object result = target.invoke(entity, args);
            return result instanceof Boolean accepted && !accepted ? "серверная команда отклонена" : null;
        } catch (NoSuchMethodException ex) {
            return "у NPC отсутствует метод " + method;
        } catch (ReflectiveOperationException | RuntimeException ex) {
            return "ошибка вызова " + method + ": " + ex.getClass().getSimpleName();
        }
    }

    /** Resolve an owned NPC to its canonical world-wide Character identity. */
    static Squads.MemberRef memberRef(ServerPlayer player, Entity entity) {
        if (!isNpc(entity) || !owned(player, entity)) return null;
        try { Object value = entity.getClass().getMethod("globalCharacterId").invoke(entity); String id = value == null ? "" : value.toString();
            return id.isBlank() ? null : new Squads.MemberRef(Squads.MemberKind.CHARACTER, id);
        } catch (ReflectiveOperationException | RuntimeException unavailable) { return null; }
    }

    static Squads.MemberRef memberRefForRoster(Entity entity) {
        if (!isNpc(entity) || !(entity instanceof LivingEntity living) || !living.isAlive()) return null;
        try {
            Object value = entity.getClass().getMethod("globalCharacterId").invoke(entity);
            String id = value == null ? "" : value.toString();
            return id.isBlank() ? null : new Squads.MemberRef(Squads.MemberKind.CHARACTER, id);
        } catch (ReflectiveOperationException | RuntimeException unavailable) {
            return null;
        }
    }

    static String rosterOwner(Entity entity) {
        String permanent = owner(entity);
        if (permanent == null || permanent.isBlank()) return controller(entity);
        try { return UUID.fromString(permanent).toString(); }
        catch (IllegalArgumentException legacyCharacterIdentity) { return controller(entity); }
    }

    static ActionResult command(ServerPlayer player, OrderPacket packet) {
        int accepted = 0, rejected = 0, notFound = 0, notOwned = 0, npcCandidates = 0;
        List<String> diagnostics = new ArrayList<>();
        for (String raw : packet.ids()) {
            Entity entity;
            try {
                entity = player.serverLevel().getEntity(UUID.fromString(raw));
            } catch (RuntimeException ex) {
                entity = null;
            }
            if (entity == null) {
                notFound++;
                if (diagnostics.size() < 5) diagnostics.add(raw + ": сущность не найдена в текущем измерении");
                continue;
            }
            if (!isNpc(entity)) {
                // Mixed ORDER packets also contain workers and troop entities.
                // Leave those IDs to their own adapters instead of rejecting the whole mixed order.
                continue;
            }
            npcCandidates++;
            if (!owned(player, entity)) {
                notOwned++;
                if (diagnostics.size() < 5) diagnostics.add(raw + ": NPC не принадлежит игроку");
                continue;
            }

            String method;
            Class<?>[] types;
            Object[] args;
            int kind = packet.kind();
            if (kind >= 0 && kind < Squads.Kind.values().length)
                publishTacticalOrder(entity, Squads.Kind.values()[kind], 0L);
            if (kind == dev.worldforge.troops.Squads.Kind.MOVE.ordinal() && packet.queue()) {
                method = "commandQueueMove";
                types = new Class<?>[]{double.class, double.class};
                args = new Object[]{packet.x(), packet.z()};
            } else if (kind == dev.worldforge.troops.Squads.Kind.ATTACK.ordinal()) {
                method = "commandAttack";
                types = new Class<?>[]{String.class};
                args = new Object[]{packet.target()};
            } else if (kind == dev.worldforge.troops.Squads.Kind.ATTACK_MOVE.ordinal()) {
                method = "commandAttackMove";
                types = new Class<?>[]{double.class, double.class};
                args = new Object[]{packet.x(), packet.z()};
            } else if (kind == dev.worldforge.troops.Squads.Kind.PATROL.ordinal()) {
                method = "commandPatrol";
                types = new Class<?>[]{double.class, double.class};
                args = new Object[]{packet.x(), packet.z()};
            } else if (kind == dev.worldforge.troops.Squads.Kind.FOLLOW.ordinal()) {
                String followTarget = packet.target();
                if (followTarget == null || followTarget.isBlank()) followTarget = player.getUUID().toString();
                else {
                    try {
                        UUID targetId = UUID.fromString(followTarget);
                        Entity targetEntity = player.serverLevel().getEntity(targetId);
                        if (targetEntity == entity || !mayFollowTarget(player, targetEntity)) {
                            rejected++;
                            if (diagnostics.size() < 5) diagnostics.add(raw + ": цель следования недоступна или не принадлежит игроку");
                            continue;
                        }
                    } catch (RuntimeException ex) {
                        rejected++;
                        if (diagnostics.size() < 5) diagnostics.add(raw + ": неверный UUID цели следования");
                        continue;
                    }
                }
                method = "commandFollow";
                types = new Class<?>[]{String.class};
                args = new Object[]{followTarget};
            } else if (kind == dev.worldforge.troops.Squads.Kind.GUARD.ordinal()) {
                method = "commandGuard";
                types = new Class<?>[0];
                args = new Object[0];
            } else if (kind == dev.worldforge.troops.Squads.Kind.HOLD.ordinal()) {
                method = "commandHold";
                types = new Class<?>[0];
                args = new Object[0];
            } else if (kind == dev.worldforge.troops.Squads.Kind.STOP.ordinal()) {
                method = "commandStop";
                types = new Class<?>[0];
                args = new Object[0];
            } else {
                // MOVE and RETREAT both use the explicit world point supplied by the player.
                method = "commandMove";
                types = new Class<?>[]{double.class, double.class};
                args = new Object[]{packet.x(), packet.z()};
            }
            String failure = invoke(entity, method, types, args);
            if (failure == null) accepted++;
            else {
                rejected++;
                if (diagnostics.size() < 5) diagnostics.add(raw + ": " + failure);
            }
        }

        // No wf_people NPC was present in this selection: another adapter owns this order.
        if (npcCandidates == 0) return null;
        String summary = "NPC: принято " + accepted + ", отклонено " + rejected
                + ", не принадлежат игроку " + notOwned + ", не найдены " + notFound;
        if (!diagnostics.isEmpty()) summary += " | " + String.join("; ", diagnostics);
        // A packet receipt is not proof that every selected NPC accepted the order.
        // Report the authoritative server-side adapter counts to the player.
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(summary), true);
        return accepted > 0 ? ActionResult.ok(summary) : ActionResult.fail(summary);
    }

    /** Apply formation presets to selected owned wf_people bodies as well as TroopEntity units. */
    static ActionResult formation(ServerPlayer player, OrderPacket packet, FormationOrders.Context context) {
        if (context == null) return null;
        int accepted = 0, rejected = 0, candidates = 0;
        List<String> diagnostics = new ArrayList<>();
        for (FormationOrders.Participant participant : context.participants) {
            Entity entity = participant.entity();
            if (!isNpc(entity)) continue;
            candidates++;
            List<double[]> positions = context.positions(participant.squad());
            int slot = context.slot(participant);
            double[] destination = FormationSlotAvailability.assignedSlot(slot, positions);
            if (destination == null) {
                rejected++;
                if (diagnostics.size() < 4) diagnostics.add(entity.getName().getString() + ": закреплённый слот построения недоступен");
                continue;
            }
            if (!FormationSlotAvailability.usable(destination)) {
                rejected++;
                if (diagnostics.size() < 4) diagnostics.add(entity.getName().getString() + ": место занято или недоступно");
                continue;
            }
            String failure = invoke(entity, "commandFormationHold",
                    new Class<?>[]{double.class, double.class}, destination[0], destination[1]);
            if (failure == null) {
                net.minecraft.nbt.CompoundTag target = new net.minecraft.nbt.CompoundTag();
                target.putDouble("x", destination[0]);
                target.putDouble("z", destination[1]);
                entity.getPersistentData().put(FORMATION_TARGET, target);
                accepted++;
            }
            else {
                rejected++;
                if (diagnostics.size() < 4) diagnostics.add(entity.getName().getString() + ": " + failure);
            }
        }
        if (candidates == 0) return null;
        String summary = "Строй NPC: принято " + accepted + ", отклонено " + rejected
                + " · " + context.type.title;
        if (!diagnostics.isEmpty()) summary += " | " + String.join("; ", diagnostics);
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(summary), true);
        return accepted > 0 ? ActionResult.ok(summary) : ActionResult.fail(summary);
    }

    /**
     * Polls the physical NPC executor after command dispatch. A successful reflective
     * method call is only acceptance; this publishes navigation/target completion.
     */
    static void step(net.minecraft.server.MinecraftServer server, Squads.Squad squad) {
        if (server == null || squad == null) return;
        long generation = squad.orderGeneration();
        Squads.Order order = squad.current();
        for (Squads.MemberRef member : TroopsMod.SQUADS.controlledRosterMembers(squad)) {
            if (member.kind() != Squads.MemberKind.CHARACTER) continue;
            UUID physicalId;
            try {
                String raw = TroopsMod.SQUADS.recipientEntityId(squad, member);
                physicalId = raw == null || raw.isBlank() ? null : UUID.fromString(raw);
            } catch (IllegalArgumentException invalid) {
                physicalId = null;
            }
            Entity entity = physicalId == null ? null : TroopsMod.find(physicalId);
            if (!(entity instanceof net.minecraft.world.entity.Mob mob) || !mob.isAlive()) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("WAITING", "Физическое тело NPC не загружено", false,
                                false, false, -1.0D));
                continue;
            }
            CommandMovementCapabilities.prepare(mob);
            String authority = controller(mob);
            if (authority.isBlank()) authority = owner(mob);
            if (!squad.owner.equals(authority)) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("REJECTED", "Полномочия управления NPC изменились", true,
                                false, true, -1.0D));
                continue;
            }
            publishTacticalOrder(mob, order == null ? null : order.kind(), generation);
            if (order == null) {
                mob.getPersistentData().remove(FORMATION_TARGET);
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("IDLE", "", true, false, false, -1.0D));
                continue;
            }
            net.minecraft.nbt.CompoundTag persistent = mob.getPersistentData();
            if (order.kind() != Squads.Kind.REFORM) {
                persistent.remove(FORMATION_TARGET);
                persistent.remove("worldforge_npc_formation_active_target");
                persistent.remove("worldforge_npc_formation_retry_at");
                persistent.remove("wf_troops_formation_recovery");
            } else if (persistent.contains(FORMATION_TARGET)) {
                net.minecraft.nbt.CompoundTag canonical = persistent.getCompound(FORMATION_TARGET);
                double baseX = canonical.getDouble("x"), baseZ = canonical.getDouble("z");
                double[] destination = FormationRecovery.destination(mob, squad, member, baseX, baseZ,
                        mob.getYRot(), FormationRecovery.occupiedSlots(mob, squad));
                net.minecraft.nbt.CompoundTag active = persistent.getCompound("worldforge_npc_formation_active_target");
                boolean changedTarget = active.isEmpty()
                        || Math.abs(active.getDouble("x") - destination[0]) > 0.05D
                        || Math.abs(active.getDouble("z") - destination[1]) > 0.05D;
                long now = mob.level().getGameTime();
                long retryAt = persistent.getLong("worldforge_npc_formation_retry_at");
                if (changedTarget || now >= retryAt) {
                    String failure = invoke(mob, "commandFormationHold",
                            new Class<?>[]{double.class, double.class}, destination[0], destination[1]);
                    net.minecraft.nbt.CompoundTag nextActive = new net.minecraft.nbt.CompoundTag();
                    nextActive.putDouble("x", destination[0]);
                    nextActive.putDouble("z", destination[1]);
                    persistent.put("worldforge_npc_formation_active_target", nextActive);
                    if (failure == null) {
                        persistent.remove("worldforge_npc_formation_retry_at");
                    } else {
                        persistent.putLong("worldforge_npc_formation_retry_at", now + 10L);
                        TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                                new Squads.ParticipantFeedback("STUCK", failure, true, false, true, -1.0D));
                    }
                }
            }

            net.minecraft.world.entity.ai.navigation.PathNavigation navigation = mob.getNavigation();
            boolean moving = navigation != null && !navigation.isDone();
            boolean blocked = navigation != null && navigation.isStuck();
            boolean completed = false;
            double distance = -1.0D;
            String reason = "";
            switch (order.kind()) {
                case MOVE, RETREAT, REFORM, ATTACK_MOVE, PATROL -> {
                    double targetX = order.x(), targetZ = order.z();
                    if (order.kind() == Squads.Kind.REFORM && persistent.contains(FORMATION_TARGET)) {
                        net.minecraft.nbt.CompoundTag target = persistent.getCompound(FORMATION_TARGET);
                        targetX = target.getDouble("x");
                        targetZ = target.getDouble("z");
                    }
                    distance = Math.sqrt(mob.distanceToSqr(targetX, mob.getY(), targetZ));
                    completed = distance <= 1.5D && !moving;
                    if (completed && order.kind() == Squads.Kind.REFORM) persistent.remove(FORMATION_TARGET);
                }
                case FOLLOW -> {
                    UUID targetId = parseTarget(order.target(), squad.owner);
                    Entity target = targetId == null ? null
                            : mob.level() instanceof net.minecraft.server.level.ServerLevel level
                            ? level.getEntity(targetId) : null;
                    if (target == null) {
                        // The target can be temporarily unloaded; FOLLOW remains active
                        // and must resume when that same UUID is materialized again.
                        reason = "Ожидается загрузка цели следования";
                        moving = false;
                    } else if (!(target instanceof net.minecraft.world.entity.LivingEntity living)
                            || !living.isAlive() || target == mob) {
                        blocked = true;
                        reason = "Цель следования недействительна";
                    } else {
                        distance = Math.sqrt(mob.distanceToSqr(target));
                        // FOLLOW is persistent: being within formation distance is a
                        // stable wait state, not completion of the order.
                        if (distance <= 3.5D) moving = false;
                    }
                }
                case ATTACK -> {
                    UUID targetId = parseTarget(order.target(), "");
                    Entity target = targetId == null ? null
                            : mob.level() instanceof net.minecraft.server.level.ServerLevel level
                            ? level.getEntity(targetId) : null;
                    if (target == null) {
                        reason = "Ожидается загрузка цели атаки";
                    } else if (!(target instanceof net.minecraft.world.entity.LivingEntity living)
                            || !living.isAlive()) {
                        completed = true;
                    } else {
                        distance = Math.sqrt(mob.distanceToSqr(target));
                        moving = mob.getTarget() == target || moving;
                    }
                }
                case GUARD -> {
                    // Guard is a persistent combat post, not a one-shot movement task.
                    completed = false;
                    if (!moving && (mob.getTarget() == null || !mob.getTarget().isAlive()))
                        reason = "NPC удерживает позицию и ожидает противника";
                }
                case HOLD -> completed = !moving && (mob.getTarget() == null || !mob.getTarget().isAlive());
                case STOP -> completed = !moving && mob.getTarget() == null;
                default -> { }
            }
            if (blocked && reason.isBlank()) reason = "Навигация NPC сообщает о застревании";
            else if (!blocked && !completed && !moving && reason.isBlank())
                reason = "NPC принял приказ; ожидает следующего действия";
            String state = blocked ? "STUCK" : completed ? "COMPLETED"
                    : moving ? "EXECUTING" : "WAITING";
            TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                    new Squads.ParticipantFeedback(state, reason, true, moving, blocked, distance));
        }
    }

    private static UUID parseTarget(String value, String fallback) {
        String raw = value == null || value.isBlank() ? fallback : value;
        if (raw == null || raw.isBlank()) return null;
        try { return UUID.fromString(raw); }
        catch (IllegalArgumentException invalid) { return null; }
    }

    static ActionResult work(ServerPlayer player, OrderPacket packet) {
        String[] parts = packet.target().split(",", -1);
        if (parts.length != 3) return ActionResult.fail("Неверные координаты рабочей задачи");
        int x, y, z;
        try {
            x = Integer.parseInt(parts[0]);
            y = Integer.parseInt(parts[1]);
            z = Integer.parseInt(parts[2]);
        } catch (NumberFormatException ex) {
            return ActionResult.fail("Неверные координаты рабочей задачи");
        }

        int accepted = 0, rejected = 0, notFound = 0, notOwned = 0;
        List<String> diagnostics = new ArrayList<>();
        for (String raw : packet.ids()) {
            Entity entity;
            try {
                entity = player.serverLevel().getEntity(UUID.fromString(raw));
            } catch (RuntimeException ex) {
                entity = null;
            }
            if (entity == null) {
                notFound++;
                continue;
            }
            if (!owned(player, entity)) {
                notOwned++;
                continue;
            }
            String failure = invoke(entity, "commandBlock",
                    new Class<?>[]{int.class, int.class, int.class, int.class},
                    x, y, z, packet.arg());
            if (failure == null) accepted++;
            else {
                rejected++;
                if (diagnostics.size() < 5) diagnostics.add(raw + ": " + failure);
            }
        }
        String summary = "Рабочие NPC: принято " + accepted + ", отклонено " + rejected
                + ", не принадлежат игроку " + notOwned + ", не найдены " + notFound;
        if (!diagnostics.isEmpty()) summary += " | " + String.join("; ", diagnostics);
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(summary), true);
        return accepted > 0 ? ActionResult.ok(summary) : ActionResult.fail(summary);
    }
}
