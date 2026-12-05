package dev.worldforge.troops.mc;

import dev.worldforge.mod.api.ActionResult;
import dev.worldforge.troops.Squads;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/** Optional bridge to player-owned wf_people bodies; reflection keeps wf_people optional. */
final class NpcBodyOrders {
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
    static ActionResult formation(ServerPlayer player, OrderPacket packet) {
        List<Entity> selected = new ArrayList<>();
        for (String raw : packet.ids()) {
            Entity entity;
            try { entity = player.serverLevel().getEntity(UUID.fromString(raw)); }
            catch (RuntimeException ex) { entity = null; }
            if (isNpc(entity) && owned(player, entity)) selected.add(entity);
        }
        if (selected.isEmpty()) return null;
        double centerX = 0.0D, centerZ = 0.0D;
        for (Entity entity : selected) { centerX += entity.getX(); centerZ += entity.getZ(); }
        centerX /= selected.size();
        centerZ /= selected.size();
        Entity first = selected.get(0);
        double yaw = first.getYRot();
        if (packet.queue()) {
            try { yaw = Double.parseDouble(packet.target()); }
            catch (RuntimeException invalid) {
                return ActionResult.fail("Не задано направление построения NPC");
            }
            if (!Double.isFinite(yaw) || !Double.isFinite(packet.x()) || !Double.isFinite(packet.z()))
                return ActionResult.fail("Координаты построения NPC некорректны");
            centerX = packet.x();
            centerZ = packet.z();
        }
        dev.worldforge.troops.Formations.Type formation = dev.worldforge.troops.Formations.Type.values()[
                Math.floorMod(packet.arg(), dev.worldforge.troops.Formations.Type.values().length)];
        int formationSize = selected.size();
        for (Entity entity : selected) {
            Squads.MemberRef member = memberRef(player, entity);
            Squads.Squad squad = member == null ? null : TroopsMod.SQUADS.memberSquadOf(member);
            if (squad != null) {
                for (Squads.MemberRef rosterMember : squad.roster)
                    TroopsMod.SQUADS.ensureFormationSlot(squad.id, rosterMember);
                formationSize = Math.max(formationSize, squad.roster.size());
            }
        }
        List<double[]> positions = dev.worldforge.troops.Formations.place(
                dev.worldforge.troops.Formations.slots(formation, formationSize, 1.6D),
                centerX, centerZ, yaw);
        int accepted = 0, rejected = 0;
        List<String> diagnostics = new ArrayList<>();
        for (int i = 0; i < selected.size(); i++) {
            Entity entity = selected.get(i);
            Squads.MemberRef member = memberRef(player, entity);
            Squads.Squad squad = member == null ? null : TroopsMod.SQUADS.memberSquadOf(member);
            int slot = squad == null ? i : TroopsMod.SQUADS.ensureFormationSlot(squad.id, member);
            if (slot < 0 || slot >= positions.size()) slot = i % positions.size();
            double[] destination = positions.get(slot);
            String failure = invoke(entity, "commandFormationHold",
                    new Class<?>[]{double.class, double.class}, destination[0], destination[1]);
            if (failure == null) accepted++;
            else {
                rejected++;
                if (diagnostics.size() < 4) diagnostics.add(entity.getName().getString() + ": " + failure);
            }
        }
        String summary = "Строй NPC: принято " + accepted + ", отклонено " + rejected
                + " · " + dev.worldforge.troops.Formations.Type.values()[Math.floorMod(packet.arg(),
                        dev.worldforge.troops.Formations.Type.values().length)].title;
        if (!diagnostics.isEmpty()) summary += " | " + String.join("; ", diagnostics);
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(summary), true);
        return accepted > 0 ? ActionResult.ok(summary) : ActionResult.fail(summary);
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
