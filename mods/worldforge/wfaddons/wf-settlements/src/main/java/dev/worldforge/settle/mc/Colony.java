package dev.worldforge.settle.mc;

import dev.worldforge.mod.Json;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Settlement;
import dev.worldforge.settle.SettlementMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.block.Blocks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;

/** Поселение в мире: симуляция + центр (x, z) + состояние стройки блоками по каждому зданию. Здания хранят смещения от центра. */
public final class Colony {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level,
                                         net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    /** Состояние стройки одного здания в мире: угол (x, y, z) - минимальный, размеры, сколько блоков чертежа уже поставлено. */
    public static final class Site {
        public String def = "";
        public int x, y, z, sx, sy, sz, placed, durablePlaced;
        /** Durable per-block material transaction. INTENT is deliberately fail-closed after an interrupted debit. */
        public int materialTxnIndex = -1;
        public String materialTxnStage = "";
        /** Raw colony-stock debit committed in the same durable colony snapshot as this receipt. */
        public boolean materialTxnDebited;
        public String materialTxnResource = "";
        public double materialTxnAmount;
        /** Character UUID durably pinned before an inventory debit, for WAL recovery after reassignment. */
        public String materialTxnWorker = "";
        /** Permanent warehouse debit receipts; retained after placement so repairs never charge twice. */
        public final Set<String> materialReceipts = new LinkedHashSet<>();
        /** Runtime-only guard: persisted progress is reconciled against loaded physical blocks once. */
        public transient boolean worldReconciled;
        /** Quarter-turn rotation applied to the authored blueprint before physical placement. */
        public int rotation;
        /** Blueprint indices placed by the player before the simulated builders reach them. */
        public final Set<Integer> assisted = new LinkedHashSet<>();
        /** Physical block placement phase after the economic work simulation reaches completion. */
        public boolean physicalPending, wasPaused;
        public String materialWait = "";
        /** Original workplace restored after temporary physical-construction assistance. */
        public record BorrowedAssignment(int building, String role, String status) {}
        public final Map<Integer, BorrowedAssignment> borrowedWorkers = new LinkedHashMap<>();
        /** Residents explicitly released by the player must not be auto-recruited again for this site. */
        public final Set<Integer> releasedWorkers = new LinkedHashSet<>();
        /** Player-selected specialists are preferred for matching physical-site clearance tasks. */
        public final Set<Integer> preferredWorkers = new LinkedHashSet<>();
    }
    /** Persistent, exact work-area order assigned to one resident. Coordinates are world block coordinates. */
    public record WorkPoint(int x, int y, int z) {}
    public static final class WorkOrder {
        public String mode = "wood";
        /** "polygon" constrains a footprint; "trees" is an ordered list of exact trunk seeds. */
        public String shapeType = "";
        public final List<WorkPoint> points = new ArrayList<>();
        /** Exact connected log voxels captured when a multi-tree order is accepted; survives partial felling and reloads. */
        public final List<List<WorkPoint>> treeLogs = new ArrayList<>();
        public int x, z, radius = 8, level, cursor, soil, halfX = -1, halfZ = -1;
        public boolean complete;
        /** Temporary, automatically assigned clearance task created by a physical building site. */
        public boolean constructionAssist;
        public int constructionSiteUid;
        /** Saved per-block breaking work; survives worker body and chunk reloads. */
        public int clearanceProgress;
        public int clearanceRequiredTicks;
        /** 1..9; higher values are surfaced first in the construction task controls. */
        public int priority = 5;
        /** 0=hidden, 1=subtle, 2=strong. */
        public int overlay = 2;
        public int minY = Integer.MIN_VALUE, maxY = Integer.MAX_VALUE;

        public boolean containsColumn(int blockX, int blockZ) {
            if ("box".equals(shapeType) && points.size() == 2) {
                WorkPoint a = points.get(0), b = points.get(1);
                return blockX >= Math.min(a.x(), b.x()) && blockX <= Math.max(a.x(), b.x())
                        && blockZ >= Math.min(a.z(), b.z()) && blockZ <= Math.max(a.z(), b.z());
            }
            if (!"polygon".equals(shapeType) || points.size() < 3) return true;
            boolean inside = false;
            for (int i = 0, j = points.size() - 1; i < points.size(); j = i++) {
                WorkPoint a = points.get(i), b = points.get(j);
                if ((a.z() > blockZ) != (b.z() > blockZ)
                        && blockX < (double) (b.x() - a.x()) * (blockZ - a.z())
                                / (double) (b.z() - a.z()) + a.x()) inside = !inside;
            }
            return inside;
        }

        /** Interpolate the requested surface height along the nearest polygon edge. */
        public int heightAt(int blockX, int blockZ, int fallback) {
            if (!"polygon".equals(shapeType) || points.size() < 3) return fallback;
            double best = Double.MAX_VALUE, height = fallback;
            for (int i = 0; i < points.size(); i++) {
                WorkPoint a = points.get(i), b = points.get((i + 1) % points.size());
                double dx = b.x() - a.x(), dz = b.z() - a.z();
                double length = dx * dx + dz * dz;
                double t = length < 1.0e-6 ? 0.0
                        : Math.max(0.0, Math.min(1.0, ((blockX-a.x())*dx+(blockZ-a.z())*dz)/length));
                double px = a.x() + t * dx, pz = a.z() + t * dz;
                double distance = (blockX-px)*(blockX-px) + (blockZ-pz)*(blockZ-pz);
                if (distance < best) { best = distance; height = a.y() + t * (b.y()-a.y()); }
            }
            return (int) Math.round(height);
        }
    }
    public final Map<Integer, WorkOrder> workOrders = new LinkedHashMap<>();
    /** Canonical wf-people global UUIDs residing in this settlement; Workers are only job projections. */
    public final Set<String> residentCharacterIds = new LinkedHashSet<>();
    /** Temporary access scaffolds placed by workers; persisted so reloads cannot leave orphan blocks. */
    public final Map<BlockPos, String> temporaryScaffolds = new LinkedHashMap<>();

    public final Settlement s;
    public final String dim;
    public final int cx, cz;
    public final Map<Integer, Site> sites = new LinkedHashMap<>();
    public SettlementMap map = new SettlementMap();
    /** UUID игрока-правителя (пусто - поселение без правителя-игрока). Правитель управляет своим поселением без прав оператора. */
    public String owner = "";
    /** Autonomous polity ownership; empty for settlements still outside a realm. */
    public String realmId = "";
    /** Stable map-blueprint identity and political/ethnic context for image-generated settlements. */
    public String sourceMapId = "", blueprintSettlementId = "", settlementType = "";
    public int provinceId;
    public String identityRace = "", identityCulture = "", governmentId = "";
    /** Player-defined polity formation and architectural style; separate from race/culture identity. */
    public String architectureStyleId = "", polityFormationId = "";
    /** Stable origin operation that created this colony; empty for ordinary settlements. */
    public String genesisOperationId = "";
    /** Provisioning is guarded across retries; an interrupted phase requires reconciliation, never replay. */
    public boolean genesisProvisioningStarted, genesisProvisioned;
    /** Durable cursor and immutable input fingerprint for resumable Genesis provisioning. */
    public int genesisProvisioningStep;
    public String genesisProvisioningSpec = "";
    /** Population snapshot used to keep founding endowments stable across retries. */
    public int autonomousFoundingPopulation;
    /** Loaded physical chunks already reconciled into this village. */
    public final Set<String> vanillaInfrastructureChunks = new LinkedHashSet<>();
    /** Runtime-only poison flag: do not retry unsaved mutations until the last durable snapshot is reloaded. */
    public transient boolean genesisProvisioningRuntimeBlocked;
    /** Runtime-only freeze after a settlement action changed state but could not persist its receipt-side snapshot. */
    public transient boolean actionPersistenceBlocked;
    /** Persisted administrator construction test mode: true skips all construction material debits. */
    public boolean constructionFree;

    public Colony(Settlement s, String dim, int cx, int cz) {
        this.s = s;
        this.dim = dim;
        if (s != null) s.setLedgerScope(dim);
        this.cx = cx;
        this.cz = cz;
    }

    public ServerLevel level(MinecraftServer server) {
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.tryParse(dim)));
    }

    public int worldX(Building b) { return cx + b.x; }

    public int worldZ(Building b) { return cz + b.z; }

    /** Stable map-blueprint key shared by runtime import and offline integration tests. */
    public static String blueprintColonyId(String mapName, String seedId) {
        String rawMap = mapName == null ? "" : mapName.trim();
        if (rawMap.isBlank()) throw new IllegalArgumentException("Map name is required");
        String token = rawMap.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_:-]", "_");
        if (token.length() > 24)
            token = java.util.UUID.nameUUIDFromBytes(rawMap.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                    .toString().replace("-", "").substring(0, 16);
        if (token.isBlank()) token = "map";
        if (seedId == null || !seedId.matches("[A-Za-z0-9_.:-]{1,96}"))
            throw new IllegalArgumentException("Invalid blueprint settlement ID: " + seedId);
        String seedToken = seedId.toLowerCase(java.util.Locale.ROOT).replaceAll("[^a-z0-9_:-]", "_");
        if (seedToken.length() > 40)
            seedToken = java.util.UUID.nameUUIDFromBytes((rawMap + "|" + seedId)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-", "").substring(0, 32);
        String id = "worldsim:settlement:" + token + ":" + seedToken;
        if (id.length() > 96) throw new IllegalArgumentException("Blueprint settlement ID exceeds storage limit: " + seedId);
        return id;
    }

    public static String blueprintOperationId(String mapName, String seedId) {
        if (mapName == null || mapName.isBlank() || seedId == null || seedId.isBlank())
            throw new IllegalArgumentException("Map and settlement seed IDs are required");
        return "worldsim:settlement:" + mapName + ":" + seedId;
    }

    /** Applies immutable blueprint identity without creating a second population or political record. */
    public void applyBlueprintIdentity(String mapId, dev.worldforge.mod.MapData.SettlementSeed seed,
                                        String name, String race, String culture, String government) {
        if (seed == null || mapId == null || mapId.isBlank()) throw new IllegalArgumentException("Blueprint identity is required");
        if (!sourceMapId.isBlank() && !sourceMapId.equals(mapId))
            throw new IllegalStateException("Colony already belongs to another source map: " + s.id);
        if (!blueprintSettlementId.isBlank() && !blueprintSettlementId.equals(seed.id()))
            throw new IllegalStateException("Colony blueprint identity changed: " + s.id);
        sourceMapId = mapId;
        blueprintSettlementId = seed.id();
        settlementType = seed.type() == null ? "" : seed.type();
        provinceId = Math.max(0, seed.provinceId());
        realmId = seed.realmId() == null ? "" : seed.realmId();
        identityRace = race == null ? "" : race;
        identityCulture = culture == null ? "" : culture;
        governmentId = government == null ? "" : government;
        if (name != null && !name.isBlank()) s.name = name.trim();
    }

    /** Здание, под которым лежит блок (x, z) в мировых координатах, или null. */
    public Building buildingAt(int x, int z) {
        for (Building b : s.buildings) {
            Site st = sites.get(b.uid);
            int minX = st != null ? st.x : worldX(b) - b.def.sizeX / 2, minZ = st != null ? st.z : worldZ(b) - b.def.sizeZ / 2;
            int sx = st != null ? st.sx : b.def.sizeX, sz = st != null ? st.sz : b.def.sizeZ;
            if (x >= minX && x < minX + sx && z >= minZ && z < minZ + sz) return b;
        }
        return null;
    }

    /** Exact three-dimensional hit test for a persisted physical building footprint. */
    public Building buildingAt(int x, int y, int z) {
        for (Building building : s.buildings) {
            Site site = sites.get(building.uid);
            if (site == null || site.sx <= 0 || site.sy <= 0 || site.sz <= 0) continue;
            if (x >= site.x && x < site.x + site.sx
                    && y >= site.y && y < site.y + site.sy
                    && z >= site.z && z < site.z + site.sz) return building;
        }
        return null;
    }

    /** Точка, куда идёт рабочий здания: сразу за южной стеной (там дверь процедурного чертежа). */
    public BlockPos workPoint(Level level, Building b) {
        Site st = sites.get(b.uid);
        int x = st != null ? st.x + st.sx / 2 : worldX(b);
        int z = st != null ? st.z + st.sz : worldZ(b) - b.def.sizeZ / 2 + b.def.sizeZ;
        int y = isChunkLoaded(level, new BlockPos(x, 64, z)) ? level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) : 64;
        return new BlockPos(x, y, z);
    }

    /** Samples the initial local area without loading chunks. */
    public int captureTerrain(ServerLevel level) {
        return captureTerrain(level, -64, -64, 64, 64);
    }

    /** Expands the map only where an order needs terrain; no artificial settlement build radius. */
    public int captureTerrain(ServerLevel level, int minX, int minZ, int maxX, int maxZ) {
        int captured = 0;
        int minGX = SettlementMap.grid(Math.min(minX, maxX)), maxGX = SettlementMap.grid(Math.max(minX, maxX));
        int minGZ = SettlementMap.grid(Math.min(minZ, maxZ)), maxGZ = SettlementMap.grid(Math.max(minZ, maxZ));
        for (int gx = minGX; gx <= maxGX; gx++) for (int gz = minGZ; gz <= maxGZ; gz++) {
            int wx = cx + gx * SettlementMap.CELL_SIZE + SettlementMap.CELL_SIZE / 2;
            int wz = cz + gz * SettlementMap.CELL_SIZE + SettlementMap.CELL_SIZE / 2;
            BlockPos probe = new BlockPos(wx, level.getMinBuildHeight(), wz);
            if (!isChunkLoaded(level, probe)) continue;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, wx, wz);
            BlockPos surface = new BlockPos(wx, Math.max(level.getMinBuildHeight(), y - 1), wz);
            var state = level.getBlockState(surface);
            boolean water = !state.getFluidState().isEmpty() || state.is(Blocks.WATER) || state.is(Blocks.LAVA);
            String biome = level.getBiome(surface).unwrapKey().map(k -> k.location().toString()).orElse("unknown");
            double fertility = state.is(Blocks.FARMLAND) ? 1.0
                    : state.is(Blocks.GRASS_BLOCK) || state.is(Blocks.DIRT) || state.is(Blocks.ROOTED_DIRT) ? 0.72
                    : state.is(Blocks.SAND) || state.is(Blocks.RED_SAND) || state.is(Blocks.GRAVEL) ? 0.28 : 0.45;
            if (biome.contains("plains") || biome.contains("forest") || biome.contains("meadow")) fertility = Math.min(1.0, fertility + 0.12);
            if (biome.contains("desert") || biome.contains("badlands") || biome.contains("snow")) fertility *= 0.55;
            map.sample(gx, gz, y, biome, fertility, water);
            captured++;
        }
        return captured;
    }

    // ------------------------------------------------------------------ сохранение

    @SuppressWarnings("unchecked")
    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("dim", dim);
        m.put("cx", cx);
        m.put("cz", cz);
        m.put("owner", owner);
        m.put("constructionFree", constructionFree);
        m.put("realmId", realmId);
        m.put("sourceMapId", sourceMapId);
        m.put("blueprintSettlementId", blueprintSettlementId);
        m.put("settlementType", settlementType);
        m.put("provinceId", provinceId);
        m.put("identityRace", identityRace);
        m.put("identityCulture", identityCulture);
        m.put("governmentId", governmentId);
        m.put("architectureStyleId", architectureStyleId);
        m.put("polityFormationId", polityFormationId);
        m.put("genesisOperationId", genesisOperationId);
        m.put("residentCharacterIds", new ArrayList<>(residentCharacterIds));
        m.put("genesisProvisioningStarted", genesisProvisioningStarted);
        m.put("genesisProvisioned", genesisProvisioned);
        m.put("genesisProvisioningStep", genesisProvisioningStep);
        m.put("genesisProvisioningSpec", genesisProvisioningSpec);
        m.put("autonomousFoundingPopulation", autonomousFoundingPopulation);
        m.put("vanillaInfrastructureChunks", new ArrayList<>(vanillaInfrastructureChunks));
        m.put("settlement", s.toMap());
        List<Object> l = new ArrayList<>();
        for (Map.Entry<Integer, Site> e : sites.entrySet()) {
            Site st = e.getValue();
            Map<String, Object> o = new LinkedHashMap<>();
            o.put("uid", e.getKey()); o.put("def", st.def);
            o.put("x", st.x); o.put("y", st.y); o.put("z", st.z); o.put("sx", st.sx); o.put("sy", st.sy); o.put("sz", st.sz); o.put("placed", st.placed); o.put("durablePlaced", st.durablePlaced);
            o.put("materialTxnIndex", st.materialTxnIndex); o.put("materialTxnStage", st.materialTxnStage);
            o.put("materialTxnDebited", st.materialTxnDebited);
            o.put("materialTxnResource", st.materialTxnResource);
            o.put("materialTxnAmount", st.materialTxnAmount);
            o.put("materialTxnWorker", st.materialTxnWorker);
            o.put("materialReceipts", new ArrayList<>(st.materialReceipts));
            o.put("rotation", st.rotation); o.put("assisted", new ArrayList<>(st.assisted));
            o.put("physicalPending", st.physicalPending); o.put("wasPaused", st.wasPaused);
            o.put("materialWait",st.materialWait);
            List<Object> borrowed = new ArrayList<>();
            for (Map.Entry<Integer, Site.BorrowedAssignment> assignment : st.borrowedWorkers.entrySet()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("worker", assignment.getKey());
                row.put("building", assignment.getValue().building());
                row.put("role", assignment.getValue().role());
                row.put("status", assignment.getValue().status());
                borrowed.add(row);
            }
            o.put("borrowedWorkers", borrowed);
            o.put("releasedWorkers", new ArrayList<>(st.releasedWorkers));
            o.put("preferredWorkers", new ArrayList<>(st.preferredWorkers));
            l.add(o);
        }
        m.put("sites", l);
        List<Object> orders = new ArrayList<>();
        for (Map.Entry<Integer, WorkOrder> e : workOrders.entrySet()) {
            WorkOrder o = e.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("worker", e.getKey()); row.put("mode", o.mode); row.put("x", o.x); row.put("z", o.z);
            row.put("radius", o.radius); row.put("halfX", o.halfX); row.put("halfZ", o.halfZ); row.put("level", o.level); row.put("overlay", o.overlay); row.put("cursor", o.cursor); row.put("soil", o.soil); row.put("complete", o.complete);
            row.put("shapeType", o.shapeType); row.put("minY", o.minY); row.put("maxY", o.maxY);
            row.put("constructionAssist", o.constructionAssist);
            row.put("constructionSiteUid", o.constructionSiteUid);
            row.put("clearanceProgress", o.clearanceProgress);
            row.put("clearanceRequiredTicks", o.clearanceRequiredTicks);
            row.put("priority", o.priority);
            List<Object> points = new ArrayList<>();
            for (WorkPoint point : o.points) points.add(List.of(point.x(), point.y(), point.z()));
            row.put("points", points);
            List<Object> treeLogs = new ArrayList<>();
            for (List<WorkPoint> tree : o.treeLogs) {
                List<Object> logs = new ArrayList<>();
                for (WorkPoint point : tree) logs.add(List.of(point.x(), point.y(), point.z()));
                treeLogs.add(logs);
            }
            row.put("treeLogs", treeLogs);
            orders.add(row);
        }
        m.put("workOrders", orders);
        List<Object> scaffolds = new ArrayList<>();
        for (Map.Entry<BlockPos, String> e : temporaryScaffolds.entrySet()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("x", e.getKey().getX()); row.put("y", e.getKey().getY()); row.put("z", e.getKey().getZ());
            row.put("material", e.getValue());
            scaffolds.add(row);
        }
        m.put("temporaryScaffolds", scaffolds);
        m.put("map", map.toMap());
        return m;
    }

    @SuppressWarnings("unchecked")
    public static Colony fromMap(Map<String, Object> m, Defs defs) {
        Settlement s = Settlement.fromJson(Json.write(m.get("settlement")), defs, (String) m.get("dim"));
        Colony c = new Colony(s, (String) m.get("dim"), ((Number) m.get("cx")).intValue(), ((Number) m.get("cz")).intValue());
        if (m.get("map") instanceof Map<?, ?> mapData) c.map = SettlementMap.fromJson(Json.write(mapData));
        if (m.get("owner") instanceof String ow) c.owner = ow;
        c.constructionFree = Boolean.TRUE.equals(m.get("constructionFree"));
        c.s.setCreativeConstructionBypass(c.constructionFree);
        if (m.get("realmId") instanceof String realm) c.realmId = realm;
        if (m.get("sourceMapId") instanceof String value) c.sourceMapId = value;
        if (m.get("blueprintSettlementId") instanceof String value) c.blueprintSettlementId = value;
        if (m.get("settlementType") instanceof String value) c.settlementType = value;
        if (m.get("provinceId") instanceof Number value) c.provinceId = Math.max(0, value.intValue());
        if (m.get("identityRace") instanceof String value) c.identityRace = value;
        if (m.get("identityCulture") instanceof String value) c.identityCulture = value;
        if (m.get("governmentId") instanceof String value) c.governmentId = value;
        if (m.get("architectureStyleId") instanceof String value) c.architectureStyleId = value;
        if (m.get("polityFormationId") instanceof String value) c.polityFormationId = value;
        if (m.get("genesisOperationId") instanceof String operationId) c.genesisOperationId = operationId;
        if (m.get("residentCharacterIds") instanceof List<?> residents) for (Object id : residents)
            if (id instanceof String value && !value.isBlank()) c.residentCharacterIds.add(value);
        c.genesisProvisioningStarted = Boolean.TRUE.equals(m.get("genesisProvisioningStarted"));
        c.genesisProvisioned = Boolean.TRUE.equals(m.get("genesisProvisioned"));
        if (m.get("genesisProvisioningStep") instanceof Number step) c.genesisProvisioningStep = Math.max(0, step.intValue());
        if (m.get("genesisProvisioningSpec") instanceof String spec) c.genesisProvisioningSpec = spec;
        if (m.get("autonomousFoundingPopulation") instanceof Number population)
            c.autonomousFoundingPopulation = Math.max(0, Math.min(1_000_000, population.intValue()));
        if (m.get("vanillaInfrastructureChunks") instanceof List<?> scanned)
            for (Object value : scanned) if (value instanceof String key && key.length() <= 64) c.vanillaInfrastructureChunks.add(key);
        if (m.get("workOrders") instanceof List<?> orders) {
            for (Object raw : orders) {
                if (!(raw instanceof Map<?, ?> row)) continue;
                Object workerValue = row.get("worker");
                int workerId = workerValue instanceof Number n ? n.intValue() : 0;
                if (s.worker(workerId) == null) continue;
                WorkOrder o = new WorkOrder();
                o.mode = row.get("mode") instanceof String mode ? mode : "wood";
                Object xValue = row.get("x"), zValue = row.get("z"), radiusValue = row.get("radius");
                Object levelValue = row.get("level"), overlayValue = row.get("overlay");
                o.x = xValue instanceof Number n ? n.intValue() : c.cx;
                o.z = zValue instanceof Number n ? n.intValue() : c.cz;
                o.radius = radiusValue instanceof Number n ? Math.max(0, Math.min(64, n.intValue())) : 8;
                Object halfXValue = row.get("halfX"), halfZValue = row.get("halfZ");
                o.halfX = halfXValue instanceof Number n ? Math.max(0, Math.min(64, n.intValue())) : o.radius;
                o.halfZ = halfZValue instanceof Number n ? Math.max(0, Math.min(64, n.intValue())) : o.radius;
                o.level = levelValue instanceof Number n ? n.intValue() : 0;
                o.overlay = overlayValue instanceof Number n ? Math.max(0, Math.min(2, n.intValue())) : 2;
                Object cursorValue = row.get("cursor");
                o.cursor = cursorValue instanceof Number n ? Math.max(0, n.intValue()) : 0;
                Object soilValue = row.get("soil");
                o.soil = soilValue instanceof Number n ? Math.max(0, n.intValue()) : 0;
                o.complete = Boolean.TRUE.equals(row.get("complete"));
                o.constructionAssist = Boolean.TRUE.equals(row.get("constructionAssist"));
                Object constructionSiteValue = row.get("constructionSiteUid");
                o.constructionSiteUid = constructionSiteValue instanceof Number n
                        ? Math.max(0, n.intValue()) : 0;
                if (!o.constructionAssist) o.constructionSiteUid = 0;
                Object clearanceProgressValue = row.get("clearanceProgress");
                o.clearanceProgress = clearanceProgressValue instanceof Number n
                        ? Math.max(0, Math.min(240, n.intValue())) : 0;
                Object clearanceRequiredValue = row.get("clearanceRequiredTicks");
                o.clearanceRequiredTicks = clearanceRequiredValue instanceof Number n
                        ? Math.max(0, Math.min(240, n.intValue())) : 0;
                Object taskPriorityValue = row.get("priority");
                o.priority = taskPriorityValue instanceof Number n ? Math.max(1, Math.min(9, n.intValue())) : 5;
                if (row.get("shapeType") instanceof String shape
                        && (shape.equals("polygon") || shape.equals("trees") || shape.equals("box")))
                    o.shapeType = shape;
                if (row.get("minY") instanceof Number n) o.minY = n.intValue();
                if (row.get("maxY") instanceof Number n) o.maxY = n.intValue();
                if (row.get("points") instanceof List<?> rawPoints && rawPoints.size() <= 48) {
                    for (Object rawPoint : rawPoints) {
                        if (!(rawPoint instanceof List<?> tuple) || tuple.size() != 3
                                || !(tuple.get(0) instanceof Number px) || !(tuple.get(1) instanceof Number py)
                                || !(tuple.get(2) instanceof Number pz)) continue;
                        int bx=px.intValue(), by=py.intValue(), bz=pz.intValue();
                        if (Math.abs(bx)<=30_000_000 && Math.abs(bz)<=30_000_000 && by>=-2048 && by<=4096)
                            o.points.add(new WorkPoint(bx,by,bz));
                    }
                    if ("trees".equals(o.shapeType) && row.get("treeLogs") instanceof List<?> rawTrees
                            && rawTrees.size() <= 48) {
                        for (Object rawTree : rawTrees) {
                            if (!(rawTree instanceof List<?> rawLogs) || rawLogs.size() > 256) continue;
                            List<WorkPoint> logs = new ArrayList<>();
                            for (Object rawLog : rawLogs) {
                                if (!(rawLog instanceof List<?> tuple) || tuple.size() != 3
                                        || !(tuple.get(0) instanceof Number px) || !(tuple.get(1) instanceof Number py)
                                        || !(tuple.get(2) instanceof Number pz)) continue;
                                int bx=px.intValue(), by=py.intValue(), bz=pz.intValue();
                                if (Math.abs(bx)<=30_000_000 && Math.abs(bz)<=30_000_000 && by>=-2048 && by<=4096)
                                    logs.add(new WorkPoint(bx,by,bz));
                            }
                            o.treeLogs.add(logs);
                        }
                    }
                    if ("trees".equals(o.shapeType) && o.treeLogs.size() != o.points.size()) {
                        // Older saves stored only trunk seeds. Keep them loadable, but
                        // do not trust a partially decoded log snapshot with shifted indices.
                        o.treeLogs.clear();
                    }
                    if ("polygon".equals(o.shapeType) && o.points.size() < 3
                            || "trees".equals(o.shapeType) && o.points.isEmpty()
                            || "box".equals(o.shapeType) && o.points.size() != 2) {
                        o.shapeType = "";
                        o.points.clear();
                        o.treeLogs.clear();
                    }
                }
                c.workOrders.put(workerId, o);
            }
        }
        if (m.get("temporaryScaffolds") instanceof List<?> scaffolds) {
            for (Object raw : scaffolds) {
                if (!(raw instanceof Map<?, ?> row)) continue;
                if (!(row.get("x") instanceof Number x) || !(row.get("y") instanceof Number y)
                        || !(row.get("z") instanceof Number z) || !(row.get("material") instanceof String material)) continue;
                if (!material.equals("wood") && !material.equals("stone")) continue;
                c.temporaryScaffolds.put(new BlockPos(x.intValue(), y.intValue(), z.intValue()), material);
            }
        }
        if (m.get("sites") instanceof List) {
            for (Object o : (List<Object>) m.get("sites")) {
                Map<String, Object> e = (Map<String, Object>) o;
                int uid = ((Number) e.get("uid")).intValue();
                if (s.building(uid) == null) continue;
                Site st = new Site();
                st.def = (String) e.get("def");
                st.x = ((Number) e.get("x")).intValue(); st.y = ((Number) e.get("y")).intValue(); st.z = ((Number) e.get("z")).intValue();
                st.sx = ((Number) e.get("sx")).intValue(); st.sy = ((Number) e.get("sy")).intValue(); st.sz = ((Number) e.get("sz")).intValue();
                st.rotation = e.get("rotation") instanceof Number rotation ? Math.floorMod(rotation.intValue(), 4) : 0;
                st.placed = ((Number) e.get("placed")).intValue();
                st.durablePlaced = e.get("durablePlaced") instanceof Number checkpoint
                        ? Math.max(0, Math.min(st.placed, checkpoint.intValue())) : st.placed;
                st.materialTxnIndex = e.get("materialTxnIndex") instanceof Number txnIndex
                        ? Math.max(-1, txnIndex.intValue()) : -1;
                st.materialTxnStage = e.get("materialTxnStage") instanceof String txnStage
                        && (txnStage.equals("INTENT") || txnStage.equals("DEBITED") || txnStage.equals("PAID")) ? txnStage : "";
                if (st.materialTxnIndex < 0) st.materialTxnStage = "";
                st.materialTxnDebited = Boolean.TRUE.equals(e.get("materialTxnDebited"));
                st.materialTxnResource = e.get("materialTxnResource") instanceof String resource ? resource : "";
                st.materialTxnAmount = e.get("materialTxnAmount") instanceof Number amount
                        ? Math.max(0.0D, amount.doubleValue()) : 0.0D;
                st.materialTxnWorker = e.get("materialTxnWorker") instanceof String worker
                        ? worker : "";
                if (!st.materialTxnDebited) { st.materialTxnResource = ""; st.materialTxnAmount = 0.0D; }
                if (e.get("materialReceipts") instanceof List<?> receipts) {
                    for (Object receipt : receipts)
                        if (receipt instanceof String key && !key.isBlank()) st.materialReceipts.add(key);
                }
                st.physicalPending = Boolean.TRUE.equals(e.get("physicalPending"));
                st.wasPaused = Boolean.TRUE.equals(e.get("wasPaused"));
                st.materialWait=e.get("materialWait") instanceof String wait?wait:"";
                if (e.get("releasedWorkers") instanceof List<?> released)
                    for (Object raw : released) if (raw instanceof Number workerId && workerId.intValue() > 0)
                        st.releasedWorkers.add(workerId.intValue());
                if (e.get("preferredWorkers") instanceof List<?> preferred)
                    for (Object raw : preferred) if (raw instanceof Number workerId && workerId.intValue() > 0)
                        st.preferredWorkers.add(workerId.intValue());
                if (e.get("borrowedWorkers") instanceof List<?> borrowed) for (Object raw : borrowed) {
                    if (!(raw instanceof Map<?, ?> row)
                            || !(row.get("worker") instanceof Number workerId)
                            || !(row.get("building") instanceof Number previousBuilding)) continue;
                    String role = row.get("role") instanceof String value ? value : "";
                    String status = row.get("status") instanceof String value ? value : "";
                    st.borrowedWorkers.put(workerId.intValue(),
                            new Site.BorrowedAssignment(previousBuilding.intValue(), role, status));
                }
                if (e.get("assisted") instanceof List<?> assisted) for (Object index : assisted) if (index instanceof Number n && n.intValue() >= st.placed) st.assisted.add(n.intValue());
                c.sites.put(uid, st);
            }
        }
        return c;
    }
}
