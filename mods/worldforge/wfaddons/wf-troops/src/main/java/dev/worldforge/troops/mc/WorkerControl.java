package dev.worldforge.troops.mc;

import dev.worldforge.mod.api.ActionResult;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Worker;
import dev.worldforge.settle.mc.Colony;
import dev.worldforge.settle.mc.SettleMod;
import dev.worldforge.settle.mc.WFWorker;
import dev.worldforge.troops.Formations;
import dev.worldforge.troops.Squads;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.UUID;
import java.util.List;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;

/** Управление рабочими и ремесленниками из командного режима. Загружается только если есть wf_settle. */
final class WorkerControl {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    private WorkerControl() {}

    /** Есть ли среди выбранных рабочие (иначе пакет игнорируется молча: он уходит при каждом ПКМ по земле). */
    static boolean anyWorker(ServerPlayer p, OrderPacket o) {
        for (String id : o.ids()) {
            try {
                if (p.serverLevel().getEntity(UUID.fromString(id)) instanceof WFWorker) return true;
            } catch (IllegalArgumentException ignored) {}
        }
        return false;
    }

    static boolean mayControl(ServerPlayer p, Colony colony) {
        return p.hasPermissions(2) || p.server.isSingleplayerOwner(p.getGameProfile())
                || (colony != null && p.getUUID().toString().equals(colony.owner));
    }

    private static List<Colony.WorkPoint> collectTreeLogs(ServerLevel level, BlockPos seed) {
        List<Colony.WorkPoint> logs = new ArrayList<>();
        if (!isChunkLoaded(level, seed) || !level.getBlockState(seed).is(BlockTags.LOGS)) return logs;
        ArrayDeque<BlockPos> queue = new ArrayDeque<>();
        Set<Long> seen = new HashSet<>();
        queue.add(seed.immutable());
        while (!queue.isEmpty() && logs.size() < 256) {
            BlockPos current = queue.removeFirst();
            if (!seen.add(current.asLong()) || !isChunkLoaded(level, current)
                    || !level.getBlockState(current).is(BlockTags.LOGS)) continue;
            logs.add(new Colony.WorkPoint(current.getX(), current.getY(), current.getZ()));
            for (int dx=-1;dx<=1;dx++) for (int dy=-1;dy<=1;dy++) for (int dz=-1;dz<=1;dz++) {
                if (dx==0&&dy==0&&dz==0) continue;
                BlockPos next=current.offset(dx,dy,dz);
                if (!seen.contains(next.asLong()) && isChunkLoaded(level, next)
                        && level.getBlockState(next).is(BlockTags.LOGS)) queue.addLast(next);
            }
        }
        return logs;
    }

    static ActionResult workArea(ServerPlayer p, OrderPacket o) {
        int accepted = 0;
        int incompatible = 0;
        boolean denied = false;
        String[] modes = {"wood", "stone", "ore", "clear", "level", "harvest", "honey", "herbs", "demolish"};
        String[] roles = {"lumberjack", "stonemason", "miner", "builder", "builder", "farmer", "beekeeper", "herbalist", "builder"};
        String[] labels = {"вырубать целые деревья", "добывать камень", "добывать руду", "расчищать растительность", "выравнивать участок", "собирать зрелые культуры", "собирать мёд", "собирать лекарственные растения", "сносить блоки в выделенной области"};
        String[] shapeParts = o.target().split("\\|", 2);
        String[] params = shapeParts[0].split(":", 4);
        int overlay = 2, level = 0;
        try { if (params.length > 0) overlay = Math.max(0, Math.min(2, Integer.parseInt(params[0]))); }
        catch (NumberFormatException ignored) {}
        int halfX = o.arg(), halfZ = o.arg();
        try { if (params.length > 1) level = Integer.parseInt(params[1]); }
        catch (NumberFormatException ignored) {}
        try { if (params.length > 2) halfX = Math.max(0, Math.min(64, Integer.parseInt(params[2]))); }
        catch (NumberFormatException ignored) {}
        try { if (params.length > 3) halfZ = Math.max(0, Math.min(64, Integer.parseInt(params[3]))); }
        catch (NumberFormatException ignored) {}
        String shapeType = "";
        List<Colony.WorkPoint> geometry = new java.util.ArrayList<>();
        if (shapeParts.length == 2) {
            String[] encoded = shapeParts[1].split(";", -1);
            if (encoded.length < 2 || encoded.length > 49) return ActionResult.fail("Геометрия участка некорректна");
            shapeType = encoded[0];
            if (!"polygon".equals(shapeType) && !"trees".equals(shapeType) && !"box".equals(shapeType))
                return ActionResult.fail("Неизвестная форма рабочего участка");
            for (int i=1;i<encoded.length;i++) {
                String[] xyz=encoded[i].split(",",-1);
                if(xyz.length!=3)return ActionResult.fail("Некорректная точка рабочего участка");
                try {
                    int px=Integer.parseInt(xyz[0]),py=Integer.parseInt(xyz[1]),pz=Integer.parseInt(xyz[2]);
                    if(Math.abs(px)>30_000_000||Math.abs(pz)>30_000_000||py< -2048||py>4096)
                        return ActionResult.fail("Точка рабочего участка вне допустимых координат");
                    geometry.add(new Colony.WorkPoint(px,py,pz));
                } catch(NumberFormatException ex) { return ActionResult.fail("Некорректные координаты участка"); }
            }
            if ("polygon".equals(shapeType) && (geometry.size()<3 || geometry.size()>48)
                    || "trees".equals(shapeType) && (geometry.isEmpty() || geometry.size()>48)
                    || "box".equals(shapeType) && geometry.size()!=2)
                return ActionResult.fail("Нужно от 3 до 48 вершин либо от 1 до 48 деревьев");
            if ("trees".equals(shapeType) && !"wood".equals(modes[o.kind()]))
                return ActionResult.fail("Список деревьев допустим только для лесных работ");
        }
        String mode = modes[o.kind()];
        List<List<Colony.WorkPoint>> capturedTreeLogs = new ArrayList<>();
        List<String> eligibleTreeWorkerIds = new ArrayList<>();
        if ("trees".equals(shapeType)) {
            // Validate and snapshot every tree before mutating any resident order.
            // This also avoids repeating the bounded connected-component scan per worker.
            for (Colony.WorkPoint seed : geometry) {
                List<Colony.WorkPoint> logs = collectTreeLogs(p.serverLevel(),
                        new BlockPos(seed.x(), seed.y(), seed.z()));
                if (logs.isEmpty()) return ActionResult.fail("Одно из выбранных деревьев уже недоступно или не содержит брёвен");
                capturedTreeLogs.add(logs);
            }
            // Give disjoint tree subsets to workers. This keeps the persistent order
            // compact and prevents every worker from independently claiming the same tree.
            for (String id : o.ids()) {
                Entity entity;
                try { entity = p.serverLevel().getEntity(UUID.fromString(id)); }
                catch (IllegalArgumentException ex) { continue; }
                if (!(entity instanceof WFWorker body)) continue;
                Colony colony = SettleMod.colony(body.colonyId);
                Worker resident = body.worker();
                if (colony != null && resident != null && mayControl(p, colony)
                        && resident.canPerform(roles[o.kind()])) eligibleTreeWorkerIds.add(id);
            }
        }
        // Demolition accepts both a single exact block (zero extent) and a selected rectangle.
        for (String id : o.ids()) {
            Entity entity;
            try { entity = p.serverLevel().getEntity(UUID.fromString(id)); }
            catch (IllegalArgumentException ex) { continue; }
            if (!(entity instanceof WFWorker body)) continue;
            Colony colony = SettleMod.colony(body.colonyId);
            Worker resident = body.worker();
            if (colony == null || resident == null) continue;
            if (!mayControl(p, colony)) { denied = true; continue; }
            String role = roles[o.kind()];
            if (o.arg() == -1) {
                Colony.WorkOrder existing = colony.workOrders.get(resident.id);
                if (existing != null) { existing.overlay = overlay; accepted++; }
                continue;
            }
            // The same canonical capability map is used by autonomous job assignment.
            if (!resident.canPerform(role)) { incompatible++; continue; }
            Colony.WorkOrder work = new Colony.WorkOrder();
            work.mode = mode;
            work.x = (int) Math.floor(o.x());
            work.z = (int) Math.floor(o.z());
            work.radius = o.arg();
            work.halfX = halfX;
            work.halfZ = halfZ;
            work.level = level;
            work.overlay = overlay;
            work.shapeType = shapeType;
            if ("trees".equals(shapeType)) {
                int workerSlot = eligibleTreeWorkerIds.indexOf(id);
                if (workerSlot < 0 || eligibleTreeWorkerIds.isEmpty()) continue;
                for (int treeIndex=workerSlot;treeIndex<geometry.size();treeIndex+=eligibleTreeWorkerIds.size()) {
                    work.points.add(geometry.get(treeIndex));
                    work.treeLogs.add(capturedTreeLogs.get(treeIndex));
                }
                if (work.points.isEmpty()) continue;
            } else {
                work.points.addAll(geometry);
            }
            if ("box".equals(shapeType)) {
                Colony.WorkPoint a=geometry.get(0),b=geometry.get(1);
                work.minY=Math.max(p.serverLevel().getMinBuildHeight(),Math.min(a.y(),b.y()));
                work.maxY=Math.min(p.serverLevel().getMaxBuildHeight()-1,Math.max(a.y(),b.y()));
                if(work.minY>work.maxY)return ActionResult.fail("Высота области вне границ мира");
                work.x=(a.x()+b.x())/2; work.z=(a.z()+b.z())/2;
                work.halfX=(Math.abs(b.x()-a.x())+1)/2;
                work.halfZ=(Math.abs(b.z()-a.z())+1)/2;
                work.level=(work.minY+work.maxY)/2;
            } else if ("polygon".equals(shapeType)) {
                int minY=geometry.stream().mapToInt(Colony.WorkPoint::y).min().orElse(level);
                int maxY=geometry.stream().mapToInt(Colony.WorkPoint::y).max().orElse(level);
                work.minY=Math.max(p.serverLevel().getMinBuildHeight(),minY-32);
                work.maxY=Math.min(p.serverLevel().getMaxBuildHeight()-1,maxY+32);
                work.level=geometry.stream().mapToInt(Colony.WorkPoint::y).sum()/geometry.size();
            }
            colony.workOrders.put(resident.id, work);
            resident.manualFollow = false;
            resident.manualOrder = false;
            resident.manualHauler = false;
            resident.orderQueue.clear();
            resident.building = 0;
            resident.assignedProfession = role;
            resident.status = "приказ: " + labels[o.kind()];
            accepted++;
        }
        if (accepted == 0) return ActionResult.fail(denied ? "Нельзя отдавать приказы рабочим чужого поселения"
                : "Выберите подходящих рабочих (универсальные рабочие могут выполнять эту задачу)");
        String message = o.arg() == -1
                ? "Видимость назначенных рабочих зон обновлена: " + (overlay == 0 ? "выкл." : overlay == 1 ? "слабая" : "яркая")
                    + " · рабочих: " + accepted
                : "Участок назначен: " + labels[o.kind()] + " · рабочих: " + accepted
                    + (incompatible > 0 ? " · не подходят по профессии: " + incompatible : "")
                    + ("polygon".equals(shapeType) ? " · многоугольник · вершин: " + geometry.size()
                        : "trees".equals(shapeType) ? " · деревьев: " + geometry.size()
                        : " · радиус: " + o.arg())
                    + " · отображение: " + (overlay == 0 ? "выкл." : overlay == 1 ? "слабое" : "яркое");
        return ActionResult.ok(message);
    }

    /** Only follow the player or a living unit controlled by that player. */
    private static boolean mayFollowTarget(ServerPlayer player, Entity target) {
        if (target == player) return true;
        if (!(target instanceof net.minecraft.world.entity.LivingEntity living)
                || !living.isAlive() || target.level() != player.serverLevel()) return false;
        if (target instanceof TroopEntity troop) return player.getUUID().toString().equals(troop.ownerId());
        if (target instanceof WFWorker worker) {
            Colony colony = SettleMod.colony(worker.colonyId);
            return mayControl(player, colony);
        }
        String type = ForgeRegistries.ENTITY_TYPES.getKey(target.getType()).toString();
        if (!"wf_people:npc".equals(type)) return false;
        String owner = "", controller = "";
        try { owner = String.valueOf(target.getClass().getMethod("ownerId").invoke(target)); }
        catch (ReflectiveOperationException | RuntimeException ignored) { }
        try { controller = String.valueOf(target.getClass().getMethod("controllerId").invoke(target)); }
        catch (ReflectiveOperationException | RuntimeException ignored) { }
        String authority = controller;
        try {
            if (owner != null && !owner.isBlank()) {
                UUID.fromString(owner);
                authority = owner;
            }
        } catch (IllegalArgumentException legacyCharacterId) {
            // Generated NPCs may carry a character key as owner and a scoped player lease.
        }
        return player.getUUID().toString().equals(authority)
                || (authority == null || authority.isBlank()) && player.getServer() != null
                    && player.getServer().isSingleplayer();
    }

    /** Stable settlement identity; physical entity UUIDs are not persisted in squad rosters. */
    static Squads.MemberRef memberRef(ServerPlayer player, Entity entity) {
        if (!(entity instanceof WFWorker worker)) return null; Colony colony = SettleMod.colony(worker.colonyId);
        if (colony == null || worker.worker() == null || !mayControl(player, colony)) return null;
        String id = worker.syncedColonyId() + ":" + worker.syncedWorkerId();
        return id.isBlank() ? null : new Squads.MemberRef(Squads.MemberKind.WORKER, id);
    }

    static ActionResult formation(ServerPlayer player, OrderPacket packet) {
        List<WFWorker> selected = new ArrayList<>();
        for (String raw : packet.ids()) { Entity entity; try { entity = player.serverLevel().getEntity(UUID.fromString(raw)); } catch (RuntimeException invalid) { entity = null; }
            if (!(entity instanceof WFWorker worker) || worker.worker() == null) continue; Colony colony = worker.colony(); if (colony != null && mayControl(player, colony)) selected.add(worker); }
        if (selected.isEmpty()) return null; double centerX = 0.0D, centerZ = 0.0D;
        for (WFWorker body : selected) { centerX += body.getX(); centerZ += body.getZ(); } centerX /= selected.size(); centerZ /= selected.size();
        double yaw = selected.get(0).getYRot();
        if (packet.queue()) { try { yaw = Double.parseDouble(packet.target()); } catch (RuntimeException invalid) { return ActionResult.fail("Не задано направление построения рабочих"); } centerX = packet.x(); centerZ = packet.z(); }
        if (!Double.isFinite(centerX) || !Double.isFinite(centerZ) || !Double.isFinite(yaw)) return ActionResult.fail("Координаты построения рабочих некорректны");
        Formations.Type type = Formations.Type.values()[Math.floorMod(packet.arg(), Formations.Type.values().length)];
        int formationSize = selected.size();
        for (WFWorker body : selected) {
            Squads.MemberRef member = memberRef(player, body);
            Squads.Squad squad = member == null ? null : TroopsMod.SQUADS.memberSquadOf(member);
            if (squad != null) {
                for (Squads.MemberRef rosterMember : squad.roster)
                    TroopsMod.SQUADS.ensureFormationSlot(squad.id, rosterMember);
                formationSize = Math.max(formationSize, squad.roster.size());
            }
        }
        List<double[]> destinations = Formations.place(Formations.slots(type, formationSize, 1.6D),
                centerX, centerZ, yaw);
        int accepted = 0;
        for (int i = 0; i < selected.size(); i++) {
            WFWorker body = selected.get(i); Colony colony = body.colony();
            if (colony == null || body.worker() == null) continue;
            Squads.MemberRef member = memberRef(player, body);
            Squads.Squad squad = member == null ? null : TroopsMod.SQUADS.memberSquadOf(member);
            int slot = squad == null ? i : TroopsMod.SQUADS.ensureFormationSlot(squad.id, member);
            if (slot < 0 || slot >= destinations.size()) slot = i % destinations.size();
            double[] destination = destinations.get(slot);
            try {
                colony.s.holdFormationAt(body.workerId, destination[0] - colony.cx,
                        destination[1] - colony.cz);
                colony.workOrders.remove(body.workerId);
                accepted++;
            } catch (RuntimeException ignored) { }
        }
        String message = "Строй рабочих: " + accepted + "/" + selected.size() + " · " + type.title;
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(message), true); return accepted > 0 ? ActionResult.ok(message) : ActionResult.fail(message);
    }

    static ActionResult command(ServerPlayer p, OrderPacket o) {
        ServerLevel lv = p.serverLevel();
        int done = 0;
        boolean denied = false;
        String where = "";
        for (String id : o.ids()) {
            Entity e;
            try {
                e = lv.getEntity(UUID.fromString(id));
            } catch (IllegalArgumentException ex) {
                continue;
            }
            if (!(e instanceof WFWorker w)) continue;
            Colony c = SettleMod.colony(w.colonyId);
            Worker resident = w.worker();
            if (c == null || resident == null) continue;
            if (!mayControl(p, c)) { denied = true; continue; }
            if (o.action() == OrderPacket.RELEASE) {
                try {
                    c.s.unassign(w.workerId);
                    c.workOrders.remove(w.workerId);
                    done++;
                } catch (RuntimeException ignored) {}
                continue;
            }
            if (o.action() == OrderPacket.WORK_FOLLOW) {
                String followId = o.target() == null || o.target().isBlank()
                        ? p.getUUID().toString() : o.target();
                Entity followTarget;
                try { followTarget = lv.getEntity(UUID.fromString(followId)); }
                catch (IllegalArgumentException ex) { followTarget = null; }
                if (followTarget == null || !mayFollowTarget(p, followTarget)) {
                    denied = true;
                    where = "цель следования не найдена или не принадлежит игроку";
                    continue;
                }
                c.workOrders.remove(w.workerId);
                // Preserve the workplace before suspending it for a temporary escort/follow order.
                // A later MOVE/STOP can then resume the original profession instead of losing it.
                if (resident.building > 0 && resident.manualReturnBuilding <= 0)
                    resident.manualReturnBuilding = resident.building;
                resident.manualFollow = true;
                // Kept in the existing persisted field; it now stores the actual
                // follow-target UUID (player, owned NPC, troop or owned worker).
                resident.manualFollowOwner = followTarget.getUUID().toString();
                resident.manualOrder = false;
                resident.building = 0;
                resident.orderQueue.clear();
                resident.status = followTarget == p ? "следует за правителем" : "следует за союзником";
                done++;
                where = followTarget == p ? "следовать за игроком" : "следовать за союзником";
                continue;
            }
            if (o.action() == OrderPacket.WORK_STOP || o.action() == OrderPacket.WORK_HOLD) {
                try {
                    double x = w.getX() - c.cx, z = w.getZ() - c.cz;
                    c.s.holdAt(w.workerId, x, z);
                    c.workOrders.remove(w.workerId);
                    done++;
                    where = o.action() == OrderPacket.WORK_STOP ? "остановиться" : "удерживать позицию";
                } catch (RuntimeException ex) { where = ex.getMessage(); }
                continue;
            }
            Building b = c.buildingAt((int) Math.floor(o.x()), (int) Math.floor(o.z()));
            try {
                if (b == null) {
                    c.s.moveTo(w.workerId,o.x()-c.cx,o.z()-c.cz,o.queue());
                    where=o.queue()?"очередь маршрута":"точку назначения";
                } else {
                    c.s.assign(w.workerId, b.uid);
                    where = b.def.name;
                }
                c.workOrders.remove(w.workerId);
                done++;
            } catch (RuntimeException ex) {
                where = ex.getMessage();
            }
        }
        if (done == 0) {
            if (denied) return ActionResult.fail("Это поселение не ваше: приказы рабочим отдаёт его правитель");
            return ActionResult.fail(o.action() == OrderPacket.RELEASE ? "Рабочие не выбраны"
                    : where.isEmpty() ? "Здесь нет здания своего поселения" : where);
        }
        String message = o.action() == OrderPacket.RELEASE ? "Освобождено рабочих: " + done : "Отправлено в «" + where + "»: " + done;
        return ActionResult.ok(message);
    }
}
