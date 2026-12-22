package dev.worldforge.troops.mc;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.api.ActionResult;
import dev.worldforge.mod.WFNet;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Worker;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Settlement;
import dev.worldforge.settle.mc.Colony;
import dev.worldforge.settle.mc.Blueprints;
import dev.worldforge.settle.mc.SettleMod;
import dev.worldforge.settle.mc.BuildingSite;
import dev.worldforge.settle.mc.WFWorker;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.BlockPos;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/** Стройка из командного режима: меню зданий для камеры сверху и закладка здания в точке, куда указал игрок. Загружается только если есть wf_settle. */
final class BuildControl {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    static final String VIEW = "wf_troops:builds";

    private BuildControl() {}

    private static boolean mayBuild(ServerPlayer player, Colony colony) {
        return WorkerControl.mayControl(player, colony) || player.isCreative()
                || dev.worldforge.mod.WFPerm.trusted(player);
    }


    /** Список зданий ближайшего поселения, склад и занятые места: клиент рисует меню и призрак с проверкой. */
    static void sendList(ServerPlayer p, double x, double z, String previewId, int rotation, String requestId, int previewOffset) {
        Colony c = SettleMod.nearest(p.serverLevel(), x, z);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("requestId", requestId);
        List<Object> units=new ArrayList<>();
        for(var unitEntry:TroopsMod.DEFS.units.entrySet()){
            var unit=unitEntry.getValue();
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("id",unit.id());
            row.put("name",unit.name());
            row.put("role",unit.role());
            row.put("cost",unit.cost());
            row.put("upkeep",unit.upkeep());
            row.put("building",TroopsMod.DEFS.recruitmentBuilding(unit));
            row.put("supply",new LinkedHashMap<>(TroopsMod.DEFS.recruitmentCost(unit)));
            row.put("description",unit.desc());
            units.add(row);
        }
        m.put("units",units);
        if (c == null || SettleMod.DEFS == null) {
            m.put("error", "Рядом нет поселения. В творческом режиме найм доступен без поселения; для обычного найма основайте поселение.");
            WFNet.sendView(p, VIEW, Json.write(m));
            return;
        }
        if (!mayBuild(p, c)) {
            m.put("error", "Это поселение вам не принадлежит");
            WFNet.sendView(p, VIEW, Json.write(m));
            return;
        }
        m.put("canInstant", p.isCreative() || dev.worldforge.mod.WFPerm.trusted(p));
        m.put("colony", c.s.name);
        m.put("cx", c.cx);
        m.put("cz", c.cz);
        m.put("builderCount", c.s.workers.stream().filter(w -> w.canPerform("builder")).count());
        m.put("builderSpecialists", c.s.workers.stream()
                .filter(w -> "builder".equals(w.permanentProfession())).count());
        List<Object> defs = new ArrayList<>();
        for (Defs.Building d : SettleMod.DEFS.buildings.values()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", d.id);
            e.put("name", d.name);
            e.put("category", d.category);
            e.put("size", List.of(d.sizeX, d.sizeZ));
            e.put("cost", new LinkedHashMap<>(d.cost));
            defs.add(e);
        }
        m.put("defs", defs);
        Map<String, Object> stock = new LinkedHashMap<>();
        for (var e : c.s.stock.entrySet()) stock.put(e.getKey(), (int) Math.floor(e.getValue()));
        m.put("stock", stock);
        List<Object> taken = new ArrayList<>();
        for (Building b : c.s.buildings) taken.add(Map.of("x", c.worldX(b), "z", c.worldZ(b), "sx", b.def.sizeX, "sz", b.def.sizeZ));
        m.put("taken", taken);
        if (previewId != null && !previewId.isBlank()) {
            Defs.Building previewDef = SettleMod.DEFS.buildings.get(previewId);
            if (previewDef != null) {
                Blueprints.Plan preview = Blueprints.rotate(Blueprints.get(p.serverLevel(), previewDef), rotation);
                List<Object> previewRows = new ArrayList<>();
                if (preview != null && preview.valid()) {
                    // Send a complete voxel volume, not only solid palette entries: air cells
                    // are explicit so rooms, arches, windows and intentional voids remain visible.
                    long volume = (long) preview.sx() * preview.sy() * preview.sz();
                    int total = (int) Math.min(Integer.MAX_VALUE, Math.max(0L, volume));
                    int offset = Math.max(0, Math.min(previewOffset, total));
                    int end = (int) Math.min((long) total, (long) offset + 8192L);
                    Map<Long, BlockState> states = new HashMap<>();
                    for (Blueprints.Entry entry : preview.blocks())
                        states.put((((long) entry.y() * preview.sz()) + entry.z()) * preview.sx() + entry.x(), entry.state());
                    m.put("previewOffset", offset);
                    m.put("previewTotal", total);
                    m.put("previewHasMore", end < total);
                    for (int index = offset; index < end; index++) {
                        int xCell = index % preview.sx();
                        int zCell = (index / preview.sx()) % preview.sz();
                        int yCell = index / (preview.sx() * preview.sz());
                        BlockState state = states.getOrDefault((long) index, net.minecraft.world.level.block.Blocks.AIR.defaultBlockState());
                        boolean empty = state.isAir();
                        Map<String,Object> ghost = new LinkedHashMap<>();
                        ghost.put("x", xCell); ghost.put("y", yCell); ghost.put("z", zCell);
                        ghost.put("block", ForgeRegistries.BLOCKS.getKey(state.getBlock()).toString());
                        ghost.put("empty", empty);
                        Map<String, String> properties = new LinkedHashMap<>();
                        if (!empty) for (var propertyEntry : state.getValues().entrySet()) {
                            net.minecraft.world.level.block.state.properties.Property property =
                                    (net.minecraft.world.level.block.state.properties.Property) propertyEntry.getKey();
                            Comparable value = (Comparable) propertyEntry.getValue();
                            properties.put(property.getName(), property.getName(value));
                        }
                        ghost.put("properties", properties);
                        previewRows.add(ghost);
                    }
                    m.put("previewTruncated", false);
                } else if (preview != null) m.put("previewError", preview.error());
                m.put("preview", previewRows);
                m.put("previewSize", preview == null ? List.of(1,1,1) : List.of(preview.sx(),preview.sy(),preview.sz()));
            }
        }
        List<Object> construction = new ArrayList<>();
        List<Object> constructionProgress = new ArrayList<>();
        for (Building building : c.s.buildings) {
            Colony.Site site = c.sites.get(building.uid);
            if (site == null || (building.state != Building.State.BUILDING && !site.physicalPending)) continue;
            Blueprints.Plan plan = BuildingSite.orientedPlan(p.serverLevel(), building, site);
            if (!plan.valid() || plan.blocks().isEmpty()) {
                m.put("constructionError", plan.error() == null || plan.error().isBlank()
                        ? "Чертёж не содержит доступных блоков" : plan.error());
                continue;
            }
            Map<String,Object> progressRow=new LinkedHashMap<>();
            progressRow.put("name",building.def.name);
            progressRow.put("placed",site.placed);
            progressRow.put("total",plan.blocks().size());
            progressRow.put("percent",plan.blocks().isEmpty()?100:(int)(100L*site.placed/plan.blocks().size()));
            progressRow.put("wait",site.materialWait);
            progressRow.put("builders",c.s.workers.stream().filter(w->w.building==building.uid&&w.workRole().equals("builder")).count());
            constructionProgress.add(progressRow);
            for (int i = Math.max(0, site.placed); i < plan.blocks().size(); i++) {
                Blueprints.Entry entry = plan.blocks().get(i);
                BlockPos pos = new BlockPos(site.x + entry.x(), site.y + entry.y(), site.z + entry.z());
                if (isChunkLoaded(p.serverLevel(), pos) && p.serverLevel().getBlockState(pos).equals(entry.state())) continue;
                Map<String, Object> ghost = new LinkedHashMap<>();
                ghost.put("x", pos.getX()); ghost.put("y", pos.getY()); ghost.put("z", pos.getZ());
                ghost.put("block", ForgeRegistries.BLOCKS.getKey(entry.state().getBlock()).toString());
                construction.add(ghost);
            }
        }
        m.put("construction", construction);
        m.put("constructionProgress",constructionProgress);
        WFNet.sendView(p, VIEW, Json.write(m));
    }

    /** Закладывает здание с центром в (wx, wz) и отправляет выбранных рабочих его строить. Возвращает сообщение игроку. */
    static ActionResult place(ServerPlayer p, String defId, int wx, int wz,
                              List<String> workerIds, int rotation, int yOffset, boolean instant) {
        Colony c = SettleMod.nearest(p.serverLevel(), wx, wz);
        if (c == null) return ActionResult.fail("Рядом нет поселения");
        if (!mayBuild(p, c)) return ActionResult.fail("Это поселение вам не принадлежит");
        if (instant && !(p.isCreative() || dev.worldforge.mod.WFPerm.trusted(p)))
            return ActionResult.fail("Мгновенное строительство доступно только администратору или в творческом режиме");
        Defs.Building definition = SettleMod.DEFS.buildings.get(defId);
        if (definition == null) return ActionResult.fail("Неизвестное здание: " + defId);
        try {
            if (!c.map.cells().isEmpty())
                c.map.validatePlacement(definition.category, wx - c.cx, wz - c.cz,
                        (rotation & 1) == 0 ? definition.sizeX : definition.sizeZ,
                        (rotation & 1) == 0 ? definition.sizeZ : definition.sizeX);
        } catch (Settlement.OrderException ex) {
            return ActionResult.fail(ex.getMessage());
        }
        Building b;
        try {
            b = c.s.place(defId, wx - c.cx, wz - c.cz);
        } catch (Settlement.OrderException ex) {
            return ActionResult.fail(ex.getMessage());
        }
        int ground = p.serverLevel().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);
        int baseY = Math.max(p.serverLevel().getMinBuildHeight() + 1, ground - 1 + Math.max(-64, Math.min(64, yOffset)));
        if (!dev.worldforge.settle.mc.BuildingSite.initializeSite(p.serverLevel(), c, b, wx, baseY, wz, rotation)) {
            c.s.cancel(b.uid);
            return ActionResult.fail("Площадка недоступна: чанк не загружен, схема повреждена или блоки пересекают препятствие");
        }
        if (instant) {
            if (!BuildingSite.instantComplete(p.serverLevel(), c, b, wx, baseY, wz, rotation)) {
                c.s.cancel(b.uid);
                return ActionResult.fail("Мгновенная стройка отменена: обнаружено препятствие или не удалось разместить блоки");
            }
            return ActionResult.ok("Администратор мгновенно завершил " + b.def.name + " #" + b.uid
                    + ". Здание готово для проверки производства и создания NPC.");
        }
        int builders = 0;
        Set<Integer> assigned = new LinkedHashSet<>();
        for (String id : workerIds) {
            try {
                Entity e = p.serverLevel().getEntity(UUID.fromString(id));
                if (!(e instanceof WFWorker body) || body.worker() == null
                        || !body.colonyId.equals(c.s.id) || !WorkerControl.mayControl(p, body.colony())) continue;
                // A worker moved from a manual resource zone must not keep the old
                // WorkOrder: WorkGoal gives that order precedence over the building.
                c.workOrders.remove(body.workerId);
                if (assigned.add(body.workerId)) builders++;
            } catch (RuntimeException ignored) {}
        }
        if(!assigned.isEmpty()) {
            try { c.s.assignBuilderCrew(b.uid,assigned); }
            catch(RuntimeException ex){return ActionResult.fail("Чертёж заложен, но выбранная бригада не назначена: "+ex.getMessage());}
        }
        // A blueprint must not remain permanently PLANNED just because the player
        // placed it without preselecting workers. Recruit a small crew from idle
        // generalists/specialists, without interrupting existing jobs or life actions.
        int crewTarget=Math.max(1,Math.min(32,b.def.builders));
        if(builders<crewTarget){
            for(Worker idle:c.s.idleWorkers()){
                if(builders>=crewTarget)break;
                if(assigned.contains(idle.id)||c.workOrders.containsKey(idle.id)
                        ||!idle.canPerform("builder")||idle.manualOrder
                        ||idle.manualFollow||idle.manualHauler||!idle.lifeAction.isBlank())continue;
                try{
                    c.s.assign(idle.id,b.uid);
                    if(assigned.add(idle.id))builders++;
                }catch(RuntimeException ignored){}
            }
        }
        String crew=builders>0?", строителей назначено: "+builders
                :" · свободных строителей пока нет; чертёж ожидает назначения рабочих";
        return ActionResult.ok("Заложено: " + b.def.name + crew);
    }
}
