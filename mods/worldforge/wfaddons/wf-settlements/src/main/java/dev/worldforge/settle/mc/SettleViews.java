package dev.worldforge.settle.mc;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.WFNet;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Settlement;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.LinkedHashMap;
import java.util.Map;

/** Сервер -> клиент: состояние поселения и описания зданий для окон wf_settle:panel и wf_settle:hud. */
public final class SettleViews {
    public static final String PANEL = "wf_settle:panel", HUD = "wf_settle:hud", EDITOR_RESULT = "wf_settle:editor_result";

    public static void sendEditorResult(ServerPlayer player, String request, boolean success, String message) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("request", request); result.put("success", success);
        result.put("message", message == null || message.isBlank() ? (success ? "Сохранено." : "Неизвестная ошибка.") : message);
        WFNet.sendView(player, EDITOR_RESULT, Json.write(result));
    }

    private static java.util.List<String> identityOptions(ServerPlayer player, boolean races) {
        java.util.Set<String> values = new java.util.TreeSet<>();
        if (races && net.minecraftforge.fml.ModList.get().isLoaded("wf_origins")) {
            try {
                Class<?> type = Class.forName("dev.worldforge.origins.mc.OriginsMod");
                Object defs = type.getField("DEFS").get(null);
                Object map = defs.getClass().getField("races").get(defs);
                if (map instanceof Map<?, ?> entries) for (Object key : entries.keySet()) values.add(String.valueOf(key));
            } catch (ReflectiveOperationException | LinkageError error) {
                SettleMod.LOGGER.warn("wf_settle: cannot load identity options: {}", error.toString());
            }
        }
        if (!races && net.minecraftforge.fml.ModList.get().isLoaded("wf_people")) {
            try {
                Class<?> type = Class.forName("dev.worldforge.people.mc.PeopleMod");
                Object bank = type.getField("NAMES").get(null);
                Object snapshot = bank.getClass().getMethod("catalogSnapshot").invoke(bank);
                if (snapshot instanceof Map<?, ?> root && root.get("cultures") instanceof Map<?, ?> cultures)
                    for (Object key : cultures.keySet()) values.add(String.valueOf(key));
            } catch (ReflectiveOperationException | LinkageError error) {
                SettleMod.LOGGER.warn("wf_settle: cannot load culture options: {}", error.toString());
            }
        }
        return java.util.List.copyOf(values);
    }

    private SettleViews() {}

    private static boolean loaded(ServerLevel level, net.minecraft.core.BlockPos pos) {
        return level != null && level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    private static String physicalEntityUuid(String characterId) {
        if (characterId == null || characterId.isBlank()
                || !net.minecraftforge.fml.ModList.get().isLoaded("wf_people")) return "";
        try {
            var registry = dev.worldforge.people.mc.PeopleMod.authority().registryForGlobal(characterId);
            if (registry == null) return "";
            return registry.entityBindingUuidsForGlobal(characterId).values().stream()
                    .filter(value -> value != null && !value.isBlank())
                    .filter(value -> {
                        try { java.util.UUID.fromString(value); return true; }
                        catch (IllegalArgumentException ignored) { return false; }
                    }).findFirst().orElse("");
        } catch (RuntimeException ignored) { return ""; }
    }

    /** Prefer the live canonical entity position; use the saved settlement projection only as a fallback. */
    private static net.minecraft.world.phys.Vec3 workerPosition(ServerLevel level, Colony colony,
                                                                 dev.worldforge.settle.Worker worker) {
        if (level != null) {
            String entityId = physicalEntityUuid(worker.person);
            if (!entityId.isBlank()) {
                try {
                    net.minecraft.world.entity.Entity entity = level.getEntity(java.util.UUID.fromString(entityId));
                    if (entity != null && entity.isAlive()) return entity.position();
                } catch (IllegalArgumentException ignored) { }
            }
            int x = net.minecraft.util.Mth.floor(colony.cx + worker.x);
            int z = net.minecraft.util.Mth.floor(colony.cz + worker.z);
            net.minecraft.core.BlockPos probe = new net.minecraft.core.BlockPos(x, level.getMinBuildHeight(), z);
            if (loaded(level, probe)) {
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                return new net.minecraft.world.phys.Vec3(x + 0.5D, y, z + 0.5D);
            }
        }
        return new net.minecraft.world.phys.Vec3(colony.cx + worker.x, 64.0D, colony.cz + worker.z);
    }

    private static net.minecraft.world.entity.Entity entityForWorker(ServerLevel level, Colony colony,
                                                                          dev.worldforge.settle.Worker worker) {
        java.util.UUID id = Bodies.LIVE.get(Bodies.key(colony.s.id, worker.id));
        return id == null ? null : level.getEntity(id);
    }

    /** Compact in-world building inspector opened by a world click, including first-person item use. */
    public static void sendBuildingInfo(ServerPlayer player, Colony colony, Building building) {
        if (player == null || colony == null || building == null) return;
        Colony.Site site = colony.sites.get(building.uid);
        ServerLevel level = colony.level(player.getServer());
        Blueprints.Plan plan = level == null ? null : Blueprints.get(level, building.def);
        int total = plan == null || !plan.valid() ? 0 : plan.blocks().size();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("uid", building.uid);
        data.put("name", building.def.name);
        data.put("definition", building.def.id);
        data.put("state", building.state.name());
        data.put("status", building.status == null ? "" : building.status);
        data.put("progress", building.def.work > 0.0D
                ? Math.max(0, Math.min(100, (int) Math.round(building.progress * 100.0D / building.def.work))) : 100);
        data.put("paused", building.paused);
        data.put("priority", building.priority);
        data.put("placed", site == null ? 0 : site.placed);
        data.put("total", total);
        data.put("builders_required", Math.max(1, building.def.builders));
        data.put("material_wait", site == null ? "" : site.materialWait);
        data.put("required_resources", new LinkedHashMap<>(building.def.cost));
        double physicalRate = level == null || site == null ? 0.0D
                : BuildingSite.estimatedPhysicalBlocksPerSecond(level, colony, building);
        int remainingBlocks = Math.max(0, total - (site == null ? 0 : site.placed));
        data.put("blocks_per_second", physicalRate);
        data.put("eta_seconds", physicalRate > 0.0D ? Math.ceil(remainingBlocks / physicalRate) : -1.0D);
        data.put("remaining_blocks", remainingBlocks);
        data.put("x", site == null ? colony.worldX(building) - building.def.sizeX / 2 : site.x);
        data.put("y", site == null ? 0 : site.y);
        data.put("z", site == null ? colony.worldZ(building) - building.def.sizeZ / 2 : site.z);
        data.put("sx", site == null ? building.def.sizeX : site.sx);
        data.put("sy", site == null ? 1 : site.sy);
        data.put("sz", site == null ? building.def.sizeZ : site.sz);
        java.util.List<Object> crew = new java.util.ArrayList<>();
        for (dev.worldforge.settle.Worker worker : colony.s.assigned(building.uid)) {
            if (!worker.workRole().equals("builder")) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", worker.id);
            row.put("name", worker.name == null ? "Рабочий #" + worker.id : worker.name);
            row.put("profession", worker.workRole());
            row.put("status", worker.status == null ? "" : worker.status);
            row.put("alive", level != null && entityForWorker(level, colony, worker) instanceof WFWorker body && body.isAlive());
            crew.add(row);
        }
        data.put("crew", crew);
        data.put("crew_count", crew.size());
        java.util.List<Object> availableBuilders = new java.util.ArrayList<>();
        for (dev.worldforge.settle.Worker worker : colony.s.workers) {
            if (!worker.canPerform("builder") || worker.building == building.uid
                    || worker.manualOrder || worker.manualFollow || worker.manualHauler
                    || !worker.lifeAction.isBlank() || colony.workOrders.containsKey(worker.id)
                    || worker.constructionQueue.size() >= dev.worldforge.settle.Worker.MAX_CONSTRUCTION_SITES) continue;
            Map<String, Object> candidate = new LinkedHashMap<>();
            candidate.put("id", worker.id);
            candidate.put("name", worker.name == null ? "Рабочий #" + worker.id : worker.name);
            candidate.put("profession", worker.workRole());
            candidate.put("status", worker.status == null ? "" : worker.status);
            availableBuilders.add(candidate);
            if (availableBuilders.size() >= 24) break;
        }
        data.put("available_builders", availableBuilders);
        java.util.List<Object> clearance = new java.util.ArrayList<>();
        for (Map.Entry<Integer, Colony.WorkOrder> entry : colony.workOrders.entrySet()) {
            Colony.WorkOrder order = entry.getValue();
            if (!order.constructionAssist || order.constructionSiteUid != building.uid) continue;
            dev.worldforge.settle.Worker worker = colony.s.worker(entry.getKey());
            if (worker == null) continue;
            Map<String, Object> task = new LinkedHashMap<>();
            task.put("worker_id", worker.id);
            task.put("name", worker.name == null ? "Рабочий #" + worker.id : worker.name);
            task.put("profession", worker.workRole());
            task.put("mode", order.mode == null ? "" : order.mode);
            task.put("progress", order.clearanceRequiredTicks > 0
                    ? Math.max(0, Math.min(100, order.clearanceProgress * 100 / order.clearanceRequiredTicks)) : 0);
            task.put("status", worker.status == null ? "" : worker.status);
            if (!order.points.isEmpty()) {
                Colony.WorkPoint point = order.points.get(0);
                task.put("x", point.x()); task.put("y", point.y()); task.put("z", point.z());
            }
            clearance.add(task);
        }
        data.put("clearance", clearance);
        WFNet.sendView(player, "wf_settle:building_info", Json.write(data));
    }

    public static void send(ServerPlayer sp, Colony c, String view) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("defs", new java.util.ArrayList<Object>(SettleMod.DEFS_RAW));
        m.put("npc_templates", net.minecraftforge.fml.ModList.get().isLoaded("wf_people")
                ? dev.worldforge.people.mc.NpcTemplateStore.ids(sp.getServer()) : java.util.List.of());
        m.put("s", c.s.toJson());
        java.util.List<Object> workerDeaths = new java.util.ArrayList<>();
        for (Settlement.WorkerDeath death : c.s.workerDeaths) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("worker_id", death.workerId()); row.put("person", death.personId());
            row.put("name", death.name()); row.put("building", death.buildingId());
            row.put("reason", death.reason()); row.put("world_minute", death.worldMinute());
            workerDeaths.add(row);
        }
        m.put("worker_deaths", workerDeaths);
        m.put("construction_free", c.constructionFree);
        m.put("schematics", new java.util.ArrayList<>(SchemLibrary.names()));
        m.put("race_options", identityOptions(sp, true));
        m.put("culture_options", identityOptions(sp, false));
        java.util.List<Object> constructionSites = new java.util.ArrayList<>();
        ServerLevel colonyLevel = c.level(sp.getServer());
        for (Map.Entry<Integer, Colony.Site> entry : c.sites.entrySet()) {
            Building building = c.s.building(entry.getKey());
            if (building == null) continue;
            Colony.Site site = entry.getValue();
            if (!site.physicalPending) continue;
            Blueprints.Plan plan = colonyLevel == null ? null : Blueprints.get(colonyLevel, building.def);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("uid", entry.getKey());
            // Authoritative world-space bounds are sent with the existing construction-site
            // snapshot so the client can pick the whole persistent site, not only its anchor block.
            row.put("name", building.def.name == null ? building.def.id : building.def.name);
            row.put("definition", building.def.id);
            row.put("state", building.state.name());
            row.put("status", building.status == null ? "" : building.status);
            row.put("progress", building.def.work > 0.0D
                    ? Math.max(0, Math.min(100, (int) Math.round(building.progress * 100.0D / building.def.work))) : 100);
            row.put("paused", building.paused);
            row.put("priority", building.priority);
            row.put("x", site.x); row.put("y", site.y); row.put("z", site.z);
            row.put("sx", site.sx); row.put("sy", site.sy); row.put("sz", site.sz);
            row.put("rotation", site.rotation);
            row.put("placed", site.placed);
            row.put("total", plan == null || !plan.valid() ? 0 : plan.blocks().size());
            row.put("builders", (int) c.s.workers.stream().filter(w -> w.building == entry.getKey()
                    && w.workRole().equals("builder")).count());
            row.put("waiting", site.materialWait == null ? "" : site.materialWait);
            row.put("physical_pending", site.physicalPending);
            double blocksPerSecond = colonyLevel == null ? 0.0D
                    : BuildingSite.estimatedPhysicalBlocksPerSecond(colonyLevel, c, building);
            int remainingBlocks = Math.max(0, (plan == null || !plan.valid() ? 0 : plan.blocks().size()) - site.placed);
            row.put("blocks_per_second", blocksPerSecond);
            row.put("remaining_blocks", remainingBlocks);
            row.put("eta_seconds", blocksPerSecond > 0.0D
                    ? Math.ceil(remainingBlocks / blocksPerSecond) : -1.0D);
            row.put("phase", site.physicalPending ? "physical_placement"
                    : building.state == Building.State.BUILDING ? "work_progress"
                    : building.state == Building.State.PLANNED ? "waiting" : "complete");
            row.put("blocked_reason", !site.materialWait.isBlank() ? site.materialWait
                    : blocksPerSecond <= 0.0D && remainingBlocks > 0
                    ? "нет живого строителя рядом со следующим блоком или чанк не загружен" : "");
            java.util.List<Object> clearance = new java.util.ArrayList<>();
            for (Map.Entry<Integer, Colony.WorkOrder> work : c.workOrders.entrySet()) {
                Colony.WorkOrder order = work.getValue();
                if (!order.constructionAssist || order.constructionSiteUid != building.uid) continue;
                dev.worldforge.settle.Worker resident = c.s.worker(work.getKey());
                if (resident == null) continue;
                Map<String, Object> task = new LinkedHashMap<>();
                task.put("worker_id", resident.id);
                task.put("worker_uuid", physicalEntityUuid(resident.person));
                task.put("name", resident.name == null ? "Рабочий #" + resident.id : resident.name);
                task.put("role", resident.workRole());
                task.put("mode", order.mode == null ? "" : order.mode);
                int required = Math.max(0, Math.min(240, order.clearanceRequiredTicks));
                task.put("progress", required > 0
                        ? Math.max(0, Math.min(100, order.clearanceProgress * 100 / required)) : 0);
                task.put("required_ticks", required);
                task.put("priority", order.priority);
                String requiredRole = "wood".equals(order.mode) ? "lumberjack" : "stonemason";
                java.util.List<Integer> replacementCandidates = new java.util.ArrayList<>();
                for (dev.worldforge.settle.Worker candidate : c.s.workers) {
                    if (candidate.id == resident.id || candidate.building != 0 || candidate.manualOrder
                            || candidate.manualFollow || candidate.manualHauler || c.workOrders.containsKey(candidate.id)
                            || (candidate.assignedProfession != null && !candidate.assignedProfession.isBlank())
                            || !candidate.canPerform(requiredRole)) continue;
                    replacementCandidates.add(candidate.id);
                    if (replacementCandidates.size() >= 16) break;
                }
                task.put("replacement_candidates", replacementCandidates);
                task.put("profession", resident.assignedProfession == null || resident.assignedProfession.isBlank()
                        ? resident.workRole() : resident.assignedProfession);
                task.put("status", resident.status == null ? "" : resident.status);
                task.put("block", colonyLevel == null || !loaded(colonyLevel,
                        new net.minecraft.core.BlockPos(order.points.isEmpty() ? 0 : order.points.get(0).x(),
                                order.points.isEmpty() ? 0 : order.points.get(0).y(),
                                order.points.isEmpty() ? 0 : order.points.get(0).z()))
                        ? "неизвестно" : colonyLevel.getBlockState(new net.minecraft.core.BlockPos(
                                order.points.isEmpty() ? 0 : order.points.get(0).x(),
                                order.points.isEmpty() ? 0 : order.points.get(0).y(),
                                order.points.isEmpty() ? 0 : order.points.get(0).z())).getBlock().getName().getString());
                net.minecraft.world.phys.Vec3 workerPosition = workerPosition(colonyLevel, c, resident);
                task.put("worker_x", workerPosition.x);
                task.put("worker_y", workerPosition.y);
                task.put("worker_z", workerPosition.z);
                if (!order.points.isEmpty()) {
                    Colony.WorkPoint point = order.points.get(0);
                    task.put("x", point.x()); task.put("y", point.y()); task.put("z", point.z());
                }
                clearance.add(task);
            }
            row.put("clearance", clearance);
            java.util.List<Object> crew = new java.util.ArrayList<>();
            for (dev.worldforge.settle.Worker resident : c.s.workers) {
                if (resident.building != building.uid || !resident.workRole().equals("builder")) continue;
                Map<String, Object> member = new LinkedHashMap<>();
                member.put("name", resident.name == null ? "Рабочий #" + resident.id : resident.name);
                member.put("status", resident.status == null ? "" : resident.status);
                member.put("worker_id", resident.id);
                member.put("worker_uuid", physicalEntityUuid(resident.person));
                net.minecraft.world.phys.Vec3 workerPosition = workerPosition(colonyLevel, c, resident);
                member.put("x", workerPosition.x);
                member.put("y", workerPosition.y);
                member.put("z", workerPosition.z);
                member.put("profession", resident.workRole());
                member.put("assigned", true);
                if (colonyLevel != null && entityForWorker(colonyLevel, c, resident) instanceof WFWorker body) {
                    member.put("work_rate", body.constructionWorkRate());
                    member.put("alive", body.isAlive());
                } else {
                    member.put("work_rate", 0.0D);
                    member.put("alive", false);
                }
                if (plan != null && plan.valid() && site.placed < plan.blocks().size()) {
                    Blueprints.Entry next = plan.blocks().get(site.placed);
                    member.put("target_x", site.x + next.x());
                    member.put("target_y", site.y + next.y());
                    member.put("target_z", site.z + next.z());
                }
                crew.add(member);
            }
            row.put("crew", crew);
            constructionSites.add(row);
        }
        m.put("construction_sites", constructionSites);
        java.util.List<dev.worldforge.settle.CityRow> rows = new java.util.ArrayList<>();
        for (Colony x : SettleMod.COLONIES.values()) rows.add(dev.worldforge.settle.CityRow.of(x.s));
        m.put("cities", dev.worldforge.settle.CityRow.toJson(rows));
        m.put("routes", SettleMod.NETWORK.toJson());
        m.put("map", c.map.toJson());
        java.util.List<dev.worldforge.settle.ResidentRow> residents = new java.util.ArrayList<>();
        if (net.minecraftforge.fml.ModList.get().isLoaded("wf_people")) {
            int year = dev.worldforge.people.mc.PeopleMod.YEAR;
            for (String id : c.residentCharacterIds) {
                try (var lease = dev.worldforge.people.mc.PeopleMod.findNpcLease(id)) {
                    if (lease == null) continue;
                    dev.worldforge.people.Character person = lease.get();
                    if (person == null || !person.alive) continue;
                    boolean working = c.s.workers.stream().anyMatch(worker -> id.equals(worker.person));
                    residents.add(dev.worldforge.settle.ResidentRow.of(person, year, working));
                }
            }
            residents.sort(java.util.Comparator.comparingInt((dev.worldforge.settle.ResidentRow row) -> row.age)
                    .thenComparing(row -> row.name, String.CASE_INSENSITIVE_ORDER));
        }
        m.put("residents", dev.worldforge.settle.ResidentRow.toJson(residents));
        WFNet.sendView(sp, view, Json.write(m));
    }
}
