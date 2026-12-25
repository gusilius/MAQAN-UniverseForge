package dev.worldforge.settle.mc;

import dev.worldforge.settle.Building;
import dev.worldforge.settle.Worker;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.SchemCost;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterInventory;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.mc.PeopleMod;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import dev.worldforge.mod.api.SimulationLod;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.event.level.BlockEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Постройка здания блоками: число поставленных блоков чертежа следует за Building.progress (снизу вверх).
 * Пока рядом (96 блоков) нет игрока, стройка в мире стоит; готовое здание достраивается целиком, как только
 * чанки загружены, а недостроенное догоняется, когда игрок подходит. Снесённое здание убирается (кроме пола).
 */
public final class BuildingSite {
    private BuildingSite() {}

    public static final double NEAR = 96;
    private static final int PER_CALL = 24; // Bound per-tick block writes to avoid construction spikes on large schematics.

    public static boolean playerNear(ServerLevel lv, double x, double z, double r) {
        for (ServerPlayer p : lv.players()) {
            double dx = p.getX() - x, dz = p.getZ() - z;
            if (dx * dx + dz * dz <= r * r) return true;
        }
        return false;
    }

    public static void tick(ServerLevel lv, Colony c) {
        cleanupTemporaryScaffolds(lv, c);
        cleanupOrphanedConstructionClearance(c);
        Iterator<Map.Entry<Integer, Colony.Site>> it = c.sites.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<Integer, Colony.Site> e = it.next();
            if (c.s.building(e.getKey()) == null) {
                // A removed building must not strand its temporary construction crew.
                // Restore only workers that are still assigned to this site; a later
                // legitimate reassignment always wins over an old borrowed-worker record.
                releaseBuilderCrew(c, e.getKey(), e.getValue());
                releaseExternalConstructionCrew(lv, c, e.getKey(), e.getValue());
                demolish(lv, e.getValue());
                it.remove();
            }
        }
        for (Building b : new ArrayList<>(c.s.buildings)) {
            if (b.externallyMaterialized || b.state == Building.State.PLANNED) continue;
            boolean done = b.state == Building.State.DONE;
            int wx = c.worldX(b), wz = c.worldZ(b);
            if (!SimulationLod.shouldMaterializeSettlement(lv.dimension().location().toString(), wx, wz)) continue;
            Colony.Site site = c.sites.get(b.uid);
            Blueprints.Plan plan = Blueprints.get(lv, b.def);
            if (site != null) plan = Blueprints.rotate(plan, site.rotation);
            if (plan == null || !plan.valid()) {
                b.status = plan == null ? "ошибка: чертёж не загружен" : "ошибка схемы: " + plan.error();
                continue;
            }
            if (site == null) {
                if (!isChunkLoaded(lv, new BlockPos(wx, 64, wz))) continue;
                site = new Colony.Site();
                site.def = b.def.id;
                site.sx = plan.sx(); site.sy = plan.sy(); site.sz = plan.sz();
                site.x = wx - site.sx / 2; site.z = wz - site.sz / 2;
                int ground = lv.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);       // первый свободный блок над землёй
                site.y = Math.max(lv.getMinBuildHeight() + 1, ground - 1);                           // пол чертежа заменяет верхний слой земли
                c.sites.put(b.uid, site);
            }
            int total = plan.blocks().size();
            if (!site.worldReconciled) {
                reconcilePhysicalProgress(lv, c, b, site, plan);
                // Never let the builder advance from a stale cursor while any footprint
                // chunk is unavailable or the physical prefix is still inconsistent.
                if (!site.worldReconciled) {
                    b.status = "ожидает сверку физического мира";
                    continue;
                }
            }
            reconcileClearedConstructionObstructions(lv, c, b);
            if (done && !site.physicalPending && site.placed < total) {
                site.physicalPending = true;
                site.wasPaused = b.paused;
                b.paused = true;
                b.status = "строится: укладка блоков";
            }
            if (site.physicalPending) ensureBuilder(c, b);
            // Materials are debited by the per-block transaction immediately before placement.
            // Avoid transferring warehouse stock into worker inventory across two durable stores.
            double builderCapacity = builderWorkCapacity(lv, c, b);
            int target = done ? total : (int) Math.floor(total * Math.max(0, Math.min(1, b.progress / b.def.work)));
            int cap = builderCapacity > 0.0D
                    ? Math.min(PER_CALL, Math.max(1, (int) Math.ceil(builderCapacity * 4.0D)))
                    : site.assisted.size();
            while (site.placed < target && cap-- > 0) {
                if (builderCapacity <= 0.0D && !site.assisted.contains(site.placed)) break;
                Blueprints.Entry en = plan.blocks().get(site.placed);
                BlockPos pos = new BlockPos(site.x + en.x(), site.y + en.y(), site.z + en.z());
                if (!isChunkLoaded(lv, pos)) break;                                                       // чанк выгружен - ждём
                if (builderCapacity <= 0.0D && !site.assisted.contains(site.placed)) {
                    // A site with only external specialists must still be able to start
                    // its clearance phase; otherwise no builder reaches place() and the
                    // first obstruction can never dispatch a lumberjack/miner/mason.
                    BlockState obstruction = lv.getBlockState(pos);
                    if (!obstruction.equals(en.state()) && !obstruction.isAir() && !obstruction.canBeReplaced()) {
                        b.status = requestClearance(lv, c, b, pos, obstruction);
                    }
                    break;
                }
                if (builderCapacity > 0.0D && buildersNearBlock(lv, c, b, pos) == 0
                        && !site.assisted.contains(site.placed)) break;                               // не строить через всю площадку из одной точки
                if (site.assisted.remove(site.placed)) {
                    if (lv.getBlockState(pos).equals(en.state())) { site.placed++; continue; }
                }
                BlockState previous = lv.getBlockState(pos);
                boolean schematicPaymentRequired = b.def.blueprint != null
                        && b.def.blueprint.startsWith("schem:") && !c.s.creativeConstructionBypass();
                // A matching physical block is authoritative (including player-assisted work):
                // never charge again merely because the saved cursor lagged behind the world.
                if (!previous.equals(en.state())) {
                    if (schematicPaymentRequired) {
                        if (site.materialTxnIndex != site.placed) {
                            if (site.materialTxnIndex >= 0) {
                                b.status = "ожидает сверку незавершённой оплаты блока #" + site.materialTxnIndex;
                                break;
                            }
                            site.materialTxnIndex = site.placed;
                            site.materialTxnStage = "INTENT";
                            if (!SettleMod.saveDurably(lv.getServer())) {
                                site.materialTxnIndex = -1;
                                site.materialTxnStage = "";
                                b.status = "ожидает надёжного сохранения операции оплаты";
                                break;
                            }
                        }
                        if (MaterialTxnState.mayRecoverPayment(site.materialTxnStage,
                                site.materialTxnIndex, site.placed)) {
                            MaterialPayment payment = consumeSchematicMaterial(lv, c, b, site, en.state(), materialTransactionKey(c, b, site, site.placed, en.state()));
                            if (payment == null) {
                                // No payment was confirmed. Clear the intent durably before
                                // allowing another attempt; on save failure keep it fail-closed.
                                site.materialTxnIndex = -1;
                                site.materialTxnStage = "";
                                if (!SettleMod.saveDurably(lv.getServer())) {
                                    site.materialTxnIndex = site.placed;
                                    site.materialTxnStage = "INTENT";
                                }
                                site.materialWait = materialName(en.state())
                                        + " · доставьте блок строителю или пополните склад";
                                b.status = "ожидает материал: " + site.materialWait;
                                break;
                            }
                            site.materialTxnStage = "PAID";
                            if (!SettleMod.saveDurably(lv.getServer())) {
                                b.status = "материал списан; ожидает фиксации оплаты перед укладкой";
                                break;
                            }
                        } else if (!MaterialTxnState.mayPlacePaidBlock(site.materialTxnStage,
                                site.materialTxnIndex, site.placed)) {
                            b.status = "ошибка журнала оплаты: требуется проверка операции";
                            break;
                        }
                    }
                    if (!place(lv, pos, en.state())) {
                        String clearance = requestClearance(lv, c, b, pos, previous);
                        int assigned = 0;
                        // Keep the placement cursor on the first blocked block, but dispatch other
                        // independent obstructions now so several specialists can clear in parallel.
                        int scanEnd = Math.min(total, site.placed + 1 + PER_CALL * 4);
                        for (int scan = site.placed + 1; scan < scanEnd; scan++) {
                            Blueprints.Entry pending = plan.blocks().get(scan);
                            BlockPos blockedPos = new BlockPos(site.x + pending.x(), site.y + pending.y(), site.z + pending.z());
                            if (!isChunkLoaded(lv, blockedPos)) continue;
                            BlockState existing = lv.getBlockState(blockedPos);
                            if (existing.equals(pending.state()) || existing.isAir() || existing.canBeReplaced()) continue;
                            String dispatched = requestClearance(lv, c, b, blockedPos, existing);
                            if (dispatched.startsWith("расчистка назначена:")) assigned++;
                        }
                        b.status = assigned > 0
                                ? clearance + " · параллельно назначено препятствий: " + assigned
                                : clearance;
                        break;
                    }
                }
                releaseConstructionClearance(c, b.uid, pos);
                site.materialWait = "";
                int previousPlaced = site.placed;
                int previousDurablePlaced = site.durablePlaced;
                int previousTxnIndex = site.materialTxnIndex;
                String previousTxnStage = site.materialTxnStage;
                boolean previousTxnDebited = site.materialTxnDebited;
                String previousTxnResource = site.materialTxnResource;
                double previousTxnAmount = site.materialTxnAmount;
                String previousTxnWorker = site.materialTxnWorker;
                site.placed++;
                if (site.materialTxnIndex == previousPlaced) {
                    // The payer pin belongs to this block transaction only. Its durable
                    // Character receipt remains permanent, so release the pin on commit.
                    clearMaterialTxn(site);
                }
                // Commit the physical placement cursor and clear its payment journal in one
                // snapshot. On failure restore the in-memory PAID state: the physical block
                // remains, so retry observes an exact match and advances without charging.
                site.durablePlaced = site.placed;
                if (!SettleMod.saveDurably(lv.getServer())) {
                    site.placed = previousPlaced;
                    site.durablePlaced = previousDurablePlaced;
                    site.materialTxnIndex = previousTxnIndex >= 0 ? previousTxnIndex : previousPlaced;
                    site.materialTxnStage = previousTxnStage.isBlank() ? "PAID" : previousTxnStage;
                    site.materialTxnDebited = previousTxnDebited;
                    site.materialTxnResource = previousTxnResource;
                    site.materialTxnAmount = previousTxnAmount;
                    site.materialTxnWorker = previousTxnWorker;
                    site.worldReconciled = false;
                    b.status = "блок установлен; ожидает сохранения подтверждения";
                    break;
                }
                WFWorker contributor = nearestBuilder(lv, c, b, pos);
                if (contributor != null) contributor.recordConstructionBlocks(1);
            }
            // Checkpoint bounded batches of confirmed world placements. This avoids losing
            // several minutes of physical work while avoiding a disk write for every block.
            if (site.placed - site.durablePlaced >= 8
                    || (site.physicalPending && site.placed >= total)) {
                int previousCheckpoint = site.durablePlaced;
                site.durablePlaced = site.placed;
                if (!SettleMod.saveDurably(lv.getServer())) site.durablePlaced = previousCheckpoint;
            }
            if (site.physicalPending && site.placed >= total) {
                b.paused = site.wasPaused;
                b.status = b.paused ? "пауза" : (b.def.produces() ? "работает" : "готово");
                site.physicalPending = false;
                releaseBuilderCrew(c, b);
                releaseExternalConstructionCrew(lv, c, b.uid, site);
            }
        }
    }


    public static Blueprints.Plan orientedPlan(ServerLevel level, Building building, Colony.Site site) {
        Blueprints.Plan plan = Blueprints.get(level, building.def);
        return site == null ? plan : Blueprints.rotate(plan, site.rotation);
    }

    /** Validate and persist the exact physical anchor before the construction tick starts. */
    public static boolean initializeSite(ServerLevel level, Colony colony, Building building,
                                         int worldX, int baseY, int worldZ, int rotation) {
        if (colony.sites.containsKey(building.uid)) return false;
        Blueprints.Plan plan = Blueprints.rotate(Blueprints.get(level, building.def), rotation);
        if (plan == null || !plan.valid() || plan.blocks().isEmpty()) return false;
        Colony.Site site = new Colony.Site();
        site.def = building.def.id;
        site.sx = plan.sx(); site.sy = plan.sy(); site.sz = plan.sz();
        site.x = Blueprints.anchorMin(worldX, plan.sx()); site.y = baseY; site.z = Blueprints.anchorMin(worldZ, plan.sz());
        site.rotation = Math.floorMod(rotation, 4);
        // Do not allow a new footprint to overlap an already persisted physical site.
        for (Colony.Site other : colony.sites.values()) {
            boolean overlap = site.x < other.x + other.sx && site.x + site.sx > other.x
                    && site.y < other.y + other.sy && site.y + site.sy > other.y
                    && site.z < other.z + other.sz && site.z + site.sz > other.z;
            if (overlap) return false;
        }
        for (Blueprints.Entry entry : plan.blocks()) {
            BlockPos pos = new BlockPos(site.x + entry.x(), site.y + entry.y(), site.z + entry.z());
            if (!isChunkLoaded(level, pos)) return false;
            BlockState current = level.getBlockState(pos);
            boolean replaceable = current.isAir() || current.canBeReplaced() || current.is(BlockTags.LEAVES)
                    || current.is(BlockTags.DIRT) || current.is(BlockTags.SAND)
                    || current.is(BlockTags.BASE_STONE_OVERWORLD) || current.is(Blocks.GRAVEL)
                    || current.is(Blocks.SNOW) || current.equals(entry.state());
            // Breakable natural obstructions are delegated to the existing clearance workers.
            // Block entities and protected/unbreakable blocks still reject the placement.
            if (!replaceable && (level.getBlockEntity(pos) != null
                    || current.getDestroySpeed(level, pos) < 0.0F)) return false;
            // Revalidate entity occupancy on the authoritative server at confirmation
            // time. The client preview is advisory and an entity may have entered the
            // footprint between rendering the green ghost and sending the build order.
            if (!entry.state().getCollisionShape(level, pos).isEmpty()) {
                net.minecraft.world.phys.AABB cell = new net.minecraft.world.phys.AABB(pos);
                if (!level.getEntities((net.minecraft.world.entity.Entity) null, cell,
                        entity -> entity.isAlive() && !entity.isSpectator()).isEmpty()) return false;
            }
        }
        colony.sites.put(building.uid, site);
        return true;
    }

    /** Administrator-only instant materialization for validating a completed production building. */
    public static boolean instantComplete(ServerLevel level, Colony colony, Building building,
                                          int worldX, int baseY, int worldZ, int rotation) {
        if (!initializeSite(level, colony, building, worldX, baseY, worldZ, rotation)) return false;
        Colony.Site site = colony.sites.get(building.uid);
        Blueprints.Plan plan = orientedPlan(level, building, site);
        Map<BlockPos, BlockState> before = new LinkedHashMap<>();
        for (Blueprints.Entry entry : plan.blocks()) {
            BlockPos pos = new BlockPos(site.x + entry.x(), site.y + entry.y(), site.z + entry.z());
            before.putIfAbsent(pos, level.getBlockState(pos));
            if (!place(level, pos, entry.state())) {
                for (Map.Entry<BlockPos, BlockState> old : before.entrySet())
                    level.setBlock(old.getKey(), old.getValue(), 3);
                colony.sites.remove(building.uid);
                return false;
            }
        }
        site.placed = plan.blocks().size();
        site.physicalPending = false;
        building.state = Building.State.DONE;
        building.progress = building.def.work;
        building.status = "готово (административное мгновенное строительство)";
        return true;
    }

    /**
     * Route a blocking physical-world cell to an idle resident with the matching trade.
     * The existing WFWorker executor performs pathing, tool checks, timed breaking and drops.
     * Unknown/protected blocks are deliberately left for player review.
     */
    private static String requestExternalClearance(ServerLevel level, Colony colony, Building building,
                                                       BlockPos pos, String mode) {
        if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_troops")) return "none";
        try {
            Class<?> api = Class.forName("dev.worldforge.troops.mc.ExternalMobController");
            Object result = api.getMethod("assignConstructionClearance", ServerLevel.class, String.class,
                    String.class, int.class, BlockPos.class, String.class)
                    .invoke(null, level, colony.owner, colony.s.id, building.uid, pos, mode);
            return result instanceof String text ? text : "none";
        } catch (ReflectiveOperationException | RuntimeException unavailable) { return "none"; }
    }

    private static String requestClearance(ServerLevel level, Colony colony, Building building,
                                           BlockPos pos, BlockState obstruction) {
        if (level.getBlockEntity(pos) != null || obstruction.getDestroySpeed(level, pos) < 0.0F)
            return "требуется решение игрока: защищённый или неразрушаемый блок";
        Colony.Site site = colony.sites.get(building.uid);
        if (site == null) return "ожидает восстановления строительной площадки";
        String mode;
        String[] roles;
        String label;
        if (obstruction.is(BlockTags.LOGS)) {
            mode = "wood";
            // Prefer a lumberjack, but allow a general worker/builder to clear
            // trees when no specialist is available. WFWorker retains tool/path checks.
            roles = new String[]{"lumberjack", "builder"};
            label = "лесоруб или универсальный рабочий";
        } else if (obstruction.is(BlockTags.LEAVES) || obstruction.is(BlockTags.FLOWERS)
                || obstruction.is(BlockTags.SAPLINGS) || obstruction.is(BlockTags.CROPS)
                || obstruction.is(Blocks.GRASS) || obstruction.is(Blocks.TALL_GRASS)
                || obstruction.is(Blocks.FERN) || obstruction.is(Blocks.LARGE_FERN)
                || obstruction.is(Blocks.DEAD_BUSH) || obstruction.is(Blocks.VINE)
                || obstruction.is(BlockTags.DIRT) || obstruction.is(BlockTags.SAND)
                || obstruction.is(Blocks.GRAVEL) || obstruction.is(Blocks.SNOW)
                || obstruction.is(Blocks.CLAY) || obstruction.is(Blocks.MUD)) {
            mode = "clear";
            roles = new String[]{"builder"};
            label = "универсальный рабочий";
        } else if (obstruction.is(BlockTags.COAL_ORES) || obstruction.is(BlockTags.IRON_ORES)
                || obstruction.is(BlockTags.COPPER_ORES) || obstruction.is(BlockTags.GOLD_ORES)
                || obstruction.is(BlockTags.REDSTONE_ORES) || obstruction.is(BlockTags.LAPIS_ORES)
                || obstruction.is(BlockTags.DIAMOND_ORES) || obstruction.is(BlockTags.EMERALD_ORES)) {
            mode = "ore";
            roles = new String[]{"miner"};
            label = "шахтёр";
        } else if (obstruction.is(Blocks.STONE) || obstruction.is(Blocks.DEEPSLATE)
                || obstruction.is(Blocks.COBBLESTONE) || obstruction.is(Blocks.COBBLED_DEEPSLATE)
                || obstruction.is(Blocks.ANDESITE) || obstruction.is(Blocks.DIORITE)
                || obstruction.is(Blocks.GRANITE) || obstruction.is(Blocks.TUFF)) {
            mode = "stone";
            roles = new String[]{"stonemason", "miner", "builder"};
            label = "каменщик, шахтёр или универсальный рабочий";
        } else {
            return "препятствие требует решения игрока: " + ForgeRegistries.BLOCKS.getKey(obstruction.getBlock());
        }

        String external = requestExternalClearance(level, colony, building, pos, mode);
        if (external.equals("assigned")) return "расчистка назначена: " + mode + " · внешний моб";
        if (external.equals("already")) return "расчистка назначена: " + mode + " · внешний моб";

        for (Map.Entry<Integer, Colony.WorkOrder> active : colony.workOrders.entrySet()) {
            Colony.WorkOrder order = active.getValue();
            if (!order.constructionAssist || order.constructionSiteUid != building.uid
                    || order.points.size() != 1) continue;
            Colony.WorkPoint point = order.points.get(0);
            if (point.x() == pos.getX() && point.y() == pos.getY() && point.z() == pos.getZ())
                return "расчистка назначена: " + mode + " · рабочий #" + active.getKey();
        }

        int selectedRole = -1;
        Worker selected = null;
        double best = Double.MAX_VALUE;
        for (Worker resident : colony.s.workers) {
            if (resident.building != 0 || resident.manualOrder || resident.manualFollow || resident.manualHauler
                    || resident.formationHold || !resident.lifeAction.isBlank()
                    || (resident.assignedProfession != null && !resident.assignedProfession.isBlank())
                    || colony.workOrders.containsKey(resident.id)) continue;
            for (int roleIndex = 0; roleIndex < roles.length; roleIndex++) {
                if (!resident.canPerform(roles[roleIndex])) continue;
                double dx = colony.cx + resident.x - (pos.getX() + 0.5D);
                double dz = colony.cz + resident.z - (pos.getZ() + 0.5D);
                double distance = dx * dx + dz * dz;
                // A worker explicitly sent to this ghost receives first refusal for a
                // compatible clearance task; autonomous selection remains nearest-first.
                if (site.preferredWorkers.contains(resident.id)) distance -= 1.0E12D;
                if (distance < best) {
                    best = distance;
                    selected = resident;
                    selectedRole = roleIndex;
                }
                break;
            }
        }
        if (selected == null)
            return "ожидает " + label + ": нет свободного специалиста; назначьте рабочего вручную";

        Colony.WorkOrder order = new Colony.WorkOrder();
        order.mode = mode;
        order.x = pos.getX();
        order.z = pos.getZ();
        order.level = pos.getY();
        order.radius = 0;
        order.halfX = 0;
        order.halfZ = 0;
        order.constructionAssist = true;
        order.constructionSiteUid = building.uid;
        order.points.add(new Colony.WorkPoint(pos.getX(), pos.getY(), pos.getZ()));
        colony.workOrders.put(selected.id, order);
        site.preferredWorkers.remove(selected.id);
        selected.assignedProfession = roles[selectedRole];
        selected.status = "расчищает площадку под постройку #" + building.uid;
        return "ожидает расчистку: " + label + " · " + selected.name;
    }

    /**
     * Reconcile the saved schematic cursor against the actual Minecraft world after load.
     * Only inspect already-loaded chunks; an unavailable chunk postpones reconciliation instead
     * of forcing chunk generation or guessing that its blocks are present.
     */
    private static void clearMaterialTxn(Colony.Site site) {
        site.materialTxnIndex = -1;
        site.materialTxnStage = "";
        site.materialTxnDebited = false;
        site.materialTxnResource = "";
        site.materialTxnAmount = 0.0D;
        site.materialTxnWorker = "";
    }

    private static void reconcilePhysicalProgress(ServerLevel level, Colony colony, Building building,
                                                   Colony.Site site, Blueprints.Plan plan) {
        int savedPlaced = Math.max(0, Math.min(plan.blocks().size(), site.placed));
        int scanLimit = Math.min(plan.blocks().size(), Math.max(savedPlaced, site.durablePlaced) + 8);
        int confirmed = 0;
        for (int index = 0; index < scanLimit; index++) {
            Blueprints.Entry entry = plan.blocks().get(index);
            BlockPos pos = new BlockPos(site.x + entry.x(), site.y + entry.y(), site.z + entry.z());
            boolean chunkLoaded = isChunkLoaded(level, pos);
            if (!chunkLoaded) return; // Keep reconciliation pending until this chunk is loaded.
            if (!MaterialTxnState.isPhysicalBlockConfirmed(true,
                    level.getBlockState(pos).equals(entry.state()))) break;
            confirmed++;
        }
        // A missing block inside the saved prefix means the world is authoritative: rewind to
        // the first mismatch. Matching blocks after the last durable checkpoint recover work
        // that reached the world immediately before an interrupted save.
        int previousPlaced = site.placed;
        int previousDurable = site.durablePlaced;
        int previousTxnIndex = site.materialTxnIndex;
        String previousTxnStage = site.materialTxnStage;
        boolean previousTxnDebited = site.materialTxnDebited;
        String previousTxnResource = site.materialTxnResource;
        double previousTxnAmount = site.materialTxnAmount;
        String previousTxnWorker = site.materialTxnWorker;
        site.placed = confirmed;
        site.durablePlaced = confirmed;
        // A paid block that is physically present is already committed. Clear its journal;
        // if the block is absent, preserve PAID so retrying placement cannot debit twice.
        MaterialTxnState.ReconcileAction txnAction =
                MaterialTxnState.reconcile(site.materialTxnIndex, confirmed);
        boolean journalChanged = false;
        if (txnAction == MaterialTxnState.ReconcileAction.COMMIT_COMPLETED) {
            // The physical block is present: commit the cursor and clear the completed
            // transaction. The permanent receipt remains as the no-double-charge proof.
            clearMaterialTxn(site);
            journalChanged = true;
        } else if (txnAction == MaterialTxnState.ReconcileAction.WAIT_FOR_PREFIX) {
            // Preserve both the saved cursor and the unresolved journal until the missing
            // prefix is available; do not expose a partially rewound in-memory site.
            site.placed = previousPlaced;
            site.durablePlaced = previousDurable;
            site.worldReconciled = false;
            return;
        }
        site.worldReconciled = true;
        if (confirmed != previousPlaced || confirmed != previousDurable || journalChanged) {
            if (!SettleMod.saveDurably(level.getServer())) {
                site.placed = previousPlaced;
                site.durablePlaced = previousDurable;
                site.materialTxnIndex = previousTxnIndex;
                site.materialTxnStage = previousTxnStage;
                site.materialTxnDebited = previousTxnDebited;
                site.materialTxnResource = previousTxnResource;
                site.materialTxnAmount = previousTxnAmount;
                site.materialTxnWorker = previousTxnWorker;
                site.worldReconciled = false;
            }
        }
    }

    /**
     * A specialist may finish breaking a blocker before the placement cursor reaches it.
     * Release that exact temporary work order as soon as the physical obstruction is gone,
     * rather than keeping the worker reserved until the builder catches up.
     */
    private static void reconcileClearedConstructionObstructions(ServerLevel level, Colony colony,
                                                                   Building building) {
        int ordersBefore = colony.workOrders.size();
        List<BlockPos> cleared = new ArrayList<>();
        for (Map.Entry<Integer, Colony.WorkOrder> entry : colony.workOrders.entrySet()) {
            Colony.WorkOrder order = entry.getValue();
            if (!order.constructionAssist || order.constructionSiteUid != building.uid
                    || order.points.size() != 1) continue;
            Colony.WorkPoint point = order.points.get(0);
            BlockPos pos = new BlockPos(point.x(), point.y(), point.z());
            if (!isChunkLoaded(level, pos)) continue;
            BlockState state = level.getBlockState(pos);
            if (state.isAir() || state.canBeReplaced()) cleared.add(pos);
        }
        for (BlockPos pos : cleared) releaseConstructionClearance(colony, building.uid, pos);
        if (colony.workOrders.size() != ordersBefore) SettleMod.saveDurably(level.getServer());
    }

    /** Cancel only construction-owned clearance orders whose building/site was removed. */
    private static void cleanupOrphanedConstructionClearance(Colony colony) {
        Iterator<Map.Entry<Integer, Colony.WorkOrder>> orders = colony.workOrders.entrySet().iterator();
        while (orders.hasNext()) {
            Map.Entry<Integer, Colony.WorkOrder> entry = orders.next();
            Colony.WorkOrder order = entry.getValue();
            if (!order.constructionAssist) continue;
            Building building = colony.s.building(order.constructionSiteUid);
            if (building != null && colony.sites.containsKey(order.constructionSiteUid)) continue;
            Worker resident = colony.s.worker(entry.getKey());
            orders.remove();
            if (resident != null && resident.building == 0) {
                resident.assignedProfession = "";
                resident.status = "задача расчистки отменена; свободен";
            }
        }
    }

    /** Release only our own exact-cell assist order after the obstruction has disappeared. */
    private static void releaseConstructionClearance(Colony colony, int siteUid, BlockPos cleared) {
        Iterator<Map.Entry<Integer, Colony.WorkOrder>> orders = colony.workOrders.entrySet().iterator();
        while (orders.hasNext()) {
            Map.Entry<Integer, Colony.WorkOrder> entry = orders.next();
            Colony.WorkOrder order = entry.getValue();
            if (!order.constructionAssist || order.constructionSiteUid != siteUid
                    || order.points.size() != 1) continue;
            Colony.WorkPoint point = order.points.get(0);
            if (point.x() != cleared.getX() || point.y() != cleared.getY() || point.z() != cleared.getZ()) continue;
            Worker resident = colony.s.worker(entry.getKey());
            orders.remove();
            if (resident != null && resident.building == 0) {
                resident.assignedProfession = "";
                resident.status = "расчистка завершена; возвращается к обычной работе";
            }
        }
    }

    private record MaterialPayment(WFWorker worker,String itemId,String resource,double amount) {}

    private static String materialName(BlockState state) {
        Item item=state.getBlock().asItem();
        return item==Items.AIR?ForgeRegistries.BLOCKS.getKey(state.getBlock()).toString()
                :ForgeRegistries.ITEMS.getKey(item).toString();
    }

    private static String materialTransactionKey(Colony colony, Building building, Colony.Site site, int blockIndex, BlockState state) {
        // Worker reassignment does not change identity; a new blueprint/transform does.
        return colony.s.id + "/" + building.uid + "/" + building.def.blueprint
                + "/@" + site.x + "," + site.y + "," + site.z
                + "/" + site.sx + "x" + site.sy + "x" + site.sz + "/r" + site.rotation
                + "/" + blockIndex + "/" + state;
    }

    private static MaterialPayment consumeSchematicMaterial(ServerLevel level,Colony colony,
                                                              Building building,Colony.Site site,
                                                              BlockState state,String transactionKey) {
        // Permanent receipt survives cursor reconciliation and physical block loss.
        if (site.materialReceipts.contains(transactionKey))
            return new MaterialPayment(null,"","",0);
        // The payer identity is persisted before touching Character WAL. This lets recovery
        // find the receipt even after the worker is removed from this settlement's roster.
        if (MaterialTxnState.hasPinnedPayer(site.materialTxnWorker)) {
            // Unavailable canonical Character is not proof of non-payment. Fail closed rather
            // than charging a replacement worker while the pinned payer's WAL cannot be read.
            MaterialPayment unavailable = new MaterialPayment(null, "", "", 0);
            MaterialPayment recovered = SettleMod.withCanonicalCharacter(colony, site.materialTxnWorker, person -> {
                Object raw = person.props.get("settlement.material_txns");
                Object legacy = person.props.get("settlement.material_txn");
                boolean paid = transactionKey.equals(legacy)
                        || raw instanceof java.util.Map<?, ?> map
                        && Boolean.TRUE.equals(map.get(transactionKey));
                return paid ? new MaterialPayment(null, "", "", 0) : null;
            }, unavailable);
            if (recovered == unavailable) return null;
            if (recovered != null) {
                site.materialReceipts.add(transactionKey);
                if (!SettleMod.saveDurably(level.getServer())) site.materialReceipts.remove(transactionKey);
                return recovered;
            }
        }
        Item item=state.getBlock().asItem();
        String itemId=item==Items.AIR?"":ForgeRegistries.ITEMS.getKey(item).toString();
        for(Worker resident:colony.s.workers){
            // Receipt ownership follows the canonical character, not the current work assignment.
            // A worker may die, be reassigned, or be replaced while this block is awaiting placement.
            if (resident.person == null || resident.person.isBlank() || itemId.isBlank()) continue;
            MaterialPayment payment=SettleMod.withCanonicalCharacter(colony,resident.person,person->{
                // Character WAL and inventory are persisted independently from the settlement
                // snapshot. This durable receipt makes retry after INTENT replay idempotent.
                Object rawReceipts = person.props.get("settlement.material_txns");
                Object oldReceipt = person.props.get("settlement.material_txn");
                java.util.Map<String, Object> receipts = new java.util.LinkedHashMap<>();
                if (rawReceipts instanceof java.util.Map<?, ?> stored) {
                    for (java.util.Map.Entry<?, ?> entry : stored.entrySet())
                        if (entry.getKey() instanceof String key && Boolean.TRUE.equals(entry.getValue()))
                            receipts.put(key, Boolean.TRUE);
                }
                // Read the legacy single receipt as well; old saves remain replay-safe.
                // Receipts are retained for the lifetime of the canonical character. A
                // later missing-block repair must not charge again, even if the site cursor
                // was rewound after a physical-world audit.
                Object legacyReceipt = person.props.get("settlement.material_txn");
                if (transactionKey.equals(legacyReceipt))
                    return new MaterialPayment(null,itemId,"",0);
                if (receipts.containsKey(transactionKey))
                    return new MaterialPayment(null,itemId,"",0);
                // Only a currently assigned builder may pay with a new inventory item.
                // Other/deceased workers are still scanned above solely to recover old receipts.
                if (!MaterialTxnState.mayChargeAssignedBuilder(person.alive,
                        resident.building, building.uid, resident.workRole(),
                        CharacterInventory.count(person, itemId) > 0)) return null;
                if(CharacterInventory.count(person,itemId)<1)return null;
                String previousPayer = site.materialTxnWorker;
                site.materialTxnWorker = resident.person;
                if (!SettleMod.saveDurably(level.getServer())) {
                    site.materialTxnWorker = previousPayer;
                    return null;
                }
                java.util.List<CharacterInventory.Item> before=CharacterInventory.items(person);
                Object oldReceipts = rawReceipts;
                java.util.Map<String,CharacterInventory.Item> equipment=CharacterInventory.equipment(person);
                if(!CharacterInventory.remove(person,itemId,1))return null;
                receipts.put(transactionKey, Boolean.TRUE);
                person.props.put("settlement.material_txns", receipts);
                // Keep the legacy property readable during a rolling upgrade, but never overwrite it.
                CharacterRegistry.recordCharacterMutation(person);
                if(!PeopleMod.persistCharacter(person,level.getServer())){
                    CharacterInventory.replaceSnapshot(person,before,equipment);
                    if (oldReceipts == null) person.props.remove("settlement.material_txns");
                    else person.props.put("settlement.material_txns", oldReceipts);
                    if (oldReceipt == null) person.props.remove("settlement.material_txn");
                    else person.props.put("settlement.material_txn", oldReceipt);
                    CharacterRegistry.recordCharacterMutation(person);
                    return null;
                }
                return new MaterialPayment(null,itemId,"",0);
            },null);
            if(payment!=null){
                // Mirror the character WAL receipt into the site journal. If this save fails,
                // the canonical character receipt remains the recovery authority on retry.
                site.materialReceipts.add(transactionKey);
                if (!SettleMod.saveDurably(level.getServer()))
                    site.materialReceipts.remove(transactionKey);
                return payment;
            }
        }
        // Item-bearing schematic blocks are delivered to the builder's personal inventory
        // before placement. Only blocks without an item form use fractional raw stock directly.
        // If no assigned builder has the exact item, fall back to shared stock.
        // Stock balance and this receipt are persisted in the same colony snapshot.
        String blockId=ForgeRegistries.BLOCKS.getKey(state.getBlock()).toString();
        String resource=SchemCost.resourceForBlock(blockId);
        double amount=1.0D/SchemCost.BLOCKS_PER_UNIT;
        // Raw stock and its receipt are committed by the same durable Colony snapshot.
        // INTENT replay sees this receipt and must never debit the stock a second time.
        if (site.materialTxnDebited && site.materialTxnIndex == site.placed
                && ("INTENT".equals(site.materialTxnStage) || "DEBITED".equals(site.materialTxnStage))
                && resource.equals(site.materialTxnResource)
                && Math.abs(site.materialTxnAmount - amount) < 1.0E-9D)
            return new MaterialPayment(null,"",resource,amount);
        if (site.materialTxnDebited) return null;
        if (!colony.s.consumeResource(resource,amount)) return null;
        site.materialTxnDebited = true;
        site.materialTxnResource = resource;
        site.materialTxnAmount = amount;
        site.materialTxnStage = "DEBITED";
        site.materialReceipts.add(transactionKey);
        if (!SettleMod.saveDurably(level.getServer())) {
            colony.s.receiveResource(resource,amount);
            site.materialTxnDebited = false;
            site.materialTxnResource = "";
            site.materialTxnAmount = 0.0D;
            site.materialTxnStage = "INTENT";
            site.materialReceipts.remove(transactionKey);
            return null;
        }
        return new MaterialPayment(null,"",resource,amount);
    }

    /** Clean persisted worker scaffolds after the last worker has left the access area. */
    private static void cleanupTemporaryScaffolds(ServerLevel level, Colony colony) {
        Iterator<Map.Entry<BlockPos, String>> iterator = colony.temporaryScaffolds.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<BlockPos, String> entry = iterator.next();
            BlockPos step = entry.getKey();
            if (!isChunkLoaded(level, step)) continue;
            BlockState expected = "wood".equals(entry.getValue())
                    ? Blocks.OAK_PLANKS.defaultBlockState() : Blocks.COBBLESTONE.defaultBlockState();
            if (!level.getBlockState(step).equals(expected)) {
                iterator.remove();
                continue;
            }
            net.minecraft.world.phys.AABB nearby = new net.minecraft.world.phys.AABB(step).inflate(4.0);
            if (!level.getEntitiesOfClass(WFWorker.class, nearby, Entity::isAlive).isEmpty()) continue;
            net.minecraft.world.phys.AABB standingSpace = new net.minecraft.world.phys.AABB(step.above());
            if (!level.getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, standingSpace,
                    Entity::isAlive).isEmpty()) continue;
            if (level.setBlock(step, Blocks.AIR.defaultBlockState(), 3)) {
                colony.s.receiveResource(entry.getValue(), 1);
                iterator.remove();
            }
        }
    }

    private static boolean siteReleased(Colony colony, int uid, int workerId) {
        Colony.Site site = colony.sites.get(uid);
        return site != null && site.releasedWorkers.contains(workerId);
    }

    private static void ensureBuilder(Colony colony, Building building) {
        int required = Math.max(1, Math.min(32, building.def.builders));
        int assigned = (int) colony.s.workers.stream()
                .filter(w -> w.building == building.uid && w.workRole().equals("builder")).count();
        if (assigned >= required) return;

        // Fill the entire blueprint crew with idle compatible residents before borrowing
        // from a completed workplace. A general worker can always help; specialists retain
        // their permanent profession and only receive a temporary builder assignment.
        for (Worker worker : colony.s.workers) {
            if (assigned >= required) break;
            if (siteReleased(colony, building.uid, worker.id)
                    || worker.building != 0 || worker.manualOrder || worker.manualFollow || worker.manualHauler
                    || !worker.lifeAction.isBlank() || !worker.canPerform("builder")) continue;
            worker.building = building.uid;
            worker.assignedProfession = "builder";
            worker.status = "идёт укладывать блоки чертежа";
            assigned++;
        }
        if (assigned >= required) return;

        // If idle residents are exhausted, temporarily borrow one compatible resident
        // from the most staffed completed workplace. Never take the last worker there.
        while (assigned < required) {
            Worker pick = null;
            int bestStaff = 1;
            for (Worker worker : colony.s.workers) {
                if (siteReleased(colony, building.uid, worker.id)
                        || worker.building == 0 || worker.building == building.uid || worker.manualOrder
                        || worker.manualFollow || worker.manualHauler || !worker.lifeAction.isBlank()
                        || !worker.canPerform("builder")) continue;
                Building from = colony.s.building(worker.building);
                if (from == null || from.state != Building.State.DONE) continue;
                int staff = colony.s.assigned(from.uid).size();
                if (staff > bestStaff || (staff == bestStaff && pick != null && worker.id > pick.id)) {
                    pick = worker;
                    bestStaff = staff;
                }
            }
            if (pick == null) break;
            Colony.Site site = colony.sites.get(building.uid);
            if (site != null) site.borrowedWorkers.putIfAbsent(pick.id,
                    new Colony.Site.BorrowedAssignment(pick.building, pick.assignedProfession, pick.status));
            pick.building = building.uid;
            pick.assignedProfession = "builder";
            pick.status = "временно помогает завершить стройку";
            assigned++;
        }
    }

    private record RequiredMaterial(String itemId,String resource,double amount) {}

    private static RequiredMaterial requiredMaterial(BlockState state) {
        Item item=state.getBlock().asItem();
        if(item==Items.AIR)return null;
        String itemId=ForgeRegistries.ITEMS.getKey(item).toString();
        String blockId=ForgeRegistries.BLOCKS.getKey(state.getBlock()).toString();
        return new RequiredMaterial(itemId,SchemCost.resourceForBlock(blockId).equals("stone")?"stone":"wood",
                1.0D/SchemCost.BLOCKS_PER_UNIT);
    }

    /** A builder carries a small practical bundle of the next repeated block type, not one block per warehouse trip. */
    private static int requiredBundle( List<Blueprints.Entry> blocks,int start,String itemId) {
        int count=0;
        for(int i=start;i<blocks.size()&&count<16;i++){
            RequiredMaterial next=requiredMaterial(blocks.get(i).state());
            if(next==null||!next.itemId().equals(itemId))break;
            count++;
        }
        return Math.max(1,count);
    }

    private static BlockPos materialPickupPoint(ServerLevel level,Colony colony,Building building,
                                                 Blueprints.Plan plan,WFWorker worker) {
        Colony.Site site=colony.sites.get(building.uid);
        if(colony.s.creativeConstructionBypass()||site==null||site.placed>=plan.blocks().size())return null;
        RequiredMaterial required=requiredMaterial(plan.blocks().get(site.placed).state());
        if(required==null)return null;
        int bundle=requiredBundle(plan.blocks(),site.placed,required.itemId());
        double bundleCost=required.amount()*bundle;
        if(colony.s.amount(required.resource())+1e-9<bundleCost)return null;
        boolean carried=SettleMod.withResidentCharacter(worker,
                person->CharacterInventory.count(person,required.itemId())>0,false);
        if(carried)return null;
        Building warehouse=null;
        double best=Double.MAX_VALUE;
        for(Building candidate:colony.s.buildings){
            if(candidate.state!=Building.State.DONE||candidate.def.storage.getOrDefault(required.resource(),0)<=0)continue;
            double dx=colony.worldX(candidate)-worker.getX(),dz=colony.worldZ(candidate)-worker.getZ();
            double distance=dx*dx+dz*dz;
            if(distance<best){best=distance;warehouse=candidate;}
        }
        if(warehouse!=null)return colony.workPoint(level,warehouse);
        int x=colony.cx,z=colony.cz;
        BlockPos probe=new BlockPos(x,worker.getBlockY(),z);
        if(!isChunkLoaded(level, probe))return null;
        int y=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
        return new BlockPos(x,y,z);
    }

    /** Assigned builders physically collect one schematic block from the shared/specialized store. */
    private static void provisionBuilderMaterials(ServerLevel level,Colony colony,Building building,
                                                   Colony.Site site,Blueprints.Plan plan) {
        if(site.placed>=plan.blocks().size())return;
        RequiredMaterial required=requiredMaterial(plan.blocks().get(site.placed).state());
        if(required==null)return;
        int bundle=requiredBundle(plan.blocks(),site.placed,required.itemId());
        double bundleCost=required.amount()*bundle;
        for(Worker resident:colony.s.workers){
            if(resident.building!=building.uid||!resident.workRole().equals("builder"))continue;
            java.util.UUID entityId=Bodies.LIVE.get(Bodies.key(colony.s.id,resident.id));
            Entity entity=entityId==null?null:level.getEntity(entityId);
            if(!(entity instanceof WFWorker body)||!body.isAlive())continue;
            BlockPos pickup=materialPickupPoint(level,colony,building,plan,body);
            if(pickup==null||body.distanceToSqr(pickup.getX()+0.5,pickup.getY(),pickup.getZ()+0.5)>6.25)continue;
            boolean delivered=SettleMod.withResidentCharacter(body,person->{
                if(CharacterInventory.count(person,required.itemId())>0)return true;
                if(!colony.s.consumeResource(required.resource(),bundleCost))return false;
                java.util.List<CharacterInventory.Item> before=CharacterInventory.items(person);
                java.util.Map<String,CharacterInventory.Item> equipment=CharacterInventory.equipment(person);
                CharacterInventory.add(person,required.itemId(),bundle);
                CharacterRegistry.recordCharacterMutation(person);
                if(!PeopleMod.persistCharacter(person,level.getServer())){
                    CharacterInventory.replaceSnapshot(person,before,equipment);
                    CharacterRegistry.recordCharacterMutation(person);
                    colony.s.receiveResource(required.resource(),bundleCost);
                    return false;
                }
                return true;
            },false);
            if(delivered){
                resident.status="доставляет на площадку: "+required.itemId()+" ×"+bundle;
                site.materialWait="";
                break;
            }
        }
    }

    /** Returns a reachable standing position beside the next blueprint block, or the warehouse pickup point. */
    public static BlockPos builderWorkPoint(ServerLevel level, Colony colony, Building building, WFWorker worker) {
        Colony.Site site = colony.sites.get(building.uid);
        if (site == null) return colony.workPoint(level, building);
        Blueprints.Plan plan = orientedPlan(level, building, site);
        int index = Math.max(0, site.placed);
        while (index < plan.blocks().size() && site.assisted.contains(index)) index++;
        if (index >= plan.blocks().size()) return colony.workPoint(level, building);
        Blueprints.Entry entry = plan.blocks().get(index);
        BlockPos pickup=materialPickupPoint(level,colony,building,plan,worker);
        if(pickup!=null){
            var path=worker.getNavigation().createPath(pickup,0);
            if(path!=null&&path.canReach())return pickup;
        }
        BlockPos block = new BlockPos(site.x + entry.x(), site.y + entry.y(), site.z + entry.z());
        java.util.List<BlockPos> candidates = new java.util.ArrayList<>();
        BlockPos above = block.above();
        if (builderStandable(level, above)) candidates.add(above);
        for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
            BlockPos side = block.relative(direction);
            if (builderStandable(level, side)) candidates.add(side);
        }
        return candidates.stream().distinct().filter(pos -> {
            var path = worker.getNavigation().createPath(pos, 0);
            return path != null && path.canReach();
        }).min(java.util.Comparator.comparingDouble(pos ->
            worker.distanceToSqr(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5)))
            .orElseGet(() -> colony.workPoint(level, building));
    }

    /** Checks only an already-present FULL chunk; never requests chunk generation/loading. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    private static boolean builderStandable(ServerLevel level, BlockPos feet) {
        if (!isChunkLoaded(level, feet) || !isChunkLoaded(level, feet.below())) return false;
        BlockState at = level.getBlockState(feet);
        BlockState floor = level.getBlockState(feet.below());
        return (at.isAir() || at.canBeReplaced()) && at.getFluidState().isEmpty() && floor.isFaceSturdy(level, feet.below(), net.minecraft.core.Direction.UP);
    }
    /** Skill-weighted physical work capacity; generalists contribute, specialists work faster. */
    private static double builderWorkCapacity(ServerLevel level, Colony colony, Building building) {
        Colony.Site site = colony.sites.get(building.uid);
        if (site == null) return 0.0D;
        Blueprints.Plan plan=orientedPlan(level, building, site);
        if(plan==null||!plan.valid()||site.placed>=plan.blocks().size())return 0.0D;
        Blueprints.Entry next=plan.blocks().get(site.placed);
        BlockPos target=new BlockPos(site.x+next.x(),site.y+next.y(),site.z+next.z());
        if(!isChunkLoaded(level, target))return 0.0D;
        double capacity=externalBuilderCapacity(level, colony, building, target);
        // This is a hot simulation path: measure workers against the next block directly.
        // Do not run A* path creation once per resident on every settlement tick.
        for(Worker worker:colony.s.workers){
            if(worker.building!=building.uid||!worker.workRole().equals("builder"))continue;
            java.util.UUID id=Bodies.LIVE.get(Bodies.key(colony.s.id,worker.id));
            Entity entity=id==null?null:level.getEntity(id);
            if(entity instanceof WFWorker body&&body.isAlive()
                    &&body.distanceToSqr(target.getX()+0.5,target.getY()+0.5,target.getZ()+0.5)<=36)
                capacity+=body.constructionWorkRate();
        }
        return capacity;
    }

    /**
     * Conservative live estimate for the physical placement phase. It uses the same
     * nearby canonical worker bodies and per-tick cap as tick(), so the UI never
     * advertises speed from assigned-but-absent workers.
     */
    public static double estimatedPhysicalBlocksPerSecond(ServerLevel level, Colony colony, Building building) {
        Colony.Site site = colony.sites.get(building.uid);
        if (site == null) return 0.0D;
        Blueprints.Plan plan = orientedPlan(level, building, site);
        if (plan == null || !plan.valid() || site.placed >= plan.blocks().size()) return 0.0D;
        Blueprints.Entry next = plan.blocks().get(site.placed);
        BlockPos target = new BlockPos(site.x + next.x(), site.y + next.y(), site.z + next.z());
        if (!isChunkLoaded(level, target)) return 0.0D;
        double capacity = externalBuilderCapacity(level, colony, building, target);
        for (Worker worker : colony.s.workers) {
            if (worker.building != building.uid || !worker.workRole().equals("builder")) continue;
            java.util.UUID id = Bodies.LIVE.get(Bodies.key(colony.s.id, worker.id));
            Entity entity = id == null ? null : level.getEntity(id);
            if (entity instanceof WFWorker body && body.isAlive()
                    && body.distanceToSqr(target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D) <= 36.0D)
                capacity += body.constructionWorkRate();
        }
        if (capacity <= 0.0D) return 0.0D;
        int blocksPerTick = Math.min(PER_CALL, Math.max(1, (int) Math.ceil(capacity * 4.0D)));
        return blocksPerTick * 20.0D;
    }

    /** Attribute a placed blueprint block to the nearest builder actually working beside it. */
    private static WFWorker nearestBuilder(ServerLevel level, Colony colony, Building building, BlockPos block) {
        WFWorker nearest = null;
        double best = 36.0D;
        for (Worker worker : colony.s.workers) {
            if (worker.building != building.uid || !worker.workRole().equals("builder")) continue;
            java.util.UUID id = Bodies.LIVE.get(Bodies.key(colony.s.id, worker.id));
            Entity entity = id == null ? null : level.getEntity(id);
            if (!(entity instanceof WFWorker body) || !body.isAlive()) continue;
            double distance = body.distanceToSqr(block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5);
            if (distance < best) { best = distance; nearest = body; }
        }
        return nearest;
    }

    /** Optional bridge to adopted external Mob bodies; never creates duplicate Worker records. */
    private static double externalBuilderCapacity(ServerLevel level, Colony colony, Building building, BlockPos target) {
        if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_troops")) return 0.0D;
        try {
            Class<?> api = Class.forName("dev.worldforge.troops.mc.ExternalMobController");
            Object value = api.getMethod("constructionCapacity", ServerLevel.class, String.class,
                    String.class, int.class, BlockPos.class)
                    .invoke(null, level, colony.owner, colony.s.id, building.uid, target);
            return value instanceof Number number ? Math.max(0.0D, number.doubleValue()) : 0.0D;
        } catch (ReflectiveOperationException | RuntimeException unavailable) { return 0.0D; }
    }

    private static void releaseExternalConstructionCrew(ServerLevel level, Colony colony, int buildingUid, Colony.Site site) {
        if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_troops") || site == null) return;
        try {
            Class<?> api = Class.forName("dev.worldforge.troops.mc.ExternalMobController");
            api.getMethod("releaseConstructionSite", ServerLevel.class, String.class, String.class, int.class,
                    BlockPos.class, int.class, int.class, int.class)
                    .invoke(null, level, colony.owner, colony.s.id, buildingUid,
                            new BlockPos(site.x, site.y, site.z), site.sx, site.sy, site.sz);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // The troops addon is optional; construction cleanup must never crash settlement ticking.
        }
    }

    private static int externalBuildersNearBlock(ServerLevel level, Colony colony, Building building, BlockPos target) {
        if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_troops")) return 0;
        try {
            Class<?> api = Class.forName("dev.worldforge.troops.mc.ExternalMobController");
            Object value = api.getMethod("constructionWorkersNear", ServerLevel.class, String.class,
                    String.class, int.class, BlockPos.class)
                    .invoke(null, level, colony.owner, colony.s.id, building.uid, target);
            return value instanceof Number number ? Math.max(0, number.intValue()) : 0;
        } catch (ReflectiveOperationException | RuntimeException unavailable) { return 0; }
    }

    private static int buildersNearBlock(ServerLevel level, Colony colony, Building building, BlockPos block) {
        int count = externalBuildersNearBlock(level, colony, building, block);
        for (Worker worker : colony.s.workers) {
            if (worker.building != building.uid || !worker.workRole().equals("builder")) continue;
            java.util.UUID id = Bodies.LIVE.get(Bodies.key(colony.s.id, worker.id));
            Entity entity = id == null ? null : level.getEntity(id);
            if (entity != null && entity.isAlive()
                    && entity.distanceToSqr(block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5) <= 36) count++;
        }
        return count;
    }

    private static void releaseBuilderCrew(Colony colony, Building building) {
        releaseBuilderCrew(colony, building.uid, colony.sites.get(building.uid));
    }

    private static void releaseBuilderCrew(Colony colony, int buildingUid, Colony.Site site) {
        for (Worker worker : colony.s.workers) {
            Colony.Site.BorrowedAssignment previous =
                    site == null ? null : site.borrowedWorkers.remove(worker.id);
            // Do not overwrite a newer manual or workplace assignment made after this
            // construction crew was borrowed.
            if (worker.building != buildingUid || !worker.workRole().equals("builder")) {
                // Urgent rerouting moves the borrowed-assignment receipt with the worker.
                // The interrupted site's completion must not discard the original workplace.
                if (previous != null && worker.building > 0 && worker.workRole().equals("builder")) {
                    Colony.Site next = colony.sites.get(worker.building);
                    if (next != null) next.borrowedWorkers.putIfAbsent(worker.id, previous);
                }
                continue;
            }
            if (previous != null) {
                worker.building = previous.building();
                worker.assignedProfession = previous.role();
                worker.status = previous.status();
            } else {
                worker.building = 0;
                worker.assignedProfession = "";
                worker.status = "свободен";
            }
            // If the next queued site is already in its physical phase, carry the
            // original workplace receipt forward and activate exactly one next site.
            while (!worker.constructionQueue.isEmpty()) {
                int nextUid = worker.constructionQueue.peekFirst();
                Building nextBuilding = colony.s.building(nextUid);
                Colony.Site nextSite = colony.sites.get(nextUid);
                if (nextBuilding == null || nextBuilding.state == Building.State.DONE || nextSite == null) {
                    worker.constructionQueue.removeFirst();
                    continue;
                }
                // Reserve even if the site is waiting for materials/its physical phase.
                // ensureBuilder will pick the worker up when the site becomes active.
                worker.constructionQueue.removeFirst();
                nextSite.borrowedWorkers.putIfAbsent(worker.id, new Colony.Site.BorrowedAssignment(
                        worker.building, worker.assignedProfession, worker.status));
                worker.building = nextUid;
                worker.assignedProfession = "builder";
                worker.status = "переходит на следующую строительную площадку";
                break;
            }
        }
        if (site != null) site.borrowedWorkers.clear();
    }

    /** Player placement that matches a blueprint block contributes through the shared action journal. */
    public static boolean assist(ServerPlayer player, ServerLevel level, BlockPos pos, BlockState placedState) {
        String dimension = level.dimension().location().toString();
        String actor = player.getUUID().toString();
        for (Colony colony : SettleMod.COLONIES.values()) {
            if (colony == null || !dimension.equals(colony.dim)) continue;
            if (!player.hasPermissions(2) && !player.server.isSingleplayerOwner(player.getGameProfile())
                    && !actor.equals(colony.owner)) continue;
            for (Building building : colony.s.buildings) {
                Colony.Site site = colony.sites.get(building.uid);
                if (building.state != Building.State.BUILDING && (site == null || !site.physicalPending)) continue;
                if (site == null || pos.getX() < site.x || pos.getX() >= site.x + site.sx
                        || pos.getY() < site.y || pos.getY() >= site.y + site.sy
                        || pos.getZ() < site.z || pos.getZ() >= site.z + site.sz) continue;
                Blueprints.Plan plan = orientedPlan(level, building, site);
                for (int index = Math.max(0, site.placed); index < plan.blocks().size(); index++) {
                    Blueprints.Entry entry = plan.blocks().get(index);
                    if (site.x + entry.x() != pos.getX() || site.y + entry.y() != pos.getY()
                            || site.z + entry.z() != pos.getZ() || !entry.state().equals(placedState)) continue;
                    final int blockIndex = index;
                    final int buildingUid = building.uid;
                    String payload = buildingUid + "|" + blockIndex + "|" + pos.getX() + "|" + pos.getY() + "|" + pos.getZ();
                    String requestId = "settlement-assist:" + java.util.UUID.nameUUIDFromBytes(
                            (actor + ":" + player.server.getTickCount() + ":" + colony.s.id + ":" + payload)
                                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
                    var request = new dev.worldforge.mod.api.ActionExecutionService.Request(
                            requestId, "settlement.build_assist", actor, colony.s.id,
                            java.util.List.of(payload), minute);
                    try {
                        var task = dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(request,
                                req -> {
                                    if (player.server.getPlayerList().getPlayer(player.getUUID()) == null)
                                        return "Игрок отключился до зачёта строительного вклада";
                                    if (SettleMod.actionsBlocked()) return "Изменения поселений заблокированы после ошибки сохранения";
                                    Colony current = SettleMod.colony(req.targetId());
                                    if (current != colony || !dimension.equals(current.dim))
                                        return "Поселение или измерение изменились";
                                    if (!player.hasPermissions(2) && !player.server.isSingleplayerOwner(player.getGameProfile())
                                            && !actor.equals(current.owner)) return "Недостаточно полномочий";
                                    Building currentBuilding = current.s.building(buildingUid);
                                    Colony.Site currentSite = current.sites.get(buildingUid);
                                    if (currentBuilding != building || currentSite != site
                                            || (currentBuilding.state != Building.State.BUILDING && !currentSite.physicalPending)
                                            || blockIndex < currentSite.placed || blockIndex >= plan.blocks().size())
                                        return "Строительная площадка уже изменилась";
                                    Blueprints.Entry currentEntry = plan.blocks().get(blockIndex);
                                    return currentSite.x + currentEntry.x() == pos.getX()
                                            && currentSite.y + currentEntry.y() == pos.getY()
                                            && currentSite.z + currentEntry.z() == pos.getZ()
                                            && currentEntry.state().equals(placedState) ? null : "Блок не соответствует чертежу";
                                },
                                (req, attempt) -> {
                                    if (!site.assisted.add(blockIndex))
                                        return dev.worldforge.mod.api.ActionResult.ok("Строительный вклад уже учтён");
                                    int contributed = Math.min(plan.blocks().size(), Math.max(site.placed, blockIndex + 1));
                                    building.progress = Math.max(building.progress,
                                            building.def.work * contributed / plan.blocks().size());
                                    building.status = "строится: помощь игрока";
                                    if (!SettleMod.persistActionMutation(player.server, colony))
                                        return dev.worldforge.mod.api.ActionResult.fail(
                                                "Строительный вклад применён в памяти, но не сохранён; поселения заблокированы до сверки");
                                    return dev.worldforge.mod.api.ActionResult.ok("Строительный вклад учтён");
                                }, null, minute, dev.worldforge.mod.WorldForgeMod.actionExecutionFile(player.server));
                        if (task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.FAILED)
                            player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                                    "Строительный вклад не учтён: " + task.message()), true);
                        return task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED;
                    } catch (RuntimeException ex) {
                        SettleMod.LOGGER.error("wf_settle: не удалось учесть строительный вклад {}: {}", payload, ex.toString());
                        return false;
                    }
                }
            }
        }
        return false;
    }

    public static final class Events {
        @SubscribeEvent
        public void onPlace(BlockEvent.EntityPlaceEvent event) {
            if (!(event.getEntity() instanceof ServerPlayer player)
                    || !(event.getLevel() instanceof ServerLevel level)) return;
            assist(player, level, event.getPos(), event.getPlacedBlock());
        }
    }

    /** Ставит блок, не трогая чужие постройки: заменяются только воздух, заменяемые блоки, листва и природный грунт в рамке здания. */
    private static boolean place(ServerLevel lv, BlockPos pos, BlockState st) {
        BlockState cur = lv.getBlockState(pos);
        if (cur.equals(st)) return true;
        if (cur.isAir() || cur.canBeReplaced() || cur.is(BlockTags.LEAVES) || cur.is(BlockTags.DIRT) || cur.is(BlockTags.SAND)
                || cur.is(BlockTags.BASE_STONE_OVERWORLD) || cur.is(Blocks.GRAVEL) || cur.is(Blocks.SNOW)) {
            if (!lv.setBlock(pos, st, 3)) return false;
            // Advance the authoritative schematic cursor only after the world reports the exact
            // requested state; a rejected/rewritten placement must remain pending for retry.
            return lv.getBlockState(pos).equals(st);
        }
        return false;
    }

    private static void demolish(ServerLevel lv, Colony.Site site) {
        Defs.Building d = SettleMod.DEFS == null ? null : SettleMod.DEFS.buildings.get(site.def);
        if (d == null || site.placed == 0 && site.assisted.isEmpty()) return;
        Blueprints.Plan plan = Blueprints.rotate(Blueprints.get(lv, d), site.rotation);
        java.util.Set<Integer> placed = new java.util.HashSet<>(site.assisted);
        for (int i = 0; i < Math.min(site.placed, plan.blocks().size()); i++) placed.add(i);
        for (int i : placed) {
            if (i < 0 || i >= plan.blocks().size()) continue;
            Blueprints.Entry en = plan.blocks().get(i);
            if (en.y() == 0) continue;                                                                // пол остаётся фундаментом
            BlockPos pos = new BlockPos(site.x + en.x(), site.y + en.y(), site.z + en.z());
            if (isChunkLoaded(lv, pos) && lv.getBlockState(pos).equals(en.state())) lv.setBlock(pos, Blocks.AIR.defaultBlockState(), 3);
        }
    }
}
