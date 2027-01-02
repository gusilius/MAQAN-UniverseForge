package dev.worldforge.army.mc;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import dev.worldforge.army.ArmyActions;
import dev.worldforge.army.ArmyEngine;
import dev.worldforge.mod.EditorManager;
import dev.worldforge.mod.MapData;
import dev.worldforge.mod.WorldForgeMod;
import dev.worldforge.war.WarEngine;
import dev.worldforge.war.mc.WarMod;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.server.ServerLifecycleHooks;
import org.slf4j.Logger;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Аддон поверх wf_war: армии, осады, экономика государства и торговые договоры. Типы отрядов из датапаков (wf_army/units.json),
 * состояние - wf_army.json в папке карты. Армии ведут время войн: ArmyEngine ставит себя водителем WarEngine (driver).
 */
@Mod("wf_army")
public class ArmyMod {
    public static final Logger LOGGER = LogUtils.getLogger();
    public static final int STEP = 100, SAVE_EVERY = 6000;
    private static final Map<MapData, ArmyEngine> ARMIES = new ConcurrentHashMap<>();
    /** Исходные JSON типов отрядов: уходят клиенту вместе с состоянием. */
    static volatile List<String> RAW = List.of();
    private static long ticks;
    private static volatile boolean actionPersistenceBlocked;
    /** When true, WorldSim is the sole AI recruitment planner; ArmyEngine keeps movement/war AI. */
    private static volatile boolean worldSimOwnsRecruitment;

    public ArmyMod() {
        ArmyActions.installPersistenceBridge(new ArmyActions.PersistenceBridge() {
            @Override public boolean actionsBlocked() { return ArmyMod.actionsBlocked(); }
            @Override public boolean persist() { return ArmyMod.persistActionMutation(); }
        });
        MinecraftForge.EVENT_BUS.register(this);
        dev.worldforge.mod.api.TreasuryApi.registerProvider("army", new dev.worldforge.mod.api.TreasuryApi.Provider() {
            private ArmyEngine of(String realm) {
                for (MapData m : WorldForgeMod.loadedMaps().values()) if (m.titles != null && m.titles.realms.containsKey(realm)) return armies(m);
                return null;
            }
            @Override public boolean has(String realm) { return of(realm) != null; }
            @Override public double balance(String realm) { ArmyEngine e = of(realm); return e == null ? 0 : e.gold(realm); }
            @Override public void add(String realm, double delta) { if (of(realm) != null) dev.worldforge.mod.api.TreasuryApi.add(realm, delta, "army-provider-compatibility"); }
        });
        ArmyActions.registerArmies(editor -> {
            for (MapData m : WorldForgeMod.loadedMaps().values()) if (EditorManager.editorFor(m) == editor) return armies(m);
            return null;
        });
        dev.worldforge.mod.MapMarkerProviders.register("wf_army", (server, map) -> {
            if (map.titles == null) return List.of();
            List<dev.worldforge.mod.Markers.Marker> markers = new ArrayList<>();
            ArmyEngine engine = armies(map);
            for (dev.worldforge.army.Army army : engine.armies.values()) {
                if (army == null || army.men() <= 0 || army.location <= 0) continue;
                // An army remains visible even when it has no assigned commander or the leader entity is unloaded.
                dev.worldforge.mod.LeaderVisualProviders.Visual leader = army.commanderGlobalId == null
                        || army.commanderGlobalId.isBlank() ? null
                        : dev.worldforge.mod.LeaderVisualProviders.resolve(server, army.commanderGlobalId);
                dev.worldforge.mod.TitleData.Title location = map.titles.get(army.location);
                if (location == null) continue;
                dev.worldforge.mod.Markers.Marker marker = new dev.worldforge.mod.Markers.Marker();
                marker.id = "wf_army:" + map.name + ":" + army.id;
                marker.name = army.name == null || army.name.isBlank() ? "Армия " + army.id : army.name;
                marker.type = "army";
                dev.worldforge.army.Army.FormationKind formationKind = army.formationKind == null
                        ? dev.worldforge.army.Army.FormationKind.ARMY : army.formationKind;
                marker.visualProfile = switch (formationKind) {
                    case SCOUT_PATROL -> "worldforge:army-scout-patrol";
                    case DETACHMENT -> "worldforge:army-detachment";
                    case BATTLE_GROUP -> "worldforge:army-battle-group";
                    case CORPS -> "worldforge:army-corps";
                    default -> "worldforge:army";
                };
                // Reuse the canonical strategic marker and interpolate its position while travelling.
                // map position between the current barony and the next route node.
                marker.x = location.capX;
                marker.z = location.capZ;
                if (army.moving()) {
                    dev.worldforge.mod.TitleData.Title next = map.titles.get(army.path.get(0));
                    if (next != null) {
                        double progress = Math.max(0.0, Math.min(0.999999, army.moveAcc));
                        marker.x = (int) Math.round(location.capX + (next.capX - location.capX) * progress);
                        marker.z = (int) Math.round(location.capZ + (next.capZ - location.capZ) * progress);
                    }
                }
                dev.worldforge.mod.TitleData.Realm realm = map.titles.realms.get(army.realm);
                marker.rgb = realm == null ? location.rgb : realm.rgb;
                String commanderName = army.commander == null || army.commander.isBlank()
                        ? leader == null ? "" : leader.displayName() : army.commander;
                marker.desc = "armyId=" + army.id + ";men=" + army.men()
                        + ";formation=" + formationKind.name()
                        + ";realm=" + (army.realm == null ? "" : army.realm)
                        + ";commander=" + (commanderName == null ? "" : commanderName)
                        + ";commanderId=" + (army.commanderGlobalId == null ? "" : army.commanderGlobalId)
                        + ";leaderEntity=" + (leader == null ? "" : leader.entityUuid())
                        + ";leaderType=" + (leader == null ? "" : leader.entityTypeId())
                        + ";leaderModel=" + (leader == null ? "" : leader.modelProfile())
                        + ";title=" + army.location + ";moving=" + army.moving()
                        + ";nextTitle=" + (army.moving() ? army.path.get(0) : 0)
                        + ";route=" + (army.moving() ? String.join(",", army.path.stream()
                                .map(String::valueOf).toList()) : "")
                        + ";moveProgress=" + (army.moving() ? Math.max(0.0, Math.min(0.999999, army.moveAcc)) : 0.0);
                markers.add(marker);
            }
            return markers;
        });
    }

    /** Read-only strategic engines for cross-module world snapshots; ownership stays in wf-army. */
    public static Collection<ArmyEngine> loadedEngines() {
        return Collections.unmodifiableCollection(new ArrayList<>(ARMIES.values()));
    }

    /** WorldSim plans recruitment from the full settlement/troop catalogs; this disables only
     * ArmyEngine's legacy duplicate recruitment branch, not its war, movement, merge or siege AI. */
    public static void setWorldSimRecruitmentAuthority(boolean enabled) {
        worldSimOwnsRecruitment = enabled;
        for (ArmyEngine engine : ARMIES.values())
            engine.setAutonomousRecruitmentEnabled(!enabled);
    }

    /** Армии карты поверх движка войн; создание ставит их водителем времени войн. */
    public static ArmyEngine armies(MapData m) {
        ArmyEngine engine = ARMIES.computeIfAbsent(m, k -> {
            ArmyEngine a = new ArmyEngine(WarMod.engine(k));
            a.installPersistenceBridge(new ArmyEngine.PersistenceBridge() {
                @Override public boolean actionsBlocked() { return ArmyMod.actionsBlocked(); }
                @Override public boolean persist() { return ArmyMod.persistActionMutation(); }
            });
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server != null) {
                List<String> raw = new ArrayList<>();
                var found = new TreeMap<ResourceLocation, Resource>(server.getResourceManager().listResources("wf_army", rl -> rl.getPath().endsWith(".json")));
                for (Map.Entry<ResourceLocation, Resource> r : found.entrySet()) {
                    try (InputStream in = r.getValue().open()) {
                        String txt = new String(in.readAllBytes(), StandardCharsets.UTF_8);
                        a.loadUnits(txt);
                        raw.add(txt);
                    } catch (Exception ex) { LOGGER.error("wf_army: ошибка в {}: {}", r.getKey(), ex.toString()); }
                }
                RAW = raw;
                Path f = EditorManager.overlayDir(server, k).resolve("wf_army.json");
                try {
                    if (Files.exists(f)) a.fromJson(Files.readString(f));
                } catch (Exception ex) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_army: стратегический файл '{}' повреждён или недоступен; исходник сохранён без перезаписи, все приказы заблокированы: {}",
                            f, ex.toString(), ex);
                }
            }
            return a;
        });
        engine.setAutonomousRecruitmentEnabled(!worldSimOwnsRecruitment);
        return engine;
    }

    /**
     * Synchronously persists every loaded strategic roster. Each map snapshot is atomically
     * replaced; callers that are about to remove physical troops must require true before
     * acknowledging that removal.
     */
    /**
     * Supplies strategic army snapshots to a caller-owned multi-domain world transaction.
     * This deliberately performs no disk writes and does not acknowledge the mutation.
     */
    /** Blocks strategic orders until a failed cross-domain campaign commit is reconciled. */
    public static void blockCampaignPersistence() {
        actionPersistenceBlocked = true;
        LOGGER.error("wf_army: strategic orders blocked after a failed cross-domain campaign transaction");
    }

    public static Map<Path, byte[]> campaignSnapshotFiles(MinecraftServer server) {
        if (server == null || actionsBlocked())
            throw new IllegalStateException("Strategic army state is blocked or the server is unavailable");
        Map<Path, byte[]> snapshots = new LinkedHashMap<>();
        for (Map.Entry<MapData, ArmyEngine> entry : ARMIES.entrySet()) {
            Path target = EditorManager.overlayDir(server, entry.getKey()).resolve("wf_army.json");
            snapshots.put(target, entry.getValue().toJson().getBytes(StandardCharsets.UTF_8));
        }
        // ArmyEngine.toJson migrates any remaining wf_army/1 gold balances into the canonical
        // append-only treasury journal. Make that idempotent migration durable before the batch
        // can remove the legacy balances from the army snapshots.
        if (!WorldForgeMod.saveTreasuryNow(server))
            throw new IllegalStateException("Legacy army treasury migration could not be journaled");
        return snapshots;
    }

    public static boolean persistNow(MinecraftServer server) {
        if (server == null) return false;
        if (actionsBlocked()) {
            LOGGER.error("wf_army: save skipped because the army or political ledger is blocked; existing world files are preserved");
            return false;
        }
        boolean allSaved = true;
        for (Map.Entry<MapData, ArmyEngine> en : ARMIES.entrySet()) {
            Path temp = null;
            try {
                Path dir = EditorManager.overlayDir(server, en.getKey());
                Files.createDirectories(dir);
                Path target = dir.resolve("wf_army.json");
                temp = target.resolveSibling(target.getFileName() + ".action.tmp");
                Files.deleteIfExists(temp);
                Files.writeString(temp, en.getValue().toJson(), StandardCharsets.UTF_8);
                try {
                    Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                            java.nio.file.StandardCopyOption.ATOMIC_MOVE);
                } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
                    Files.move(temp, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
                }
            } catch (Exception ex) {
                allSaved = false;
                LOGGER.error("wf_army: не удалось атомарно сохранить армии карты '{}': {}",
                        en.getKey().name, ex.toString());
            } finally {
                if (temp != null) try { Files.deleteIfExists(temp); } catch (Exception ignored) { }
            }
        }
        // Army snapshot serialization can migrate legacy balances into the shared treasury.
        if (allSaved && !WorldForgeMod.saveTreasuryNow(server)) {
            LOGGER.error("wf_army: strategic roster snapshots were written but the shared treasury snapshot failed");
            allSaved = false;
        }
        return allSaved;
    }

    public static boolean actionsBlocked() {
        return actionPersistenceBlocked || dev.worldforge.war.mc.WarMod.actionsBlocked();
    }

    /** Domain mutations are acknowledged only after treasury and all loaded army snapshots are durable. */
    public static synchronized boolean persistActionMutation() {
        if (actionsBlocked()) return false;
        MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
        if (server == null) return false;
        if (!WorldForgeMod.saveTreasuryNow(server)) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_army: treasury save failed after a strategic command; further army actions are blocked");
            return false;
        }
        if (!persistNow(server)) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_army: army save failed after a strategic command; further army actions are blocked");
            return false;
        }
        if (!dev.worldforge.war.mc.WarMod.persistNow(server)) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_army: political campaign/title checkpoint failed after a strategic command; further army actions are blocked");
            return false;
        }
        return true;
    }

    private static void recoverPendingRecruitments(MinecraftServer server) {
        if (server == null || actionsBlocked()) return;
        boolean changed = false;
        for (Map.Entry<MapData, ArmyEngine> entry : ARMIES.entrySet()) {
            for (String operationId : entry.getValue().pendingRecruitmentIds()) {
                try {
                    entry.getValue().completePendingRecruitment(operationId);
                    changed = true;
                    LOGGER.info("wf_army: recovered pending recruitment {} on map {}",
                            operationId, entry.getKey().name);
                } catch (RuntimeException error) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_army: pending recruitment {} on map {} is blocked for safe reconciliation: {}",
                            operationId, entry.getKey().name, error.toString(), error);
                    return;
                }
            }
        }
        if (changed && !persistActionMutation()) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_army: recovered recruitment state could not be durably checkpointed");
        }
    }

    private static void saveAll(MinecraftServer server) {
        if (!persistNow(server)) LOGGER.error("wf_army: at least one strategic army snapshot was not persisted");
    }

    @SubscribeEvent
    public void onAboutToStart(ServerAboutToStartEvent e) {
        ARMIES.clear();
        ticks = 0;
        actionPersistenceBlocked = false;
    }

    /** Армии создаются при старте, чтобы водитель времени был подключён до первого дня. */
    @SubscribeEvent
    public void onStarted(ServerStartedEvent e) {
        for (MapData m : WorldForgeMod.loadedMaps().values()) if (m.titles != null) armies(m);
        recoverPendingRecruitments(e.getServer());
    }

    @SubscribeEvent
    public void onStopping(ServerStoppingEvent e) {
        saveAll(e.getServer()); // wf-army/1 balances are migrated while snapshots are written
        WorldForgeMod.saveTreasuryNow(e.getServer()); // persist those migrations after the army addon has completed
        ARMIES.clear();
    }

    @SubscribeEvent
    public void onTick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        ticks++;
        try {
            // The strategic AI must distinguish player realms from autonomous realms.
            // Refresh this from actual players in this map; never infer player control
            // from the presence of an army or a temporary test scenario.
            for (MapData map : WorldForgeMod.loadedMaps().values()) {
                if (map == null || map.titles == null) continue;
                ArmyEngine engine = armies(map);
                engine.humans.clear();
                for (net.minecraft.server.level.ServerPlayer player : e.getServer().getPlayerList().getPlayers()) {
                    if (EditorManager.dataFor(player.serverLevel()) != map) continue;
                    var province = map.provinceAt(player.getX(), player.getZ());
                    var realm = province == null ? null : map.titles.realmOf(province);
                    if (realm != null && realm.id != null && !realm.id.isBlank())
                        engine.humans.add(realm.id);
                }
            }
            if (ticks % STEP == 0) for (MapData m : WorldForgeMod.loadedMaps().values()) if (m.titles != null) armies(m);
            if (ticks % SAVE_EVERY == 0) saveAll(e.getServer());
        } catch (Exception ex) { LOGGER.error("wf_army: ошибка тика: {}", ex.toString()); }
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent e) {
        CommandDispatcher<CommandSourceStack> dispatcher = e.getDispatcher();
        com.mojang.brigadier.builder.LiteralArgumentBuilder<CommandSourceStack> admin =
                Commands.literal("admin").requires(source -> source.hasPermission(2));

        admin.then(Commands.literal("create")
                .then(Commands.argument("realm", StringArgumentType.word())
                        .then(Commands.argument("location", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                                .then(Commands.argument("type", StringArgumentType.word())
                                        .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 100000))
                                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                                        .executes(ctx -> createScenarioArmy(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "realm"),
                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "location"),
                                                                StringArgumentType.getString(ctx, "type"),
                                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count"),
                                                                StringArgumentType.getString(ctx, "name")))))))));

        admin.then(Commands.literal("screen").executes(ctx -> adminScreen(ctx.getSource())));
        admin.then(Commands.literal("move")
                .then(Commands.argument("army", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                        .then(Commands.argument("target", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                                .executes(ctx -> adminMoveArmy(ctx.getSource(),
                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "army"),
                                        com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "target"))))));
        admin.then(Commands.literal("add")
                .then(Commands.argument("army", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1))
                        .then(Commands.argument("type", StringArgumentType.word())
                                .then(Commands.argument("count", com.mojang.brigadier.arguments.IntegerArgumentType.integer(1, 100000))
                                        .executes(ctx -> adminAddUnits(ctx.getSource(),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "army"),
                                                StringArgumentType.getString(ctx, "type"),
                                                com.mojang.brigadier.arguments.IntegerArgumentType.getInteger(ctx, "count")))))));

        dispatcher.register(Commands.literal("wfarmy")
                .then(admin)
                .then(Commands.literal("screen")
                        .executes(ctx -> screen(ctx.getSource(), ""))
                        .then(Commands.argument("realm", StringArgumentType.word())
                                .executes(ctx -> screen(ctx.getSource(), StringArgumentType.getString(ctx, "realm")))))
                .then(Commands.literal("save").requires(source -> source.hasPermission(2))
                        .executes(ctx -> persistNow(ctx.getSource().getServer()) ? 1 : 0)));
    }

    private static int createScenarioArmy(CommandSourceStack source, String realm, int location,
                                          String type, int count, String name) {
        if (!source.hasPermission(2)) { source.sendFailure(Component.literal("Нужны права администратора")); return 0; }
        MapData map = EditorManager.dataFor(source.getLevel());
        if (map == null || map.titles == null) { source.sendFailure(Component.literal("На этой карте нет политической карты")); return 0; }
        if (actionPersistenceBlocked) { source.sendFailure(Component.literal("Сохранение армий заблокировано до восстановления")); return 0; }
        try {
            ArmyEngine engine = armies(map);
            if (!engine.types.containsKey(type)) throw new IllegalArgumentException("Неизвестный тип войск: " + type);
            dev.worldforge.army.Army army = engine.createScenarioArmy(realm, location, name, Map.of(type, count));
            if (!persistActionMutation()) {
                actionPersistenceBlocked = true;
                source.sendFailure(Component.literal("Армия создана в памяти, но сохранение не подтверждено; дальнейшие приказы заблокированы"));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Создана армия #" + army.id + " «" + army.name + "», "
                    + army.men() + " бойцов, " + engine.title(army.location) + " (" + realm + ")"), true);
            return 1;
        } catch (RuntimeException failure) {
            source.sendFailure(Component.literal("Не удалось создать армию: " + failure.getMessage()));
            return 0;
        }
    }

    /** Administrator campaign movement uses the same route/path and movement tick as ordinary armies. */
    private static int adminMoveArmy(CommandSourceStack source, int armyId, int target) {
        MapData map = EditorManager.dataFor(source.getLevel());
        if (map == null || map.titles == null || actionsBlocked()) {
            source.sendFailure(Component.literal("Стратегическая карта недоступна или заблокирована"));
            return 0;
        }
        try {
            ArmyEngine engine = armies(map);
            dev.worldforge.army.Army army = engine.army(armyId);
            engine.move(armyId, target, army.realm);
            if (!persistActionMutation()) {
                source.sendFailure(Component.literal("Маршрут назначен, но сохранение не подтверждено; дальнейшие приказы заблокированы"));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("Армия #" + armyId + " движется к " + engine.title(target)), true);
            return 1;
        } catch (RuntimeException failure) {
            source.sendFailure(Component.literal("Не удалось назначить маршрут: " + failure.getMessage()));
            return 0;
        }
    }

    /** Adds a unit category to an existing campaign army without replacing its other categories. */
    private static int adminAddUnits(CommandSourceStack source, int armyId, String type, int count) {
        MapData map = EditorManager.dataFor(source.getLevel());
        if (map == null || map.titles == null || actionsBlocked()) {
            source.sendFailure(Component.literal("Стратегическая карта недоступна или заблокирована"));
            return 0;
        }
        try {
            ArmyEngine engine = armies(map);
            dev.worldforge.army.Army army = engine.army(armyId);
            if (!engine.types.containsKey(type)) throw new IllegalArgumentException("Неизвестный тип войск: " + type);
            if (army.men() > 100_000 - count) throw new IllegalArgumentException("Превышен лимит 100000 бойцов");
            army.add(type, count);
            if (!persistActionMutation()) {
                source.sendFailure(Component.literal("Состав изменён в памяти, но сохранение не подтверждено; дальнейшие приказы заблокированы"));
                return 0;
            }
            source.sendSuccess(() -> Component.literal("В армию #" + armyId + " добавлено " + count + " × " + type), true);
            return 1;
        } catch (RuntimeException failure) {
            source.sendFailure(Component.literal("Не удалось изменить состав: " + failure.getMessage()));
            return 0;
        }
    }

    private static int adminScreen(CommandSourceStack source) {
        if (!source.hasPermission(2)) { source.sendFailure(Component.literal("Нужны права администратора")); return 0; }
        net.minecraft.server.level.ServerPlayer player = source.getPlayer();
        MapData map = EditorManager.dataFor(source.getLevel());
        if (player == null || map == null || map.titles == null) {
            source.sendFailure(Component.literal("Откройте редактор на политической карте")); return 0;
        }
        ArmyEngine engine = armies(map);
        List<Object> realms = new ArrayList<>();
        for (dev.worldforge.mod.TitleData.Realm realm : map.titles.realmList()) {
            if (realm == null || realm.id == null || realm.id.isBlank()) continue;
            Map<String, Object> item = new LinkedHashMap<>(); item.put("id", realm.id); item.put("name", realm.name);
            List<Object> baronies = new ArrayList<>();
            for (int id : engine.baroniesOf(realm.id)) {
                dev.worldforge.mod.TitleData.Title title = map.titles.get(id);
                if (title == null) continue;
                Map<String, Object> place = new LinkedHashMap<>(); place.put("id", id); place.put("name", title.name); baronies.add(place);
            }
            item.put("baronies", baronies); realms.add(item);
        }
        List<Object> units = new ArrayList<>();
        for (dev.worldforge.army.UnitType unit : engine.types.values()) {
            Map<String, Object> item = new LinkedHashMap<>(); item.put("id", unit.id); item.put("name", unit.name); units.add(item);
        }
        Map<String, Object> payload = new LinkedHashMap<>(); payload.put("realms", realms); payload.put("units", units);
        dev.worldforge.mod.WFNet.sendView(player, "wf_army:admin", dev.worldforge.mod.Json.write(payload));
        return 1;
    }

    private static int screen(CommandSourceStack s, String realm) {
        if (actionPersistenceBlocked) {
            s.sendFailure(Component.literal("Стратегические сохранения не прошли проверку. Файлы сохранены без перезаписи; приказы и экран армий заблокированы до сверки."));
            return 0;
        }
        net.minecraft.server.level.ServerPlayer sp = s.getPlayer();
        MapData m = EditorManager.dataFor(s.getLevel());
        if (sp == null) { s.sendFailure(Component.literal("Только для игрока")); return 0; }
        if (m == null || m.titles == null) { s.sendFailure(Component.literal("В этом измерении нет политической карты")); return 0; }
        if (!realm.isEmpty() && m.titles.realms.get(realm) == null) { s.sendFailure(Component.literal("Нет государства " + realm)); return 0; }
        if (realm.isEmpty()) {
            var pr = m.provinceAt(sp.getX(), sp.getZ());
            var re = pr == null ? null : m.titles.realmOf(pr);
            if (re != null) realm = re.id;
        }
        ArmyEngine ar = armies(m);
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("realm", realm);
        p.put("raw", new ArrayList<Object>(RAW));
        p.put("war", ar.war.toJson());
        p.put("army", ar.toJson());
        dev.worldforge.mod.WFNet.sendView(sp, "wf_army:main", dev.worldforge.mod.Json.write(p));
        return 1;
    }
}
