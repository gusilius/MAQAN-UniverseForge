package dev.worldforge.troops.mc;

import dev.worldforge.troops.MusterWorkBudget;
import dev.worldforge.troops.MusterSpawnCursor;
import dev.worldforge.troops.MusterOperationOrder;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.logging.LogUtils;
import dev.worldforge.mod.api.ActionResult;
import dev.worldforge.army.ArmyEngine;
import dev.worldforge.army.mc.ArmyMod;
import dev.worldforge.troops.CampaignBattleCoordinator;
import dev.worldforge.troops.ArmyStaffLedger;
import dev.worldforge.troops.CampaignBattleDecision;
import dev.worldforge.troops.CampaignArmyProjection;
import dev.worldforge.troops.CampaignBattleDeployment;
import dev.worldforge.troops.CampaignBattleField;
import dev.worldforge.troops.CampaignBattleRosterSnapshot;
import dev.worldforge.troops.CampaignBattleSession;
import dev.worldforge.troops.CampaignDeploymentWave;
import dev.worldforge.troops.CampaignVirtualBattle;
import dev.worldforge.troops.CampaignDeathFinalizer;
import dev.worldforge.mod.api.TreasuryApi;
import dev.worldforge.mod.api.WorldForgeApi;
import dev.worldforge.mod.economy.TreasuryLedger;
import dev.worldforge.mod.MapData;
import dev.worldforge.mod.EditorManager;
import dev.worldforge.mod.WFNet;
import dev.worldforge.mod.client.ClientViews;
import dev.worldforge.mod.AtomicFileBatch;
import dev.worldforge.mod.TitleData;
import dev.worldforge.mod.TitleEditor;
import dev.worldforge.mod.WorldForgeMod;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterDevelopment;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterStats;
import dev.worldforge.people.PopulationSimulation;
import dev.worldforge.people.PopulationSimulation.Duty;
import dev.worldforge.people.mc.PeopleMod;
import dev.worldforge.people.mc.ExternalAbilityBridge;
import dev.worldforge.people.mc.ExternalMobAdoptedEvent;
import dev.worldforge.troops.Formations;
import dev.worldforge.troops.FormationSlotAvailability;
import dev.worldforge.troops.CommandDelegation;
import dev.worldforge.troops.Forts;
import dev.worldforge.troops.Muster;
import dev.worldforge.troops.MixedOrders;
import dev.worldforge.troops.Wars;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.ArmyHierarchy;
import dev.worldforge.troops.ArmyRef;
import dev.worldforge.troops.MilitaryDeathLedger;
import dev.worldforge.troops.MilitaryPsychology;
import dev.worldforge.troops.MilitaryMusterLedger;
import dev.worldforge.troops.OperationalSupply;
import dev.worldforge.troops.TroopDefs;
import dev.worldforge.troops.RecruitmentQueue;
import dev.worldforge.troops.RecruitmentEligibility;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.SharedSuggestionProvider;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.fml.event.lifecycle.FMLClientSetupEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;

import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/** wf-troops: физические солдаты и командный режим (клавиша R): выделить мышкой, приказать, держать строй. */
@Mod(TroopsMod.MOD_ID)
public class TroopsMod {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    public static final String MOD_ID = "wf_troops";
    public static final Logger LOGGER = LogUtils.getLogger();
    private static final String PROTO = "4";
    public static final SimpleChannel NET = NetworkRegistry.newSimpleChannel(ResourceLocation.fromNamespaceAndPath(MOD_ID, "main"), () -> PROTO,
            PROTO::equals, PROTO::equals);

    private static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, MOD_ID);
    public static final RegistryObject<EntityType<TroopEntity>> TROOP = ENTITIES.register("troop",
            () -> EntityType.Builder.<TroopEntity>of(TroopEntity::new, MobCategory.MISC).sized(0.6f, 1.95f).clientTrackingRange(12).build(MOD_ID + ":troop"));

    public static volatile TroopDefs DEFS = load(null);
    public static final Squads SQUADS = new Squads();
    public static final ArmyHierarchy HIERARCHY = new ArmyHierarchy();
    /** Shared persistent staff, operations and intelligence dossier for the existing army hierarchy. */
    public static final ArmyStaffLedger STAFF = new ArmyStaffLedger();
    /** Per-squad delegation policy; player-direct remains the default for legacy saves. */
    public static final dev.worldforge.troops.CommandDelegation DELEGATION = new dev.worldforge.troops.CommandDelegation();
    public static final Forts FORTS = new Forts();
    public static final dev.worldforge.troops.CampaignCaptiveLedger CAPTIVES = new dev.worldforge.troops.CampaignCaptiveLedger();
    public static final Map<String, TroopEntity> LIVE = new ConcurrentHashMap<>();
    /** One durable encounter-decision ledger per political map. */
    private static final Map<String, CampaignBattleCoordinator> CAMPAIGN_BATTLES = new ConcurrentHashMap<>();
    /** Durable physical battle sessions, keyed by immutable encounter ID and political map. */
    private static final Map<String, Map<String, CampaignBattleSession>> CAMPAIGN_SESSIONS = new ConcurrentHashMap<>();
    /** Throttles campaign-battle telemetry; sampled outside the per-participant hot loop. */
    private static volatile long nextCampaignMetricsNanos;
    private static final Map<String, ArmyEngine.TacticalBattleBridge> CAMPAIGN_BRIDGES = new ConcurrentHashMap<>();
    private static final Map<String, ArmyEngine.ArmyMovementBridge> CAMPAIGN_MARCH_BRIDGES = new ConcurrentHashMap<>();

    private static void removeLive(String entityId) {
        if (LIVE.remove(entityId) != null)
            dev.worldforge.mod.MaqanPerformanceTelemetry.troopDespawned();
    }

    /**
     * Recreates one canonical garrison body only inside an already FULL-loaded chunk.
     * The durable roster is deliberately retained: it remains the identity/source of truth
     * across unloads, failed entity insertion and process restarts.
     */
    static boolean materializeGarrisonMember(ServerLevel level, Forts.Fort fort,
                                              Forts.GarrisonMember member) {
        if (level == null || fort == null || member == null
                || level.isClientSide || !fort.dim.equals(level.dimension().location().toString()))
            return false;
        final UUID entityUuid;
        try {
            entityUuid = UUID.fromString(member.entityId());
        } catch (IllegalArgumentException invalidUuid) {
            LOGGER.error("wf_troops: invalid canonical garrison entity UUID for fort {}: {}",
                    fort.id, member.entityId());
            return false;
        }
        String entityId = entityUuid.toString();
        if (LIVE.containsKey(entityId) || level.getEntity(entityUuid) != null
                || CAPTIVES.hasEntity(entityId)
                || TRANSITIONS.hasCompletedEntity(entityId))
            return false;
        String characterId = member.characterId();
        if (characterId != null && !characterId.isBlank()) {
            if (TRANSITIONS.isCompleted(characterId, entityId)
                    || TRANSITIONS.get(characterId) != null || DEATHS.get(characterId) != null)
                return false;
            if (ModList.get().isLoaded("wf_people")) {
                try (PersonBinding binding = acquirePersonGlobal(characterId, false)) {
                    // A missing or dead canonical Character is not permission to resurrect a body.
                    if (binding == null || !binding.character().alive
                            || !characterId.equals(binding.character().globalId))
                        return false;
                }
            }
        } else if (ModList.get().isLoaded("wf_people")) {
            return false;
        }

        TroopDefs.Unit unit = DEFS.units.get(member.troopUnitId());
        if (unit == null) {
            LOGGER.error("wf_troops: canonical garrison {} references missing troop type {}",
                    entityId, member.troopUnitId());
            return false;
        }

        double x = member.x(), z = member.z();
        if (!Double.isFinite(x) || !Double.isFinite(z)
                || Math.hypot(x - fort.x, z - fort.z) > fort.radius + 2.0) {
            x = fort.x;
            z = fort.z;
        }
        int blockX = net.minecraft.util.Mth.floor(x);
        int blockZ = net.minecraft.util.Mth.floor(z);
        BlockPos column = new BlockPos(blockX, level.getMinBuildHeight(), blockZ);
        if (!isChunkLoaded(level, column)) return false;
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, blockX, blockZ);
        if (y < level.getMinBuildHeight() || y >= level.getMaxBuildHeight()) return false;

        TroopEntity troop = TROOP.get().create(level);
        if (troop == null) return false;
        troop.setUUID(entityUuid);
        String owner = fort.owner == null || fort.owner.isBlank()
                ? "fort:" + fort.id : fort.owner;
        troop.setup(unit, owner);
        troop.realm = fort.realm == null ? "" : fort.realm;
        troop.fortId = fort.id;
        troop.setCharacterId(characterId);
        troop.setMorale(member.morale());
        troop.moveTo(x + 0.5, y, z + 0.5, 0.0F, 0.0F);
        if (!level.addFreshEntity(troop)) {
            troop.discard();
            return false;
        }
        double readiness = Math.max(0.65, Math.min(1.0, member.supply() / 100.0));
        troop.setSupplyReadiness(readiness, readiness);
        return true;
    }
    /** Durable death outbox; a soldier body is retained until the canonical Character estate is committed. */
    private static final MilitaryDeathLedger DEATHS = new MilitaryDeathLedger();
    /** Durable strategic roster -> physical troop deployment journal. */
    private static final MilitaryMusterLedger MUSTERS = new MilitaryMusterLedger();
    /** Durable training orders; active candidate UUIDs are exclusive across all recruitment buildings. */
    public static final dev.worldforge.troops.RecruitmentQueue RECRUITMENT = new dev.worldforge.troops.RecruitmentQueue();
    /** Loaded stale troop bodies whose strategic return is already durably credited. */
    private static final Map<String, TroopEntity> RETURNED_BODIES_PENDING = new ConcurrentHashMap<>();
    /** Durable outbox for demobilization/desertion; never discard a living Character before acknowledgement. */
    private static final dev.worldforge.troops.MilitaryTransitionLedger TRANSITIONS =
            new dev.worldforge.troops.MilitaryTransitionLedger();
    /** Durable field rations/readiness; ration quantities themselves live in the shared TreasuryLedger. */
    private static final OperationalSupply.Store SUPPLY = new OperationalSupply.Store();
    private static volatile boolean militaryLoadFailed;
    /** Fail-closed guard after a player action cannot durably commit its military snapshot. */
    private static volatile boolean actionPersistenceBlocked;
    private static MinecraftServer server;
    private static int ticks;
    /** EMA of actual server tick intervals; values above 50 ms indicate tick pressure. */
    private static long lastServerTickNanos;
    private static boolean transientRestoreInitialScanDone;
    private static double averageServerTickMillis = 50.0;
    /** One shared muster allowance for every command/recovery operation in the current server tick. */
    private static int musterBudgetTick = Integer.MIN_VALUE;
    private static MusterWorkBudget musterWorkBudget;
    /** Last operation served; rotates the next pass so one large army cannot starve others. */
    private static String lastMusterOperationId = "";
    /**
     * Per-operation scan cursor. If the front of a large muster is waiting on unloaded
     * chunks, later participants must still get a chance to materialize in loaded areas.
     * This is only a performance hint; the durable muster journal remains authoritative.
     */
    private static final Map<String, Integer> MUSTER_SPAWN_CURSORS = new ConcurrentHashMap<>();

    public TroopsMod(net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext context) {
        net.minecraftforge.eventbus.api.IEventBus modEventBus = context.getModEventBus();
        IEventBus bus = modEventBus;
        ENTITIES.register(bus);
        bus.addListener((FMLClientSetupEvent event) -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () -> {
            ClientViews.register("wf_troops:army_staff",
                    dev.worldforge.troops.mc.client.ArmyStaffScreen::open);
            ClientViews.register("wf_troops:mob_catalog",
                    dev.worldforge.troops.mc.client.MobCatalogScreen::open);
            ClientViews.register("wf_troops:recruitment_production",
                    dev.worldforge.troops.mc.client.RecruitmentProductionScreen::open);
        }));
        bus.addListener((EntityAttributeCreationEvent e) -> e.put(TROOP.get(), TroopEntity.attributes().build()));
        bus.addListener((net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent e) -> {
            ExternalMobProfileAdapterRegistry.discoverAdapters();
            ExternalMobProfileAdapterRegistry.register(new EpicFightExternalMobAdapter());
            NET.registerMessage(0, OrderPacket.class, OrderPacket::encode, OrderPacket::decode, OrderPacket::handle);
            NET.registerMessage(1, OrderResultPacket.class, OrderResultPacket::encode,
                    OrderResultPacket::decode, OrderResultPacket::handle);
            NET.registerMessage(2, MobCompatibilityRequestPacket.class,
                    MobCompatibilityRequestPacket::encode, MobCompatibilityRequestPacket::decode,
                    MobCompatibilityRequestPacket::handle);
            NET.registerMessage(3, MobCompatibilityPacket.class,
                    MobCompatibilityPacket::encode, MobCompatibilityPacket::decode,
                    MobCompatibilityPacket::handle);
            NET.registerMessage(4, MobEditorRequestPacket.class,
                    MobEditorRequestPacket::encode, MobEditorRequestPacket::decode,
                    MobEditorRequestPacket::handle);
            NET.registerMessage(5, MobEditorOpenPacket.class,
                    MobEditorOpenPacket::encode, MobEditorOpenPacket::decode,
                    MobEditorOpenPacket::handle);
            NET.registerMessage(6, DirectCombatStatePacket.class,
                    DirectCombatStatePacket::encode, DirectCombatStatePacket::decode,
                    DirectCombatStatePacket::handle);
        });
        MinecraftForge.EVENT_BUS.register(this);
        WorldForgeModSnapshotBridge.register();
        dev.worldforge.mod.MapMarkerProviders.register("wf_troops", TroopsMod::collectStrategicMapMarkers);
    }

    private static final class WorldForgeModSnapshotBridge {
        private static void register() {
            dev.worldforge.mod.WorldForgeSnapshotExporter.registerContributor(TroopsMod::appendAtlasTroops);
        }
    }

    /** Live physical formations projected into the shared political/military map marker stream. */
    private static List<dev.worldforge.mod.Markers.Marker> collectStrategicMapMarkers(MinecraftServer server, MapData map) {
        if (server == null || map == null || map.titles == null) return List.of();
        List<dev.worldforge.mod.Markers.Marker> result = new ArrayList<>();
        for (ServerLevel level : server.getAllLevels()) {
            if (EditorManager.dataFor(level) != map) continue;
            Map<String, List<TroopEntity>> formations = new TreeMap<>();
            for (TroopEntity troop : LIVE.values()) {
                if (troop == null || !troop.isAlive() || troop.level() != level) continue;
                // wf-army owns strategic army symbols; this provider only projects independent garrisons.
                if (troop.armyId > 0) continue;
                String realm = troop.realm == null ? "" : troop.realm;
                String key = realm + "|garrison";
                formations.computeIfAbsent(key, ignored -> new ArrayList<>()).add(troop);
            }
            for (Map.Entry<String, List<TroopEntity>> entry : formations.entrySet()) {
                List<TroopEntity> units = entry.getValue();
                if (units.isEmpty()) continue;
                TroopEntity sample = units.get(0);
                String realmId = sample.realm == null ? "" : sample.realm;
                TitleData.Realm realm = map.titles.realms.get(realmId);
                double x = 0, z = 0;
                int moving = 0;
                Map<String, Integer> composition = new TreeMap<>();
                for (TroopEntity unit : units) {
                    x += unit.getX();
                    z += unit.getZ();
                    if (unit.hasDest) moving++;
                    composition.merge(unit.unitId() == null ? "unknown" : unit.unitId(), 1, Integer::sum);
                }
                x /= units.size();
                z /= units.size();
                dev.worldforge.mod.Markers.Marker marker = new dev.worldforge.mod.Markers.Marker();
                marker.id = "wf_troops:army:" + level.dimension().location() + ":" + entry.getKey().replace('|', ':');
                marker.name = sample.armyId > 0 ? "Армия №" + sample.armyId : "Гарнизон · " + (realm == null ? realmId : realm.name);
                marker.type = "army";
                marker.x = (int) Math.round(x);
                marker.z = (int) Math.round(z);
                marker.rgb = realm == null ? 0xB65B52 : realm.rgb;
                marker.desc = "realm=" + realmId + ";men=" + units.size() + ";moving=" + (moving > 0)
                        + ";heading=" + Math.round(sample.getYRot()) + ";army_id=" + sample.armyId
                        + ";composition=" + composition;
                result.add(marker);
            }
        }
        return List.copyOf(result);
    }

    /** Physical soldiers and army aggregates are exported in the same dimension/block frame as settlements. */
    private static void appendAtlasTroops(MinecraftServer server, ServerLevel level, MapData map, List<Object> features) {
        String dimension=level.dimension().location().toString();
        Map<String,List<TroopEntity>> armies=new LinkedHashMap<>();
        for(TroopEntity troop:LIVE.values()){
            if(troop==null||!troop.isAlive()||troop.level()!=level)continue;
            String realm=troop.realm==null?"":troop.realm;
            int armyId=troop.armyId;
            String groupKey=realm+"|"+(armyId>0?"army:"+armyId:"garrison");
            armies.computeIfAbsent(groupKey,ignored->new ArrayList<>()).add(troop);
            Map<String,String> attrs=new LinkedHashMap<>();
            attrs.put("realm_id",realm);
            attrs.put("army_id",Integer.toString(armyId));
            attrs.put("squad_id",troop.squadId()==null?"":troop.squadId());
            attrs.put("character_id",troop.characterId==null?"":troop.characterId);
            attrs.put("owner_id",troop.ownerId());
            attrs.put("unit_id",troop.unitId());
            attrs.put("morale",Integer.toString(troop.moralePct()));
            attrs.put("health",Double.toString(troop.getHealth()));
            Map<String,Object> feature=new LinkedHashMap<>();
            feature.put("id","worldforge:army-unit:"+dimension+":"+troop.getUUID());
            feature.put("kind","army_unit");
            feature.put("name",troop.unitId()==null||troop.unitId().isBlank()?"Soldier":troop.unitId());
            feature.put("dimension_id",dimension);
            feature.put("x",troop.getX());feature.put("y",troop.getY());feature.put("z",troop.getZ());
            feature.put("realm_id",realm);feature.put("subtype",troop.unitId());
            feature.put("color",0xC65A55);feature.put("attributes",attrs);
            features.add(feature);
        }
        for(Map.Entry<String,List<TroopEntity>> entry:armies.entrySet()){
            List<TroopEntity> units=entry.getValue();
            if(units.isEmpty())continue;
            double x=0,y=0,z=0;
            for(TroopEntity troop:units){x+=troop.getX();y+=troop.getY();z+=troop.getZ();}
            x/=units.size();y/=units.size();z/=units.size();
            TroopEntity sample=units.get(0);
            String realm=sample.realm==null?"":sample.realm;
            Map<String,String> attrs=new LinkedHashMap<>();
            attrs.put("realm_id",realm);attrs.put("army_id",Integer.toString(sample.armyId));
            attrs.put("unit_count",Integer.toString(units.size()));
            attrs.put("composition",units.stream().collect(java.util.stream.Collectors.groupingBy(
                    TroopEntity::unitId,TreeMap::new,java.util.stream.Collectors.counting())).toString());
            Map<String,Object> feature=new LinkedHashMap<>();
            feature.put("id","worldforge:army:"+dimension+":"+entry.getKey().replace('|',':'));
            feature.put("kind","army");feature.put("name",sample.armyId>0?"Army "+sample.armyId:"Garrison · "+realm);
            feature.put("dimension_id",dimension);feature.put("x",x);feature.put("y",y);feature.put("z",z);
            feature.put("realm_id",realm);feature.put("subtype","military_force");
            feature.put("color",0xD95A55);feature.put("attributes",attrs);
            features.add(feature);
        }
    }

    static TroopDefs load(Path override) {
        TroopDefs d = new TroopDefs();
        try (InputStream in = TroopsMod.class.getResourceAsStream("/data/wf_troops/wf_troops/units.json")) {
            if (in != null) d.load(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            if (override != null && Files.exists(override)) d.load(Files.readString(override));      // файл мира дополняет и заменяет типы
        } catch (Exception e) {
            LOGGER.error("units.json: {}", e.toString());
        }
        for (String err : d.validate()) LOGGER.warn("wf-troops: {}", err);
        for (String err : d.validateEntityProducts()) LOGGER.warn("wf-troops production: {}", err);
        return d;
    }

    private static Path dir(MinecraftServer s) { return s.getWorldPath(LevelResource.ROOT).resolve("worldforge"); }

    @SubscribeEvent
    public void started(ServerStartedEvent e) {
        actionPersistenceBlocked = false;
        militaryLoadFailed = false;
        transientRestoreInitialScanDone = false;
        server = e.getServer();
        DEFS = load(dir(server).resolve("wf_troops_units.json"));
        try {
            Path prisonerFile = dir(server).resolve("wf_campaign_captives.json");
            CAPTIVES.fromJson(Files.exists(prisonerFile) ? Files.readString(prisonerFile) : new dev.worldforge.troops.CampaignCaptiveLedger().toJson());
            DEATHS.clear();
            TRANSITIONS.clear();
            MUSTERS.clear();
            RECRUITMENT.clear();
            MUSTER_SPAWN_CURSORS.clear();
            lastMusterOperationId = "";
            musterWorkBudget = null;
            musterBudgetTick = Integer.MIN_VALUE;
            RETURNED_BODIES_PENDING.clear();
            SUPPLY.clear();
            STAFF.clear();
            Path staffFile = dir(server).resolve("wf_army_staff.json");
            if (Files.exists(staffFile)) STAFF.fromJson(Files.readString(staffFile));
            Path f = dir(server).resolve("wf_squads.json");
            if (Files.exists(f)) SQUADS.fromJson(Files.readString(f));
            Path hf = dir(server).resolve("wf_army_hierarchy.json");
            if (Files.exists(hf)) HIERARCHY.fromJson(Files.readString(hf), WorldForgeMod.worldId(), TroopsMod::resolveLegacyArmyMap);
            Path cf = dir(server).resolve("wf_command_delegation.json");
            if (Files.exists(cf)) DELEGATION.fromJson(Files.readString(cf));
            else DELEGATION.clear();
            Path ff = dir(server).resolve("wf_forts.json");
            if (Files.exists(ff)) FORTS.fromJson(Files.readString(ff));
            Path df = dir(server).resolve("wf_military_deaths.json");
            if (Files.exists(df)) DEATHS.fromJson(Files.readString(df));
            Path tf = dir(server).resolve("wf_military_transitions.json");
            if (Files.exists(tf)) TRANSITIONS.fromJson(Files.readString(tf));
            Path mf = dir(server).resolve("wf_military_musters.json");
            if (Files.exists(mf)) MUSTERS.fromJson(Files.readString(mf));
            Path recruitmentFile = dir(server).resolve("wf_recruitment_queue.json");
            if (Files.exists(recruitmentFile)) RECRUITMENT.fromJson(Files.readString(recruitmentFile));
            Path sf = dir(server).resolve("wf_operational_supply.json");
            if (Files.exists(sf)) SUPPLY.fromJson(Files.readString(sf));
            syncArmyHierarchy();
            processPendingDeaths();
            processPendingTransitions();
            reconcileCampaignCaptives();
            installCampaignBattleBridges();
        } catch (Exception ex) {
            militaryLoadFailed = true;
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: military snapshots, death outbox or supply state are corrupt; preserving originals and blocking mutations: {}",
                    ex.toString(), ex);
        }
    }

    @SubscribeEvent
    public void stopping(ServerStoppingEvent e) {
        for (Map.Entry<String, ArmyEngine.TacticalBattleBridge> entry : CAMPAIGN_BRIDGES.entrySet()) {
            MapData map = WorldForgeMod.loadedMaps().get(entry.getKey());
            if (map != null && ModList.get().isLoaded("wf_army"))
                ArmyMod.armies(map).clearTacticalBattleBridge(entry.getValue());
        }
        CAMPAIGN_BRIDGES.clear();
        // Do not retain entity/goal references across integrated-server shutdowns.
        ExternalMobController.clear();
        TroopController.clearFormationPlans();
        save();
        CAMPAIGN_BATTLES.clear();
        CAMPAIGN_SESSIONS.clear();
        LIVE.clear();
        server = null;
    }

    static void save() {
        if (!saveDurably()) LOGGER.error("wf_troops: durable save failed; latest military mutations must not be acknowledged as committed");
    }

    /** Writes all three military snapshots as one staged transaction and restores prior files on failure. */
    /**
     * Commits military state and every dirty political overlay as one crash-recoverable batch.
     * The political province, fort ownership, garrison roster, squad allegiance, captives and
     * battle receipts therefore become durable together or are all rolled back on recovery.
     */
    static boolean saveDurably() {
        if (server == null || militaryLoadFailed) return false;
        Path root = dir(server);
        EditorManager.DirtySnapshot political = null;
        try {
            Map<Path, byte[]> snapshots = new LinkedHashMap<>();
            political = EditorManager.snapshotDirty(server);
            snapshots.putAll(political.files());
            snapshots.put(root.resolve("wf_squads.json"), SQUADS.toJson().getBytes(StandardCharsets.UTF_8));
            // Strategic army rosters share the exact transaction manifest with title ownership,
            // fort/garrison state, captive/death ledgers and campaign receipts.
            if (ModList.get().isLoaded("wf_army"))
                snapshots.putAll(ArmyMod.campaignSnapshotFiles(server));
            if (ModList.get().isLoaded("wf_war"))
                snapshots.putAll(dev.worldforge.war.mc.WarMod.campaignSnapshotFiles(server));
            snapshots.put(root.resolve("wf_army_hierarchy.json"), HIERARCHY.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_command_delegation.json"), DELEGATION.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_forts.json"), FORTS.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_campaign_captives.json"), CAPTIVES.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_military_deaths.json"), DEATHS.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_military_transitions.json"), TRANSITIONS.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_military_musters.json"), MUSTERS.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_recruitment_queue.json"), RECRUITMENT.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_operational_supply.json"), SUPPLY.toJson().getBytes(StandardCharsets.UTF_8));
            snapshots.put(root.resolve("wf_army_staff.json"), STAFF.toJson().getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, CampaignBattleCoordinator> entry : CAMPAIGN_BATTLES.entrySet())
                snapshots.put(root.resolve("wf_campaign_battles_" + safeMapFile(entry.getKey()) + ".json"),
                        entry.getValue().toJson().getBytes(StandardCharsets.UTF_8));
            for (Map.Entry<String, Map<String, CampaignBattleSession>> mapEntry : CAMPAIGN_SESSIONS.entrySet())
                for (Map.Entry<String, CampaignBattleSession> sessionEntry : mapEntry.getValue().entrySet())
                    snapshots.put(root.resolve("wf_campaign_session_" + safeMapFile(mapEntry.getKey())
                                    + "_" + safeSessionFile(sessionEntry.getKey()) + ".json"),
                            sessionEntry.getValue().toJson().getBytes(StandardCharsets.UTF_8));

            AtomicFileBatch.commit(root, snapshots);
            EditorManager.acknowledgeDirtySnapshot(political);
            return true;
        } catch (Exception ex) {
            EditorManager.blockDirtySnapshot(political);
            actionPersistenceBlocked = true;
            if (ModList.get().isLoaded("wf_army")) ArmyMod.blockCampaignPersistence();
            if (ModList.get().isLoaded("wf_war")) dev.worldforge.war.mc.WarMod.blockCampaignPersistence();
            LOGGER.error("wf_troops: atomic political+military+strategic-army+war campaign snapshot failed: {}", ex.toString(), ex);
            return false;
        }
    }

    private static String resolveLegacyArmyMap(ArmyHierarchy.LegacyArmy legacy) {
        if (legacy == null) return null;
        List<MapData> matches = new ArrayList<>();
        for (MapData map : WorldForgeMod.loadedMaps().values()) {
            if (map == null || map.titles == null) continue;
            if (legacy.realm() != null && !legacy.realm().isBlank()
                    && !map.titles.realms.containsKey(legacy.realm())) continue;
            if (ModList.get().isLoaded("wf_army")) {
                ArmyLink.Found candidate = ArmyLink.findOnMap(legacy.armyId(), map.name);
                if (candidate == null || legacy.realm() != null && !legacy.realm().isBlank()
                        && !legacy.realm().equals(candidate.army().realm)) continue;
            } else if (legacy.realm() == null || legacy.realm().isBlank()) {
                continue; // no strategic roster to disambiguate a legacy map-local ID
            }
            matches.add(map);
        }
        return matches.size() == 1 ? matches.get(0).name : null;
    }

    /** Resolves and pins the canonical Character bound to this physical troop UUID. */
    private static PersonBinding findCharacterForTroopEntity(String entityId) {
        if (entityId == null || entityId.isBlank() || !ModList.get().isLoaded("wf_people")) return null;
        var authority = PeopleMod.authority();
        if (authority == null) return null;
        String globalId = authority.globalIdForEntityBinding(entityId);
        if (globalId == null) return null;
        CharacterRegistry owner = authority.registryForGlobal(globalId);
        if (owner == null) return null;
        dev.worldforge.people.CharacterAccessService.Lease lease = owner.access().acquireGlobal(globalId);
        if (lease == null) return null;
        Character person = lease.get();
        if (!globalId.equals(person.globalId)) {
            lease.close();
            return null;
        }
        return new PersonBinding(owner, lease);
    }

    private static ArmyRef armyRef(MapData map, int armyId) {
        if (map == null || WorldForgeMod.worldId() == null || armyId <= 0) return null;
        return new ArmyRef(WorldForgeMod.worldId(), map.name, armyId);
    }

    private static ArmyRef armyRef(ServerLevel level, int armyId) {
        return level == null ? null : armyRef(EditorManager.dataFor(level), armyId);
    }

    /** Reconciles the physical squad projection with the strategic wf-army roster. */
    private static void syncArmyHierarchy() {
        if (server == null) return;
        Set<String> reconciledSquads = new HashSet<>();
        for (TroopEntity troop : LIVE.values()) {
            if (troop == null || !troop.isAlive() || troop.armyId <= 0 || !(troop.level() instanceof ServerLevel troopLevel)) continue;
            MapData map = EditorManager.dataFor(troopLevel);
            ArmyRef ref = armyRef(map, troop.armyId);
            if (ref == null) continue;
            Squads.Squad squad = SQUADS.squadOf(troop.getUUID().toString());
            if (squad == null || !reconciledSquads.add(squad.id)) continue;
            boolean oneStrategicArmy = true;
            for (String memberId : squad.members) {
                TroopEntity member = LIVE.get(memberId);
                if (member == null || !member.isAlive()) continue;
                MapData memberMap = member.level() instanceof ServerLevel memberLevel
                        ? EditorManager.dataFor(memberLevel) : null;
                if (member.armyId != troop.armyId || memberMap == null || !map.name.equals(memberMap.name)) {
                    oneStrategicArmy = false;
                    break;
                }
            }
            if (!oneStrategicArmy) {
                HIERARCHY.unassignSquad(squad.id);
                LOGGER.warn("wf-troops: squad {} contains units from multiple map-scoped strategic armies; hierarchy link withheld", squad.id);
                continue;
            }
            ArmyLink.Found strategic = ArmyLink.find(troop.armyId, troop.realm, map.name);
            String name = strategic == null ? "Армия " + troop.armyId : strategic.army().name;
            String realm = strategic == null ? troop.realm : strategic.army().realm;
            try {
                HIERARCHY.ensureArmy(ref, name, troop.ownerId(), realm);
                if (strategic != null && strategic.army().commanderGlobalId != null
                        && !strategic.army().commanderGlobalId.isBlank())
                    HIERARCHY.appointArmyCommander(ref, strategic.army().commanderGlobalId);
                ArmyHierarchy.Corps assigned = HIERARCHY.corpsForSquad(squad.id);
                if (assigned == null || !assigned.armyRef.equals(ref)) {
                    ArmyHierarchy.Corps corps = HIERARCHY.defaultCorps(ref);
                    HIERARCHY.assignSquad(corps.id, squad.id, SQUADS);
                }
            } catch (RuntimeException ex) {
                LOGGER.warn("wf-troops: hierarchy reconcile failed for army {} on map {}: {}",
                        troop.armyId, map.name, ex.toString());
            }
        }
        HIERARCHY.pruneSquads(SQUADS);
        DELEGATION.prune(SQUADS);
    }

    @SubscribeEvent
    public void onCanonicalExternalNpcCreated(ExternalMobAdoptedEvent event) {
        if (event == null || event.mob() == null || event.mob().level().isClientSide) return;
        Mob mob = event.mob();
        if (event.squadId().isBlank()) {
            // Standalone canonical NPCs receive the same control lease without a fabricated squad.
            net.minecraft.nbt.CompoundTag before = mob.getPersistentData().copy();
            if (!ExternalMobController.adopt(mob, event.ownerUuid(), event.role())
                    || !ExternalMobController.setProfile(mob, event.behaviorProfile())) {
                for (String key : new ArrayList<>(mob.getPersistentData().getAllKeys()))
                    mob.getPersistentData().remove(key);
                mob.getPersistentData().merge(before);
                ExternalMobController.restore(mob);
                event.reject("Не удалось назначить роль и профиль управления одиночному NPC.");
                return;
            }
            event.accept();
            LOGGER.info("wf_troops: standalone canonical Character {} / Mob {} adopted as {} ({})",
                    event.characterGlobalId(), mob.getUUID(), event.role(), event.behaviorProfile());
            return;
        }
        Squads.Squad squad = SQUADS.get(event.squadId());
        if (squad == null || !event.ownerUuid().equals(squad.owner)) {
            event.reject("Отряд не найден или принадлежит другому владельцу: " + event.squadId());
            LOGGER.warn("wf_troops: canonical NPC {} references missing/foreign squad {}; leaving it un-enlisted",
                    mob.getUUID(), event.squadId());
            return;
        }
        net.minecraft.nbt.CompoundTag before = mob.getPersistentData().copy();
        String squadsBefore = SQUADS.toJson();
        if (!ExternalMobController.enlist(mob, event.ownerUuid(), squad.id, event.role())
                || !ExternalMobController.setProfile(mob, event.behaviorProfile())
                || !saveDurably()) {
            SQUADS.fromJson(squadsBefore);
            for (String key : new ArrayList<>(mob.getPersistentData().getAllKeys()))
                mob.getPersistentData().remove(key);
            mob.getPersistentData().merge(before);
            ExternalMobController.restore(mob);
            event.reject("Не удалось сохранить включение NPC в отряд.");
            LOGGER.error("wf_troops: could not durably enlist canonical NPC {} into squad {}",
                    mob.getUUID(), event.squadId());
            return;
        }
        event.accept();
        LOGGER.info("wf_troops: canonical Character {} / Mob {} enlisted into squad {} as {} ({})",
                event.characterGlobalId(), mob.getUUID(), squad.id, event.role(), event.behaviorProfile());
    }

    @SubscribeEvent
    public void join(EntityJoinLevelEvent e) {
        if (e.getLevel().isClientSide) return;
        // External vanilla/mod mobs keep their canonical UUID and NBT roster link.
        // Reattach the command goals immediately when a chunk brings the mob back.
        Entity joined = e.getEntity();
        if (joined instanceof Mob externalMob) {
            ExternalMobController.restore(externalMob);
            String productionProfileId = externalMob.getPersistentData().getString("wf_production_profile");
            TroopDefs.EntityProduct productionProfile = productionProfileId.isBlank()
                    ? null : DEFS.entityProducts.get(productionProfileId);
            if (productionProfile != null) {
                if (ModList.get().isLoaded("wf_people")) {
                    // Chunk reloads must restore the same canonical identity before the
                    // production profile is allowed to affect the physical mob again.
                    if (!ensureProductionCharacter(externalMob, productionProfile)) {
                        LOGGER.warn("wf_troops: canonical Character is not ready for reloaded production mob {}; "
                                + "keeping its persisted identity and retrying on a later production pass",
                                externalMob.getUUID());
                    } else {
                        if (applyProductionCharacterAttributes(externalMob))
                            dev.worldforge.people.mc.MobCharacterAttributes.applyProductionCombatProfile(
                                    externalMob, productionProfile.combatAttributes(), productionProfile.abilities());
                    }
                }
                // Authored values are applied after canonical character projection so
                // the explicit mob profile remains the final source for these attributes.
                applyLiveMobAttributes(externalMob, productionProfile);
                applyEntityProductLoadout(externalMob, productionProfile);
                applyExternalMobProfileExtensions(externalMob, productionProfile);
            }
        }
        // Canonical non-troop members keep their domain identity in the saved squad
        // roster. Rebuild the runtime physical-UUID binding whenever a chunk loads.
        if (joined instanceof ServerPlayer) return;
        if (server != null) {
            for (Squads.Squad squad : SQUADS.executionSquads()) {
                if (squad.transientSelection || squad.finishedTransient) continue;
                if (joined instanceof Mob externalMob) {
                    Squads.MemberRef external = ExternalMobController.memberRefForRoster(externalMob);
                    if (external != null && squad.owner.equals(externalMob.getPersistentData()
                            .getCompound("wf_army_member").getString("owner")))
                        SQUADS.bindRecipient(external, joined.getUUID().toString());
                }
                if (ModList.get().isLoaded("wf_people") && joined instanceof Mob npc) {
                    Squads.MemberRef character = NpcBodyOrders.memberRefForRoster(npc);
                    if (character != null && squad.owner.equals(NpcBodyOrders.rosterOwner(npc)))
                        SQUADS.bindRecipient(character, joined.getUUID().toString());
                }
                if (ModList.get().isLoaded("wf_settle") && joined instanceof dev.worldforge.settle.mc.WFWorker worker) {
                    Squads.MemberRef resident = WorkerControl.memberRefForRoster(worker);
                    if (resident != null && squad.owner.equals(WorkerControl.rosterOwner(worker)))
                        SQUADS.bindRecipient(resident, joined.getUUID().toString());
                }
            }
        }
        if (!(joined instanceof TroopEntity troop)) {
            restoreLoadedTransientBattleGroups();
            return;
        }
        String entityId = troop.getUUID().toString();

        if (CAPTIVES.hasEntity(entityId)) {
            removeLive(entityId);
            SQUADS.remove(entityId);
            troop.discard();
            return;
        }

        if (TRANSITIONS.hasCompletedEntity(entityId)) {
            removeLive(entityId);
            SQUADS.remove(entityId);
            RETURNED_BODIES_PENDING.remove(entityId);
            troop.discard();
            return; // Terminal physical-body receipt is authoritative even when NBT lost CharacterId.
        }

        // Death is terminal even when a later army-roster receipt also exists.
        if (ModList.get().isLoaded("wf_people")
                && troop.characterId != null && !troop.characterId.isBlank()) {
            try (PersonBinding existing = acquirePersonGlobal(troop.characterId)) {
                if (existing != null && !existing.character().alive) {
                removeLive(entityId);
                SQUADS.remove(entityId);
                troop.discard();
                return;
                }
            }
        }

        if (troop.characterId != null && !troop.characterId.isBlank()
                && TRANSITIONS.isCompleted(troop.characterId, entityId)) {
            removeLive(entityId);
            SQUADS.remove(entityId);
            troop.discard();
            return; // A committed non-lethal transition owns this exact physical body forever.
        }

        String transitionCharacterId = troop.characterId == null ? "" : troop.characterId;
        if (transitionCharacterId.isBlank() && ModList.get().isLoaded("wf_people")) {
            try (PersonBinding existingBinding = findCharacterForTroopEntity(entityId)) {
                if (existingBinding != null) transitionCharacterId = existingBinding.character().globalId;
            }
        }
        var pendingTransition = transitionCharacterId.isBlank() ? null : TRANSITIONS.get(transitionCharacterId);
        if (pendingTransition != null && pendingTransition.troopEntityId().equals(entityId)) {
            troop.setInvulnerable(true);
            if (pendingTransition.kind() == dev.worldforge.troops.MilitaryTransitionLedger.Kind.STRATEGIC_RETURN)
                completeStrategicReturnTransition(pendingTransition, troop);
            return; // Resolve the durable outbox before any roster-return shortcut can discard this body.
        }

        if (hasStrategicReturnReceipt(troop)) {
            troop.setInvulnerable(true);
            if (releaseBodyDurably(troop)) troop.discard();
            else RETURNED_BODIES_PENDING.put(entityId, troop);
            return; // The strategic roster receipt is authoritative after a return operation.
        }

        MilitaryMusterLedger.Match musterMatch = MUSTERS.findSpawn(entityId);
        if (musterMatch != null) {
            MilitaryMusterLedger.Operation operation = musterMatch.operation();
            MilitaryMusterLedger.Spawn spawn = musterMatch.spawn();
            MapData physicalMap = e.getLevel() instanceof ServerLevel serverLevel
                    ? EditorManager.dataFor(serverLevel) : null;
            boolean exactPhysicalPlan = physicalMap != null && physicalMap.name.equals(operation.mapId())
                    && e.getLevel().dimension().location().toString().equals(spawn.dimension())
                    && troop.armyId == operation.armyId()
                    && operation.realm().equals(troop.realm)
                    && spawn.unitId().equals(troop.unitId());
            if (troop.deploymentOperationId == null || troop.deploymentOperationId.isBlank()) {
                if (!exactPhysicalPlan) {
                    troop.setInvulnerable(true);
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: entity {} cannot be adopted by muster operation {}: physical identity differs",
                            entityId, operation.id());
                    return;
                }
                troop.deploymentOperationId = operation.id();
            }
            if (!operation.id().equals(troop.deploymentOperationId)) {
                troop.setInvulnerable(true);
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: entity {} conflicts with durable muster operation {}",
                        entityId, musterMatch.operation().id());
                return;
            }
            if (troop.strategicUnitId == null || troop.strategicUnitId.isBlank()) {
                if (!musterMatch.spawn().strategicUnitId().isBlank())
                    troop.strategicUnitId = musterMatch.spawn().strategicUnitId();
            } else if (!musterMatch.spawn().strategicUnitId().equals(troop.strategicUnitId)) {
                troop.setInvulnerable(true);
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: entity {} strategic source differs from its muster receipt", entityId);
                return;
            }
            String expectedCharacter = musterMatch.spawn().characterGlobalId();
            if (!expectedCharacter.isBlank()) {
                if (troop.characterId == null || troop.characterId.isBlank())
                    troop.setCharacterId(expectedCharacter);
                else if (!expectedCharacter.equals(troop.characterId)) {
                    troop.setInvulnerable(true);
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: entity {} Character identity differs from its muster receipt", entityId);
                    return;
                }
            }
        }

        MilitaryDeathLedger.Pending pending = troop.characterId == null || troop.characterId.isBlank()
                ? null : DEATHS.get(troop.characterId);
        if (pending != null && pending.troopEntityId().equals(entityId)) {
            troop.setInvulnerable(true);
            completePendingDeath(pending, true);
            return;
        }

        LIVE.put(entityId, troop);
        dev.worldforge.mod.MaqanPerformanceTelemetry.troopSpawned();
        if (!troop.deferCharacterBinding) syncPerson(troop);
        if (SQUADS.squadOf(entityId) == null) {
            Squads.Squad squad = SQUADS.create(troop.ownerId(), null, List.of(entityId));
            squad.realm = troop.realm;
            squad.cx = troop.getX();
            squad.cz = troop.getZ();
            troop.setSquadId(squad.id);
        } else {
            troop.setSquadId(SQUADS.squadOf(entityId).id);
        }
        applySupplyReadiness(troop);
        // A physical soldier may have been unloaded while its strategic army kept
        // advancing. Re-attach it to the army's current route immediately on load;
        // no chunk is force-loaded and no replacement entity is created.
        resumePhysicalArmyMarch(troop);
        restoreLoadedTransientBattleGroups();
    }

    private static void reconcileLoadedRosterBindings() {
        if (server == null) return;
        for (ServerLevel level : server.getAllLevels()) {
            for (Entity entity : level.getAllEntities()) {
                if (!(entity instanceof Mob mob) || mob.isRemoved() || !mob.isAlive()) continue;
                if (mob instanceof TroopEntity) continue;
                Squads.MemberRef external = ExternalMobController.memberRefForRoster(mob);
                if (external != null) {
                    Squads.Squad canonical = SQUADS.memberSquadOf(external);
                    if (canonical != null && canonical.owner.equals(mob.getPersistentData()
                            .getCompound("wf_army_member").getString("owner")))
                        SQUADS.bindRecipient(external, mob.getUUID().toString());
                }
                if (ModList.get().isLoaded("wf_people")) {
                    Squads.MemberRef character = NpcBodyOrders.memberRefForRoster(mob);
                    if (character != null && SQUADS.memberSquadOf(character) != null
                            && SQUADS.memberSquadOf(character).owner.equals(NpcBodyOrders.rosterOwner(mob)))
                        SQUADS.bindRecipient(character, mob.getUUID().toString());
                }
                if (ModList.get().isLoaded("wf_settle") && mob instanceof dev.worldforge.settle.mc.WFWorker worker) {
                    Squads.MemberRef resident = WorkerControl.memberRefForRoster(worker);
                    if (resident != null && SQUADS.memberSquadOf(resident) != null
                            && SQUADS.memberSquadOf(resident).owner.equals(WorkerControl.rosterOwner(worker)))
                        SQUADS.bindRecipient(resident, worker.getUUID().toString());
                }
            }
        }
    }

    private static void restoreLoadedTransientBattleGroups() {
        if (server == null || !SQUADS.hasPendingTransientLayouts()) return;
        SQUADS.restorePendingTransientGroups(member -> {
            String physicalId;
            if (member.kind() == Squads.MemberKind.TROOP) {
                TroopEntity troop = LIVE.get(member.id());
                return troop != null && troop.isAlive() && !troop.isRemoved() ? member.id() : "";
            }
            Squads.Squad canonical = SQUADS.memberSquadOf(member);
            if (canonical == null) return "";
            physicalId = SQUADS.recipientEntityId(canonical, member);
            if (physicalId == null || physicalId.isBlank()) return "";
            java.util.UUID uuid;
            try { uuid = java.util.UUID.fromString(physicalId); }
            catch (IllegalArgumentException invalid) { return ""; }
            for (ServerLevel level : server.getAllLevels()) {
                Entity entity = level.getEntity(uuid);
                if (entity instanceof net.minecraft.world.entity.LivingEntity living
                        && living.isAlive() && !living.isRemoved()) return physicalId;
            }
            return "";
        });
    }

    private static void resumePhysicalArmyMarch(TroopEntity troop) {
        if (troop == null || troop.armyId <= 0 || troop.engage == TroopEntity.Engage.FULL
                || !(troop.level() instanceof ServerLevel level)) return;
        MapData map = EditorManager.dataFor(level);
        if (map == null || map.titles == null) return;
        ArmyEngine engine = ArmyMod.armies(map);
        dev.worldforge.army.Army army = engine.armies.get(troop.armyId);
        if (army == null || army.men() <= 0 || !Objects.equals(army.realm, troop.realm)) return;
        int target = army.moving() ? army.path.get(0) : army.location;
        orderPhysicalArmyMarch(map, army.id, army.realm, target);
    }

    private record PersonBinding(CharacterRegistry registry,
                                 dev.worldforge.people.CharacterAccessService.Lease lease)
            implements AutoCloseable {
        Character character() { return lease.get(); }
        @Override public void close() { lease.close(); }
    }

    private static PersonBinding acquirePersonGlobal(String globalId) {
        return acquirePersonGlobal(globalId, true);
    }

    /** Death recovery must also resolve an already-dead Character so it can finish its estate receipt. */
    private static PersonBinding acquirePersonGlobal(String globalId, boolean requireAlive) {
        if (globalId == null || globalId.isBlank() || !ModList.get().isLoaded("wf_people")) return null;
        var authority = PeopleMod.authority();
        if (authority == null) return null;
        CharacterRegistry owner = authority.registryForGlobal(globalId);
        if (owner == null) return null;
        var lease = owner.access().acquireGlobal(globalId);
        if (lease == null) return null;
        Character person = lease.get();
        if ((requireAlive && !person.alive) || !globalId.equals(person.globalId)) {
            lease.close();
            return null;
        }
        return new PersonBinding(owner, lease);
    }

    /** Resolves a physical soldier to its canonical UUID and pins that Character for the caller's scope. */
    private static PersonBinding bindPerson(TroopEntity troop, boolean create) {
        if (troop == null || troop.level().isClientSide || !ModList.get().isLoaded("wf_people")) return null;
        var authority = PeopleMod.authority();
        if (authority == null) return null;
        if (troop.characterId == null || troop.characterId.isBlank()) {
            PersonBinding previouslyBound = findCharacterForTroopEntity(troop.getUUID().toString());
            if (previouslyBound != null) {
                try { troop.setCharacterId(previouslyBound.character().globalId); }
                finally { previouslyBound.close(); }
            }
        }
        boolean hasIdentity = troop.characterId != null && !troop.characterId.isBlank();
        CharacterRegistry ownerRegistry = null;
        dev.worldforge.people.CharacterAccessService.Lease lease = null;
        if (hasIdentity) {
            ownerRegistry = authority.registryForGlobal(troop.characterId);
            if (ownerRegistry != null) lease = ownerRegistry.access().acquireGlobal(troop.characterId);
            // Backward compatibility: old troop NBT may contain a map-local cN identifier.
            if (lease == null) {
                for (MapData map : WorldForgeMod.loadedMaps().values()) {
                    CharacterRegistry candidate = PeopleMod.registry(map);
                    if (candidate == null) continue;
                    lease = candidate.access().acquire(troop.characterId);
                    if (lease != null) { ownerRegistry = candidate; break; }
                }
            }
            if (lease == null) return null;
            Character person = lease.get();
            if (!person.alive) { lease.close(); return null; }
            troop.setCharacterId(person.globalId);
            if (!authority.bindEntity(person.globalId, "troop", troop.getUUID().toString())) {
                lease.close();
                return null;
            }
            return new PersonBinding(ownerRegistry, lease);
        }
        if (!create) return null;
        for (MapData map : WorldForgeMod.loadedMaps().values()) {
            if (map.titles == null) continue;
            TitleData.Realm realm = troop.realm == null || troop.realm.isBlank() ? null : map.titles.realms.get(troop.realm);
            if (realm == null && (troop.realm == null || troop.realm.isBlank()) && troop.level() instanceof ServerLevel level) {
                TitleData.Title province = map.provinceAt(troop.getBlockX(), troop.getBlockZ());
                realm = province == null ? null : map.titles.realmOf(province);
                if (realm != null) troop.realm = realm.id;
            }
            if (realm == null) continue;
            CharacterRegistry registry = PeopleMod.registry(map);
            if (registry == null) continue;
            String culture = realm.props == null || realm.props.get("culture") == null ? "" : String.valueOf(realm.props.get("culture"));
            String name = troop.def() == null ? troop.unitId() : troop.def().name();
            Character created = registry.create(name + " " + troop.getUUID().toString().substring(0, 4),
                    "", culture, "m", PeopleMod.YEAR - 20);
            troop.setCharacterId(created.globalId);
            lease = registry.access().acquireGlobal(created.globalId);
            if (lease == null) return null;
            if (!authority.bindEntity(created.globalId, "troop", troop.getUUID().toString())) {
                lease.close();
                return null;
            }
            return new PersonBinding(registry, lease);
        }
        return null;
    }

    /**
     * Gives a produced external Mob one canonical world Character. The entity UUID is the
     * recovery key: an existing authority binding is recovered before allocating anything,
     * and a persisted global ID is never silently replaced when its partition is unavailable.
     */
    private static boolean ensureProductionCharacter(Mob mob, TroopDefs.EntityProduct product) {
        if (mob == null || mob.level().isClientSide || !ModList.get().isLoaded("wf_people")) return false;
        var authority = PeopleMod.authority();
        if (authority == null || !PeopleMod.identityPartitionsReady()) return false;

        var data = mob.getPersistentData();
        String entityUuid = mob.getUUID().toString();
        String globalId = data.getString("wf_character_global_id");
        if (globalId == null || globalId.isBlank()) {
            globalId = authority.globalIdForEntityBinding(entityUuid);
            if (globalId != null && !globalId.isBlank())
                data.putString("wf_character_global_id", globalId);
        }

        if (globalId != null && !globalId.isBlank()) {
            var lease = authority.acquireGlobal(globalId);
            if (lease == null) return false; // Wait for the canonical partition; never mint a replacement.
            try {
                if (!lease.get().alive || !globalId.equals(lease.get().globalId)) return false;
                String bound = authority.globalIdForEntityBinding(entityUuid);
                if (bound != null && !bound.equals(globalId)) return false;
                if (!authority.bindEntity(globalId, "external_mob", entityUuid)) return false;
                data.putString("wf_character_global_id", globalId);
                return applyProductionCharacterProfile(globalId,
                        DEFS.entityProducts.get(data.getString("wf_production_profile")));
            } finally {
                lease.close();
            }
        }

        // Prefer the political map partition that owns this physical location. Vanilla and
        // non-map dimensions use the canonical world partition as a compatibility fallback.
        CharacterRegistry registry = null;
        String culture = "";
        for (MapData map : WorldForgeMod.loadedMaps().values()) {
            if (map == null || map.titles == null) continue;
            TitleData.Title province = map.provinceAt(mob.getBlockX(), mob.getBlockZ());
            TitleData.Realm realm = province == null ? null : map.titles.realmOf(province);
            if (realm == null) continue;
            registry = PeopleMod.registry(map);
            if (registry == null) return false; // Corrupt map identity data must fail closed.
            if (realm.props != null && realm.props.get("culture") != null)
                culture = String.valueOf(realm.props.get("culture"));
            break;
        }
        if (registry == null) registry = PeopleMod.worldRegistry();
        if (registry == null) return false;
        String typeId = String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(mob.getType()));
        String productName = product == null ? "" : product.name();
        String label = productName.isBlank() ? typeId : productName.trim();
        String suffix = entityUuid.substring(0, 8);
        dev.worldforge.people.Character created;
        try {
            created = registry.create(label + " " + suffix, "", culture, "m", PeopleMod.YEAR - 20);
        } catch (RuntimeException creationFailure) {
            LOGGER.error("wf_troops: cannot create canonical Character for production entity {}", entityUuid,
                    creationFailure);
            return false;
        }
        if (created == null || created.globalId == null || created.globalId.isBlank()) return false;
        if (!authority.bindEntity(created.globalId, "external_mob", entityUuid)) {
            LOGGER.error("wf_troops: canonical Character {} could not claim production entity {}",
                    created.globalId, entityUuid);
            return false;
        }
        data.putString("wf_character_global_id", created.globalId);
        return applyProductionCharacterProfile(created.globalId, product);

    }

    /** Projects the canonical personal sheet onto the same physical Mob without replacing its native AI. */
    private static boolean applyProductionCharacterAttributes(Mob mob) {
        if (mob == null || mob.level().isClientSide || !ModList.get().isLoaded("wf_people")) return false;
        var authority = PeopleMod.authority();
        String globalId = mob.getPersistentData().getString("wf_character_global_id");
        var lease = authority == null || globalId.isBlank() ? null : authority.acquireGlobal(globalId);
        if (lease == null) return false;
        try {
            if (!lease.get().alive || !globalId.equals(lease.get().globalId)) return false;
            dev.worldforge.people.mc.MobCharacterAttributes.applyCanonicalCharacter(mob, lease.get());
            return true;
        } finally {
            lease.close();
        }
    }

    private static boolean applyProductionCharacterProfile(String globalId, TroopDefs.EntityProduct product) {
        if (product == null) return true;
        String signature = product.id() + "|" + product.characterProfession() + "|"
                + product.characterTraits().stream().sorted().toList() + "|" + new TreeMap<>(product.characterSkills()) + "|" + new TreeMap<>(product.characterTemperament())
                + "|" + new TreeMap<>(product.characterDrives());
        var authority = PeopleMod.authority();
        var lease = authority == null ? null : authority.acquireGlobal(globalId);
        if (lease == null) return false;
        try {
            var character = lease.get();
            var data = character.props;
            if (signature.equals(data.get("production.character_profile"))) return true;
            Set<String> combinedTraits = new java.util.LinkedHashSet<>(CharacterStats.traits(character));
            combinedTraits.addAll(product.characterTraits());
            if (!CharacterStats.compatibleTraits(combinedTraits))
                throw new IllegalArgumentException("Unknown or conflicting Character traits in " + product.id());
            Map<String, CharacterDevelopment.Temperament> temperament = new LinkedHashMap<>();
            for (var facet : product.characterTemperament().entrySet())
                temperament.put(facet.getKey(), CharacterDevelopment.Temperament.valueOf(
                        facet.getKey().toUpperCase(java.util.Locale.ROOT)));
            Map<String, CharacterDevelopment.Drive> drives = new LinkedHashMap<>();
            for (var drive : product.characterDrives().entrySet())
                drives.put(drive.getKey(), CharacterDevelopment.Drive.valueOf(
                        drive.getKey().toUpperCase(java.util.Locale.ROOT)));
            if (!product.characterProfession().isBlank()) {
                var definition = PeopleMod.PROFESSIONS == null ? null
                        : PeopleMod.PROFESSIONS.get(product.characterProfession());
                if (definition == null)
                    throw new IllegalArgumentException("Unknown Character profession: " + product.characterProfession());
                for (var requirement : definition.requiredSkills.entrySet()) {
                    int rank = product.characterSkills().getOrDefault(requirement.getKey(),
                            PopulationSimulation.skillRank(character, requirement.getKey()));
                    if (rank < requirement.getValue())
                        throw new IllegalArgumentException("Character profession " + definition.id
                                + " requires " + requirement.getKey() + " rank " + requirement.getValue());
                }
            }
            try (var ignored = CharacterRegistry.beginMutationBatch()) {
                for (var skill : product.characterSkills().entrySet())
                    PopulationSimulation.setSkillRank(character, skill.getKey(), skill.getValue());
                if (!product.characterProfession().isBlank())
                    PopulationSimulation.assignProfession(character, PeopleMod.PROFESSIONS,
                            product.characterProfession(), PeopleMod.YEAR);
                for (String trait : product.characterTraits())
                    if (!CharacterStats.traits(character).contains(trait)) CharacterStats.addTrait(character, trait);
                temperament.forEach((key, facet) ->
                        CharacterDevelopment.setTemperament(character, facet, product.characterTemperament().get(key)));
                drives.forEach((key, drive) ->
                        CharacterDevelopment.setDrive(character, drive, product.characterDrives().get(key)));
                data.put("production.character_profile", signature);
                CharacterRegistry.recordCharacterMutation(character);
            }
            return true;
        } catch (RuntimeException invalidProfile) {
            LOGGER.error("wf_troops: invalid personal profile {} for Character {}", product.id(), globalId, invalidProfile);
            return false;
        } finally {
            lease.close();
        }
    }

    /** Reassigns an existing settlement Character to a physical soldier without allocating a new identity. */
    /**
     * Read-only canonical military export for WorldSim. wf-troops remains the owner of
     * physical troops, command hierarchy, readiness, equipment and durable military ledgers.
     */
    public static String worldSnapshotJson() {
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("schema", "wf-troops-world-snapshot/1");
        Map<String, Object> units = new TreeMap<>();
        for (var entry : DEFS.units.entrySet()) {
            var unit = entry.getValue();
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", unit.id()); row.put("name", unit.name()); row.put("role", unit.role());
            row.put("hp", unit.hp()); row.put("damage", unit.dmg()); row.put("range", unit.range());
            row.put("speed", unit.speed()); row.put("armor", unit.armor()); row.put("sight", unit.sight());
            row.put("cost", unit.cost()); row.put("upkeep", unit.upkeep());
            row.put("weapon", unit.weapon()); row.put("head", unit.head()); row.put("chest", unit.chest());
            row.put("legs", unit.legs()); row.put("feet", unit.feet()); row.put("aura", unit.aura());
            row.put("heal", unit.heal()); row.put("siege", unit.siege()); row.put("description", unit.desc());
            units.put(entry.getKey(), row);
        }
        root.put("unit_definitions", units); root.put("army_type_map", DEFS.armyTypes());
        root.put("recruitment_buildings", DEFS.recruitmentBuildings);
        root.put("recruitment_costs", DEFS.recruitmentCosts);
        root.put("squad_registry", dev.worldforge.mod.Json.parse(SQUADS.toJson()));
        root.put("army_hierarchy", dev.worldforge.mod.Json.parse(HIERARCHY.toJson()));
        root.put("operational_supply", dev.worldforge.mod.Json.parse(SUPPLY.toJson()));
        root.put("military_death_outbox", dev.worldforge.mod.Json.parse(DEATHS.toJson()));
        root.put("military_muster_ledger", dev.worldforge.mod.Json.parse(MUSTERS.toJson()));
        root.put("military_transition_ledger", dev.worldforge.mod.Json.parse(TRANSITIONS.toJson()));

        List<Object> squads = new ArrayList<>();
        List<Squads.Squad> orderedSquads = new ArrayList<>(SQUADS.all());
        orderedSquads.sort(Comparator.comparing(squad -> squad.id));
        for (Squads.Squad squad : orderedSquads) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", squad.id); row.put("name", squad.name); row.put("owner", squad.owner);
            row.put("realm", squad.realm); row.put("members", List.copyOf(squad.members));
            row.put("formation", squad.formation.name()); row.put("stance", squad.stance.name());
            row.put("leader_character_id", squad.leaderCharacterId); row.put("leader_hero", squad.leaderHero);
            row.put("leadership_rank", squad.leadershipRank); row.put("initial", squad.initial);
            row.put("morale", squad.morale); row.put("routed", squad.routed);
            row.put("center", List.of(finiteSnapshot(squad.cx), finiteSnapshot(squad.cz), finiteSnapshot(squad.yaw)));
            List<Object> orders = new ArrayList<>();
            for (Squads.Order order : squad.queue) {
                Map<String, Object> item = new LinkedHashMap<>();
                item.put("kind", order.kind().name()); item.put("x", order.x());
                if (order.hasAltitude()) item.put("y", order.y());
                item.put("z", order.z()); item.put("target", order.target()); orders.add(item);
            }
            row.put("orders", orders); squads.add(row);
        }
        root.put("squads", squads);

        List<Object> liveTroops = new ArrayList<>();
        List<TroopEntity> orderedTroops = new ArrayList<>(LIVE.values());
        orderedTroops.sort(Comparator.comparing(troop -> troop.getUUID().toString()));
        for (TroopEntity troop : orderedTroops) {
            if (troop == null || !troop.isAlive() || troop.level().isClientSide) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity_id", troop.getUUID().toString()); row.put("character_id", troop.characterId);
            row.put("unit_id", troop.unitId()); row.put("strategic_unit_id", troop.strategicUnitId);
            row.put("realm_id", troop.realm); row.put("army_id", troop.armyId); row.put("fort_id", troop.fortId);
            row.put("owner_id", troop.ownerId()); row.put("squad_id", troop.squadId());
            row.put("deployment_operation_id", troop.deploymentOperationId);
            row.put("dimension", troop.level().dimension().location().toString());
            row.put("x", troop.getX()); row.put("y", troop.getY()); row.put("z", troop.getZ());
            row.put("health", troop.getHealth()); row.put("max_health", troop.getMaxHealth());
            row.put("morale", troop.moralePct()); row.put("combat_xp", troop.combatXp());
            row.put("veteran_rank", troop.veteranRank()); row.put("damage_multiplier", troop.dmgMult);
            row.put("injury_combat_multiplier", injuryCombatMultiplier(troop));
            row.put("supply_combat_multiplier", troop.supplyCombatMultiplier());
            row.put("supply_movement_multiplier", troop.supplyMovementMultiplier());
            Map<String, Object> equipment = new LinkedHashMap<>();
            for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
                net.minecraft.world.item.ItemStack stack = troop.getItemBySlot(slot);
                if (stack.isEmpty()) continue;
                Map<String, Object> item = new LinkedHashMap<>();
                var key = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(stack.getItem());
                item.put("item_id", key == null ? "" : key.toString());
                item.put("count", stack.getCount()); item.put("damage", stack.getDamageValue());
                item.put("max_damage", stack.getMaxDamage()); equipment.put(slot.getName(), item);
            }
            row.put("equipment", equipment);
            liveTroops.add(row);
        }
        root.put("live_troops", liveTroops);
        return dev.worldforge.mod.Json.write(root);
    }

    private static double finiteSnapshot(double value) { return Double.isFinite(value) ? value : 0.0; }

    public static boolean assignExistingCharacter(TroopEntity troop, String characterId) {
        if (troop == null || troop.level().isClientSide || characterId == null || characterId.isBlank()
                || !ModList.get().isLoaded("wf_people")) return false;
        if (!troop.deferCharacterBinding && troop.characterId != null && !troop.characterId.isBlank()
                && !troop.characterId.equals(characterId)) return false;
        if (!troop.deferCharacterBinding && (troop.characterId == null || troop.characterId.isBlank())) return false;
        String previousId = troop.characterId;
        troop.setCharacterId(characterId);
        try (PersonBinding binding = bindPerson(troop, false)) {
            if (binding == null) { troop.setCharacterId(previousId); return false; }
            Character person = binding.character();
            boolean workerDuty = PopulationSimulation.hasDuty(person, Duty.WORKER);
            // Preserve the civilian profession for every recruit, including non-worker specialists.
            boolean hadSavedProfession = person.props.containsKey("population.pre_military_profession");
            if (!hadSavedProfession) person.props.put("population.pre_military_profession",
                    PopulationSimulation.profession(person));
            if (workerDuty) {
                if (!ModList.get().isLoaded("wf_settle")
                        || !dev.worldforge.settle.mc.SettleMod.detachWorkerForMilitary(person.globalId)) {
                    binding.registry().unbindEntity(person.id, "troop", troop.getUUID().toString());
                    troop.characterId = previousId;
                    if (!hadSavedProfession) person.props.remove("population.pre_military_profession");
                    return false;
                }
                binding.registry().setDuty(person.id, Duty.WORKER, false, PeopleMod.YEAR);
            }
            binding.registry().setDuty(person.id, Duty.SOLDIER, true, PeopleMod.YEAR);
            binding.registry().access().mutateGlobal(person.globalId, ignored -> { });
            syncPerson(troop);
            return true;
        }
    }

    /** Demobilizes a soldier through a durable, replayable Character transition. */
    public static boolean demobilizeToSettlement(TroopEntity troop, String colonyId) {
        if (troop == null || troop.level().isClientSide || server == null
                || !ModList.get().isLoaded("wf_settle") || colonyId == null || colonyId.isBlank()) return false;
        try (PersonBinding binding = bindPerson(troop, false)) {
            if (binding == null || !binding.character().alive) return false;
            String globalId = binding.character().globalId;
            var pending = new dev.worldforge.troops.MilitaryTransitionLedger.Pending(
                    globalId, troop.getUUID().toString(),
                    dev.worldforge.troops.MilitaryTransitionLedger.Kind.DEMOBILIZATION,
                    Math.max(1, PeopleMod.YEAR), colonyId);
            try {
                troop.setInvulnerable(true);
                TRANSITIONS.stage(pending);
                if (!saveDurably()) { actionPersistenceBlocked = true; return false; }
                return completePendingTransition(pending, troop);
            } catch (RuntimeException error) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: demobilization transition could not be staged for {}: {}",
                        globalId, error.toString(), error);
                return false;
            }
        }
    }

    /** Records wounds on the canonical Character before a lethal hit can close the entity binding. */
    static void recordInjury(TroopEntity troop,int severity,String cause) {
        try (PersonBinding binding = bindPerson(troop,false)) {
            if(binding==null||!binding.character().alive)return;
            long minute=Math.max(0,troop.level().getDayTime()/20L);
            int nextInjury=CharacterDevelopment.injuryCount(binding.character())+1;
            String eventId="hit:"+troop.getUUID()+":"+troop.level().getGameTime()+":"+nextInjury;
            if(MilitaryPsychology.recordInjury(binding.character(),severity,eventId,cause,minute)) {
                troop.setMorale(CharacterDevelopment.militaryMorale(binding.character()));
                troop.setCanonicalCharacterMorale(troop.moralePct());
                troop.setCanonicalInjuryCombatMultiplier(
                        CharacterDevelopment.injuryCombatMultiplier(binding.character()));
                binding.registry().access().mutateGlobal(binding.character().globalId, ignored -> { });
            }
        }
    }

    private static int campaignWoundSeverity(TroopEntity troop) {
        if (troop == null || !ModList.get().isLoaded("wf_people")
                || troop.characterId == null || troop.characterId.isBlank()) return 0;
        try (PersonBinding binding = acquirePersonGlobal(troop.characterId)) {
            if (binding == null || !binding.character().alive) return 0;
            return Math.max(0, Math.min(5, CharacterDevelopment.injurySeverity(binding.character())));
        } catch (RuntimeException failure) {
            throw new IllegalStateException("Cannot inspect captive injuries for " + troop.characterId, failure);
        }
    }

    /**
     * Captivity is an outbox operation: persist the authoritative military receipt
     * before mutating the separately stored canonical Character record. Startup
     * reconciliation can safely finish the Character side after a crash.
     */
    private static void persistCampaignCaptiveReceipt(
            dev.worldforge.troops.CampaignCaptiveLedger.Captive captive) {
        CAPTIVES.capture(captive);
        if (!saveDurably()) {
            actionPersistenceBlocked = true;
            throw new IllegalStateException("Не удалось надёжно записать квитанцию пленения "
                    + captive.entityId());
        }
    }

    private static void stageCampaignCaptive(CampaignBattleSession session, String captorRealm,
                                              String sourceRealm, int fortId, TroopEntity body) {
        int severity = campaignWoundSeverity(body);
        var captive = new dev.worldforge.troops.CampaignCaptiveLedger.Captive(
                body.getUUID().toString(), body.characterId, body.unitId(), sourceRealm, captorRealm,
                session.encounterId(), fortId, body.level().dimension().location().toString(),
                body.getX(), body.getZ(), severity > 0, severity, severity * 1200,
                dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD);
        persistCampaignCaptiveReceipt(captive);
        // Character is canonical; persist captivity and detach the old soldier duty before discarding the body.
        markCharacterCaptive(captive);
    }

    private static void observeCampaignSurvivor(CampaignBattleSession session, String entityId, TroopEntity body) {
        if (campaignWoundSeverity(body) > 0) session.observeWounded(entityId);
        else session.observe(entityId, CampaignBattleSession.Outcome.ALIVE);
    }

    private static void captureCampaignPrisoners(CampaignBattleSession session, String winnerRealm) {
        List<TroopEntity> bodies = new ArrayList<>();
        for (CampaignBattleSession.ArmyState army : session.armies()) {
            if (winnerRealm.equals(army.realm())) continue;
            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                if (session.observations().get(participant.entityId())
                        != CampaignBattleSession.Outcome.CAPTURED) continue;
                TroopEntity body = LIVE.get(participant.entityId());
                if (body == null || !body.isAlive())
                    throw new IllegalStateException("Captured field soldier is not loaded: " + participant.entityId());
                if (!CAPTIVES.hasEntity(participant.entityId()))
                    stageCampaignCaptive(session, winnerRealm, army.realm(), 0, body);
                session.observeCaptured(participant.entityId());
                bodies.add(body);
            }
        }
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
            if (winnerRealm.equals(participant.realm())
                    || session.observations().get(participant.entityId())
                    != CampaignBattleSession.Outcome.CAPTURED) continue;
            TroopEntity body = LIVE.get(participant.entityId());
            if (body == null || !body.isAlive())
                throw new IllegalStateException("Captured defender is not loaded: " + participant.entityId());
            if (!CAPTIVES.hasEntity(participant.entityId()))
                stageCampaignCaptive(session, winnerRealm, participant.realm(), participant.fortId(), body);
            session.observeCaptured(participant.entityId());
            bodies.add(body);
        }
        // Virtual prisoners keep their canonical UUID and durable captivity status without
        // creating a fake loaded entity. Already-mustered virtual soldiers retain their
        // real Character UUID; reserve-only identities are not materialized Characters.
        for (CampaignVirtualBattle.Participant participant : session.virtualParticipants()) {
            if (winnerRealm.equals(participant.realm())
                    || session.observations().get(participant.entityId())
                    != CampaignBattleSession.Outcome.CAPTURED
                    || CAPTIVES.hasEntity(participant.entityId())) continue;
            String characterId = participant.reserveBacked() ? "" : participant.characterId();
            var captive = new dev.worldforge.troops.CampaignCaptiveLedger.Captive(
                    participant.entityId(), characterId, participant.troopUnitId(),
                    participant.realm(), winnerRealm, session.encounterId(), 0,
                    session.deploymentDimension().isBlank() ? "minecraft:overworld" : session.deploymentDimension(),
                    0, 0, false, 0, 0,
                    dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD);
            persistCampaignCaptiveReceipt(captive);
            if (!characterId.isBlank()) markCharacterCaptive(captive);
            discardVirtualizedBody(participant.entityId());
        }
        // Virtual fort prisoners retain the exact garrison UUID and real Character identity.
        for (CampaignBattleSession.FortVirtualParticipant participant : session.virtualFortParticipants()) {
            if (winnerRealm.equals(participant.realm())
                    || session.observations().get(participant.entityId()) != CampaignBattleSession.Outcome.CAPTURED
                    || CAPTIVES.hasEntity(participant.entityId())) continue;
            var captive = new dev.worldforge.troops.CampaignCaptiveLedger.Captive(
                    participant.entityId(), participant.characterId(), participant.troopUnitId(),
                    participant.realm(), winnerRealm, session.encounterId(), participant.fortId(),
                    participant.dimension(), participant.x(), participant.z(), false, 0, 0,
                    dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD);
            persistCampaignCaptiveReceipt(captive);
            markCharacterCaptive(captive);
        }
        // Virtual and physical campaign deaths share one replay-safe receipt/cleanup ordering.
        for (CampaignBattleSession.FortVirtualParticipant participant : session.virtualFortParticipants()) {
            if (session.observations().get(participant.entityId()) != CampaignBattleSession.Outcome.DEAD) continue;
            // Legacy fort rows may predate canonical Character UUIDs; the finalizer
            // skips Character mutation for them but still removes their combat body.
            CampaignDeathFinalizer.finalizeDeath(participant.characterId(), participant.entityId(),
                    Math.max(1, PeopleMod.YEAR), "fort siege " + session.encounterId(),
                    DEATHS, TroopsMod::saveDurably,
                    pending -> completePendingDeath(pending, false), TroopsMod::discardVirtualizedBody);
        }
        // A virtualized previously-mustered body remains a real Character and uses
        // the same outbox/tombstone as a loaded TroopEntity death.
        for (CampaignVirtualBattle.Participant participant : session.virtualParticipants()) {
            if (participant.reserveBacked()
                    || session.observations().get(participant.entityId()) != CampaignBattleSession.Outcome.DEAD) continue;
            CampaignDeathFinalizer.finalizeDeath(participant.characterId(), participant.entityId(),
                    Math.max(1, PeopleMod.YEAR), "campaign battle " + session.encounterId(),
                    DEATHS, TroopsMod::saveDurably,
                    pending -> completePendingDeath(pending, false), TroopsMod::discardVirtualizedBody);
        }
        if (!saveDurably()) {
            actionPersistenceBlocked = true;
            throw new IllegalStateException("Captive receipts and battle outcomes could not be persisted");
        }
        for (TroopEntity body : bodies) {
            SQUADS.recordTroopTerminalReceipt(body.getUUID().toString(), "CAPTURED",
                    "Участник захвачен и исключён из активного состава");
            SQUADS.remove(body.getUUID().toString());
            body.setInvulnerable(true);
            removeLive(body.getUUID().toString());
            body.discard();
        }
        if (!bodies.isEmpty() && !saveDurably()) {
            actionPersistenceBlocked = true;
            throw new IllegalStateException("Could not persist removal of captive bodies from active squads");
        }
    }


    /** Removes a reloaded Minecraft body after its canonical UUID has terminal virtual state. */
    private static void discardVirtualizedBody(String entityId) {
        TroopEntity body = LIVE.get(entityId);
        if (body == null) return;
        body.setInvulnerable(true);
        SQUADS.remove(entityId);
        removeLive(entityId);
        body.discard();
    }

    private static void markCharacterCaptive(dev.worldforge.troops.CampaignCaptiveLedger.Captive captive) {
        if (!ModList.get().isLoaded("wf_people") || captive.characterId().isBlank()) return;
        try (PersonBinding binding = acquirePersonGlobal(captive.characterId())) {
            if (binding == null) throw new IllegalStateException("Canonical captive Character is unavailable: " + captive.characterId());
            Character person = binding.character();
            person.props.put("military.captive", true);
            person.props.put("military.captive_by_realm", captive.captorRealm());
            person.props.put("military.captive_from_realm", captive.sourceRealm());
            person.props.put("military.captive_encounter", captive.encounterId());
            person.props.put("military.captive_since_year", Math.max(1, PeopleMod.YEAR));
            binding.registry().setDuty(person.id, Duty.SOLDIER, false, PeopleMod.YEAR);
            binding.registry().unbindEntity(person.id, "troop", captive.entityId());
            binding.registry().access().mutateGlobal(person.globalId, ignored -> { });
            if (server == null || !PeopleMod.persistCharacter(person, server))
                throw new IllegalStateException("Could not persist captive Character " + person.globalId);
        }
    }

    private static void reconcileCampaignCaptives() {
        if (!ModList.get().isLoaded("wf_people")) return;
        for (var captive : CAPTIVES.all()) {
            if (captive.status() != dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD || captive.characterId().isBlank()) continue;
            try { markCharacterCaptive(captive); }
            catch (RuntimeException failure) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: captive Character reconciliation failed for {}: {}", captive.characterId(), failure.toString(), failure);
            }
        }
    }

    private static boolean releaseCampaignCaptive(String entityId, String captorRealm) {
        var captive = CAPTIVES.get(entityId);
        if (captive == null || captive.status() != dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD || !captive.captorRealm().equals(captorRealm)) return false;
        if (!captive.characterId().isBlank() && ModList.get().isLoaded("wf_people")) {
            try (PersonBinding binding = acquirePersonGlobal(captive.characterId())) {
                if (binding == null) throw new IllegalStateException("Prisoner Character is unavailable");
                Character person = binding.character();
                person.props.remove("military.captive");
                person.props.remove("military.captive_by_realm");
                person.props.remove("military.captive_from_realm");
                person.props.remove("military.captive_encounter");
                person.props.remove("military.captive_since_year");
                binding.registry().access().mutateGlobal(person.globalId, ignored -> { });
                if (server == null || !PeopleMod.persistCharacter(person, server))
                    throw new IllegalStateException("Could not persist released Character " + person.globalId);
            }
        }
        if (CAPTIVES.transition(entityId, captorRealm, dev.worldforge.troops.CampaignCaptiveLedger.Status.RELEASED) == null) return false;
        return saveDurably();
    }
    /** Combat hot path reads the value synchronized at join/injury, never hydrates or leases an NPC. */
    static double injuryCombatMultiplier(TroopEntity troop) {
        return troop == null ? 1.0 : troop.canonicalInjuryCombatMultiplier();
    }

    /** Pushes live squad morale to the canonical Character without rebuilding profession or XP state. */
    static void syncMilitaryMorale(TroopEntity troop) {
        int next = troop == null ? 100 : Math.max(0, Math.min(100, troop.moralePct()));
        if (troop == null || troop.canonicalCharacterMorale() == next) return;
        try (PersonBinding binding = bindPerson(troop, false)) {
            if (binding == null) return;
            Character person = binding.character();
            if (CharacterDevelopment.militaryMorale(person) == next) {
                troop.setCanonicalCharacterMorale(next);
                return;
            }
            CharacterDevelopment.setMilitaryMorale(person, next);
            binding.registry().access().mutateGlobal(person.globalId, ignored -> { });
            troop.setCanonicalCharacterMorale(next);
        }
    }

    /** Immutable candidate row; the UI never receives or retains a leased Character object. */
    public record RecruitmentCandidate(String characterId, String name, String profession,
                                       int combatSkill, int age, String mapId) { }

    /**
     * Reserves one existing resident for a durable training order.
     * The queue is the single world-wide reservation authority; no Character is copied,
     * removed from population, or assigned soldier duty until the physical troop is committed.
     * Callers must first validate the selected completed/staffed building on the server.
     */
    public static synchronized boolean reserveRecruitmentOrder(
            dev.worldforge.troops.RecruitmentQueue.Order order, String actualBuildingType, String era) {
        if (order == null || server == null || actionPersistenceBlocked || militaryLoadFailed
                || !ModList.get().isLoaded("wf_people")) return false;
        TroopDefs.Unit unit = DEFS.units.get(order.unitId());
        if (unit == null || !Objects.equals(DEFS.recruitmentBuilding(unit), actualBuildingType)) return false;

        // An exact replay is successful only when the original durable order is still present.
        var previous = RECRUITMENT.get(order.id());
        if (previous != null) return previous.equals(order);

        try (PersonBinding candidate = acquirePersonGlobal(order.candidateCharacterId());
             PersonBinding instructor = acquirePersonGlobal(order.instructorCharacterId())) {
            if (candidate == null || instructor == null
                    || candidate.character() == null || instructor.character() == null
                    || !candidate.character().alive || !instructor.character().alive
                    || order.candidateCharacterId().equals(order.instructorCharacterId())) return false;
            RecruitmentEligibility.Result eligibility = RecruitmentEligibility.evaluate(
                    candidate.character(), unit, DEFS.recruitmentBuilding(unit),
                    actualBuildingType, era, PeopleMod.YEAR, RECRUITMENT);
            if (!eligibility.eligible()) return false;

            if (!RECRUITMENT.enqueue(order)) return false;
            // The reservation must reach the same crash-recoverable military snapshot
            // as squads and hierarchy before the caller acknowledges the request.
            if (!saveDurably()) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: recruitment reservation {} is in-memory but not durable; blocking further military mutations",
                        order.id());
                return false;
            }
            return true;
        } catch (RuntimeException failure) {
            LOGGER.error("wf_troops: could not reserve recruitment candidate for order {}: {}",
                    order.id(), failure.toString(), failure);
            return false;
        }
    }

    /**
     * Creates a paid production order against one exact physical settlement building.
     * Settlement resources and silver are debited through the existing idempotent treasury
     * operation before the order leaves PAYMENT_PENDING. The candidate remains a civilian
     * Character until finalization.
     */
    public static synchronized String createPaidRecruitmentOrder(
            ServerPlayer player, String colonyId, int buildingUid, String unitId,
            String candidateId, String era) {
        if (player == null || player.isRemoved() || actionPersistenceBlocked || militaryLoadFailed
                || !ModList.get().isLoaded("wf_settle") || !ModList.get().isLoaded("wf_people")) return "";
        var site = dev.worldforge.settle.mc.SettleMod.recruitmentSiteByUid(
                player.serverLevel(), player.getUUID().toString(), colonyId, buildingUid);
        if (site == null) return "";
        TroopDefs.Unit unit = DEFS.units.get(unitId);
        if (unit == null || !Objects.equals(DEFS.recruitmentBuilding(unit), site.building().def.id)) return "";
        // TreasuryApi's canonical base unit is silver (5 silver = 1 legacy gold).
        // Settlement-funded production uses the same conversion instead of silently
        // treating one silver as one gold.
        Map<String,Integer> payment = new LinkedHashMap<>(DEFS.recruitmentCost(unit));
        if (unit.cost() > 0) payment.merge(dev.worldforge.settle.Defs.SILVER,
                Math.multiplyExact(unit.cost(),5), Math::addExact);
        if (!site.colony().s.canPay(payment)) return "";
        String instructorRole = switch (unit.role()) {
            case "cavalry" -> "stablehand";
            case "siege" -> "siege_engineer";
            case "support" -> site.building().def.jobs.containsKey("trainer") ? "trainer" : "healer";
            default -> "trainer";
        };
        if (!site.building().def.jobs.containsKey(instructorRole)) return "";
        String instructorId = dev.worldforge.settle.mc.SettleMod.recruitmentInstructorGlobalId(site,instructorRole);
        if (instructorId.isBlank() || instructorId.equals(candidateId)) return "";
        try (PersonBinding candidate = acquirePersonGlobal(candidateId);
             PersonBinding instructor = acquirePersonGlobal(instructorId)) {
            if (candidate == null || instructor == null || !candidate.character().alive
                    || !instructor.character().alive) return "";
            RecruitmentEligibility.Result eligibility = RecruitmentEligibility.evaluate(
                    candidate.character(), unit, DEFS.recruitmentBuilding(unit),
                    site.building().def.id, era, PeopleMod.YEAR, RECRUITMENT);
            if (!eligibility.eligible()) return "";
        } catch (RuntimeException invalid) {
            return "";
        }

        String buildingKey = colonyId + "." + buildingUid;
        String orderId = UUID.randomUUID().toString();
        var order = new dev.worldforge.troops.RecruitmentQueue.Order(orderId, buildingKey,
                player.getUUID().toString(), unitId, candidateId, instructorId,
                payment, 0, 0, 1200, dev.worldforge.troops.RecruitmentQueue.Phase.PAYMENT_PENDING);
        try {
            if (!RECRUITMENT.enqueue(order) || !saveDurably()) {
                actionPersistenceBlocked = true;
                return "";
            }
            if (!dev.worldforge.settle.mc.SettleMod.payRecruitmentOnce(
                    colonyId, payment, "recruitment:" + orderId, server)) {
                // Keep PAYMENT_PENDING: the same operation ID can safely finish/replay its debit.
                return "";
            }
            if (!RECRUITMENT.markPaid(orderId) || !saveDurably()) {
                actionPersistenceBlocked = true;
                return "";
            }
            return orderId;
        } catch (RuntimeException failure) {
            LOGGER.error("wf_troops: paid recruitment order creation failed for {}: {}",
                    orderId, failure.toString(), failure);
            return "";
        }
    }

    /**
     * Enforces the queue-capacity part of an EntityProduct recruitment policy.
     * The existing RecruitmentQueue remains the sole source of truth, so blocked,
     * paid and in-flight orders all count until their durable terminal transition.
     */
    private static boolean entityProductRecruitmentPolicyAllows(
            TroopDefs.EntityProduct product, String buildingKey, String ownerId) {
        if (product == null) return false;
        Object raw = DEFS.entityProductExtensions(product.id()).get("recruitment_policy");
        if (!(raw instanceof Map<?, ?> policy)) return true;
        Object enabled = policy.get("enabled");
        if (enabled instanceof Boolean value && !value) return false;
        int maxActive = (int) Math.max(0, Math.min(20000,
                profileNumber(policy.get("max_active_orders"), 20000)));
        int maxPerBuilding = (int) Math.max(0, Math.min(20000,
                profileNumber(policy.get("max_active_per_building"), 20000)));
        if (maxActive == 0 || maxPerBuilding == 0) return false;
        int activeForProduct = 0;
        int activeForBuilding = 0;
        for (RecruitmentQueue.Order order : RECRUITMENT.orders()) {
            if (order.terminal() || order.productKind() != RecruitmentQueue.ProductKind.ENTITY_TYPE
                    || !product.id().equals(order.productionProfileId())
                    || !ownerId.equals(order.ownerId())) continue;
            activeForProduct++;
            if (buildingKey.equals(order.buildingId())) activeForBuilding++;
            if (activeForProduct >= maxActive || activeForBuilding >= maxPerBuilding) return false;
        }
        return true;
    }

    /** Creates an entity-type production order through the same durable payment and recruitment queue. */
    public static synchronized String createPaidEntityProductionOrder(
            ServerPlayer player, String colonyId, int buildingUid, String productId) {
        if (player == null || player.isRemoved() || actionPersistenceBlocked || militaryLoadFailed
                || server == null || !ModList.get().isLoaded("wf_settle") || !ModList.get().isLoaded("wf_people")) return "";
        TroopDefs.EntityProduct product = DEFS.entityProducts.get(productId);
        if (product == null || !Set.of("none", "external_mob").contains(product.adapter())
                || (product.addToSquad() && !product.adapter().equals("external_mob"))) return "";
        ResourceLocation entityKey = ResourceLocation.tryParse(product.entityTypeId());
        EntityType<?> entityType = entityKey == null ? null : ForgeRegistries.ENTITY_TYPES.getValue(entityKey);
        if (entityType == null || !product.entityTypeId().equals(String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(entityType))))
            return "";
        Entity preview = entityType.create(player.serverLevel());
        if (!(preview instanceof Mob)) {
            if (preview != null) preview.discard();
            return "";
        }
        preview.discard();
        var site = dev.worldforge.settle.mc.SettleMod.recruitmentSiteByUid(
                player.serverLevel(), player.getUUID().toString(), colonyId, buildingUid);
        if (site == null || !site.building().productionProfiles.contains(product.id())
                || !site.building().productionStaffSlots.containsKey(product.staffProfession())) return "";
        String instructorId = dev.worldforge.settle.mc.SettleMod
                .recruitmentInstructorGlobalId(site, product.staffProfession(), product.eligibleProfessions());
        if (instructorId.isBlank()) return "";
        try (PersonBinding instructor = acquirePersonGlobal(instructorId)) {
            if (instructor == null || instructor.character() == null || !instructor.character().alive) return "";
        } catch (RuntimeException unavailable) { return ""; }
        String buildingKey = colonyId + "." + buildingUid;
        if (!entityProductRecruitmentPolicyAllows(product, buildingKey, player.getUUID().toString())) return "";
        Map<String,Integer> payment = new LinkedHashMap<>(product.cost());
        if (payment.isEmpty() || !site.colony().s.canPay(payment)) return "";
        String orderId = UUID.randomUUID().toString();
        var order = RecruitmentQueue.Order.entityProduction(orderId, buildingKey,
                player.getUUID().toString(), product.id(), product.entityTypeId(), product.id(),
                instructorId, payment, 0, product.requiredTicks(), RecruitmentQueue.Phase.PAYMENT_PENDING);
        try {
            if (!RECRUITMENT.enqueue(order) || !saveDurably()) {
                actionPersistenceBlocked = true;
                return "";
            }
            if (!dev.worldforge.settle.mc.SettleMod.payRecruitmentOnce(
                    colonyId, payment, "recruitment:" + orderId, server)) return "";
            if (!RECRUITMENT.markPaid(orderId) || !saveDurably()) {
                actionPersistenceBlocked = true;
                return "";
            }
            return orderId;
        } catch (RuntimeException failure) {
            LOGGER.error("wf_troops: entity production order creation failed for {}: {}",
                    orderId, failure.toString(), failure);
            return "";
        }
    }

    /** Canonical metadata contract for the world-scoped reusable unit-template library. */
    private static Map<String,Object> prepareEntityTemplateProfile(Map<String,Object> authored, Path profileFile) throws IOException {
        Map<String,Object> profile = new LinkedHashMap<>(authored);
        Map<String,Object> metadata = new LinkedHashMap<>();
        Object rawMetadata = profile.get("template_metadata");
        if (rawMetadata instanceof Map<?,?> values)
            values.forEach((key,value) -> { if (key instanceof String name) metadata.put(name,value); });
        String id = String.valueOf(profile.getOrDefault("id",""));
        String parentId = String.valueOf(metadata.getOrDefault("parent_id","")).trim();
        if (!parentId.isBlank()) {
            if (!parentId.matches("[a-z0-9_.-]{1,64}") || parentId.equals(id))
                throw new IllegalArgumentException("Некорректный parent_id шаблона или наследование от самого себя");
            Map<String,Object> parent = readEntityProductDocument(profileFile, parentId);
            if (parent == null) throw new IllegalArgumentException("Родительский шаблон не найден: " + parentId);
            Object rawFields = metadata.get("inherit_fields");
            Set<String> fields = new LinkedHashSet<>();
            if (rawFields instanceof List<?> list) {
                for (Object value : list) if (value instanceof String field && field.matches("[a-z_]{1,48}"))
                    fields.add(field);
            } else {
                fields.addAll(parent.keySet());
                fields.removeAll(Set.of("id","name","entity_type","template_metadata"));
            }
            for (String field : fields) if (parent.containsKey(field))
                profile.put(field,parent.get(field));
            metadata.put("inherited_from",parentId);
        } else {
            metadata.remove("inherited_from");
        }
        Map<String,Object> oldRaw = readEntityProductDocument(profileFile,id);
        int previousVersion = 0;
        if (oldRaw != null && oldRaw.get("template_metadata") instanceof Map<?,?> oldMetadata
                && oldMetadata.get("version") instanceof Number version)
            previousVersion = Math.max(0,version.intValue());
        int requestedVersion = metadata.get("version") instanceof Number version
                ? Math.max(0,version.intValue()) : 0;
        metadata.put("version",Math.max(previousVersion + 1, requestedVersion == 0 ? 1 : requestedVersion));
        metadata.put("template_id",String.valueOf(metadata.getOrDefault("template_id",id)));
        metadata.put("category",String.valueOf(metadata.getOrDefault("category","general")));
        metadata.put("race",String.valueOf(metadata.getOrDefault("race","")));
        metadata.put("culture",String.valueOf(metadata.getOrDefault("culture","")));
        metadata.put("era",String.valueOf(metadata.getOrDefault("era","")));
        metadata.put("specialization",String.valueOf(metadata.getOrDefault("specialization","")));
        Object tags = metadata.get("tags");
        if (tags instanceof String text)
            metadata.put("tags",Arrays.stream(text.split("[,;]")).map(String::trim).filter(tag -> !tag.isBlank()).distinct().limit(64).toList());
        else if (!(tags instanceof List<?>)) metadata.put("tags",List.of());
        profile.put("template_metadata",metadata);
        return profile;
    }

    private static Map<String,Object> readEntityProductDocument(Path profileFile, String id) throws IOException {
        if (id == null || id.isBlank() || !Files.exists(profileFile)) return null;
        Object parsed = dev.worldforge.mod.Json.parse(Files.readString(profileFile));
        if (!(parsed instanceof Map<?,?> root) || !(root.get("entity_products") instanceof List<?> products)) return null;
        for (Object raw : products) if (raw instanceof Map<?,?> values && id.equals(String.valueOf(values.get("id")))) {
            Map<String,Object> result = new LinkedHashMap<>();
            values.forEach((key,value) -> { if (key instanceof String name) result.put(name,value); });
            return result;
        }
        return null;
    }

    private static int listEntityTemplates(CommandSourceStack source) {
        int count = 0;
        for (TroopDefs.EntityProduct product : DEFS.entityProducts.values()) {
            Map<String,Object> metadata = DEFS.entityProductExtensions(product.id());
            Object raw = metadata.get("template_metadata");
            if (!(raw instanceof Map<?,?> template)) continue;
            Object categoryValue = template.get("category");
            String category = categoryValue instanceof String text ? text : "general";
            Object raceValue = template.get("race");
            String race = raceValue instanceof String text ? text : "";
            Object cultureValue = template.get("culture");
            String culture = cultureValue instanceof String text ? text : "";
            Object eraValue = template.get("era");
            String era = eraValue instanceof String text ? text : "";
            Object specializationValue = template.get("specialization");
            String specialization = specializationValue instanceof String text ? text : "";
            int version = template.get("version") instanceof Number n ? n.intValue() : 1;
            source.sendSuccess(() -> Component.literal(product.id()+" · "+product.name()+" · v"+version
                    +" · "+category+" · "+race+"/"+culture+" · "+era+" · "+specialization),false);
            count++;
        }
        final int total = count;
        source.sendSuccess(() -> Component.literal("Шаблонов в каталоге: "+total),false);
        return 1;
    }

    private static int exportEntityTemplate(CommandSourceStack source, String id) {
        if (server == null) return 0;
        try {
            Path file = dir(server).resolve("wf_troops_units.json");
            Map<String,Object> profile = readEntityProductDocument(file,id);
            if (profile == null) throw new IllegalArgumentException("Шаблон не найден: "+id);
            Path exports = dir(server).resolve("entity_template_exports");
            Files.createDirectories(exports);
            Path output = exports.resolve(id+".json");
            AtomicFileBatch.commit(exports,Map.of(output,dev.worldforge.mod.Json.write(profile).getBytes(StandardCharsets.UTF_8)));
            source.sendSuccess(() -> Component.literal("Экспорт шаблона: "+output.toAbsolutePath()),false);
            return 1;
        } catch (Exception failure) {
            source.sendFailure(Component.literal("Экспорт не выполнен: "+failure.getMessage()));
            return 0;
        }
    }

    private static int importEntityTemplate(CommandSourceStack source, String id) {
        if (server == null || actionPersistenceBlocked || militaryLoadFailed) return 0;
        try {
            Path root = dir(server), input = root.resolve("entity_template_exports").resolve(id+".json");
            if (!Files.exists(input)) throw new IllegalArgumentException("Файл экспорта не найден: "+input);
            Object parsed = dev.worldforge.mod.Json.parse(Files.readString(input));
            if (!(parsed instanceof Map<?,?> raw)) throw new IllegalArgumentException("Файл шаблона должен содержать JSON object");
            Map<String,Object> profile = new LinkedHashMap<>();
            raw.forEach((key,value) -> { if (key instanceof String name) profile.put(name,value); });
            if (!id.equals(String.valueOf(profile.get("id"))))
                throw new IllegalArgumentException("ID внутри файла не совпадает с запрошенным");
            TroopDefs staged = new TroopDefs();
            staged.addEntityProduct(profile);
            if (staged.validateEntityProducts().stream().anyMatch(error -> error.startsWith(id+":")))
                throw new IllegalArgumentException("Импортированный шаблон не прошёл проверку");
            Path file = root.resolve("wf_troops_units.json");
            Map<String,Object> document = new LinkedHashMap<>();
            if (Files.exists(file)) {
                Object existing = dev.worldforge.mod.Json.parse(Files.readString(file));
                if (existing instanceof Map<?,?> old)
                    old.forEach((key,value) -> { if (key instanceof String name) document.put(name,value); });
            }
            List<Object> products = new ArrayList<>();
            if (document.get("entity_products") instanceof List<?> oldProducts) products.addAll(oldProducts);
            int index = -1;
            for (int i=0;i<products.size();i++)
                if (products.get(i) instanceof Map<?,?> entry && id.equals(String.valueOf(entry.get("id")))) { index=i; break; }
            if (index >= 0) products.set(index,profile); else products.add(profile);
            document.put("entity_products",products);
            Files.createDirectories(root);
            AtomicFileBatch.commit(root,Map.of(file,dev.worldforge.mod.Json.write(document).getBytes(StandardCharsets.UTF_8)));
            DEFS = load(file);
            source.sendSuccess(() -> Component.literal("Импортирован шаблон "+id),false);
            return 1;
        } catch (Exception failure) {
            source.sendFailure(Component.literal("Импорт не выполнен: "+failure.getMessage()));
            return 0;
        }
    }

    private static int bulkTemplateCategory(CommandSourceStack source, String from, String to) {
        if (server == null || actionPersistenceBlocked || militaryLoadFailed) return 0;
        try {
            Path root = dir(server), file = root.resolve("wf_troops_units.json");
            if (!Files.exists(file)) throw new IllegalArgumentException("Библиотека мира ещё не создана");
            Object parsed = dev.worldforge.mod.Json.parse(Files.readString(file));
            if (!(parsed instanceof Map<?,?> raw) || !(raw.get("entity_products") instanceof List<?> entries))
                throw new IllegalArgumentException("Каталог шаблонов повреждён");
            Map<String,Object> document = new LinkedHashMap<>();
            raw.forEach((key,value) -> { if (key instanceof String name) document.put(name,value); });
            List<Object> updated = new ArrayList<>();
            int changed = 0;
            for (Object item : entries) {
                if (!(item instanceof Map<?,?> values)) { updated.add(item); continue; }
                Map<String,Object> profile = new LinkedHashMap<>();
                values.forEach((key,value) -> { if (key instanceof String name) profile.put(name,value); });
                Map<String,Object> metadata = new LinkedHashMap<>();
                Object rawMetadata = profile.get("template_metadata");
                if (rawMetadata instanceof Map<?,?> oldMetadata)
                    oldMetadata.forEach((key,value) -> { if (key instanceof String name) metadata.put(name,value); });
                Object categoryValue = metadata.get("category");
                String category = categoryValue instanceof String text ? text : "general";
                if (category.equals(from)) {
                    metadata.put("category",to);
                    int version = metadata.get("version") instanceof Number number ? number.intValue() : 1;
                    metadata.put("version",Math.max(1,version)+1);
                    profile.put("template_metadata",metadata);
                    changed++;
                }
                updated.add(profile);
            }
            if (changed == 0) throw new IllegalArgumentException("Нет шаблонов категории "+from);
            document.put("entity_products",updated);
            AtomicFileBatch.commit(root,Map.of(file,dev.worldforge.mod.Json.write(document).getBytes(StandardCharsets.UTF_8)));
            DEFS = load(file);
            final int total = changed;
            source.sendSuccess(() -> Component.literal("Массово изменена категория у шаблонов: "+total),false);
            return total;
        } catch (Exception failure) {
            source.sendFailure(Component.literal("Массовое изменение отклонено: "+failure.getMessage()));
            return 0;
        }
    }

    private static int copyEntityTemplate(CommandSourceStack source, String sourceId, String newId) {
        ServerPlayer player;
        try { player = source.getPlayerOrException(); }
        catch (Exception failure) { source.sendFailure(Component.literal("Только для игрока")); return 0; }
        if (server == null || actionPersistenceBlocked || militaryLoadFailed) return 0;
        try {
            Path root = dir(server), file = root.resolve("wf_troops_units.json");
            Map<String,Object> original = readEntityProductDocument(file,sourceId);
            if (original == null) throw new IllegalArgumentException("Исходный шаблон не найден: "+sourceId);
            if (!newId.matches("[a-z0-9_.-]{1,64}") || DEFS.entityProducts.containsKey(newId))
                throw new IllegalArgumentException("Новый ID некорректен или уже занят");
            Map<String,Object> copy = new LinkedHashMap<>(original);
            copy.put("id",newId);
            copy.put("name",String.valueOf(original.getOrDefault("name",sourceId))+" · копия");
            Map<String,Object> metadata = new LinkedHashMap<>();
            Object raw = original.get("template_metadata");
            if (raw instanceof Map<?,?> values)
                values.forEach((key,value) -> { if (key instanceof String name) metadata.put(name,value); });
            metadata.put("template_id",newId);
            metadata.put("parent_id",sourceId);
            metadata.put("version",1);
            metadata.put("inherit_fields",List.of());
            copy.put("template_metadata",metadata);
            TroopDefs staged = new TroopDefs();
            staged.addEntityProduct(copy);
            if (!staged.validateEntityProducts().isEmpty())
                throw new IllegalArgumentException("Копия не прошла проверку профиля");
            Map<String,Object> document = new LinkedHashMap<>();
            if (Files.exists(file)) {
                Object parsed = dev.worldforge.mod.Json.parse(Files.readString(file));
                if (parsed instanceof Map<?,?> old)
                    old.forEach((key,value) -> { if (key instanceof String name) document.put(name,value); });
            }
            List<Object> products = new ArrayList<>();
            if (document.get("entity_products") instanceof List<?> oldProducts) products.addAll(oldProducts);
            products.add(copy);
            document.put("entity_products",products);
            Files.createDirectories(root);
            AtomicFileBatch.commit(root,Map.of(file,dev.worldforge.mod.Json.write(document).getBytes(StandardCharsets.UTF_8)));
            DEFS = load(file);
            source.sendSuccess(() -> Component.literal("Создан шаблон "+newId+" на основе "+sourceId),false);
            return 1;
        } catch (Exception failure) {
            source.sendFailure(Component.literal("Копирование шаблона отклонено: "+failure.getMessage()));
            return 0;
        }
    }

    /** Creates a world-persistent Forge Mob production profile and attaches it to the selected completed building. */
    private static int createEntityProductionProfileCommand(CommandSourceStack src, String colonyId,
                                                              int buildingUid, String encodedProfile) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        boolean libraryOnly = "_library".equals(colonyId) && buildingUid == 0;
        if (server == null || actionPersistenceBlocked || militaryLoadFailed
                || (!libraryOnly && !ModList.get().isLoaded("wf_settle"))
                || encodedProfile == null || encodedProfile.length() > 32768) {
            src.sendFailure(Component.literal("Редактор профиля сейчас недоступен")); return 0;
        }
        try {
            String json = new String(Base64.getUrlDecoder().decode(encodedProfile), StandardCharsets.UTF_8);
            Object parsed = dev.worldforge.mod.Json.parse(json);
            if (!(parsed instanceof Map<?, ?> raw)) throw new IllegalArgumentException("Ожидался объект профиля");
            Map<String,Object> profile = new LinkedHashMap<>();
            for (var entry : raw.entrySet()) {
                if (!(entry.getKey() instanceof String key)) throw new IllegalArgumentException("Некорректный ключ профиля");
                profile.put(key,entry.getValue());
            }
            Path root = dir(server);
            Path profileFile = root.resolve("wf_troops_units.json");
            profile = prepareEntityTemplateProfile(profile, profileFile);
            String id = String.valueOf(profile.getOrDefault("id",""));
            String entityId = String.valueOf(profile.getOrDefault("entity_type",""));
            if (!id.matches("[a-z0-9_.-]{1,64}"))
                throw new IllegalArgumentException("ID пустой или некорректный");
            ResourceLocation key = ResourceLocation.tryParse(entityId);
            EntityType<?> type = key == null ? null : ForgeRegistries.ENTITY_TYPES.getValue(key);
            if (type == null || !entityId.equals(String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(type))))
                throw new IllegalArgumentException("Такого EntityType нет в реестре Forge");
            Entity preview = type.create(player.serverLevel());
            if (!(preview instanceof Mob)) {
                if (preview != null) preview.discard();
                throw new IllegalArgumentException("Выбранный EntityType не создаёт Mob");
            }
            preview.discard();
            TroopDefs staged = new TroopDefs();
            staged.addEntityProduct(profile);
            TroopDefs.EntityProduct product = staged.entityProducts.get(id);
            if (product == null || staged.validateEntityProducts().stream().anyMatch(error -> error.startsWith(id + ":")))
                throw new IllegalArgumentException("Профиль не прошёл проверку стоимости и профессий");
            TroopDefs.EntityProduct previousProfile = DEFS.entityProducts.get(id);
            if (previousProfile != null && !previousProfile.equals(product)
                    && RECRUITMENT.hasActiveEntityProductOrders(id)) {
                throw new IllegalArgumentException("Нельзя менять профиль, пока по нему есть незавершённые заказы. Дождитесь завершения или отмените их.");
            }
            if (!Set.of("none","external_mob").contains(product.adapter())
                    || (product.addToSquad() && !"external_mob".equals(product.adapter())))
                throw new IllegalArgumentException("Для отряда требуется адаптер external_mob");
            if (!libraryOnly) {
                var site = dev.worldforge.settle.mc.SettleMod.recruitmentSiteByUid(
                        player.serverLevel(),player.getUUID().toString(),colonyId,buildingUid);
                if (site == null) throw new IllegalArgumentException("Нужно выбрать готовое здание своего поселения");
            }
            Map<String,Object> document = new LinkedHashMap<>();
            if (Files.exists(profileFile)) {
                Object existing = dev.worldforge.mod.Json.parse(Files.readString(profileFile));
                if (!(existing instanceof Map<?,?> old)) throw new IllegalArgumentException("Файл профилей мира повреждён; исходник сохранён");
                for (var entry : old.entrySet()) if (entry.getKey() instanceof String k) document.put(k,entry.getValue());
            }
            List<Object> products = new ArrayList<>();
            if (document.get("entity_products") instanceof List<?> oldProducts) products.addAll(oldProducts);
            int existingIndex = -1;
            for (int i=0;i<products.size();i++) {
                Object old = products.get(i);
                if (old instanceof Map<?,?> map && id.equals(String.valueOf(map.get("id")))) {
                    existingIndex = i;
                    break;
                }
            }
            if (existingIndex >= 0) products.set(existingIndex,profile);
            else {
                // World-scoped definitions intentionally override bundled profiles with the
                // same stable ID; TroopDefs.load applies this file after the base datapack.
                products.add(profile);
            }
            document.put("entity_products",products);
            Files.createDirectories(root);
            AtomicFileBatch.commit(root,Map.of(profileFile,dev.worldforge.mod.Json.write(document).getBytes(StandardCharsets.UTF_8)));
            DEFS = load(profileFile);
            TroopDefs.EntityProduct saved = DEFS.entityProducts.get(id);
            if (saved == null) throw new IllegalStateException("Профиль записан, но не загрузился из world override");
            if (libraryOnly) {
                src.sendSuccess(() -> Component.literal("Универсальный профиль " + saved.name()
                        + " сохранён в библиотеке мира для " + saved.entityTypeId()),false);
                return 1;
            }
            if (!dev.worldforge.settle.mc.SettleMod.attachProductionProfile(
                    player,colonyId,buildingUid,id,saved.staffProfession()))
                throw new IllegalStateException("Профиль сохранён, но не удалось привязать его к зданию; повторите подключение в панели");
            src.sendSuccess(() -> Component.literal("Профиль " + saved.name() + " сохранён в мире и подключён к зданию"),false);
            return openRecruitmentProduction(src,colonyId,buildingUid,"");
        } catch (Exception failure) {
            src.sendFailure(Component.literal("Профиль не создан: " + failure.getMessage()));
            LOGGER.warn("wf_troops: custom entity production profile rejected: {}",failure.toString());
            return 0;
        }
    }

    /** Captures only shared combat attributes; unsupported attributes remain untouched. */
    private static Map<String,Double> snapshotLiveMobCombatAttributes(Mob mob) {
        Map<String,String> aliases=Map.ofEntries(
                Map.entry("max_health","minecraft:generic.max_health"),
                Map.entry("attack_damage","minecraft:generic.attack_damage"),
                Map.entry("armor","minecraft:generic.armor"),
                Map.entry("armor_toughness","minecraft:generic.armor_toughness"),
                Map.entry("knockback_resistance","minecraft:generic.knockback_resistance"),
                Map.entry("movement_speed","minecraft:generic.movement_speed"),
                Map.entry("follow_range","minecraft:generic.follow_range"),
                Map.entry("attack_speed","minecraft:generic.attack_speed"));
        Map<String,Double> values=new LinkedHashMap<>();
        for(var entry:aliases.entrySet()) {
            ResourceLocation key=ResourceLocation.tryParse(entry.getValue());
            var attribute=key==null?null:ForgeRegistries.ATTRIBUTES.getValue(key);
            var instance=attribute==null?null:mob.getAttribute(attribute);
            if(instance!=null) values.put(entry.getKey(),instance.getBaseValue());
        }
        return values;
    }

    /** Captures non-vanilla Forge attributes exposed by this exact entity instance. */
    private static Map<String,Object> snapshotLiveMobModAttributes(Mob mob) {
        Map<String,Object> values=new LinkedHashMap<>();
        for(var attribute:ForgeRegistries.ATTRIBUTES.getValues()) {
            ResourceLocation id=ForgeRegistries.ATTRIBUTES.getKey(attribute);
            if(id==null || "minecraft".equals(id.getNamespace())) continue;
            var instance=mob.getAttribute(attribute);
            if(instance!=null) values.put(id.toString(),instance.getBaseValue());
        }
        return values;
    }

    /** Opens the existing editor for the exact live Mob; the physical EntityType and UUID stay unchanged. */
    public static void openLiveMobEditor(ServerPlayer player,String rawUuid) {
        if(player==null || rawUuid==null || rawUuid.length()>36)return;
        final UUID uuid;
        try{uuid=UUID.fromString(rawUuid);}catch(RuntimeException invalid){
            player.displayClientMessage(Component.literal("Некорректный UUID существа."),true);return;
        }
        Entity found=player.serverLevel().getEntity(uuid);
        if(!(found instanceof Mob mob) || !mob.isAlive() || player.distanceToSqr(mob)>144.0D){
            player.displayClientMessage(Component.literal("Наведитесь на живого моба в пределах 12 блоков."),true);return;
        }
        String owner=mob.getPersistentData().getCompound("wf_army_member").getString("owner");
        if(!owner.isBlank() && !owner.equals(player.getUUID().toString()) && !player.hasPermissions(2)){
            player.displayClientMessage(Component.literal("Этот моб уже принадлежит другому командиру."),true);return;
        }
        ResourceLocation typeKey=ForgeRegistries.ENTITY_TYPES.getKey(mob.getType());
        if(typeKey==null)return;
        String id="live_"+uuid.toString().replace("-","");
        String profileId=mob.getPersistentData().getString("wf_production_profile");
        Map<String,Object> profile=readWorldEntityProductProfile(profileId);
        if(profile==null){
            profile=new LinkedHashMap<>();
            profile.put("unit_class","infantry");profile.put("role","melee");
            profile.put("staff_profession","guard");profile.put("eligible_professions",List.of("guard","laborer"));
            profile.put("preferred_building","barracks");profile.put("compatible_buildings",List.of());
            profile.put("cost",Map.of());profile.put("required_ticks",2400);
            profile.put("adapter","external_mob");profile.put("behavior_profile","balanced");
            profile.put("add_to_squad",false);
            // Seed the editor from this live entity, never from production-template examples.
            profile.put("combat_attributes",snapshotLiveMobCombatAttributes(mob));
            profile.put("abilities",List.of());profile.put("equipment",Map.of());
            profile.put("enchantments",Map.of());profile.put("effects",List.of());
            profile.put("loadout_variants",List.of());profile.put("character_profession","");
            profile.put("character_traits",List.of());profile.put("character_skills",Map.of());
            profile.put("character_temperament",Map.of());profile.put("character_drives",Map.of());
            Set<String> detected=ExternalMobProfileAdapterRegistry.detectCapabilities(mob,Map.of());
            List<String> capabilityFlags=new ArrayList<>();
            capabilityFlags.add("auto");
            for(String capability:detected)
                if(Set.of("ground","flying","aquatic","rideable","humanoid","ranged","combat","special").contains(capability))
                    capabilityFlags.add(capability);
            profile.put("capabilities",capabilityFlags);
            profile.put("movement_mode","AUTO");
            profile.put("mod_attributes",snapshotLiveMobModAttributes(mob));
            profile.put("ai_profile",Map.of());profile.put("visual_profile",Map.of());
            profile.put("adapter_config",Map.of());profile.put("capability_config",Map.of());
        }
        profile.put("id",id);profile.put("entity_type",typeKey.toString());
        profile.put("name",typeKey+" · "+uuid.toString().substring(0,8));
        NET.send(PacketDistributor.PLAYER.with(()->player),
                new MobEditorOpenPacket(uuid.toString(),dev.worldforge.mod.Json.write(profile)));
    }

    private static Map<String,Object> readWorldEntityProductProfile(String profileId) {
        if(server==null || profileId==null || profileId.isBlank())return null;
        try{
            Path file=dir(server).resolve("wf_troops_units.json");
            if(!Files.exists(file))return null;
            Object parsed=dev.worldforge.mod.Json.parse(Files.readString(file));
            if(!(parsed instanceof Map<?,?> root) || !(root.get("entity_products") instanceof List<?> products))return null;
            for(Object raw:products)if(raw instanceof Map<?,?> map && profileId.equals(String.valueOf(map.get("id")))){
                Map<String,Object> copy=new LinkedHashMap<>();
                map.forEach((key,value)->{if(key instanceof String name)copy.put(name,value);});
                return copy;
            }
        }catch(Exception failure){LOGGER.warn("wf_troops: could not read live mob profile {}: {}",profileId,failure.toString());}
        return null;
    }

    private static int applyLiveMobProfileCommand(CommandSourceStack src,String rawUuid,String encodedProfile) {
        ServerPlayer player;
        try{player=src.getPlayerOrException();}catch(Exception failure){
            src.sendFailure(Component.literal("Только игрок может редактировать моба."));return 0;
        }
        if(server==null || actionPersistenceBlocked || militaryLoadFailed || encodedProfile==null || encodedProfile.length()>16384){
            src.sendFailure(Component.literal("Редактор моба сейчас недоступен; сохранение заблокировано."));return 0;
        }
        try{
            UUID uuid=UUID.fromString(rawUuid);
            Entity found=player.serverLevel().getEntity(uuid);
            if(!(found instanceof Mob mob) || !mob.isAlive() || player.distanceToSqr(mob)>144.0D)
                throw new IllegalArgumentException("Моб выгружен, погиб или находится дальше 12 блоков.");
            String owner=mob.getPersistentData().getCompound("wf_army_member").getString("owner");
            if(!owner.isBlank() && !owner.equals(player.getUUID().toString()) && !player.hasPermissions(2))
                throw new IllegalArgumentException("Нельзя редактировать моба другого владельца.");
            String json=new String(Base64.getUrlDecoder().decode(encodedProfile),StandardCharsets.UTF_8);
            Object parsed=dev.worldforge.mod.Json.parse(json);
            if(!(parsed instanceof Map<?,?> raw))throw new IllegalArgumentException("Ожидался JSON-профиль.");
            Map<String,Object> profile=new LinkedHashMap<>();
            raw.forEach((key,value)->{if(key instanceof String name)profile.put(name,value);});
            String id="live_"+uuid.toString().replace("-","");
            ResourceLocation typeId=ResourceLocation.tryParse(String.valueOf(profile.getOrDefault("entity_type","")));
            if(!id.equals(String.valueOf(profile.get("id"))) || typeId==null
                    || !mob.getType().equals(ForgeRegistries.ENTITY_TYPES.getValue(typeId)))
                throw new IllegalArgumentException("Профиль не соответствует выбранному мобу.");
            TroopDefs staged=new TroopDefs();staged.addEntityProduct(profile);
            TroopDefs.EntityProduct product=staged.entityProducts.get(id);
            if(product==null || staged.validateEntityProducts().stream()
                    .anyMatch(error->error.startsWith(id+":") && !error.equals(id+": не указана стоимость entity product")))
                throw new IllegalArgumentException("Профиль не прошёл проверку полей, профессий или характеристик.");
            Path root=dir(server),file=root.resolve("wf_troops_units.json");
            Map<String,Object> document=new LinkedHashMap<>();
            if(Files.exists(file)){
                Object old=dev.worldforge.mod.Json.parse(Files.readString(file));
                if(!(old instanceof Map<?,?> oldMap))throw new IllegalArgumentException("Файл профилей мира повреждён; исходник не изменён.");
                oldMap.forEach((key,value)->{if(key instanceof String name)document.put(name,value);});
            }
            List<Object> products=new ArrayList<>();
            if(document.get("entity_products") instanceof List<?> oldProducts)products.addAll(oldProducts);
            int index=-1;
            for(int i=0;i<products.size();i++)if(products.get(i) instanceof Map<?,?> map && id.equals(String.valueOf(map.get("id")))){index=i;break;}
            if(index>=0)products.set(index,profile);else products.add(profile);
            document.put("entity_products",products);Files.createDirectories(root);
            AtomicFileBatch.commit(root,Map.of(file,dev.worldforge.mod.Json.write(document).getBytes(StandardCharsets.UTF_8)));
            DEFS=load(file);
            TroopDefs.EntityProduct saved=DEFS.entityProducts.get(id);
            if(saved==null)throw new IllegalStateException("Профиль записан, но не загрузился.");
            mob.getPersistentData().putString("wf_production_profile",id);mob.setPersistenceRequired();
            if(ModList.get().isLoaded("wf_people") && ensureProductionCharacter(mob,saved)
                    && applyProductionCharacterAttributes(mob))
                dev.worldforge.people.mc.MobCharacterAttributes.applyProductionCombatProfile(mob,saved.combatAttributes(),saved.abilities());
            applyLiveMobProfile(mob,saved);
            src.sendSuccess(()->Component.literal("Изменения применены к "+saved.name()
                    +" · UUID сохранён · профиль восстановится после перезагрузки чанка. "
                    + ExternalMobProfileAdapterRegistry.status(mob,saved.adapter(),
                    DEFS.entityProductExtensions(saved.id()))),true);
            return 1;
        }catch(Exception failure){
            src.sendFailure(Component.literal("Изменения не применены: "+failure.getMessage()));
            LOGGER.warn("wf_troops: live mob editor rejected update: {}",failure.toString());return 0;
        }
    }

    private static void applyLiveMobAttributes(Mob mob,TroopDefs.EntityProduct product) {
        if(mob==null || product==null || mob.level().isClientSide)return;
        Map<String,String> aliases=Map.ofEntries(
                Map.entry("max_health","minecraft:generic.max_health"),Map.entry("attack_damage","minecraft:generic.attack_damage"),
                Map.entry("armor","minecraft:generic.armor"),Map.entry("armor_toughness","minecraft:generic.armor_toughness"),
                Map.entry("movement_speed","minecraft:generic.movement_speed"),Map.entry("attack_speed","minecraft:generic.attack_speed"),
                Map.entry("knockback_resistance","minecraft:generic.knockback_resistance"),Map.entry("follow_range","minecraft:generic.follow_range"),
                Map.entry("flying_speed","minecraft:generic.flying_speed"),Map.entry("luck","minecraft:generic.luck"));
        for(var entry:product.combatAttributes().entrySet()){
            ResourceLocation attributeId=ResourceLocation.tryParse(aliases.getOrDefault(entry.getKey(),entry.getKey()));
            var attribute=attributeId==null?null:ForgeRegistries.ATTRIBUTES.getValue(attributeId);
            var instance=attribute==null?null:mob.getAttribute(attribute);
            if(instance==null)continue;
            instance.setBaseValue(attribute.sanitizeValue(entry.getValue()));
        }
        mob.setHealth(Math.min(mob.getHealth(),mob.getMaxHealth()));
    }

    private static void applyLiveMobProfile(Mob mob,TroopDefs.EntityProduct product) {
        if(mob==null || product==null || mob.level().isClientSide)return;
        // The same profile lookup powers authored audio and loot hooks for both
        // newly produced mobs and mobs configured directly through the live editor.
        mob.getPersistentData().putString("wf_production_profile", product.id());
        applyLiveMobAttributes(mob,product);
        mob.getPersistentData().remove("wf_production_loadout_applied");
        applyEntityProductLoadout(mob,product);
        applyExternalMobProfileExtensions(mob,product);
    }

    private static void applyExternalMobProfileExtensions(Mob mob,TroopDefs.EntityProduct product) {
        if(mob==null || product==null || mob.level().isClientSide)return;
        Map<String,Object> extension=DEFS.entityProductExtensions(product.id());
        // Apply generic registered attributes and movement mode without linking to the owning mod's classes.
        applyRegisteredModAttributes(mob,extension.get("mod_attributes"));
        ExternalMobProfileAdapterRegistry.apply(mob,product,extension);
        applyEntityProductVisuals(mob, extension.get("visual_profile"));
        applyEntityProductFaction(mob, product);
        Object progression = extension.get("progression_profile");
        if (progression instanceof Map<?, ?> values) applyEntityProductProgression(mob, product, values);
        // Apply locomotion policy after the selected mod adapter has initialized its native controls.
        CommandMovementCapabilities.applyProfile(mob,extension);
    }

    /** Applies the vanilla visual/presentation subset without replacing a mod's renderer or model. */
    private static void applyEntityProductVisuals(Mob mob, Object rawVisual) {
        if (mob == null || !(rawVisual instanceof Map<?, ?> visual)) return;
        Object customName = visual.get("custom_name");
        if (customName instanceof String name) {
            mob.setCustomName(name.isBlank() ? null : Component.literal(name));
        }
        Object nameVisible = visual.get("custom_name_visible");
        if (nameVisible instanceof Boolean visible) mob.setCustomNameVisible(visible);
        Object silent = visual.get("silent");
        if (silent instanceof Boolean value) mob.setSilent(value);
        Object glowing = visual.get("glowing");
        if (glowing instanceof Boolean value) mob.setGlowingTag(value);
        Object persistent = visual.get("persistence_required");
        if (Boolean.TRUE.equals(persistent)) mob.setPersistenceRequired();
        Object baby = visual.get("baby");
        if (baby instanceof Boolean value && mob instanceof net.minecraft.world.entity.AgeableMob ageable) {
            ageable.setBaby(value);
        }
    }

    /** Applies namespaced Forge attributes when the selected entity exposes that attribute. */
    private static void applyRegisteredModAttributes(Mob mob,Object rawAttributes) {
        if(!(rawAttributes instanceof Map<?,?> attributes)) return;
        for(var entry:attributes.entrySet()) {
            if(!(entry.getKey() instanceof String rawId) || !(entry.getValue() instanceof Number number)) continue;
            ResourceLocation id=ResourceLocation.tryParse(rawId);
            if(id==null) continue;
            double requested=number.doubleValue();
            if(!Double.isFinite(requested)) continue;
            var attribute=ForgeRegistries.ATTRIBUTES.getValue(id);
            var instance=attribute==null?null:mob.getAttribute(attribute);
            if(instance==null) continue;
            instance.setBaseValue(attribute.sanitizeValue(requested));
        }
    }

    private static int openRecruitmentProduction(CommandSourceStack src, String colonyId,
                                                   int buildingUid, String unitId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Производство доступно только игроку")); return 0; }
        if (!ModList.get().isLoaded("wf_settle") || !ModList.get().isLoaded("wf_people")) {
            src.sendFailure(Component.literal("Для производства нужны wf_settle и wf_people")); return 0;
        }
        var site = dev.worldforge.settle.mc.SettleMod.recruitmentSiteByUid(
                player.serverLevel(), player.getUUID().toString(), colonyId, buildingUid);
        if (site == null) { src.sendFailure(Component.literal("Здание не готово, не принадлежит вам или ещё не материализовано")); return 0; }
        String buildingType = site.building().def.id;
        List<Object> units = new ArrayList<>();
        for (TroopDefs.Unit unit : DEFS.units.values()) {
            if (!DEFS.recruitmentBuilding(unit).equals(buildingType)) continue;
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("id",unit.id()); row.put("name",unit.name()); row.put("role",unit.role());
            row.put("building",DEFS.recruitmentBuilding(unit)); row.put("cost",DEFS.recruitmentCost(unit).toString());
            units.add(row);
        }
        if (unitId != null && !unitId.isBlank()) units.removeIf(row -> !unitId.equals(((Map<?,?>)row).get("id")));
        List<Object> entityProducts = new ArrayList<>();
        for (TroopDefs.EntityProduct product : DEFS.entityProducts.values()) {
            if ((product.preferredBuilding().equals(buildingType) || product.compatibleBuildings().contains(buildingType))
                    && !site.building().productionProfiles.contains(product.id())) {
                dev.worldforge.settle.mc.SettleMod.attachProductionProfile(player,colonyId,buildingUid,
                        product.id(),product.staffProfession());
            }
            if (site.building().productionProfiles.contains(product.id()))
                dev.worldforge.settle.mc.SettleMod.ensureProductionStaffRole(player.getServer(),site,product.id(),product.staffProfession());
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("id",product.id()); row.put("name",product.name()); row.put("entityType",product.entityTypeId());
            row.put("unitClass",product.unitClass());
            row.put("role",product.role()); row.put("preferredBuilding",product.preferredBuilding());
            row.put("compatibleBuildings",product.compatibleBuildings());
            row.put("staffProfession",product.staffProfession()); row.put("eligibleProfessions",product.eligibleProfessions());
            row.put("cost",product.cost().toString());
            row.put("requiredTicks",product.requiredTicks()); row.put("adapter",product.adapter());
            row.put("behaviorProfile",product.behaviorProfile()); row.put("addToSquad",product.addToSquad());
            Map<String,Object> editableProfile = new LinkedHashMap<>();
            editableProfile.put("id",product.id()); editableProfile.put("name",product.name());
            editableProfile.put("entity_type",product.entityTypeId()); editableProfile.put("unit_class",product.unitClass());
            editableProfile.put("role",product.role()); editableProfile.put("preferred_building",product.preferredBuilding());
            editableProfile.put("compatible_buildings",product.compatibleBuildings());
            editableProfile.put("staff_profession",product.staffProfession());
            editableProfile.put("eligible_professions",product.eligibleProfessions());
            editableProfile.put("cost",product.cost()); editableProfile.put("required_ticks",product.requiredTicks());
            editableProfile.put("adapter",product.adapter()); editableProfile.put("behavior_profile",product.behaviorProfile());
            editableProfile.put("add_to_squad",product.addToSquad());
            editableProfile.put("combat_attributes",product.combatAttributes());
            editableProfile.put("abilities",product.abilities());
            row.put("profileJson",dev.worldforge.mod.Json.write(editableProfile));
            row.put("attached",site.building().productionProfiles.contains(product.id()));
            row.put("recommended",product.preferredBuilding().equals(buildingType)
                    || product.compatibleBuildings().contains(buildingType));
            row.put("staffAvailable",!dev.worldforge.settle.mc.SettleMod
                    .recruitmentInstructorGlobalId(site,product.staffProfession(),product.eligibleProfessions()).isBlank());
            entityProducts.add(row);
        }
        List<Object> candidates = new ArrayList<>();
        if (unitId != null && !unitId.isBlank() && DEFS.units.containsKey(unitId)
                && DEFS.recruitmentBuilding(unitId).equals(buildingType)) {
            for (RecruitmentCandidate person : recruitmentCandidates(unitId, buildingType, "any", 0, 20)) {
                Map<String,Object> row = new LinkedHashMap<>();
                row.put("id",person.characterId()); row.put("name",person.name());
                row.put("profession",person.profession()); row.put("age",person.age()); row.put("skill",person.combatSkill());
                candidates.add(row);
            }
        }
        List<Object> staff = new ArrayList<>();
        for (var worker : site.colony().s.workers) {
            if (worker.building != 0 && worker.building != buildingUid) continue;
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("id",worker.id); row.put("name",worker.name); row.put("profession",worker.profession);
            row.put("role",worker.workRole()); row.put("building",worker.building);
            staff.add(row);
        }
        List<Object> readyEntities = new ArrayList<>();
        for (Entity entity : player.serverLevel().getAllEntities()) {
            if (!(entity instanceof Mob mob) || !mob.isAlive()) continue;
            var data = mob.getPersistentData();
            if (!player.getUUID().toString().equals(data.getString("wf_production_owner"))
                    || !(colonyId + "." + buildingUid).equals(data.getString("wf_production_building"))) continue;
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("uuid",mob.getUUID().toString());
            row.put("profile",data.getString("wf_production_profile"));
            row.put("name",mob.getCustomName() == null ? mob.getType().getDescription().getString()
                    : mob.getCustomName().getString());
            row.put("entityType",String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(mob.getType())));
            row.put("x",mob.getBlockX()); row.put("y",mob.getBlockY()); row.put("z",mob.getBlockZ());
            readyEntities.add(row);
        }
        List<Object> orders = new ArrayList<>();
        String buildingKey = colonyId + "." + buildingUid;
        for (var order : RECRUITMENT.orders()) {
            if (!buildingKey.equals(order.buildingId())) continue;
            Map<String,Object> row = new LinkedHashMap<>();
            row.put("id",order.id()); row.put("unit",order.unitId());
            row.put("candidate",order.candidateCharacterId()); row.put("kind",order.productKind().name());
            row.put("entityType",order.entityTypeId()); row.put("profile",order.productionProfileId());
            row.put("phase",order.phase().name()); row.put("progress",order.progressTicks());
            row.put("required",order.requiredTicks());
            TroopDefs.EntityProduct product = DEFS.entityProducts.get(order.productionProfileId());
            TroopDefs.Unit troopUnit = DEFS.units.get(order.unitId());
            row.put("name",product != null ? product.name() : troopUnit != null ? troopUnit.name() : order.unitId());
            orders.add(row);
        }
        Map<String,Object> payload = new LinkedHashMap<>();
        payload.put("colony",colonyId); payload.put("buildingUid",buildingUid);
        payload.put("buildingName",site.building().def.name); payload.put("buildingType",buildingType);
        payload.put("era","any"); payload.put("units",units); payload.put("entityProducts",entityProducts);
        payload.put("candidates",candidates); payload.put("orders",orders); payload.put("staff",staff);
        payload.put("readyEntities",readyEntities);
        WFNet.sendView(player,"wf_troops:recruitment_production",dev.worldforge.mod.Json.write(payload));
        return 1;
    }

    private static int reserveProductionCommand(CommandSourceStack src, String colonyId, int buildingUid,
                                                String unitId, String candidateId, String era) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        String orderId = createPaidRecruitmentOrder(player,colonyId,buildingUid,unitId,candidateId,era);
        if (orderId.isBlank()) {
            src.sendFailure(Component.literal("Заказ не создан: проверьте здание, инструктора, кандидата и склад поселения"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal("Заказ обучения создан: " + orderId), false);
        return 1;
    }

    private static int assignProductionStaffCommand(CommandSourceStack src, String colonyId,
                                                        int buildingUid, int workerId, String productId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        var colony = dev.worldforge.settle.mc.SettleMod.COLONIES.get(colonyId);
        if (colony == null || colony.s == null || !colony.owner.equals(player.getUUID().toString())
                || !colony.dim.equals(player.serverLevel().dimension().location().toString())
                || colony.actionPersistenceBlocked) {
            src.sendFailure(Component.literal("Поселение недоступно или не принадлежит игроку"));
            return 0;
        }
        var building = colony.s.building(buildingUid);
        var worker = colony.s.worker(workerId);
        TroopDefs.EntityProduct product = DEFS.entityProducts.get(productId);
        String role = product == null ? "" : product.staffProfession();
        if (building == null || worker == null || product == null
                || building.state != dev.worldforge.settle.Building.State.DONE
                || !building.productionProfiles.contains(product.id())
                || !building.productionStaffSlots.containsKey(role)
                || !product.eligibleProfessions().contains(worker.permanentProfession())
                || !worker.canPerform(role)) {
            src.sendFailure(Component.literal("Этот житель не подходит для профильной должности данного производства"));
            return 0;
        }
        try {
            colony.s.assign(workerId,buildingUid,role);
        } catch (RuntimeException rejected) {
            src.sendFailure(Component.literal("Назначение отклонено: " + rejected.getMessage()));
            return 0;
        }
        if (!dev.worldforge.settle.mc.SettleMod.persistActionMutation(player.getServer(),colony)) {
            src.sendFailure(Component.literal("Не удалось сохранить назначение; операции поселения заблокированы до восстановления"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal(worker.name + " назначен: " + role
                + " в " + building.def.name), false);
        return openRecruitmentProduction(src,colonyId,buildingUid,"");
    }

    private static int attachEntityProductionCommand(CommandSourceStack src, String colonyId,
                                                       int buildingUid, String productId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        TroopDefs.EntityProduct product = DEFS.entityProducts.get(productId);
        if (product == null || !dev.worldforge.settle.mc.SettleMod.attachProductionProfile(
                player,colonyId,buildingUid,productId,product.staffProfession())) {
            src.sendFailure(Component.literal("Не удалось подключить профиль к зданию"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal("Профиль " + product.name()
                + " подключён. Назначьте специалиста " + product.staffProfession() + " в карточке здания."), false);
        return openRecruitmentProduction(src,colonyId,buildingUid,"");
    }

    private static int reserveEntityProductionCommand(CommandSourceStack src, String colonyId,
                                                       int buildingUid, String productId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        String orderId = createPaidEntityProductionOrder(player,colonyId,buildingUid,productId);
        if (orderId.isBlank()) {
            src.sendFailure(Component.literal("Заказ не создан: проверьте здание, специалиста, профиль и склад поселения"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal("Производство сущности запущено: " + orderId), false);
        return 1;
    }

    private static int replaceProductionInstructorCommand(CommandSourceStack src, String orderId, int workerId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        var order = RECRUITMENT.get(orderId);
        if (order == null || !order.ownerId().equals(player.getUUID().toString())
                || order.phase() != RecruitmentQueue.Phase.BLOCKED_INSTRUCTOR
                || order.productKind() != RecruitmentQueue.ProductKind.ENTITY_TYPE) {
            src.sendFailure(Component.literal("Заказ не ожидает замены специалиста")); return 0;
        }
        int split = order.buildingId().lastIndexOf('.');
        if (split <= 0) { src.sendFailure(Component.literal("Некорректная привязка заказа")); return 0; }
        String colonyId = order.buildingId().substring(0, split);
        int buildingUid;
        try { buildingUid = Integer.parseInt(order.buildingId().substring(split + 1)); }
        catch (NumberFormatException invalid) { src.sendFailure(Component.literal("Некорректное здание заказа")); return 0; }
        var colony = dev.worldforge.settle.mc.SettleMod.COLONIES.get(colonyId);
        if (colony == null || colony.s == null || colony.actionPersistenceBlocked
                || !colony.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Поселение недоступно")); return 0;
        }
        var worker = colony.s.worker(workerId);
        var building = colony.s.building(buildingUid);
        TroopDefs.EntityProduct product = DEFS.entityProducts.get(order.productionProfileId());
        if (worker == null || building == null || product == null
                || !building.productionProfiles.contains(product.id())
                || !product.eligibleProfessions().contains(worker.permanentProfession())
                || !worker.canPerform(product.staffProfession())
                || (worker.building != 0 && worker.building != buildingUid)) {
            src.sendFailure(Component.literal("Житель не подходит для этой профильной должности")); return 0;
        }
        String characterId = worker.person == null ? "" : worker.person;
        if (characterId.isBlank()) { src.sendFailure(Component.literal("У жителя нет канонического Character UUID")); return 0; }
        try (PersonBinding person = acquirePersonGlobal(characterId)) {
            if (person == null || person.character() == null || !person.character().alive
                    || !characterId.equals(person.character().globalId)) {
                src.sendFailure(Component.literal("Канонический Character недоступен или погиб")); return 0;
            }
        } catch (RuntimeException unavailable) {
            src.sendFailure(Component.literal("Не удалось проверить канонического Character")); return 0;
        }
        try {
            colony.s.assign(workerId, buildingUid, product.staffProfession());
        } catch (RuntimeException rejected) {
            src.sendFailure(Component.literal("Назначение отклонено: " + rejected.getMessage())); return 0;
        }
        if (!dev.worldforge.settle.mc.SettleMod.persistActionMutation(player.getServer(), colony)) {
            src.sendFailure(Component.literal("Не удалось сохранить назначение специалиста")); return 0;
        }
        if (!RECRUITMENT.replaceInstructor(orderId, characterId) || !saveDurably()) {
            actionPersistenceBlocked = true;
            src.sendFailure(Component.literal("Назначение сохранено, но журнал заказа заблокирован для безопасного восстановления"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal("Специалист заказа заменён; производство продолжится с сохранённого прогресса"), false);
        return openRecruitmentProduction(src, colonyId, buildingUid, "");
    }

    private static int cancelProductionCommand(CommandSourceStack src, String orderId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception failure) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        var order = RECRUITMENT.get(orderId);
        if (order == null || !order.ownerId().equals(player.getUUID().toString())
                || !cancelRecruitmentOrder(orderId)) {
            src.sendFailure(Component.literal("Отмена заказа отклонена")); return 0;
        }
        refundRecruitmentOrder(RECRUITMENT.get(orderId));
        src.sendSuccess(() -> Component.literal("Заказ отменён; возврат ресурсов будет завершён журналом поселения"), false);
        return 1;
    }

    /** Idempotent refunds use the settlement's existing treasury receipt API, not an in-memory stock edit. */
    private static boolean refundRecruitmentOrder(dev.worldforge.troops.RecruitmentQueue.Order order) {
        if (order == null || order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.REFUND_PENDING
                || !ModList.get().isLoaded("wf_settle")) return false;
        int split = order.buildingId().lastIndexOf('.');
        if (split <= 0) return false;
        String colonyId = order.buildingId().substring(0,split);
        var colony = dev.worldforge.settle.mc.SettleMod.COLONIES.get(colonyId);
        if (colony == null || colony.s == null) return false;
        for (var entry : order.reservedResources().entrySet()) {
            if (!colony.s.addOnce(entry.getKey(),entry.getValue(),"recruitment-refund:"+order.id())) return false;
        }
        if (!dev.worldforge.settle.mc.SettleMod.persistActionMutation(server,colony)) return false;
        if (!RECRUITMENT.completeRefund(order.id()) || !saveDurably()) {
            actionPersistenceBlocked = true;
            return false;
        }
        return true;
    }

    /** Applies the authored physical loadout/effects to the actual Forge Mob; safe to replay after chunk reload. */
    private static void applyEntityProductLoadout(Mob mob, TroopDefs.EntityProduct product) {
        if (mob == null || product == null || mob.level().isClientSide
                || mob.getPersistentData().getBoolean("wf_production_loadout_applied")) return;
        Map<String, net.minecraft.world.entity.EquipmentSlot> slots = Map.of(
                "mainhand", net.minecraft.world.entity.EquipmentSlot.MAINHAND,
                "offhand", net.minecraft.world.entity.EquipmentSlot.OFFHAND,
                "head", net.minecraft.world.entity.EquipmentSlot.HEAD,
                "chest", net.minecraft.world.entity.EquipmentSlot.CHEST,
                "legs", net.minecraft.world.entity.EquipmentSlot.LEGS,
                "feet", net.minecraft.world.entity.EquipmentSlot.FEET);
        String selectedVariantId = mob.getPersistentData().getString("wf_production_variant");
        TroopDefs.LoadoutVariant selectedVariant = product.loadoutVariants().stream()
                .filter(variant -> variant.id().equals(selectedVariantId)).findFirst().orElse(null);
        if (selectedVariant == null && !product.loadoutVariants().isEmpty()) {
            int totalWeight = product.loadoutVariants().stream().mapToInt(TroopDefs.LoadoutVariant::weight).sum();
            int roll = mob.getRandom().nextInt(totalWeight);
            for (TroopDefs.LoadoutVariant variant : product.loadoutVariants()) {
                roll -= variant.weight();
                if (roll < 0) { selectedVariant = variant; break; }
            }
            if (selectedVariant != null) mob.getPersistentData().putString("wf_production_variant", selectedVariant.id());
        }
        Map<String,String> authoredEquipment = new LinkedHashMap<>(product.equipment());
        if (selectedVariant != null) authoredEquipment.putAll(selectedVariant.equipment());
        for (var entry : slots.entrySet()) {
            String itemId = authoredEquipment.get(entry.getKey());
            if (itemId == null) continue;
            ResourceLocation key = ResourceLocation.tryParse(itemId);
            net.minecraft.world.item.Item item = key == null ? null : ForgeRegistries.ITEMS.getValue(key);
            if (item == null || item == net.minecraft.world.item.Items.AIR) {
                LOGGER.warn("wf_troops: profile {} references unavailable equipment {}", product.id(), itemId);
                continue;
            }
            net.minecraft.world.item.ItemStack stack = new net.minecraft.world.item.ItemStack(item);
            for (TroopDefs.EnchantmentProfile authored : product.enchantments().getOrDefault(entry.getKey(), List.of())) {
                ResourceLocation enchantmentId = ResourceLocation.tryParse(authored.id());
                net.minecraft.world.item.enchantment.Enchantment enchantment = enchantmentId == null ? null
                        : ForgeRegistries.ENCHANTMENTS.getValue(enchantmentId);
                if (enchantment == null || !enchantment.canEnchant(stack)) {
                    LOGGER.warn("wf_troops: profile {} has incompatible enchantment {} for {}",
                            product.id(), authored.id(), entry.getKey());
                    continue;
                }
                stack.enchant(enchantment, Math.min(authored.level(), enchantment.getMaxLevel()));
            }
            mob.setItemSlot(entry.getValue(), stack);
        }
        for (TroopDefs.EffectProfile effect : product.effects()) {
            ResourceLocation key = ResourceLocation.tryParse(effect.id());
            net.minecraft.world.effect.MobEffect type = key == null ? null : ForgeRegistries.MOB_EFFECTS.getValue(key);
            if (type == null) {
                LOGGER.warn("wf_troops: profile {} references unavailable effect {}", product.id(), effect.id());
                continue;
            }
            if (!mob.hasEffect(type))
                mob.addEffect(new net.minecraft.world.effect.MobEffectInstance(type, effect.duration(), effect.amplifier(),
                        false, true, true));
        }
        // Vanilla persists ItemStacks and active effects in entity NBT. Do not recreate
        // pristine gear on every chunk reload and erase durability or player-issued changes.
        mob.getPersistentData().putBoolean("wf_production_loadout_applied", true);
    }

    private static void processRecruitmentTraining() {
        if (server == null || actionPersistenceBlocked || militaryLoadFailed
                || !ModList.get().isLoaded("wf_settle")) return;
        int budget = 4;
        for (var order : RECRUITMENT.orders()) {
            if (budget <= 0) break;
            if (order.productKind() == RecruitmentQueue.ProductKind.ENTITY_TYPE
                    && order.phase() != RecruitmentQueue.Phase.PAYMENT_PENDING
                    && order.phase() != RecruitmentQueue.Phase.REFUND_PENDING
                    && order.phase() != RecruitmentQueue.Phase.SPAWNING
                    && order.phase() != RecruitmentQueue.Phase.COMMITTED) {
                TroopDefs.EntityProduct referenced = DEFS.entityProducts.get(order.productionProfileId());
                ResourceLocation referencedKey = ResourceLocation.tryParse(order.entityTypeId());
                EntityType<?> referencedType = referencedKey == null ? null
                        : ForgeRegistries.ENTITY_TYPES.getValue(referencedKey);
                if (referenced == null || !referenced.entityTypeId().equals(order.entityTypeId())
                        || referencedType == null) {
                    if (RECRUITMENT.cancel(order.id())) {
                        budget--;
                        if (!saveDurably()) {
                            actionPersistenceBlocked = true;
                            LOGGER.error("wf_troops: could not persist refund transition for unavailable entity profile/order {}",order.id());
                            return;
                        }
                    }
                    continue;
                }
            }
            if (order.productKind() == RecruitmentQueue.ProductKind.ENTITY_TYPE
                    && order.phase() == RecruitmentQueue.Phase.SPAWNING) {
                TroopDefs.EntityProduct stagedProfile = DEFS.entityProducts.get(order.productionProfileId());
                if (stagedProfile == null || !stagedProfile.entityTypeId().equals(order.entityTypeId())) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: SPAWNING order {} references a missing/changed profile; refusing refund or duplicate spawn",order.id());
                    return;
                }
            }
            if (order.productKind() == RecruitmentQueue.ProductKind.RESIDENT_TROOP
                    && ModList.get().isLoaded("wf_people")
                    && order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.SPAWNING
                    && order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.COMMITTED) {
                boolean candidateAlive;
                try (PersonBinding candidate = acquirePersonGlobal(order.candidateCharacterId())) {
                    candidateAlive = candidate != null && candidate.character() != null && candidate.character().alive;
                } catch (RuntimeException unavailable) { candidateAlive = false; }
                if (!candidateAlive && order.phase()
                        != dev.worldforge.troops.RecruitmentQueue.Phase.PAYMENT_PENDING) {
                    RECRUITMENT.cancelForDeadCandidate(order.candidateCharacterId());
                    if (!saveDurably()) {
                        actionPersistenceBlocked = true;
                        return;
                    }
                    continue;
                }
                // PAYMENT_PENDING must still replay its treasury operation even if the
                // candidate died: only after the debit receipt is durable can the next
                // pass move the order into REFUND_PENDING without losing or duplicating funds.
            }
            if (order.phase() == dev.worldforge.troops.RecruitmentQueue.Phase.PAYMENT_PENDING) {
                int split = order.buildingId().lastIndexOf('.');
                if (split <= 0) continue;
                String colonyId = order.buildingId().substring(0,split);
                var colony = dev.worldforge.settle.mc.SettleMod.COLONIES.get(colonyId);
                if (colony == null || colony.s == null) continue;
                // Always replay the stable treasury receipt. A prior debit may already be
                // reflected in stock even though PAYMENT_PENDING was not checkpointed.
                budget--;
                if (dev.worldforge.settle.mc.SettleMod.payRecruitmentOnce(
                        colonyId,order.reservedResources(),"recruitment:"+order.id(),server)) {
                    if (!RECRUITMENT.markPaid(order.id()) || !saveDurably()) actionPersistenceBlocked = true;
                }
                continue;
            }
            if (order.phase() == dev.worldforge.troops.RecruitmentQueue.Phase.REFUND_PENDING) {
                budget--; refundRecruitmentOrder(order); continue;
            }
            if (order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.TRAINING
                    && order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.RESERVED
                    && order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.READY
                    && order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.SPAWNING) continue;
            int split = order.buildingId().lastIndexOf('.');
            if (split <= 0) continue;
            String colonyId = order.buildingId().substring(0,split);
            int uid;
            try { uid = Integer.parseInt(order.buildingId().substring(split+1)); }
            catch (NumberFormatException invalid) { continue; }
            var colony = dev.worldforge.settle.mc.SettleMod.COLONIES.get(colonyId);
            if (colony == null || colony.s == null) continue;
            ServerLevel level = colony.level(server);
            if (level == null) continue;
            if (order.productKind() == RecruitmentQueue.ProductKind.ENTITY_TYPE
                    && order.phase() == RecruitmentQueue.Phase.SPAWNING) {
                TroopDefs.EntityProduct recovering = DEFS.entityProducts.get(order.productionProfileId());
                RecruitmentQueue.SpawnLocation saved = RECRUITMENT.spawnLocation(order.id());
                RecruitmentQueue.SpawnContext context = RECRUITMENT.spawnContext(order.id());
                if (recovering == null || !recovering.entityTypeId().equals(order.entityTypeId())
                        || saved == null || context == null) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: entity production {} has an incomplete SPAWNING receipt",order.id());
                    return;
                }
                ServerLevel savedLevel = null;
                for (ServerLevel candidate : server.getAllLevels()) {
                    if (candidate.dimension().location().toString().equals(saved.dimension())) {
                        savedLevel = candidate;
                        break;
                    }
                }
                if (savedLevel == null || !savedLevel.hasChunkAt(new BlockPos(saved.x(),saved.y(),saved.z()))) continue;
                budget--;
                finalizeEntityProductionOrder(order.id(),savedLevel,
                        new BlockPos(saved.x(),saved.y(),saved.z()),context.realm());
                continue;
            }
            var site = dev.worldforge.settle.mc.SettleMod.recruitmentSiteByUid(
                    level,order.ownerId(),colonyId,uid);
            if (order.productKind() == RecruitmentQueue.ProductKind.ENTITY_TYPE) {
                TroopDefs.EntityProduct product = DEFS.entityProducts.get(order.productionProfileId());
                if (site == null || product == null || !product.entityTypeId().equals(order.entityTypeId())) continue;
                String currentInstructor = (site.building().def.jobs.containsKey(product.staffProfession())
                        || site.building().productionStaffSlots.containsKey(product.staffProfession()))
                        ? dev.worldforge.settle.mc.SettleMod.recruitmentInstructorGlobalId(
                                site, product.staffProfession(), product.eligibleProfessions()) : "";
                if (currentInstructor.isBlank() || !order.instructorCharacterId().equals(currentInstructor)) {
                    if (RECRUITMENT.blockOrderForUnavailableInstructor(order.id()) && !saveDurably()) {
                        actionPersistenceBlocked = true;
                        LOGGER.error("wf_troops: could not persist entity production staff block for {}", order.id());
                        return;
                    }
                    continue;
                }
                budget--;
                if (order.phase() == RecruitmentQueue.Phase.RESERVED) {
                    beginRecruitmentOrder(order.id());
                    continue;
                }
                if (order.phase() == RecruitmentQueue.Phase.TRAINING) {
                    advanceRecruitmentOrder(order.id(),10);
                    var updated = RECRUITMENT.get(order.id());
                    if (updated != null && updated.phase() == RecruitmentQueue.Phase.READY && !saveDurably()) {
                        actionPersistenceBlocked = true;
                        return;
                    }
                }
                var readyEntity = RECRUITMENT.get(order.id());
                if (readyEntity != null && readyEntity.phase() == RecruitmentQueue.Phase.READY)
                    finalizeEntityProductionOrder(readyEntity.id(),level,site.spawn(),
                            dev.worldforge.settle.mc.SettleMod.realmOf(colony));
                continue;
            }
            TroopDefs.Unit trainingUnit = DEFS.units.get(order.unitId());
            String instructorRole = trainingUnit == null ? "" : switch (trainingUnit.role()) {
                case "cavalry" -> "stablehand";
                case "siege" -> "siege_engineer";
                case "support" -> site != null && site.building().def.jobs.containsKey("trainer") ? "trainer" : "healer";
                default -> "trainer";
            };
            // A missing/unloaded building is a temporary world-availability condition:
            // do not misclassify it as instructor death. Once the exact building is available,
            // however, a missing/reassigned instructor blocks this order in both RESERVED
            // and TRAINING so the candidate cannot remain silently reserved forever.
            if (site == null) continue;
            String currentInstructor = instructorRole.isBlank() || !site.building().def.jobs.containsKey(instructorRole)
                    ? "" : dev.worldforge.settle.mc.SettleMod.recruitmentInstructorGlobalId(site,instructorRole);
            if (currentInstructor.isBlank()
                    || !order.instructorCharacterId().equals(currentInstructor)) {
                if (RECRUITMENT.blockOrderForUnavailableInstructor(order.id()) && !saveDurably()) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: could not persist instructor block for recruitment {}", order.id());
                    return;
                }
                continue;
            }
            budget--;
            if (order.phase() == dev.worldforge.troops.RecruitmentQueue.Phase.RESERVED) {
                beginRecruitmentOrder(order.id()); continue;
            }
            if (order.phase() == dev.worldforge.troops.RecruitmentQueue.Phase.TRAINING) {
                advanceRecruitmentOrder(order.id(),10);
                var updated = RECRUITMENT.get(order.id());
                if (updated != null && updated.phase() == dev.worldforge.troops.RecruitmentQueue.Phase.READY)
                    saveDurably();
            }
            var ready = RECRUITMENT.get(order.id());
            if (ready != null && ready.phase() == dev.worldforge.troops.RecruitmentQueue.Phase.READY) {
                finalizeRecruitmentOrder(ready.id(),level,site.spawn(),
                        dev.worldforge.settle.mc.SettleMod.realmOf(colony),null);
            }
        }
    }

    /** Durable, idempotent transition from RESERVED to TRAINING. */
    public static synchronized boolean beginRecruitmentOrder(String orderId) {
        if (server == null || actionPersistenceBlocked || militaryLoadFailed) return false;
        if (!RECRUITMENT.begin(orderId)) return false;
        if (saveDurably()) return true;
        actionPersistenceBlocked = true;
        return false;
    }

    /** Durable monotonic training progress; duplicate/zero work is a no-op. */
    public static synchronized boolean advanceRecruitmentOrder(String orderId, int workTicks) {
        if (server == null || actionPersistenceBlocked || militaryLoadFailed || workTicks <= 0) return false;
        if (!RECRUITMENT.advance(orderId, workTicks)) return false;
        if (saveDurably()) return true;
        actionPersistenceBlocked = true;
        return false;
    }

    /** Durable cancellation receipt. Resource refund is performed only by the settlement payment adapter. */
    public static synchronized boolean cancelRecruitmentOrder(String orderId) {
        if (server == null || actionPersistenceBlocked || militaryLoadFailed) return false;
        if (!RECRUITMENT.cancel(orderId)) return false;
        if (saveDurably()) return true;
        actionPersistenceBlocked = true;
        return false;
    }

    /**
     * Finalizes a READY recruitment order into one physical soldier while preserving the
     * resident's global Character UUID. The caller supplies the authoritative building
     * spawn position on every retry; no chunk is force-loaded.
     *
     * SPAWNING is persisted before entity creation. The physical UUID is deterministic
     * from the order UUID, so a retry in a loaded chunk can only discover/reuse that body.
     * The optional ArmyRef must identify an already-existing strategic army in this world.
     */
    public static synchronized boolean finalizeRecruitmentOrder(
            String orderId, ServerLevel level, BlockPos spawnPos, String realm,
            dev.worldforge.troops.ArmyRef armyRef) {
        if (orderId == null || level == null || level.isClientSide || spawnPos == null
                || server == null || actionPersistenceBlocked || militaryLoadFailed
                || !ModList.get().isLoaded("wf_people") || !level.hasChunkAt(spawnPos)) return false;
        var order = RECRUITMENT.get(orderId);
        if (order == null || (order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.READY
                && order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.SPAWNING)) return false;
        TroopDefs.Unit unit = DEFS.units.get(order.unitId());
        if (unit == null) return false;

        UUID physicalId = UUID.nameUUIDFromBytes(
                ("wf-recruitment:" + order.id()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String entityId = physicalId.toString();
        if (order.phase() == dev.worldforge.troops.RecruitmentQueue.Phase.READY) {
            if (!RECRUITMENT.stageSpawn(order.id(), entityId, level.dimension().location().toString(),
                    spawnPos.getX(), spawnPos.getY(), spawnPos.getZ(), realm, armyRef)) return false;
            if (!saveDurably()) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: could not persist SPAWNING receipt for recruitment {}", order.id());
                return false;
            }
        } else {
            if (!entityId.equals(RECRUITMENT.spawnEntityId(order.id()))) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: recruitment {} has a conflicting physical UUID receipt", order.id());
                return false;
            }
            var location = RECRUITMENT.spawnLocation(order.id());
            var context = RECRUITMENT.spawnContext(order.id());
            if (location == null || context == null
                    || !location.dimension().equals(level.dimension().location().toString())
                    || location.x() != spawnPos.getX() || location.y() != spawnPos.getY()
                    || location.z() != spawnPos.getZ()
                    || !context.realm().equals(realm == null ? "" : realm.trim())
                    || !Objects.equals(context.armyWorldId(), armyRef == null ? "" : armyRef.worldId().toString())
                    || !Objects.equals(context.armyMapId(), armyRef == null ? "" : armyRef.mapId())
                    || context.armyId() != (armyRef == null ? 0 : armyRef.armyId())) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: recruitment {} retried with a different spawn location/context", order.id());
                return false;
            }
        }

        TroopEntity troop = null;
        for (ServerLevel candidateLevel : server.getAllLevels()) {
            Entity found = candidateLevel.getEntity(physicalId);
            if (found == null) continue;
            if (!(found instanceof TroopEntity existing)
                    || !order.candidateCharacterId().equals(existing.characterId)
                    || !order.unitId().equals(existing.unitId())) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: staged recruitment UUID {} is occupied by a conflicting entity", entityId);
                return false;
            }
            troop = existing;
            break;
        }

        if (troop == null) {
            // A saved SPAWNING receipt can outlive a crash before entity insertion. Recreate
            // only in its original dimension and exact block position; never teleport a
            // partially finalized recruit to whichever building called the retry.
            var staged = RECRUITMENT.spawnLocation(order.id());
            if (staged == null || !staged.dimension().equals(level.dimension().location().toString())
                    || staged.x() != spawnPos.getX() || staged.y() != spawnPos.getY()
                    || staged.z() != spawnPos.getZ()) return false;
            TroopEntity created = TROOP.get().create(level);
            if (created == null) return false;
            created.setUUID(physicalId);
            created.setCharacterId(order.candidateCharacterId());
            created.deferCharacterBinding = true;
            created.setNoAi(true);
            created.setup(unit, order.ownerId());
            created.realm = realm == null ? "" : realm;
            created.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(),
                    spawnPos.getZ() + 0.5D, 0.0F, 0.0F);
            created.setPersistenceRequired();
            if (!level.addFreshEntity(created)) {
                created.discard();
                return false;
            }
            troop = created;
        }

        // Existing API deliberately binds only an already-existing Character. It also
        // removes the civilian worker duty and preserves the pre-military profession.
        troop.setInvulnerable(true);
        troop.setNoAi(true);
        if (!assignExistingCharacter(troop, order.candidateCharacterId())) return false;
        troop.deferCharacterBinding = false;
        // The resident is removed from the settlement worker projection by the existing
        // military-transfer adapter. Persist that side before acknowledging recruitment;
        // otherwise a reload could count the same UUID as both worker and soldier.
        if (ModList.get().isLoaded("wf_settle")
                && !dev.worldforge.settle.mc.SettleMod.persistActionMutation(server)) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: settlement worker departure for recruitment {} is not durable",
                    order.id());
            return false;
        }

        String squadId = "recruit-" + order.id();
        Squads.Squad squad;
        try {
            squad = SQUADS.createWithId(squadId, order.ownerId(),
                    "Новый отряд · " + unit.name(), realm,
                    troop.getX(), troop.getZ(), List.of(entityId));
            troop.setSquadId(squad.id);
            if (armyRef != null) {
                // Never synthesize a second strategic army during recruitment. The caller
                // must pass a reference to an army already present in the canonical hierarchy.
                ArmyHierarchy.ArmyNode army = HIERARCHY.army(armyRef);
                if (army == null || !army.owner.equals(order.ownerId())
                        || !Objects.equals(army.realm, realm == null ? "" : realm)) return false;
                troop.armyId = armyRef.armyId();
                ArmyHierarchy.Corps corps = HIERARCHY.defaultCorps(armyRef);
                if (!HIERARCHY.assignSquad(corps.id, squad.id, SQUADS)) return false;
            }
        } catch (RuntimeException conflict) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: could not attach recruitment {} to canonical squad/hierarchy: {}",
                    order.id(), conflict.toString(), conflict);
            return false;
        }

        try (PersonBinding binding = acquirePersonGlobal(order.candidateCharacterId())) {
            if (binding == null || !binding.character().alive
                    || !PeopleMod.persistCharacter(binding.character(), server)) return false;
        } catch (RuntimeException failure) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: could not persist recruited Character {}: {}",
                    order.candidateCharacterId(), failure.toString(), failure);
            return false;
        }

        // Persist both canonical people state and physical entity/squad before the queue
        // is allowed to release its candidate reservation as COMMITTED.
        if (!saveDurably() || !server.saveEverything(true, true, true)) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: recruitment {} physical/person state is not yet durable", order.id());
            return false;
        }
        troop.setInvulnerable(false);
        troop.setNoAi(false);
        if (!RECRUITMENT.completeSpawn(order.id(), entityId) || !saveDurably()) {
            troop.setInvulnerable(true);
            troop.setNoAi(true);
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: recruitment {} could not persist COMMITTED receipt", order.id());
            return false;
        }
        return true;
    }

    /** Convenience overload for a recruit not yet assigned to a strategic army. */
    public static synchronized boolean finalizeRecruitmentOrder(
            String orderId, ServerLevel level, BlockPos spawnPos, String realm) {
        return finalizeRecruitmentOrder(orderId, level, spawnPos, realm, null);
    }

    /** Select an existing owner/realm/map-scoped army only when the match is unambiguous. */
    private static ArmyRef compatibleExistingProductionArmy(ServerLevel level, String owner, String realm) {
        if (level == null || owner == null || owner.isBlank()) return null;
        MapData map = EditorManager.dataFor(level);
        if (map == null || map.name == null || map.name.isBlank()) return null;
        List<ArmyHierarchy.ArmyNode> matches = HIERARCHY.armies().stream()
                .filter(army -> owner.equals(army.owner)
                        && Objects.equals(army.realm, realm == null ? "" : realm)
                        && army.ref.mapId().equals(map.name))
                .toList();
        return matches.size() == 1 ? matches.get(0).ref : null;
    }

    /** Crash-safe physical spawn of the original Forge Mob EntityType. */
    public static synchronized boolean finalizeEntityProductionOrder(
            String orderId, ServerLevel level, BlockPos spawnPos, String realm) {
        if (orderId == null || level == null || level.isClientSide || spawnPos == null || server == null
                || actionPersistenceBlocked || militaryLoadFailed || !level.hasChunkAt(spawnPos)) return false;
        RecruitmentQueue.Order order = RECRUITMENT.get(orderId);
        if (order == null || order.productKind() != RecruitmentQueue.ProductKind.ENTITY_TYPE
                || (order.phase() != RecruitmentQueue.Phase.READY && order.phase() != RecruitmentQueue.Phase.SPAWNING))
            return false;
        TroopDefs.EntityProduct product = DEFS.entityProducts.get(order.productionProfileId());
        if (product == null || !product.entityTypeId().equals(order.entityTypeId())) return false;
        ResourceLocation key = ResourceLocation.tryParse(order.entityTypeId());
        EntityType<?> type = key == null ? null : ForgeRegistries.ENTITY_TYPES.getValue(key);
        if (type == null || !order.entityTypeId().equals(String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(type)))) return false;
        UUID physicalId = UUID.nameUUIDFromBytes(
                ("wf-entity-production:" + order.id()).getBytes(StandardCharsets.UTF_8));
        String entityId = physicalId.toString();
        ArmyRef stagedArmy = null;
        if (order.phase() == RecruitmentQueue.Phase.READY) {
            stagedArmy = product.addToSquad() && "external_mob".equals(product.adapter())
                    ? compatibleExistingProductionArmy(level,order.ownerId(),realm) : null;
            if (!RECRUITMENT.stageSpawn(order.id(), entityId, level.dimension().location().toString(),
                    spawnPos.getX(), spawnPos.getY(), spawnPos.getZ(), realm, stagedArmy)) return false;
            if (!saveDurably()) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: could not persist entity SPAWNING receipt for {}", order.id());
                return false;
            }
        } else {
            var location = RECRUITMENT.spawnLocation(order.id());
            var context = RECRUITMENT.spawnContext(order.id());
            if (!entityId.equals(RECRUITMENT.spawnEntityId(order.id())) || location == null || context == null
                    || !location.dimension().equals(level.dimension().location().toString())
                    || location.x() != spawnPos.getX() || location.y() != spawnPos.getY() || location.z() != spawnPos.getZ()
                    || !context.realm().equals(realm == null ? "" : realm.trim())) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: entity production {} retried with a conflicting spawn receipt", order.id());
                return false;
            }
        }
        var savedContext = RECRUITMENT.spawnContext(order.id());
        ArmyRef stagedArmyRef = null;
        if (savedContext != null && savedContext.hasArmy()) {
            try {
                dev.worldforge.mod.identity.WorldId worldId =
                        dev.worldforge.mod.identity.WorldId.parse(savedContext.armyWorldId());
                if (!Objects.equals(worldId,WorldForgeMod.worldId())) return false;
                stagedArmyRef = new ArmyRef(worldId,savedContext.armyMapId(),savedContext.armyId());
                ArmyHierarchy.ArmyNode army = HIERARCHY.army(stagedArmyRef);
                MapData map = EditorManager.dataFor(level);
                if (army == null || !army.owner.equals(order.ownerId())
                        || !Objects.equals(army.realm,realm == null ? "" : realm)
                        || map == null || !map.name.equals(stagedArmyRef.mapId())) return false;
            } catch (RuntimeException invalidContext) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: entity production {} has invalid saved army context",order.id(),invalidContext);
                return false;
            }
        }
        Mob mob = null;
        for (ServerLevel candidateLevel : server.getAllLevels()) {
            Entity found = candidateLevel.getEntity(physicalId);
            if (found == null) continue;
            if (!(found instanceof Mob existing)
                    || !order.entityTypeId().equals(String.valueOf(ForgeRegistries.ENTITY_TYPES.getKey(existing.getType())))) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: entity production UUID {} is occupied by a different entity type", entityId);
                return false;
            }
            mob = existing;
            break;
        }
        if (mob == null) {
            var location = RECRUITMENT.spawnLocation(order.id());
            if (location == null || !location.dimension().equals(level.dimension().location().toString())
                    || location.x() != spawnPos.getX() || location.y() != spawnPos.getY() || location.z() != spawnPos.getZ())
                return false;
            Entity created = type.create(level);
            if (!(created instanceof Mob createdMob)) {
                if (created != null) created.discard();
                return false;
            }
            createdMob.setUUID(physicalId);
            createdMob.moveTo(spawnPos.getX() + 0.5D, spawnPos.getY(), spawnPos.getZ() + 0.5D, 0.0F, 0.0F);
            createdMob.setPersistenceRequired();
            if (!level.addFreshEntity(createdMob)) {
                createdMob.discard();
                return false;
            }
            mob = createdMob;
        }
        mob.getPersistentData().putString("wf_production_order",order.id());
        mob.getPersistentData().putString("wf_production_profile",product.id());
        mob.getPersistentData().putString("wf_production_owner",order.ownerId());
        mob.getPersistentData().putString("wf_production_building",order.buildingId());
        if (ModList.get().isLoaded("wf_people")) {
            if (!ensureProductionCharacter(mob, product)) {
                LOGGER.error("wf_troops: production {} could not bind canonical Character to entity {}",
                        order.id(), mob.getUUID());
                return false;
            }
            if (!applyProductionCharacterAttributes(mob)) {
                LOGGER.error("wf_troops: canonical Character attributes could not be projected for production {} / {}",
                        order.id(), mob.getUUID());
                return false;
            }
            // Explicit product values intentionally override only matching canonical base attributes.
            dev.worldforge.people.mc.MobCharacterAttributes.applyProductionCombatProfile(
                    mob, product.combatAttributes(), product.abilities());
        }
        applyEntityProductLoadout(mob, product);
        if (!"none".equals(product.adapter())) {
            if (!"external_mob".equals(product.adapter())
                    || !ExternalMobController.adopt(mob,order.ownerId(),product.role())
                    || !ExternalMobController.setProfile(mob,product.behaviorProfile())) return false;
            if (product.addToSquad()) {
                String squadId = "entity.production." + order.id();
                Squads.Squad squad = SQUADS.createExternalOnlyWithId(squadId,order.ownerId(),
                        product.name(),realm,mob.getX(),mob.getZ());
                if (!ExternalMobController.enlist(mob,order.ownerId(),squad.id,product.role())) return false;
                if (stagedArmyRef != null) {
                    ArmyHierarchy.ArmyNode army = HIERARCHY.army(stagedArmyRef);
                    if (army == null || !army.owner.equals(order.ownerId())
                            || !Objects.equals(army.realm,realm == null ? "" : realm)) return false;
                    ArmyHierarchy.Corps corps = HIERARCHY.defaultCorps(stagedArmyRef);
                    if (!HIERARCHY.assignSquad(corps.id,squad.id,SQUADS)) return false;
                }
            }
        }
        if (!saveDurably() || !server.saveEverything(true,true,true)) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: entity production {} physical entity/roster is not durable yet",order.id());
            return false;
        }
        if (!RECRUITMENT.completeSpawn(order.id(),entityId) || !saveDurably()) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: entity production {} could not persist COMMITTED receipt",order.id());
            return false;
        }
        return true;
    }

    /**
     * Bounded world-wide candidate query over the canonical CharacterAuthority.
     * Identity pages contain UUID references only; each selected Character is leased and
     * released inside this method, so screens cannot pin population records across ticks.
     */
    public static List<RecruitmentCandidate> recruitmentCandidates(String unitId, String buildingId,
                                                                     String era, int offset, int limit) {
        if (offset < 0 || limit < 0 || limit > 128)
            throw new IllegalArgumentException("candidate page must be between 0 and 128 rows");
        TroopDefs.Unit unit = DEFS.units.get(unitId);
        if (unit == null || limit == 0 || !ModList.get().isLoaded("wf_people")) return List.of();
        var authority = PeopleMod.authority();
        if (authority == null) return List.of();
        List<RecruitmentCandidate> result = new ArrayList<>();
        int count = authority.identityCount();
        int cursor = offset;
        while (cursor < count && result.size() < limit) {
            List<dev.worldforge.people.CharacterIdentity> page =
                    authority.identityPage(cursor, Math.min(64, count - cursor));
            if (page.isEmpty()) break;
            cursor += page.size();
            for (var identity : page) {
                if (result.size() >= limit) break;
                try (var lease = authority.acquire(identity)) {
                    if (lease == null) continue;
                    Character person = lease.get();
                    RecruitmentEligibility.Result eligibility = RecruitmentEligibility.evaluate(
                            person, unit, DEFS.recruitmentBuilding(unit), buildingId, era,
                            PeopleMod.YEAR, RECRUITMENT);
                    if (!eligibility.eligible()) continue;
                    result.add(new RecruitmentCandidate(person.globalId, person.name,
                            PopulationSimulation.profession(person),
                            PopulationSimulation.skillRank(person, "combat"),
                            PopulationSimulation.age(person, PeopleMod.YEAR), identity.mapId()));
                }
            }
        }
        return List.copyOf(result);
    }

    /** Shared character identity, soldier duty, profession, combat XP and skill ranks. */
    static void syncPerson(TroopEntity troop) {
        try (PersonBinding binding = bindPerson(troop, true)) {
            if (binding == null) return;
            Character person = binding.character();
            CharacterRegistry registry = binding.registry();
            boolean changed = false;
            String profession = troop.unitId() == null || troop.unitId().isBlank() ? "soldier" : troop.unitId();
            if (!profession.equals(PopulationSimulation.profession(person))) {
                registry.changeProfession(person.id, profession, PeopleMod.YEAR);
                changed = true;
            }
            if (!PopulationSimulation.hasDuty(person, Duty.SOLDIER)) {
                registry.setDuty(person.id, Duty.SOLDIER, true, PeopleMod.YEAR);
                changed = true;
            }
            long characterXp = PopulationSimulation.trainingXp(person, "combat");
            if (characterXp > troop.combatXp()) {
                troop.setCombatXpFromCharacter(characterXp);
            } else if (characterXp != troop.combatXp()) {
                PopulationSimulation.setTrainingXp(person, "combat", troop.combatXp());
                changed = true;
            }
            if (PopulationSimulation.skillRank(person, "combat") != troop.veteranRank()) {
                PopulationSimulation.setSkillRank(person, "combat", troop.veteranRank());
                changed = true;
            }
            if (!Objects.equals(person.props.get("wf_unit_kind"), "soldier")) {
                person.props.put("wf_unit_kind", "soldier");
                changed = true;
            }
            if (!Objects.equals(person.props.get("wf_troop_uuid"), troop.getUUID().toString())) {
                person.props.put("wf_troop_uuid", troop.getUUID().toString());
                changed = true;
            }
            if (!Objects.equals(person.props.get("wf_troop_unit"), troop.unitId())) {
                person.props.put("wf_troop_unit", troop.unitId());
                changed = true;
            }
            if (!Objects.equals(person.props.get("wf_army_id"), troop.armyId)) {
                person.props.put("wf_army_id", troop.armyId);
                changed = true;
            }
            if (!Objects.equals(person.props.get("wf_combat_xp"), troop.combatXp())) {
                person.props.put("wf_combat_xp", troop.combatXp());
                changed = true;
            }
            if (!Objects.equals(person.props.get("wf_veteran_rank"), troop.veteranRank())) {
                person.props.put("wf_veteran_rank", troop.veteranRank());
                changed = true;
            }
            int morale = Math.max(0, Math.min(100, troop.moralePct()));
            if (CharacterDevelopment.militaryMorale(person) != morale) {
                CharacterDevelopment.setMilitaryMorale(person, morale);
                changed = true;
            }
            troop.setCanonicalCharacterMorale(morale);
            troop.setCanonicalInjuryCombatMultiplier(CharacterDevelopment.injuryCombatMultiplier(person));
            Object previousIntent = person.props.get("population.last_intent");
            Object previousAge = person.props.get("population.age_years");
            Object previousStage = person.props.get("population.life_stage");
            PopulationSimulation.updateIntent(person, PeopleMod.YEAR);
            changed |= !Objects.equals(previousIntent, person.props.get("population.last_intent"))
                    || !Objects.equals(previousAge, person.props.get("population.age_years"))
                    || !Objects.equals(previousStage, person.props.get("population.life_stage"));
            if (changed) registry.access().mutateGlobal(person.globalId, ignored -> { });
        }
    }

    @SubscribeEvent
    public void leave(EntityLeaveLevelEvent e) {
        if (e.getLevel().isClientSide) return;
        ExternalMobController.forget(e.getEntity());
        if (e.getEntity() instanceof TroopEntity t) removeLive(t.getUUID().toString());
    }

    /**
     * A dead external mob may remain in its level until entity removal is processed.
     * Release its temporary AI/goal leases immediately; the later leave event is safe
     * because forget() is idempotent.
     */
    @SubscribeEvent
    public void playerBodyLoggedIn(PlayerEvent.PlayerLoggedInEvent event) {
        if(event.getEntity() instanceof ServerPlayer player)PlayerBodyOrders.restore(player);
    }
    @SubscribeEvent
    public void playerBodyLoggedOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if(event.getEntity() instanceof ServerPlayer player) {
            ExternalMobController.clearDirectControl(player);
            PlayerBodyOrders.logout(player);
        }
    }
    @SubscribeEvent
    public void playerBodyDeath(LivingDeathEvent event) {
        if(event.getEntity() instanceof ServerPlayer player) {
            ExternalMobController.clearDirectControl(player);
            PlayerBodyOrders.cancelForLifecycle(player,"Приказ тела отменён: игрок погиб");
        }
    }
    @SubscribeEvent
    public void playerBodyDimensionChanged(PlayerEvent.PlayerChangedDimensionEvent event) {
        if(event.getEntity() instanceof ServerPlayer player) {
            PlayerBodyOrders.cancelForLifecycle(player,"Приказ тела отменён при смене измерения");
            player.displayClientMessage(Component.literal("Приказ тела отменён при смене измерения"),true);
        }
    }

    @SubscribeEvent
    public void externalMobDeath(LivingDeathEvent event) {
        if (event.getEntity().level().isClientSide) return;
        if (event.getEntity() instanceof Mob mob) {
            playEntityProductSound(mob, "death");
            awardEntityProductKillExperience(event.getSource().getEntity(), mob);
            ExternalMobController.forget(mob);
        }
    }

    /** Authored sound events are resolved through Forge's registry, so optional sound-provider mods remain optional. */
    /** Server-side shield response for a directly controlled unit. */
    @SubscribeEvent
    public void directControlShieldBlock(net.minecraftforge.event.entity.living.LivingHurtEvent event) {
        if (event.getEntity().level().isClientSide || !(event.getEntity() instanceof Mob mob)
                || !mob.getPersistentData().getBoolean("wf_troops_direct_control")
                || !mob.getPersistentData().getBoolean("wf_troops_direct_blocking")
                || !mob.getOffhandItem().canPerformAction(net.minecraftforge.common.ToolActions.SHIELD_BLOCK)) return;
        net.minecraft.world.entity.Entity attacker = event.getSource().getEntity();
        if (attacker == null || attacker == mob || !attacker.isAlive()) return;
        net.minecraft.world.phys.Vec3 toward = attacker.position().subtract(mob.position()).normalize();
        if (mob.getViewVector(1.0F).dot(toward) < 0.15D) return;
        long now = mob.level().getGameTime();
        long ready = mob.getPersistentData().getLong("wf_troops_direct_stamina_ready");
        if (now < ready) return;
        double damage = event.getAmount();
        if (damage <= 0.0F) return;
        event.setAmount((float) (damage * 0.15D));
        mob.getPersistentData().putLong("wf_troops_direct_stamina_ready", now + 18L);
        if (now <= mob.getPersistentData().getLong("wf_troops_direct_parry_until")) {
            mob.getPersistentData().putBoolean("wf_troops_direct_counter_ready", true);
            mob.getPersistentData().putLong("wf_troops_direct_counter_until", now + 30L);
            if (attacker instanceof LivingEntity living) {
                living.setDeltaMovement(living.getDeltaMovement().add(
                        mob.getLookAngle().x * 0.35D, 0.12D, mob.getLookAngle().z * 0.35D));
                living.hurtMarked = true;
            }
        }
    }

    @SubscribeEvent
    public void externalMobHurt(net.minecraftforge.event.entity.living.LivingHurtEvent event) {
        if (event.getEntity().level().isClientSide || !(event.getEntity() instanceof Mob mob)) return;
        playEntityProductSound(mob, "hurt");
    }

    /** Additional profile loot is appended to the vanilla/modded drop collection; original loot is never replaced. */
    @SubscribeEvent
    public void externalMobDrops(net.minecraftforge.event.entity.living.LivingDropsEvent event) {
        if (event.getEntity().level().isClientSide || !(event.getEntity() instanceof Mob mob)) return;
        TroopDefs.EntityProduct product = productionProduct(mob);
        if (product == null) return;
        Object raw = DEFS.entityProductExtensions(product.id()).get("loot_profile");
        if (!(raw instanceof Map<?, ?> loot)) return;
        Object entriesRaw = loot.get("entries");
        if (entriesRaw instanceof List<?> entries) {
            for (Object rawEntry : entries) {
                if (!(rawEntry instanceof Map<?, ?> entry)) continue;
                Object itemValue = entry.get("item");
                String itemId = itemValue instanceof String text ? text : "";
                ResourceLocation key = ResourceLocation.tryParse(itemId);
                net.minecraft.world.item.Item item = key == null ? null : ForgeRegistries.ITEMS.getValue(key);
                if (item == null || item == net.minecraft.world.item.Items.AIR) continue;
                double chance = Math.max(0.0, Math.min(1.0, profileNumber(entry.get("chance"), 1.0)));
                if (mob.getRandom().nextDouble() >= chance) continue;
                int min = Math.max(1, Math.min(64, (int) profileNumber(entry.get("min_count"), profileNumber(entry.get("count"), 1))));
                int max = Math.max(min, Math.min(64, (int) profileNumber(entry.get("max_count"), min)));
                int count = min + (max == min ? 0 : mob.getRandom().nextInt(max - min + 1));
                net.minecraft.world.entity.item.ItemEntity drop = new net.minecraft.world.entity.item.ItemEntity(
                        mob.level(), mob.getX(), mob.getY() + 0.25, mob.getZ(), new net.minecraft.world.item.ItemStack(item, count));
                event.getDrops().add(drop);
            }
        }
        Object equipmentChanceRaw = loot.get("equipment_drop_chance");
        Object legacyDropEquipment = loot.get("drop_equipment");
        if (equipmentChanceRaw instanceof Number || equipmentChanceRaw instanceof Map<?, ?>
                || Boolean.TRUE.equals(legacyDropEquipment)) {
            for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values()) {
                net.minecraft.world.item.ItemStack stack = mob.getItemBySlot(slot);
                if (stack.isEmpty()) continue;
                double chance = Boolean.TRUE.equals(legacyDropEquipment) ? 0.25 : 0.0;
                if (equipmentChanceRaw instanceof Number number) {
                    chance = number.doubleValue();
                } else if (equipmentChanceRaw instanceof Map<?, ?> chances) {
                    Object configured = chances.get(slot.getName());
                    if (configured instanceof Number number) chance = number.doubleValue();
                }
                chance = Math.max(0.0, Math.min(1.0, chance));
                if (mob.getRandom().nextDouble() >= chance) continue;
                event.getDrops().add(new net.minecraft.world.entity.item.ItemEntity(
                        mob.level(), mob.getX(), mob.getY() + 0.25, mob.getZ(), stack.copy()));
            }
        }
    }

    private static TroopDefs.EntityProduct productionProduct(Mob mob) {
        if (mob == null) return null;
        String id = mob.getPersistentData().getString("wf_production_profile");
        return id.isBlank() ? null : DEFS.entityProducts.get(id);
    }

    private static double profileNumber(Object value, double fallback) {
        return value instanceof Number number && Double.isFinite(number.doubleValue())
                ? number.doubleValue() : fallback;
    }

    private static final String PENDING_PRODUCT_SOUND = "wf_product_pending_sound";
    private static final String PENDING_PRODUCT_SOUND_DUE = "wf_product_pending_sound_due";
    private static final String PENDING_PRODUCT_SOUND_VOLUME = "wf_product_pending_sound_volume";
    private static final String PENDING_PRODUCT_SOUND_PITCH = "wf_product_pending_sound_pitch";

    private static void playEntityProductSound(Mob mob, String eventName) {
        TroopDefs.EntityProduct product = productionProduct(mob);
        if (product == null) return;
        Object raw = DEFS.entityProductExtensions(product.id()).get("audio_profile");
        if (!(raw instanceof Map<?, ?> audio)) return;
        Object event = audio.get(eventName);
        if (event == null) return;
        // An event may be a single sound or a weighted sound set. Old string/object
        // profiles remain valid and need no migration.
        if (event instanceof List<?> variants) {
            // Bound authored lists while keeping the selection range equal to the
            // exact sum of the weights used below (no skew from a capped total).
            if (variants.size() > 128) {
                LOGGER.warn("wf_troops: audio event {} for {} has more than 128 variants",
                        eventName, product.id());
                return;
            }
            List<Map<?, ?>> valid = new ArrayList<>();
            int totalWeight = 0;
            for (Object variant : variants) {
                if (variant instanceof String soundText && !soundText.isBlank()) {
                    valid.add(Map.of("sound", soundText, "weight", 1));
                    totalWeight++;
                } else if (variant instanceof Map<?, ?> config
                        && config.get("sound") instanceof String soundText && !soundText.isBlank()) {
                    int weight = (int) Math.max(1, Math.min(10000, profileNumber(config.get("weight"), 1)));
                    valid.add(config);
                    totalWeight += weight;
                }
            }
            if (valid.isEmpty() || totalWeight <= 0) return;
            int roll = mob.getRandom().nextInt(totalWeight);
            Map<?, ?> selected = valid.get(valid.size() - 1);
            for (Map<?, ?> variant : valid) {
                int weight = (int) Math.max(1, Math.min(10000, profileNumber(variant.get("weight"), 1)));
                if (roll < weight) { selected = variant; break; }
                roll -= weight;
            }
            event = selected;
        }
        String soundId;
        double chance = 1.0, volume = 1.0, pitch = 1.0;
        int delayTicks = 0;
        if (event instanceof String text) soundId = text;
        else if (event instanceof Map<?, ?> config) {
            Object soundValue = config.get("sound");
            soundId = soundValue instanceof String text ? text : "";
            chance = profileNumber(config.get("chance"), 1.0);
            volume = profileNumber(config.get("volume"), 1.0);
            pitch = profileNumber(config.get("pitch"), 1.0);
            delayTicks = (int) Math.max(0, Math.min(12000, profileNumber(config.get("delay_ticks"), 0)));
        } else return;
        if (soundId.isBlank() || mob.getRandom().nextDouble() >= Math.max(0.0, Math.min(1.0, chance))) return;
        ResourceLocation key = ResourceLocation.tryParse(soundId);
        net.minecraft.sounds.SoundEvent sound = key == null ? null : ForgeRegistries.SOUND_EVENTS.getValue(key);
        if (sound == null) return;
        // Death sounds must remain immediate because the dying entity may not receive another tick.
        if (delayTicks > 0 && !"death".equals(eventName)) {
            var data = mob.getPersistentData();
            data.putString(PENDING_PRODUCT_SOUND, soundId);
            data.putLong(PENDING_PRODUCT_SOUND_DUE, mob.level().getGameTime() + delayTicks);
            data.putFloat(PENDING_PRODUCT_SOUND_VOLUME, (float) Math.max(0.0, Math.min(4.0, volume)));
            data.putFloat(PENDING_PRODUCT_SOUND_PITCH, (float) Math.max(0.5, Math.min(2.0, pitch)));
            return;
        }
        mob.level().playSound(null, mob.blockPosition(), sound, net.minecraft.sounds.SoundSource.HOSTILE,
                (float) Math.max(0.0, Math.min(4.0, volume)),
                (float) Math.max(0.5, Math.min(2.0, pitch)));
    }

    @SubscribeEvent
    public void externalMobProductSoundTick(net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent event) {
        if (!(event.getEntity() instanceof Mob mob) || mob.level().isClientSide) return;
        var data = mob.getPersistentData();
        long now = mob.level().getGameTime();
        String soundId = data.getString(PENDING_PRODUCT_SOUND);
        if (!soundId.isBlank() && now >= data.getLong(PENDING_PRODUCT_SOUND_DUE)) {
            data.remove(PENDING_PRODUCT_SOUND);
            data.remove(PENDING_PRODUCT_SOUND_DUE);
            ResourceLocation key = ResourceLocation.tryParse(soundId);
            net.minecraft.sounds.SoundEvent sound = key == null ? null : ForgeRegistries.SOUND_EVENTS.getValue(key);
            if (sound != null) mob.level().playSound(null, mob.blockPosition(), sound,
                    net.minecraft.sounds.SoundSource.HOSTILE,
                    data.getFloat(PENDING_PRODUCT_SOUND_VOLUME), data.getFloat(PENDING_PRODUCT_SOUND_PITCH));
            data.remove(PENDING_PRODUCT_SOUND_VOLUME);
            data.remove(PENDING_PRODUCT_SOUND_PITCH);
        }
        TroopDefs.EntityProduct product = productionProduct(mob);
        if (product == null || !mob.isAlive()) return;
        Object rawAudio = DEFS.entityProductExtensions(product.id()).get("audio_profile");
        if (!(rawAudio instanceof Map<?, ?> audio) || audio.get("ambient") == null) return;
        long nextAmbient = data.getLong("wf_product_next_ambient_sound");
        if (now < nextAmbient) return;
        Object ambient = audio.get("ambient");
        int interval = 200;
        if (ambient instanceof Map<?, ?> config)
            interval = (int) Math.max(20, Math.min(12000, profileNumber(config.get("interval_ticks"), 200)));
        data.putLong("wf_product_next_ambient_sound", now + interval
                + mob.getRandom().nextInt(Math.max(1, interval / 2)));
        playEntityProductSound(mob, "ambient");
    }

    private static void awardEntityProductKillExperience(Entity killerEntity, Mob victim) {
        if (!(killerEntity instanceof Mob killer) || killer == victim) return;
        TroopDefs.EntityProduct product = productionProduct(killer);
        if (product == null) return;
        Object raw = DEFS.entityProductExtensions(product.id()).get("progression_profile");
        if (!(raw instanceof Map<?, ?> progression)) return;
        int reward = Math.max(0, Math.min(10000, (int) profileNumber(progression.get("xp_per_kill"), 0)));
        if (reward <= 0) return;
        var data = killer.getPersistentData();
        int xp = Math.max(0, Math.min(dev.worldforge.troops.TroopProgression.MAX_XP,
                data.getInt("wf_product_combat_xp") + reward));
        data.putInt("wf_product_combat_xp", xp);
        applyEntityProductProgression(killer, product, progression);
    }

    private static void applyEntityProductProgression(Mob mob, TroopDefs.EntityProduct product, Map<?, ?> progression) {
        if (mob == null || product == null) return;
        var data = mob.getPersistentData();
        int xp = Math.max(0, Math.min(dev.worldforge.troops.TroopProgression.MAX_XP, data.getInt("wf_product_combat_xp")));
        int rank = dev.worldforge.troops.TroopProgression.rank(xp);
        if (data.getInt("wf_product_progression_rank") == rank && data.contains("wf_product_progression_rank")) return;
        applyRankAttribute(mob, net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE,
                "wf_product_base_damage", rank, profileNumber(progression.get("damage_per_rank"), 0.05));
        applyRankAttribute(mob, net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH,
                "wf_product_base_health", rank, profileNumber(progression.get("health_per_rank"), 0.03));
        applyRankAttribute(mob, net.minecraft.world.entity.ai.attributes.Attributes.ARMOR,
                "wf_product_base_armor", rank, profileNumber(progression.get("armor_per_rank"), 0.5));
        data.putInt("wf_product_progression_rank", rank);
        mob.setHealth(Math.min(mob.getHealth(), mob.getMaxHealth()));
    }

    private static void applyRankAttribute(Mob mob, net.minecraft.world.entity.ai.attributes.Attribute attribute,
                                           String baseKey, int rank, double perRank) {
        var instance = mob.getAttribute(attribute);
        if (instance == null) return;
        var data = mob.getPersistentData();
        if (!data.contains(baseKey)) data.putDouble(baseKey, instance.getBaseValue());
        double base = data.getDouble(baseKey);
        double value = base * (1.0 + Math.max(0, Math.min(4, rank)) * Math.max(0.0, perRank));
        instance.setBaseValue(attribute.sanitizeValue(value));
    }

    private static void applyEntityProductFaction(Mob mob, TroopDefs.EntityProduct product) {
        if (mob == null || product == null) return;
        Object raw = DEFS.entityProductExtensions(product.id()).get("faction_profile");
        if (!(raw instanceof Map<?, ?> faction)) return;
        var data = mob.getPersistentData();
        Object id = faction.get("faction_id");
        Object color = faction.get("color");
        if (id instanceof String text) data.putString("wf_faction_id", text);
        if (color instanceof String text) data.putString("wf_faction_color", text);
        Object unitColor = faction.get("unit_color");
        if (unitColor instanceof String text) data.putString("wf_unit_color", text);
    }

    /** Removes a dead fort defender from the durable roster without treating chunk unload as death. */
    private static void removeDeadFortGarrisonMember(TroopEntity troop) {
        if (troop == null || troop.fortId <= 0 || campaignFortEngaged(troop.fortId)) return;
        Forts.GarrisonMember previous = FORTS.garrisonRoster(troop.fortId).stream()
                .filter(member -> member.entityId().equals(troop.getUUID().toString()))
                .findFirst().orElse(null);
        if (previous == null) return;
        if (!FORTS.removeGarrisonMember(troop.fortId, previous.entityId())) return;
        if (!saveDurably()) {
            FORTS.registerGarrisonMember(troop.fortId, previous);
            actionPersistenceBlocked = true;
            throw new IllegalStateException("Не удалось сохранить исключение погибшего защитника из UUID-реестра крепости "
                    + troop.fortId + ": " + previous.entityId());
        }
    }

    /**
     * Write the death intent before mutating Character state. On any storage/identity error
     * the physical body remains present and invulnerable; it cannot silently disappear.
     */
    static boolean onDeath(TroopEntity troop, net.minecraft.world.damagesource.DamageSource source) {
        if (troop == null) return false;
        String entityId = troop.getUUID().toString();
        if (!ModList.get().isLoaded("wf_people")) {
            removeDeadFortGarrisonMember(troop);
            SQUADS.recordTroopTerminalReceipt(entityId, "DEAD", "Участник погиб");
            removeLive(entityId);
            SQUADS.remove(entityId);
            return true;
        }

        String characterId = troop.characterId == null ? "" : troop.characterId.trim();
        if (!characterId.isBlank() && TRANSITIONS.get(characterId) != null) {
            troop.setInvulnerable(true);
            LOGGER.error("wf_troops: death is deferred because Character {} already has a staged non-lethal transition",
                    characterId);
            return false;
        }
        if (characterId.isBlank()) {
            try (PersonBinding binding = bindPerson(troop, false)) {
                if (binding == null) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: refusing to remove soldier {} because its canonical Character cannot be resolved",
                            entityId);
                    return false;
                }
                characterId = binding.character().globalId;
            }
        }

        long worldMinute = Math.max(0,troop.level().getDayTime()/20L);
        Entity attackerEntity = source == null ? null : source.getEntity();
        String killerGlobalId = "";
        if (attackerEntity instanceof TroopEntity attacker && attacker != troop) {
            try (PersonBinding killer = bindPerson(attacker, false)) {
                if (killer != null && killer.character().alive) killerGlobalId = killer.character().globalId;
            }
        }
        final String fallenGlobalId = characterId;
        final String killerId = killerGlobalId;
        List<String> battleParticipants = new ArrayList<>();
        battleParticipants.add(fallenGlobalId);
        if (!killerId.isBlank()) battleParticipants.add(killerId);
        try {
            dev.worldforge.people.CharacterAccessService.mutateGlobalsIfChanged(
                    PeopleMod.authority(), battleParticipants, participants -> {
                        Character fallen = participants.get(fallenGlobalId);
                        if (fallen != null && fallen.alive && attackerEntity != null)
                            MilitaryPsychology.recordBattleOutcome(fallen, false,
                                    "battle:death-defeat:" + fallen.globalId, worldMinute, 2);
                        Character killer = killerId.isBlank() ? null : participants.get(killerId);
                        if (killer != null && killer.alive)
                            MilitaryPsychology.recordBattleOutcome(killer, true,
                                    "battle:kill:" + fallenGlobalId + ":" + killer.globalId,
                                    worldMinute, 2);
                        return true;
                    });
        } catch (RuntimeException transactionFailure) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf-troops: battle participants for fallen Character {} could not be leased atomically",
                    fallenGlobalId, transactionFailure);
            return false;
        }
        recordComradeLosses(troop, fallenGlobalId, worldMinute);

        String cause = source == null ? "combat" : source.getMsgId();
        if (cause == null || cause.isBlank()) cause = "combat";
        MilitaryDeathLedger.Pending pending;
        try {
            pending = new MilitaryDeathLedger.Pending(characterId, entityId,
                    Math.max(1, PeopleMod.YEAR), cause);
            DEATHS.stage(pending);
        } catch (RuntimeException error) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: death outbox rejected Character {}: {}", characterId, error.toString());
            return false;
        }

        if (!saveDurably()) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf_troops: death intent for Character {} could not be committed; preserving soldier body",
                    characterId);
            return false;
        }
        boolean completed = completePendingDeath(pending, false);
        if (!completed) actionPersistenceBlocked = true;
        else removeDeadFortGarrisonMember(troop);
        return completed;
    }

    private static void recordComradeLosses(TroopEntity fallenBody, String fallenGlobalId, long worldMinute) {
        String squadId = fallenBody.squadId();
        Squads.Squad squad = squadId == null || squadId.isBlank() ? null : SQUADS.get(squadId);
        if (squad == null) return;
        Map<String, TroopEntity> witnesses = new LinkedHashMap<>();
        for (String memberId : new ArrayList<>(squad.members)) {
            if (memberId.equals(fallenBody.getUUID().toString())) continue;
            TroopEntity body = LIVE.get(memberId);
            if (body == null || !body.isAlive()) continue;
            String globalId = "";
            try (PersonBinding binding = bindPerson(body, false)) {
                if (binding != null) globalId = binding.character().globalId;
            }
            if (globalId.isBlank()) {
                try (PersonBinding binding = findCharacterForTroopEntity(memberId)) {
                    if (binding != null) globalId = binding.character().globalId;
                }
            }
            if (!globalId.isBlank()) witnesses.put(globalId, body);
        }
        if (witnesses.isEmpty()) return;
        List<String> participants = new ArrayList<>(witnesses.size() + 1);
        participants.add(fallenGlobalId);
        participants.addAll(witnesses.keySet());
        try {
            dev.worldforge.people.CharacterAccessService.mutateGlobalsIfChanged(
                    PeopleMod.authority(), participants, characters -> {
                        Character fallen = characters.get(fallenGlobalId);
                        if (fallen == null) return false;
                        boolean changed = false;
                        for (Map.Entry<String, TroopEntity> entry : witnesses.entrySet()) {
                            Character witness = characters.get(entry.getKey());
                            if (witness == null || !witness.alive) continue;
                            MilitaryPsychology.recordComradeLoss(witness, fallen,
                                    "battle:comrade-fallen:" + fallen.globalId + ":" + witness.globalId,
                                    worldMinute);
                            entry.getValue().setMorale(CharacterDevelopment.militaryMorale(witness));
                            changed = true;
                        }
                        return changed;
                    });
        } catch (RuntimeException failure) {
            actionPersistenceBlocked = true;
            LOGGER.error("wf-troops: squad witness transaction for fallen Character {} failed",
                    fallenGlobalId, failure);
        }
    }

    /** Resolves and commits a pending Character death/estate, then acknowledges the outbox. */
    private static boolean completePendingDeath(MilitaryDeathLedger.Pending pending, boolean discardPhysicalBody) {
        if (pending == null || server == null || militaryLoadFailed || !ModList.get().isLoaded("wf_people")) return false;
        try {
            try (PersonBinding binding = acquirePersonGlobal(pending.characterGlobalId(), false)) {
                if (binding == null) {
                    LOGGER.debug("wf-troops: pending death {} waits for the owning Character partition",
                            pending.characterGlobalId());
                    return false;
                }
                Character person = binding.character();
                CharacterRegistry owner = binding.registry();
            owner.unbindEntity(person.id, "troop", pending.troopEntityId());
            if (person.alive) {
                PopulationSimulation.die(owner, person.id, pending.year(), pending.cause());
            } else {
                // CharacterRegistry.kill also finishes an interrupted estate transfer and lifecycle receipt.
                person.props.putIfAbsent("population.death_year", pending.year());
                person.props.putIfAbsent("population.death_cause", pending.cause());
                owner.kill(person.id);
            }

            owner.access().mutateGlobal(person.globalId, ignored -> { });
            if (!PeopleMod.persistCharacter(person, server)) {
                LOGGER.error("wf_troops: Character death/estate {} is not durable; outbox remains pending",
                        pending.characterGlobalId());
                return false;
            }

            DEATHS.complete(pending.characterGlobalId());
            if (!saveDurably()) {
                if (!DEATHS.reopen(pending))
                    throw new IllegalStateException("cannot reopen unacknowledged death receipt " + pending.troopEntityId());
                LOGGER.error("wf_troops: cannot acknowledge persisted death {}; retry remains staged",
                        pending.characterGlobalId());
                return false;
            }

            SQUADS.recordTroopTerminalReceipt(pending.troopEntityId(), "DEAD",
                    "Каноническая смерть персонажа подтверждена");
            removeLive(pending.troopEntityId());
            SQUADS.remove(pending.troopEntityId());
            if (discardPhysicalBody) discardPendingPhysicalBody(pending.troopEntityId());
            return true;
            }

        } catch (RuntimeException error) {
            LOGGER.error("wf_troops: pending Character death {} failed and will retry: {}",
                    pending.characterGlobalId(), error.toString(), error);
            return false;
        }
    }

    private static void discardPendingPhysicalBody(String entityId) {
        if (server == null) return;
        try {
            java.util.UUID id = java.util.UUID.fromString(entityId);
            for (ServerLevel level : server.getAllLevels()) {
                Entity body = level.getEntity(id);
                if (body instanceof TroopEntity troop) {
                    troop.discard();
                    return;
                }
            }
        } catch (IllegalArgumentException error) {
            LOGGER.error("wf_troops: invalid pending troop entity UUID {}", entityId);
        }
    }

    private static void processPendingDeaths() {
        if (server == null || militaryLoadFailed || DEATHS.size() == 0 || !ModList.get().isLoaded("wf_people")) return;
        for (MapData map : WorldForgeMod.loadedMaps().values())
            if (map != null && map.titles != null) PeopleMod.registry(map);
        for (MilitaryDeathLedger.Pending pending : DEATHS.pending())
            completePendingDeath(pending, true);
    }

    /** Unpaid soldiers desert through a durable transition outbox. */
    private static void onDesertion(TroopEntity troop) {
        if (troop == null || server == null || !ModList.get().isLoaded("wf_people")) return;
        try (PersonBinding binding = bindPerson(troop, false)) {
            if (binding == null || !binding.character().alive) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: cannot desert troop {} without its living canonical Character", troop.getUUID());
                return;
            }
            String globalId = binding.character().globalId;
            String destination = "";
            if (ModList.get().isLoaded("wf_settle") && troop.level() instanceof ServerLevel level) {
                var nearest = dev.worldforge.settle.mc.SettleMod.nearest(level, troop.getX(), troop.getZ());
                if (nearest != null) destination = nearest.s.id;
            }
            var pending = new dev.worldforge.troops.MilitaryTransitionLedger.Pending(
                    globalId, troop.getUUID().toString(),
                    dev.worldforge.troops.MilitaryTransitionLedger.Kind.DESERTION,
                    Math.max(1, PeopleMod.YEAR), destination);
            try {
                TRANSITIONS.stage(pending);
                troop.setInvulnerable(true);
                if (!saveDurably()) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: desertion intent for {} is not durable; retaining physical soldier", globalId);
                    return;
                }
                completePendingTransition(pending, troop);
            } catch (RuntimeException error) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: desertion transition failed for {}: {}", globalId, error.toString(), error);
            }
        }
    }

    /**
     * Completes an abstract-army return without demobilizing the Character. The terminal outbox receipt
     * survives later army merge/disband and prevents an old physical chunk from resurrecting the soldier.
     */
    private static boolean completeStrategicReturnTransition(
            dev.worldforge.troops.MilitaryTransitionLedger.Pending pending, TroopEntity body) {
        if (pending == null || server == null || militaryLoadFailed || !ModList.get().isLoaded("wf_people"))
            return false;
        try (PersonBinding binding = acquirePersonGlobal(pending.characterGlobalId())) {
            if (binding == null) return false;
            Character person = binding.character();
            CharacterRegistry owner = binding.registry();
            if (person == null || owner == null || !person.alive) return false;
            if (body == null) {
                UUID entityId = UUID.fromString(pending.troopEntityId());
                for (ServerLevel level : server.getAllLevels()) {
                    Entity entity = level.getEntity(entityId);
                    if (entity instanceof TroopEntity found) { body = found; break; }
                }
            }
            if (body == null || !pending.troopEntityId().equals(body.getUUID().toString())) return false;
            if (body.characterId != null && !body.characterId.isBlank()
                    && !pending.characterGlobalId().equals(body.characterId)) {
                body.setInvulnerable(true);
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: strategic return {} conflicts with body Character {}",
                        pending.troopEntityId(), body.characterId);
                return false;
            }
            Object boundEntity = person.props.get("wf_troop_uuid");
            if (boundEntity instanceof String current && !current.isBlank()
                    && !pending.troopEntityId().equals(current)) {
                body.setInvulnerable(true);
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: Character {} is already bound to a different physical troop {}",
                        person.globalId, current);
                return false;
            }

            // Idempotently complete the Character half by global ID. This still works if a crash
            // happened after the previous attempt had already removed the old entity binding.
            body.setInvulnerable(true);
            owner.unbindEntity(person.id, "troop", pending.troopEntityId());
            person.props.remove("wf_unit_kind");
            person.props.remove("wf_troop_uuid");
            person.props.remove("wf_troop_unit");
            person.props.remove("wf_army_id");
            person.props.remove("wf_combat_xp");
            person.props.remove("wf_veteran_rank");
            owner.access().mutateGlobal(person.globalId, ignored -> { });
            if (!PeopleMod.persistCharacter(person, server)) return false;

            if (!TRANSITIONS.complete(pending.characterGlobalId())
                    && !TRANSITIONS.isCompleted(pending.characterGlobalId(), pending.troopEntityId())) {
                actionPersistenceBlocked = true;
                return false;
            }
            if (!saveDurably()) {
                TRANSITIONS.reopen(pending.characterGlobalId(), pending.troopEntityId());
                actionPersistenceBlocked = true;
                return false;
            }
            removeLive(pending.troopEntityId());
            SQUADS.remove(pending.troopEntityId());
            body.discard();
            return true;
        } catch (RuntimeException error) {
            LOGGER.error("wf_troops: strategic return transition for {} will retry: {}",
                    pending.characterGlobalId(), error.toString(), error);
            return false;
        }
    }

    /** Applies a staged non-lethal transition; retries are safe after any intermediate crash. */
    private static boolean completePendingTransition(
            dev.worldforge.troops.MilitaryTransitionLedger.Pending pending, TroopEntity body) {
        if (pending != null && pending.kind() == dev.worldforge.troops.MilitaryTransitionLedger.Kind.STRATEGIC_RETURN)
            return completeStrategicReturnTransition(pending, body);
        if (pending == null || server == null || militaryLoadFailed || !ModList.get().isLoaded("wf_people")) return false;
        try (PersonBinding binding = acquirePersonGlobal(pending.characterGlobalId())) {
            if (binding == null) return false;
            Character person = binding.character();
            CharacterRegistry owner = binding.registry();
            if (person == null || owner == null || !person.alive) return false;
            if (body == null) {
                try {
                    UUID entityId = UUID.fromString(pending.troopEntityId());
                    for (ServerLevel level : server.getAllLevels()) {
                        Entity entity = level.getEntity(entityId);
                        if (entity instanceof TroopEntity found) { body = found; break; }
                    }
                } catch (IllegalArgumentException invalid) { return false; }
            }
            if (body == null) return false; // entity chunk is not loaded yet; retain outbox for the next retry
            body.setInvulnerable(true);
            boolean settled = false;
            if (!pending.destinationColonyId().isBlank() && ModList.get().isLoaded("wf_settle")) {
                settled = dev.worldforge.settle.mc.SettleMod.attachExistingCharacter(
                        pending.destinationColonyId(), person.globalId);
            }
            if (!settled) {
                owner.setDuty(person.id, Duty.SOLDIER, false, pending.year());
                person.props.put("population.status",
                        pending.kind() == dev.worldforge.troops.MilitaryTransitionLedger.Kind.DESERTION
                                ? "deserted" : "demobilized");
                person.props.put("population.employer", "");
                person.props.put("population.location", "unassigned");
            }
            owner.unbindEntity(person.id, "troop", pending.troopEntityId());
            person.props.remove("wf_unit_kind");
            person.props.remove("wf_troop_uuid");
            person.props.remove("wf_troop_unit");
            person.props.remove("wf_army_id");
            person.props.remove("wf_combat_xp");
            person.props.remove("wf_veteran_rank");
            Object lastMorale = person.props.remove("military.morale");
            if (lastMorale instanceof Number n)
                person.props.put("military.last_service_morale", Math.max(0, Math.min(100, n.intValue())));
            owner.access().mutateGlobal(person.globalId, ignored -> { });
            if (!PeopleMod.persistCharacter(person, server)) return false;
            if (ModList.get().isLoaded("wf_settle")
                    && !dev.worldforge.settle.mc.SettleMod.persistActionMutation(server)) return false;
            if (!TRANSITIONS.complete(pending.characterGlobalId())) {
                actionPersistenceBlocked = true;
                return false;
            }
            if (!saveDurably()) {
                TRANSITIONS.reopen(pending.characterGlobalId(), pending.troopEntityId());
                actionPersistenceBlocked = true;
                return false;
            }
            String id = pending.troopEntityId();
            removeLive(id);
            SQUADS.remove(id);
            body.discard();
            return true;
        } catch (RuntimeException error) {
            LOGGER.error("wf_troops: pending {} transition for Character {} will retry: {}",
                    pending.kind(), pending.characterGlobalId(), error.toString(), error);
            return false;
        }
    }

    private static void processPendingTransitions() {
        if (server == null || militaryLoadFailed || TRANSITIONS.size() == 0
                || !ModList.get().isLoaded("wf_people")) return;
        for (MapData map : WorldForgeMod.loadedMaps().values())
            if (map != null && map.titles != null) PeopleMod.registry(map);
        for (var pending : TRANSITIONS.pending()) completePendingTransition(pending, null);
    }

    private static boolean hasStrategicReturnReceipt(TroopEntity troop) {
        return troop != null && troop.armyId > 0 && ModList.get().isLoaded("wf_army")
                && ArmyLink.hasReturnReceipt(troop.getUUID().toString());
    }

    private static void processReturnedBodies() {
        if (RETURNED_BODIES_PENDING.isEmpty()) return;
        for (Map.Entry<String, TroopEntity> entry : new ArrayList<>(RETURNED_BODIES_PENDING.entrySet())) {
            TroopEntity troop = entry.getValue();
            if (troop == null || !troop.isAlive()) {
                RETURNED_BODIES_PENDING.remove(entry.getKey());
                continue;
            }
            if (TRANSITIONS.hasCompletedEntity(entry.getKey())) {
                troop.discard();
                RETURNED_BODIES_PENDING.remove(entry.getKey());
                continue;
            }
            if (!hasStrategicReturnReceipt(troop)) {
                RETURNED_BODIES_PENDING.remove(entry.getKey());
                continue;
            }
            if (releaseBodyDurably(troop)) {
                troop.discard();
                RETURNED_BODIES_PENDING.remove(entry.getKey());
            }
        }
    }

    private static boolean advanceMuster(String operationId, MilitaryMusterLedger.Phase expected,
                                         MilitaryMusterLedger.Phase next) {
        if (!MUSTERS.advance(operationId, expected, next)) return false;
        if (saveDurably()) return true;
        actionPersistenceBlocked = true;
        return false;
    }

    /** Idempotently resumes one deployment from its last durable phase. */
    private static MusterWorkBudget currentMusterWorkBudget() {
        if (musterWorkBudget == null || musterBudgetTick != ticks) {
            musterWorkBudget = MusterWorkBudget.adaptive(averageServerTickMillis, System.nanoTime());
            musterBudgetTick = ticks;
        }
        return musterWorkBudget;
    }

    private static boolean processMusterOperation(String operationId) {
        return processMusterOperation(operationId, currentMusterWorkBudget());
    }

    private static boolean processMusterOperation(String operationId, MusterWorkBudget budget) {
        if (server == null || militaryLoadFailed || actionPersistenceBlocked || !ModList.get().isLoaded("wf_army")
                || !ModList.get().isLoaded("wf_settle")) return false;
        MilitaryMusterLedger.Operation operation = MUSTERS.get(operationId);
        if (operation == null) return false;
        if (operation.phase() == MilitaryMusterLedger.Phase.COMMITTED) return true;

        ArmyLink.Found found = ArmyLink.find(operation.armyId(), operation.realm(), operation.mapId());
        if (found == null) return false;

        if (operation.phase() == MilitaryMusterLedger.Phase.PREPARED) {
            try {
                if (!ArmyLink.debitMuster(found, operation.id(), operation.manpowerDelta(), server)) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: strategic manpower debit could not be persisted for muster {}", operation.id());
                    return false;
                }
            } catch (RuntimeException ex) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: strategic manpower debit failed for muster {}: {}",
                        operation.id(), ex.toString(), ex);
                return false;
            }
            if (!advanceMuster(operation.id(), MilitaryMusterLedger.Phase.PREPARED,
                    MilitaryMusterLedger.Phase.ROSTER_DEBITED)) return false;
            operation = MUSTERS.get(operationId);
        }

        if (operation.phase() == MilitaryMusterLedger.Phase.ROSTER_DEBITED) {
            for (MilitaryMusterLedger.StockDebit debit : operation.stockDebits()) {
                if (!dev.worldforge.settle.mc.SettleMod.payRecruitmentOnce(
                        debit.colonyId(), debit.resources(), debit.receiptId(), server)) {
                    LOGGER.warn("wf_troops: muster {} is waiting for settlement stock debit {}",
                            operation.id(), debit.receiptId());
                    return false;
                }
            }
            if (!advanceMuster(operation.id(), MilitaryMusterLedger.Phase.ROSTER_DEBITED,
                    MilitaryMusterLedger.Phase.STOCK_DEBITED)) return false;
            operation = MUSTERS.get(operationId);
        }

        if (operation.phase() == MilitaryMusterLedger.Phase.STOCK_DEBITED) {
            for (MilitaryMusterLedger.SquadPlan squad : operation.squads())
                SQUADS.createWithId(squad.id(), squad.owner(), squad.name(), squad.realm(),
                        squad.centerX(), squad.centerZ(), squad.members());
            if (!saveDurably()) {
                actionPersistenceBlocked = true;
                return false;
            }
            if (!advanceMuster(operation.id(), MilitaryMusterLedger.Phase.STOCK_DEBITED,
                    MilitaryMusterLedger.Phase.SQUADS_SAVED)) return false;
            operation = MUSTERS.get(operationId);
        }

        if (operation.phase() == MilitaryMusterLedger.Phase.SQUADS_SAVED
                || operation.phase() == MilitaryMusterLedger.Phase.ENTITIES_SPAWNED) {
            boolean waitingForChunks = false;
            boolean budgetLimitReached = false;
            boolean spawnedThisPass = false;
            int newlyMaterialized = 0;
            // One shared budget is passed through every pending operation in this server pass.
            // Rotate within a large operation as well as between operations: an unloaded
            // prefix must not be rescanned forever while later chunks are already available.
            List<MilitaryMusterLedger.Spawn> spawnPlan = operation.spawns();
            // The operation snapshot is immutable for this pass. Resolve Character IDs
            // once instead of linearly rescanning all spawn records for every soldier.
            Map<String, String> expectedCharacters = new HashMap<>();
            for (MilitaryMusterLedger.Spawn planned : spawnPlan)
                expectedCharacters.put(planned.entityId(), planned.characterGlobalId());
            int spawnCount = spawnPlan.size();
            int scanIndex = MusterSpawnCursor.normalize(MUSTER_SPAWN_CURSORS.getOrDefault(operation.id(), 0), spawnCount);
            int scanned = 0;
            int scanLimit = Math.min(spawnCount, budget.maxScansPerOperation());
            while (scanned < scanLimit) {
                if (budget.exhausted(System.nanoTime())) {
                    budgetLimitReached = true;
                    break;
                }
                int currentSpawnIndex = scanIndex;
                MilitaryMusterLedger.Spawn spawn = spawnPlan.get(currentSpawnIndex);
                scanIndex = MusterSpawnCursor.advance(currentSpawnIndex, spawnCount);
                scanned++;
                MUSTER_SPAWN_CURSORS.put(operation.id(), scanIndex);
                if (LIVE.containsKey(spawn.entityId())) continue;
                TroopEntity troop = null;
                ServerLevel targetLevel = null;
                UUID entityUuid = UUID.fromString(spawn.entityId());
                for (ServerLevel candidate : server.getAllLevels()) {
                    Entity entity = candidate.getEntity(entityUuid);
                    if (entity != null) {
                        MapData entityMap = EditorManager.dataFor(candidate);
                        if (entityMap == null || !entityMap.name.equals(operation.mapId())
                                || !candidate.dimension().location().toString().equals(spawn.dimension())) {
                            actionPersistenceBlocked = true;
                            LOGGER.error("wf_troops: muster entity UUID {} exists in a different map or dimension",
                                    spawn.entityId());
                            return false;
                        }
                        if (!(entity instanceof TroopEntity physical)) {
                            actionPersistenceBlocked = true;
                            LOGGER.error("wf_troops: muster entity UUID {} is occupied by {}",
                                    spawn.entityId(), entity.getType());
                            return false;
                        }
                        troop = physical;
                        targetLevel = candidate;
                        break;
                    }
                }

                if (targetLevel == null) {
                    for (ServerLevel candidate : server.getAllLevels()) {
                        MapData candidateMap = EditorManager.dataFor(candidate);
                        if (candidateMap != null && candidateMap.name.equals(operation.mapId())
                                && candidate.dimension().location().toString().equals(spawn.dimension())) {
                            targetLevel = candidate;
                            break;
                        }
                    }
                    if (targetLevel == null) {
                        waitingForChunks = true;
                        continue;
                    }
                    BlockPos position = BlockPos.containing(spawn.x(), spawn.y(), spawn.z());
                    if (!isChunkLoaded(targetLevel, position)) {
                        waitingForChunks = true;
                        continue;
                    }
                    TroopDefs.Unit unit = DEFS.units.get(spawn.unitId());
                    if (unit == null) {
                        actionPersistenceBlocked = true;
                        LOGGER.error("wf_troops: muster {} references missing troop type {}",
                                operation.id(), spawn.unitId());
                        return false;
                    }
                    troop = TROOP.get().create(targetLevel);
                    if (troop == null) {
                        waitingForChunks = true;
                        continue;
                    }
                    troop.setUUID(entityUuid);
                    troop.setup(unit, operation.owner());
                    troop.realm = operation.realm();
                    troop.armyId = operation.armyId();
                    troop.deploymentOperationId = operation.id();
                    troop.strategicUnitId = spawn.strategicUnitId();
                    troop.deferCharacterBinding = true;
                    troop.setSquadId(spawn.squadId());
                    troop.moveTo(spawn.x(), spawn.y(), spawn.z(), (float) spawn.yaw(), 0);
                    if (!targetLevel.addFreshEntity(troop)) {
                        waitingForChunks = true;
                        continue;
                    }
                    spawnedThisPass = true;
                } else {
                    if (troop.deploymentOperationId == null || troop.deploymentOperationId.isBlank())
                        troop.deploymentOperationId = operation.id();
                    if (troop.strategicUnitId == null || troop.strategicUnitId.isBlank())
                        troop.strategicUnitId = spawn.strategicUnitId();
                    if (!operation.id().equals(troop.deploymentOperationId)
                            || troop.armyId != operation.armyId()
                            || !operation.realm().equals(troop.realm)
                            || !spawn.unitId().equals(troop.unitId())
                            || !spawn.strategicUnitId().equals(troop.strategicUnitId)) {
                        actionPersistenceBlocked = true;
                        troop.setInvulnerable(true);
                        LOGGER.error("wf_troops: existing entity {} does not match muster operation {}",
                                spawn.entityId(), operation.id());
                        return false;
                    }
                }

                troop.setSquadId(spawn.squadId());
                if (ModList.get().isLoaded("wf_people")) {
                    String expectedCharacter = expectedCharacters.getOrDefault(spawn.entityId(), "");
                    if (!expectedCharacter.isBlank()) {
                        if (troop.characterId == null || troop.characterId.isBlank())
                            troop.setCharacterId(expectedCharacter);
                        else if (!expectedCharacter.equals(troop.characterId)) {
                            actionPersistenceBlocked = true;
                            troop.setInvulnerable(true);
                            LOGGER.error("wf_troops: Character UUID mismatch for muster entity {}", spawn.entityId());
                            return false;
                        }
                    }
                    troop.deferCharacterBinding = false;
                    syncPerson(troop);
                    try (PersonBinding binding = bindPerson(troop, false)) {
                        if (binding == null || !PeopleMod.persistCharacter(binding.character(), server)) {
                            troop.deferCharacterBinding = true;
                            waitingForChunks = true;
                            // Retry this exact canonical UUID next pass; advancing past it
                            // would leave a spawned-but-unbound participant permanently pending.
                            scanIndex = currentSpawnIndex;
                            MUSTER_SPAWN_CURSORS.put(operation.id(), scanIndex);
                            break;
                        }
                        if (!MUSTERS.recordCharacter(operation.id(), spawn.entityId(), binding.character().globalId)
                                || !saveDurably()) {
                            actionPersistenceBlocked = true;
                            return false;
                        }
                    }
                } else {
                    troop.deferCharacterBinding = false;
                }
                LIVE.put(troop.getUUID().toString(), troop);
                budget.consume();
                newlyMaterialized++;
            }

            if (budgetLimitReached) {
                // Persist this wave before yielding. The operation phase remains non-terminal;
                // the next server pass resumes from the same immutable UUID plan and skips
                // bodies that are already present, so a restart cannot duplicate the wave.
                if (!saveDurably() || !server.saveEverything(true, true, true)) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: could not persist partial muster wave for {}", operation.id());
                    return false;
                }
                return false;
            }
            if (waitingForChunks || scanned < spawnCount) {
                if (spawnedThisPass || newlyMaterialized > 0) {
                    if (!saveDurably() || !server.saveEverything(true, true, true)) {
                        actionPersistenceBlocked = true;
                        LOGGER.error("wf_troops: could not persist partial muster progress for {}", operation.id());
                    }
                }
                // A bounded scan pass is not completion: keep the journal non-terminal
                // and revisit the remaining UUIDs on the next server pass.
                return false;
            }
            if (!saveDurably()) {
                actionPersistenceBlocked = true;
                return false;
            }
            if (!server.saveEverything(true, true, true)) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: world/entity save failed before muster {} could commit", operation.id());
                return false;
            }
            operation = MUSTERS.get(operationId);
            if (operation.phase() == MilitaryMusterLedger.Phase.SQUADS_SAVED
                    && !advanceMuster(operation.id(), MilitaryMusterLedger.Phase.SQUADS_SAVED,
                    MilitaryMusterLedger.Phase.ENTITIES_SPAWNED)) return false;
            operation = MUSTERS.get(operationId);
            if (operation.phase() == MilitaryMusterLedger.Phase.ENTITIES_SPAWNED
                    && !advanceMuster(operation.id(), MilitaryMusterLedger.Phase.ENTITIES_SPAWNED,
                    MilitaryMusterLedger.Phase.COMMITTED)) return false;
            MUSTER_SPAWN_CURSORS.remove(operation.id());
        }
        boolean committed = MUSTERS.get(operationId) != null
                && MUSTERS.get(operationId).phase() == MilitaryMusterLedger.Phase.COMMITTED;
        if (committed) MUSTER_SPAWN_CURSORS.remove(operationId);
        return committed;
    }

    private static void processPendingMusters() {
        if (server == null || militaryLoadFailed) return;
        List<MilitaryMusterLedger.Operation> pending = MUSTERS.pending();
        if (pending.isEmpty()) return;
        MusterWorkBudget budget = currentMusterWorkBudget();
        List<String> operationIds = new ArrayList<>(pending.size());
        for (MilitaryMusterLedger.Operation operation : pending) operationIds.add(operation.id());
        int start = MusterOperationOrder.nextIndex(operationIds, lastMusterOperationId);
        // Rotate the start on every pass. A large operation may consume the shared
        // budget for many ticks; it must not permanently starve other armies.
        int operationLimit = budget.maxOperationsPerPass();
        int operationsVisited = 0;
        for (int offset = 0; offset < pending.size() && operationsVisited < operationLimit; offset++) {
            if (budget.exhausted(System.nanoTime())) break;
            MilitaryMusterLedger.Operation operation = pending.get((start + offset) % pending.size());
            operationsVisited++;
            lastMusterOperationId = operation.id();
            try {
                processMusterOperation(operation.id(), budget);
            } catch (RuntimeException ex) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: muster recovery failed for {}: {}",
                        operation.id(), ex.toString(), ex);
            }
            if (actionPersistenceBlocked) break;
        }
    }

    @SubscribeEvent
    public void formationBlockPlaced(net.minecraftforge.event.level.BlockEvent.EntityPlaceEvent event) {
        if (event.getLevel().isClientSide()) return;
        net.minecraft.core.BlockPos pos = event.getPos();
        TroopController.invalidateFormationChunk(event.getLevel(), pos.getX() >> 4, pos.getZ() >> 4);
    }

    @SubscribeEvent
    public void formationBlockBroken(net.minecraftforge.event.level.BlockEvent.BreakEvent event) {
        if (event.getLevel().isClientSide()) return;
        net.minecraft.core.BlockPos pos = event.getPos();
        TroopController.invalidateFormationChunk(event.getLevel(), pos.getX() >> 4, pos.getZ() >> 4);
    }

    @SubscribeEvent
    public void formationChunkLoaded(net.minecraftforge.event.level.ChunkEvent.Load event) {
        if (event.getLevel().isClientSide()) return;
        net.minecraft.world.level.ChunkPos pos = event.getChunk().getPos();
        TroopController.invalidateFormationChunk(event.getLevel(), pos.x, pos.z);
    }

    @SubscribeEvent
    public void formationChunkUnloaded(net.minecraftforge.event.level.ChunkEvent.Unload event) {
        if (event.getLevel().isClientSide()) return;
        net.minecraft.world.level.ChunkPos pos = event.getChunk().getPos();
        TroopController.invalidateFormationChunk(event.getLevel(), pos.x, pos.z);
    }

    /**
     * Bounded recovery of already-staged physical recruitment operations. The queue receipt
     * is authoritative: this method never chooses a new position, dimension, realm or army.
     * A missing dimension/map/army or unloaded chunk is deferred without force-loading it.
     */
    private static void processPendingRecruitmentSpawns() {
        if (server == null || actionPersistenceBlocked || militaryLoadFailed) return;
        int budget = 2;
        for (var order : RECRUITMENT.orders()) {
            if (budget <= 0) break;
            if (order.phase() != dev.worldforge.troops.RecruitmentQueue.Phase.SPAWNING) continue;
            var location = RECRUITMENT.spawnLocation(order.id());
            var context = RECRUITMENT.spawnContext(order.id());
            if (location == null || context == null) {
                LOGGER.warn("wf_troops: recruitment {} awaits manual recovery; its legacy receipt lacks immutable spawn context",
                        order.id());
                continue;
            }
            ResourceLocation dimension = ResourceLocation.tryParse(location.dimension());
            if (dimension == null) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: recruitment {} has invalid saved dimension {}", order.id(), location.dimension());
                return;
            }
            ServerLevel level = server.getLevel(net.minecraft.resources.ResourceKey.create(
                    net.minecraft.core.registries.Registries.DIMENSION, dimension));
            if (level == null) continue;
            BlockPos pos = new BlockPos(location.x(), location.y(), location.z());
            if (!isChunkLoaded(level, pos)) continue;

            ArmyRef armyRef = null;
            if (context.hasArmy()) {
                dev.worldforge.mod.identity.WorldId savedWorld;
                try {
                    savedWorld = dev.worldforge.mod.identity.WorldId.parse(context.armyWorldId());
                } catch (RuntimeException invalid) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: recruitment {} has invalid saved WorldId", order.id(), invalid);
                    return;
                }
                if (!Objects.equals(savedWorld, WorldForgeMod.worldId())) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: recruitment {} belongs to another WorldId; refusing cross-world recovery",
                            order.id());
                    return;
                }
                armyRef = new ArmyRef(savedWorld, context.armyMapId(), context.armyId());
                ArmyHierarchy.ArmyNode army = HIERARCHY.army(armyRef);
                MapData map = EditorManager.dataFor(level);
                if (army == null || map == null || !map.name.equals(armyRef.mapId())
                        || !Objects.equals(army.owner, order.ownerId())
                        || !Objects.equals(army.realm, context.realm())) continue;
            }
            budget--;
            try {
                if (order.productKind() == RecruitmentQueue.ProductKind.ENTITY_TYPE)
                    finalizeEntityProductionOrder(order.id(),level,pos,context.realm());
                else finalizeRecruitmentOrder(order.id(), level, pos, context.realm(), armyRef);
            } catch (RuntimeException failure) {
                LOGGER.error("wf_troops: staged recruitment {} recovery deferred after failure",
                        order.id(), failure);
            }
        }
    }

    @SubscribeEvent
    public void tick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END || server == null) return;
        long nowNanos = System.nanoTime();
        if (lastServerTickNanos > 0L) {
            double sampleMillis = Math.min(1_000.0,
                    Math.max(0.0, (nowNanos - lastServerTickNanos) / 1_000_000.0));
            averageServerTickMillis += (sampleMillis - averageServerTickMillis) * 0.15;
        }
        lastServerTickNanos = nowNanos;
        ticks++;
        if (!transientRestoreInitialScanDone && ticks % 20 == 0) {
            // ServerStartedEvent may run after the initial chunk entity-join events.
            // Rebind already-loaded canonical bodies once, then let future join events
            // handle later chunk loads without rescanning the whole world every tick.
            reconcileLoadedRosterBindings();
            restoreLoadedTransientBattleGroups();
            transientRestoreInitialScanDone = true;
        }
        installCampaignBattleBridges();
        // On a regular maintenance boundary, the full pass already includes urgent
        // squads. Never execute the same squad twice in one server tick.
        if (ticks % 10 == 0) {
            TroopController.step(server);
        } else if (TroopController.hasImmediateWork()) {
            TroopController.stepImmediate(server);
        }
        if (ticks % 10 == 0) {
            processRecruitmentTraining();
            processPendingRecruitmentSpawns();
            // External mobs are processed once per squad inside TroopController.step,
            // alongside native troops, so their shared roster is never advanced twice.
            processCampaignBattles();
            // Resume staged deployments at a bounded cadence; the muster journal is
            // authoritative, so this also recovers interrupted waves after restart.
            processPendingMusters();
        }
        if (ticks % 1000 == 0 && LOGGER.isDebugEnabled()) {
            TroopController.RosterMetrics roster = TroopController.rosterMetrics();
            ExternalMobController.CommandGoalMetrics goals = ExternalMobController.commandGoalMetrics();
            TroopEntity.NavigationStats navigation = TroopEntity.navigationStats();
            LOGGER.debug("wf_troops perf: roster participants={} squads={} last_ns={} avg_ns={} max_ns={} samples={}; command_goals attached={} movement={} target={}; troop_navigation requests={} duplicate_skips={} active_brains={}",
                    roster.participants(), roster.squads(), roster.lastStepNanos(), roster.averageStepNanos(),
                    roster.maxStepNanos(), roster.samples(), goals.attachedLeases(),
                    goals.activeMovementGoals(), goals.activeTargetGoals(), navigation.requests(),
                    navigation.skippedDuplicateRequests(), navigation.activeBrains());
        }
        ExternalMobController.stepDirectControl(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers())
            PlayerBodyOrders.tick(player);
        if (ticks % 100 == 0) {
            boolean captiveLedgerChanged = false;
            for (var healing : CAPTIVES.planHealing(100)) {
                if (healing.healedPoints() > 0 && !healing.characterId().isBlank()
                        && ModList.get().isLoaded("wf_people")) {
                    try (PersonBinding binding = acquirePersonGlobal(healing.characterId())) {
                        // Keep the ledger timer unchanged until the canonical Character is available
                        // and its injury mutation has been persisted successfully.
                        if (binding == null) {
                            LOGGER.warn("wf_troops: captive healing paused; canonical Character {} is unavailable",
                                    healing.characterId());
                            continue;
                        }
                        Character person = binding.character();
                        CharacterDevelopment.healInjury(person, healing.healedPoints());
                        binding.registry().access().mutateGlobal(person.globalId, ignored -> { });
                        if (server == null || !PeopleMod.persistCharacter(person, server))
                            throw new IllegalStateException("Could not persist healed captive Character " + person.globalId);
                    } catch (RuntimeException failure) {
                        actionPersistenceBlocked = true;
                        LOGGER.error("wf_troops: captive injury recovery failed for {}: {}",
                                healing.characterId(), failure.toString(), failure);
                        continue;
                    }
                }
                captiveLedgerChanged |= CAPTIVES.applyHealing(healing);
            }
            if (captiveLedgerChanged && !saveDurably()) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: captive recovery journal could not be persisted");
            }
            syncArmyHierarchy();
            processPendingDeaths();
            processPendingTransitions();
            processReturnedBodies();
            payroll();
        }
        if (ticks % 1200 == 0) for (TroopEntity troop : LIVE.values()) syncPerson(troop);
        if (ticks % 20 == 0) FortService.step(server, ticks);
        if (ticks % 6000 == 0) save();
    }

    private record SupplyKey(String realm, int armyId, String worldId, String mapId, String dimension) {
        String id() { return worldId + ":" + mapId + ":" + realm + ":" + armyId + ":" + dimension; }
        String accountId() { return "army-supply:" + id(); }
        String ownerId() { return "army-supply:" + worldId + ":" + mapId + ":" + realm + ":" + armyId; }
    }

    /**
     * Stable supply-account coordinates exposed to the integrated living-world acceptance
     * driver. The driver uses the production TreasuryLedger and this addon's actual SUPPLY store;
     * it does not create a parallel readiness ledger.
     */
    public static String acceptanceSupplyAccountId(String realm, int armyId, String mapId, String dimension) {
        return new SupplyKey(realm, armyId, WorldForgeMod.worldId().toString(), mapId, dimension).accountId();
    }

    public static String acceptanceSupplyOwnerId(String realm, int armyId, String mapId) {
        return new SupplyKey(realm, armyId, WorldForgeMod.worldId().toString(), mapId, "").ownerId();
    }

    /** Advances the same durable field-supply state used by physical troops. */
    public static OperationalSupply.Report advanceAcceptanceSupply(String realm, int armyId, String mapId,
            String dimension, int soldiers, double days, double availableRations, double consumed, long worldDay) {
        if (server == null || WorldForgeMod.worldId() == null)
            throw new IllegalStateException("Troops world identity is not ready");
        String key = new SupplyKey(realm, armyId, WorldForgeMod.worldId().toString(), mapId, dimension).id();
        OperationalSupply.Report report = SUPPLY.advance(key, soldiers, days, availableRations, consumed, worldDay);
        if (report != null && !saveDurably())
            throw new IllegalStateException("Operational supply checkpoint could not be committed");
        return report;
    }

    /** Uses the saved field-supply state to apply combat/mobility effects when a soldier loads. */
    private static void applySupplyReadiness(TroopEntity troop) {
        if (troop == null || troop.realm == null || troop.realm.isBlank()) return;
        String dimension = troop.level().dimension().location().toString();
        OperationalSupply.State state = SUPPLY.state(new SupplyKey(troop.realm, troop.armyId, WorldForgeMod.worldId().toString(),
                troop.level() instanceof ServerLevel level && EditorManager.dataFor(level) != null
                        ? EditorManager.dataFor(level).name : "unmapped:" + dimension, dimension).id());
        troop.setSupplyReadiness(OperationalSupply.combatMultiplier(state),
                OperationalSupply.movementMultiplier(state));
    }

    /**
     * Settles daily rations against the actual settlement food store and persistent army account.
     * The TreasuryLedger debit is committed before the readiness checkpoint. If the server stops
     * between these two writes, the journal reference lets the next boot reconstruct the exact ration
     * amount and finish the readiness checkpoint without charging the army twice.
     */
    private static void fieldSupply(Map<PayrollKey, List<TroopEntity>> payrollGroups, int days, long day, long worldMinute) {
        if (days <= 0 || day < 0) return;
        TreasuryLedger ledger = WorldForgeMod.treasury();
        for (Map.Entry<PayrollKey, List<TroopEntity>> armyEntry : payrollGroups.entrySet()) {
            Map<String, List<TroopEntity>> dimensions = new LinkedHashMap<>();
            for (TroopEntity troop : armyEntry.getValue()) {
                String dimension = troop.level().dimension().location().toString();
                dimensions.computeIfAbsent(dimension, ignored -> new ArrayList<>()).add(troop);
            }
            for (Map.Entry<String, List<TroopEntity>> dimensionEntry : dimensions.entrySet()) {
                PayrollKey army = armyEntry.getKey();
                String dimension = dimensionEntry.getKey();
                List<TroopEntity> soldiers = dimensionEntry.getValue();
                SupplyKey key = new SupplyKey(army.realm(), army.armyId(), army.worldId(), army.mapId(), dimension);
                OperationalSupply.State supplyState = SUPPLY.state(key.id());
                if (day <= supplyState.lastProcessedWorldDay) {
                    for (TroopEntity soldier : soldiers) applySupplyReadiness(soldier);
                    continue;
                }

                String accountId = key.accountId();
                ledger.open(accountId, key.ownerId(), "food", 0);
                String consumptionReference = "army-rations:" + key.id() + ":" + day;

                // Recovery after a ledger commit but before the supply snapshot commit.
                TreasuryLedger.Entry committedConsumption = ledger.journal().stream()
                        .filter(entry -> entry.accountId().equals(accountId) && !entry.credit()
                                && entry.kind() == TreasuryLedger.Kind.CONSUMPTION
                                && entry.reference().equals(consumptionReference))
                        .reduce((first, second) -> {
                            if (Math.abs(first.amount() - second.amount()) > 1e-8)
                                throw new IllegalStateException("Conflicting committed army ration postings");
                            return first;
                        }).orElse(null);

                double consumed;
                double availableBeforeConsumption;
                if (committedConsumption != null) {
                    consumed = committedConsumption.amount();
                    availableBeforeConsumption = ledger.balance(accountId) + consumed;
                } else {
                    int headcount = soldiers.size();
                    double demand = OperationalSupply.demand(headcount, days);
                    double available = ledger.balance(accountId);
                    double shortfall = Math.max(0, demand - available);

                    if (shortfall > 1e-9 && ModList.get().isLoaded("wf_settle")
                            && !dev.worldforge.settle.mc.SettleMod.actionsBlocked()) {
                        double centerX = soldiers.stream().mapToDouble(TroopEntity::getX).average().orElse(0);
                        double centerZ = soldiers.stream().mapToDouble(TroopEntity::getZ).average().orElse(0);
                        ServerLevel level = soldiers.get(0).level() instanceof ServerLevel serverLevel
                                ? serverLevel : null;
                        String deliveryReference = "army-resupply:" + key.id() + ":" + day;
                        if (level != null) {
                            dev.worldforge.settle.mc.SettleMod.transferFoodToArmy(level, army.realm(),
                                    accountId, key.ownerId(), shortfall, centerX, centerZ, deliveryReference);
                        }
                        available = ledger.balance(accountId);
                    }

                    consumed = Math.min(available, demand);
                    if (consumed > 1e-9 && !ledger.withdrawOnce(accountId, consumed,
                            TreasuryLedger.Kind.CONSUMPTION, "field-rations", consumptionReference,
                            worldMinute, "daily army food consumption")) {
                        actionPersistenceBlocked = true;
                        LOGGER.error("wf_troops: ration consumption failed for {}; readiness was not advanced: {}",
                                key.id(), ledger.lastError());
                        continue;
                    }
                    availableBeforeConsumption = available;
                }

                // First persist the economic posting. The readiness checkpoint is a recoverable second phase.
                if (!WorldForgeMod.saveTreasuryNow(server)) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: ration ledger for {} could not be saved; blocking military mutations",
                            key.id());
                    continue;
                }
                OperationalSupply.Report report;
                try {
                    report = SUPPLY.advance(key.id(), soldiers.size(), days,
                            availableBeforeConsumption, consumed, day);
                } catch (RuntimeException error) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: cannot advance supply checkpoint {}: {}", key.id(), error.toString());
                    continue;
                }
                if (report != null && report.shortage() > 1e-9)
                    LOGGER.warn("wf_troops: army {} lacks {} food; readiness {}",
                            key.id(), report.shortage(), report.readiness());
                for (TroopEntity soldier : soldiers) applySupplyReadiness(soldier);
                if (!saveDurably()) {
                    actionPersistenceBlocked = true;
                    LOGGER.error("wf_troops: field supply checkpoint {} could not be saved", key.id());
                }
            }
        }
    }

    // ---- жалованье ----
    private static final Random RNG = new Random();

    private record PayrollKey(String realm, int armyId, String worldId, String mapId) {}

    /** Daily payroll is funded through the same realm and army accounts used by Statecraft. */
    private static void payroll() {
        int days = WorldForgeApi.clock().pullLimited("wf_troops", 1);
        if (days <= 0) return;
        long day = Math.max(0, WorldForgeApi.clock().consumedDay("wf_troops"));
        long worldMinute = day * 1440L;
        TreasuryLedger ledger = WorldForgeMod.treasury();
        Map<PayrollKey, List<TroopEntity>> groups = new LinkedHashMap<>();
        for (TroopEntity troop : LIVE.values()) {
            if (!troop.isAlive() || troop.realm == null || troop.realm.isBlank()
                    || !(troop.level() instanceof ServerLevel troopLevel)) continue;
            MapData map = EditorManager.dataFor(troopLevel);
            String worldId = WorldForgeMod.worldId().toString();
            String mapId = map == null ? "unmapped:" + troopLevel.dimension().location() : map.name;
            groups.computeIfAbsent(new PayrollKey(troop.realm, troop.armyId, worldId, mapId),
                    ignored -> new ArrayList<>()).add(troop);
        }
        fieldSupply(groups, days, day, worldMinute);
        if (actionPersistenceBlocked) return;
        for (Map.Entry<PayrollKey, List<TroopEntity>> entry : groups.entrySet()) {
            PayrollKey key = entry.getKey();
            Map<String, Integer> counts = new HashMap<>();
            for (TroopEntity troop : entry.getValue()) counts.merge(troop.unitId(), 1, Integer::sum);
            // Unit upkeep is authored in gold; the canonical world ledger stores silver (5:1).
            double costSilver = Muster.upkeep(DEFS, counts) * days * 5.0;
            if (!Double.isFinite(costSilver) || costSilver <= 0) continue;

            String realmAccount = "realm:" + key.realm();
            ledger.open(realmAccount, key.realm(), "silver", 0);
            String armyAccount = key.armyId() > 0 ? "army:" + key.worldId() + ":" + key.mapId() + ":" + key.armyId() : "army:garrison:" + key.worldId() + ":" + key.mapId() + ":" + key.realm();
            String armyOwner = key.armyId() > 0 ? key.worldId() + ":" + key.mapId() + ":" + key.armyId() : "garrison:" + key.worldId() + ":" + key.mapId() + ":" + key.realm();
            ledger.open(armyAccount, armyOwner, "silver", 0);

            String wageReference = "payroll:" + key.worldId() + ":" + key.mapId() + ":" + key.realm() + ":" + key.armyId() + ":" + day;
            if (ledger.hasDebit(armyAccount, TreasuryLedger.Kind.WAGE, wageReference)) continue;
            double topUp = Math.max(0, costSilver - ledger.balance(armyAccount));
            boolean funded = topUp <= 1e-9 || ledger.transferOnce(
                    realmAccount, armyAccount, topUp, TreasuryLedger.Kind.ARMY_UPKEEP,
                    "payroll-funding", "payroll-fund:" + key.worldId() + ":" + key.mapId() + ":" + key.realm() + ":" + key.armyId() + ":" + day,
                    worldMinute, "daily military payroll appropriation");
            boolean paid = funded && ledger.withdrawOnce(
                    armyAccount, costSilver, TreasuryLedger.Kind.WAGE,
                    "soldier-payroll", wageReference,
                    worldMinute, "daily soldier wages");
            if (paid) continue;

            List<TroopEntity> soldiers = entry.getValue();
            for (int index : Muster.deserters(soldiers.size(), RNG)) {
                TroopEntity troop = soldiers.get(index);
                onDesertion(troop);
            }
        }
    }

    /** Resolve stable squad roster identities to loaded entity UUIDs without loading chunks. */
    private static List<String> resolveLoadedSquadMembers(ServerPlayer player, Squads.Squad squad) {
        if (player == null || squad == null) return List.of();
        Set<Squads.MemberRef> unresolved = new LinkedHashSet<>(squad.roster);
        List<String> result = new ArrayList<>();
        for (Entity entity : player.serverLevel().getAllEntities()) {
            if (entity == null || !entity.isAlive()) continue;
            Squads.MemberRef ref = null;
            if (entity instanceof TroopEntity troop && squad.owner.equals(troop.ownerId()))
                ref = new Squads.MemberRef(Squads.MemberKind.TROOP, troop.getUUID().toString());
            if (ref == null) ref = NpcBodyOrders.memberRef(player, entity);
            if (ref == null && ModList.get().isLoaded("wf_settle"))
                ref = WorkerControl.memberRef(player, entity);
            if (ref != null && unresolved.remove(ref)) result.add(entity.getUUID().toString());
            if (unresolved.isEmpty()) break;
        }
        return result;
    }

    private static boolean orderTargetsWorkerRoster(ServerPlayer player, OrderPacket order) {
        if (order == null || !ModList.get().isLoaded("wf_settle")) return false;
        if (order.action() == OrderPacket.SQUAD_ORDER && !order.ids().isEmpty()) {
            Squads.Squad squad = SQUADS.get(order.ids().get(0));
            return squad != null && squad.roster.stream()
                    .anyMatch(member -> member.kind() == Squads.MemberKind.WORKER);
        }
        return order.action() == OrderPacket.CONSTRUCTION_SITE || WorkerControl.anyWorker(player, order);
    }

    private static void sendSquadList(ServerPlayer player, OrderPacket order) {
        syncArmyHierarchy();
        String owner = player.getUUID().toString();
        List<Object> armies = new ArrayList<>();
        MapData map = EditorManager.dataFor(player.serverLevel());
        if (map != null) for (ArmyHierarchy.ArmyNode army : HIERARCHY.armies()) {
            if (army == null || !owner.equals(army.owner) || !map.name.equals(army.ref.mapId())) continue;
            Object parsed = dev.worldforge.mod.Json.parse(HIERARCHY.viewJson(army.ref, SQUADS));
            if (parsed instanceof Map<?, ?> raw) {
                Map<String, Object> row = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : raw.entrySet())
                    if (entry.getKey() instanceof String key) row.put(key, entry.getValue());
                row.put("key", army.ref.worldId() + "/" + java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(army.ref.mapId().getBytes(java.nio.charset.StandardCharsets.UTF_8)) + "/" + army.ref.armyId());
                row.put("corpsCount", army.corpsIds.size());
                armies.add(row);
            }
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("squads", dev.worldforge.mod.Json.parse(SQUADS.viewCardsJson(owner)));
        payload.put("armies", armies);
        NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                order.requestId(), true, "Постоянные отряды и стратегические армии", order.action(), order.kind(),
                order.arg(), List.of(), 0, player.getY(), 0,
                dev.worldforge.mod.Json.write(payload), false));
    }

    private static void handleHierarchyOrder(ServerPlayer player, OrderPacket order) {
        String[] parts = order.target().split(":", 2);
        if (parts.length != 2) {
            sendOrderResult(player, order, false, "Некорректный адрес иерархии");
            return;
        }
        String scope = parts[0], key = parts[1];
        try {
            if (actionPersistenceBlocked) throw new IllegalStateException(
                    "Военные приказы заблокированы после ошибки сохранения; требуется перезапуск и сверка");
            Squads.Order command = new Squads.Order(Squads.Kind.values()[order.kind()],
                    order.x(), order.y(), order.z(), "");
            ArmyHierarchy.DispatchStats[] dispatched = {new ArmyHierarchy.DispatchStats(0, 0, 0)};
            List<String> affectedSquads = new ArrayList<>();
            ArmyHierarchy.ArmyNode army;
            ArmyHierarchy.Corps corps = null;
            ArmyHierarchy.Division division = null;
            MapData currentMap = EditorManager.dataFor(player.serverLevel());
            if ("army".equals(scope)) {
                String[] identity = key.split("/", -1);
                if (identity.length != 3) throw new IllegalArgumentException("Некорректный ключ армии");
                dev.worldforge.mod.identity.WorldId world = dev.worldforge.mod.identity.WorldId.parse(identity[0]);
                String mapId = new String(java.util.Base64.getUrlDecoder().decode(identity[1]),
                        java.nio.charset.StandardCharsets.UTF_8);
                ArmyRef ref = new ArmyRef(world, mapId, Integer.parseInt(identity[2]));
                army = HIERARCHY.army(ref);
                if (army == null || !player.getUUID().toString().equals(army.owner)
                        || currentMap == null || !currentMap.name.equals(ref.mapId()))
                    throw new IllegalArgumentException("Армия не найдена или недоступна");
                for (String corpsId : army.corpsIds) {
                    ArmyHierarchy.Corps child = HIERARCHY.corps(corpsId);
                    if (child != null) affectedSquads.addAll(child.squadIds);
                }
            } else if ("corps".equals(scope)) {
                corps = HIERARCHY.corps(key);
                army = corps == null ? null : HIERARCHY.army(corps.armyRef);
                if (army == null || !player.getUUID().toString().equals(army.owner)
                        || currentMap == null || !currentMap.name.equals(army.ref.mapId()))
                    throw new IllegalArgumentException("Корпус не найден или недоступен");
                affectedSquads.addAll(corps.squadIds);
            } else if ("division".equals(scope)) {
                division = HIERARCHY.division(key);
                corps = division == null ? null : HIERARCHY.corps(division.corpsId);
                army = corps == null ? null : HIERARCHY.army(corps.armyRef);
                if (army == null || !player.getUUID().toString().equals(army.owner)
                        || currentMap == null || !currentMap.name.equals(army.ref.mapId()))
                    throw new IllegalArgumentException("Дивизия не найдена или недоступна");
                affectedSquads.addAll(division.squadIds);
            } else throw new IllegalArgumentException("Неизвестный уровень иерархии");

            // Freeze the validated hierarchy nodes before capturing them in the command callback.
            // The lookup variables are assigned in multiple scope branches and are not effectively final.
            final ArmyHierarchy.ArmyNode commandArmy = army;
            final ArmyHierarchy.Corps commandCorps = corps;
            final ArmyHierarchy.Division commandDivision = division;
            String payload = order.target() + "|" + order.kind() + "|" + order.x() + "|"
                    + order.z() + "|" + order.queue();
            int accepted = executeMilitaryCommand(player.createCommandSourceStack(),
                    "military.hierarchy_order", order.target(), payload,
                    "military:hierarchy:" + order.requestId().replace("-", ""), () -> {
                        if ("army".equals(scope)) dispatched[0] =
                                HIERARCHY.commandArmy(commandArmy.ref, SQUADS, command, order.queue(), DELEGATION);
                        else if ("corps".equals(scope)) dispatched[0] =
                                HIERARCHY.commandCorps(commandCorps.id, SQUADS, command, order.queue(), DELEGATION);
                        else dispatched[0] =
                                HIERARCHY.commandDivision(commandDivision.id, SQUADS, command, order.queue(), DELEGATION);
                        for (String squadId : affectedSquads)
                            if (DELEGATION.acceptsInheritedOrder(squadId))
                                TroopController.requestImmediate(squadId);
                        return dispatched[0].issued() + dispatched[0].delegated();
                    });
            ArmyHierarchy.DispatchStats stats = dispatched[0];
            boolean ok = accepted > 0;
            String message = ok
                    ? "Приказ иерархии: отправлено " + stats.issued() + ", делегировано "
                        + stats.delegated() + ", отсутствует " + stats.missing()
                    : "Приказ иерархии отклонён или не сохранён";
            NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                    order.requestId(), ok, message, order.action(), order.kind(), order.arg(),
                    List.of(), order.x(), player.getY(), order.z(), order.target(), order.queue()));
        } catch (RuntimeException failure) {
            sendOrderResult(player, order, false, failure.getMessage() == null
                    ? "Не удалось выполнить приказ иерархии" : failure.getMessage());
        }
    }

    private static void selectPersistentSquad(ServerPlayer player, OrderPacket order) {
        Squads.Squad squad = null;
        String requested = order.target();
        if (requested.startsWith("unit:")) {
            UUID entityId;
            try { entityId = UUID.fromString(requested.substring(5)); }
            catch (IllegalArgumentException invalid) { entityId = null; }
            Entity entity = entityId == null ? null : player.serverLevel().getEntity(entityId);
            if (entity instanceof TroopEntity troop && troop.isAlive()
                    && player.getUUID().toString().equals(troop.ownerId())) {
                squad = SQUADS.squadOf(troop.getUUID().toString());
            } else {
                Squads.MemberRef member = NpcBodyOrders.memberRef(player, entity);
                if (member == null && ModList.get().isLoaded("wf_settle"))
                    member = WorkerControl.memberRef(player, entity);
                if (member != null) squad = SQUADS.memberSquadOf(member);
            }
            if (squad == null) {
                boolean owned = entity instanceof TroopEntity troop
                        && player.getUUID().toString().equals(troop.ownerId())
                        || NpcBodyOrders.memberRef(player, entity) != null
                        || ModList.get().isLoaded("wf_settle") && WorkerControl.memberRef(player, entity) != null;
                List<String> single = owned && entity != null && entity.isAlive()
                        ? List.of(entity.getUUID().toString()) : List.of();
                NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                        order.requestId(), !single.isEmpty(), single.isEmpty()
                        ? "Выбранная сущность не принадлежит игроку"
                        : "Выбран участник · он не состоит в постоянном отряде",
                        order.action(), order.kind(), order.arg(), single,
                        entity == null ? 0 : entity.getX(), player.getY(),
                        entity == null ? 0 : entity.getZ(), "", false));
                return;
            }
        } else {
            squad = SQUADS.get(requested);
        }
        if (squad == null || !player.getUUID().toString().equals(squad.owner) || squad.transientSelection) {
            NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                    order.requestId(), false, "Отряд не найден или не принадлежит игроку",
                    order.action(), order.kind(), order.arg(), List.of(), 0, player.getY(), 0, "", false));
            return;
        }
        List<String> members = resolveLoadedSquadMembers(player, squad);
        String message = "Выбран весь отряд «" + squad.name + "» · загружено " + members.size()
                + " из " + squad.roster.size() + " участников";
        NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                order.requestId(), !members.isEmpty(), message, order.action(), order.kind(),
                order.arg(), members, squad.cx, player.getY(), squad.cz, squad.id, false));
    }

    // ---- приказы от клиента ----
    /** Server-authoritative profile cycle requested by an existing RTS unit card. */
    private static void handleExternalMobProfilePacket(ServerPlayer player, OrderPacket request) {
        String id = request.ids().get(0);
        Entity entity;
        try { entity = player.serverLevel().getEntity(UUID.fromString(id)); }
        catch (IllegalArgumentException invalid) { entity = null; }
        if (!(entity instanceof Mob mob) || !mob.isAlive()) {
            sendMobProfileReceipt(player, request, false, "Моб не загружен в текущем измерении", "");
            return;
        }
        var data = mob.getPersistentData().getCompound("wf_army_member");
        String owner = data.getString("owner");
        String squadId = data.getString("squad");
        Squads.Squad squad = SQUADS.get(squadId);
        Squads.MemberRef ref = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, id);
        if (squad == null || !player.getUUID().toString().equals(owner)
                || !player.getUUID().toString().equals(squad.owner)
                || !SQUADS.rosterOf(squadId).contains(ref)) {
            sendMobProfileReceipt(player, request, false, "Моб не принадлежит вашему постоянному отряду", "");
            return;
        }
        if (actionPersistenceBlocked) {
            sendMobProfileReceipt(player, request, false, "Военные данные заблокированы после ошибки сохранения", "");
            return;
        }
        String[] profiles = { "balanced", "aggressive", "defensive", "passive" };
        String previous = ExternalMobController.profile(mob);
        int index = java.util.Arrays.asList(profiles).indexOf(previous);
        String next = profiles[(index + 1 + profiles.length) % profiles.length];
        if (!ExternalMobController.setProfile(mob, next)) {
            sendMobProfileReceipt(player, request, false, "Не удалось применить профиль моба", previous);
            return;
        }
        if (!saveDurably()) {
            ExternalMobController.setProfile(mob, previous);
            sendMobProfileReceipt(player, request, false, "Сохранение профиля не удалось; прежнее значение восстановлено", previous);
            return;
        }
        sendMobProfileReceipt(player, request, true,
                "Боевой профиль сохранён: " + next, next);
    }

    private static void sendMobProfileReceipt(ServerPlayer player, OrderPacket request,
                                              boolean accepted, String message, String profile) {
        NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                request.requestId(), accepted, message, request.action(), request.kind(), request.arg(),
                request.ids(), 0, player.getY(), 0, profile == null ? "" : profile, false));
    }

    static void handleOrder(ServerPlayer p, OrderPacket o) {
        if (o.action() == OrderPacket.DIRECT_CONTROL) {
            ActionResult result = ExternalMobController.directControl(p, o);
            NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(
                    o.requestId(), result != null && result.ok,
                    result == null ? "Прямое управление отклонено" : result.message,
                    o.action(), o.kind(), o.arg(), o.ids(), 0, p.getY(), 0, o.target(), false));
            return;
        }
        // Campaign management is a server-authoritative, read-only/action RPC surface for the in-game workspace.
        if (o.action() == OrderPacket.CAMPAIGN_BATTLE_LIST) { sendCampaignBattleList(p, o); return; }
        if (o.action() == OrderPacket.CAMPAIGN_PRISONER_LIST) { sendCampaignPrisonerList(p, o); return; }
        if (o.action() == OrderPacket.CAMPAIGN_FORT_LIST) { sendCampaignFortList(p, o); return; }
        if (o.action() == OrderPacket.CAMPAIGN_FORT_CREATE) {
            if (!p.hasPermissions(2)) {
                NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), false,
                        "Создавать крепости через интерфейс может только оператор",
                        o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
                return;
            }
            MapData map = EditorManager.dataFor(p.serverLevel());
            String realm = map == null ? "" : playerRealm(p.createCommandSourceStack(), map);
            if (realm.isBlank() || actionPersistenceBlocked) {
                NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), false,
                        "Нельзя создать крепость вне территории государства или при заблокированном сохранении",
                        o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
                return;
            }
            int created = executeMilitaryCommand(p.createCommandSourceStack(), "military.fort_create",
                    o.target(), o.arg() + "|" + o.kind(),
                    "military:campaign-fort-create:" + o.requestId().replace("-", ""),
                    () -> FortService.createDirect(p.createCommandSourceStack(), o.target(), o.arg(), o.kind(), realm));
            NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), created > 0,
                    created > 0 ? "Крепость создана и сохранена" : "Создание крепости отклонено или не сохранено",
                    o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
            return;
        }
        if (o.action() == OrderPacket.CAMPAIGN_FORT_NEARBY_SUPPORT) {
            int fortId = Integer.parseInt(o.target());
            Forts.Fort fort = FORTS.get(fortId);
            MapData map = EditorManager.dataFor(p.serverLevel());
            String realm = map == null ? "" : playerRealm(p.createCommandSourceStack(), map);
            boolean authorized = fort != null && (p.hasPermissions(2)
                    || realm.equals(fort.realm) || p.getUUID().toString().equals(fort.owner));
            if (!authorized || actionPersistenceBlocked || campaignFortEngaged(fortId)) {
                String reason = !authorized ? "Нет полномочий менять участие этого гарнизона"
                        : campaignFortEngaged(fortId) ? "Нельзя менять готовность гарнизона во время боя"
                        : "Сохранение военных данных заблокировано";
                NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), false,
                        reason, o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
                return;
            }
            boolean requested = o.kind() == 1;
            boolean previous = fort.supportsNearbyCampaignBattles;
            int accepted = executeMilitaryCommand(p.createCommandSourceStack(), "military.fort_nearby_battle_support",
                    Integer.toString(fortId), Boolean.toString(requested),
                    "military:fort-nearby-support:" + o.requestId().replace("-", ""), () -> {
                        fort.supportsNearbyCampaignBattles = requested;
                        return 1;
                    });
            if (accepted <= 0) fort.supportsNearbyCampaignBattles = previous;
            NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), accepted > 0,
                    accepted > 0 ? (requested ? "Участие гарнизона в соседних сражениях разрешено"
                            : "Участие гарнизона в соседних сражениях отключено")
                            : "Настройка участия гарнизона не сохранена",
                    o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
            return;
        }
        if (o.action() == OrderPacket.CAMPAIGN_FORT_GARRISON) {
            String[] fields = o.target().split(":", 2);
            int fortId = Integer.parseInt(fields[0]);
            MapData map = EditorManager.dataFor(p.serverLevel());
            Forts.Fort fort = FORTS.get(fortId);
            String realm = map == null ? "" : playerRealm(p.createCommandSourceStack(), map);
            if (fort == null || !realm.equals(fort.realm) || actionPersistenceBlocked) {
                NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), false,
                        "Гарнизон недоступен: крепость не принадлежит вашему государству или сохранение заблокировано",
                        o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
                return;
            }
            int[] made = {0};
            int accepted = executeMilitaryCommand(p.createCommandSourceStack(), "military.campaign_fort_garrison",
                    Integer.toString(fortId), fields[1] + "|" + o.arg(),
                    "military:campaign-garrison:" + o.requestId().replace("-", ""), () -> {
                        made[0] = FortService.garrisonDirect(p.createCommandSourceStack(), fortId, fields[1], o.arg());
                        return made[0] > 0 ? 1 : 0;
                    });
            boolean ok = accepted > 0;
            NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), ok,
                    ok ? (made[0] > 0 ? "Гарнизон пополнен: +" + made[0] : "Приказ пополнения уже был исполнен ранее")
                            : "Пополнение гарнизона отклонено или не сохранено",
                    o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
            return;
        }
        if (o.action() == OrderPacket.CAMPAIGN_BATTLE_CHOOSE) {
            String choice = switch (o.kind()) { case 0 -> "attack"; case 1 -> "auto"; case 2 -> "retreat"; default -> ""; };
            int accepted = chooseCampaignBattle(p.createCommandSourceStack(), o.target(), choice, o.arg());
            NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), accepted > 0,
                    accepted > 0 ? "Решение принято и сохранено" : "Решение отклонено; проверьте журнал столкновения",
                    o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
            return;
        }
        if (o.action() == OrderPacket.CAMPAIGN_PRISONER_RELEASE) {
            var captive = CAPTIVES.get(o.target());
            MapData map = EditorManager.dataFor(p.serverLevel());
            String realm = map == null ? "" : playerRealm(p.createCommandSourceStack(), map);
            if (captive == null || (!p.hasPermissions(2) && !Objects.equals(realm, captive.captorRealm())) || actionPersistenceBlocked) {
                NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), false,
                        "Пленник недоступен вашему государству или сохранение заблокировано",
                        o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
                return;
            }
            int released = executeMilitaryCommand(p.createCommandSourceStack(), "military.prisoner_release",
                    o.target(), captive.captorRealm(),
                    "military:prisoner-release:" + o.requestId().replace("-", ""),
                    () -> releaseCampaignCaptive(o.target(), captive.captorRealm()) ? 1 : 0);
            NET.send(PacketDistributor.PLAYER.with(() -> p), new OrderResultPacket(o.requestId(), released > 0,
                    released > 0 ? "Пленник освобождён" : "Освобождение не выполнено",
                    o.action(), o.kind(), o.arg(), List.of(), 0, p.getY(), 0, o.target(), false));
            return;
        }
        // Read-only permanent-squad queries do not require a physical selection.
        if (o.action() == OrderPacket.SQUAD_LIST) { sendSquadList(p, o); return; }
        if (o.action() == OrderPacket.SQUAD_SELECT) { selectPersistentSquad(p, o); return; }
        if (o.action() == OrderPacket.HIERARCHY_ORDER) { handleHierarchyOrder(p, o); return; }
        if (o.action() == OrderPacket.MOB_PROFILE) { handleExternalMobProfilePacket(p, o); return; }
        // BUILD_LIST is the one intentional empty-ID request. All mutations need
        // concrete entity UUIDs so client/server logs cannot confuse an empty UI query
        // with an order that should have moved units.
        if (o.action() != OrderPacket.BUILD_LIST && o.action() != OrderPacket.BUILD && (o.ids() == null || o.ids().isEmpty())) {
            LOGGER.warn("RTS order rejected before execution: player={}, request={}, action={}, reason=empty-selection",
                    p.getGameProfile().getName(), o.requestId(), o.action());
            sendOrderResult(p, o, false, "Сервер получил пустой список подразделений");
            return;
        }
        // BUILD_LIST is a read-only UI query and intentionally does not create a mutation receipt.
        if (o.action() == OrderPacket.BUILD_LIST) {
            // This request populates both the construction catalogue and the troop
            // creator. Returning through handleOrderDirect used to do nothing: the
            // client waited forever with an empty recruitOptions list, so the visible
            // "Создать отряды" panel could never submit a valid unit type.
            BuildControl.sendList(p, o.x(), o.z(), o.target(), o.kind(), o.requestId(), o.arg());
            return;
        }
        if (actionPersistenceBlocked) {
            sendOrderResult(p, o, false, "Военные приказы заблокированы после ошибки сохранения; требуется перезапуск и сверка");
            return;
        }
        if (orderTargetsWorkerRoster(p, o)
                && dev.worldforge.settle.mc.SettleMod.actionsBlocked()) {
            sendOrderResult(p, o, false, "Изменения поселений заблокированы после ошибки сохранения; требуется перезапуск и сверка");
            return;
        }
        String actor = p.getUUID().toString();
        LOGGER.info("RTS order received: player={}, request={}, action={}, kind={}, units={}, target=({}, {})",
                p.getGameProfile().getName(), o.requestId(), o.action(), o.kind(), o.ids().size(), o.x(), o.z());
        long minute = dev.worldforge.mod.api.WorldForgeApi.clock().worldMinute();
        String requestId = "troop:" + java.util.UUID.nameUUIDFromBytes(
                (actor + ":" + o.requestId()).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        var request = new dev.worldforge.mod.api.ActionExecutionService.Request(
                requestId, "military.client_order", actor, "selection", List.of(o.toString()), minute);
        try {
            var task = dev.worldforge.mod.api.WorldForgeApi.actionExecution().execute(request,
                    req -> {
                        if (p.server.getPlayerList().getPlayer(p.getUUID()) == null)
                            return "Игрок отключился до исполнения приказа";
                        if (actionPersistenceBlocked)
                            return "Военные приказы заблокированы после ошибки сохранения; требуется перезапуск и сверка";
                        if (orderTargetsWorkerRoster(p, o)
                                && dev.worldforge.settle.mc.SettleMod.actionsBlocked())
                            return "Изменения поселений заблокированы после ошибки сохранения; требуется перезапуск и сверка";
                        return null;
                    },
                    (req, attempt) -> {
                        ActionResult result;
                        try { result = handleOrderDirect(p, o); }
                        catch (RuntimeException ex) {
                            actionPersistenceBlocked = true;
                            return ActionResult.fail("Военный приказ завершился исключением; дальнейшие приказы заблокированы до сверки: " + ex.getMessage());
                        }
                        if (!result.ok) {
                            LOGGER.warn("RTS order rejected during execution: player={}, request={}, message={}",
                                    p.getGameProfile().getName(), o.requestId(), result.message);
                            return result;
                        }
                        LOGGER.info("RTS order applied to runtime state: player={}, request={}, message={}",
                                p.getGameProfile().getName(), o.requestId(), result.message);
                        if (!saveDurably()) {
                            actionPersistenceBlocked = true;
                            return ActionResult.fail("Приказ применён в памяти, но военные снимки не сохранены; дальнейшие приказы заблокированы до сверки");
                        }
                        if (ModList.get().isLoaded("wf_settle")
                                && (o.action() == OrderPacket.BUILD || orderTargetsWorkerRoster(p, o))
                                && !dev.worldforge.settle.mc.SettleMod.persistActionMutation(p.server)) {
                            actionPersistenceBlocked = true;
                            return ActionResult.fail("Приказ изменил состояние поселения в памяти, но снимок не сохранён; военные и поселения заблокированы до сверки");
                        }
                        return result;
                    }, null, minute,
                    dev.worldforge.mod.WorldForgeMod.actionExecutionFile(p.server));
            boolean accepted = task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED;
            sendOrderResult(p, o, accepted, task.message());
        } catch (RuntimeException ex) {
            sendOrderResult(p, o, false, "Не удалось принять приказ: " + ex.getMessage());
        }
    }

    /** Send a terminal result only after ActionExecutionService has committed its durable receipt. */
    private static void sendOrderResult(ServerPlayer player, OrderPacket order, boolean accepted, String message) {
        if (player == null || order == null || order.action() == OrderPacket.BUILD_LIST) return;
        int receiptAction = order.action(), receiptKind = order.kind(), receiptArg = order.arg();
        List<String> receiptIds = order.ids();
        if (order.action() == OrderPacket.SQUAD_ORDER) {
            Squads.Squad squad = order.ids().isEmpty() ? null : SQUADS.get(order.ids().get(0));
            receiptAction = order.arg() == 0 ? OrderPacket.ORDER
                    : order.arg() == 1 ? OrderPacket.FORMATION : OrderPacket.STANCE;
            receiptKind = order.arg() == 0 ? order.kind() : 0;
            receiptArg = order.arg() == 0 ? 0 : order.kind();
            receiptIds = resolveLoadedSquadMembers(player, squad);
        }
        double x = order.x();
        double y = Double.isFinite(order.y()) ? order.y() : player.getY();
        double z = order.z();
        if (accepted && order.action() == OrderPacket.ORDER
                && order.kind() == Squads.Kind.ATTACK.ordinal()) {
            try {
                UUID targetId = UUID.fromString(order.target());
                for (ServerLevel level : player.server.getAllLevels()) {
                    Entity target = level.getEntity(targetId);
                    if (target != null && target.isAlive()) {
                        x = target.getX(); y = target.getY(); z = target.getZ();
                        break;
                    }
                }
            } catch (IllegalArgumentException ignored) {
                // A target can disappear between validation and execution; retain the issued coordinates.
            }
        }
        NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                order.requestId(), accepted, message, receiptAction, receiptKind, receiptArg,
                receiptIds, x, y, z, order.target(), order.queue()));
    }

    private static ActionResult handleOrderDirect(ServerPlayer p, OrderPacket o) {
        String owner = p.getUUID().toString();
        switch (o.action()) {
            case OrderPacket.HEAL_ASSIGN -> {
                Entity rawPatient;
                try { rawPatient = p.serverLevel().getEntity(UUID.fromString(o.target())); }
                catch (RuntimeException invalid) { rawPatient = null; }
                if (!(rawPatient instanceof net.minecraft.world.entity.LivingEntity patient)
                        || !patient.isAlive() || !p.serverLevel().equals(patient.level())
                        || patient.getHealth() >= patient.getMaxHealth() * 0.80D)
                    return ActionResult.fail("Цель лечения недоступна или уже восстановилась");
                int accepted = 0;
                for (String raw : o.ids()) {
                    Entity entity;
                    try { entity = p.serverLevel().getEntity(UUID.fromString(raw)); }
                    catch (RuntimeException invalid) { entity = null; }
                    if (!(entity instanceof Mob healer) || !healer.isAlive()) continue;
                    var army = healer.getPersistentData().getCompound("wf_army_member");
                    if (!owner.equals(army.getString("owner"))) continue;
                    String role = army.getString("role").toLowerCase(Locale.ROOT);
                    if (!(role.contains("heal") || role.contains("healer") || role.contains("medic") || role.contains("priest")
                            || role.contains("support"))) continue;
                    if (dev.worldforge.people.mc.ExternalAbilityBridge.assignHealingPatient(healer, patient))
                        accepted++;
                }
                return accepted > 0
                        ? ActionResult.ok("Лечебный приказ назначен: " + accepted + " лекарь(я) · цель " + patient.getName().getString())
                        : ActionResult.fail("Выделенные юниты не являются доступными лекарями вашего отряда");
            }
            case OrderPacket.SQUAD_ORDER -> {
                if (o.ids().size() != 1) return ActionResult.fail("Не указан постоянный отряд");
                Squads.Squad squad = SQUADS.get(o.ids().get(0));
                if (squad == null || !owner.equals(squad.owner) || squad.transientSelection)
                    return ActionResult.fail("Постоянный отряд не найден или не принадлежит игроку");
                List<String> loaded = resolveLoadedSquadMembers(p, squad);
                if (loaded.isEmpty()) return ActionResult.fail("Участники отряда сейчас не загружены в мире");
                if (o.arg() == 0) {
                    // A direct player command always reclaims this squad from its helper.
                    DELEGATION.reclaim(squad.id);
                    Squads.Kind kind = Squads.Kind.values()[o.kind()];
                    if (kind == Squads.Kind.STOP || kind == Squads.Kind.HOLD)
                        squad.formationLocked = true;
                    MixedOrders.RosterPlan plan = MixedOrders.plan(kind, squad.roster);
                    OrderPacket adapterOrder = new OrderPacket(OrderPacket.ORDER, loaded, o.kind(),
                            o.x(), o.y(), o.z(), o.target(), o.queue(), 0, o.requestId());
                    ActionResult npcResult = plan.characters() ? NpcBodyOrders.command(p, adapterOrder) : null;
                    ActionResult workerResult = null;
                    if (plan.workers() != MixedOrders.WorkerAction.NONE) {
                        int workerAction = switch (plan.workers()) {
                            case MOVE -> OrderPacket.WORK;
                            case FOLLOW -> OrderPacket.WORK_FOLLOW;
                            case HOLD -> OrderPacket.WORK_HOLD;
                            case STOP -> OrderPacket.WORK_STOP;
                            default -> OrderPacket.WORK_STOP;
                        };
                        workerResult = WorkerControl.command(p, new OrderPacket(workerAction, loaded, 0,
                                o.x(), o.z(), plan.workers() == MixedOrders.WorkerAction.FOLLOW
                                ? (o.target().isBlank() ? p.getUUID().toString() : o.target()) : "",
                                o.queue(), 0, o.requestId()));
                    }
                    if (plan.troops() || plan.externalMobs()) {
                        Squads.Order command = kind == Squads.Kind.ATTACK
                                ? new Squads.Order(kind, 0, 0, o.target())
                                : new Squads.Order(kind, o.x(), o.y(), o.z(), o.target());
                        SQUADS.command(squad.id, command, o.queue());
                    }
                    boolean anyAccepted = plan.troops() || plan.externalMobs()
                            || npcResult != null && npcResult.ok
                            || workerResult != null && workerResult.ok;
                    if (!anyAccepted) return ActionResult.fail("Ни один исполнитель отряда не принял приказ");
                    return ActionResult.ok("Приказ «" + kind.title + "» передан постоянному отряду "
                            + squad.name + " · загружено " + loaded.size() + "/" + squad.roster.size());
                }
                if (o.arg() == 2) {
                    squad.stance = Squads.Stance.values()[o.kind()];
                    return ActionResult.ok("Стойка «" + squad.stance.title + "» назначена отряду " + squad.name);
                }
                Formations.Type formation = Formations.Type.values()[Math.floorMod(o.kind(), Formations.Type.values().length)];
                double facing = squad.yaw;
                double spacing = 1.7D;
                int columns = 0;
                double depthScale = squad.formationDepthScale;
                double rankSpacing = squad.formationRankSpacing;
                double frontSpan = squad.formationFrontSpan;
                if (o.queue()) {
                    try {
                        String[] orientation = o.target().split("\\|", -1);
                        facing = Double.parseDouble(orientation[0]);
                        if (orientation.length > 1) spacing = Double.parseDouble(orientation[1]);
                        if (orientation.length > 2) columns = Integer.parseInt(orientation[2]);
                        if (orientation.length > 3) depthScale = Double.parseDouble(orientation[3]);
                        if (orientation.length > 4) rankSpacing = Double.parseDouble(orientation[4]);
                        if (orientation.length > 5) frontSpan = Double.parseDouble(orientation[5]);
                        if (orientation.length > 6) return ActionResult.fail("Некорректные параметры построения");
                    } catch (RuntimeException invalid) { return ActionResult.fail("Некорректные параметры построения"); }
                } else {
                    for (String id : loaded) {
                        Entity entity;
                        try { entity = p.serverLevel().getEntity(UUID.fromString(id)); }
                        catch (RuntimeException invalid) { entity = null; }
                        if (entity != null) { facing = entity.getYRot(); break; }
                    }
                }
                double cx = o.queue() ? o.x() : squad.cx;
                double cz = o.queue() ? o.z() : squad.cz;
                if (!o.queue()) {
                    double sumX = 0, sumZ = 0;
                    int count = 0;
                    for (String id : loaded) {
                        Entity entity;
                        try { entity = p.serverLevel().getEntity(UUID.fromString(id)); }
                        catch (RuntimeException invalid) { entity = null; }
                        if (entity == null) continue;
                        sumX += entity.getX();
                        sumZ += entity.getZ();
                        count++;
                    }
                    if (count > 0) { cx = sumX / count; cz = sumZ / count; }
                }
                if (!Double.isFinite(facing) || !Double.isFinite(spacing) || !Double.isFinite(depthScale)
                        || !Double.isFinite(rankSpacing) || rankSpacing < 0.5D || rankSpacing > 8.0D
                        || spacing < 1.35D || spacing > 2.15D || depthScale < 0.5D || depthScale > 3.0D
                        || !Double.isFinite(frontSpan) || frontSpan < 0.0D || frontSpan > 512.0D
                        || columns < 0 || columns > Squads.MAX_SIZE)
                    return ActionResult.fail("Параметры построения вне допустимого диапазона");
                OrderPacket formationPacket = new OrderPacket(OrderPacket.FORMATION, loaded, 0,
                        cx, cz, facing + "|" + spacing + "|" + columns + "|" + depthScale + "|" + rankSpacing + "|" + frontSpan, true, formation.ordinal(), o.requestId());
                FormationOrders.Context formationContext = FormationOrders.collect(p, formationPacket);
                if (formationContext == null) return ActionResult.fail("Не удалось собрать участников построения");
                List<double[]> formationWorld = formationContext.positions(squad);
                for (FormationOrders.Participant participant : formationContext.participants) {
                    if (participant.squad() != squad || !(participant.entity() instanceof TroopEntity)) continue;
                    int slot = formationContext.slot(participant);
                    if (slot < 0 || slot >= formationWorld.size())
                        return ActionResult.fail("Построение отменено: для бойца не найден постоянный слот");
                    double[] point = formationWorld.get(slot);
                    if (!dev.worldforge.troops.FormationSlotAvailability.usable(point))
                        return ActionResult.fail("Построение отменено: закреплённое место бойца временно недоступно");
                    int bx = net.minecraft.util.Mth.floor(point[0]), bz = net.minecraft.util.Mth.floor(point[1]);
                    BlockPos sample = new BlockPos(bx, p.serverLevel().getMinBuildHeight() + 1, bz);
                    if (!isChunkLoaded(p.serverLevel(), sample))
                        return ActionResult.fail("Построение отменено: назначенное место находится в незагруженном чанке");
                    int ty = point.length >= 3 ? (int)Math.floor(point[2] + 1.0e-4D)
                            : p.serverLevel().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                    BlockPos feet = new BlockPos(bx, ty, bz), floor = feet.below();
                    net.minecraft.world.level.block.state.BlockState support = p.serverLevel().getBlockState(floor);
                    if (ty <= p.serverLevel().getMinBuildHeight() || ty >= p.serverLevel().getMaxBuildHeight() - 2
                            || support.is(net.minecraft.tags.BlockTags.LOGS)
                            || support.is(net.minecraft.tags.BlockTags.LEAVES)
                            || !support.isFaceSturdy(p.serverLevel(), floor, net.minecraft.core.Direction.UP)
                            || !p.serverLevel().getBlockState(feet).getCollisionShape(p.serverLevel(), feet).isEmpty()
                            || !p.serverLevel().getBlockState(feet.above()).getCollisionShape(p.serverLevel(), feet.above()).isEmpty())
                        return ActionResult.fail("Построение отменено: место для бойца занято или непроходимо");
                }

                ActionResult npcFormation = NpcBodyOrders.formation(p, formationPacket, formationContext);
                ActionResult workerFormation = ModList.get().isLoaded("wf_settle")
                        ? WorkerControl.formation(p, formationPacket, formationContext) : null;
                boolean troopExecutor = !squad.members.isEmpty();
                boolean npcAccepted = npcFormation != null && npcFormation.ok;
                boolean workerAccepted = workerFormation != null && workerFormation.ok;
                if (!troopExecutor && !npcAccepted && !workerAccepted) {
                    String failure = npcFormation != null ? npcFormation.message
                            : workerFormation != null ? workerFormation.message
                            : "В отряде нет загруженных исполнителей построения";
                    return ActionResult.fail(failure);
                }
                // Commit the same canonical facing for every permanent squad, including
                // NPC/worker-only rosters. Combat look controls never own formation yaw.
                squad.formation = formation;
                squad.formationSpacing = spacing;
                squad.formationRankSpacing = rankSpacing;
                squad.formationColumns = columns;
                squad.formationDepthScale = depthScale;
                squad.formationFrontSpan = frontSpan > 0.0D ? frontSpan : Math.max(0, columns - 1) * spacing;
                squad.formationLocked = true;
                squad.yaw = net.minecraft.util.Mth.wrapDegrees((float) facing);
                squad.cx = cx;
                squad.cz = cz;
                if (troopExecutor) {
                    SQUADS.command(squad.id, new Squads.Order(Squads.Kind.REFORM, cx, cz, ""), false);
                    TroopController.requestImmediate(squad.id);
                }
                return ActionResult.ok("Построение «" + formation.title + "» назначено отряду "
                        + squad.name + (troopExecutor ? " · солдатный контур активен" : "")
                        + (npcAccepted ? " · " + npcFormation.message : "")
                        + (workerAccepted ? " · " + workerFormation.message : "")); }
            case OrderPacket.NPC_TASK -> { return NpcBodyOrders.work(p,o); }
            case OrderPacket.ORDER -> {
                // The player body joins the same ephemeral typed controller as selected NPCs/mobs.
                ActionResult npcResult = null;
                ActionResult externalMobResult = null;
                Squads.Order ord = o.kind() == Squads.Kind.ATTACK.ordinal()
                        ? new Squads.Order(Squads.Kind.ATTACK, 0, 0, o.target())
                        : new Squads.Order(Squads.Kind.values()[Math.max(0, Math.min(o.kind(), Squads.Kind.values().length - 1))],
                                o.x(), o.y(), o.z(), o.target());
                List<String> selectedTroops = troopIds(o);
                boolean selectedWorkers = ModList.get().isLoaded("wf_settle") && WorkerControl.anyWorker(p, o);
                MixedOrders.Plan mixed = MixedOrders.plan(ord.kind(), selectedWorkers, !selectedTroops.isEmpty());
                ActionResult workerResult = null;
                // Build one typed roster for the whole selected group. NPCs, workers and
                // adopted mobs remain canonical participants; the temporary overlay only
                // leases execution and never rewrites their permanent squad membership.
                LinkedHashSet<Squads.MemberRef> selectedOtherMembers = new LinkedHashSet<>();
                Map<Squads.MemberRef, String> selectedPhysicalEntities = new LinkedHashMap<>();
                for (String rawId : o.ids()) {
                    Entity selectedEntity;
                    try {
                        UUID selectedId = UUID.fromString(rawId);
                        selectedEntity = selectedId.equals(p.getUUID())
                                ? p : p.serverLevel().getEntity(selectedId);
                    } catch (RuntimeException invalid) { selectedEntity = null; }
                    if (selectedEntity == null || !selectedEntity.isAlive()) continue;
                    Squads.MemberRef selectedMember = selectedEntity == p
                            ? new Squads.MemberRef(Squads.MemberKind.PLAYER_BODY, p.getUUID().toString())
                            : NpcBodyOrders.memberRef(p, selectedEntity);
                    if (selectedMember == null) selectedMember = ExternalMobController.memberRef(p, selectedEntity);
                    if (selectedMember == null && ModList.get().isLoaded("wf_settle"))
                        selectedMember = WorkerControl.memberRef(p, selectedEntity);
                    if (selectedMember == null) continue;
                    selectedOtherMembers.add(selectedMember);
                    selectedPhysicalEntities.put(selectedMember, selectedEntity.getUUID().toString());
                }
                // A participant in the typed overlay must never also receive a direct
                // adapter command: that would create two controllers for one entity.
                if (selectedOtherMembers.isEmpty()) {
                    npcResult = NpcBodyOrders.command(p, o);
                    externalMobResult = ExternalMobController.command(p, o);
                    if (mixed.workers() != MixedOrders.WorkerAction.NONE) {
                        int workerAction = switch (mixed.workers()) {
                            case MOVE -> OrderPacket.WORK;
                            case FOLLOW -> OrderPacket.WORK_FOLLOW;
                            case HOLD -> OrderPacket.WORK_HOLD;
                            case STOP -> OrderPacket.WORK_STOP;
                            default -> -1;
                        };
                        if (workerAction >= 0) {
                            String workerTarget = mixed.workers() == MixedOrders.WorkerAction.FOLLOW ? o.target() : "";
                            OrderPacket workerOrder = new OrderPacket(workerAction, o.ids(), 0, o.x(), o.z(),
                                    workerTarget, o.queue(), 0);
                            workerResult = WorkerControl.command(p, workerOrder);
                            p.displayClientMessage(Component.literal(workerResult.message), true);
                        }
                    }
                }
                if (!mixed.commandTroops()) {
                    if (!selectedOtherMembers.isEmpty()) {
                        Squads.Squad mixedGroup = SQUADS.commandMixedUnits(owner, List.of(),
                                selectedOtherMembers, selectedPhysicalEntities, ord, o.queue());
                        if (mixedGroup != null) {
                            TroopController.requestImmediate(mixedGroup.id);
                            String message = mixedGroup.name + " (" + mixedGroup.roster.size()
                                    + "): " + ord.kind().title;
                            return ActionResult.ok(message);
                        }
                    }
                    return npcResult!=null?npcResult:
                            (externalMobResult!=null?externalMobResult:(workerResult != null ? workerResult : ActionResult.fail("Не выбраны подходящие рабочие или военные подразделения")));
                }
                for (String id : selectedTroops) {
                    Squads.Squad routed = SQUADS.squadOf(id);
                    if (routed != null && routed.owner.equals(owner) && routed.routed && ord.kind() != Squads.Kind.STOP) {
                        String reason = "Отряд «" + routed.name + "» бежит и не слушает приказов";
                        p.displayClientMessage(Component.literal(reason), true);
                        return workerResult != null && workerResult.ok
                                ? ActionResult.ok("Приказ рабочим выполнен частично; " + reason)
                                : ActionResult.fail(reason);
                    }
                }
                // Preserve the canonical commander when a partial selection splits its source squad.
                String selectedCommanderId = "";
                String selectedCommanderSourceSquad = "";
                boolean selectedCommanderHero = false;
                int selectedCommanderRank = 0;
                boolean multipleSelectedCommanders = false;
                for (String selectedId : selectedTroops) {
                    TroopEntity selected = LIVE.get(selectedId);
                    Squads.Squad sourceSquad = SQUADS.squadOf(selectedId);
                    if (selected == null || sourceSquad == null || sourceSquad.leaderCharacterId.isBlank()
                            || !sourceSquad.leaderCharacterId.equals(selected.characterId)) continue;
                    if (!selectedCommanderId.isBlank()
                            && !selectedCommanderId.equals(sourceSquad.leaderCharacterId)) {
                        multipleSelectedCommanders = true;
                        break;
                    }
                    selectedCommanderId = sourceSquad.leaderCharacterId;
                    selectedCommanderSourceSquad = sourceSquad.id;
                    selectedCommanderHero = sourceSquad.leaderHero;
                    selectedCommanderRank = sourceSquad.leadershipRank;
                }
                // Snapshot all canonical squads before commandUnits creates a transient
                // overlay for partial mixed selections. Every fully selected squad is a
                // direct player takeover, not only the first squad returned by the executor.
                List<String> fullySelectedSquads = SQUADS.fullySelectedSquadIds(owner, selectedTroops);
                Squads.Squad squad = selectedOtherMembers.isEmpty()
                        ? SQUADS.commandUnits(owner, selectedTroops, ord, o.queue())
                        : SQUADS.commandMixedUnits(owner, selectedTroops, selectedOtherMembers,
                                selectedPhysicalEntities, ord, o.queue());
                if (squad != null) {
                    for (String selectedSquadId : fullySelectedSquads)
                        DELEGATION.reclaim(selectedSquadId);
                    boolean selectedCommanderIsInTarget = false;
                    if (!multipleSelectedCommanders && !selectedCommanderId.isBlank()
                            && !squad.id.equals(selectedCommanderSourceSquad)) {
                        for (String memberId : squad.members) {
                            TroopEntity member = LIVE.get(memberId);
                            if (member != null && selectedCommanderId.equals(member.characterId)) {
                                selectedCommanderIsInTarget = true;
                                break;
                            }
                        }
                    }
                    if (selectedCommanderIsInTarget) {
                        squad.leaderCharacterId = selectedCommanderId;
                        squad.leaderHero = selectedCommanderHero;
                        squad.leadershipRank = selectedCommanderRank;
                        Squads.Squad sourceSquad = SQUADS.get(selectedCommanderSourceSquad);
                        if (sourceSquad != null && selectedCommanderId.equals(sourceSquad.leaderCharacterId)) {
                            sourceSquad.leaderCharacterId = "";
                            sourceSquad.leaderHero = false;
                            sourceSquad.leadershipRank = 0;
                        }
                    }
                    // A transient overlay is not a canonical squad and never owns delegation.
                    if (!squad.transientSelection) DELEGATION.reclaim(squad.id);
                    TroopController.requestImmediate(squad.id);
                    String message = squad.name + " (" + squad.members.size() + "): " + ord.kind().title;
                    p.displayClientMessage(Component.literal(message), true);
                    return ActionResult.ok(workerResult != null && !workerResult.ok
                            ? message + "; приказ рабочим не выполнен: " + workerResult.message : message);
                }
                if (npcResult != null && npcResult.ok) return npcResult;
                if (externalMobResult != null && externalMobResult.ok) return externalMobResult;
                if (workerResult != null && workerResult.ok) return workerResult;
                String failure = npcResult != null ? npcResult.message
                        : externalMobResult != null ? externalMobResult.message
                        : workerResult != null ? workerResult.message
                        : "Не найдено принадлежащих игроку подразделений для приказа";
                return ActionResult.fail(failure);
            }
            case OrderPacket.FORMATION, OrderPacket.STANCE -> {
                Map<Squads.Squad, List<TroopEntity>> selectedBySquad = new LinkedHashMap<>();
                Set<String> seenTroops = new LinkedHashSet<>();
                for (String id : troopIds(o)) {
                    if (id == null || !seenTroops.add(id)) continue;
                    TroopEntity troop = LIVE.get(id);
                    if (troop == null || !owner.equals(troop.ownerId())) continue;
                    Squads.Squad canonical = SQUADS.squadOf(id);
                    if (canonical != null && owner.equals(canonical.owner))
                        selectedBySquad.computeIfAbsent(canonical, ignored -> new ArrayList<>()).add(troop);
                }

                if (o.action() == OrderPacket.STANCE) {
                    int changed = 0;
                    for (Map.Entry<Squads.Squad, List<TroopEntity>> entry : selectedBySquad.entrySet()) {
                        Squads.Squad canonical = entry.getKey();
                        if (entry.getValue().size() != canonical.members.size()) continue;
                        canonical.stance = Squads.Stance.values()[Math.floorMod(o.arg(), Squads.Stance.values().length)];
                        changed++;
                    }
                    if (changed == 0) return ActionResult.fail("Для смены постоянной стойки выделите целый отряд");
                    String message = "Стойка изменена · отрядов: " + changed;
                    p.displayClientMessage(Component.literal(message), true);
                    return ActionResult.ok(message);
                }

                FormationOrders.Context formation = FormationOrders.collect(p, o);
                if (formation == null) return ActionResult.fail("Не выбраны принадлежащие игроку участники построения");
                Map<Squads.Squad, List<String>> troopGroups = new LinkedHashMap<>();
                for (FormationOrders.Participant participant : formation.participants) {
                    if (!(participant.entity() instanceof TroopEntity troop)) continue;
                    if (participant.squad() == null || !owner.equals(participant.squad().owner)) continue;
                    List<double[]> positions = formation.positions(participant.squad());
                    int slot = formation.slot(participant);
                    if (slot < 0 || slot >= positions.size())
                        return ActionResult.fail("Построение отменено: для бойца не найден постоянный слот");
                    // A blocked/unloaded slot rejects only its own participant. The
                    // remaining members keep their canonical slot numbers and proceed.
                    if (!dev.worldforge.troops.FormationSlotAvailability.usable(positions.get(slot))) continue;
                    troopGroups.computeIfAbsent(participant.squad(), ignored -> new ArrayList<>())
                            .add(troop.getUUID().toString());
                }

                ActionResult npcResult = NpcBodyOrders.formation(p, o, formation);
                ActionResult externalMobResult = ExternalMobController.formation(p, o, formation);
                ActionResult workerResult = ModList.get().isLoaded("wf_settle")
                        ? WorkerControl.formation(p, o, formation) : null;

                int issuedTroops = 0;
                int issuedOtherBattleMembers = 0;
                List<String> allSelectedTroops = troopGroups.values().stream()
                        .flatMap(List::stream).distinct().toList();
                LinkedHashSet<Squads.MemberRef> otherBattleMembers = new LinkedHashSet<>();
                Map<Squads.MemberRef, String> physicalBattleEntities = new LinkedHashMap<>();
                for (FormationOrders.Participant participant : formation.participants) {
                    Entity entity = participant.entity();
                    if (entity == null || (participant.squad() != null && !owner.equals(participant.squad().owner))) continue;
                    List<double[]> positions = formation.positions(participant.squad());
                    int slot = formation.slot(participant);
                    if (slot < 0 || slot >= positions.size() || !FormationSlotAvailability.usable(positions.get(slot))) continue;
                    Squads.MemberRef ref = null;
                    if (entity == p) ref = new Squads.MemberRef(Squads.MemberKind.PLAYER_BODY, p.getUUID().toString());
                    else if (entity instanceof TroopEntity troop) ref = new Squads.MemberRef(Squads.MemberKind.TROOP, troop.getUUID().toString());
                    else {
                        ref = NpcBodyOrders.memberRef(p, entity);
                        if (ref == null) ref = ExternalMobController.memberRef(p, entity);
                        if (ref == null && ModList.get().isLoaded("wf_settle")) ref = WorkerControl.memberRef(p, entity);
                    }
                    if (ref == null) continue;
                    physicalBattleEntities.put(ref, entity.getUUID().toString());
                    if (ref.kind() != Squads.MemberKind.TROOP) otherBattleMembers.add(ref);
                }
                if (!allSelectedTroops.isEmpty() || !otherBattleMembers.isEmpty()) {
                    // One ephemeral controller owns all selected participant kinds without rewriting canonical rosters.
                    Squads.Squad battleGroup = SQUADS.commandBattleGroup(owner, allSelectedTroops,
                            otherBattleMembers, physicalBattleEntities,
                            new Squads.Order(Squads.Kind.REFORM, formation.centerX, formation.centerZ, ""));
                    if (battleGroup != null) {
                        battleGroup.formation = formation.type;
                        battleGroup.formationSpacing = formation.spacing;
                        battleGroup.formationRankSpacing = formation.rankSpacing;
                        battleGroup.formationColumns = formation.columns;
                        battleGroup.formationDepthScale = formation.depthScale;
                        battleGroup.formationFrontSpan = formation.frontSpan > 0.0D
                                ? formation.frontSpan : Math.max(0, formation.columns - 1) * formation.spacing;
                        battleGroup.formationLocked = true;
                        battleGroup.yaw = formation.yaw;
                        battleGroup.cx = formation.centerX;
                        battleGroup.cz = formation.centerZ;
                        for (FormationOrders.Participant participant : formation.participants) {
                            int slot = formation.slot(participant);
                            List<double[]> positions = formation.positions(participant.squad());
                            if (slot < 0 || slot >= positions.size()
                                    || !FormationSlotAvailability.usable(positions.get(slot))) continue;
                            if (participant.entity() instanceof TroopEntity troop
                                    && allSelectedTroops.contains(troop.getUUID().toString())) {
                                battleGroup.deploymentSlots.put(troop.getUUID().toString(), positions.get(slot).clone());
                            } else if (participant.member().kind() == Squads.MemberKind.PLAYER_BODY) {
                                net.minecraft.nbt.CompoundTag target = new net.minecraft.nbt.CompoundTag();
                                target.putDouble("x", positions.get(slot)[0]);
                                target.putDouble("z", positions.get(slot)[1]);
                                p.getPersistentData().put("wf_troops_player_formation_target", target);
                            }
                        }
                        issuedTroops = allSelectedTroops.size();
                        issuedOtherBattleMembers = otherBattleMembers.size();
                        TroopController.requestImmediate(battleGroup.id);
                    }
                }

                int acceptedNpc = npcResult != null && npcResult.ok ? 1 : 0;
                int acceptedExternal = externalMobResult != null && externalMobResult.ok ? 1 : 0;
                int acceptedWorkers = workerResult != null && workerResult.ok ? 1 : 0;
                if (issuedTroops == 0 && issuedOtherBattleMembers == 0
                        && acceptedNpc == 0 && acceptedExternal == 0 && acceptedWorkers == 0) {
                    String failure = npcResult != null ? npcResult.message
                            : externalMobResult != null ? externalMobResult.message
                            : workerResult != null ? workerResult.message
                            : "Не удалось выдать приказ построения";
                    return ActionResult.fail(failure);
                }
                String message = "Единый строй: " + formation.type.title
                        + " · бойцов: " + issuedTroops
                        + " · прочих участников: " + issuedOtherBattleMembers
                        + (npcResult == null ? "" : " · " + npcResult.message)
                        + (externalMobResult == null ? "" : " · " + externalMobResult.message)
                        + (workerResult == null ? "" : " · " + workerResult.message);
                p.displayClientMessage(Component.literal(message), true);
                return ActionResult.ok(message);
            }
            case OrderPacket.APPOINT -> {
                Map<String, String> leaders = new LinkedHashMap<>();
                for (String rawId : o.ids()) {
                    Entity entity; try { entity = p.serverLevel().getEntity(UUID.fromString(rawId)); } catch (RuntimeException invalid) { entity = null; }
                    Squads.MemberRef member = null; String characterId = "";
                    if (entity instanceof TroopEntity troop && troop.isAlive() && owner.equals(troop.ownerId())) {
                        member = new Squads.MemberRef(Squads.MemberKind.TROOP, troop.getUUID().toString());
                        characterId = troop.characterId == null ? "" : troop.characterId;
                    } else {
                        member = NpcBodyOrders.memberRef(p, entity);
                        if (member == null) member = ExternalMobController.memberRef(p, entity);
                        if (member != null) characterId = member.id();
                    }
                    if (member == null) continue;
                    Squads.Squad squad = member.kind() == Squads.MemberKind.TROOP
                            ? SQUADS.squadOf(member.id()) : SQUADS.memberSquadOf(member);
                    if (squad != null && owner.equals(squad.owner)
                            && (o.arg() < 0 || !characterId.isBlank())) leaders.putIfAbsent(squad.id, characterId);
                }
                int changed = 0;
                for (Map.Entry<String, String> entry : leaders.entrySet()) {
                    String character = o.arg() < 0 ? "" : entry.getValue();
                    if (o.arg() >= 0 && character.isBlank()) continue;
                    if (SQUADS.appointLeader(entry.getKey(), character, false, Math.max(0, o.arg()))) changed++;
                }
                String message = o.arg() < 0 ? "Командиры сняты: " + changed
                        : "Назначено командиров: " + changed + " · солдаты и NPC";
                p.displayClientMessage(Component.literal(message), true);
                return changed > 0 ? ActionResult.ok(message)
                        : ActionResult.fail("Выберите участника постоянного отряда с Character ID");
            }
            case OrderPacket.GROUP -> {
                LinkedHashSet<String> troopMembers = new LinkedHashSet<>();
                LinkedHashSet<Squads.MemberRef> otherMembers = new LinkedHashSet<>();
                for (String rawId : o.ids()) {
                    Entity entity; try { entity = p.serverLevel().getEntity(UUID.fromString(rawId)); } catch (RuntimeException invalid) { entity = null; }
                    if (entity instanceof TroopEntity troop && troop.isAlive() && owner.equals(troop.ownerId())) { troopMembers.add(troop.getUUID().toString()); continue; }
                    Squads.MemberRef npcRef = NpcBodyOrders.memberRef(p, entity); if (npcRef != null) { otherMembers.add(npcRef); continue; }
                    Squads.MemberRef externalRef = ExternalMobController.memberRef(p, entity); if (externalRef != null) { otherMembers.add(externalRef); continue; }
                    if (ModList.get().isLoaded("wf_settle")) { Squads.MemberRef workerRef = WorkerControl.memberRef(p, entity); if (workerRef != null) otherMembers.add(workerRef); }
                }
                int total = troopMembers.size() + otherMembers.size();
                if (total < 2) return ActionResult.fail("Для постоянного отряда выберите минимум двух своих солдат, NPC или рабочих");
                if (total > Squads.MAX_SIZE) return ActionResult.fail("В одном отряде может быть не больше " + Squads.MAX_SIZE + " участников");
                try {
                    Squads.Squad created = SQUADS.createMixed(owner, null, troopMembers, otherMembers);
                    for (String id : troopMembers) { TroopEntity troop = LIVE.get(id); if (troop != null) troop.setSquadId(created.id); }
                    for (Squads.MemberRef member : otherMembers) if (member.kind() == Squads.MemberKind.EXTERNAL_MOB) {
                        try { Entity entity = p.serverLevel().getEntity(UUID.fromString(member.id()));
                            if (!(entity instanceof Mob mob) || !ExternalMobController.rebindSquad(mob, owner, created.id))
                                throw new IllegalStateException("Не удалось привязать модового моба " + member.id());
                        } catch (RuntimeException failure) {
                            SQUADS.remove(created.id);
                            return ActionResult.fail("Не удалось завершить создание отряда: " + failure.getMessage());
                        }
                    }
                    String message = "Сформирован " + created.name + " · участников: " + SQUADS.memberCount(created)
                            + " (солдаты: " + troopMembers.size() + ", NPC/рабочие: " + otherMembers.size() + ")";
                    p.displayClientMessage(Component.literal(message), true); return ActionResult.ok(message);
                } catch (IllegalArgumentException | IllegalStateException rejected) { return ActionResult.fail("Не удалось сформировать отряд: " + rejected.getMessage()); }
            }
            case OrderPacket.SPLIT -> {
                LinkedHashSet<Squads.MemberRef> selected = new LinkedHashSet<>(); Squads.Squad source = null;
                for (String rawId : o.ids()) {
                    Entity entity; try { entity = p.serverLevel().getEntity(UUID.fromString(rawId)); } catch (RuntimeException invalid) { entity = null; }
                    Squads.MemberRef member = null;
                    if (entity instanceof TroopEntity troop && owner.equals(troop.ownerId())) member = new Squads.MemberRef(Squads.MemberKind.TROOP, troop.getUUID().toString());
                    if (member == null) member = NpcBodyOrders.memberRef(p, entity);
                    if (member == null) member = ExternalMobController.memberRef(p, entity);
                    if (member == null && ModList.get().isLoaded("wf_settle")) member = WorkerControl.memberRef(p, entity);
                    if (member == null) continue;
                    Squads.Squad current = member.kind() == Squads.MemberKind.TROOP ? SQUADS.squadOf(member.id()) : SQUADS.memberSquadOf(member);
                    if (current == null || !owner.equals(current.owner)) continue;
                    if (source == null) source = current; if (source != current) return ActionResult.fail("Для разделения выделите участников одного постоянного отряда");
                    selected.add(member);
                }
                if (source == null || selected.isEmpty()) return ActionResult.fail("Выделите участников существующего постоянного отряда");
                String previousLeader = source.leaderCharacterId;
                boolean previousLeaderHero = source.leaderHero; int previousLeaderRank = source.leadershipRank;
                Squads.Squad split = SQUADS.splitRoster(source.id, selected); if (split == null) return ActionResult.fail("Не удалось разделить выбранный состав");
                for (String id : split.members) {
                    TroopEntity troop = LIVE.get(id); if (troop != null) troop.setSquadId(split.id);
                    if (troop != null && !previousLeader.isBlank() && previousLeader.equals(troop.characterId)) {
                        split.leaderCharacterId = previousLeader; split.leaderHero = previousLeaderHero; split.leadershipRank = previousLeaderRank;
                        if (previousLeader.equals(source.leaderCharacterId)) { source.leaderCharacterId = ""; source.leaderHero = false; source.leadershipRank = 0; }
                    }
                }
                for (Squads.MemberRef member : split.roster) if (member.kind() == Squads.MemberKind.EXTERNAL_MOB) {
                    Entity entity;
                    try { entity = p.serverLevel().getEntity(UUID.fromString(member.id())); }
                    catch (RuntimeException invalid) { entity = null; }
                    if (entity instanceof Mob mob) ExternalMobController.rebindSquad(mob, owner, split.id);
                }
                String message = "Создан " + split.name + " · участников: " + SQUADS.memberCount(split);
                p.displayClientMessage(Component.literal(message), true); return ActionResult.ok(message);
            }
            case OrderPacket.WORK, OrderPacket.RELEASE, OrderPacket.WORK_STOP, OrderPacket.WORK_HOLD, OrderPacket.WORK_FOLLOW -> {
                if (!ModList.get().isLoaded("wf_settle")) return ActionResult.fail("Для управления рабочими нужен мод wf_settle");
                if (!WorkerControl.anyWorker(p, o)) return ActionResult.fail("В выборе нет рабочих");
                ActionResult result = WorkerControl.command(p, o);
                p.displayClientMessage(Component.literal(result.message), true);
                return result;
            }
            case OrderPacket.CONSTRUCTION_SITE -> {
                if (!ModList.get().isLoaded("wf_settle"))
                    return ActionResult.fail("Для строительства нужен wf_settle");
                ActionResult result = WorkerControl.constructionSite(p, o);
                p.displayClientMessage(Component.literal(result.message), true);
                return result;
            }
            case OrderPacket.WORK_AREA -> {
                if (!ModList.get().isLoaded("wf_settle")) return ActionResult.fail("Для рабочих зон нужен мод wf_settle");
                if (!WorkerControl.anyWorker(p, o)) return ActionResult.fail("В выборе нет рабочих");
                ActionResult result = WorkerControl.workArea(p, o);
                p.displayClientMessage(Component.literal(result.message), true);
                return result;
            }
            case OrderPacket.BUILD -> {
                if (!ModList.get().isLoaded("wf_settle")) return ActionResult.fail("Для строительства нужен мод wf_settle");
                ActionResult result = BuildControl.place(p, o.target(), (int) Math.floor(o.x()), (int) Math.floor(o.z()),
                        o.ids(), o.kind(), o.arg(), o.queue());
                p.displayClientMessage(Component.literal(result.message), true);
                return result;
            }
            default -> { return ActionResult.fail("Неизвестный тип военного приказа: " + o.action()); }
        }
    }

    private static final Map<String, Boolean> WAR_CACHE = new ConcurrentHashMap<>();
    private static int warCacheTick = -1000;

    private static Object enemiesOf(String realm) {
        for (dev.worldforge.mod.MapData m : dev.worldforge.mod.WorldForgeMod.loadedMaps().values()) {
            if (m.titles == null) continue;
            dev.worldforge.mod.TitleData.Realm r = m.titles.realms.get(realm);
            if (r != null) return r.props.get("enemies");
        }
        return null;
    }

    /** Воюют ли государства солдат (кэш на 5 секунд: вызывается на каждый поиск цели). */
    static boolean atWar(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty() || a.equals(b)) return false;
        if (ticks - warCacheTick > 100) { WAR_CACHE.clear(); warCacheTick = ticks; }
        return WAR_CACHE.computeIfAbsent(a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a, k -> Wars.atWar(a, enemiesOf(a), b, enemiesOf(b)));
    }

    /** Защитники крепости и чужие солдаты, для которых она вражеская, враждуют сами, без приказов. */
    static boolean fortHostile(TroopEntity a, TroopEntity b) {
        if (a.fortId > 0 && b.fortId != a.fortId) { Forts.Fort f = FORTS.get(a.fortId); if (f != null && f.hostileTo(b.ownerId(), b.realm)) return true; }
        if (b.fortId > 0 && a.fortId != b.fortId) { Forts.Fort f = FORTS.get(b.fortId); if (f != null && f.hostileTo(a.ownerId(), a.realm)) return true; }
        return false;
    }

    /** Операторы и владелец одиночного мира: стройкой и рабочими управляют они (как командами /wfsettle). */
    static boolean may(ServerPlayer p) { return p.hasPermissions(2) || p.server.isSingleplayerOwner(p.getGameProfile()); }

    private static List<String> troopIds(OrderPacket o) {
        List<String> r = new ArrayList<>();
        for (String id : o.ids()) if (LIVE.containsKey(id)) r.add(id);
        return r;
    }

    private static String safeMapFile(String mapId) { return mapId.replaceAll("[^A-Za-z0-9_.-]", "_"); }

    /** URL-safe reversible filename component; encounter IDs contain ':' and must round-trip exactly. */
    private static String safeSessionFile(String encounterId) {
        return java.util.Base64.getUrlEncoder().withoutPadding()
                .encodeToString(encounterId.getBytes(StandardCharsets.UTF_8));
    }

    private static String sessionIdFromFile(String encoded) {
        return new String(java.util.Base64.getUrlDecoder().decode(encoded), StandardCharsets.UTF_8);
    }

    private static void installCampaignBattleBridges() {
        if (server == null || !ModList.get().isLoaded("wf_army")) return;
        for (MapData map : WorldForgeMod.loadedMaps().values()) {
            if (map == null || map.titles == null) continue;
            CampaignBattleCoordinator coordinator = CAMPAIGN_BATTLES.computeIfAbsent(map.name, ignored -> new CampaignBattleCoordinator());
            if (CAMPAIGN_BRIDGES.containsKey(map.name)) continue;
            Path snapshot = dir(server).resolve("wf_campaign_battles_" + safeMapFile(map.name) + ".json");
            if (Files.exists(snapshot)) {
                try { coordinator.fromJson(Files.readString(snapshot)); }
                catch (Exception failure) {
                    actionPersistenceBlocked = true; militaryLoadFailed = true;
                    LOGGER.error("wf_troops: campaign encounter ledger is corrupt for map {}; blocking military mutations", map.name, failure);
                    continue;
                }
            }
            Map<String, CampaignBattleSession> restoredSessions = CAMPAIGN_SESSIONS.computeIfAbsent(
                    map.name, ignored -> new ConcurrentHashMap<>());
            try (var files = Files.list(dir(server))) {
                String prefix = "wf_campaign_session_" + safeMapFile(map.name) + "_";
                for (Path sessionFile : files.filter(path -> path.getFileName().toString().startsWith(prefix)
                        && path.getFileName().toString().endsWith(".json")).toList()) {
                    String fileName = sessionFile.getFileName().toString();
                    String encounterId = sessionIdFromFile(fileName.substring(prefix.length(), fileName.length() - ".json".length()));
                    ArmyEngine.TacticalEncounter encounter = coordinator.encounter(encounterId);
                    if (encounter == null)
                        throw new IllegalStateException("saved physical session has no matching strategic encounter: " + encounterId);
                    CampaignBattleSession session = CampaignBattleSession.fromJson(encounter, Files.readString(sessionFile));
                    if (restoredSessions.putIfAbsent(encounterId, session) != null)
                        throw new IllegalStateException("duplicate physical campaign session: " + encounterId);
                }
            } catch (Exception failure) {
                actionPersistenceBlocked = true; militaryLoadFailed = true;
                LOGGER.error("wf_troops: physical campaign session snapshot is corrupt for map {}; blocking military mutations",
                        map.name, failure);
                continue;
            }
            ArmyEngine engine = ArmyMod.armies(map);
            ArmyEngine.ArmyMovementBridge marchBridge = (armyId, realm, location) ->
                    orderPhysicalArmyMarch(map, armyId, realm, location);
            engine.installArmyMovementBridge(marchBridge);
            CAMPAIGN_MARCH_BRIDGES.put(map.name, marchBridge);
            ArmyEngine.TacticalBattleBridge bridge = encounter -> {
                CampaignBattleDecision prior = coordinator.decision(encounter.id());
                CampaignBattleDecision decision = coordinator.offer(encounter);
                if (prior == null && !saveDurably())
                    throw new IllegalStateException("campaign encounter offer could not be durably saved");

                // AI-only wars continue without waiting for a player who cannot make
                // this encounter decision. Player-controlled realms still receive the
                // normal ATTACK / AUTO_RESOLVE / RETREAT choice in the campaign UI.
                boolean sideAHasPlayer = encounter.sideARealms().values().stream().anyMatch(engine.humans::contains);
                boolean sideBHasPlayer = encounter.sideBRealms().values().stream().anyMatch(engine.humans::contains);
                if (!sideAHasPlayer && !sideBHasPlayer && !decision.completed()) {
                    if (decision.choice() == null) {
                        coordinator.choose(encounter.id(), CampaignBattleDecision.Choice.AUTO_RESOLVE);
                        if (!saveDurably())
                            throw new IllegalStateException("AI battle decision could not be durably saved");
                    } else if (decision.choice() != CampaignBattleDecision.Choice.AUTO_RESOLVE) {
                        throw new IllegalStateException("AI-only encounter has a conflicting persisted player decision");
                    }
                    if (engine.campaignBattle(encounter.id()) == null)
                        engine.resolveTacticalBattleAutomatically(encounter);
                    if (!ArmyMod.persistActionMutation())
                        throw new IllegalStateException("AI battle result could not be durably saved");
                    coordinator.complete(encounter.id());
                    if (!saveDurably())
                        throw new IllegalStateException("AI battle completion receipt could not be durably saved");
                    coordinator.purgeCompleted();
                    if (!saveDurably())
                        throw new IllegalStateException("AI battle cleanup receipt could not be durably saved");
                }
                return true;
            };
            engine.installTacticalBattleBridge(bridge);
            CAMPAIGN_BRIDGES.put(map.name, bridge);
        }
    }


    /**
     * Keeps the physical members of a strategic army marching toward its authoritative
     * barony. The strategic army remains the source of truth; no duplicate troops are spawned.
     * Unloaded entities resume this order when they become live again.
     */
    private static void orderPhysicalArmyMarch(MapData map, int armyId, String realm, int location) {
        if (map == null || map.titles == null || realm == null || realm.isBlank()) return;
        TitleData.Title title = map.titles.get(location);
        if (title == null) return;
        double targetX = CampaignBattleField.pixelToBlock(title.capX, map.w, map.bpp);
        double targetZ = CampaignBattleField.pixelToBlock(title.capZ, map.h, map.bpp);
        for (TroopEntity troop : LIVE.values()) {
            if (troop == null || !troop.isAlive() || troop.armyId != armyId
                    || !realm.equals(troop.realm) || !(troop.level() instanceof ServerLevel level)
                    || EditorManager.dataFor(level) != map || troop.engage == TroopEntity.Engage.FULL
                    || campaignParticipantEngaged(troop.getUUID().toString())) continue;
            // Derive a stable, high-cardinality slot from the canonical entity UUID.
            // A 16-slot modulo made every large army collapse into the same handful of
            // coordinates; the hash-derived golden-angle scatter keeps loaded soldiers
            // spatially separated without requiring the entire strategic roster to spawn.
            long identity = troop.getUUID().getMostSignificantBits()
                    ^ Long.rotateLeft(troop.getUUID().getLeastSignificantBits(), 23);
            double unitAngle = (identity >>> 11) * 0x1.0p-53;
            double unitRadius = ((identity >>> 37) & 0xFFFFL) / 65535.0;
            double angle = unitAngle * Math.PI * 2.0;
            double radius = 3.5 + Math.sqrt(unitRadius) * 14.0;
            double x = targetX + Math.cos(angle) * radius;
            double z = targetZ + Math.sin(angle) * radius;
            if (troop.distanceToSqr(x, troop.getY(), z) <= 9.0) {
                troop.hasDest = false;
                troop.getNavigation().stop();
                continue;
            }
            troop.engage = TroopEntity.Engage.NEAR;
            troop.hasDest = true;
            troop.destX = x;
            troop.destZ = z;
            troop.hasEngageAnchor = false;
            troop.destYaw = Double.NaN;
        }
    }

    private static boolean campaignParticipantEngaged(String entityId) {
        for (Map<String, CampaignBattleSession> sessions : CAMPAIGN_SESSIONS.values())
            for (CampaignBattleSession session : sessions.values())
                if (session.observations().containsKey(entityId)
                        || session.armies().stream().flatMap(a -> a.projection().participants().stream())
                        .anyMatch(p -> p.entityId().equals(entityId))
                        || session.fortParticipants().stream().anyMatch(p -> p.entityId().equals(entityId)))
                    return true;
        return false;
    }

    private record CampaignRuntime(CampaignBattleDeployment.Ready ready,
                                   CampaignBattleField.Plan field,
                                   Map<String, TroopEntity> troops) {}

    /** Builds a fail-closed snapshot from committed muster receipts, terminal receipts and loaded entities. */
    private static CampaignRuntime prepareCampaignRuntime(MapData map, ArmyEngine.TacticalEncounter encounter, Formations.Type deploymentFormation) {
        if (server == null || WorldForgeMod.worldId() == null || !ModList.get().isLoaded("wf_army"))
            throw new IllegalStateException("Мир или стратегический мод ещё не готов");
        List<CampaignBattleSession.ArmyState> armyStates = new ArrayList<>();
        List<CampaignVirtualBattle.Participant> unloadedVirtualParticipants = new ArrayList<>();
        Map<Integer, List<CampaignBattleDeployment.PhysicalPosition>> physicalPositionsByArmy = new LinkedHashMap<>();
        Map<String, TroopEntity> troops = new LinkedHashMap<>();
        String dimension = null;
        int countA = 0, countB = 0;
        for (boolean sideA : List.of(true, false)) {
            List<Integer> armyIds = sideA ? encounter.sideAArmyIds() : encounter.sideBArmyIds();
            Map<Integer, Map<String, Integer>> reserves = sideA ? encounter.sideARosters() : encounter.sideBRosters();
            Map<Integer, String> realms = sideA ? encounter.sideARealms() : encounter.sideBRealms();
            for (int armyId : armyIds) {
                String realm = realms.get(armyId);
                if (realm == null || !map.titles.realms.containsKey(realm))
                    throw new IllegalStateException("Государство армии отсутствует на текущей политической карте: " + armyId);
                Map<String, CampaignBattleRosterSnapshot.PhysicalBody> bodyStates = new HashMap<>();
                for (MilitaryMusterLedger.Operation operation : MUSTERS.operations()) {
                    if (!operation.worldId().equals(WorldForgeMod.worldId().toString())
                            || !operation.mapId().equals(map.name) || operation.armyId() != armyId) continue;
                    for (MilitaryMusterLedger.Spawn spawn : operation.spawns()) {
                        String id = spawn.entityId();
                        // The durable muster dimension is authoritative even when every
                        // corresponding Minecraft entity is currently unloaded.
                        if (dimension == null) dimension = spawn.dimension();
                        else if (!dimension.equals(spawn.dimension()))
                            throw new IllegalStateException("Участники кампании находятся в разных измерениях");
                        if (DEATHS.hasCompletedEntity(id)) {
                            bodyStates.put(id, new CampaignBattleRosterSnapshot.PhysicalBody(
                                    CampaignBattleRosterSnapshot.BodyState.DEAD, "", 0, 0, "", realm, armyId));
                            continue;
                        }
                        if (TRANSITIONS.hasCompletedEntity(id) || ArmyLink.hasReturnReceipt(id)) {
                            bodyStates.put(id, new CampaignBattleRosterSnapshot.PhysicalBody(
                                    CampaignBattleRosterSnapshot.BodyState.RETURNED, "", 0, 0, "", realm, armyId));
                            continue;
                        }
                        TroopEntity troop = LIVE.get(id);
                        if (troop == null) {
                            ServerLevel musterLevel = FortService.level(server, spawn.dimension());
                            if (musterLevel == null)
                                throw new IllegalStateException("Измерение мобилизованного бойца недоступно: " + spawn.dimension());
                            BlockPos musterBlock = BlockPos.containing(spawn.x(), spawn.y(), spawn.z());
                            if (isChunkLoaded(musterLevel, musterBlock))
                                throw new IllegalStateException("Мобилизованный UUID отсутствует в загруженном чанке; требуется сверка: " + id);
                            bodyStates.put(id, new CampaignBattleRosterSnapshot.PhysicalBody(
                                    CampaignBattleRosterSnapshot.BodyState.UNRESOLVED, "", 0, 0, "", realm, armyId));
                            continue;
                        }
                        if (!troop.isAlive())
                            throw new IllegalStateException("Мобилизованный боец уже мёртв, но квитанция смерти ещё не завершена: " + id);
                        if (!(troop.level() instanceof ServerLevel level)
                                || EditorManager.dataFor(level) != map
                                || troop.armyId != armyId || !realm.equals(troop.realm))
                            throw new IllegalStateException("Физический боец не совпадает с армией/картой: " + id);
                        String currentDimension = level.dimension().location().toString();
                        if (dimension == null) dimension = currentDimension;
                        else if (!dimension.equals(currentDimension))
                            throw new IllegalStateException("Участники кампании находятся в разных измерениях");
                        bodyStates.put(id, new CampaignBattleRosterSnapshot.PhysicalBody(
                                CampaignBattleRosterSnapshot.BodyState.DEPLOYED, currentDimension,
                                troop.getX(), troop.getZ(), troop.unitId(), troop.realm, troop.armyId));
                        troops.put(id, troop);
                    }
                }
                CampaignBattleRosterSnapshot.Snapshot snapshot = CampaignBattleRosterSnapshot.build(
                        WorldForgeMod.worldId().toString(), map.name, armyId, realm,
                        reserves.get(armyId), DEFS.armyTypes(), MUSTERS.operations(), bodyStates, DEATHS.completed());
                CampaignBattleSession.ArmyState state = new CampaignBattleSession.ArmyState(
                        armyId, realm, sideA, snapshot.projection());
                armyStates.add(state);
                for (CampaignVirtualBattle.Participant participant : snapshot.virtualParticipants()) {
                    unloadedVirtualParticipants.add(new CampaignVirtualBattle.Participant(
                            participant.entityId(), participant.characterId(), participant.armyId(),
                            participant.realm(), sideA, participant.strategicUnitId(), participant.troopUnitId(),
                            participant.strategicCount(), participant.reserveBacked(),
                            participant.attack(), participant.defense(),
                            participant.morale(), participant.supply()));
                }
                List<CampaignBattleDeployment.PhysicalPosition> positions = snapshot.participants().stream()
                        .map(position -> new CampaignBattleDeployment.PhysicalPosition(
                                position.entityId(), position.dimension(), position.x(), position.z())).toList();
                physicalPositionsByArmy.put(armyId, positions);
                if (sideA) countA += positions.size(); else countB += positions.size();
            }
        }
        // Virtual-only campaign battles still need a stable world/dimension anchor for
        // persistence and optional fort participation. They do not force-load chunks or entities.
        if (dimension == null)
            dimension = server.overworld().dimension().location().toString();
        CampaignBattleField.Plan field = CampaignBattleField.plan(map, encounter,
                Math.max(1, countA), Math.max(1, countB), deploymentFormation, 1.8);
        FortService.CampaignGarrisonSnapshot garrisons = FortService.campaignParticipants(
                server, field, dimension, level -> EditorManager.dataFor(level) == map,
                encounter.sideARealms(), encounter.sideBRealms(), encounter.location());
        for (Map.Entry<String, TroopEntity> entry : garrisons.troops().entrySet()) {
            if (troops.putIfAbsent(entry.getKey(), entry.getValue()) != null)
                throw new IllegalStateException("Гарнизонный UUID уже принадлежит полевой армии: " + entry.getKey());
        }
        int totalA = countA + garrisons.sideACount();
        int totalB = countB + garrisons.sideBCount();
        boolean strategicA = encounter.sideARosters().values().stream()
                .anyMatch(roster -> roster.values().stream().mapToInt(Integer::intValue).sum() > 0);
        boolean strategicB = encounter.sideBRosters().values().stream()
                .anyMatch(roster -> roster.values().stream().mapToInt(Integer::intValue).sum() > 0);
        if (totalA == 0 && !strategicA || totalB == 0 && !strategicB)
            throw new IllegalStateException("Для обеих сторон нужны физические или стратегические участники");
        field = CampaignBattleField.plan(map, encounter, Math.max(1, totalA), Math.max(1, totalB),
                deploymentFormation, 1.8);
        // Existing physical units must already be at the campaign location. The deployment
        // step may form them up locally, but must never teleport an army across the world.
        for (Map.Entry<String, TroopEntity> entry : troops.entrySet()) {
            TroopEntity troop = entry.getValue();
            try {
                CampaignBattleDeployment.requireAtBattlefield(field, troop.getX(), troop.getZ());
            } catch (IllegalStateException tooFar) {
                throw new IllegalStateException("Физический отряд находится слишком далеко от места столкновения: "
                        + entry.getKey() + ". Переместите армию к точке встречи.", tooFar);
            }
        }
        ServerLevel battleLevel = server.getLevel(ResourceLocation.tryParse(dimension) == null
                ? net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                ResourceLocation.withDefaultNamespace("overworld"))
                : net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                ResourceLocation.tryParse(dimension)));
        if (battleLevel == null) throw new IllegalStateException("Измерение поля боя недоступно");
        List<CampaignBattleDeployment.ArmyDeployment> deployments = new ArrayList<>();
        for (CampaignBattleSession.ArmyState state : armyStates)
            deployments.add(new CampaignBattleDeployment.ArmyDeployment(
                    state, dimension, physicalPositionsByArmy.getOrDefault(state.armyId(), List.of())));
        List<CampaignBattleDeployment.ArmyDeployment> positioned = new ArrayList<>();
        Map<String, CampaignBattleField.Position> allPlannedPositions = new TreeMap<>();
        int sideAOffset = 0, sideBOffset = 0;
        for (CampaignBattleDeployment.ArmyDeployment deployment : deployments) {
            boolean sideA = deployment.army().sideA();
            List<CampaignBattleField.Position> slots = sideA ? field.sideA() : field.sideB();
            int offset = sideA ? sideAOffset : sideBOffset;
            List<CampaignArmyProjection.Participant> participants = deployment.army().projection().participants();
            List<CampaignBattleDeployment.PhysicalPosition> positions = new ArrayList<>();
            if (offset + participants.size() > slots.size())
                throw new IllegalStateException("Недостаточно позиций для всех физических участников армии");
            for (int i = 0; i < participants.size(); i++) {
                CampaignBattleField.Position slot = slots.get(offset + i);
                String id = participants.get(i).entityId();
                allPlannedPositions.put(id, slot);
                positions.add(new CampaignBattleDeployment.PhysicalPosition(id, dimension, slot.x(), slot.z()));
            }
            positioned.add(new CampaignBattleDeployment.ArmyDeployment(deployment.army(), dimension, positions));
            if (sideA) sideAOffset += participants.size(); else sideBOffset += participants.size();
        }
        for (CampaignBattleDeployment.FortDeployment deployment : garrisons.deployments()) {
            CampaignBattleSession.FortParticipant participant = deployment.participant();
            allPlannedPositions.put(participant.entityId(),
                    new CampaignBattleField.Position(participant.x(), participant.z()));
        }
        // Only the first bounded wave must be inside currently loaded chunks. Later
        // canonical slots stay in the immutable deployment plan and wait for their
        // chunks instead of forcing a full 10k-person battlefield to load at once.
        List<String> initialWave = allPlannedPositions.keySet().stream().sorted().limit(48).toList();
        for (String id : initialWave) {
            CampaignBattleField.Position slot = allPlannedPositions.get(id);
            BlockPos target = BlockPos.containing(slot.x(), 64, slot.z());
            if (!isChunkLoaded(battleLevel, target))
                throw new IllegalStateException("Первая волна развёртывания находится в незагруженном чанке; подойдите ближе к месту столкновения");
        }
        CampaignBattleDeployment.Ready ready = CampaignBattleDeployment.prepare(encounter, field, positioned,
                garrisons.deployments(), position -> true);
        // Strategic reserve manpower receives stable UUID/Character identities and is
        // resolved by the deterministic campaign simulator while physical entities fight.
        List<CampaignVirtualBattle.Participant> reserveVirtual = CampaignVirtualBattle.fromReserves(
                encounter, ready.session().armies(), DEFS.armyTypes());
        Map<String, CampaignVirtualBattle.Participant> canonicalVirtual = new TreeMap<>();
        for (CampaignVirtualBattle.Participant participant : unloadedVirtualParticipants)
            canonicalVirtual.put(participant.entityId(), participant);
        for (CampaignVirtualBattle.Participant participant : reserveVirtual)
            canonicalVirtual.putIfAbsent(participant.entityId(), participant);
        List<CampaignVirtualBattle.Participant> virtual = List.copyOf(canonicalVirtual.values());
        if (!virtual.isEmpty()) ready.session().registerVirtualParticipants(virtual);
        if (!garrisons.virtualParticipants().isEmpty())
            ready.session().registerVirtualFortParticipants(garrisons.virtualParticipants());
        return new CampaignRuntime(ready, field, Map.copyOf(troops));
    }

    private static void deployCampaignRuntime(CampaignRuntime runtime) {
        // The first bounded wave is applied immediately; subsequent waves resume from
        // the durable cursor in the server tick loop.
        resumeCampaignDeployment(runtime.ready().session(), runtime.troops());
    }

    /** Replay the exact saved placement after a crash before deployment was acknowledged. */
    /** Apply one bounded deployment wave; unloaded UUIDs remain virtual and keep their slots. */
    private static void resumeCampaignDeployment(CampaignBattleSession session, Map<String, TroopEntity> current) {
        if (session.deploymentApplied()) return;
        Map<String, CampaignBattleField.Position> positions = session.deploymentPositions();
        List<String> ordered = new ArrayList<>();
        for (CampaignBattleSession.ArmyState army : session.armies())
            for (CampaignArmyProjection.Participant participant : army.projection().participants())
                ordered.add(participant.entityId());
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants())
            ordered.add(participant.entityId());
        Collections.sort(ordered);
        if (ordered.size() != session.deploymentParticipantCount() || positions.size() != ordered.size())
            throw new IllegalStateException("Сохранённый план развёртывания неполон; требуется ручная сверка");
        if (ordered.isEmpty()) {
            session.markDeploymentApplied();
            if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить пустое развёртывание");
            return;
        }

        int cursor = session.deploymentWaveCursor();
        List<String> wave = CampaignDeploymentWave.next(ordered, cursor, 48);
        if (wave.isEmpty()) {
            session.markDeploymentApplied();
            if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить завершение развёртывания");
            return;
        }
        Set<String> virtualized = session.virtualParticipants().stream()
                .map(CampaignVirtualBattle.Participant::entityId)
                .collect(java.util.stream.Collectors.toSet());
        String dimension = session.deploymentDimension();
        ServerLevel level = server == null ? null : server.getLevel(ResourceLocation.tryParse(dimension) == null
                ? net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                ResourceLocation.withDefaultNamespace("overworld"))
                : net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                ResourceLocation.tryParse(dimension)));
        if (level == null) throw new IllegalStateException("Измерение сохранённого развёртывания недоступно");

        double ax = 0, az = 0, bx = 0, bz = 0;
        int ac = 0, bc = 0;
        for (CampaignBattleSession.ArmyState army : session.armies())
            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                CampaignBattleField.Position p = positions.get(participant.entityId());
                if (army.sideA()) { ax += p.x(); az += p.z(); ac++; } else { bx += p.x(); bz += p.z(); bc++; }
            }
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
            CampaignBattleField.Position p = positions.get(participant.entityId());
            if (participant.sideA()) { ax += p.x(); az += p.z(); ac++; } else { bx += p.x(); bz += p.z(); bc++; }
        }
        if (ac == 0 || bc == 0) throw new IllegalStateException("В плане развёртывания отсутствует одна из сторон");
        ax /= ac; az /= ac; bx /= bc; bz /= bc;

        int processedInWave = 0;
        boolean blockedOnUnavailableBody = false;
        Map<String, CampaignArmyProjection.Participant> physicalById = new HashMap<>();
        Map<String, Boolean> sideById = new HashMap<>();
        for (CampaignBattleSession.ArmyState army : session.armies())
            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                physicalById.put(participant.entityId(), participant);
                sideById.put(participant.entityId(), army.sideA());
            }
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants())
            sideById.put(participant.entityId(), participant.sideA());

        for (String id : wave) {
            if (virtualized.contains(id) || session.observations().containsKey(id)) {
                processedInWave++;
                continue;
            }
            TroopEntity troop = current.get(id);
            CampaignBattleField.Position position = positions.get(id);
            boolean targetChunkLoaded = isChunkLoaded(level, BlockPos.containing(position.x(), 64, position.z()));
            if (!targetChunkLoaded && troop != null) {
                // Never move a loaded entity into an unloaded target chunk. Keep the
                // cursor on this UUID until the battlefield area is naturally loaded.
                blockedOnUnavailableBody = true;
                break;
            }
            if (troop == null) {
                if (!targetChunkLoaded) {
                    CampaignArmyProjection.Participant participant = physicalById.get(id);
                    if (participant == null || participant.characterId().isBlank()) {
                        // A fort body or legacy participant without canonical Character
                        // identity cannot be silently advanced past; retry this slot later.
                        blockedOnUnavailableBody = true;
                        break;
                    }
                    if (!session.virtualizeUnloadedPhysicalParticipant(id, participant.characterId(),
                            participant.troopUnitId(), 75, 75)) {
                        blockedOnUnavailableBody = true;
                        break;
                    }
                    processedInWave++;
                    continue;
                }
                throw new IllegalStateException("Физический UUID отсутствует в загруженном чанке: " + id);
            }
            Boolean sideA = sideById.get(id);
            if (sideA == null) throw new IllegalStateException("Участник отсутствует в составе кампании: " + id);
            restoreCampaignParticipant(troop, position, sideA, ax, az, bx, bz, level);
            processedInWave++;
        }
        if (processedInWave == 0 && blockedOnUnavailableBody) return;
        session.advanceDeploymentWaveCursor(cursor, CampaignDeploymentWave.nextCursor(cursor, processedInWave));
        if (session.deploymentWaveCursor() == ordered.size()) session.markDeploymentApplied();
        if (!saveDurably()) {
            actionPersistenceBlocked = true;
            throw new IllegalStateException("Не удалось сохранить волну развёртывания кампании");
        }
        if (blockedOnUnavailableBody) return;
    }

    private static void restoreCampaignParticipant(TroopEntity troop, CampaignBattleField.Position position,
                                                   boolean sideA, double ax, double az, double bx, double bz,
                                                   ServerLevel level) {
        if (troop == null || !troop.isAlive() || troop.level() != level)
            throw new IllegalStateException("Физический участник изменился во время восстановления развёртывания");
        troop.moveTo(position.x(), level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                net.minecraft.util.Mth.floor(position.x()), net.minecraft.util.Mth.floor(position.z())),
                position.z(), sideA ? 90.0f : 270.0f, 0);
        troop.engage = TroopEntity.Engage.FULL;
        troop.hasDest = true;
        troop.destX = sideA ? bx : ax;
        troop.destZ = sideA ? bz : az;
        troop.hasEngageAnchor = true;
        troop.engageAnchorX = troop.destX;
        troop.engageAnchorZ = troop.destZ;
        troop.setInvulnerable(false);
    }

    /** Terminal military records must never be restored as living garrison members. */
    static boolean isTerminalGarrisonMember(String entityId, String characterId) {
        if (entityId != null && (!entityId.isBlank()
                && (DEATHS.hasCompletedEntity(entityId) || TRANSITIONS.hasCompletedEntity(entityId))))
            return true;
        if (characterId == null || characterId.isBlank()) return false;
        return DEATHS.get(characterId) != null || TRANSITIONS.get(characterId) != null;
    }

    /** A fort's garrison/ownership is frozen while its defenders are deployed in a campaign battle. */
    static boolean campaignFortEngaged(int fortId) {
        if (fortId <= 0) return false;
        for (Map<String, CampaignBattleSession> sessions : CAMPAIGN_SESSIONS.values())
            for (CampaignBattleSession session : sessions.values())
                for (CampaignBattleSession.FortParticipant participant : session.fortParticipants())
                    if (participant.fortId() == fortId) return true;
        return false;
    }

    /** A strategic blockade owns the fort until an explicit assault/auto/retreat decision is resolved. */
    static boolean campaignFortSiegePending(MapData map, Forts.Fort fort) {
        if (map == null || fort == null || fort.locationId <= 0 || !ModList.get().isLoaded("wf_army"))
            return false;
        ArmyEngine engine = ArmyMod.armies(map);
        return engine != null && engine.sieges.containsKey(fort.locationId);
    }

    /** Emits bounded battle telemetry alongside the whole-server TPS/CPU sampler. */
    private static void logCampaignBattleMetrics() {
        long now = System.nanoTime();
        if (now < nextCampaignMetricsNanos) return;
        nextCampaignMetricsNanos = now + 10_000_000_000L;
        int sessions = 0, canonical = 0, virtual = 0, observed = 0, forts = 0, loaded = 0;
        for (Map<String, CampaignBattleSession> byEncounter : CAMPAIGN_SESSIONS.values()) {
            for (CampaignBattleSession session : byEncounter.values()) {
                sessions++;
                canonical += session.armies().stream()
                        .mapToInt(army -> army.projection().participants().size()).sum();
                forts += session.fortParticipants().size();
                virtual += session.virtualParticipants().size();
                observed += session.observations().size();
                for (CampaignBattleSession.ArmyState army : session.armies())
                    for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                        TroopEntity body = LIVE.get(participant.entityId());
                        if (body != null && body.isAlive()) loaded++;
                    }
                for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                    TroopEntity body = LIVE.get(participant.entityId());
                    if (body != null && body.isAlive()) loaded++;
                }
            }
        }
        Runtime runtime = Runtime.getRuntime();
        int allCanonical = canonical + virtual + forts;
        LOGGER.info("MAQAN_CAMPAIGN_BATTLE_PERF sessions={} canonical_physical={} canonical_virtual={} fort_participants={} canonical_total={} observed={} unresolved={} loaded_physical={} heap_used_bytes={} heap_max_bytes={}",
                sessions, canonical, virtual, forts, allCanonical, observed,
                Math.max(0, allCanonical - observed), loaded,
                runtime.totalMemory() - runtime.freeMemory(), runtime.maxMemory());
    }

    private static boolean campaignParticipantChunkUnloaded(CampaignBattleSession session,
                                                               CampaignBattleField.Position position) {
        if (server == null || session == null || position == null) return false;
        ResourceLocation dimension = ResourceLocation.tryParse(session.deploymentDimension());
        if (dimension == null) return false;
        ServerLevel level = server.getLevel(net.minecraft.resources.ResourceKey.create(
                net.minecraft.core.registries.Registries.DIMENSION, dimension));
        if (level == null) return false;
        BlockPos block = BlockPos.containing(position.x(), 64, position.z());
        return level.getChunk(block.getX() >> 4, block.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null;
    }

    /** Advances physical encounters; missing/unloaded UUIDs remain unresolved and never become casualties. */
    private static void processCampaignBattles() {
        if (server == null || actionPersistenceBlocked || !ModList.get().isLoaded("wf_army")) return;
        logCampaignBattleMetrics();
        for (Map.Entry<String, Map<String, CampaignBattleSession>> mapEntry : CAMPAIGN_SESSIONS.entrySet()) {
            MapData map = WorldForgeMod.loadedMaps().get(mapEntry.getKey());
            if (map == null || map.titles == null) continue;
            ArmyEngine engine = ArmyMod.armies(map);
            CampaignBattleCoordinator coordinator = CAMPAIGN_BATTLES.get(map.name);
            for (CampaignBattleSession session : new ArrayList<>(mapEntry.getValue().values())) {
                try {
                    ArmyEngine.TacticalEncounter encounter = session.encounter();
                    CampaignBattleDecision decision = coordinator == null ? null : coordinator.decision(encounter.id());
                    if (decision == null || decision.choice() != CampaignBattleDecision.Choice.ATTACK)
                        throw new IllegalStateException("Физическая сессия не имеет сохранённого решения attack");
                    if (engine.campaignBattle(encounter.id()) != null) {
                        finalizeCampaignBattle(map, engine, coordinator, session);
                        continue;
                    }
                    // Do not rebuild the original muster projection during combat: completed death
                    // receipts intentionally remove casualties from the live projection, while the
                    // immutable session still owns their UUIDs until every participant is terminal.
                    Map<String, TroopEntity> current = new LinkedHashMap<>();
                    Set<String> alreadyVirtualized = session.virtualParticipants().stream()
                            .map(CampaignVirtualBattle.Participant::entityId)
                            .collect(java.util.stream.Collectors.toSet());
                    for (CampaignBattleSession.ArmyState army : session.armies()) {
                        for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                            TroopEntity troop = LIVE.get(participant.entityId());
                            if (troop == null || !troop.isAlive()) continue;
                            CampaignBattleSession.Outcome virtualOutcome = session.observations().get(participant.entityId());
                            if (alreadyVirtualized.contains(participant.entityId()) && virtualOutcome != null) {
                                if (virtualOutcome == CampaignBattleSession.Outcome.DEAD
                                        || virtualOutcome == CampaignBattleSession.Outcome.CAPTURED)
                                    discardVirtualizedBody(participant.entityId());
                                continue;
                            }
                            if (!(troop.level() instanceof ServerLevel level)
                                    || EditorManager.dataFor(level) != map
                                    || troop.armyId != army.armyId()
                                    || !army.realm().equals(troop.realm)) continue;
                            current.put(participant.entityId(), troop);
                            session.materializeVirtualizedParticipant(participant.entityId());
                            session.recordParticipantPosition(participant.entityId(), troop.getX(), troop.getZ());
                        }
                    }
                    for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                        TroopEntity troop = LIVE.get(participant.entityId());
                        if (troop == null || !troop.isAlive()) continue;
                        if (!(troop.level() instanceof ServerLevel level)
                                || EditorManager.dataFor(level) != map
                                || troop.fortId != participant.fortId()
                                || !participant.realm().equals(troop.realm)
                                || !participant.dimension().equals(level.dimension().location().toString()))
                            continue;
                        current.put(participant.entityId(), troop);
                    }
                    // Virtualize missing canonical bodies before replaying deployment.
                    // Otherwise a single unloaded chunk would block restoration of every other
                    // participant even though the session already owns their stable UUIDs.
                    // Virtualize only when the saved deployment chunk is actually unloaded.
                    // A missing entity in a loaded chunk may still be in a death/spawn transition.
                    for (CampaignBattleSession.ArmyState army : session.armies()) {
                        for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                            String id = participant.entityId();
                            if (current.containsKey(id) || session.observations().containsKey(id)
                                    || DEATHS.hasCompletedEntity(id) || TRANSITIONS.hasCompletedEntity(id)
                                    || participant.characterId().isBlank()) continue;
                            CampaignBattleField.Position position = session.lastKnownPosition(id);
                            if (position == null || !campaignParticipantChunkUnloaded(session, position)) continue;
                            session.virtualizeUnloadedPhysicalParticipant(id, participant.characterId(),
                                    participant.troopUnitId(), 75, 75);
                        }
                    }
                    resumeCampaignDeployment(session, current);
                    Set<String> virtualIds = session.virtualParticipants().stream()
                            .map(CampaignVirtualBattle.Participant::entityId)
                            .collect(java.util.stream.Collectors.toSet());

                    // Virtual reinforcements and unloaded physical UUIDs support the
                    // materialized line throughout the live battle, rather than being
                    // counted only after every loaded fighter has finished.
                    long virtualPowerA = 0, virtualPowerB = 0;
                    Map<String, CampaignBattleSession.Outcome> virtualObservations = session.observations();
                    List<CampaignVirtualBattle.Participant> allVirtualCombatants = new ArrayList<>(session.virtualParticipants());
                    allVirtualCombatants.addAll(session.virtualFortCombatParticipants());
                    for (CampaignVirtualBattle.Participant participant : allVirtualCombatants) {
                        CampaignBattleSession.Outcome outcome = virtualObservations.get(participant.entityId());
                        if (outcome != null && outcome != CampaignBattleSession.Outcome.ALIVE
                                && outcome != CampaignBattleSession.Outcome.WOUNDED) continue;
                        if (participant.sideA()) virtualPowerA = Math.addExact(virtualPowerA, participant.power());
                        else virtualPowerB = Math.addExact(virtualPowerB, participant.power());
                    }
                    long physicalPowerA = 0, physicalPowerB = 0;
                    for (CampaignBattleSession.ArmyState army : session.armies())
                        for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                            if (virtualIds.contains(participant.entityId())) continue;
                            TroopEntity troop = current.get(participant.entityId());
                            if (troop == null || !troop.isAlive()) continue;
                            long power = CampaignVirtualBattle.powerForUnit(participant.troopUnitId(),
                                    Muster.SCALE, troop.moralePct(),
                                    (int) Math.round(troop.supplyCombatMultiplier() * 100));
                            if (army.sideA()) physicalPowerA = Math.addExact(physicalPowerA, power);
                            else physicalPowerB = Math.addExact(physicalPowerB, power);
                        }
                    for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                        TroopEntity troop = current.get(participant.entityId());
                        if (troop == null || !troop.isAlive()) continue;
                        long power = CampaignVirtualBattle.powerForUnit(participant.troopUnitId(),
                                Muster.SCALE, troop.moralePct(),
                                (int) Math.round(troop.supplyCombatMultiplier() * 100));
                        if (participant.sideA()) physicalPowerA = Math.addExact(physicalPowerA, power);
                        else physicalPowerB = Math.addExact(physicalPowerB, power);
                    }
                    double supportA = CampaignVirtualBattle.physicalSupportMultiplier(virtualPowerA, physicalPowerA);
                    double supportB = CampaignVirtualBattle.physicalSupportMultiplier(virtualPowerB, physicalPowerB);
                    for (CampaignBattleSession.ArmyState army : session.armies())
                        for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                            TroopEntity troop = current.get(participant.entityId());
                            if (troop != null && troop.isAlive())
                                troop.setCampaignSupportDamageMultiplier(army.sideA() ? supportA : supportB);
                        }
                    for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                        TroopEntity troop = current.get(participant.entityId());
                        if (troop != null && troop.isAlive())
                            troop.setCampaignSupportDamageMultiplier(participant.sideA() ? supportA : supportB);
                    }

                    // Deployment assigns the initial attack-move once. Do not overwrite
                    // live RTS orders here: the previous per-tick centroid command erased
                    // player-issued move, hold, retreat and formation orders every 10 ticks.
                    // Entity NBT keeps the current command across chunk unload/reload; the
                    // immutable deployment plan remains the recovery source for unplaced waves.
                    boolean sideAEliminated = true, sideBEliminated = true;
                    for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                        String id = participant.entityId();
                        if (DEATHS.hasCompletedEntity(id)) {
                            session.observe(id, CampaignBattleSession.Outcome.DEAD);
                            continue;
                        }
                        if (TRANSITIONS.hasCompletedEntity(id)) {
                            session.observeRetreat(id);
                            continue;
                        }
                        TroopEntity troop = current.get(id);
                        if (troop == null || !troop.isAlive()) continue;
                        if (participant.sideA()) sideAEliminated = false; else sideBEliminated = false;
                    }
                    for (CampaignBattleSession.ArmyState army : session.armies()) {
                        for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                            String id = participant.entityId();
                            if (virtualIds.contains(id)) continue;
                            if (DEATHS.hasCompletedEntity(id)) {
                                session.observe(id, CampaignBattleSession.Outcome.DEAD);
                                continue;
                            }
                            if (TRANSITIONS.hasCompletedEntity(id)) {
                                session.observeRetreat(id);
                                continue;
                            }
                            TroopEntity troop = current.get(id);
                            if (troop == null || !troop.isAlive()) continue; // unloaded or pending death: wait
                            if (army.sideA()) sideAEliminated = false; else sideBEliminated = false;
                        }
                    }
                    if (sideAEliminated || sideBEliminated) {
                        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                            String id = participant.entityId();
                            if (session.observations().containsKey(id)) continue;
                            TroopEntity troop = current.get(id);
                            if (troop != null && troop.isAlive())
                                observeCampaignSurvivor(session, id, troop);
                        }
                        for (CampaignBattleSession.ArmyState army : session.armies())
                            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                                String id = participant.entityId();
                                if (session.observations().containsKey(id)) continue;
                                TroopEntity troop = current.get(id);
                                if (troop != null && troop.isAlive()) observeCampaignSurvivor(session, id, troop);
                            }
                    }
                    // Resolve one durable virtual-combat slice every campaign tick cycle.
                    // Virtual survivors remain part of their side's strength in later rounds;
                    // dead, captured and retreated UUIDs no longer contribute.
                    int nextVirtualRound = session.virtualCombatRound() + 1;
                    if (nextVirtualRound <= CampaignVirtualBattle.VIRTUAL_COMBAT_ROUNDS
                            && allVirtualCombatants.stream()
                            .anyMatch(participant -> !session.observations().containsKey(participant.entityId()))) {
                        long roundPhysicalPowerA = 0, roundPhysicalPowerB = 0;
                        for (CampaignBattleSession.ArmyState army : session.armies())
                            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                                if (virtualIds.contains(participant.entityId())) continue;
                                TroopEntity body = current.get(participant.entityId());
                                if (body == null || !body.isAlive()) continue;
                                long power = CampaignVirtualBattle.powerForUnit(participant.troopUnitId(),
                                        Muster.SCALE, body.moralePct(),
                                        (int) Math.round(body.supplyCombatMultiplier() * 100));
                                if (army.sideA()) roundPhysicalPowerA = Math.addExact(roundPhysicalPowerA, power);
                                else roundPhysicalPowerB = Math.addExact(roundPhysicalPowerB, power);
                            }
                        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                            TroopEntity body = current.get(participant.entityId());
                            if (body == null || !body.isAlive()) continue;
                            long power = CampaignVirtualBattle.powerForUnit(participant.troopUnitId(),
                                    Muster.SCALE, body.moralePct(),
                                    (int) Math.round(body.supplyCombatMultiplier() * 100));
                            if (participant.sideA()) roundPhysicalPowerA = Math.addExact(roundPhysicalPowerA, power);
                            else roundPhysicalPowerB = Math.addExact(roundPhysicalPowerB, power);
                        }
                        List<CampaignVirtualBattle.Participant> activeVirtual = allVirtualCombatants.stream()
                                .filter(participant -> {
                                    CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                                    return outcome == null || outcome == CampaignBattleSession.Outcome.ALIVE
                                            || outcome == CampaignBattleSession.Outcome.WOUNDED;
                                }).toList();
                        Set<String> allVirtualIds = allVirtualCombatants.stream()
                                .map(CampaignVirtualBattle.Participant::entityId)
                                .collect(java.util.stream.Collectors.toSet());
                        Set<String> resolvedVirtual = session.observations().keySet().stream()
                                .filter(allVirtualIds::contains)
                                .collect(java.util.stream.Collectors.toSet());
                        Map<String, CampaignBattleSession.Outcome> roundOutcomes =
                                CampaignVirtualBattle.simulateRound(encounter.id(), activeVirtual,
                                        resolvedVirtual, roundPhysicalPowerA, roundPhysicalPowerB, nextVirtualRound);
                        session.applyVirtualRoundOutcomes(nextVirtualRound, roundOutcomes);
                    }
                    if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить ход физического боя");
                    if (session.readyToResolve()) finalizeCampaignBattle(map, engine, coordinator, session);
                } catch (RuntimeException failure) {
                    LOGGER.warn("wf_troops: physical campaign battle {} waits for reconciliation: {}",
                            session.encounterId(), failure.toString());
                }
            }
        }
    }

    /**
     * Transfers a fort's strategic province through the canonical political-title editor.
     * The political overlay is checkpointed before the military receipt. Replaying a battle
     * is safe because an already transferred province is accepted; third-party changes fail closed.
     */
    static void transferFortProvinceToRealm(MapData map, Forts.Fort fort, String winnerRealm) {
        if (fort == null || fort.locationId <= 0) return; // legacy forts remain compatible until rebound
        if (map == null || map.titles == null || winnerRealm == null || winnerRealm.isBlank())
            throw new IllegalStateException("Нельзя передать провинцию крепости без политической карты и государства-победителя");
        TitleData.Title province = map.titles.get(fort.locationId);
        if (province == null || province.tier != 0)
            throw new IllegalStateException("Крепость " + fort.id + " привязана не к существующей провинции: " + fort.locationId);
        if (!map.titles.realms.containsKey(winnerRealm))
            throw new IllegalStateException("Государство-победитель отсутствует на политической карте: " + winnerRealm);
        TitleData.Realm currentOwner = map.titles.realmOf(province);
        if (currentOwner != null && !currentOwner.id.equals(fort.realm)
                && !currentOwner.id.equals(winnerRealm))
            throw new IllegalStateException("Провинция крепости уже принадлежит третьему государству: " + province.id);
        if (currentOwner != null && currentOwner.id.equals(winnerRealm)) return;
        TitleEditor editor = EditorManager.editorFor(map);
        if (editor == null) throw new IllegalStateException("Редактор политической карты недоступен");
        editor.give(winnerRealm, province.id);
    }

    private static void finalizeCampaignBattle(MapData map, ArmyEngine engine,
                                                CampaignBattleCoordinator coordinator,
                                                CampaignBattleSession session) {
        // Remove the temporary virtual-support modifier before troops return to normal orders.
        for (CampaignBattleSession.ArmyState army : session.armies())
            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                TroopEntity body = LIVE.get(participant.entityId());
                if (body != null) body.setCampaignSupportDamageMultiplier(1.0);
            }
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
            TroopEntity body = LIVE.get(participant.entityId());
            if (body != null) body.setCampaignSupportDamageMultiplier(1.0);
        }
        ArmyEngine.TacticalEncounter encounter = session.encounter();
        String winnerRealm = resultWinnerRealm(session);
        // A defeated fort garrison has no field retreat route: its surviving defenders
        // are captured. Field-army survivors remain alive/retreated and are not swept
        // into captivity merely because their side lost.
        session.captureDefeatedFortDefenders(winnerRealm);
        // Commit prisoner status before calculating campaign survivors: captives leave
        // the defeated army roster, while retreats remain field survivors.
        captureCampaignPrisoners(session, winnerRealm);
        if (engine.campaignBattle(encounter.id()) == null) {
            Map<String, Integer> survivingByRealm = new TreeMap<>();
            for (CampaignBattleSession.ArmyState army : session.armies()) {
                for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                    CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                    if (outcome == CampaignBattleSession.Outcome.ALIVE
                            || outcome == CampaignBattleSession.Outcome.WOUNDED
                            || outcome == CampaignBattleSession.Outcome.RETREATED)
                        survivingByRealm.merge(army.realm(), Muster.SCALE, Integer::sum);
                }
            }
            for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                if (outcome == CampaignBattleSession.Outcome.ALIVE
                        || outcome == CampaignBattleSession.Outcome.WOUNDED
                        || outcome == CampaignBattleSession.Outcome.RETREATED)
                    survivingByRealm.merge(participant.realm(), Muster.SCALE, Integer::sum);
            }
            for (CampaignVirtualBattle.Participant participant : session.virtualParticipants()) {
                CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                if (outcome == CampaignBattleSession.Outcome.ALIVE
                        || outcome == CampaignBattleSession.Outcome.WOUNDED
                        || outcome == CampaignBattleSession.Outcome.RETREATED)
                    survivingByRealm.merge(participant.realm(), participant.strategicCount(), Integer::sum);
            }
            for (CampaignBattleSession.FortVirtualParticipant participant : session.virtualFortParticipants()) {
                CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                if (outcome == CampaignBattleSession.Outcome.ALIVE
                        || outcome == CampaignBattleSession.Outcome.WOUNDED
                        || outcome == CampaignBattleSession.Outcome.RETREATED)
                    survivingByRealm.merge(participant.realm(), Muster.SCALE, Integer::sum);
            }
            String winner = survivingByRealm.entrySet().stream()
                    .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry::getKey))
                    .map(Map.Entry::getKey)
                    .orElseThrow(() -> new IllegalStateException("В бою не осталось подтверждённых выживших; требуется ручная сверка"));
            CampaignBattleSession.Result result = session.resolve(winner);
            boolean winnerHasFortGarrison = session.fortParticipants().stream().anyMatch(participant ->
                    participant.realm().equals(result.winnerRealm())
                            && (session.observations().get(participant.entityId()) == CampaignBattleSession.Outcome.ALIVE
                            || session.observations().get(participant.entityId()) == CampaignBattleSession.Outcome.WOUNDED
                            || session.observations().get(participant.entityId()) == CampaignBattleSession.Outcome.RETREATED));
            engine.completeTacticalBattle(encounter, result.survivorsA(), result.survivorsB(),
                    result.deployedA(), result.deployedB(), result.winnerRealm(), winnerHasFortGarrison,
                    session.virtualParticipants().isEmpty());
            // ArmyEngine changes are committed with the fort, political-title and campaign
            // receipt snapshots below; never publish the strategic roster in a separate write.
        }

        // Commit physical and unloaded defenders together. A fort containing only virtual
        // defenders must still receive a durable UUID roster outcome.
        Map<Integer, String> fortRealms = new TreeMap<>();
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
            String previous = fortRealms.putIfAbsent(participant.fortId(), participant.realm());
            if (previous != null && !previous.equals(participant.realm()))
                throw new IllegalStateException("Одна крепость содержит защитников разных государств: " + participant.fortId());
        }
        for (CampaignBattleSession.FortVirtualParticipant participant : session.virtualFortParticipants()) {
            String previous = fortRealms.putIfAbsent(participant.fortId(), participant.realm());
            if (previous != null && !previous.equals(participant.realm()))
                throw new IllegalStateException("Одна крепость содержит физических и виртуальных защитников разных государств: " + participant.fortId());
        }
        for (Map.Entry<Integer, String> entry : fortRealms.entrySet()) {
            int fortId = entry.getKey();
            String originalRealm = entry.getValue();
            List<Forts.GarrisonMember> survivingRoster = new ArrayList<>();
            for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
                if (participant.fortId() != fortId) continue;
                CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                if (!winnerRealm.equals(participant.realm())
                        || (outcome != CampaignBattleSession.Outcome.ALIVE
                        && outcome != CampaignBattleSession.Outcome.WOUNDED
                        && outcome != CampaignBattleSession.Outcome.RETREATED)) continue;
                TroopEntity body = LIVE.get(participant.entityId());
                if (body == null || !body.isAlive())
                    throw new IllegalStateException("Выживший физический защитник не загружен при фиксации UUID-реестра: "
                            + participant.entityId());
                survivingRoster.add(new Forts.GarrisonMember(participant.entityId(), body.characterId,
                        body.unitId(), body.moralePct(),
                        (int) Math.round(body.supplyCombatMultiplier() * 100), body.getX(), body.getZ()));
            }
            for (CampaignBattleSession.FortVirtualParticipant participant : session.virtualFortParticipants()) {
                if (participant.fortId() != fortId) continue;
                CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                if (!winnerRealm.equals(participant.realm())
                        || (outcome != CampaignBattleSession.Outcome.ALIVE
                        && outcome != CampaignBattleSession.Outcome.WOUNDED
                        && outcome != CampaignBattleSession.Outcome.RETREATED)) continue;
                survivingRoster.add(new Forts.GarrisonMember(participant.entityId(), participant.characterId(),
                        participant.troopUnitId(), participant.morale(), participant.supply(),
                        participant.x(), participant.z()));
            }
            Forts.Fort fort = FORTS.get(fortId);
            if (fort == null) throw new IllegalStateException("Крепость гарнизона отсутствует при фиксации результата: " + fortId);
            if (!winnerRealm.equals(originalRealm))
                transferFortProvinceToRealm(map, fort, winnerRealm);
            FORTS.applyCampaignBattleOutcome(encounter.id(), fortId, originalRealm, winnerRealm, survivingRoster);
        }
        if (!saveDurably())
            throw new IllegalStateException("Не удалось сохранить потери и контроль гарнизонов");

        // The engine has now atomically folded the survivors into their original armies.
        // Keep each surviving entity UUID alive and attached; do not respawn or demobilize it.
        for (CampaignBattleSession.ArmyState army : session.armies()) {
            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                if (outcome != CampaignBattleSession.Outcome.ALIVE
                        && outcome != CampaignBattleSession.Outcome.WOUNDED
                        && outcome != CampaignBattleSession.Outcome.RETREATED) continue;
                TroopEntity body = LIVE.get(participant.entityId());
                if (body == null || !body.isAlive())
                    throw new IllegalStateException("Выживший боец не загружен; завершение ждёт его чанк: "
                            + participant.entityId());
                body.forced = null;
                body.engage = TroopEntity.Engage.NEAR;
                body.hasDest = false;
                body.hasEngageAnchor = false;
                body.destYaw = Double.NaN;
                body.getNavigation().stop();
                body.setInvulnerable(false);
                syncMilitaryMorale(body);
            }
        }
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
            CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
            if (outcome != CampaignBattleSession.Outcome.ALIVE
                    && outcome != CampaignBattleSession.Outcome.WOUNDED
                    && outcome != CampaignBattleSession.Outcome.RETREATED) continue;
            if (CAPTIVES.hasEntity(participant.entityId())) continue;
            TroopEntity body = LIVE.get(participant.entityId());
            if (body == null || !body.isAlive())
                throw new IllegalStateException("Выживший защитник не загружен; ждём чанк: " + participant.entityId());
            Forts.Fort fort = FORTS.get(participant.fortId());
            if (fort == null || !fort.dim.equals(participant.dimension()))
                throw new IllegalStateException("Крепость гарнизона отсутствует или сменила измерение: "
                        + participant.fortId());
            // A captured fort transfers surviving defenders to the winning realm while preserving
            // their UUID/Character identity. The fort receipt makes this transition replay-safe.
            String allegiance = fort.realm;
            if (!participant.realm().equals(allegiance) && !resultWinnerRealm(session).equals(allegiance))
                throw new IllegalStateException("Крепость сменила владельца вне результата этого боя: " + participant.fortId());
            String garrisonOwner = fort.owner == null || fort.owner.isBlank()
                    ? "fort:" + participant.fortId() : fort.owner;
            body.setCampaignAllegiance(garrisonOwner, allegiance, participant.fortId());
            body.forced = null;
            body.engage = TroopEntity.Engage.NEAR;
            body.hasDest = true;
            body.destX = fort.x;
            body.destZ = fort.z;
            body.hasEngageAnchor = false;
            body.destYaw = Double.NaN;
            body.setInvulnerable(false);
            syncMilitaryMorale(body);
        }
        // Transfer the permanent squad records as well as the physical entities. A captured
        // garrison must no longer remain command-owned by the defeated realm/player.
        for (int fortId : fortRealms.keySet()) {
            List<String> survivingIds = session.fortParticipants().stream()
                    .filter(p -> p.fortId() == fortId)
                    .filter(p -> {
                        CampaignBattleSession.Outcome outcome = session.observations().get(p.entityId());
                        return winnerRealm.equals(p.realm())
                                && (outcome == CampaignBattleSession.Outcome.ALIVE
                                || outcome == CampaignBattleSession.Outcome.WOUNDED
                                || outcome == CampaignBattleSession.Outcome.RETREATED);
                    }).map(CampaignBattleSession.FortParticipant::entityId).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            session.virtualFortParticipants().stream()
                    .filter(p -> p.fortId() == fortId)
                    .filter(p -> {
                        CampaignBattleSession.Outcome outcome = session.observations().get(p.entityId());
                        return winnerRealm.equals(p.realm())
                                && (outcome == CampaignBattleSession.Outcome.ALIVE
                                || outcome == CampaignBattleSession.Outcome.WOUNDED
                                || outcome == CampaignBattleSession.Outcome.RETREATED);
                    }).map(CampaignBattleSession.FortVirtualParticipant::entityId).forEach(survivingIds::add);
            Forts.Fort fort = FORTS.get(fortId);
            if (fort != null && !survivingIds.isEmpty()) {
                SQUADS.transferTroopSquads(survivingIds, "fort:" + fort.id, fort.realm);
                for (String id : survivingIds) {
                    TroopEntity body = LIVE.get(id);
                    Squads.Squad squad = SQUADS.squadOf(id);
                    if (body != null && squad != null) {
                        body.setSquadId(squad.id);
                        squad.cx = fort.x;
                        squad.cz = fort.z;
                        squad.queue.clear();
                        squad.queue.addLast(new Squads.Order(Squads.Kind.HOLD, fort.x, fort.z, ""));
                    }
                }
            }
        }
        if (!saveDurably())
            throw new IllegalStateException("Не удалось сохранить физическое состояние выживших бойцов и отрядов гарнизона");
        coordinator.complete(encounter.id());
        if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить подтверждение завершения боя");
        coordinator.purgeCompleted();
        CAMPAIGN_SESSIONS.getOrDefault(map.name, Map.of()).remove(encounter.id());
        if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить очистку боевой сессии");
    }

    private static String resultWinnerRealm(CampaignBattleSession session) {
        Map<String, Integer> survivingByRealm = new TreeMap<>();
        for (CampaignBattleSession.ArmyState army : session.armies())
            for (CampaignArmyProjection.Participant participant : army.projection().participants()) {
                CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
                if (outcome == CampaignBattleSession.Outcome.ALIVE
                        || outcome == CampaignBattleSession.Outcome.WOUNDED
                        || outcome == CampaignBattleSession.Outcome.RETREATED)
                    survivingByRealm.merge(army.realm(), Muster.SCALE, Integer::sum);
            }
        for (CampaignBattleSession.FortParticipant participant : session.fortParticipants()) {
            CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
            if (outcome == CampaignBattleSession.Outcome.ALIVE
                    || outcome == CampaignBattleSession.Outcome.WOUNDED
                    || outcome == CampaignBattleSession.Outcome.RETREATED)
                survivingByRealm.merge(participant.realm(), Muster.SCALE, Integer::sum);
        }
        for (CampaignVirtualBattle.Participant participant : session.virtualParticipants()) {
            CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
            if (outcome == CampaignBattleSession.Outcome.ALIVE
                    || outcome == CampaignBattleSession.Outcome.WOUNDED
                    || outcome == CampaignBattleSession.Outcome.RETREATED)
                survivingByRealm.merge(participant.realm(), participant.strategicCount(), Integer::sum);
        }
        for (CampaignBattleSession.FortVirtualParticipant participant : session.virtualFortParticipants()) {
            CampaignBattleSession.Outcome outcome = session.observations().get(participant.entityId());
            if (outcome == CampaignBattleSession.Outcome.ALIVE
                    || outcome == CampaignBattleSession.Outcome.WOUNDED
                    || outcome == CampaignBattleSession.Outcome.RETREATED)
                survivingByRealm.merge(participant.realm(), Muster.SCALE, Integer::sum);
        }
        return survivingByRealm.entrySet().stream()
                .max(Map.Entry.<String, Integer>comparingByValue().thenComparing(Map.Entry::getKey))
                .map(Map.Entry::getKey)
                .orElseThrow(() -> new IllegalStateException("Нет подтверждённых выживших для определения победителя"));
    }

    private static int listCampaignBattles(CommandSourceStack source) {
        MapData map = EditorManager.dataFor(source.getLevel());
        if (map == null || map.titles == null) { source.sendFailure(Component.literal("Откройте политическую карту")); return 0; }
        CampaignBattleCoordinator coordinator = CAMPAIGN_BATTLES.get(map.name);
        if (coordinator == null || coordinator.active().isEmpty()) {
            source.sendSuccess(() -> Component.literal("Нет ожидающих решений о столкновении"), false); return 1;
        }
        String realm = playerRealm(source, map); int shown = 0;
        for (CampaignBattleDecision decision : coordinator.active()) {
            if (!source.hasPermission(2) && !Objects.equals(realm, decision.initiatorRealm())
                    && !Objects.equals(realm, decision.defenderRealm())) continue;
            ArmyEngine.TacticalEncounter encounter = coordinator.encounter(decision.encounterId());
            String line = decision.encounterId() + " · " + decision.initiatorRealm() + " vs " + decision.defenderRealm()
                    + " · title #" + encounter.location() + " · /wftroops campaign choose " + decision.encounterId() + " <attack|auto|retreat>";
            source.sendSuccess(() -> Component.literal(line), false); shown++;
        }
        if (shown == 0) source.sendFailure(Component.literal("Нет столкновений, доступных вашему государству"));
        return shown;
    }

    private static String playerRealm(CommandSourceStack source, MapData map) {
        ServerPlayer player = source.getPlayer();
        if (player == null) return "";
        TitleData.Title province = map.provinceAt(player.getBlockX(), player.getBlockZ());
        TitleData.Realm realm = province == null ? null : map.titles.realmOf(province);
        return realm == null ? "" : realm.id;
    }

    private static int chooseCampaignBattle(CommandSourceStack source, String encounterId, String rawChoice) {
        return chooseCampaignBattle(source, encounterId, rawChoice, Formations.Type.BLOCK.ordinal());
    }

    private static int chooseCampaignBattle(CommandSourceStack source, String encounterId, String rawChoice, int formationOrdinal) {
        MapData map = EditorManager.dataFor(source.getLevel());
        if (map == null || map.titles == null || server == null || actionPersistenceBlocked) {
            source.sendFailure(Component.literal("Кампанийные решения недоступны или сохранение заблокировано")); return 0;
        }
        if (formationOrdinal < 0 || formationOrdinal >= Formations.Type.values().length) {
            source.sendFailure(Component.literal("Неизвестная формация развёртывания")); return 0;
        }
        Formations.Type deploymentFormation = Formations.Type.values()[formationOrdinal];
        CampaignBattleCoordinator coordinator = CAMPAIGN_BATTLES.get(map.name);
        CampaignBattleDecision decision = coordinator == null ? null : coordinator.decision(encounterId);
        ArmyEngine.TacticalEncounter encounter = coordinator == null ? null : coordinator.encounter(encounterId);
        if (decision == null || encounter == null || decision.completed()) {
            source.sendFailure(Component.literal("Столкновение уже разрешено или не существует")); return 0;
        }
        String realm = playerRealm(source, map);
        if (!source.hasPermission(2) && !Objects.equals(realm, decision.initiatorRealm())
                && !Objects.equals(realm, decision.defenderRealm())) {
            source.sendFailure(Component.literal("Решение могут принять только участники столкновения")); return 0;
        }
        CampaignBattleDecision.Choice choice = switch (rawChoice.toLowerCase(Locale.ROOT)) {
            case "attack" -> CampaignBattleDecision.Choice.ATTACK;
            case "auto", "auto_resolve" -> CampaignBattleDecision.Choice.AUTO_RESOLVE;
            case "retreat" -> CampaignBattleDecision.Choice.RETREAT;
            default -> null;
        };
        if (choice == null) { source.sendFailure(Component.literal("Выберите attack, auto или retreat")); return 0; }
        try {
            if (decision.choice() != null && decision.choice() != choice)
                throw new IllegalStateException("Для этого столкновения уже сохранён другой вариант: " + decision.choice());
            if (choice == CampaignBattleDecision.Choice.ATTACK) {
                if (decision.choice() == null) {
                    CampaignRuntime runtime = prepareCampaignRuntime(map, encounter, deploymentFormation);
                    coordinator.choose(encounterId, choice);
                    CAMPAIGN_SESSIONS.computeIfAbsent(map.name, ignored -> new ConcurrentHashMap<>())
                            .put(encounterId, runtime.ready().session());
                    if (!saveDurably()) {
                        CAMPAIGN_SESSIONS.get(map.name).remove(encounterId);
                        throw new IllegalStateException("Не удалось сохранить физическую боевую сессию");
                    }
                    deployCampaignRuntime(runtime);
                    if (!saveDurably()) {
                        actionPersistenceBlocked = true;
                        throw new IllegalStateException("Сессия сохранена, но приказ развёртывания не удалось подтвердить");
                    }
                } else if (!CAMPAIGN_SESSIONS.getOrDefault(map.name, Map.of()).containsKey(encounterId)) {
                    throw new IllegalStateException("Для выбранной атаки отсутствует восстановленная физическая сессия");
                }
                source.sendSuccess(() -> Component.literal("Тактический бой начат. Участники развёрнуты; исход будет записан после завершения сражения."), true);
                return 1;
            }
            ArmyEngine engine = ArmyMod.armies(map);
            if (choice == CampaignBattleDecision.Choice.RETREAT && decision.choice() == null) {
                String withdrawingRealm = source.hasPermission(2) && realm.isBlank()
                        ? decision.initiatorRealm() : realm;
                if (!engine.canWithdrawFromEncounter(encounter, withdrawingRealm))
                    throw new IllegalStateException("У выбранной стороны нет безопасного маршрута отступления; выбор не зафиксирован");
            }
            if (decision.choice() == null) {
                coordinator.choose(encounterId, choice);
                if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить выбор столкновения");
            }
            if (choice == CampaignBattleDecision.Choice.AUTO_RESOLVE) {
                if (engine.campaignBattle(encounterId) == null) engine.resolveTacticalBattleAutomatically(encounter);
                if (!ArmyMod.persistActionMutation()) throw new IllegalStateException("Не удалось сохранить результат авторасчёта и кампанию");
            } else {
                String withdrawingRealm = source.hasPermission(2) && realm.isBlank()
                        ? decision.initiatorRealm() : realm;
                engine.withdrawFromEncounter(encounter, withdrawingRealm);
                if (!ArmyMod.persistActionMutation()) throw new IllegalStateException("Не удалось сохранить отступление и кампанию");
            }
            coordinator.complete(encounterId);
            if (!saveDurably()) throw new IllegalStateException("Результат исполнен, но подтверждение завершения не сохранено; повтор команды безопасен");
            coordinator.purgeCompleted();
            if (!saveDurably()) throw new IllegalStateException("Не удалось очистить завершённую квитанцию; результат уже сохранён");
            source.sendSuccess(() -> Component.literal(choice == CampaignBattleDecision.Choice.AUTO_RESOLVE
                    ? "Авторасчёт завершён; результат записан в кампанию" : "Армия отступила; столкновение снято"), true);
            return 1;
        } catch (RuntimeException failure) {
            source.sendFailure(Component.literal("Решение не завершено: " + failure.getMessage()
                    + ". Повторите ту же команду после устранения причины; другой вариант выбора заблокирован."));
            LOGGER.error("wf_troops: campaign decision failed for {}: {}", encounterId, failure.toString(), failure);
            return 0;
        }
    }

    private static int spawnAndEnlistMob(CommandSourceStack source, String squadId, String entityTypeId,
            String role, String profile) throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Squads.Squad squad = SQUADS.get(squadId);
        if (squad == null) {
            source.sendFailure(Component.literal("Отряд не найден: " + squadId));
            return 0;
        }
        if (!player.getUUID().toString().equals(squad.owner) && !source.hasPermission(2)) {
            source.sendFailure(Component.literal("Нет прав создавать участников для этого отряда."));
            return 0;
        }
        ResourceLocation key = ResourceLocation.tryParse(entityTypeId);
        EntityType<?> type = key == null ? null : ForgeRegistries.ENTITY_TYPES.getValue(key);
        if (type == null || !ForgeRegistries.ENTITY_TYPES.getKey(type).equals(key)) {
            source.sendFailure(Component.literal("Неизвестный EntityType: " + entityTypeId));
            return 0;
        }
        Entity created = type.create(player.level());
        if (!(created instanceof Mob mob)) {
            if (created != null) created.discard();
            source.sendFailure(Component.literal("Этот EntityType не является управляемым Mob."));
            return 0;
        }
        BlockPos pos = player.blockPosition().offset(player.getDirection().getNormal().multiply(2));
        pos = player.level().getHeightmapPos(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, pos);
        mob.moveTo(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5, player.getYRot(), 0);
        mob.setPersistenceRequired();
        if (!player.level().addFreshEntity(mob)) {
            mob.discard();
            source.sendFailure(Component.literal("Мир отклонил создание существа."));
            return 0;
        }
        if (!ExternalMobController.enlist(mob, squad.owner, squad.id, role)
                || !ExternalMobController.setProfile(mob, profile)) {
            ExternalMobController.release(mob);
            mob.discard();
            source.sendFailure(Component.literal("Не удалось зарегистрировать моба или назначить профиль поведения."));
            return 0;
        }
        if (!saveDurably()) {
            ExternalMobController.release(mob);
            mob.discard();
            source.sendFailure(Component.literal("Сохранение состава отряда не подтверждено; создание отменено."));
            return 0;
        }
        Entity result = mob;
        source.sendSuccess(() -> Component.literal("Создан " + key + " · отряд " + squad.name
                + " · роль " + role + " · профиль " + profile + " · UUID " + result.getUUID()), true);
        return 1;
    }

    private static int releaseExternalMob(CommandSourceStack source, String rawId)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        UUID id;
        try { id = UUID.fromString(rawId); }
        catch (IllegalArgumentException invalid) {
            source.sendFailure(Component.literal("Некорректный UUID существа."));
            return 0;
        }
        Entity entity = find(id);
        if (!(entity instanceof Mob mob) || !mob.isAlive()) {
            source.sendFailure(Component.literal("Живой моб с таким UUID сейчас не загружен."));
            return 0;
        }
        var data = mob.getPersistentData().getCompound("wf_army_member");
        String owner = data.getString("owner");
        if (!player.getUUID().toString().equals(owner) && !source.hasPermission(2)) {
            source.sendFailure(Component.literal("Нет прав освободить этого участника."));
            return 0;
        }
        String squadsBefore = SQUADS.toJson();
        net.minecraft.nbt.CompoundTag entityDataBefore = mob.getPersistentData().copy();
        if (!ExternalMobController.release(mob)) {
            source.sendFailure(Component.literal("Моб не состоит под управлением WorldForge."));
            return 0;
        }
        if (!saveDurably()) {
            SQUADS.fromJson(squadsBefore);
            for (String key : new java.util.ArrayList<>(mob.getPersistentData().getAllKeys()))
                mob.getPersistentData().remove(key);
            mob.getPersistentData().merge(entityDataBefore);
            // release() detached the old selector goals; reattach them after restoring
            // the durable roster and entity tag so failed persistence is fully atomic.
            ExternalMobController.restore(mob);
            source.sendFailure(Component.literal("Не удалось сохранить освобождение; состав и управление восстановлены."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Моб освобождён от военного управления. Сущность и UUID сохранены; штатный AI восстановлен."), true);
        return 1;
    }

    private static int configureExternalMobProfile(CommandSourceStack source, String rawId, String profile)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        UUID id;
        try { id = UUID.fromString(rawId); }
        catch (IllegalArgumentException invalid) {
            source.sendFailure(Component.literal("Некорректный UUID существа."));
            return 0;
        }
        Entity entity = find(id);
        if (!(entity instanceof Mob mob) || !mob.isAlive()) {
            source.sendFailure(Component.literal("Моб не загружен в мире."));
            return 0;
        }
        String owner = mob.getPersistentData().getCompound("wf_army_member").getString("owner");
        if (!player.getUUID().toString().equals(owner) && !source.hasPermission(2)) {
            source.sendFailure(Component.literal("Нет прав изменять профиль этого моба."));
            return 0;
        }
        String requested = profile == null ? "" : profile.trim().toLowerCase(Locale.ROOT);
        String[] available = { "balanced", "aggressive", "defensive", "passive" };
        if ("next".equals(requested)) {
            String current = ExternalMobController.profile(mob);
            int index = java.util.Arrays.asList(available).indexOf(current);
            requested = available[(index + 1 + available.length) % available.length];
        }
        String previous = ExternalMobController.profile(mob);
        if (!ExternalMobController.setProfile(mob, requested)) {
            source.sendFailure(Component.literal("Профиль должен быть: balanced, aggressive, defensive или passive."));
            return 0;
        }
        if (!saveDurably()) {
            ExternalMobController.setProfile(mob, previous);
            source.sendFailure(Component.literal("Не удалось сохранить профиль моба; прежний профиль восстановлен."));
            return 0;
        }
        String applied = requested;
        source.sendSuccess(() -> Component.literal("Профиль поведения установлен: " + applied), true);
        return 1;
    }

    private static int adoptLookedAtMob(CommandSourceStack source, String squadId, String role)
            throws com.mojang.brigadier.exceptions.CommandSyntaxException {
        ServerPlayer player = source.getPlayerOrException();
        Squads.Squad squad = SQUADS.get(squadId);
        if (squad == null) {
            source.sendFailure(Component.literal("Отряд не найден: " + squadId));
            return 0;
        }
        if (!player.getUUID().toString().equals(squad.owner) && !source.hasPermission(2)) {
            source.sendFailure(Component.literal("Нет прав управлять этим отрядом."));
            return 0;
        }
        var eye = player.getEyePosition();
        var look = player.getLookAngle().normalize();
        Mob best = null;
        double bestAlong = Double.MAX_VALUE;
        for (Mob candidate : player.level().getEntitiesOfClass(Mob.class,
                player.getBoundingBox().inflate(10.0), Mob::isAlive)) {
            var delta = candidate.getBoundingBox().getCenter().subtract(eye);
            double along = delta.dot(look);
            if (along < 0.0 || along > 8.0) continue;
            double perpendicularSq = delta.lengthSqr() - along * along;
            double tolerance = Math.max(0.65, candidate.getBbWidth() * 0.65);
            if (perpendicularSq > tolerance * tolerance) continue;
            if (along < bestAlong) { best = candidate; bestAlong = along; }
        }
        if (best == null) {
            source.sendFailure(Component.literal("Посмотри на моба в пределах 8 блоков."));
            return 0;
        }
        String squadsBefore = SQUADS.toJson();
        net.minecraft.nbt.CompoundTag entityDataBefore = best.getPersistentData().copy();
        if (!ExternalMobController.enlist(best, squad.owner, squad.id, role)) {
            source.sendFailure(Component.literal("Не удалось включить моба: он уже принадлежит другому владельцу/отряду или отряд заполнен."));
            return 0;
        }
        if (!saveDurably()) {
            SQUADS.fromJson(squadsBefore);
            for (String key : new java.util.ArrayList<>(best.getPersistentData().getAllKeys()))
                best.getPersistentData().remove(key);
            best.getPersistentData().merge(entityDataBefore);
            source.sendFailure(Component.literal("Не удалось сохранить включение; исходное состояние моба и отряда восстановлено."));
            return 0;
        }
        ExternalMobController.restore(best);
        Mob adopted = best;
        source.sendSuccess(() -> Component.literal("В отряд " + squad.name + " включён "
                + ForgeRegistries.ENTITY_TYPES.getKey(adopted.getType()) + " · роль: " + role
                + " · UUID сохранён: " + adopted.getUUID()), true);
        return 1;
    }

    // ---- команды ----
    @SubscribeEvent
    public void commands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("wftroops")
                .then(Commands.literal("campaign")
                        .then(Commands.literal("list").executes(ctx -> listCampaignBattles(ctx.getSource())))
                        .then(Commands.literal("choose")
                                .then(Commands.argument("encounter", StringArgumentType.word())
                                        .then(Commands.argument("choice", StringArgumentType.word())
                                                .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(List.of("attack", "auto", "retreat"), builder))
                                                .executes(ctx -> chooseCampaignBattle(ctx.getSource(), StringArgumentType.getString(ctx, "encounter"), StringArgumentType.getString(ctx, "choice")))))))
                .then(Commands.literal("prisoners")
                        .then(Commands.literal("list").executes(ctx -> listCampaignPrisoners(ctx.getSource())))
                        .then(Commands.literal("release")
                                .then(Commands.argument("entity", StringArgumentType.word())
                                        .executes(ctx -> releaseCampaignPrisonerCommand(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "entity"))))))
                .then(Commands.literal("spawnmob")
                        .then(Commands.argument("squad", StringArgumentType.word())
                                .then(Commands.argument("entity_type", StringArgumentType.word())
                                        .then(Commands.argument("role", StringArgumentType.word())
                                                .executes(ctx -> spawnAndEnlistMob(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "squad"),
                                                        StringArgumentType.getString(ctx, "entity_type"),
                                                        StringArgumentType.getString(ctx, "role"), "balanced"))
                                                .then(Commands.argument("profile", StringArgumentType.word())
                                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                                List.of("balanced", "aggressive", "defensive", "passive"), builder))
                                                        .executes(ctx -> spawnAndEnlistMob(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "squad"),
                                                                StringArgumentType.getString(ctx, "entity_type"),
                                                                StringArgumentType.getString(ctx, "role"),
                                                                StringArgumentType.getString(ctx, "profile"))))))))
                .then(Commands.literal("releasemob")
                        .then(Commands.argument("uuid", StringArgumentType.word())
                                .executes(ctx -> releaseExternalMob(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "uuid")))))
                .then(Commands.literal("mobprofile")
                        .then(Commands.argument("uuid", StringArgumentType.word())
                                .then(Commands.argument("profile", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                List.of("balanced", "aggressive", "defensive", "passive"), builder))
                                        .executes(ctx -> configureExternalMobProfile(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "uuid"),
                                                StringArgumentType.getString(ctx, "profile"))))))
                .then(Commands.literal("adopt")
                        .then(Commands.argument("squad", StringArgumentType.word())
                                .executes(ctx -> adoptLookedAtMob(ctx.getSource(),
                                        StringArgumentType.getString(ctx, "squad"), "general"))
                                .then(Commands.argument("role", StringArgumentType.word())
                                        .suggests((ctx, builder) -> SharedSuggestionProvider.suggest(
                                                List.of("general", "infantry", "archer", "cavalry", "scout", "support", "siege"), builder))
                                        .executes(ctx -> adoptLookedAtMob(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "squad"),
                                                StringArgumentType.getString(ctx, "role"))))))
                .then(Commands.literal("types").executes(c -> {
                    for (TroopDefs.Unit u : DEFS.units.values())
                        c.getSource().sendSuccess(() -> Component.literal(u.id() + ": " + u.name() + " [" + u.role() + "] " + u.cost() + " зол. | здание: " + DEFS.recruitmentBuilding(u)), false);
                    return 1;
                }))
                .then(Commands.literal("raise")
                        .then(Commands.argument("type", StringArgumentType.word()).suggests((c, b) -> SharedSuggestionProvider.suggest(DEFS.units.keySet(), b))
                                .then(Commands.argument("n", IntegerArgumentType.integer(1, 1000)).executes(c -> raise(c.getSource(), StringArgumentType.getString(c, "type"), IntegerArgumentType.getInteger(c, "n"), ""))
                                        .then(Commands.argument("realm", StringArgumentType.word()).requires(s -> s.hasPermission(2))
                                                .executes(c -> raise(c.getSource(), StringArgumentType.getString(c, "type"), IntegerArgumentType.getInteger(c, "n"), StringArgumentType.getString(c, "realm")))))))
                .then(Commands.literal("armyform")
                        .then(Commands.argument("name", StringArgumentType.word())
                                .then(Commands.argument("requestId", StringArgumentType.word())
                                        .then(Commands.argument("composition", StringArgumentType.greedyString())
                                                .executes(ctx -> formStrategicArmy(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "name"),
                                                        StringArgumentType.getString(ctx, "requestId"),
                                                        StringArgumentType.getString(ctx, "composition")))))))
                .then(FortService.commands())
                .then(Commands.literal("muster").requires(s -> s.hasPermission(2))
                        .then(Commands.argument("army", IntegerArgumentType.integer(1))
                                .then(Commands.argument("n", IntegerArgumentType.integer(1, Squads.MAX_SIZE)).executes(c -> muster(c.getSource(), IntegerArgumentType.getInteger(c, "army"), IntegerArgumentType.getInteger(c, "n"))))))
                .then(Commands.literal("return").requires(s -> s.hasPermission(2)).executes(c -> returnToArmy(c.getSource())))
                .then(Commands.literal("ai")
                        .then(Commands.argument("squad", StringArgumentType.word())
                                .then(Commands.argument("mode", StringArgumentType.word())
                                        .then(Commands.argument("leash", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(0, 100000))
                                                .executes(ctx -> configureSquadAi(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "squad"),
                                                        StringArgumentType.getString(ctx, "mode"),
                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "leash"), 50))
                                                .then(Commands.argument("skill", IntegerArgumentType.integer(0, 100))
                                                        .executes(ctx -> configureSquadAi(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "squad"),
                                                                StringArgumentType.getString(ctx, "mode"),
                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "leash"),
                                                                IntegerArgumentType.getInteger(ctx, "skill"))))))))
                .then(Commands.literal("appoint")
                        .then(Commands.argument("squad", StringArgumentType.word())
                                .then(Commands.argument("character", StringArgumentType.word())
                                        .then(Commands.argument("hero", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                                                .then(Commands.argument("rank", IntegerArgumentType.integer(0, 10))
                                                        .executes(ctx -> appointCommander(ctx.getSource(),
                                                                StringArgumentType.getString(ctx, "squad"),
                                                                StringArgumentType.getString(ctx, "character"),
                                                                com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "hero"),
                                                                IntegerArgumentType.getInteger(ctx, "rank"))))))))
                .then(Commands.literal("corps")
                        .then(Commands.literal("create")
                                .then(Commands.argument("army", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(ctx -> createCorps(ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "army"),
                                                        StringArgumentType.getString(ctx, "name"))))))
                        .then(Commands.literal("assign")
                                .then(Commands.argument("corps", StringArgumentType.word())
                                        .then(Commands.argument("squad", StringArgumentType.word())
                                                .executes(ctx -> assignSquadToCorps(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "corps"),
                                                        StringArgumentType.getString(ctx, "squad"))))))
                        .then(Commands.literal("order")
                                .then(Commands.argument("corps", StringArgumentType.word())
                                        .then(Commands.argument("kind", StringArgumentType.word())
                                                .then(Commands.argument("x", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                        .then(Commands.argument("z", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                                .executes(ctx -> orderCorps(ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "corps"),
                                                                        StringArgumentType.getString(ctx, "kind"),
                                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z"), false))
                                                                .then(Commands.argument("queue", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                                                                        .executes(ctx -> orderCorps(ctx.getSource(),
                                                                                StringArgumentType.getString(ctx, "corps"),
                                                                                StringArgumentType.getString(ctx, "kind"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z"),
                                                                                com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "queue"))))))))))
                .then(Commands.literal("order")
                        .then(Commands.literal("army")
                                .then(Commands.argument("army", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("kind", StringArgumentType.word())
                                                .then(Commands.argument("x", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                        .then(Commands.argument("z", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                                .executes(ctx -> orderArmy(ctx.getSource(),
                                                                        IntegerArgumentType.getInteger(ctx, "army"),
                                                                        StringArgumentType.getString(ctx, "kind"),
                                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z"), false))
                                                                .then(Commands.argument("queue", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                                                                        .executes(ctx -> orderArmy(ctx.getSource(),
                                                                                IntegerArgumentType.getInteger(ctx, "army"),
                                                                                StringArgumentType.getString(ctx, "kind"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z"),
                                                                                com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "queue"))))))))))
                .then(Commands.literal("hierarchy")
                        .then(Commands.argument("army", IntegerArgumentType.integer(1))
                                .executes(ctx -> showHierarchy(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "army")))))
                .then(Commands.literal("production")
                        .then(Commands.argument("colony", StringArgumentType.word())
                                .then(Commands.argument("building", IntegerArgumentType.integer(1))
                                        .executes(ctx -> openRecruitmentProduction(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "colony"),
                                                IntegerArgumentType.getInteger(ctx, "building"), ""))
                                        .then(Commands.argument("unit", StringArgumentType.word())
                                                .executes(ctx -> openRecruitmentProduction(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "colony"),
                                                        IntegerArgumentType.getInteger(ctx, "building"),
                                                        StringArgumentType.getString(ctx, "unit"))))))
                        .then(Commands.literal("reserve")
                                .then(Commands.argument("colony", StringArgumentType.word())
                                        .then(Commands.argument("building", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("unit", StringArgumentType.word())
                                                        .then(Commands.argument("candidate", StringArgumentType.word())
                                                                .then(Commands.argument("era", StringArgumentType.word())
                                                                        .executes(ctx -> reserveProductionCommand(ctx.getSource(),
                                                                                StringArgumentType.getString(ctx, "colony"),
                                                                                IntegerArgumentType.getInteger(ctx, "building"),
                                                                                StringArgumentType.getString(ctx, "unit"),
                                                                                StringArgumentType.getString(ctx, "candidate"),
                                                                                StringArgumentType.getString(ctx, "era")))))))))
                        .then(Commands.literal("staffassign")
                                .then(Commands.argument("colony", StringArgumentType.word())
                                        .then(Commands.argument("building", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                                        .then(Commands.argument("product", StringArgumentType.word())
                                                                .executes(ctx -> assignProductionStaffCommand(ctx.getSource(),
                                                                        StringArgumentType.getString(ctx,"colony"),
                                                                        IntegerArgumentType.getInteger(ctx,"building"),
                                                                        IntegerArgumentType.getInteger(ctx,"worker"),
                                                                        StringArgumentType.getString(ctx,"product"))))))))
                        .then(Commands.literal("attach")
                                .then(Commands.argument("colony", StringArgumentType.word())
                                        .then(Commands.argument("building", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("product", StringArgumentType.word())
                                                        .executes(ctx -> attachEntityProductionCommand(ctx.getSource(),
                                                                StringArgumentType.getString(ctx,"colony"),
                                                                IntegerArgumentType.getInteger(ctx,"building"),
                                                                StringArgumentType.getString(ctx,"product")))))))
                        .then(Commands.literal("editmob")
                                .then(Commands.argument("uuid",StringArgumentType.word())
                                        .then(Commands.argument("payload",StringArgumentType.word())
                                                .executes(ctx->applyLiveMobProfileCommand(ctx.getSource(),
                                                        StringArgumentType.getString(ctx,"uuid"),
                                                        StringArgumentType.getString(ctx,"payload"))))))
                        .then(Commands.literal("entityprofile")
                                .then(Commands.argument("payload", StringArgumentType.word())
                                        .executes(ctx -> createEntityProductionProfileCommand(ctx.getSource(),
                                                "_library", 0, StringArgumentType.getString(ctx,"payload")))))
                        .then(Commands.literal("templates")
                                .then(Commands.literal("list").executes(ctx -> listEntityTemplates(ctx.getSource())))
                                .then(Commands.literal("copy")
                                        .then(Commands.argument("source",StringArgumentType.word())
                                                .suggests((ctx,builder) -> SharedSuggestionProvider.suggest(DEFS.entityProducts.keySet(),builder))
                                                .then(Commands.argument("new_id",StringArgumentType.word())
                                                        .executes(ctx -> copyEntityTemplate(ctx.getSource(),
                                                                StringArgumentType.getString(ctx,"source"),
                                                                StringArgumentType.getString(ctx,"new_id")))))))
                                .then(Commands.literal("export")
                                        .then(Commands.argument("id",StringArgumentType.word())
                                                .suggests((ctx,builder) -> SharedSuggestionProvider.suggest(DEFS.entityProducts.keySet(),builder))
                                                .executes(ctx -> exportEntityTemplate(ctx.getSource(),StringArgumentType.getString(ctx,"id")))))
                                .then(Commands.literal("import")
                                        .then(Commands.argument("id",StringArgumentType.word())
                                                .executes(ctx -> importEntityTemplate(ctx.getSource(),StringArgumentType.getString(ctx,"id")))))
                                .then(Commands.literal("bulk-category")
                                        .then(Commands.argument("from",StringArgumentType.word())
                                                .then(Commands.argument("to",StringArgumentType.word())
                                                        .executes(ctx -> bulkTemplateCategory(ctx.getSource(),
                                                                StringArgumentType.getString(ctx,"from"),
                                                                StringArgumentType.getString(ctx,"to"))))))
                        .then(Commands.literal("profile")
                                .then(Commands.argument("colony", StringArgumentType.word())
                                        .then(Commands.argument("building", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("payload", StringArgumentType.word())
                                                        .executes(ctx -> createEntityProductionProfileCommand(ctx.getSource(),
                                                                StringArgumentType.getString(ctx,"colony"),
                                                                IntegerArgumentType.getInteger(ctx,"building"),
                                                                StringArgumentType.getString(ctx,"payload")))))))
                        .then(Commands.literal("entity")
                                .then(Commands.argument("colony", StringArgumentType.word())
                                        .then(Commands.argument("building", IntegerArgumentType.integer(1))
                                                .then(Commands.argument("product", StringArgumentType.word())
                                                        .suggests((ctx,builder) -> SharedSuggestionProvider.suggest(
                                                                DEFS.entityProducts.keySet(),builder))
                                                        .executes(ctx -> reserveEntityProductionCommand(ctx.getSource(),
                                                                StringArgumentType.getString(ctx,"colony"),
                                                                IntegerArgumentType.getInteger(ctx,"building"),
                                                                StringArgumentType.getString(ctx,"product")))))))
                        .then(Commands.literal("instructor")
                                .then(Commands.argument("order", StringArgumentType.word())
                                        .then(Commands.argument("worker", IntegerArgumentType.integer(1))
                                                .executes(ctx -> replaceProductionInstructorCommand(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "order"),
                                                        IntegerArgumentType.getInteger(ctx, "worker"))))))
                        .then(Commands.literal("cancel")
                                .then(Commands.argument("order", StringArgumentType.word())
                                        .executes(ctx -> cancelProductionCommand(ctx.getSource(),
                                                StringArgumentType.getString(ctx, "order")))))
                .then(Commands.literal("staff")
                        .executes(ctx -> openArmyStaff(ctx.getSource())))
                .then(Commands.literal("staffappoint")
                        .then(Commands.argument("army", IntegerArgumentType.integer(1))
                                .then(Commands.argument("office", StringArgumentType.word())
                                        .then(Commands.argument("character", StringArgumentType.word())
                                                .executes(ctx -> staffAppoint(ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "army"),
                                                        StringArgumentType.getString(ctx, "office"),
                                                        StringArgumentType.getString(ctx, "character")))))))
                .then(Commands.literal("staffoperation")
                        .then(Commands.literal("create")
                                .then(Commands.argument("army", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("id", StringArgumentType.word())
                                                .then(Commands.argument("objective", StringArgumentType.word())
                                                        .then(Commands.argument("x", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                                .then(Commands.argument("z", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                                        .executes(ctx -> createStaffOperation(ctx.getSource(),
                                                                                IntegerArgumentType.getInteger(ctx, "army"),
                                                                                StringArgumentType.getString(ctx, "id"),
                                                                                StringArgumentType.getString(ctx, "objective"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z")))))))))
                        .then(Commands.literal("assign")
                                .then(Commands.argument("operation", StringArgumentType.word())
                                        .then(Commands.argument("squad", StringArgumentType.word())
                                                .executes(ctx -> assignStaffOperationSquad(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "operation"),
                                                        StringArgumentType.getString(ctx, "squad"))))))
                        .then(Commands.literal("phase")
                                .then(Commands.argument("operation", StringArgumentType.word())
                                        .then(Commands.argument("phase", StringArgumentType.word())
                                                .executes(ctx -> transitionStaffOperation(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "operation"),
                                                        StringArgumentType.getString(ctx, "phase")))))))
                .then(Commands.literal("staffformation")
                        .then(Commands.literal("create")
                                .then(Commands.argument("source", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("kind", StringArgumentType.word())
                                                .then(Commands.argument("unit", StringArgumentType.word())
                                                        .then(Commands.argument("count", IntegerArgumentType.integer(1, 100000))
                                                                .then(Commands.argument("request", StringArgumentType.word())
                                                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                                                .executes(ctx -> createStaffFormation(ctx.getSource(),
                                                                                        IntegerArgumentType.getInteger(ctx, "source"),
                                                                                        StringArgumentType.getString(ctx, "kind"),
                                                                                        StringArgumentType.getString(ctx, "unit"),
                                                                                        IntegerArgumentType.getInteger(ctx, "count"),
                                                                                        StringArgumentType.getString(ctx, "request"),
                                                                                        StringArgumentType.getString(ctx, "name")))))))))))
                .then(Commands.literal("staffformationmix")
                        .then(Commands.literal("create")
                                .then(Commands.argument("source", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("kind", StringArgumentType.word())
                                                .then(Commands.argument("request", StringArgumentType.word())
                                                        .then(Commands.argument("composition", StringArgumentType.string())
                                                                .then(Commands.argument("name", StringArgumentType.greedyString())
                                                                        .executes(ctx -> createStaffFormationComposition(ctx.getSource(),
                                                                                IntegerArgumentType.getInteger(ctx, "source"),
                                                                                StringArgumentType.getString(ctx, "kind"),
                                                                                StringArgumentType.getString(ctx, "request"),
                                                                                StringArgumentType.getString(ctx, "composition"),
                                                                                StringArgumentType.getString(ctx, "name"))))))))))
                .then(Commands.literal("stafforder")
                        .then(Commands.argument("level", StringArgumentType.word())
                                .then(Commands.argument("id", StringArgumentType.word())
                                        .then(Commands.argument("kind", StringArgumentType.word())
                                                .then(Commands.argument("x", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                        .then(Commands.argument("z", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                                .then(Commands.argument("queue", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                                                                        .executes(ctx -> staffOrder(ctx.getSource(),
                                                                                StringArgumentType.getString(ctx, "level"),
                                                                                StringArgumentType.getString(ctx, "id"),
                                                                                StringArgumentType.getString(ctx, "kind"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z"),
                                                                                com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "queue"))))))))))
                .then(Commands.literal("division")
                        .then(Commands.literal("create")
                                .then(Commands.argument("corps", StringArgumentType.word())
                                        .then(Commands.argument("name", StringArgumentType.greedyString())
                                                .executes(ctx -> createDivision(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "corps"),
                                                        StringArgumentType.getString(ctx, "name"))))))
                        .then(Commands.literal("assign")
                                .then(Commands.argument("division", StringArgumentType.word())
                                        .then(Commands.argument("squad", StringArgumentType.word())
                                                .executes(ctx -> assignSquadToDivision(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "division"),
                                                        StringArgumentType.getString(ctx, "squad"))))))
                        .then(Commands.literal("order")
                                .then(Commands.argument("division", StringArgumentType.word())
                                        .then(Commands.argument("kind", StringArgumentType.word())
                                                .then(Commands.argument("x", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                        .then(Commands.argument("z", com.mojang.brigadier.arguments.DoubleArgumentType.doubleArg(-30000000, 30000000))
                                                                .executes(ctx -> orderDivision(ctx.getSource(),
                                                                        StringArgumentType.getString(ctx, "division"),
                                                                        StringArgumentType.getString(ctx, "kind"),
                                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                        com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z"), false))
                                                                .then(Commands.argument("queue", com.mojang.brigadier.arguments.BoolArgumentType.bool())
                                                                        .executes(ctx -> orderDivision(ctx.getSource(),
                                                                                StringArgumentType.getString(ctx, "division"),
                                                                                StringArgumentType.getString(ctx, "kind"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "x"),
                                                                                com.mojang.brigadier.arguments.DoubleArgumentType.getDouble(ctx, "z"),
                                                                                com.mojang.brigadier.arguments.BoolArgumentType.getBool(ctx, "queue"))))))))))
                        .then(Commands.literal("commander")
                                .then(Commands.argument("division", StringArgumentType.word())
                                        .then(Commands.argument("character", StringArgumentType.word())
                                                .executes(ctx -> appointDivisionCommander(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "division"),
                                                        StringArgumentType.getString(ctx, "character")))))))
                .then(Commands.literal("commander")
                        .then(Commands.literal("army")
                                .then(Commands.argument("army", IntegerArgumentType.integer(1))
                                        .then(Commands.argument("character", StringArgumentType.word())
                                                .executes(ctx -> appointArmyCommander(ctx.getSource(),
                                                        IntegerArgumentType.getInteger(ctx, "army"),
                                                        StringArgumentType.getString(ctx, "character"))))))
                        .then(Commands.literal("corps")
                                .then(Commands.argument("corps", StringArgumentType.word())
                                        .then(Commands.argument("character", StringArgumentType.word())
                                                .executes(ctx -> appointCorpsCommander(ctx.getSource(),
                                                        StringArgumentType.getString(ctx, "corps"),
                                                        StringArgumentType.getString(ctx, "character")))))))
                .then(Commands.literal("list").executes(c -> {
                    try {
                        String json = SQUADS.viewJson(c.getSource().getPlayerOrException().getUUID().toString());
                        c.getSource().sendSuccess(() -> Component.literal(json), false);
                    } catch (Exception ex) {
                        c.getSource().sendFailure(Component.literal("Только для игрока"));
                    }
                    return 1;
                }))
                .then(Commands.literal("disband").executes(c -> disband(c.getSource()))));
    }

    private static void sendCampaignBattleList(ServerPlayer player, OrderPacket request) {
        MapData map = EditorManager.dataFor(player.serverLevel());
        CampaignBattleCoordinator coordinator = map == null ? null : CAMPAIGN_BATTLES.get(map.name);
        String realm = map == null ? "" : playerRealm(player.createCommandSourceStack(), map);
        List<Object> rows = new ArrayList<>();
        if (coordinator != null) for (CampaignBattleDecision decision : coordinator.active()) {
            if (!player.hasPermissions(2) && !realm.equals(decision.initiatorRealm())
                    && !realm.equals(decision.defenderRealm())) continue;
            ArmyEngine.TacticalEncounter encounter = coordinator.encounter(decision.encounterId());
            if (encounter == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", decision.encounterId());
            row.put("attacker", decision.initiatorRealm());
            row.put("defender", decision.defenderRealm());
            row.put("location", encounter.location());
            row.put("state", decision.state().name());
            row.put("choice", decision.choice() == null ? "" : decision.choice().name());
            row.put("canChoose", decision.pending());
            row.put("canResumeAttack", decision.choice() == CampaignBattleDecision.Choice.ATTACK
                    && CAMPAIGN_SESSIONS.getOrDefault(map.name, Map.of()).containsKey(decision.encounterId()));
            rows.add(row);
        }
        String payload = dev.worldforge.mod.Json.write(Map.of("kind", "battles", "rows", rows));
        NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                request.requestId(), true, "Столкновения: " + rows.size(), request.action(),
                request.kind(), request.arg(), List.of(), 0, player.getY(), 0, payload, false));
    }

    private static void sendCampaignFortList(ServerPlayer player, OrderPacket request) {
        MapData map = EditorManager.dataFor(player.serverLevel());
        String realm = map == null ? "" : playerRealm(player.createCommandSourceStack(), map);
        List<Object> rows = new ArrayList<>();
        for (Forts.Fort fort : FORTS.all()) {
            if (!player.hasPermissions(2) && !realm.equals(fort.realm)
                    && !player.getUUID().toString().equals(fort.owner)) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", fort.id); row.put("name", fort.name); row.put("realm", fort.realm);
            row.put("owner", fort.owner); row.put("dimension", fort.dim);
            row.put("locationId", fort.locationId);
            TitleData.Title province = map == null || map.titles == null ? null : map.titles.get(fort.locationId);
            row.put("locationName", province == null
                    ? (fort.locationId > 0 ? "Провинция #" + fort.locationId : "Не привязана") : province.name);
            row.put("x", fort.x); row.put("z", fort.z); row.put("radius", fort.radius);
            row.put("wall", fort.wall); row.put("wallMax", fort.wallMax);
            row.put("towers", fort.towers); row.put("garrison", fort.garrison);
            row.put("capture", fort.capture); row.put("breached", fort.breached());
            row.put("nearbyBattleSupport", fort.supportsNearbyCampaignBattles);
            row.put("canManageNearbyBattleSupport", player.hasPermissions(2)
                    || realm.equals(fort.realm) || player.getUUID().toString().equals(fort.owner));
            row.put("canRecruit", realm.equals(fort.realm) && !fort.realm.isBlank());
            rows.add(row);
        }
        String payload = dev.worldforge.mod.Json.write(Map.of("kind", "forts", "rows", rows));
        NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                request.requestId(), true, "Крепости и осады: " + rows.size(), request.action(),
                request.kind(), request.arg(), List.of(), 0, player.getY(), 0, payload, false));
    }

    private static void sendCampaignPrisonerList(ServerPlayer player, OrderPacket request) {
        MapData map = EditorManager.dataFor(player.serverLevel());
        String realm = map == null ? "" : playerRealm(player.createCommandSourceStack(), map);
        List<Object> rows = new ArrayList<>();
        for (var captive : CAPTIVES.all()) {
            if (captive.status() != dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD) continue;
            if (!player.hasPermissions(2) && !realm.equals(captive.captorRealm())) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", captive.entityId()); row.put("character", captive.characterId());
            row.put("unit", captive.unitId()); row.put("sourceRealm", captive.sourceRealm());
            row.put("captorRealm", captive.captorRealm()); row.put("wounded", captive.wounded());
            row.put("severity", captive.woundSeverity()); row.put("healingTicks", captive.healingTicks());
            row.put("canRelease", realm.equals(captive.captorRealm()) || player.hasPermissions(2));
            rows.add(row);
        }
        String payload = dev.worldforge.mod.Json.write(Map.of("kind", "prisoners", "rows", rows));
        NET.send(PacketDistributor.PLAYER.with(() -> player), new OrderResultPacket(
                request.requestId(), true, "Пленные: " + rows.size(), request.action(),
                request.kind(), request.arg(), List.of(), 0, player.getY(), 0, payload, false));
    }

    private static int listCampaignPrisoners(CommandSourceStack source) {
        MapData map = EditorManager.dataFor(source.getLevel());
        if (map == null || map.titles == null) {
            source.sendFailure(Component.literal("Реестр пленных недоступен на этой карте"));
            return 0;
        }
        String realm = playerRealm(source, map);
        int shown = 0;
        for (var captive : CAPTIVES.all()) {
            if (captive.status() != dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD) continue;
            if (!source.hasPermission(2) && !Objects.equals(realm, captive.captorRealm())) continue;
            String line = captive.entityId() + " | " + captive.unitId() + " | "
                    + captive.sourceRealm() + " -> " + captive.captorRealm()
                    + (captive.wounded() ? " | ранен: " + captive.woundSeverity() : " | здоров");
            source.sendSuccess(() -> Component.literal(line), false);
            shown++;
        }
        final int count = shown;
        source.sendSuccess(() -> Component.literal("Пленных: " + count), false);
        return shown;
    }

    private static int releaseCampaignPrisonerCommand(CommandSourceStack source, String entityId) {
        var captive = CAPTIVES.get(entityId);
        if (captive == null || captive.status() != dev.worldforge.troops.CampaignCaptiveLedger.Status.HELD) {
            source.sendFailure(Component.literal("Такого пленника нет в реестре"));
            return 0;
        }
        MapData map = EditorManager.dataFor(source.getLevel());
        String realm = map == null ? "" : playerRealm(source, map);
        if (!source.hasPermission(2) && !Objects.equals(realm, captive.captorRealm())) {
            source.sendFailure(Component.literal("Освободить пленника может только захватившее его государство"));
            return 0;
        }
        return executeMilitaryCommand(source, "military.prisoner_release", entityId, captive.captorRealm(),
                () -> releaseCampaignCaptive(entityId, captive.captorRealm()) ? 1 : 0);
    }

    static int executeMilitaryCommand(CommandSourceStack source, String actionId, String target, String payload,
                                       java.util.function.IntSupplier action) {
        String actor = source.getEntity() instanceof ServerPlayer player
                ? player.getUUID().toString() : source.getTextName();
        String requestId = "military:" + java.util.UUID.nameUUIDFromBytes(
                (actor + ":" + source.getServer().getTickCount() + ":" + actionId + ":" + target + ":" + payload)
                        .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().replace("-", "");
        return executeMilitaryCommand(source, actionId, target, payload, requestId, action);
    }

    /** Uses a caller-stable intent ID when a packet/UI action can be retried after a lost receipt. */
    static int executeMilitaryCommand(CommandSourceStack source, String actionId, String target, String payload,
                                       String requestId, java.util.function.IntSupplier action) {
        String actor = source.getEntity() instanceof ServerPlayer player
                ? player.getUUID().toString() : source.getTextName();
        long minute = WorldForgeApi.clock().worldMinute();
        var request = new dev.worldforge.mod.api.ActionExecutionService.Request(
                requestId, actionId, actor, target, List.of(payload == null ? "" : payload), minute);
        try {
            var task = WorldForgeApi.actionExecution().execute(request,
                    req -> {
                        if (source.getEntity() instanceof ServerPlayer player
                                && source.getServer().getPlayerList().getPlayer(player.getUUID()) == null)
                            return "Игрок отключился до исполнения приказа";
                        if (actionPersistenceBlocked)
                            return "Военные приказы заблокированы после ошибки сохранения; требуется перезапуск и сверка";
                        boolean operatorRequired = actionId.equals("military.muster")
                                || actionId.equals("military.return_to_army") || actionId.startsWith("military.fort_");
                        if (operatorRequired && !source.hasPermission(2))
                            return "Для этого военного приказа нужны права оператора";
                        return null;
                    },
                    (req, attempt) -> {
                        int outcome;
                        try { outcome = action.getAsInt(); }
                        catch (RuntimeException ex) {
                            actionPersistenceBlocked = true;
                            return dev.worldforge.mod.api.ActionResult.fail(
                                    "Военный приказ завершился исключением; дальнейшие приказы заблокированы до сверки: " + ex.getMessage());
                        }
                        if (outcome <= 0)
                            return dev.worldforge.mod.api.ActionResult.fail("Военный приказ отклонён");
                        if (!saveDurably()) {
                            actionPersistenceBlocked = true;
                            return dev.worldforge.mod.api.ActionResult.fail(
                                    "Военный приказ применён в памяти, но военные снимки не сохранены; дальнейшие приказы заблокированы до сверки");
                        }
                        return dev.worldforge.mod.api.ActionResult.ok("Военный приказ выполнен");
                    },
                    null, minute, WorldForgeMod.actionExecutionFile(source.getServer()));
            if (task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.FAILED)
                source.sendFailure(Component.literal(task.message()));
            return task.status() == dev.worldforge.mod.api.ActionExecutionService.Status.SUCCEEDED ? 1 : 0;
        } catch (RuntimeException ex) {
            source.sendFailure(Component.literal("Не удалось выполнить военный приказ: " + ex.getMessage()));
            return 0;
        }
    }

    private static int disband(CommandSourceStack source) {
        String actor = source.getEntity() instanceof ServerPlayer player ? player.getUUID().toString() : "console";
        return executeMilitaryCommand(source, "military.disband", actor, "disband", () -> {
            try {
                ServerPlayer player = source.getPlayerOrException();
                int n = 0;
                for (Squads.Squad squad : new ArrayList<>(SQUADS.of(player.getUUID().toString()))) {
                    for (String id : new ArrayList<>(squad.members)) {
                        TroopEntity troop = LIVE.get(id);
                        if (troop != null) { releaseBody(troop); troop.discard(); n++; }
                        SQUADS.remove(id);
                    }
                }
                if (n == 0) {
                    source.sendFailure(Component.literal("У вас нет солдат для расформирования."));
                    return 0;
                }
                int count = n;
                source.sendSuccess(() -> Component.literal("Распущено солдат: " + count), false);
                return count;
            } catch (Exception ex) {
                source.sendFailure(Component.literal("Только для игрока"));
                return 0;
            }
        });
    }

    private static ArmyHierarchy.Division ownedDivision(ServerPlayer player, String divisionId) {
        ArmyHierarchy.Division division = HIERARCHY.division(divisionId);
        ArmyHierarchy.Corps corps = division == null ? null : HIERARCHY.corps(division.corpsId);
        ArmyHierarchy.ArmyNode army = corps == null ? null : HIERARCHY.army(corps.armyRef);
        return army != null && player.getUUID().toString().equals(army.owner) ? division : null;
    }

    private static int createDivision(CommandSourceStack src, String corpsId, String name) {
        return executeMilitaryCommand(src, "military.create_division", corpsId, name,
                () -> createDivisionDirect(src, corpsId, name));
    }

    private static int createDivisionDirect(CommandSourceStack src, String corpsId, String name) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyHierarchy.Corps corps = HIERARCHY.corps(corpsId);
        ArmyHierarchy.ArmyNode army = corps == null ? null : HIERARCHY.army(corps.armyRef);
        if (army == null || !player.getUUID().toString().equals(army.owner)) {
            src.sendFailure(Component.literal("Корпус не найден или принадлежит другому игроку")); return 0;
        }
        ArmyHierarchy.Division division = HIERARCHY.createDivision(corpsId, name);
        if (!saveDurably()) {
            src.sendFailure(Component.literal("Дивизия создана в памяти, но сохранение не подтверждено; проверьте штаб"));
            return 0;
        }
        src.sendSuccess(() -> Component.literal("Создана дивизия «" + division.name + "» в корпусе «" + corps.name + "»"), false);
        return 1;
    }

    private static int assignSquadToDivision(CommandSourceStack src, String divisionId, String squadId) {
        return executeMilitaryCommand(src, "military.assign_squad_to_division", divisionId, squadId,
                () -> assignSquadToDivisionDirect(src, divisionId, squadId));
    }

    private static int assignSquadToDivisionDirect(CommandSourceStack src, String divisionId, String squadId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyHierarchy.Division division = ownedDivision(player, divisionId);
        Squads.Squad squad = SQUADS.get(squadId);
        if (division == null || squad == null || !player.getUUID().toString().equals(squad.owner)
                || !HIERARCHY.assignSquadToDivision(divisionId, squadId, SQUADS)) {
            src.sendFailure(Component.literal("Дивизия или отряд не найдены, либо нет прав на управление")); return 0;
        }
        if (!saveDurably()) {
            src.sendFailure(Component.literal("Назначение сделано в памяти, но сохранение не подтверждено")); return 0;
        }
        src.sendSuccess(() -> Component.literal("Отряд «" + squad.name + "» назначен в дивизию «" + division.name + "»"), false);
        return 1;
    }

    private static int orderDivision(CommandSourceStack src, String divisionId, String kind, double x, double z, boolean queue) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyHierarchy.Division division = ownedDivision(player, divisionId);
        if (division == null) { src.sendFailure(Component.literal("Дивизия не найдена или нет прав")); return 0; }
        Squads.Order order;
        try { order = parseArmyOrder(kind, x, z); }
        catch (IllegalArgumentException ex) { src.sendFailure(Component.literal(ex.getMessage())); return 0; }
        ArmyHierarchy.DispatchStats stats = HIERARCHY.commandDivision(divisionId, SQUADS, order, queue, DELEGATION);
        save();
        src.sendSuccess(() -> Component.literal("Приказ дивизии «" + division.name + "»: отрядов " + stats.issued()
                + ", передано делегатам " + stats.delegated() + ", отсутствует " + stats.missing()), false);
        return stats.issued() + stats.delegated();
    }

    private static int appointDivisionCommander(CommandSourceStack src, String divisionId, String characterId) {
        return executeMilitaryCommand(src, "military.appoint_division_commander", divisionId, characterId,
                () -> appointDivisionCommanderDirect(src, divisionId, characterId));
    }

    private static int appointDivisionCommanderDirect(CommandSourceStack src, String divisionId, String characterId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyHierarchy.Division division = ownedDivision(player, divisionId);
        ArmyHierarchy.Corps corps = division == null ? null : HIERARCHY.corps(division.corpsId);
        ArmyHierarchy.ArmyNode army = corps == null ? null : HIERARCHY.army(corps.armyRef);
        if (army == null || !ModList.get().isLoaded("wf_people")) {
            src.sendFailure(Component.literal("Дивизия не найдена либо wf_people недоступен")); return 0;
        }
        try (PersonBinding binding = findArmyCharacter(army, characterId)) {
            if (binding == null) {
                src.sendFailure(Component.literal("Живой канонический персонаж государства армии не найден")); return 0;
            }
            Character character = binding.character();
            if (!HIERARCHY.appointDivisionCommander(divisionId, character.globalId)) {
                src.sendFailure(Component.literal("Не удалось назначить командира дивизии")); return 0;
            }
            if (!saveDurably()) {
                src.sendFailure(Component.literal("Назначение сделано в памяти, но сохранение не подтверждено")); return 0;
            }
            String name = character.name;
            src.sendSuccess(() -> Component.literal("Командир дивизии «" + division.name + "»: " + name), false);
            return 1;
        }
    }

    private static int createCorps(CommandSourceStack src, int armyId, String name) {
        return executeMilitaryCommand(src, "military.create_corps", Integer.toString(armyId), name, () -> createCorpsDirect(src, armyId, name));
    }

    private static int createCorpsDirect(CommandSourceStack src, int armyId, String name) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        syncArmyHierarchy();
        ArmyRef ref = armyRef(player.serverLevel(), armyId);
        ArmyHierarchy.ArmyNode army = ref == null ? null : HIERARCHY.army(ref);
        if (army == null || !army.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Армия не найдена или принадлежит другому игроку"));
            return 0;
        }
        ArmyHierarchy.Corps corps = HIERARCHY.createCorps(ref, name);
        save();
        src.sendSuccess(() -> Component.literal("Создан корпус «" + corps.name + "» в составе " + army.name), false);
        return 1;
    }

    private static int assignSquadToCorps(CommandSourceStack src, String corpsId, String squadId) {
        return executeMilitaryCommand(src, "military.assign_squad_to_corps", corpsId, squadId, () -> assignSquadToCorpsDirect(src, corpsId, squadId));
    }

    private static int assignSquadToCorpsDirect(CommandSourceStack src, String corpsId, String squadId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyHierarchy.Corps corps = HIERARCHY.corps(corpsId);
        Squads.Squad squad = SQUADS.get(squadId);
        ArmyHierarchy.ArmyNode army = corps == null ? null : HIERARCHY.army(corps.armyRef);
        if (corps == null || squad == null || army == null
                || !army.owner.equals(player.getUUID().toString()) || !squad.owner.equals(army.owner)
                || !HIERARCHY.assignSquad(corpsId, squadId, SQUADS)) {
            src.sendFailure(Component.literal("Корпус или отряд не найден, либо нет прав на управление"));
            return 0;
        }
        save();
        src.sendSuccess(() -> Component.literal("Отряд «" + squad.name + "» назначен в корпус «" + corps.name + "»"), false);
        return 1;
    }

    private static Squads.Order parseArmyOrder(String kind, double x, double z) {
        try {
            Squads.Kind value = Squads.Kind.valueOf(kind.toUpperCase(Locale.ROOT));
            if (value == Squads.Kind.ATTACK || value == Squads.Kind.FOLLOW || value == Squads.Kind.GUARD)
                throw new IllegalArgumentException("Этот приказ требует явную цель; используйте RTS-приказ по выбранной цели");
            return value == Squads.Kind.STOP || value == Squads.Kind.HOLD
                    || value == Squads.Kind.RETREAT ? Squads.Order.of(value)
                    : new Squads.Order(value, x, z, "");
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Неизвестный приказ: " + kind);
        }
    }

    private static int orderArmy(CommandSourceStack src, int armyId, String kind, double x, double z, boolean queue) {
        return executeMilitaryCommand(src, "military.order_army", Integer.toString(armyId), kind + "|" + x + "|" + z + "|" + queue, () -> orderArmyDirect(src, armyId, kind, x, z, queue));
    }

    private static int orderArmyDirect(CommandSourceStack src, int armyId, String kind, double x, double z, boolean queue) {
        syncArmyHierarchy();
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyRef ref = armyRef(player.serverLevel(), armyId);
        ArmyHierarchy.ArmyNode army = ref == null ? null : HIERARCHY.army(ref);
        if (army == null || !army.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Армия не найдена или принадлежит другому игроку")); return 0;
        }
        try {
            Squads.Order order = parseArmyOrder(kind, x, z);
            // Explicit player orders take command back from delegated descendant squads.
            for (String corpsId : army.corpsIds) {
                ArmyHierarchy.Corps child = HIERARCHY.corps(corpsId);
                if (child != null) for (String squadId : child.squadIds) DELEGATION.reclaim(squadId);
            }
            int count = HIERARCHY.commandArmy(ref, SQUADS, order, queue, DELEGATION).issued();
            save();
            int issued = count;
            src.sendSuccess(() -> Component.literal("Приказ передан корпусам и отрядам: " + issued), false);
            return issued;
        } catch (RuntimeException ex) {
            src.sendFailure(Component.literal(ex.getMessage())); return 0;
        }
    }

    private static int orderCorps(CommandSourceStack src, String corpsId, String kind, double x, double z, boolean queue) {
        return executeMilitaryCommand(src, "military.order_corps", corpsId, kind + "|" + x + "|" + z + "|" + queue, () -> orderCorpsDirect(src, corpsId, kind, x, z, queue));
    }

    private static int orderCorpsDirect(CommandSourceStack src, String corpsId, String kind, double x, double z, boolean queue) {
        syncArmyHierarchy();
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyHierarchy.Corps corps = HIERARCHY.corps(corpsId);
        ArmyHierarchy.ArmyNode army = corps == null ? null : HIERARCHY.army(corps.armyRef);
        if (corps == null || army == null || !army.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Корпус не найден или принадлежит другому игроку")); return 0;
        }
        try {
            Squads.Order order = parseArmyOrder(kind, x, z);
            // Explicit player order to a corps reclaims its delegated squads.
            for (String squadId : corps.squadIds) DELEGATION.reclaim(squadId);
            int count = HIERARCHY.commandCorps(corpsId, SQUADS, order, queue, DELEGATION).issued();
            save();
            int issued = count;
            src.sendSuccess(() -> Component.literal("Приказ передан отрядам корпуса: " + issued), false);
            return issued;
        } catch (RuntimeException ex) {
            src.sendFailure(Component.literal(ex.getMessage())); return 0;
        }
    }

    /**
     * Adds model identities to the existing squad projection. Only loaded canonical
     * external mobs are inspected; unloaded members remain in the persisted roster and
     * are not force-loaded just to paint a staff card.
     */
    private static void enrichSquadModelTypes(Map<String, Object> armyView) {
        Object rawCorps = armyView.get("corps");
        if (!(rawCorps instanceof List<?> corpsRows)) return;
        for (Object rawCorpsRow : corpsRows) {
            if (!(rawCorpsRow instanceof Map<?, ?> corps)) continue;
            enrichSquadModelTypesInRows(corps.get("squads"));
            Object rawDivisions = corps.get("divisions");
            if (rawDivisions instanceof List<?> divisions) for (Object rawDivision : divisions) {
                if (rawDivision instanceof Map<?, ?> division)
                    enrichSquadModelTypesInRows(division.get("squads"));
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void enrichSquadModelTypesInRows(Object rawRows) {
        if (!(rawRows instanceof List<?> rows)) return;
        for (Object rawRow : rows) {
            if (!(rawRow instanceof Map<?, ?> rawMap)) continue;
            Map<String, Object> row = (Map<String, Object>) rawMap;
            String squadId = row.get("id") instanceof String id ? id : "";
            if (squadId.isBlank()) continue;
            java.util.Set<String> models = new java.util.TreeSet<>();
            for (Squads.MemberRef member : SQUADS.rosterOf(squadId)) {
                if (member.kind() != Squads.MemberKind.EXTERNAL_MOB) continue;
                try {
                    UUID uuid = UUID.fromString(member.id());
                    Entity entity = find(uuid);
                    if (entity instanceof net.minecraft.world.entity.Mob mob) {
                        ResourceLocation type = ForgeRegistries.ENTITY_TYPES.getKey(mob.getType());
                        if (type != null) models.add(type.toString());
                    }
                } catch (IllegalArgumentException ignored) {
                    // A malformed legacy reference is omitted from the visual projection;
                    // it is not removed from the authoritative roster here.
                }
            }
            row.put("modelTypes", List.copyOf(models));
        }
    }

    private static String staffArmyKey(ArmyRef ref) {
        return ref.worldId() + "|" + ref.mapId() + "|" + ref.armyId();
    }

    private static long staffWorldDay(CommandSourceStack src) {
        return Math.max(0L, src.getServer().overworld().getDayTime() / 24000L);
    }

    /** Copy a parsed JSON object without unchecked casts; malformed data fails closed. */
    private static Map<String, Object> stringKeyedObject(Object parsed) {
        Map<String, Object> result = new LinkedHashMap<>();
        if (parsed instanceof Map<?, ?> source) {
            for (Map.Entry<?, ?> entry : source.entrySet()) {
                if (entry.getKey() instanceof String key) result.put(key, entry.getValue());
            }
        }
        return result;
    }

    private static int openArmyStaff(CommandSourceStack src) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Штаб доступен только игроку")); return 0; }
        syncArmyHierarchy();
        MapData map = EditorManager.dataFor(player.serverLevel());
        if (map == null) { src.sendFailure(Component.literal("На этой карте нет политической модели армий")); return 0; }
        List<Object> owned = new ArrayList<>();
        for (ArmyHierarchy.ArmyNode army : HIERARCHY.armies()) {
            if (army == null || !player.getUUID().toString().equals(army.owner)
                    || !map.name.equals(army.ref.mapId())) continue;
            Object parsed = dev.worldforge.mod.Json.parse(HIERARCHY.viewJson(army.ref, SQUADS));
            if (parsed instanceof Map<?, ?> raw) {
                Map<String, Object> view = new LinkedHashMap<>();
                for (Map.Entry<?, ?> entry : raw.entrySet())
                    if (entry.getKey() instanceof String key) view.put(key, entry.getValue());
                view.put("armyKey", staffArmyKey(army.ref));
                dev.worldforge.army.Army strategic = null;
                if (ModList.get().isLoaded("wf_army")) {
                    ArmyLink.Found found = ArmyLink.find(army.strategicArmyId, army.realm, map.name);
                    if (found != null) strategic = found.army();
                }
                if (strategic != null) {
                    view.put("formationKind", strategic.formationKind == null
                            ? dev.worldforge.army.Army.FormationKind.ARMY.name() : strategic.formationKind.name());
                    view.put("strategicMen", strategic.men());
                    List<Object> roster = new ArrayList<>();
                    for (Map.Entry<String, Integer> entry : strategic.units.entrySet()) {
                        dev.worldforge.army.UnitType unit = ArmyMod.armies(map).types.get(entry.getKey());
                        Map<String, Object> row = new LinkedHashMap<>();
                        row.put("id", entry.getKey()); row.put("count", entry.getValue());
                        row.put("name", unit == null ? entry.getKey() : unit.name);
                        roster.add(row);
                    }
                    view.put("strategicUnits", roster);
                } else {
                    view.put("formationKind", "ARMY");
                    view.put("strategicMen", 0);
                    view.put("strategicUnits", List.of());
                }
                enrichSquadModelTypes(view);
                owned.add(view);
            }
        }
        // Never send the global dossier to a client. Project only this player's army keys
        // and the intelligence inboxes for realms represented by those owned armies.
        java.util.Set<String> ownedKeys = new java.util.HashSet<>();
        java.util.Set<String> ownedRealms = new java.util.HashSet<>();
        java.util.Set<String> ownedSupplyPrefixes = new java.util.HashSet<>();
        for (ArmyHierarchy.ArmyNode army : HIERARCHY.armies()) {
            if (army == null || !player.getUUID().toString().equals(army.owner)
                    || !map.name.equals(army.ref.mapId())) continue;
            ownedKeys.add(staffArmyKey(army.ref));
            if (army.realm != null && !army.realm.isBlank()) ownedRealms.add(army.realm);
            ownedSupplyPrefixes.add(WorldForgeMod.worldId() + ":" + map.name + ":" + army.realm + ":" + army.strategicArmyId + ":");
        }
        Map<String, Object> staffView = stringKeyedObject(dev.worldforge.mod.Json.parse(STAFF.toJson()));
        for (String field : List.of("appointments", "operations", "intelligence")) {
            Object rawRows = staffView.get(field);
            if (!(rawRows instanceof List<?> rows)) continue;
            List<Object> visible = new ArrayList<>();
            for (Object raw : rows) {
                if (!(raw instanceof Map<?, ?> row)) continue;
                boolean allowed = switch (field) {
                    case "appointments" -> ownedKeys.contains(String.valueOf(row.get("army")));
                    case "operations" -> ownedKeys.contains(String.valueOf(row.get("army")))
                            && player.getUUID().toString().equals(String.valueOf(row.get("owner")));
                    case "intelligence" -> ownedRealms.contains(String.valueOf(row.get("realm")))
                            && row.get("expires") instanceof Number expiry && expiry.longValue() >= staffWorldDay(src);
                    default -> false;
                };
                if (allowed) visible.add(raw);
            }
            staffView.put(field, visible);
        }
        Map<String, Object> supplyView = stringKeyedObject(dev.worldforge.mod.Json.parse(SUPPLY.toJson()));
        Object rawSupply = supplyView.get("states");
        if (rawSupply instanceof List<?> rows) {
            List<Object> visible = new ArrayList<>();
            for (Object raw : rows) if (raw instanceof Map<?, ?> row) {
                String id = String.valueOf(row.get("id"));
                if (ownedSupplyPrefixes.stream().anyMatch(id::startsWith)) visible.add(raw);
            }
            supplyView.put("states", visible);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("mapId", map.name);
        payload.put("armies", owned);
        List<Object> formationTypes = new ArrayList<>();
        if (ModList.get().isLoaded("wf_army")) {
            for (dev.worldforge.army.UnitType type : ArmyMod.armies(map).types.values()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("id", type.id); row.put("name", type.name);
                formationTypes.add(row);
            }
        }
        payload.put("formationTypes", formationTypes);
        payload.put("staff", staffView);
        payload.put("supply", supplyView);
        WFNet.sendView(player, "wf_troops:army_staff", dev.worldforge.mod.Json.write(payload));
        return owned.size();
    }

    private static int staffAppoint(CommandSourceStack src, int armyId, String officeName, String characterId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyRef ref = armyRef(player.serverLevel(), armyId);
        ArmyHierarchy.ArmyNode army = ref == null ? null : HIERARCHY.army(ref);
        if (army == null || !player.getUUID().toString().equals(army.owner)) {
            src.sendFailure(Component.literal("Армия не найдена или нет прав")); return 0;
        }
        ArmyStaffLedger.Office office;
        try { office = ArmyStaffLedger.Office.valueOf(officeName.toUpperCase(java.util.Locale.ROOT)); }
        catch (RuntimeException invalid) { src.sendFailure(Component.literal("Неизвестная должность штаба")); return 0; }
        if (!ModList.get().isLoaded("wf_people") || army.realm == null || army.realm.isBlank()) {
            src.sendFailure(Component.literal("Для назначения требуется wf_people и определённое государство армии")); return 0;
        }
        try (PersonBinding binding = findRealmCharacter(army.realm, characterId)) {
            if (binding == null) {
                src.sendFailure(Component.literal("Живой персонаж с таким Character ID не найден в государстве армии")); return 0;
            }
            if (!STAFF.appoint(staffArmyKey(ref), office, binding.character().globalId, staffWorldDay(src))) {
                src.sendFailure(Component.literal("Назначение отклонено проверкой данных")); return 0;
            }
        }
        save();
        src.sendSuccess(() -> Component.literal("Назначен: " + office.title + ". Должность сохранена в штабе армии."), false);
        return 1;
    }

    private static int createStaffFormation(CommandSourceStack src, int sourceArmyId, String kindName,
                                                  String unitType, int count, String requestId, String name) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        if (actionPersistenceBlocked || militaryLoadFailed) { src.sendFailure(Component.literal("Военные сохранения заблокированы до восстановления")); return 0; }
        MapData map = EditorManager.dataFor(player.serverLevel());
        if (map == null || map.titles == null || !ModList.get().isLoaded("wf_army")) {
            src.sendFailure(Component.literal("Стратегическая карта или модуль армий недоступны")); return 0;
        }
        syncArmyHierarchy();
        ArmyEngine engine = ArmyMod.armies(map);
        dev.worldforge.army.Army source = engine.army(sourceArmyId);
        ArmyRef sourceRef = armyRef(map, sourceArmyId);
        if (source == null || sourceRef == null || source.realm == null || source.realm.isBlank()
                || !engine.war.authority.may(player.getUUID().toString(), player.hasPermissions(2),
                        source.realm, "army")) {
            src.sendFailure(Component.literal("Исходная армия не найдена или у вас нет права командовать ею"));
            return 0;
        }
        ArmyHierarchy.ArmyNode sourceNode = HIERARCHY.army(sourceRef);
        if (sourceNode != null && !player.getUUID().toString().equals(sourceNode.owner)) {
            src.sendFailure(Component.literal("Исходная армия закреплена за другим владельцем"));
            return 0;
        }
        if (sourceNode == null) {
            try {
                sourceNode = HIERARCHY.ensureArmy(sourceRef, source.name, player.getUUID().toString(), source.realm);
                HIERARCHY.defaultCorps(sourceRef);
            } catch (RuntimeException ownershipConflict) {
                src.sendFailure(Component.literal("Не удалось подтвердить владение исходной армией: "
                        + ownershipConflict.getMessage()));
                return 0;
            }
        }
        final dev.worldforge.army.Army.FormationKind kind;
        try { kind = dev.worldforge.army.Army.FormationKind.valueOf(kindName.toUpperCase(Locale.ROOT)); }
        catch (RuntimeException invalid) { src.sendFailure(Component.literal("Неизвестный тип соединения")); return 0; }
        try {
            if (!engine.types.containsKey(unitType)) throw new IllegalArgumentException("Неизвестный тип войск: " + unitType);
            if (count <= 0 || count > source.count(unitType))
                throw new IllegalArgumentException("В исходном соединении нет такого количества выбранных войск");
            dev.worldforge.army.Army formed = engine.separateFormationOnce(requestId, sourceArmyId,
                    source.realm, name, kind, Map.of(unitType, count));
            ArmyRef formedRef = armyRef(map, formed.id);
            ArmyHierarchy.ArmyNode node = HIERARCHY.ensureArmy(formedRef, formed.name,
                    player.getUUID().toString(), formed.realm);
            HIERARCHY.defaultCorps(node.ref);
            if (!saveDurably()) {
                src.sendFailure(Component.literal("Соединение создано в памяти, но общий checkpoint не подтверждён; новые приказы заблокированы"));
                return 0;
            }
            src.sendSuccess(() -> Component.literal("Создано соединение «" + formed.name + "» · "
                    + formationKindTitle(kind) + " · " + formed.men() + " бойцов · стратегическая метка добавлена"), false);
            return 1;
        } catch (RuntimeException failure) {
            src.sendFailure(Component.literal("Не удалось создать соединение: " + failure.getMessage()));
            return 0;
        }
    }

    private static String formationKindTitle(dev.worldforge.army.Army.FormationKind kind) {
        return switch (kind) {
            case SCOUT_PATROL -> "разведывательный дозор";
            case DETACHMENT -> "отдельный отряд";
            case BATTLE_GROUP -> "боевая группа";
            case CORPS -> "корпус";
            default -> "армия";
        };
    }

    private static int createStaffFormationComposition(CommandSourceStack src, int sourceArmyId,
                                                               String kindName, String requestId,
                                                               String compositionText, String name) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        if (actionPersistenceBlocked || militaryLoadFailed) { src.sendFailure(Component.literal("Военные сохранения заблокированы до восстановления")); return 0; }
        MapData map = EditorManager.dataFor(player.serverLevel());
        if (map == null || map.titles == null || !ModList.get().isLoaded("wf_army")) {
            src.sendFailure(Component.literal("Стратегическая карта или модуль армий недоступны")); return 0;
        }
        syncArmyHierarchy();
        ArmyEngine engine = ArmyMod.armies(map);
        dev.worldforge.army.Army source = engine.army(sourceArmyId);
        ArmyRef sourceRef = armyRef(map, sourceArmyId);
        if (source == null || sourceRef == null || source.realm == null || source.realm.isBlank()
                || !engine.war.authority.may(player.getUUID().toString(), player.hasPermissions(2),
                        source.realm, "army")) {
            src.sendFailure(Component.literal("Исходная армия не найдена или у вас нет права командовать ею"));
            return 0;
        }
        ArmyHierarchy.ArmyNode sourceNode = HIERARCHY.army(sourceRef);
        if (sourceNode != null && !player.getUUID().toString().equals(sourceNode.owner)) {
            src.sendFailure(Component.literal("Исходная армия закреплена за другим владельцем"));
            return 0;
        }
        if (sourceNode == null) {
            try {
                sourceNode = HIERARCHY.ensureArmy(sourceRef, source.name, player.getUUID().toString(), source.realm);
                HIERARCHY.defaultCorps(sourceRef);
            } catch (RuntimeException ownershipConflict) {
                src.sendFailure(Component.literal("Не удалось подтвердить владение исходной армией: "
                        + ownershipConflict.getMessage()));
                return 0;
            }
        }
        final dev.worldforge.army.Army.FormationKind kind;
        try { kind = dev.worldforge.army.Army.FormationKind.valueOf(kindName.toUpperCase(Locale.ROOT)); }
        catch (RuntimeException invalid) { src.sendFailure(Component.literal("Неизвестный тип соединения")); return 0; }
        try {
            Map<String, Integer> composition = new LinkedHashMap<>();
            int total = 0;
            for (String part : compositionText.split(",")) {
                String[] pair = part.split(":", 2);
                if (pair.length != 2 || !engine.types.containsKey(pair[0]))
                    throw new IllegalArgumentException("Состав задаётся как type:count,type:count; неизвестный тип " + part);
                int amount;
                try { amount = Integer.parseInt(pair[1]); }
                catch (NumberFormatException malformed) { throw new IllegalArgumentException("Некорректная численность в " + part); }
                if (amount <= 0 || amount > 100000 || composition.putIfAbsent(pair[0], amount) != null)
                    throw new IllegalArgumentException("Численность должна быть положительной, типы нельзя повторять");
                if (source.count(pair[0]) < amount)
                    throw new IllegalArgumentException("В исходном соединении не хватает " + engine.types.get(pair[0]).name);
                if (total > 100000 - amount) throw new IllegalArgumentException("Состав соединения превышает 100000 бойцов");
                total += amount;
            }
            if (composition.isEmpty() || composition.size() > 32)
                throw new IllegalArgumentException("Укажите от 1 до 32 типов войск");
            dev.worldforge.army.Army formed = engine.separateFormationOnce(requestId, sourceArmyId,
                    source.realm, name, kind, composition);
            ArmyRef formedRef = armyRef(map, formed.id);
            ArmyHierarchy.ArmyNode node = HIERARCHY.ensureArmy(formedRef, formed.name,
                    player.getUUID().toString(), formed.realm);
            HIERARCHY.defaultCorps(node.ref);
            if (!saveDurably()) {
                src.sendFailure(Component.literal("Соединение создано в памяти, но общий checkpoint не подтверждён; новые приказы заблокированы"));
                return 0;
            }
            src.sendSuccess(() -> Component.literal("Создано соединение «" + formed.name + "» · "
                    + formationKindTitle(kind) + " · " + formed.men() + " бойцов"), false);
            return 1;
        } catch (RuntimeException failure) {
            src.sendFailure(Component.literal("Не удалось создать соединение: " + failure.getMessage()));
            return 0;
        }
    }

    private static int createStaffOperation(CommandSourceStack src, int armyId, String operationId,
                                            String objectiveName, double x, double z) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyRef ref = armyRef(player.serverLevel(), armyId);
        ArmyHierarchy.ArmyNode army = ref == null ? null : HIERARCHY.army(ref);
        if (army == null || !player.getUUID().toString().equals(army.owner)) {
            src.sendFailure(Component.literal("Армия не найдена или нет прав")); return 0;
        }
        ArmyStaffLedger.Objective objective;
        try { objective = ArmyStaffLedger.Objective.valueOf(objectiveName.toUpperCase(java.util.Locale.ROOT)); }
        catch (RuntimeException invalid) { src.sendFailure(Component.literal("Неизвестная цель операции")); return 0; }
        ArmyStaffLedger.Operation operation = STAFF.createOperation(operationId, staffArmyKey(ref), army.owner,
                objective, x, z, staffWorldDay(src));
        if (operation == null) { src.sendFailure(Component.literal("Операция не создана: проверьте ID и координаты")); return 0; }
        save();
        src.sendSuccess(() -> Component.literal("Операция создана: " + operation.id + " · " + objective), false);
        return 1;
    }

    private static int assignStaffOperationSquad(CommandSourceStack src, String operationId, String squadId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyStaffLedger.Operation operation = STAFF.operation(operationId);
        Squads.Squad squad = SQUADS.get(squadId);
        if (operation == null || squad == null || !player.getUUID().toString().equals(operation.owner)
                || !operation.owner.equals(squad.owner)) {
            src.sendFailure(Component.literal("Операция или принадлежащий вам отряд не найдены")); return 0;
        }
        ArmyHierarchy.Corps corps = HIERARCHY.corpsForSquad(squadId);
        if (corps == null || !staffArmyKey(corps.armyRef).equals(operation.armyKey)) {
            src.sendFailure(Component.literal("Отряд должен состоять в этой армии")); return 0;
        }
        if (!operation.assign(squadId, squad.owner, staffWorldDay(src))) {
            src.sendFailure(Component.literal("Отряд нельзя добавить к завершённой операции или он уже назначен")); return 0;
        }
        save();
        src.sendSuccess(() -> Component.literal("Отряд включён в операцию " + operationId), false);
        return 1;
    }

    private static int transitionStaffOperation(CommandSourceStack src, String operationId, String phaseName) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyStaffLedger.Operation operation = STAFF.operation(operationId);
        if (operation == null || !player.getUUID().toString().equals(operation.owner)) {
            src.sendFailure(Component.literal("Операция не найдена или нет прав")); return 0;
        }
        ArmyStaffLedger.Phase phase;
        try { phase = ArmyStaffLedger.Phase.valueOf(phaseName.toUpperCase(java.util.Locale.ROOT)); }
        catch (RuntimeException invalid) { src.sendFailure(Component.literal("Неизвестная фаза операции")); return 0; }
        if (!operation.transition(phase, "Изменено через штаб", staffWorldDay(src), 1.0)) {
            src.sendFailure(Component.literal("Недопустимый переход фазы операции")); return 0;
        }
        save();
        src.sendSuccess(() -> Component.literal("Фаза операции: " + phase), false);
        return 1;
    }

    private static int staffOrder(CommandSourceStack src, String level, String id, String kind,
                                   double x, double z, boolean queue) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        syncArmyHierarchy();
        Squads.Order order;
        try { order = parseArmyOrder(kind, x, z); }
        catch (IllegalArgumentException ex) { src.sendFailure(Component.literal(ex.getMessage())); return 0; }
        ArmyHierarchy.DispatchStats stats;
        if ("army".equalsIgnoreCase(level)) {
            ArmyRef ref = armyRef(player.serverLevel(), Integer.parseInt(id));
            ArmyHierarchy.ArmyNode army = ref == null ? null : HIERARCHY.army(ref);
            if (army == null || !player.getUUID().toString().equals(army.owner)) {
                src.sendFailure(Component.literal("Армия не найдена или нет прав")); return 0;
            }
            for (String corpsId : army.corpsIds) {
                ArmyHierarchy.Corps corps = HIERARCHY.corps(corpsId);
                if (corps != null) for (String squadId : corps.squadIds) DELEGATION.reclaim(squadId);
            }
            stats = HIERARCHY.commandArmy(ref, SQUADS, order, queue, DELEGATION);
        } else if ("corps".equalsIgnoreCase(level)) {
            ArmyHierarchy.Corps corps = HIERARCHY.corps(id);
            ArmyHierarchy.ArmyNode army = corps == null ? null : HIERARCHY.army(corps.armyRef);
            if (army == null || !player.getUUID().toString().equals(army.owner)) {
                src.sendFailure(Component.literal("Корпус не найден или нет прав")); return 0;
            }
            for (String squadId : corps.squadIds) DELEGATION.reclaim(squadId);
            stats = HIERARCHY.commandCorps(id, SQUADS, order, queue, DELEGATION);
        } else if ("division".equalsIgnoreCase(level)) {
            ArmyHierarchy.Division division = ownedDivision(player, id);
            if (division == null) { src.sendFailure(Component.literal("Дивизия не найдена или нет прав")); return 0; }
            for (String squadId : division.squadIds) DELEGATION.reclaim(squadId);
            stats = HIERARCHY.commandDivision(id, SQUADS, order, queue, DELEGATION);
        } else {
            src.sendFailure(Component.literal("Неизвестный уровень штаба")); return 0;
        }
        save();
        src.sendSuccess(() -> Component.literal("Приказ штаба: передано " + stats.issued()
                + ", делегировано " + stats.delegated() + ", отсутствует " + stats.missing()), false);
        return stats.issued() + stats.delegated();
    }

    private static int showHierarchy(CommandSourceStack src, int armyId) {
        syncArmyHierarchy();
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        ArmyRef ref = armyRef(player.serverLevel(), armyId);
        ArmyHierarchy.ArmyNode army = ref == null ? null : HIERARCHY.army(ref);
        if (army == null || !army.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Армия не найдена или принадлежит другому игроку")); return 0;
        }
        src.sendSuccess(() -> Component.literal(HIERARCHY.viewJson(ref)), false);
        return 1;
    }

    /** Resolves a command-supplied global UUID (or legacy map-local ID) without leaking a raw Character reference. */
    private static PersonBinding acquireInRegistry(CharacterRegistry registry, String characterId) {
        if (registry == null || characterId == null || characterId.isBlank()) return null;
        var lease = registry.access().acquireGlobal(characterId);
        if (lease == null) lease = registry.access().acquire(characterId);
        if (lease == null) return null;
        Character person = lease.get();
        if (!person.alive) {
            lease.close();
            return null;
        }
        return new PersonBinding(registry, lease);
    }

    private static PersonBinding findArmyCharacter(ArmyHierarchy.ArmyNode army, String characterId) {
        if (!ModList.get().isLoaded("wf_people") || army == null) return null;
        for (MapData map : WorldForgeMod.loadedMaps().values()) {
            if (!map.name.equals(army.ref.mapId()) || map.titles == null
                    || !army.realm.isBlank() && !map.titles.realms.containsKey(army.realm)) continue;
            PersonBinding candidate = acquireInRegistry(PeopleMod.registry(map), characterId);
            if (candidate != null) return candidate;
        }
        return null;
    }

    private static PersonBinding findRealmCharacter(String realmId, String characterId) {
        if (!ModList.get().isLoaded("wf_people") || realmId == null || realmId.isBlank()) return null;
        PersonBinding match = null;
        for (MapData map : WorldForgeMod.loadedMaps().values()) {
            if (map.titles == null || !map.titles.realms.containsKey(realmId)) continue;
            PersonBinding candidate = acquireInRegistry(PeopleMod.registry(map), characterId);
            if (candidate == null) continue;
            if (match != null) {
                // Legacy map-local IDs can collide between maps that reuse a realm ID.
                // Fail closed rather than appointing a different canonical person.
                candidate.close();
                match.close();
                return null;
            }
            match = candidate;
        }
        return match;
    }

    private static int appointArmyCommander(CommandSourceStack src, int armyId, String characterId) {
        return executeMilitaryCommand(src, "military.appoint_army_commander", Integer.toString(armyId), characterId, () -> appointArmyCommanderDirect(src, armyId, characterId));
    }

    private static int appointArmyCommanderDirect(CommandSourceStack src, int armyId, String characterId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        syncArmyHierarchy();
        ArmyRef ref = armyRef(player.serverLevel(), armyId);
        ArmyHierarchy.ArmyNode army = ref == null ? null : HIERARCHY.army(ref);
        if (army == null || !army.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Армия не найдена или принадлежит другому игроку")); return 0;
        }
        try (PersonBinding binding = findArmyCharacter(army, characterId)) {
            if (binding == null) {
                src.sendFailure(Component.literal("Живой Character из государства армии не найден или нет прав")); return 0;
            }
            Character character = binding.character();
            String commanderGlobalId = character.globalId;
            if (!HIERARCHY.appointArmyCommander(ref, commanderGlobalId)) {
                src.sendFailure(Component.literal("Не удалось назначить командующего")); return 0;
            }
            ArmyLink.Found strategic = ArmyLink.find(armyId, army.realm, army.ref.mapId());
            if (strategic != null) strategic.army().commander = commanderGlobalId;
            save();
            String commanderName = character.name;
            src.sendSuccess(() -> Component.literal("Командующий армией «" + army.name + "»: " + commanderName), false);
            return 1;
        }
    }

    private static int appointCorpsCommander(CommandSourceStack src, String corpsId, String characterId) {
        return executeMilitaryCommand(src, "military.appoint_corps_commander", corpsId, characterId, () -> appointCorpsCommanderDirect(src, corpsId, characterId));
    }

    private static int appointCorpsCommanderDirect(CommandSourceStack src, String corpsId, String characterId) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        syncArmyHierarchy();
        ArmyHierarchy.Corps corps = HIERARCHY.corps(corpsId);
        ArmyHierarchy.ArmyNode army = corps == null ? null : HIERARCHY.army(corps.armyRef);
        if (corps == null || army == null || !army.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Живой Character из государства армии не найден или нет прав")); return 0;
        }
        try (PersonBinding binding = findArmyCharacter(army, characterId)) {
            if (binding == null) {
                src.sendFailure(Component.literal("Живой Character из государства армии не найден или нет прав")); return 0;
            }
            Character character = binding.character();
            if (!HIERARCHY.appointCorpsCommander(corpsId, character.globalId)) {
                src.sendFailure(Component.literal("Не удалось назначить командира корпуса")); return 0;
            }
            save();
            String commanderName = character.name;
            src.sendSuccess(() -> Component.literal("Командир корпуса «" + corps.name + "»: " + commanderName), false);
            return 1;
        }
    }

    /** Appoints a living canonical wf-people Character who is physically present in the squad. */
    private static int appointCommander(CommandSourceStack src, String squadId, String characterId, boolean hero, int rank) {
        return executeMilitaryCommand(src, "military.appoint_squad_commander", squadId, characterId + "|" + hero + "|" + rank, () -> appointCommanderDirect(src, squadId, characterId, hero, rank));
    }

    private static int configureSquadAi(CommandSourceStack src, String squadId, String mode, double leash, int skill) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        Squads.Squad squad = SQUADS.get(squadId);
        if (squad == null || squad.transientSelection
                || (!squad.owner.equals(player.getUUID().toString()) && !may(player))) {
            src.sendFailure(Component.literal("Постоянный отряд не найден или у вас нет полномочий"));
            return 0;
        }
        String selected = mode == null ? "" : mode.trim().toLowerCase(java.util.Locale.ROOT);
        if ("off".equals(selected) || "player".equals(selected)) {
            DELEGATION.reclaim(squadId);
            save();
            src.sendSuccess(() -> Component.literal("Отряд «" + squad.name + "» снова под прямым управлением игрока"), false);
            return 1;
        }
        if (!"delegated".equals(selected) && !"autonomous".equals(selected)) {
            src.sendFailure(Component.literal("Режим: delegated, autonomous или off"));
            return 0;
        }
        if (squad.leaderCharacterId.isBlank()) {
            src.sendFailure(Component.literal("Сначала назначьте постоянного командира отряда через /wftroops appoint"));
            return 0;
        }
        if (!DELEGATION.assign(squadId,
                "autonomous".equals(selected) ? CommandDelegation.Mode.AUTONOMOUS : CommandDelegation.Mode.DELEGATED,
                squad.leaderCharacterId, "defend-and-engage", leash, true, false, true, skill)) {
            src.sendFailure(Component.literal("Не удалось назначить тактическое управление"));
            return 0;
        }
        save();
        src.sendSuccess(() -> Component.literal("ИИ-командир активирован: «" + squad.name
                + "» · режим " + selected + " · радиус " + (int) leash
                + " · атака/оборона/отступление · преследование запрещено"), false);
        return 1;
    }

    private static int appointCommanderDirect(CommandSourceStack src, String squadId, String characterId, boolean hero, int rank) {
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }
        Squads.Squad squad = SQUADS.get(squadId);
        if (squad == null || !squad.owner.equals(player.getUUID().toString())) {
            src.sendFailure(Component.literal("Отряд не найден или принадлежит другому игроку"));
            return 0;
        }
        if (!ModList.get().isLoaded("wf_people")) {
            src.sendFailure(Component.literal("Для назначения командира требуется wf_people"));
            return 0;
        }
        if (squad.realm.isEmpty()) {
            src.sendFailure(Component.literal("У отряда не определено государство/регион для разрешения Character ID"));
            return 0;
        }
        try (PersonBinding binding = findRealmCharacter(squad.realm, characterId)) {
            if (binding == null) {
                src.sendFailure(Component.literal("Живой персонаж с таким Character ID не найден"));
                return 0;
            }
            Character person = binding.character();
            String personGlobalId = person.globalId;
            boolean member = false;
            for (String unitId : squad.members) {
                TroopEntity troop = LIVE.get(unitId);
                if (troop != null && personGlobalId.equals(troop.characterId)) { member = true; break; }
            }
            if (!member) {
                src.sendFailure(Component.literal("Персонаж должен состоять в этом отряде"));
                return 0;
            }
            if (hero && !PopulationSimulation.hasDuty(person, Duty.HERO)) {
                src.sendFailure(Component.literal("Герой должен иметь роль HERO в общей симуляции населения"));
                return 0;
            }
            if (!SQUADS.appointLeader(squadId, personGlobalId, hero, rank)) {
                src.sendFailure(Component.literal("Не удалось назначить командира"));
                return 0;
            }
            String appointedName = person.name;
            src.sendSuccess(() -> Component.literal("Командир отряда «" + squad.name + "»: " + appointedName
                    + (hero ? " (герой)" : "") + ", навык лидерства " + rank), false);
            save();
            return 1;
        }
    }

    /**
     * Creative deployment is deliberately independent from settlement economy:
     * no barracks, instructor, stock or treasury are required. Squads remain capped
     * at MAX_SIZE, so large creative requests are split into valid independent groups.
     */
    private static int raiseCreative(ServerPlayer player, TroopDefs.Unit unit, int amount) {
        if (amount < 1 || amount > 1000) {
            player.displayClientMessage(Component.literal("Творческий призыв: допустимо от 1 до 1000 бойцов за один заказ."), true);
            return 0;
        }
        ServerLevel level = player.serverLevel();
        String owner = player.getUUID().toString();
        List<TroopEntity> prepared = new ArrayList<>(amount);
        List<List<TroopEntity>> groups = new ArrayList<>();
        for (int offset = 0; offset < amount; offset += Squads.MAX_SIZE) {
            int count = Math.min(Squads.MAX_SIZE, amount - offset);
            int groupIndex = groups.size();
            double angle = groupIndex * 2.399963229728653;
            double radius = groupIndex == 0 ? 0.0 : 4.0 + Math.sqrt(groupIndex) * 2.0;
            double centerX = player.getX() + Math.cos(angle) * radius;
            double centerZ = player.getZ() + Math.sin(angle) * radius;
            List<Formations.Slot> slots = Formations.slots(Formations.Type.BLOCK, count, 1.6);
            List<double[]> positions = Formations.place(slots, centerX, centerZ, player.getYRot() + 180);
            List<TroopEntity> group = new ArrayList<>(count);
            for (int i = 0; i < count; i++) {
                TroopEntity troop = TROOP.get().create(level);
                if (troop == null) {
                    for (TroopEntity existing : prepared) existing.discard();
                    player.displayClientMessage(Component.literal("Не удалось подготовить весь отряд; создание отменено."), true);
                    return 0;
                }
                double x = positions.get(i)[0], z = positions.get(i)[1];
                int bx = (int)Math.floor(x), bz = (int)Math.floor(z);
                if (!isChunkLoaded(level, new BlockPos(bx, level.getMinBuildHeight(), bz))) {
                    for (TroopEntity existing : prepared) existing.discard();
                    troop.discard();
                    player.displayClientMessage(Component.literal("Творческий призыв остановлен: область появления не загружена."), true);
                    return 0;
                }
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, bx, bz);
                troop.moveTo(x, y, z, player.getYRot(), 0);
                troop.setup(unit, owner);
                troop.realm = "";
                troop.deferCharacterBinding = false;
                group.add(troop);
                prepared.add(troop);
            }
            groups.add(group);
        }
        for (TroopEntity troop : prepared) {
            if (!level.addFreshEntity(troop)) {
                for (TroopEntity spawned : prepared) spawned.discard();
                player.displayClientMessage(Component.literal("Мир отклонил создание; все подготовленные бойцы удалены."), true);
                return 0;
            }
        }
        for (List<TroopEntity> group : groups) {
            List<String> ids = group.stream().map(troop -> troop.getUUID().toString()).toList();
            Squads.Squad squad = SQUADS.create(owner, null, ids);
            squad.cx = group.get(0).getX();
            squad.cz = group.get(0).getZ();
            for (TroopEntity troop : group) troop.setSquadId(squad.id);
        }
        player.displayClientMessage(Component.literal("Творческий призыв: " + amount + " × " + unit.name()
                + ". Создано отрядов: " + groups.size() + "; здания и ресурсы не требуются."), false);
        return amount;
    }

    /** Наём только из завершённого и укомплектованного профильного здания; списывает снабжение поселения и золото игрока/казны. */
    /**
     * Creates one durable strategic army from a batch composition. Each roster entry uses
     * ArmyEngine's replay-safe recruitment transaction; all entries coalesce at the same
     * capital into one map-visible army marker.
     */
    private static int formStrategicArmy(CommandSourceStack source, String rawName, String requestId,
                                         String rawComposition) {
        String actor = source.getEntity() instanceof ServerPlayer player
                ? player.getUUID().toString() : source.getTextName();
        if (requestId == null || !requestId.matches("[A-Fa-f0-9-]{32,36}")) {
            source.sendFailure(Component.literal("Некорректный идентификатор формирования армии"));
            return 0;
        }
        return executeMilitaryCommand(source, "military.form_army", actor,
                rawName + "|" + rawComposition, "army-form:" + requestId,
                () -> formStrategicArmyDirect(source, rawName, requestId, rawComposition));
    }

    private static int formStrategicArmyDirect(CommandSourceStack source, String rawName,
                                               String requestId, String rawComposition) {
        ServerPlayer player;
        try { player = source.getPlayerOrException(); }
        catch (Exception ex) { source.sendFailure(Component.literal("Только для игрока")); return 0; }
        MapData map = EditorManager.dataFor(player.serverLevel());
        if (map == null || map.titles == null || !ModList.get().isLoaded("wf_army")) {
            source.sendFailure(Component.literal("Стратегическая карта или wf_army недоступны"));
            return 0;
        }
        if (rawName == null || rawName.isBlank() || rawName.length() > 48
                || !rawName.matches("[A-Za-zА-Яа-яЁё0-9_-]{1,48}")) {
            source.sendFailure(Component.literal("Название армии: 1–48 букв, цифр, дефисов или подчёркиваний"));
            return 0;
        }
        String realm = playerRealm(source, map);
        if (realm.isBlank()) {
            source.sendFailure(Component.literal("Вы должны находиться на территории государства, чтобы сформировать его армию"));
            return 0;
        }
        ArmyEngine engine = ArmyMod.armies(map);
        if (!engine.war.authority.may(player.getUUID().toString(), player.hasPermissions(2), realm, "army")) {
            source.sendFailure(Component.literal("Нет полномочий формировать армию этого государства"));
            return 0;
        }
        Map<String, Integer> composition = new LinkedHashMap<>();
        try {
            if (rawComposition == null || rawComposition.isBlank() || rawComposition.length() > 512)
                throw new IllegalArgumentException("Пустой или слишком большой состав армии");
            for (String token : rawComposition.split(",")) {
                String[] pair = token.trim().split(":", 2);
                if (pair.length != 2 || !pair[0].matches("[a-z0-9_.:-]{1,64}"))
                    throw new IllegalArgumentException("Формат состава: spear:200,archer:100");
                int count = Integer.parseInt(pair[1]);
                if (count <= 0 || count > 1_000_000 || !engine.types.containsKey(pair[0]))
                    throw new IllegalArgumentException("Неизвестный тип или недопустимая численность: " + pair[0]);
                if (composition.putIfAbsent(pair[0], count) != null)
                    throw new IllegalArgumentException("Тип войск указан дважды: " + pair[0]);
            }
            if (composition.isEmpty() || composition.size() > 12)
                throw new IllegalArgumentException("В армии должно быть от 1 до 12 типов войск");

            // Creative army authoring is a scenario/editor workflow, not a paid
            // recruitment transaction. It still uses the canonical ArmyEngine roster,
            // realm ownership, hierarchy and persisted strategic marker.
            if (player.isCreative()) {
                long scenarioMen = composition.values().stream().mapToLong(Integer::longValue).sum();
                if (scenarioMen <= 0 || scenarioMen > 100_000)
                    throw new IllegalArgumentException("Творческая армия должна содержать не более 100000 бойцов");
                int capital = engine.capital(realm);
                if (capital <= 0) throw new IllegalArgumentException("У государства нет столицы для размещения армии");
                String scenarioName = rawName.trim().replace('_', ' ');
                dev.worldforge.army.Army formed = engine.createScenarioArmy(
                        realm, capital, scenarioName, composition);
                ArmyRef ref = armyRef(map, formed.id);
                if (ref == null) throw new IllegalStateException("Не удалось определить устойчивую ссылку армии");
                HIERARCHY.ensureArmy(ref, formed.name, player.getUUID().toString(), realm);
                HIERARCHY.defaultCorps(ref);
                if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить творческую армию и её иерархию");
                source.sendSuccess(() -> Component.literal("Создано стратегическое соединение «" + formed.name
                        + "» · #" + formed.id + " · " + formed.men() + " бойцов · "
                        + engine.title(formed.location) + " · корпус назначен."), false);
                return 1;
            }

            long totalMen = 0;
            double totalGold = 0;
            long levyMen = 0;
            for (var entry : composition.entrySet()) {
                dev.worldforge.army.UnitType unit = engine.types.get(entry.getKey());
                totalMen = Math.addExact(totalMen, entry.getValue());
                totalGold += engine.cost(entry.getKey(), entry.getValue(), false);
                if (unit.levy) levyMen = Math.addExact(levyMen, entry.getValue());
            }
            if (totalMen <= 0 || totalMen > 1_000_000)
                throw new IllegalArgumentException("Общая численность армии должна быть не более 1 000 000");
            if (engine.capital(realm) <= 0)
                throw new IllegalArgumentException("У государства нет столицы для размещения армии");
            if (engine.pool(realm) + 1e-9 < levyMen)
                throw new IllegalArgumentException("Недостаточно запаса людей: нужно " + levyMen);
            if (engine.gold(realm) + 1e-9 < totalGold)
                throw new IllegalArgumentException("Недостаточно золота: нужно " + Math.ceil(totalGold));

            String normalizedName = rawName.trim().replace('_', ' ');
            String base = UUID.nameUUIDFromBytes((player.getUUID() + ":" + requestId.trim().toLowerCase(Locale.ROOT)
                    + ":" + normalizedName + ":" + rawComposition).getBytes(StandardCharsets.UTF_8)).toString();
            Map<String, String> recruitmentOperations = new LinkedHashMap<>();
            for (var entry : composition.entrySet()) {
                String recruitmentRequestId = UUID.nameUUIDFromBytes((base + ":" + entry.getKey())
                        .getBytes(StandardCharsets.UTF_8)).toString();
                recruitmentOperations.put(entry.getKey(),
                        engine.stageRecruitment(recruitmentRequestId, "raise", realm, entry.getKey(), entry.getValue()));
            }
            // Persist every recruitment intent before any roster or treasury mutation.
            if (!ArmyMod.persistNow(source.getServer()))
                throw new IllegalStateException("Не удалось сохранить намерения набора армии");
            dev.worldforge.army.Army sourceArmy = null;
            for (String operationId : recruitmentOperations.values())
                sourceArmy = engine.completePendingRecruitment(operationId);
            if (sourceArmy == null || !ArmyMod.persistNow(source.getServer()))
                throw new IllegalStateException("Не удалось сохранить набранный состав армии");
            dev.worldforge.army.Army formed = engine.separateCompositionOnce(base + ":formation",
                    sourceArmy.id, realm, normalizedName, composition);
            final dev.worldforge.army.Army army = formed;
            ArmyRef ref = armyRef(map, formed.id);
            if (ref == null) throw new IllegalStateException("Не удалось определить устойчивую ссылку армии");
            ArmyHierarchy.ArmyNode hierarchyArmy = HIERARCHY.ensureArmy(ref, formed.name,
                    player.getUUID().toString(), realm);
            HIERARCHY.defaultCorps(ref);
            if (!saveDurably()) throw new IllegalStateException("Не удалось сохранить армейскую иерархию");
            source.sendSuccess(() -> Component.literal("Сформирована армия «" + formed.name + "» · #"
                    + formed.id + " · " + formed.men() + " бойцов · " + engine.title(formed.location)
                    + " · корпус назначен. Модель армии отображается на стратегической карте."), false);
            return 1;
        } catch (RuntimeException failure) {
            source.sendFailure(Component.literal("Не удалось сформировать армию: " + failure.getMessage()));
            return 0;
        }
    }

    private static int raise(CommandSourceStack src, String type, int n, String realm) {
        return executeMilitaryCommand(src, "military.raise", type, n + "|" + realm, () -> raiseDirect(src, type, n, realm));
    }

    private static int raiseDirect(CommandSourceStack src, String type, int n, String realm) {
        ServerPlayer p;
        try { p = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }

        TroopDefs.Unit unit = DEFS.units.get(type);
        if (unit == null) { src.sendFailure(Component.literal("Нет такого типа: " + type)); return 0; }
        if (p.isCreative()) return raiseCreative(p, unit, n);
        if (n > Squads.MAX_SIZE) {
            src.sendFailure(Component.literal("В обычном режиме за один заказ можно нанять не более " + Squads.MAX_SIZE + " бойцов."));
            return 0;
        }
        if (!ModList.get().isLoaded("wf_settle")) {
            src.sendFailure(Component.literal("Для найма требуется wf_settle и построенное военное здание."));
            return 0;
        }

        String owner = p.getUUID().toString();
        ServerLevel level = p.serverLevel();
        String requiredBuilding = DEFS.recruitmentBuilding(unit);
        dev.worldforge.settle.mc.SettleMod.RecruitmentSite site =
                dev.worldforge.settle.mc.SettleMod.recruitmentSite(level, owner, requiredBuilding, p.getX(), p.getZ());
        if (site == null) {
            src.sendFailure(Component.literal("Нет доступного готового здания «" + requiredBuilding
                    + "» с назначенным военным инструктором в радиусе 128 блоков."));
            return 0;
        }

        Map<String, Integer> totalSupply = new LinkedHashMap<>();
        for (var entry : DEFS.recruitmentCost(unit).entrySet()) {
            long total = (long) entry.getValue() * n;
            if (total > Integer.MAX_VALUE) { src.sendFailure(Component.literal("Слишком большой заказ")); return 0; }
            totalSupply.put(entry.getKey(), (int) total);
        }
        if (!site.colony().s.canPay(totalSupply)) {
            src.sendFailure(Component.literal("В поселении «" + site.colony().s.name
                    + "» не хватает материалов и припасов для найма: " + totalSupply));
            return 0;
        }

        int goldCost = Math.multiplyExact(unit.cost(), n);
        if (realm.isEmpty() && !p.isCreative()) {
            int have = 0;
            for (var stack : p.getInventory().items) if (stack.is(Items.GOLD_NUGGET)) have += stack.getCount();
            if (have < goldCost) {
                src.sendFailure(Component.literal("Нужно " + goldCost + " золотых самородков, есть " + have));
                return 0;
            }
        }

        List<Formations.Slot> slots = Formations.slots(Formations.Type.BLOCK, n, 1.6);
        List<double[]> positions = Formations.place(slots, site.spawn().getX() + 0.5, site.spawn().getZ() + 0.5, p.getYRot() + 180);
        List<TroopEntity> recruits = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            TroopEntity troop = TROOP.get().create(level);
            if (troop == null) {
                src.sendFailure(Component.literal("Не удалось подготовить всех новобранцев; ресурсы не списаны."));
                return 0;
            }
            int x = (int) Math.floor(positions.get(i)[0]), z = (int) Math.floor(positions.get(i)[1]);
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
            troop.moveTo(positions.get(i)[0], y, positions.get(i)[1], p.getYRot(), 0);
            troop.setup(unit, owner);
            troop.realm = realm.isEmpty() ? dev.worldforge.settle.mc.SettleMod.realmOf(site.colony()) : realm;
            troop.deferCharacterBinding = true;
            recruits.add(troop);
        }

        List<String> ids = new ArrayList<>();
        for (TroopEntity troop : recruits) ids.add(troop.getUUID().toString());
        Squads.Squad squad = SQUADS.create(owner, null, ids);
        squad.realm = recruits.get(0).realm;
        squad.cx = site.spawn().getX();
        squad.cz = site.spawn().getZ();
        for (TroopEntity troop : recruits) {
            troop.setSquadId(squad.id);
            if (!level.addFreshEntity(troop)) {
                discardPrepared(recruits);
                src.sendFailure(Component.literal("Мир отклонил создание новобранцев; платежи не списаны."));
                return 0;
            }
        }
        if (!dev.worldforge.settle.mc.SettleMod.payRecruitment(site, totalSupply)) {
            discardPrepared(recruits);
            src.sendFailure(Component.literal("Склад изменился во время найма; отряд удалён, ресурсы не списаны."));
            return 0;
        }
        if (!realm.isEmpty() && !TreasuryApi.spend(realm, goldCost, "Наём: " + unit.name())) {
            dev.worldforge.settle.mc.SettleMod.refundRecruitment(site, totalSupply);
            discardPrepared(recruits);
            src.sendFailure(Component.literal("В казне " + realm + " не хватает золота: нужно " + goldCost));
            return 0;
        }
        if (realm.isEmpty() && !p.isCreative()) {
            int left = goldCost;
            for (var stack : p.getInventory().items) if (left > 0 && stack.is(Items.GOLD_NUGGET)) {
                int take = Math.min(left, stack.getCount());
                stack.shrink(take);
                left -= take;
            }
        }
        for (TroopEntity troop : recruits) { troop.deferCharacterBinding = false; syncPerson(troop); }
        src.sendSuccess(() -> Component.literal("Из «" + site.building().def.name + "» выпущен отряд «"
                + squad.name + "»: " + recruits.size() + " × " + unit.name() + "; золото "
                + goldCost + ", снабжение " + totalSupply), false);
        return recruits.size();
    }

    /** Durable strategic deployment. Roster, settlement stock, squads, physical UUIDs and Characters share one replayable operation. */
    private static int muster(CommandSourceStack src, int armyId, int n) {
        String actor = src.getEntity() instanceof ServerPlayer player
                ? player.getUUID().toString() : src.getTextName();
        String stableRequest = actor + ":" + src.getServer().getTickCount()
                + ":military.muster:" + armyId + ":" + n;
        String operationId = UUID.nameUUIDFromBytes(stableRequest.getBytes(StandardCharsets.UTF_8)).toString();
        return executeMilitaryCommand(src, "military.muster", Integer.toString(armyId), Integer.toString(n),
                () -> musterDirect(src, armyId, n, operationId));
    }

    private static int musterDirect(CommandSourceStack src, int armyId, int n, String operationId) {
        if (!ModList.get().isLoaded("wf_army") || !ModList.get().isLoaded("wf_settle")) {
            src.sendFailure(Component.literal("Для призыва нужны wf_army и wf_settle."));
            return 0;
        }
        ServerPlayer player;
        try { player = src.getPlayerOrException(); }
        catch (Exception ex) { src.sendFailure(Component.literal("Только для игрока")); return 0; }

        MilitaryMusterLedger.Operation existing = MUSTERS.get(operationId);
        if (existing != null) {
            boolean complete = processMusterOperation(operationId);
            if (complete) src.sendSuccess(() -> Component.literal(
                    "Операция призыва " + operationId.substring(0, 8) + " восстановлена и завершена."), false);
            else src.sendFailure(Component.literal(
                    "Операция призыва сохранена и будет продолжена автоматически после загрузки нужных областей мира."));
            return 1; // the durable operation, not the command connection, owns subsequent recovery
        }

        MapData currentMap = EditorManager.dataFor(player.serverLevel());
        if (currentMap == null || WorldForgeMod.worldId() == null) {
            src.sendFailure(Component.literal("Не удалось определить WorldId и карту стратегической армии."));
            return 0;
        }
        ArmyLink.Found found = ArmyLink.findOnMap(armyId, currentMap.name);
        if (found == null || found.army().realm == null || found.army().realm.isBlank()) {
            src.sendFailure(Component.literal("Армия не найдена на текущей карте или у неё не определено государство."));
            return 0;
        }
        String worldId = WorldForgeMod.worldId().toString();
        if (MUSTERS.hasPendingArmy(worldId, currentMap.name, armyId)) {
            src.sendFailure(Component.literal("У этой армии уже есть незавершённая операция мобилизации."));
            return 0;
        }

        Muster.Plan plan = Muster.plan(found.army().units, n, DEFS.armyTypes());
        if (plan.total() == 0) {
            src.sendFailure(Component.literal("В армии недостаточно людей для призыва; на одного солдата нужно "
                    + Muster.SCALE + " человек."));
            return 0;
        }

        String owner = player.getUUID().toString();
        ServerLevel level = player.serverLevel();
        Map<String, dev.worldforge.settle.mc.SettleMod.RecruitmentSite> sites = new LinkedHashMap<>();
        Map<String, Map<String, Integer>> stockByColony = new TreeMap<>();
        List<MilitaryMusterLedger.SquadPlan> squadPlans = new ArrayList<>();
        List<MilitaryMusterLedger.Spawn> spawnPlans = new ArrayList<>();
        int squadIndex = 0;
        int entityIndex = 0;

        for (Map.Entry<String, Integer> entry : plan.soldiers().entrySet()) {
            TroopDefs.Unit unit = DEFS.units.get(entry.getKey());
            if (unit == null) {
                src.sendFailure(Component.literal("В army_map указан неизвестный тип войска: " + entry.getKey()));
                return 0;
            }
            String buildingId = DEFS.recruitmentBuilding(unit);
            var site = sites.computeIfAbsent(buildingId, id ->
                    dev.worldforge.settle.mc.SettleMod.recruitmentSite(level, owner, id, player.getX(), player.getZ()));
            if (site == null) {
                src.sendFailure(Component.literal("Для призыва «" + unit.name() + "» требуется готовое здание «"
                        + buildingId + "» с инструктором в радиусе 128 блоков."));
                return 0;
            }

            Map<String, Integer> colonyCost = stockByColony.computeIfAbsent(
                    site.colony().s.id, ignored -> new TreeMap<>());
            for (Map.Entry<String, Integer> resource : DEFS.recruitmentCost(unit).entrySet()) {
                long amount = (long) resource.getValue() * entry.getValue();
                if (amount <= 0 || amount > Integer.MAX_VALUE) {
                    src.sendFailure(Component.literal("Некорректная стоимость снабжения для " + unit.name()));
                    return 0;
                }
                colonyCost.merge(resource.getKey(), (int) amount, (left, right) -> {
                    long total = (long) left + right;
                    if (total > Integer.MAX_VALUE) throw new IllegalArgumentException("Recruitment stock total overflow");
                    return (int) total;
                });
            }

            String squadId = "muster-" + operationId.replace("-", "") + "-" + squadIndex++;
            List<Muster.Soldier> sourceAllocations = plan.allocations().stream()
                    .filter(allocation -> allocation.troopUnitId().equals(unit.id())).toList();
            if (sourceAllocations.size() != entry.getValue()) {
                src.sendFailure(Component.literal("План призыва потерял соответствие стратегического типа для " + unit.id()));
                return 0;
            }
            List<String> memberIds = new ArrayList<>();
            List<Formations.Slot> slots = Formations.slots(Formations.Type.BLOCK, entry.getValue(), 1.6);
            List<double[]> positions = Formations.place(slots, site.spawn().getX() + 0.5,
                    site.spawn().getZ() + 0.5, player.getYRot() + 180);
            for (int i = 0; i < sourceAllocations.size(); i++) {
                Muster.Soldier allocation = sourceAllocations.get(i);
                UUID entityUuid = UUID.nameUUIDFromBytes((operationId + ":troop:" + entityIndex++)
                        .getBytes(StandardCharsets.UTF_8));
                String entityId = entityUuid.toString();
                memberIds.add(entityId);
                double x = positions.get(i)[0], z = positions.get(i)[1];
                int blockX = (int) Math.floor(x), blockZ = (int) Math.floor(z);
                int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, blockX, blockZ);
                spawnPlans.add(new MilitaryMusterLedger.Spawn(entityId, unit.id(), allocation.armyUnitId(), squadId,
                        level.dimension().location().toString(), x, y, z,
                        player.getYRot(), ""));
            }
            squadPlans.add(new MilitaryMusterLedger.SquadPlan(squadId, unit.name(), owner,
                    found.army().realm, site.spawn().getX(), site.spawn().getZ(), memberIds));
        }

        List<MilitaryMusterLedger.StockDebit> stockDebits = new ArrayList<>();
        int stockIndex = 0;
        for (Map.Entry<String, Map<String, Integer>> entry : stockByColony.entrySet()) {
            var colony = dev.worldforge.settle.mc.SettleMod.COLONIES.get(entry.getKey());
            if (colony == null || colony.s == null || !colony.s.canPay(entry.getValue())) {
                src.sendFailure(Component.literal("В поселении «" + entry.getKey()
                        + "» не хватает материалов и припасов для мобилизации: " + entry.getValue()));
                return 0;
            }
            String receipt = "muster-stock-" + operationId.replace("-", "") + "-" + stockIndex++;
            stockDebits.add(new MilitaryMusterLedger.StockDebit(entry.getKey(), receipt, entry.getValue()));
        }

        Map<String, Integer> manpowerDelta = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : plan.menTaken().entrySet())
            manpowerDelta.put(entry.getKey(), -entry.getValue());
        MilitaryMusterLedger.Operation operation = new MilitaryMusterLedger.Operation(
                operationId, worldId, currentMap.name, armyId, found.army().realm, owner,
                manpowerDelta, stockDebits, squadPlans, spawnPlans, MilitaryMusterLedger.Phase.PREPARED);
        try {
            MUSTERS.stage(operation);
        } catch (RuntimeException ex) {
            src.sendFailure(Component.literal("План мобилизации отклонён: " + ex.getMessage()));
            return 0;
        }
        if (!saveDurably()) {
            actionPersistenceBlocked = true;
            src.sendFailure(Component.literal("Не удалось сохранить намерение мобилизации; ресурсы и армия не изменены."));
            return 0;
        }

        boolean complete = processMusterOperation(operationId);
        int recruited = plan.total();
        if (complete) {
            src.sendSuccess(() -> Component.literal("Мобилизация завершена: " + recruited
                    + " физических солдат; стратегическая численность и склады списаны один раз."), false);
        } else {
            src.sendFailure(Component.literal("Операция мобилизации надёжно зарегистрирована. Развёртывание будет продолжено автоматически; повторно ресурсы и численность не списываются."));
        }
        return 1;
    }

    /** Выжившие призванные солдаты игрока возвращаются в свои армии; павшие потеряны. */
    private static int returnToArmy(CommandSourceStack src) {
        return executeMilitaryCommand(src, "military.return_to_army", src.getEntity() instanceof ServerPlayer player ? player.getUUID().toString() : "console", "return", () -> returnToArmyDirect(src));
    }

    private static int returnToArmyDirect(CommandSourceStack src) {
        ServerPlayer p;
        try {
            p = src.getPlayerOrException();
        } catch (Exception ex) {
            src.sendFailure(Component.literal("Только для игрока"));
            return 0;
        }
        if (!ModList.get().isLoaded("wf_army")) { src.sendFailure(Component.literal("Нужен мод wf_army")); return 0; }

        record ArmyReturnKey(int armyId, String realm, String mapId) {}
        Map<ArmyReturnKey, List<TroopEntity>> byArmy = new TreeMap<>(
                Comparator.comparing(ArmyReturnKey::mapId).thenComparing(ArmyReturnKey::realm)
                        .thenComparingInt(ArmyReturnKey::armyId));
        for (TroopEntity troop : LIVE.values()) {
            if (!troop.isAlive() || troop.armyId <= 0 || !troop.ownerId().equals(p.getUUID().toString())
                    || !(troop.level() instanceof ServerLevel troopLevel)) continue;
            MapData map = EditorManager.dataFor(troopLevel);
            if (map == null) continue;
            String realm = troop.realm == null ? "" : troop.realm;
            byArmy.computeIfAbsent(new ArmyReturnKey(troop.armyId, realm, map.name), ignored -> new ArrayList<>()).add(troop);
        }

        // Commit every strategic roster credit before releasing any physical soldier.
        List<TroopEntity> stagedReturns = new ArrayList<>();
        for (Map.Entry<ArmyReturnKey, List<TroopEntity>> entry : byArmy.entrySet()) {
            ArmyReturnKey key = entry.getKey();
            ArmyLink.Found found = ArmyLink.find(key.armyId(), key.realm(), key.mapId());
            if (found == null) continue; // missing/ambiguous map-local army: soldiers remain physical and playable
            try {
                ArmyLink.stageReturn(found, entry.getValue(), DEFS.armyTypes());
                stagedReturns.addAll(entry.getValue());
            } catch (RuntimeException ex) {
                actionPersistenceBlocked = true;
                LOGGER.error("wf_troops: strategic return staging failed for army {} in realm {} on map {}: {}",
                        key.armyId(), key.realm(), key.mapId(), ex.toString(), ex);
                src.sendFailure(Component.literal("Возврат в армию остановлен; физические солдаты сохранены для сверки"));
                return 0;
            }
        }

        if (!stagedReturns.isEmpty() && !ArmyLink.persistStagedReturns(p.server)) {
            actionPersistenceBlocked = true;
            src.sendFailure(Component.literal("Не удалось надёжно сохранить численность армий; физические солдаты оставлены в мире"));
            return 0;
        }

        int returnedBodies = 0;
        int returnedMen = 0;
        for (TroopEntity troop : stagedReturns) {
            boolean released;
            if (ModList.get().isLoaded("wf_people")) {
                try (PersonBinding binding = bindPerson(troop, false)) {
                    if (binding == null) {
                        actionPersistenceBlocked = true;
                        src.sendFailure(Component.literal("Не удалось разрешить Character перед возвратом; физический солдат сохранён"));
                        continue;
                    }
                    String globalId = binding.character().globalId;
                    var pending = new dev.worldforge.troops.MilitaryTransitionLedger.Pending(
                            globalId, troop.getUUID().toString(),
                            dev.worldforge.troops.MilitaryTransitionLedger.Kind.STRATEGIC_RETURN,
                            Math.max(1, PeopleMod.YEAR), "");
                    try {
                        troop.setInvulnerable(true);
                        TRANSITIONS.stage(pending);
                        if (!saveDurably()) {
                            actionPersistenceBlocked = true;
                            src.sendFailure(Component.literal("Не удалось сохранить терминальную квитанцию возврата; солдат оставлен в мире"));
                            continue;
                        }
                        released = completeStrategicReturnTransition(pending, troop);
                    } catch (RuntimeException error) {
                        actionPersistenceBlocked = true;
                        LOGGER.error("wf-troops: could not stage strategic return for {}: {}", globalId, error.toString(), error);
                        released = false;
                    }
                }
            } else {
                released = releaseBodyDurably(troop);
                if (released) troop.discard();
            }
            if (!released) {
                actionPersistenceBlocked = true;
                src.sendFailure(Component.literal("Не удалось надёжно завершить возврат; физический солдат сохранён для восстановления"));
                continue;
            }
            returnedBodies++;
            Map<String, Integer> one = Muster.back(troop.unitId(), troop.strategicUnitId, DEFS.armyTypes());
            returnedMen += one.values().stream().mapToInt(Integer::intValue).sum();
        }

        int men = returnedMen;
        int bodies = returnedBodies;
        src.sendSuccess(() -> Component.literal("Возвращено в стратегические армии: " + men
                + " человек · физических солдат: " + bodies), false);
        return returnedBodies;
    }

    /** Removes a physical troop body without killing the underlying person (return, rollback or disband). */
    private static void releaseBody(TroopEntity troop) {
        try (PersonBinding binding = bindPerson(troop, false)) {
            if (binding != null) {
                Character person = binding.character();
                binding.registry().unbindEntity(person.id, "troop", troop.getUUID().toString());
                person.props.remove("wf_troop_uuid");
                person.props.remove("wf_troop_unit");
                person.props.remove("wf_army_id");
                person.props.remove("wf_combat_xp");
                person.props.remove("wf_veteran_rank");
                binding.registry().access().mutateGlobal(person.globalId, ignored -> { });
            }
        }
        String id = troop.getUUID().toString();
        removeLive(id);
        SQUADS.remove(id);
    }

    /** Unbinds and persists the canonical Character before its physical troop body is discarded. */
    private static boolean releaseBodyDurably(TroopEntity troop) {
        if (troop == null) return false;
        if (ModList.get().isLoaded("wf_people")) {
            try (PersonBinding binding = bindPerson(troop, false)) {
                if (binding == null) return false;
                Character person = binding.character();
                binding.registry().unbindEntity(person.id, "troop", troop.getUUID().toString());
                person.props.remove("wf_troop_uuid");
                person.props.remove("wf_troop_unit");
                person.props.remove("wf_army_id");
                person.props.remove("wf_combat_xp");
                person.props.remove("wf_veteran_rank");
                binding.registry().access().mutateGlobal(person.globalId, ignored -> { });
                if (server == null || !PeopleMod.persistCharacter(person, server)) return false;
            }
        }
        String id = troop.getUUID().toString();
        removeLive(id);
        SQUADS.remove(id);
        return true;
    }

    private static void discardPrepared(List<TroopEntity> troops) {
        for (TroopEntity troop : troops) {
            releaseBody(troop);
            troop.discard();
        }
    }

    static Entity find(UUID id) {
        if (server == null) return null;
        for (ServerLevel lv : server.getAllLevels()) { Entity e = lv.getEntity(id); if (e != null) return e; }
        return null;
    }
}
