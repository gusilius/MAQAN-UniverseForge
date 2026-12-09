package dev.worldforge.troops.mc;

import com.mojang.brigadier.arguments.DoubleArgumentType;
import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import dev.worldforge.troops.CampaignBattleField;
import dev.worldforge.troops.Formations;
import dev.worldforge.troops.Forts;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.TroopDefs;
import dev.worldforge.mod.EditorManager;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;

import java.util.*;

/** Осады: раз в секунду считает урон по стенам, огонь башен и захват; команды /wftroops fort ... */
final class FortService {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    private FortService() {}

    record CampaignGarrisonSnapshot(List<dev.worldforge.troops.CampaignBattleDeployment.FortDeployment> deployments,
                                    List<dev.worldforge.troops.CampaignBattleSession.FortVirtualParticipant> virtualParticipants,
                                    Map<String, TroopEntity> troops, int sideACount, int sideBCount) {
        CampaignGarrisonSnapshot {
            deployments = List.copyOf(deployments);
            virtualParticipants = List.copyOf(virtualParticipants);
            troops = Map.copyOf(troops);
        }
    }

    /**
     * Returns only campaign fort defenders that are physically present in the encounter's
     * map, dimension and battlefield. Every chunk covering a non-empty garrison must be
     * FULL-loaded; a partial roster blocks attack instead of silently omitting defenders.
     */
    static CampaignGarrisonSnapshot campaignParticipants(
            MinecraftServer server,
            dev.worldforge.troops.CampaignBattleField.Plan field,
            String dimension,
            java.util.function.Predicate<ServerLevel> belongsToMap,
            Map<Integer, String> sideARealms,
            Map<Integer, String> sideBRealms,
            int battleLocationId) {
        List<dev.worldforge.troops.CampaignBattleDeployment.FortDeployment> deployments = new ArrayList<>();
        List<dev.worldforge.troops.CampaignBattleSession.FortVirtualParticipant> virtualFortParticipants = new ArrayList<>();
        Map<String, TroopEntity> troopsById = new LinkedHashMap<>();
        int sideA = 0, sideB = 0;
        Set<String> realmsA = new HashSet<>(sideARealms.values());
        Set<String> realmsB = new HashSet<>(sideBRealms.values());
        for (Forts.Fort fort : TroopsMod.FORTS.all()) {
            if (!dimension.equals(fort.dim)) continue;
            boolean onA = realmsA.contains(fort.realm), onB = realmsB.contains(fort.realm);
            if (onA == onB) continue;
            // A garrison at the attacked location is a mandatory defender. A nearby fort
            // joins only when its owner/bot explicitly enabled campaign support for that fort.
            // Both cases remain bounded by the battlefield footprint so distant garrisons never
            // get pulled into a fight or block it because their chunks are unloaded.
            if (!fort.participatesInCampaignBattle(battleLocationId,
                    field.centerX(), field.centerZ(), field.radius())) continue;
            ServerLevel level = level(server, fort.dim);
            if (level == null || !belongsToMap.test(level))
                throw new IllegalStateException("Крепость участника находится вне загруженной карты: " + fort.id);
            double radius = fort.radius + 1.5;
            List<TroopEntity> guards = level.getEntitiesOfClass(TroopEntity.class,
                    new AABB(fort.x - radius, level.getMinBuildHeight(), fort.z - radius,
                            fort.x + radius, level.getMaxBuildHeight(), fort.z + radius),
                    troop -> troop.isAlive() && troop.fortId == fort.id);
            List<Forts.GarrisonMember> canonicalRoster = TroopsMod.FORTS.garrisonRoster(fort.id);
            if (canonicalRoster.isEmpty() && fort.garrison > 0) {
                // Legacy count-only forts cannot safely virtualize absent bodies: UUIDs are
                // unknown until every expected physical defender has been observed.
                int minChunkX = net.minecraft.util.Mth.floor((fort.x - fort.radius) / 16.0);
                int maxChunkX = net.minecraft.util.Mth.floor((fort.x + fort.radius) / 16.0);
                int minChunkZ = net.minecraft.util.Mth.floor((fort.z - fort.radius) / 16.0);
                int maxChunkZ = net.minecraft.util.Mth.floor((fort.z + fort.radius) / 16.0);
                for (int cx = minChunkX; cx <= maxChunkX; cx++)
                    for (int cz = minChunkZ; cz <= maxChunkZ; cz++)
                        if (level.getChunk(cx, cz, net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null)
                            throw new IllegalStateException("Старый гарнизон крепости " + fort.id
                                    + " не имеет UUID-реестра и не может быть виртуализирован до полной миграции");
                if (guards.size() != fort.garrison)
                    throw new IllegalStateException("Старый гарнизон крепости " + fort.id
                            + " не совпадает с физическим составом; требуется сверка UUID");
                canonicalRoster = guards.stream().map(troop -> new Forts.GarrisonMember(
                        troop.getUUID().toString(), troop.characterId, troop.unitId(),
                        troop.moralePct(), (int) Math.round(troop.supplyCombatMultiplier() * 100),
                        troop.getX(), troop.getZ())).toList();
                TroopsMod.FORTS.replaceGarrisonRoster(fort.id, canonicalRoster);
            }
            Map<String, TroopEntity> loadedById = new HashMap<>();
            for (TroopEntity troop : guards) {
                String id = troop.getUUID().toString();
                if (loadedById.putIfAbsent(id, troop) != null)
                    throw new IllegalStateException("Повтор UUID внутри гарнизона крепости: " + id);
                if (!fort.realm.equals(troop.realm)
                        || !dimension.equals(level.dimension().location().toString()))
                    throw new IllegalStateException("Гарнизонный боец не совпадает с владельцем/измерением крепости: " + id);
            }
            Set<String> expectedIds = canonicalRoster.stream().map(Forts.GarrisonMember::entityId)
                    .collect(java.util.stream.Collectors.toCollection(TreeSet::new));
            if (!expectedIds.containsAll(loadedById.keySet()))
                throw new IllegalStateException("В крепости обнаружен физический защитник вне канонического UUID-реестра: " + fort.id);
            for (Forts.GarrisonMember member : canonicalRoster) {
                TroopEntity troop = loadedById.get(member.entityId());
                if (troop != null) {
                    // The durable roster is authoritative for Character identity. A legacy or
                    // partially restored entity may have an empty NBT field; never erase the
                    // canonical UUID merely because the physical body has not rebound yet.
                    if (troop.characterId == null || troop.characterId.isBlank()) {
                        troop.setCharacterId(member.characterId());
                    } else if (!member.characterId().equals(troop.characterId)) {
                        throw new IllegalStateException("Физический защитник имеет другой Character UUID: "
                                + member.entityId() + " (roster=" + member.characterId()
                                + ", entity=" + troop.characterId + ")");
                    }
                    if (!member.troopUnitId().equals(troop.unitId()))
                        throw new IllegalStateException("Физический защитник имеет другой тип войск: " + member.entityId());
                    // Refresh last-known location and readiness without changing canonical identity.
                    TroopsMod.FORTS.updateGarrisonMember(fort.id, new Forts.GarrisonMember(
                            member.entityId(), member.characterId(), member.troopUnitId(), troop.moralePct(),
                            (int) Math.round(troop.supplyCombatMultiplier() * 100),
                            troop.getX(), troop.getZ()));
                    if (troopsById.putIfAbsent(member.entityId(), troop) != null)
                        throw new IllegalStateException("Физический UUID повторяется в нескольких гарнизонах: " + member.entityId());
                    deployments.add(new dev.worldforge.troops.CampaignBattleDeployment.FortDeployment(
                            new dev.worldforge.troops.CampaignBattleSession.FortParticipant(
                                    member.entityId(), fort.id, fort.realm, troop.unitId(), onA, dimension,
                                    troop.getX(), troop.getZ())));
                    if (onA) sideA++; else sideB++;
                    continue;
                }
                if (member.characterId().isBlank())
                    throw new IllegalStateException("Выгруженный защитник не имеет канонического Character UUID: " + member.entityId());
                CampaignBattleField.Position last = new CampaignBattleField.Position(member.x(), member.z());
                double dx = member.x() - field.centerX(), dz = member.z() - field.centerZ();
                if (dx * dx + dz * dz > field.radius() * field.radius())
                    throw new IllegalStateException("Последняя позиция защитника находится вне поля боя: " + member.entityId());
                virtualFortParticipants.add(new dev.worldforge.troops.CampaignBattleSession.FortVirtualParticipant(
                        member.entityId(), member.characterId(), fort.id, fort.realm, member.troopUnitId(),
                        onA, dimension, member.x(), member.z(), member.morale(), member.supply()));
                if (onA) sideA++; else sideB++;
            }
        }
        return new CampaignGarrisonSnapshot(deployments, virtualFortParticipants, troopsById, sideA, sideB);
    }

    static ServerLevel level(MinecraftServer server, String dim) {
        return server.getLevel(ResourceKey.create(Registries.DIMENSION, ResourceLocation.tryParse(dim)));
    }

    /** Round-robin cursors keep recovery work bounded even with very large virtual garrisons. */
    private static int materializationFortCursor;
    private static final Map<Integer, Integer> MATERIALIZATION_ROSTER_CURSORS = new HashMap<>();

    static void step(MinecraftServer server, int ticks) {
        List<Forts.Fort> forts = new ArrayList<>(TroopsMod.FORTS.all());
        if (!forts.isEmpty()) {
            int budget = Math.min(8, forts.size() * 8);
            Map<Integer, List<Forts.GarrisonMember>> rosterCache = new HashMap<>();
            Map<Integer, ServerLevel> levelCache = new HashMap<>();
            for (int i = 0; i < budget; i++) {
                Forts.Fort candidateFort = forts.get(Math.floorMod(materializationFortCursor++, forts.size()));
                if (TroopsMod.campaignFortEngaged(candidateFort.id)) continue;
                ServerLevel candidateLevel = levelCache.computeIfAbsent(candidateFort.id,
                        ignored -> level(server, candidateFort.dim));
                if (candidateLevel == null
                        || !isChunkLoaded(candidateLevel, BlockPos.containing(candidateFort.x, 64, candidateFort.z)))
                    continue;
                List<Forts.GarrisonMember> roster = rosterCache.computeIfAbsent(candidateFort.id,
                        ignored -> TroopsMod.FORTS.garrisonRoster(candidateFort.id));
                if (roster.isEmpty()) continue;
                int cursor = Math.floorMod(MATERIALIZATION_ROSTER_CURSORS.getOrDefault(candidateFort.id, 0),
                        roster.size());
                Forts.GarrisonMember member = roster.get(cursor);
                MATERIALIZATION_ROSTER_CURSORS.put(candidateFort.id, (cursor + 1) % roster.size());
                TroopsMod.materializeGarrisonMember(candidateLevel, candidateFort, member);
            }
        }
        for (Forts.Fort f : forts) {
            // Campaign battle owns final control and garrison accounting, but local
            // fort simulation must continue applying wall damage and tower fire.
            boolean campaignOwned = TroopsMod.campaignFortEngaged(f.id);
            boolean strategicSiegePending = false;
            ServerLevel lv = level(server, f.dim);
            if (lv == null || !isChunkLoaded(lv, BlockPos.containing(f.x, 64, f.z))) continue;
            strategicSiegePending = TroopsMod.campaignFortSiegePending(EditorManager.dataFor(lv), f);
            double r = f.radius + 40;
            List<TroopEntity> troops = lv.getEntitiesOfClass(TroopEntity.class, new AABB(f.x - r, lv.getMinBuildHeight(), f.z - r, f.x + r, lv.getMaxBuildHeight(), f.z + r));
            double siege = 0;
            int attackers = 0, defenders = 0;
            TroopEntity captor = null;
            List<TroopEntity> hostile = new ArrayList<>();
            for (TroopEntity t : troops) {
                if (!t.isAlive()) continue;
                if (t.fortId == f.id) { defenders++; continue; }
                if (!f.hostileTo(t.ownerId(), t.realm)) continue;
                double d = Math.hypot(t.getX() - f.x, t.getZ() - f.z);
                if (d <= f.radius + 12) hostile.add(t);
                if (d <= f.radius) { attackers++; captor = t; }
                if (t.def() != null && t.def().siege() > 0) {
                    double reach = t.def().range() >= 6 ? t.def().range() : 4.0;           // таран и пехота бьют вплотную, катапульта издалека
                    if (d <= f.radius + reach) siege += t.def().siege();
                }
            }
            Forts.Tick tk = campaignOwned || strategicSiegePending
                    ? TroopsMod.FORTS.tickCampaignSiege(f, siege, defenders, !hostile.isEmpty(), 1.0)
                    : TroopsMod.FORTS.tick(f, siege, attackers, defenders, !hostile.isEmpty(), 1.0);
            if (tk.towerDps() > 0 && f.towers > 0) {
                hostile.sort(Comparator.comparingDouble(t -> Math.hypot(t.getX() - f.x, t.getZ() - f.z)));
                float each = (float) (tk.towerDps() / f.towers);
                for (int i = 0; i < f.towers && i < hostile.size(); i++) hostile.get(i).hurt(lv.damageSources().generic(), each);
            }
            if (tk.wallFell()) tell(lv, f, "Стены «" + f.name + "» пали! Путь в крепость открыт.");
            if (tk.captured() && captor != null && !strategicSiegePending) {
                TroopsMod.transferFortProvinceToRealm(EditorManager.dataFor(lv), f, captor.realm);
                String newOwner = "fort:" + f.id;
                TroopsMod.FORTS.capture(f, newOwner, captor.realm);
                List<TroopEntity> survivingGuardBodies = troops.stream()
                        .filter(t -> t.isAlive() && t.fortId == f.id).toList();
                List<String> survivingGuards = survivingGuardBodies.stream()
                        .map(t -> t.getUUID().toString()).toList();
                for (TroopEntity guard : troops) {
                    if (!guard.isAlive() || guard.fortId != f.id) continue;
                    guard.setCampaignAllegiance(newOwner, f.realm, f.id);
                }
                TroopsMod.SQUADS.transferTroopSquads(survivingGuards, newOwner, f.realm);
                for (String id : survivingGuards) {
                    TroopEntity guard = TroopsMod.LIVE.get(id);
                    Squads.Squad squad = TroopsMod.SQUADS.squadOf(id);
                    if (guard != null && squad != null) {
                        guard.setSquadId(squad.id);
                        squad.cx = f.x;
                        squad.cz = f.z;
                        squad.queue.clear();
                        squad.queue.addLast(new Squads.Order(Squads.Kind.HOLD, f.x, f.z, ""));
                    }
                }
                // Keep unloaded canonical defenders. Absence from LIVE is a chunk lifecycle
                // fact, not a casualty; only durable death/captive/transition receipts may remove them.
                List<Forts.GarrisonMember> capturedRoster = new ArrayList<>();
                Set<String> materializedGuardIds = new HashSet<>();
                for (TroopEntity guard : survivingGuardBodies) {
                    String id = guard.getUUID().toString();
                    materializedGuardIds.add(id);
                    capturedRoster.add(new Forts.GarrisonMember(id, guard.characterId,
                            guard.unitId(), guard.moralePct(),
                            (int) Math.round(guard.supplyCombatMultiplier() * 100),
                            guard.getX(), guard.getZ()));
                }
                for (Forts.GarrisonMember member : TroopsMod.FORTS.garrisonRoster(f.id)) {
                    String characterId = member.characterId();
                    if (materializedGuardIds.contains(member.entityId())
                            || TroopsMod.CAPTIVES.hasEntity(member.entityId())
                            || TroopsMod.DEATHS.hasCompletedEntity(member.entityId())
                            || TroopsMod.TRANSITIONS.hasCompletedEntity(member.entityId())
                            || (characterId != null && !characterId.isBlank()
                            && (TroopsMod.DEATHS.get(characterId) != null
                            || TroopsMod.TRANSITIONS.get(characterId) != null))) continue;
                    capturedRoster.add(member);
                }
                TroopsMod.FORTS.replaceGarrisonRoster(f.id, capturedRoster);
                if (!TroopsMod.saveDurably())
                    throw new IllegalStateException("Не удалось сохранить передачу захваченного гарнизона");
                tell(lv, f, "«" + f.name + "» захвачена!");
            }
            if (ticks % 60 == 0) ring(lv, f);
        }
    }

    private static void tell(ServerLevel lv, Forts.Fort f, String msg) {
        for (ServerPlayer p : lv.players()) if (Math.hypot(p.getX() - f.x, p.getZ() - f.z) < 250) p.displayClientMessage(Component.literal(msg), false);
    }

    /** Граница крепости частицами: целая стена - огоньки, рухнувшая - дым. */
    private static void ring(ServerLevel lv, Forts.Fort f) {
        boolean near = false;
        for (ServerPlayer p : lv.players()) if (Math.hypot(p.getX() - f.x, p.getZ() - f.z) < 120) { near = true; break; }
        if (!near) return;
        int n = Math.max(12, (int) (2 * Math.PI * f.radius / 5));
        for (int i = 0; i < n; i++) {
            double a = 2 * Math.PI * i / n, x = f.x + Math.cos(a) * f.radius, z = f.z + Math.sin(a) * f.radius;
            double y = lv.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (int) Math.floor(x), (int) Math.floor(z)) + 1.2;
            lv.sendParticles(f.breached() ? ParticleTypes.SMOKE : ParticleTypes.END_ROD, x, y, z, 1, 0.1, 0.4, 0.1, 0.0);
        }
    }

    // ---- команды ----
    static LiteralArgumentBuilder<CommandSourceStack> commands() {
        return Commands.literal("fort").requires(s -> s.hasPermission(2))
                .then(Commands.literal("create").then(Commands.argument("name", StringArgumentType.string())
                        .then(Commands.argument("radius", DoubleArgumentType.doubleArg(6, 64)).executes(c -> create(c.getSource(), StringArgumentType.getString(c, "name"), DoubleArgumentType.getDouble(c, "radius"), 2, ""))
                                .then(Commands.argument("towers", IntegerArgumentType.integer(0, Forts.MAX_TOWERS)).executes(c -> create(c.getSource(), StringArgumentType.getString(c, "name"), DoubleArgumentType.getDouble(c, "radius"), IntegerArgumentType.getInteger(c, "towers"), ""))
                                        .then(Commands.argument("realm", StringArgumentType.word()).executes(c -> create(c.getSource(), StringArgumentType.getString(c, "name"), DoubleArgumentType.getDouble(c, "radius"), IntegerArgumentType.getInteger(c, "towers"), StringArgumentType.getString(c, "realm"))))))))
                .then(Commands.literal("neutral").then(Commands.argument("name", StringArgumentType.string()).then(Commands.argument("radius", DoubleArgumentType.doubleArg(6, 64))
                        .executes(c -> create(c.getSource(), StringArgumentType.getString(c, "name"), DoubleArgumentType.getDouble(c, "radius"), 2, "!")))))
                .then(Commands.literal("list").executes(c -> list(c.getSource())))
                .then(Commands.literal("remove").then(Commands.argument("id", IntegerArgumentType.integer(1)).executes(c -> {
                    int id = IntegerArgumentType.getInteger(c, "id");
                    return TroopsMod.executeMilitaryCommand(c.getSource(), "military.fort_remove",
                            Integer.toString(id), "remove", () -> {
                                if (TroopsMod.campaignFortEngaged(id)) {
                                    c.getSource().sendFailure(Component.literal("Нельзя удалить крепость, пока её гарнизон участвует в кампанийном сражении"));
                                    return 0;
                                }
                                boolean ok = TroopsMod.FORTS.remove(id);
                                c.getSource().sendSuccess(() -> Component.literal(ok ? "Крепость удалена" : "Нет такой крепости"), false);
                                return ok ? 1 : 0;
                            });
                })))
                .then(Commands.literal("garrison").then(Commands.argument("id", IntegerArgumentType.integer(1)).then(Commands.argument("type", StringArgumentType.word())
                        .then(Commands.argument("n", IntegerArgumentType.integer(1, Squads.MAX_SIZE)).executes(c -> garrison(c.getSource(), IntegerArgumentType.getInteger(c, "id"), StringArgumentType.getString(c, "type"), IntegerArgumentType.getInteger(c, "n")))))));
    }

    private static int create(CommandSourceStack src, String name, double radius, int towers, String realm) {
        return TroopsMod.executeMilitaryCommand(src, "military.fort_create", name,
                radius + "|" + towers + "|" + realm, () -> createDirect(src, name, radius, towers, realm));
    }

    static int createDirect(CommandSourceStack src, String name, double radius, int towers, String realm) {
        ServerPlayer p;
        try {
            p = src.getPlayerOrException();
        } catch (Exception ex) {
            src.sendFailure(Component.literal("Только для игрока"));
            return 0;
        }
        boolean neutral = realm.equals("!");
        dev.worldforge.mod.MapData map = EditorManager.dataFor(p.serverLevel());
        dev.worldforge.mod.TitleData.Title province = map == null ? null : map.provinceAt(p.getBlockX(), p.getBlockZ());
        if (province == null || province.tier != 0) {
            src.sendFailure(Component.literal("Крепость должна находиться внутри существующей политической провинции"));
            return 0;
        }
        int locationId = province.id;
        Forts.Fort f = TroopsMod.FORTS.create(name, neutral ? "" : p.getUUID().toString(),
                neutral ? "" : realm, p.level().dimension().location().toString(),
                p.getX(), p.getZ(), radius, towers, locationId);
        src.sendSuccess(() -> Component.literal("Крепость #" + f.id + " «" + f.name + "»: радиус " + (int) f.radius + ", стена " + (int) f.wallMax + ", башен " + f.towers + (neutral ? " (бандитская: враг всем)" : "")
                + ". Гарнизон: /wftroops fort garrison " + f.id + " <тип> <число>"), false);
        return 1;
    }

    private static int list(CommandSourceStack src) {
        if (TroopsMod.FORTS.all().isEmpty()) { src.sendSuccess(() -> Component.literal("Крепостей нет"), false); return 1; }
        for (Forts.Fort f : TroopsMod.FORTS.all()) {
            src.sendSuccess(() -> Component.literal("#" + f.id + " «" + f.name + "» " + (int) f.x + ", " + (int) f.z + " r=" + (int) f.radius + ": стена " + (int) f.wall + "/" + (int) f.wallMax
                    + ", башен " + f.towers + ", гарнизон " + f.garrison + (f.capture > 0 ? ", захват " + (int) (f.capture * 100) + "%" : "") + (f.owner.isEmpty() && f.realm.isEmpty() ? ", ничья" : f.realm.isEmpty() ? "" : ", " + f.realm)), false);
        }
        return TroopsMod.FORTS.all().size();
    }

    private static int garrison(CommandSourceStack src, int id, String type, int n) {
        return TroopsMod.executeMilitaryCommand(src, "military.fort_garrison", Integer.toString(id),
                type + "|" + n, () -> garrisonDirect(src, id, type, n));
    }

    static int garrisonDirect(CommandSourceStack src, int id, String type, int n) {
        if (TroopsMod.campaignFortEngaged(id)) {
            src.sendFailure(Component.literal("Нельзя менять состав гарнизона, пока крепость участвует в кампанийном сражении"));
            return 0;
        }
        Forts.Fort f = TroopsMod.FORTS.get(id);
        TroopDefs.Unit u = TroopsMod.DEFS.units.get(type);
        if (f == null) { src.sendFailure(Component.literal("Нет крепости " + id)); return 0; }
        if (u == null) { src.sendFailure(Component.literal("Нет такого типа: " + type)); return 0; }
        ServerLevel lv = level(src.getServer(), f.dim);
        if (lv == null) return 0;
        String owner = f.owner.isEmpty() ? "fort:" + f.id : f.owner;
        List<TroopEntity> made = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        List<Formations.Slot> slots = Formations.slots(Formations.Type.CIRCLE, n, 1.5);
        List<double[]> pos = Formations.place(slots, f.x, f.z, 0);
        for (int i = 0; i < n; i++) {
            TroopEntity t = TroopsMod.TROOP.get().create(lv);
            if (t == null) continue;
            int x = (int) Math.floor(pos.get(i)[0]), z = (int) Math.floor(pos.get(i)[1]);
            t.moveTo(pos.get(i)[0], lv.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), pos.get(i)[1], 0, 0);
            t.setup(u, owner);
            t.realm = f.realm;
            t.fortId = f.id;
            made.add(t);
            ids.add(t.getUUID().toString());
        }
        if (made.isEmpty()) {
            src.sendFailure(Component.literal("Не удалось создать ни одного бойца гарнизона; состав не изменён."));
            return 0;
        }
        Squads.Squad s = TroopsMod.SQUADS.create(owner, "Гарнизон " + f.name, ids);
        s.realm = f.realm; s.stance = Squads.Stance.HOLD; s.cx = f.x; s.cz = f.z;
        for (TroopEntity t : made) {
            t.setSquadId(s.id);
            if (!lv.addFreshEntity(t)) {
                for (TroopEntity prepared : made) prepared.discard();
                TroopsMod.SQUADS.disband(s.id);
                TroopsMod.save();
                src.sendFailure(Component.literal("Мир отклонил создание гарнизона; подготовленные бойцы и отряд отменены."));
                return 0;
            }
        }
        // Force canonical Character binding before the roster is committed. With wf-people
        // absent, the troop UUID remains durable and characterId is intentionally empty.
        for (TroopEntity troop : made) TroopsMod.syncPerson(troop);
        for (TroopEntity troop : made) {
            TroopsMod.FORTS.registerGarrisonMember(f.id, new Forts.GarrisonMember(
                    troop.getUUID().toString(), troop.characterId, troop.unitId(),
                    troop.moralePct(), (int) Math.round(troop.supplyCombatMultiplier() * 100),
                    troop.getX(), troop.getZ()));
        }
        if (!TroopsMod.saveDurably()) {
            for (TroopEntity troop : made) {
                TroopsMod.LIVE.remove(troop.getUUID().toString());
                troop.discard();
                TroopsMod.FORTS.removeGarrisonMember(f.id, troop.getUUID().toString());
            }
            TroopsMod.SQUADS.disband(s.id);
            throw new IllegalStateException("Не удалось сохранить UUID-состав гарнизона крепости " + f.id);
        }
        String quantity = made.size() == n ? "+" + made.size() : "+" + made.size() + " из " + n;
        src.sendSuccess(() -> Component.literal("Гарнизон «" + f.name + "»: " + quantity + " × " + u.name()), false);
        return made.size();
    }
}
