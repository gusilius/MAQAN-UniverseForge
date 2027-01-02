package dev.worldforge.troops.mc;

import dev.worldforge.mod.api.ActionResult;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Worker;
import dev.worldforge.settle.mc.Colony;
import dev.worldforge.settle.mc.SettleMod;
import dev.worldforge.settle.mc.WFWorker;
import dev.worldforge.troops.Formations;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.FormationSlotAvailability;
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

    /** Assign selected settlement workers / their canonical NPC bodies directly to a physical construction ghost. */
    static ActionResult constructionSite(ServerPlayer player, OrderPacket packet) {
        if (!ModListLoaded.settlements()) return ActionResult.fail("Для строительства нужен wf_settle");
        int x = (int) Math.floor(packet.x()), y = packet.arg(), z = (int) Math.floor(packet.z());
        BlockPos hit = new BlockPos(x, y, z);
        if (!isChunkLoaded(player.serverLevel(), hit))
            return ActionResult.fail("Чанк строительной площадки не загружен");
        Colony colony = null;
        Building building = null;
        Colony.Site site = null;
        String dimension = player.serverLevel().dimension().location().toString();
        for (Colony candidate : SettleMod.COLONIES.values()) {
            if (!dimension.equals(candidate.dim) || !mayControl(player, candidate)) continue;
            Building candidateBuilding = candidate.buildingAt(x, y, z);
            Colony.Site candidateSite = candidateBuilding == null ? null : candidate.sites.get(candidateBuilding.uid);
            if (candidateBuilding == null || candidateSite == null || !candidateSite.physicalPending) continue;
            if (x < candidateSite.x || x >= candidateSite.x + candidateSite.sx
                    || y < candidateSite.y || y >= candidateSite.y + candidateSite.sy
                    || z < candidateSite.z || z >= candidateSite.z + candidateSite.sz) continue;
            colony = candidate; building = candidateBuilding; site = candidateSite;
            break;
        }
        if (colony == null || building == null || site == null)
            return ActionResult.fail("Под курсором нет доступного активного строительного призрака");
        int requestedUid;
        try { requestedUid = Integer.parseInt(packet.target()); }
        catch (NumberFormatException invalid) { return ActionResult.fail("Некорректный ID строительной площадки"); }
        if (requestedUid != building.uid)
            return ActionResult.fail("ID призрака не совпадает с серверной площадкой");
        double nearestX = Math.max(site.x, Math.min(site.x + site.sx, player.getX()));
        double nearestY = Math.max(site.y, Math.min(site.y + site.sy, player.getY()));
        double nearestZ = Math.max(site.z, Math.min(site.z + site.sz, player.getZ()));
        if (player.distanceToSqr(nearestX, nearestY, nearestZ) > 64.0D)
            return ActionResult.fail("Строительный призрак вне радиуса приказа");
        int builders = 0, specialists = 0, rejected = 0;
        java.util.LinkedHashSet<Integer> resolved = new java.util.LinkedHashSet<>();
        for (String raw : packet.ids()) {
            Entity entity;
            try { entity = player.serverLevel().getEntity(UUID.fromString(raw)); }
            catch (RuntimeException invalid) { entity = null; }
            if (entity == null || !entity.isAlive()) { rejected++; continue; }
            // Adopted external mobs keep their original EntityType/AI/equipment and UUID.
            // They receive a construction lease through the existing external-mob controller;
            // no synthetic Worker or duplicate Character record is created.
            if (entity instanceof net.minecraft.world.entity.Mob external
                    && !(external instanceof TroopEntity)) {
                // A normal third-party/vanilla Mob can be adopted on demand. adopt()
                // refuses a foreign owner and preserves the original physical entity.
                boolean alreadyControlled = ExternalMobController.memberRef(player, external) != null;
                if (!alreadyControlled
                        && !ExternalMobController.adopt(external, player.getUUID().toString(), "general")) {
                    rejected++;
                    continue;
                }
                double targetX = site.x + site.sx * 0.5D;
                double targetY = site.y + Math.min(site.sy - 1, Math.max(0, site.sy / 2));
                double targetZ = site.z + site.sz * 0.5D;
                if (ExternalMobController.assignConstruction(external, player.getUUID().toString(),
                        colony.s.id, building.uid, targetX, targetY, targetZ)) {
                    builders++;
                } else rejected++;
                continue;
            }
            Worker resident = null;
            if (entity instanceof WFWorker body) {
                if (!mayControl(player, body.colony()) || body.colony() != colony) { rejected++; continue; }
                resident = body.worker();
            } else {
                Squads.MemberRef identity = NpcBodyOrders.memberRef(player, entity);
                if (identity != null && identity.kind() == Squads.MemberKind.CHARACTER) {
                    for (Worker candidate : colony.s.workers) {
                        if (candidate.person != null && candidate.person.equals(identity.id())) {
                            resident = candidate;
                            break;
                        }
                    }
                }
            }
            if (resident == null || !resolved.add(resident.id)) { rejected++; continue; }
            Colony.WorkOrder existingWork = colony.workOrders.get(resident.id);
            boolean constructionClearance = existingWork != null && existingWork.constructionAssist;
            if (existingWork != null && !constructionClearance) { rejected++; continue; }
            if (constructionClearance) {
                colony.workOrders.remove(resident.id);
                resident.assignedProfession = "";
            }
            boolean idleForSpecialty = resident.building == 0 && !resident.manualOrder
                    && !resident.manualFollow && !resident.manualHauler && !resident.formationHold
                    && (resident.assignedProfession == null || resident.assignedProfession.isBlank())
                    && resident.lifeAction.isBlank();
            if (resident.canPerform("builder")) {
                int previousUid = resident.building;
                Building oldJob = previousUid == 0 ? null : colony.s.building(previousUid);
                Colony.Site previousSite = previousUid == 0 ? null : colony.sites.get(previousUid);
                if (previousUid != 0 && oldJob == null) { rejected++; continue; }
                if (previousUid == building.uid) {
                    resident.constructionQueue.remove(Integer.valueOf(building.uid));
                    resident.assignedProfession = "builder";
                    resident.status = "уже работает на этой площадке";
                } else if (previousUid != 0 && oldJob.state == Building.State.DONE
                        && (previousSite == null || !previousSite.physicalPending)) {
                    // Borrow an ordinary completed workplace, but never detach a builder
                    // from another active physical site without preserving that site in queue.
                    site.borrowedWorkers.putIfAbsent(resident.id, new Colony.Site.BorrowedAssignment(
                            previousUid, resident.assignedProfession, resident.status));
                    resident.building = building.uid;
                    resident.assignedProfession = "builder";
                    resident.manualReturnBuilding = 0;
                    resident.status = "назначен на строительную площадку #" + building.uid;
                } else if (packet.queue() && previousUid != 0) {
                    boolean preserveCurrent = oldJob != null
                            && (oldJob.state != Building.State.DONE || previousSite != null && previousSite.physicalPending);
                    boolean addPrevious = preserveCurrent && !resident.constructionQueue.contains(previousUid);
                    boolean addTarget = !resident.constructionQueue.contains(building.uid);
                    int requiredSlots = (addPrevious ? 1 : 0) + (addTarget ? 1 : 0);
                    if (resident.constructionQueue.size() + requiredSlots > Worker.MAX_CONSTRUCTION_SITES) {
                        rejected++; continue;
                    }
                    if (addPrevious) resident.constructionQueue.addFirst(previousUid);
                    if (addTarget) resident.constructionQueue.addLast(building.uid);
                    resident.status = "ожидает строительную площадку #" + building.uid;
                } else {
                    if (previousUid != 0 && oldJob != null
                            && (oldJob.state != Building.State.DONE || previousSite != null && previousSite.physicalPending)
                            && !resident.constructionQueue.contains(previousUid)) {
                        if (resident.constructionQueue.size() >= Worker.MAX_CONSTRUCTION_SITES) {
                            rejected++; continue;
                        }
                        resident.constructionQueue.addFirst(previousUid);
                    }
                    resident.building = building.uid;
                    resident.assignedProfession = "builder";
                    resident.manualReturnBuilding = 0;
                    resident.status = "срочно перенаправлен на площадку #" + building.uid;
                }
                site.releasedWorkers.remove(resident.id);
                site.preferredWorkers.remove(resident.id);
                builders++;
            } else if (idleForSpecialty && (resident.canPerform("lumberjack")
                    || resident.canPerform("stonemason") || resident.canPerform("miner"))) {
                site.preferredWorkers.add(resident.id);
                resident.assignedProfession = "";
                resident.status = "ожидает подходящую задачу расчистки площадки #" + building.uid;
                specialists++;
            } else {
                rejected++;
            }
        }
        if (builders + specialists == 0)
            return ActionResult.fail("В выделении нет свободных строителей или подходящих специалистов"
                    + (rejected > 0 ? " · отклонено: " + rejected : ""));
        return ActionResult.ok("Приказ на призрак «" + building.def.name + "» #" + building.uid
                + " · строителей в очереди: " + builders + " · специалистов расчистки: " + specialists
                + (rejected > 0 ? " · неподходящих/занятых: " + rejected : ""));
    }

    /** Avoid a hard optional-linkage dependency in common order dispatch. */
    private static final class ModListLoaded {
        static boolean settlements() { return net.minecraftforge.fml.ModList.get().isLoaded("wf_settle"); }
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

    static Squads.MemberRef memberRefForRoster(WFWorker worker) {
        if (worker == null || !worker.isAlive() || worker.worker() == null) return null;
        Colony colony = SettleMod.colony(worker.colonyId);
        if (colony == null) return null;
        String id = worker.syncedColonyId() + ":" + worker.syncedWorkerId();
        return id.isBlank() || id.startsWith(":") || id.endsWith(":")
                ? null : new Squads.MemberRef(Squads.MemberKind.WORKER, id);
    }

    static String rosterOwner(WFWorker worker) {
        Colony colony = worker == null ? null : SettleMod.colony(worker.colonyId);
        return colony == null ? "" : colony.owner;
    }

    static ActionResult formation(ServerPlayer player, OrderPacket packet, FormationOrders.Context context) {
        if (context == null) return null;
        int accepted = 0, rejected = 0, candidates = 0;
        for (FormationOrders.Participant participant : context.participants) {
            if (!(participant.entity() instanceof WFWorker body) || body.worker() == null) continue;
            candidates++;
            Colony colony = body.colony();
            if (colony == null || !mayControl(player, colony)) continue;
            List<double[]> positions = context.positions(participant.squad());
            int slot = context.slot(participant);
            double[] destination = FormationSlotAvailability.assignedSlot(slot, positions);
            if (destination == null) {
                rejected++;
                continue;
            }
            if (!FormationSlotAvailability.usable(destination)) {
                rejected++;
                continue;
            }
            try {
                colony.s.holdFormationAt(body.workerId, destination[0] - colony.cx,
                        destination[1] - colony.cz);
                accepted++;
            } catch (RuntimeException ignored) { rejected++; }
        }
        if (candidates == 0) return null;
        String message = "Строй рабочих: принято " + accepted + ", отклонено " + rejected
                + " · " + context.type.title;
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(message), true);
        return accepted > 0 ? ActionResult.ok(message) : ActionResult.fail(message);
    }

    private static void reasonForRecoveryFailure(Squads.Squad squad, Squads.MemberRef member,
                                                 long generation, RuntimeException failure) {
        TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                new Squads.ParticipantFeedback("STUCK",
                        "Не удалось сохранить обходной слот рабочего: " + failure.getClass().getSimpleName(),
                        true, false, true, -1.0D));
    }

    /** Publishes the live settlement-worker executor state for the canonical roster. */
    static void step(net.minecraft.server.MinecraftServer server, Squads.Squad squad) {
        if (server == null || squad == null) return;
        long generation = squad.orderGeneration();
        Squads.Order order = squad.current();
        for (Squads.MemberRef member : TroopsMod.SQUADS.controlledRosterMembers(squad)) {
            if (member.kind() != Squads.MemberKind.WORKER) continue;
            UUID physicalId;
            try {
                String raw = TroopsMod.SQUADS.recipientEntityId(squad, member);
                physicalId = raw == null || raw.isBlank() ? null : UUID.fromString(raw);
            } catch (IllegalArgumentException invalid) {
                physicalId = null;
            }
            Entity entity = physicalId == null ? null : TroopsMod.find(physicalId);
            if (!(entity instanceof WFWorker body) || !body.isAlive()) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("WAITING", "Тело рабочего не загружено", false,
                                false, false, -1.0D));
                continue;
            }
            CommandMovementCapabilities.prepare(body);
            Colony colony = body.colony();
            Worker resident = body.worker();
            if (colony == null || resident == null) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("REJECTED", "Рабочий больше не зарегистрирован в поселении",
                                true, false, true, -1.0D));
                continue;
            }
            if (!squad.owner.equals(colony.owner)) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("REJECTED", "Владелец поселения не совпадает с владельцем группы",
                                true, false, true, -1.0D));
                continue;
            }
            if (order == null) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("IDLE", resident.status, true, false, false, -1.0D));
                continue;
            }
            if (order.kind() == Squads.Kind.REFORM) {
                double canonicalX = colony.cx + (resident.formationRecovery
                        ? resident.formationBaseX : resident.orderX);
                double canonicalZ = colony.cz + (resident.formationRecovery
                        ? resident.formationBaseZ : resident.orderZ);
                double[] destination = FormationRecovery.destination(body, squad, member, canonicalX, canonicalZ,
                        body.getYRot(), FormationRecovery.occupiedSlots(body, squad));
                try {
                    if (resident.formationRecovery) {
                        if (Math.abs(destination[0] - canonicalX) <= 0.05D
                                && Math.abs(destination[1] - canonicalZ) <= 0.05D) {
                            colony.s.restoreFormationSlot(body.workerId);
                        } else if (Math.abs(destination[0] - (colony.cx + resident.orderX)) > 0.05D
                                || Math.abs(destination[1] - (colony.cz + resident.orderZ)) > 0.05D) {
                            colony.s.recoverFormationAt(body.workerId, destination[0] - colony.cx,
                                    destination[1] - colony.cz, resident.formationBaseX, resident.formationBaseZ);
                        }
                    } else if (Math.abs(destination[0] - canonicalX) > 0.05D
                            || Math.abs(destination[1] - canonicalZ) > 0.05D) {
                        colony.s.recoverFormationAt(body.workerId, destination[0] - colony.cx,
                                destination[1] - colony.cz, resident.orderX, resident.orderZ);
                    }
                } catch (RuntimeException recoveryFailure) {
                    reasonForRecoveryFailure(squad, member, generation, recoveryFailure);
                }
            } else if (resident.formationRecovery) {
                try { colony.s.restoreFormationSlot(body.workerId); }
                catch (RuntimeException recoveryFailure) {
                    reasonForRecoveryFailure(squad, member, generation, recoveryFailure);
                }
            }
            var navigation = body.getNavigation();
            boolean moving = navigation != null && !navigation.isDone();
            boolean blocked = navigation != null && navigation.isStuck();
            boolean completed = false;
            double distance = -1.0D;
            String reason = "";
            switch (order.kind()) {
                case MOVE, RETREAT, ATTACK_MOVE, PATROL -> {
                    distance = Math.sqrt(body.distanceToSqr(order.x(), body.getY(), order.z()));
                    completed = distance <= 2.5D && !moving;
                }
                case REFORM -> {
                    // Formation slots are persisted relative to the settlement centre;
                    // the squad centre is not an individual worker's destination.
                    double targetX = colony.cx + resident.orderX;
                    double targetZ = colony.cz + resident.orderZ;
                    distance = Math.sqrt(body.distanceToSqr(targetX, body.getY(), targetZ));
                    completed = resident.formationHold && distance <= 2.5D && !moving;
                }
                case FOLLOW -> {
                    UUID targetId;
                    try {
                        String raw = order.target() == null || order.target().isBlank()
                                ? squad.owner : order.target();
                        targetId = UUID.fromString(raw);
                    } catch (IllegalArgumentException invalid) {
                        targetId = null;
                    }
                    if (targetId == null) {
                        blocked = true;
                        reason = "Идентификатор цели следования некорректен";
                    } else {
                        Entity target = body.level() instanceof ServerLevel level
                                ? level.getEntity(targetId) : null;
                        if (target == null) {
                            // A valid target UUID that is not currently materialized is
                            // not a rejection: keep FOLLOW pending so it resumes after
                            // the target's chunk/entity is loaded again.
                            reason = "Ожидается загрузка цели следования";
                            moving = false;
                        } else if (!(target instanceof net.minecraft.world.entity.LivingEntity living)
                                || !living.isAlive() || target == body) {
                            blocked = true;
                            reason = "Цель следования недействительна";
                        } else {
                            distance = Math.sqrt(body.distanceToSqr(target));
                            if (distance <= 3.5D) moving = false;
                        }
                    }
                }
                case GUARD, HOLD, STOP -> {
                    // STOP/HOLD are persistent posts implemented by holdAt(); the
                    // manualOrder flag intentionally remains set while the worker holds.
                    distance = Math.sqrt(body.distanceToSqr(colony.cx + resident.orderX,
                            body.getY(), colony.cz + resident.orderZ));
                    completed = resident.formationHold && !resident.manualFollow
                            && distance <= 2.5D && !moving && body.getTarget() == null;
                }
                case ATTACK -> {
                    // MixedOrders deliberately does not issue combat orders to workers.
                    // Do not turn an unrelated squad ATTACK into a false worker failure.
                    reason = "Рабочий не является боевым участником приказа ATTACK";
                    moving = false;
                }
                default -> { }
            }
            if (blocked && reason.isBlank()) reason = "Навигация рабочего сообщает о застревании";
            else if (!blocked && !completed && !moving && reason.isBlank())
                reason = resident.status == null || resident.status.isBlank()
                        ? "Рабочий ожидает следующего шага" : resident.status;
            if (order.kind() == Squads.Kind.ATTACK) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("IDLE", reason, true, false, false, -1.0D));
                continue;
            }
            String state = blocked ? "STUCK" : completed ? "COMPLETED"
                    : moving ? "EXECUTING" : "WAITING";
            TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                    new Squads.ParticipantFeedback(state, reason, true, moving, blocked, distance));
        }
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
                    // HOLD/STOP is temporary: retain the resident's work-area plan so
                    // the settlement can resume it when the RTS post is released.
                    done++;
                    where = o.action() == OrderPacket.WORK_STOP ? "остановиться" : "удерживать позицию";
                } catch (RuntimeException ex) { where = ex.getMessage(); }
                continue;
            }
            Building b = c.buildingAt((int) Math.floor(o.x()), (int) Math.floor(o.z()));
            try {
                if (b == null) {
                    // A plain MOVE suspends, rather than destroys, the existing work-area plan.
                    c.s.moveTo(w.workerId, o.x() - c.cx, o.z() - c.cz, o.queue());
                    where = o.queue() ? "очередь маршрута" : "точку назначения";
                } else {
                    // Assigning a new workplace intentionally replaces the old area job.
                    c.s.assign(w.workerId, b.uid);
                    c.workOrders.remove(w.workerId);
                    where = b.def.name;
                }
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
