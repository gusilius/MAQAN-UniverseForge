package dev.worldforge.people.mc;

import com.mojang.logging.LogUtils;
import dev.worldforge.mod.EditorManager;
import dev.worldforge.mod.MapData;
import dev.worldforge.mod.Json;
import dev.worldforge.mod.TitleData;
import dev.worldforge.mod.TitleEditor;
import dev.worldforge.mod.WorldForgeMod;
import dev.worldforge.mod.api.WorldForgeApi;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.CharacterDevelopment;
import dev.worldforge.people.CharacterIdentity;
import dev.worldforge.people.CharacterInventory;
import dev.worldforge.people.CharacterInventoryTransactions;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.storage.CharacterWal;
import dev.worldforge.people.storage.CharacterWalWriter;
import dev.worldforge.people.storage.CharacterRecordStore;
import dev.worldforge.people.storage.CharacterEvictionGate;
import dev.worldforge.people.storage.CharacterPersistenceCoordinator;
import dev.worldforge.people.CharacterAuthority;
import dev.worldforge.mod.identity.WorldId;
import dev.worldforge.people.Courts;
import dev.worldforge.people.TerritorialIdentity;
import dev.worldforge.people.NameBank;
import dev.worldforge.people.PopulationSimulation;
import dev.worldforge.people.PopulationWorldBaseline;
import dev.worldforge.people.Role;
import dev.worldforge.people.RoleDefs;
import dev.worldforge.people.bridge.DialogueBridge;
import net.minecraft.network.chat.Component;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityAttributeCreationEvent;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.server.ServerAboutToStartEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.registries.DeferredRegister;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.registries.RegistryObject;
import org.slf4j.Logger;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CompletableFuture;

/** Склейка wf-people с Minecraft: загрузка ролей и имён из датапаков, реестр людей по картам, сохранение, сущность, спавнер, команды. */
@Mod(PeopleMod.ID)
public class PeopleMod {
    public static final String ID = "wf_people";
    public static final Logger LOGGER = LogUtils.getLogger();
    public static volatile int YEAR = 300;
    public static final int SAVE_EVERY = 6000, SPAWN_EVERY = 100;
    public static final String LAW = "primogeniture";

    public static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(ForgeRegistries.ENTITY_TYPES, ID);
    public static final RegistryObject<EntityType<WFNpc>> NPC = ENTITIES.register("npc",
            () -> EntityType.Builder.of(WFNpc::new, MobCategory.CREATURE).sized(0.6F, 1.95F).clientTrackingRange(10).build(ID + ":npc"));

    public static volatile RoleDefs ROLES = new RoleDefs();
    public static volatile dev.worldforge.people.ProfessionDefs PROFESSIONS = new dev.worldforge.people.ProfessionDefs();
    /** Исходные JSON ролей и событий: уходят клиенту, чтобы окно двора собрало те же определения. */
    public static volatile java.util.List<String> ROLES_RAW = java.util.List.of();
    public static volatile NameBank NAMES = new NameBank();
    private static final Map<MapData, CharacterRegistry> REGS = new ConcurrentHashMap<>();
    /** Only loaded canonical NPC bodies; avoids scanning every entity in every level for resource regeneration. */
    private static final Map<UUID, Mob> LIVE_COMBAT_BODIES = new ConcurrentHashMap<>();
    /** Durable per-partition incremental journal; snapshots remain the compatibility checkpoint format. */
    private static final Map<CharacterRegistry, CharacterWal> CHARACTER_WALS = new java.util.IdentityHashMap<>();
    /** Addressable per-Character checkpoint store; the WAL remains the write-ahead authority. */
    private static final Map<CharacterRegistry, CharacterRecordStore> CHARACTER_RECORD_STORES = new java.util.IdentityHashMap<>();
    /** Record-store completeness is conservative: bootstrap again after any membership change. */
    private static final Map<CharacterRegistry, Boolean> CHARACTER_RECORD_STORE_COMPLETE = new java.util.IdentityHashMap<>();
    private static final Map<CharacterRegistry, Long> CHARACTER_RECORD_STORE_MEMBERSHIP = new java.util.IdentityHashMap<>();
    /** Bounded asynchronous writers for explicit bulk workloads; transactional writes remain synchronous. */
    private static final Map<CharacterRegistry, CharacterWalWriter> CHARACTER_WAL_WRITERS = new java.util.IdentityHashMap<>();
    /** Canonical population partition for ordinary Minecraft dimensions without an image-map source. */
    private static final CharacterRegistry WORLD_REGISTRY = new CharacterRegistry();
    private static final String WORLD_PARTITION_ID = "__world__";
    /** Each non-map Minecraft dimension owns a separate local Character partition under the shared universe authority. */
    private static final Map<String, CharacterRegistry> DIMENSION_REGISTRIES = new ConcurrentHashMap<>();
    private static final CharacterAuthority AUTHORITY = new CharacterAuthority();
    private static final CharacterRegistry PLAYER_REGISTRY = new CharacterRegistry();
    private static final Map<String, String> PLAYER_CHARACTERS = new ConcurrentHashMap<>();
    private static volatile boolean playerRegistryAvailable = true;
    /** True only after all world Character partitions are indexed and pending transfers recover cleanly. */
    private static volatile boolean identityPartitionsReady;
    public static boolean identityPartitionsReady() { return identityPartitionsReady; }
    public static CharacterAuthority authority() { return AUTHORITY; }
    public static CharacterRegistry playerRegistry() { return PLAYER_REGISTRY; }
    /** Canonical people partition for vanilla-generated dimensions without an image-map overlay. */
    public static CharacterRegistry worldRegistry() { return WORLD_REGISTRY; }
    public static boolean playerRegistryAvailable() { return playerRegistryAvailable; }
    /** Corrupt saves fail closed: never regenerate courts over unreadable identity data. */
    private static final Set<MapData> INVALID_REGS = ConcurrentHashMap.newKeySet();
    public static final int TICKS_PER_DAY = 1200;
    private static final Map<UUID, Set<String>> FLAGS = new ConcurrentHashMap<>();
    private static long ticks;
    private static volatile long populationProcessedDay = Long.MIN_VALUE;
    private static volatile long populationBaselineDay = Long.MIN_VALUE;
    private static volatile long populationRegistryGeneration;
    private static volatile long populationFallbackGeneration = Long.MIN_VALUE;
    /** One shared per-tick budget across every canonical population partition. */
    private static final int POPULATION_FALLBACK_BUDGET_PER_TICK = 256;
    /** Dirty persistence and deferred lifecycle consequences share bounded server-tick windows. */
    private static int bereavementPartitionCursor;
    private static final int DIRTY_SAVE_INTERVAL_TICKS = 5;
    private static final int DIRTY_SAVE_MAX_PARTITIONS_PER_PASS = 8;
    private static final int DIRTY_SAVE_MAX_CHARACTERS_PER_PARTITION = 64;
    private static final int DIRTY_SAVE_MAX_CHARACTERS_PER_PASS = 64;
    private static final long DIRTY_SAVE_MAX_BYTES_PER_PASS = 1L << 20;
    private static final long DIRTY_SAVE_MAX_BYTES_PER_PARTITION = 256L << 10;
    private static int dirtySavePartitionCursor;
    private static long dirtySaveRegistryGeneration = Long.MIN_VALUE;
    /** Physical eviction is bounded, round-robin and runs only on the Minecraft server thread. */
    private static final int EVICTION_INTERVAL_TICKS = 5;
    private static final int EVICTION_PARTITIONS_PER_PASS = 8;
    private static final int EVICTION_SEED_IDS_PER_PARTITION = 1024;
    private static final int EVICTION_CANDIDATES_PER_PARTITION = 512;
    private static final long EVICTION_MIN_IDLE_NANOS = 30_000_000_000L;
    private static int evictionPartitionCursor;
    private static long evictionPasses;
    private static long evictionCount;
    private static long evictionLastLogTick;
    private static long dirtySavePasses;
    private static long dirtySaveLastLogTick;
    /** Last observed cumulative async failure count per visited partition (not a population scan). */
    private static final Map<CharacterRegistry, Long> dirtySaveFailureObserved = new java.util.IdentityHashMap<>();
    private static int populationFallbackRegistryCursor;
    private static long populationFallbackCursorGeneration = Long.MIN_VALUE;
    /** Stable partition snapshot; rebuilt only when the canonical registry set changes. */
    private static volatile List<CharacterRegistry> populationFallbackRegistrySnapshot = List.of();
    private static volatile long populationFallbackSnapshotGeneration = Long.MIN_VALUE;

    public PeopleMod(FMLJavaModLoadingContext context) {
        IEventBus bus = context.getModEventBus();
        dev.worldforge.mod.LeaderVisualProviders.register("wf_people", (server, globalId) -> {
            if (server == null || !identityPartitionsReady || globalId == null || globalId.isBlank()) return null;
            CharacterRegistry registry = AUTHORITY.registryForGlobal(globalId);
            if (registry == null) return null;
            try (CharacterAccessService.Lease lease = AUTHORITY.acquireGlobal(globalId)) {
                if (lease == null || !lease.get().alive) return null;
                Character person = lease.get();
                Object profileValue = person.props.get("visual.model_profile");
                String profile = profileValue instanceof String value ? value.trim() : "";
                Map<String, String> bindings = registry.entityBindingUuidsForGlobal(globalId);
                String bodyUuid = bindings.getOrDefault("npc", "");
                if (bodyUuid.isBlank() && !bindings.isEmpty())
                    bodyUuid = bindings.values().iterator().next();
                if (bodyUuid.isBlank())
                    return new dev.worldforge.mod.LeaderVisualProviders.Visual("", "", profile, person.name);
                UUID uuid;
                try { uuid = UUID.fromString(bodyUuid); }
                catch (IllegalArgumentException malformed) {
                    return new dev.worldforge.mod.LeaderVisualProviders.Visual("", "", profile, person.name);
                }
                for (ServerLevel level : server.getAllLevels()) {
                    net.minecraft.world.entity.Entity body = level.getEntity(uuid);
                    if (body == null) continue;
                    ResourceLocation type = ForgeRegistries.ENTITY_TYPES.getKey(body.getType());
                    return new dev.worldforge.mod.LeaderVisualProviders.Visual(uuid.toString(),
                            type == null ? "" : type.toString(), profile, person.name);
                }
                return new dev.worldforge.mod.LeaderVisualProviders.Visual(uuid.toString(), "", profile, person.name);
            }
        });
        ENTITIES.register(bus);
        EpicFightIntegration.install(bus, () -> NPC.get());
        bus.addListener(PeopleMod::onAttributes);
        bus.addListener(PeopleMod::onCommonSetup);
        MinecraftForge.EVENT_BUS.register(this);
        MinecraftForge.EVENT_BUS.register(new PlayerInventoryBridge());
        MinecraftForge.EVENT_BUS.register(new CharacterInventoryEvents());
        MinecraftForge.EVENT_BUS.register(new NpcDefenseEvents());
        MinecraftForge.EVENT_BUS.register(new NpcCombatAnimationEvents());
        MinecraftForge.EVENT_BUS.register(new RuntimeStressLab());
        MinecraftForge.EVENT_BUS.addListener(PeopleMod::restoreModMobCharacterAttributes);
        MinecraftForge.EVENT_BUS.addListener(PeopleMod::restoreExternalMobAbilityState);
        MinecraftForge.EVENT_BUS.addListener(PeopleMod::tickExternalMobAbilities);
    }

    /**
     * Source mod entities keep their own EntityType and UUID. When an already configured
     * body re-enters a level (including after chunk reload), rebuild only WorldForge's
     * additive modifiers from the entity's persisted projection.
     */
    private static void restoreModMobCharacterAttributes(EntityJoinLevelEvent event) {
        if (event == null || event.getLevel().isClientSide()) return;
        if (!(event.getEntity() instanceof net.minecraft.world.entity.Mob mob)) return;
        String globalId = mob.getPersistentData().getString("wf_people_character");
        if (!globalId.isBlank()) LIVE_COMBAT_BODIES.put(mob.getUUID(), mob);
        if (!globalId.isBlank() && identityPartitionsReady) {
            CharacterRegistry registry = AUTHORITY.registryForGlobal(globalId);
            if (registry != null) {
                try (CharacterAccessService.Lease lease = AUTHORITY.acquireGlobal(globalId)) {
                    if (lease != null && !lease.get().alive) {
                        // A dead canonical identity must never be revived by a chunk reload.
                        mob.getPersistentData().putBoolean("wf_people_death_committed", true);
                        LIVE_COMBAT_BODIES.remove(mob.getUUID(), mob);
                        mob.discard();
                        return;
                    }
                    if (lease != null) {
                        Character character = lease.get();
                        MobCharacterAttributes.apply(mob, character);
                        String learnedAbilities = String.join(",", CharacterDevelopment.abilities(character));
                        mob.getPersistentData().putString("wf_people_character_abilities", learnedAbilities);
                        mob.getPersistentData().putString("wf_people_external_abilities", learnedAbilities);
                        return;
                    }
                } catch (RuntimeException failure) {
                    LOGGER.warn("wf_people: could not restore canonical combat profile for {}: {}",
                            globalId, failure.toString());
                }
            }
        }
        // Older saves or temporarily unavailable identity partitions still recover
        // from the compact projection stored directly on the original entity.
        MobCharacterAttributes.restore(mob);
    }

    /**
     * A physical death of a bound NPC is also a canonical character death.
     * The registry lifecycle performs the durable WAL mutation, clears offices/bindings
     * and emits the normal succession/bereavement events. Unbound vanilla/mod mobs are untouched.
     */
    @SubscribeEvent
    public void onCanonicalCharacterDeath(LivingDeathEvent event) {
        if (event == null || event.getEntity().level().isClientSide
                || !(event.getEntity() instanceof Mob mob)) return;
        String globalId = mob.getPersistentData().getString("wf_people_character");
        if (globalId == null || globalId.isBlank()) return;
        if (mob.getPersistentData().getBoolean("wf_people_death_committed")) return;
        CharacterRegistry registry = AUTHORITY.registryForGlobal(globalId);
        if (registry == null) {
            LOGGER.warn("wf_people: physical NPC {} died but canonical registry {} is unavailable; death will be retried on next lifecycle reconciliation", mob.getUUID(), globalId);
            return;
        }
        String localId;
        try (CharacterAccessService.Lease lease = AUTHORITY.acquireGlobal(globalId)) {
            if (lease == null) return;
            if (!lease.get().alive) {
                mob.getPersistentData().putBoolean("wf_people_death_committed", true);
                return;
            }
            localId = lease.get().id;
        }
        try {
            registry.kill(localId);
            mob.getPersistentData().putBoolean("wf_people_death_committed", true);
            LIVE_COMBAT_BODIES.remove(mob.getUUID(), mob);
        } catch (RuntimeException failure) {
            LOGGER.error("wf_people: failed to commit canonical death for NPC {} ({})", mob.getUUID(), globalId, failure);
        }
    }

    /** Restore adapter-owned state after the entity's persistent data has been read from chunk NBT. */
    private static void restoreExternalMobAbilityState(EntityJoinLevelEvent event) {
        if (event == null || event.getLevel().isClientSide()
                || !(event.getEntity() instanceof Mob mob)) return;
        ExternalAbilityBridge.onEntityLoad(mob);
    }

    private static void tickExternalMobAbilities(net.minecraftforge.event.entity.living.LivingEvent.LivingTickEvent event) {
        if (event == null || event.getEntity().level().isClientSide || !(event.getEntity() instanceof Mob mob)) return;
        if (!ExternalAbilityBridge.hasAssignments(mob)) return;
        ExternalAbilityBridge.tick(mob);
    }

    @SubscribeEvent
    public void onCanonicalMobLeave(EntityLeaveLevelEvent event) {
        if (event == null || event.getLevel().isClientSide()) return;
        Entity entity = event.getEntity();
        if (entity instanceof Mob mob) {
            LIVE_COMBAT_BODIES.remove(mob.getUUID(), mob);
            ExternalAbilityBridge.onEntityUnload(mob);
        }
    }

    private static void onAttributes(EntityAttributeCreationEvent e) {
        e.put(NPC.get(), WFNpc.attributes().build());
    }

    private static void onCommonSetup(FMLCommonSetupEvent e) {
        e.enqueueWork(() -> EpicFightIntegration.registerNpcArmature(NPC.get()));
        e.enqueueWork(CharacterProfileNet::register);
        if (dialogueLoaded()) e.enqueueWork(DialogueHook::register);
    }

    /** Applies a saved canonical profile to the same loaded physical Mob and commits it through the Character WAL. */
    public static boolean updateNpcProfile(ServerPlayer player, UUID entityUuid, String name,
                                           String profession, String role, String behavior,
                                           String culture, String traits, int age,
                                           String attributes, String abilities, String skills, String equipment, String combatStats, String visualProfile, String animationMapping, String morphWeights) {
        if (player == null || entityUuid == null || !identityPartitionsReady) return false;
        ServerLevel level = player.serverLevel();
        net.minecraft.world.entity.Entity entity = level.getEntity(entityUuid);
        if (!(entity instanceof Mob mob) || mob.distanceToSqr(player) > 64.0D) return false;
        String globalId = mob.getPersistentData().getString("wf_people_character");
        if (globalId.isBlank()
                || !player.getUUID().toString().equals(mob.getPersistentData().getString("wf_people_owner")))
            return false;
        CharacterRegistry registry = AUTHORITY.registryForGlobal(globalId);
        if (registry == null || !registry.entityBindingUuidsForGlobal(globalId).values().contains(entityUuid.toString()))
            return false;
        try {
            if (ModEntityNpcFactory.update(player, entityUuid.toString(), name, profession, role, behavior,
                    culture, traits, age, attributes, abilities, skills, equipment, combatStats, visualProfile, animationMapping, morphWeights) <= 0) return false;
            // Factory has committed canonical changes to WAL and updated the physical Mob in place.
            return true;
        } catch (RuntimeException failure) {
            LOGGER.error("wf_people: in-place NPC profile update failed for {}", globalId, failure);
            return false;
        }
    }

    /** Resolve only an already-loaded physical body and its existing canonical identity. */
    public static void sendCharacterProfile(ServerPlayer player, UUID entityUuid) {
        if (player == null || entityUuid == null || !identityPartitionsReady) return;
        for (ServerLevel level : player.getServer().getAllLevels()) {
            net.minecraft.world.entity.Entity entity = level.getEntity(entityUuid);
            if (!(entity instanceof Mob mob)) continue;
            if (mob.level() != player.level() || mob.distanceToSqr(player) > 64.0D) return;
            String globalId = mob.getPersistentData().getString("wf_people_character");
            if (globalId.isBlank()) return;
            CharacterRegistry registry = AUTHORITY.registryForGlobal(globalId);
            if (registry == null) return;
            Map<String, String> bindings = registry.entityBindingUuidsForGlobal(globalId);
            boolean canonicalBinding = bindings.values().stream().anyMatch(entityUuid.toString()::equals);
            if (!canonicalBinding) return;
            try (CharacterAccessService.Lease lease = AUTHORITY.acquireGlobal(globalId)) {
                if (lease == null || !lease.get().alive) return;
                CharacterProfileNet.send(player, dev.worldforge.people.CharacterProfileSnapshot.capture(
                        entityUuid.toString(), lease.get(), mob));
            } catch (RuntimeException invalidProfile) {
                LOGGER.warn("wf_people: profile snapshot unavailable for {}: {}", globalId, invalidProfile.toString());
            }
            return;
        }
    }

    /** Resolve a canonical Character by ID without loading or creating its physical body. */
    public static void sendCharacterProfile(ServerPlayer player, String globalId) {
        if (player == null || globalId == null || globalId.isBlank()
                || globalId.length() > 192 || !identityPartitionsReady) return;
        try (CharacterAccessService.Lease lease = AUTHORITY.acquireGlobal(globalId)) {
            if (lease == null || !lease.get().alive) return;
            CharacterRegistry registry = AUTHORITY.registryForGlobal(globalId);
            if (registry == null) return;
            Map<String, String> bindings = registry.entityBindingUuidsForGlobal(globalId);
            String entityUuid = "";
            Mob visibleMob = null;
            boolean visibleToRequester = player.hasPermissions(2);
            for (String raw : bindings.values()) {
                final UUID boundUuid;
                try { boundUuid = UUID.fromString(raw); }
                catch (IllegalArgumentException ignored) { continue; }
                for (ServerLevel level : player.getServer().getAllLevels()) {
                    net.minecraft.world.entity.Entity entity = level.getEntity(boundUuid);
                    if (!(entity instanceof Mob mob)) continue;
                    if (mob.level() == player.level() && mob.distanceToSqr(player) <= 64.0D) {
                        visibleToRequester = true;
                        entityUuid = boundUuid.toString();
                        visibleMob = mob;
                        break;
                    }
                }
                if (visibleToRequester) break;
            }
            // Global IDs are not bearer tokens: non-admin clients may only inspect a nearby loaded body.
            if (!visibleToRequester) return;
            CharacterProfileNet.send(player, dev.worldforge.people.CharacterProfileSnapshot.capture(
                    entityUuid, lease.get(), visibleMob));
        } catch (RuntimeException invalidProfile) {
            LOGGER.warn("wf_people: profile snapshot unavailable for {}: {}", globalId, invalidProfile.toString());
        }
    }

    /**
     * Preferred cross-addon lookup. The caller owns the returned lease and must close it.
     * The lease pins the Character only for the duration of the actual interaction.
     */
    public static CharacterAccessService.Lease findNpcLease(String id) {
        if (id == null || id.isBlank()) return null;
        for (MapData map : WorldForgeMod.loadedMaps().values()) registry(map);
        CharacterAccessService.Lease global = AUTHORITY.acquireGlobal(id);
        if (global != null) return global;
        CharacterIdentity legacy = AUTHORITY.identityOfLegacy(id);
        return legacy == null ? null : AUTHORITY.acquire(legacy);
    }

    /**
     * @deprecated Raw unpinned compatibility reference. Migrate callers to findNpcLease().
     * Keeping this method preserves binary/source compatibility but does not protect a
     * retained reference from eviction.
     */
    @Deprecated
    public static Character findNpc(String id) {
        if (id == null || id.isBlank()) return null;
        for (MapData map : WorldForgeMod.loadedMaps().values()) registry(map);
        Character global = AUTHORITY.getGlobal(id);
        return global != null ? global : AUTHORITY.getLegacy(id);
    }

    public static boolean dialogueLoaded() {
        return ModList.get().isLoaded("wf_dialogue");
    }

    // ------------------------------------------------------------------ данные

    @SubscribeEvent
    public void onAboutToStart(ServerAboutToStartEvent e) {
        NpcSpawner.clearRuntimeState();
        closeCharacterWals();
        identityPartitionsReady = false;
        REGS.clear();
        DIMENSION_REGISTRIES.clear();
        WORLD_REGISTRY.fromJson("{\"format\":\"wf-people/3\",\"schema_version\":3,\"next\":1,\"characters\":[]}");
        PLAYER_CHARACTERS.clear();
        INVALID_REGS.clear();
        if (WorldForgeMod.worldId() != null) AUTHORITY.beginWorld(WorldForgeMod.worldId());
        else AUTHORITY.clear();
        FLAGS.clear();
        ticks = 0;
        dirtySavePartitionCursor = 0;
        dirtySaveRegistryGeneration = Long.MIN_VALUE;
        dirtySavePasses = 0L;
        dirtySaveLastLogTick = 0L;
        dirtySaveFailureObserved.clear();
        evictionPartitionCursor = 0;
        evictionPasses = 0L;
        evictionCount = 0L;
        evictionLastLogTick = 0L;
        populationProcessedDay = Long.MIN_VALUE;
        populationBaselineDay = Long.MIN_VALUE;
        populationRegistryGeneration = 0L;
        populationFallbackGeneration = Long.MIN_VALUE;
        RoleDefs roles = new RoleDefs();
        dev.worldforge.people.ProfessionDefs professions = new dev.worldforge.people.ProfessionDefs();
        NameBank names = new NameBank();
        java.util.List<String> rawRoles = new java.util.ArrayList<>();
        load(e.getServer(), "wf_roles", j -> { roles.add(j); rawRoles.add(j); });
        load(e.getServer(), "wf_professions", professions::add);
        ROLES_RAW = rawRoles;
        load(e.getServer(), "wf_names", names::add);
        names.validate();
        ROLES = roles;
        PROFESSIONS = professions;
        NAMES = names;
        LOGGER.info("wf_people: загружено ролей: {}, профессий: {}", roles.all().size(), professions.all().size());
    }

    private interface Sink {
        void accept(String json) throws Exception;
    }

    private static void load(MinecraftServer server, String folder, Sink sink) {
        Map<ResourceLocation, Resource> found = new TreeMap<>(server.getResourceManager().listResources(folder, rl -> rl.getPath().endsWith(".json")));
        for (Map.Entry<ResourceLocation, Resource> r : found.entrySet()) {
            try (InputStream in = r.getValue().open()) {
                sink.accept(new String(in.readAllBytes(), StandardCharsets.UTF_8));
            } catch (Exception ex) {
                LOGGER.error("wf_people: ошибка в {}: {}", r.getKey(), ex.toString());
            }
        }
    }

    @SubscribeEvent
    public void onStarted(ServerStartedEvent e) {
        YEAR = WorldForgeApi.clock().year();
        if (WorldForgeMod.worldId() != null) AUTHORITY.beginWorld(WorldForgeMod.worldId());
        MinecraftServer server = e.getServer();
        try {
            recoverRegistryJournal(server);
            String worldKey = WorldForgeMod.worldId() == null
                    ? server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize().toString()
                    : WorldForgeMod.worldId().toString();
            Path baselineFile = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("worldforge").resolve("wf_population_baseline.json");
            populationBaselineDay = PopulationWorldBaseline.loadOrInitialize(
                    baselineFile, worldKey, WorldForgeApi.clock().dayNumber());
            populationProcessedDay = populationBaselineDay;
        } catch (Exception ex) {
            throw new IllegalStateException("wf_people cannot start: durable Population baseline is unreadable", ex);
        }
        playerRegistryAvailable = true;
        try {
            Path worldFile = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("worldforge").resolve("wf_people_world.json");
            if (Files.exists(worldFile)) {
                WorldId world = WorldForgeMod.worldId();
                if (world == null) throw new IllegalStateException("WorldId is unavailable for world Character identity migration");
                loadCharacterSnapshot(worldFile, WORLD_REGISTRY, world + "|" + WORLD_PARTITION_ID);
            }
            if (WorldForgeMod.worldId() == null) throw new IllegalStateException("WorldId is unavailable for world Character identity partition");
            openCharacterWal(server, WORLD_REGISTRY, "world", WorldForgeMod.worldId() + "|" + WORLD_PARTITION_ID);
            AUTHORITY.registerMap(WORLD_PARTITION_ID, WORLD_REGISTRY);
            // The Overworld keeps its legacy partition/file for save compatibility. Every
            // additional non-image dimension gets an independent durable Character partition.
            for (ServerLevel level : server.getAllLevels()) {
                if (level.getChunkSource().getGenerator() instanceof dev.worldforge.mod.MapChunkGenerator) continue;
                String dimension = level.dimension().location().toString();
                if ("minecraft:overworld".equals(dimension)) continue;
                CharacterRegistry dimensionRegistry = new CharacterRegistry();
                Path dimensionFile = dimensionRegistryFile(server, dimension);
                if (Files.exists(dimensionFile))
                    loadCharacterSnapshot(dimensionFile, dimensionRegistry, WorldForgeMod.worldId() + "|dimension|" + dimension);
                openCharacterWal(server, dimensionRegistry, "dimension|" + dimension,
                        WorldForgeMod.worldId() + "|dimension|" + dimension);
                String partitionId = dimensionPartitionId(dimension);
                AUTHORITY.registerMap(partitionId, dimensionRegistry);
                DIMENSION_REGISTRIES.put(dimension, dimensionRegistry);
                LOGGER.info("wf_people: loaded dimension Character partition dimension={} characters={}",
                        dimension, dimensionRegistry.size());
            }
            Path playerFile = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                    .resolve("worldforge").resolve("wf_players.json");
            if (Files.exists(playerFile)) {
                WorldId world = WorldForgeMod.worldId();
                if (world == null) throw new IllegalStateException("WorldId is unavailable for player identity migration");
                loadCharacterSnapshot(playerFile, PLAYER_REGISTRY, world + "|__players__");
            }
            openCharacterWal(server, PLAYER_REGISTRY, "players", WorldForgeMod.worldId() + "|__players__");
            AUTHORITY.registerMap("__players__", PLAYER_REGISTRY);
            indexPlayerCharacters(PLAYER_REGISTRY);
        } catch (Exception ex) {
            playerRegistryAvailable = false;
            LOGGER.error("wf_people: player Character registry failed to load; player identity creation and overwrite are disabled: {}", ex.toString());
        }
        for (MapData m : WorldForgeMod.loadedMaps().values()) registry(m);
        reconcileIdentityPartitions(server);
        populationProcessedDay = WorldForgeApi.clock().dayNumber();
        populationRegistryGeneration = Math.incrementExact(populationRegistryGeneration);
    }

    private static boolean allIdentityPartitionsLoaded() {
        if (!playerRegistryAvailable || AUTHORITY.registry("__players__") != PLAYER_REGISTRY) return false;
        int expected = 2 + DIMENSION_REGISTRIES.size(); // Player, legacy Overworld and every additional non-map dimension.
        for (MapData map : WorldForgeMod.loadedMaps().values())
            if (map != null) expected++;
        try {
            return AUTHORITY.mapCount() == expected;
        } catch (RuntimeException ex) {
            LOGGER.error("wf_people: could not validate Character partition set: {}", ex.toString());
            return false;
        }
    }

    /** Recover pending transactions only when every known Character partition is indexed. */
    private static boolean reconcileIdentityPartitions(MinecraftServer server) {
        identityPartitionsReady = false;
        if (server == null || !allIdentityPartitionsLoaded()) {
            LOGGER.error("wf_people: shared inventory is locked because not all Character partitions are available");
            return false;
        }
        try {
            if (!CharacterInventoryTransactions.reconcile(AUTHORITY,
                    person -> persistCharacter(person, server))) {
                LOGGER.error("wf_people: pending inventory transfer recovery is blocked; source ownership was not guessed");
                return false;
            }
            CharacterInventory.reconcileEstates(AUTHORITY);
            identityPartitionsReady = true;
            return true;
        } catch (RuntimeException ex) {
            LOGGER.error("wf_people: Character recovery failed; shared inventory remains locked: {}", ex.toString(), ex);
            return false;
        }
    }

    /** Stream legacy snapshots directly from disk; never allocate a whole-file String. */
    private static void loadCharacterSnapshot(Path file, CharacterRegistry registry, String identityNamespace)
            throws java.io.IOException {
        try (java.io.BufferedReader reader = Files.newBufferedReader(file, java.nio.charset.StandardCharsets.UTF_8)) {
            registry.fromJson(reader, identityNamespace);
        }
    }

    /** Реестр людей карты: читается из папки мира, при первом обращении достраивается дворами (Courts.ensure). Null, если у карты нет титулов. */
    public static CharacterRegistry registry(MapData m) {
        if (m == null || INVALID_REGS.contains(m)) return null;
        CharacterRegistry have = REGS.get(m);
        if (have != null) return have;
        MinecraftServer server = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
        CharacterRegistry reg = new CharacterRegistry();
        if (server != null) {
            Path f = EditorManager.overlayDir(server, m).resolve("wf_people.json");
            try {
                if (Files.exists(f)) {
                    WorldId world = WorldForgeMod.worldId();
                    if (world == null) throw new IllegalStateException("WorldId is unavailable; refusing to migrate Character identities");
                    loadCharacterSnapshot(f, reg, world + "|" + m.name);
                }
            } catch (Exception ex) {
                identityPartitionsReady = false;
                LOGGER.error("wf_people: сохранение {} повреждено; генерация персонажей заблокирована во избежание потери данных: {}", f, ex.toString());
                INVALID_REGS.add(m);
                return null;
            }
        }
        int before = reg.size();
        try {
            // Political offices are not a population generator. New ordinary people enter
            // the canonical registry only when VanillaVillageAdapter discovers a real village.
            // Court seeding is an explicit opt-in for controlled content authoring, never a server-start default.
            boolean emptyCampaignBootstrap = Boolean.getBoolean("worldforge.acceptance.empty-bootstrap");
            boolean courtBootstrapEnabled = Boolean.getBoolean("worldforge.population.enable-court-bootstrap");
            TitleEditor identityEditor = m.titles == null ? null : EditorManager.editorFor(m);
            if (m.titles != null && !emptyCampaignBootstrap && identityEditor != null) {
                TerritorialIdentity.DemographicResult demographics =
                        TerritorialIdentity.ensureDemographics(m.name, m.titles, identityEditor, seed(m));
                if (demographics.realmsClassified() > 0)
                    LOGGER.info("wf_people: origin-backed demographics map='{}' realms={} rootRaces={}",
                            m.name, demographics.realmsClassified(), demographics.distinctRaces());
            }
            int generatedTierRoles = m.titles == null || emptyCampaignBootstrap || !courtBootstrapEnabled
                    ? 0 : ROLES.ensureTerritorialRulers(m.titles);
            int created = m.titles == null || emptyCampaignBootstrap || !courtBootstrapEnabled ? 0
                    : Courts.ensure(m.titles, identityEditor, reg, ROLES, NAMES, seed(m), YEAR);
            if (generatedTierRoles > 0)
                LOGGER.info("wf_people: generated {} data-driven ruler roles for all {} map title tiers",
                        generatedTierRoles, m.titles.tiers.size());
            if (m.titles != null && !emptyCampaignBootstrap && identityEditor != null) {
                TerritorialIdentity.Result identity = TerritorialIdentity.ensure(
                        m.name, m.titles, identityEditor, reg, NAMES, seed(m));
                LOGGER.info("wf_people: identity map='{}' realmsNamed={} titlesNamed={} classifications={} rulerLinks={}",
                        identity.realmsNamed(), identity.titlesNamed(),
                        identity.titlesClassified(), identity.rulersLinked());
            }
            if (!courtBootstrapEnabled && before == 0)
                LOGGER.info("wf_people: automatic court/person generation disabled for map '{}'; canonical villagers are adopted only from discovered Minecraft villages", m.name);
            LOGGER.info("wf_people: карта '{}': было {} людей, создано {}, теперь {}", m.name, before, created, reg.size());
        } catch (Exception ex) {
            LOGGER.error("wf_people: Courts.ensure для карты '{}' не удался: {}", m.name, ex.toString());
        }
        if (server != null) {
            try {
                WorldId world = WorldForgeMod.worldId();
                if (world == null) throw new IllegalStateException("WorldId is unavailable for Character WAL");
                openCharacterWal(server, reg, "map|" + m.name, world + "|" + m.name);
            } catch (Exception walFailure) {
                identityPartitionsReady = false;
                LOGGER.error("wf_people: map Character WAL recovery failed for '{}'; map is disabled", m.name, walFailure);
                INVALID_REGS.add(m);
                return null;
            }
        }
        CharacterRegistry prev = REGS.putIfAbsent(m, reg);
        CharacterRegistry selected = prev != null ? prev : reg;
        if (prev == null) populationRegistryGeneration = Math.incrementExact(populationRegistryGeneration);
        if (WorldForgeMod.worldId() != null) {
            try {
                AUTHORITY.registerMap(m.name, selected);
                indexPlayerCharacters(selected);
                // During ServerStarted, map registries arrive one by one. Do not reconcile
                // markers until the expected complete set (including __players__) is indexed.
                if (allIdentityPartitionsLoaded()) reconcileIdentityPartitions(server);
                else identityPartitionsReady = false;
            } catch (RuntimeException ex) {
                identityPartitionsReady = false;
                // A map rejected by global identity validation must be removed from the local cache too.
                // It must never be used as a fallback source for ambiguous or foreign Characters.
                if (REGS.remove(m, selected))
                    populationRegistryGeneration = Math.incrementExact(populationRegistryGeneration);
                INVALID_REGS.add(m);
                LOGGER.error("wf_people: global Character authority rejected map '{}'; map registry is disabled: {}",
                        m.name, ex.toString());
                return null;
            }
        }
        return selected;
    }

    public static long seed(MapData m) {
        return 0x57464F52L ^ ((long) m.name.hashCode() * 0x9E3779B97F4A7C15L);
    }

    /** Read-only snapshot for optional population/progression bridges. */
    public static Map<MapData, CharacterRegistry> registries() { return java.util.Collections.unmodifiableMap(new HashMap<>(REGS)); }
    public static Map<String, CharacterRegistry> dimensionRegistries() { return java.util.Collections.unmodifiableMap(new TreeMap<>(DIMENSION_REGISTRIES)); }
    /** Shared immutable partition view for bounded cross-addon schedulers. */
    public static List<CharacterRegistry> populationRegistriesSnapshot() {
        return populationFallbackRegistries(populationRegistryGeneration);
    }

    /** Preferred player access; caller must close the lease after the interaction. */
    public static CharacterAccessService.Lease playerCharacterLease(UUID playerUuid) {
        if (playerUuid == null) return null;
        String globalId = PLAYER_CHARACTERS.get(playerUuid.toString());
        return globalId == null ? null : AUTHORITY.acquireGlobal(globalId);
    }

    /** @deprecated Raw unpinned compatibility reference; use playerCharacterLease(). */
    @Deprecated
    public static Character playerCharacter(UUID playerUuid) {
        if (playerUuid == null) return null;
        String globalId = PLAYER_CHARACTERS.get(playerUuid.toString());
        return globalId == null ? null : AUTHORITY.getGlobal(globalId);
    }

    public static String playerCharacterGlobalId(UUID playerUuid) {
        return playerUuid == null ? null : PLAYER_CHARACTERS.get(playerUuid.toString());
    }

    /** Genesis binds the account only after its global Character identity has been validated. */
    public static void bindPlayerCharacter(UUID playerUuid, Character character) {
        Objects.requireNonNull(playerUuid); Objects.requireNonNull(character);
        String account = playerUuid.toString();
        Object saved = character.props.get("genesis.player_uuid");
        if (!account.equals(saved)) throw new IllegalStateException("Player account and Character binding disagree");
        String previous = PLAYER_CHARACTERS.putIfAbsent(account, character.globalId);
        if (previous != null && !previous.equals(character.globalId))
            throw new IllegalStateException("Minecraft player UUID is already bound to another Character");
    }

    private static void indexPlayerCharacters(CharacterRegistry registry) {
        for (int offset = 0; offset < registry.size(); offset += 128) {
            for (String localId : registry.idPage(offset, 128)) {
                try (CharacterAccessService.Lease lease = registry.access().acquire(localId)) {
                    if (lease == null) continue;
                    Character character = lease.get();
                    Object raw = character.props.get("genesis.player_uuid");
                    if (!(raw instanceof String account) || account.isBlank()) continue;
                    try {
                        String canonical = UUID.fromString(account).toString();
                        registry.indexPlayerBinding(localId, canonical);
                        String previous = PLAYER_CHARACTERS.putIfAbsent(canonical, character.globalId);
                        if (previous != null && !previous.equals(character.globalId))
                            throw new IllegalStateException("Minecraft player UUID is bound to multiple Characters: " + canonical);
                    } catch (IllegalArgumentException ex) {
                        LOGGER.error("wf_people: invalid player UUID on Character {}: {}", character.globalId, account);
                    }
                }
            }
        }
    }

    /** Creates a settlement-produced unit through the same canonical Character + original Mob factory. */
    public static boolean createProductionNpc(ServerPlayer player, String name, String templateId, BlockPos spawn) {
        if (player == null || player.getServer() == null || spawn == null || templateId == null) return false;
        try {
            Map<String, Object> template = NpcTemplateStore.get(player.getServer(), templateId);
            if (template.isEmpty()) return false;
            int created = ModEntityNpcFactory.create(player.createCommandSourceStack(), name,
                    String.valueOf(template.getOrDefault("profession", "none")), "m", "none", "none", 25,
                    "production:" + templateId, String.valueOf(template.get("entity_type")), "none",
                    String.valueOf(template.getOrDefault("role", "general")),
                    String.valueOf(template.getOrDefault("profile", "balanced")),
                    String.valueOf(template.getOrDefault("attributes", "5,5,5,5,5")),
                    String.valueOf(template.getOrDefault("abilities", "none")),
                    String.valueOf(template.getOrDefault("skills", "none")),
                    String.valueOf(template.getOrDefault("equipment", "none")), spawn);
            return created > 0;
        } catch (RuntimeException failure) {
            LOGGER.error("wf_people: settlement NPC production failed for template {}: {}", templateId, failure.toString());
            return false;
        }
    }
    public static CharacterRegistry registryFor(ServerLevel level) {
        if (level == null) return null;
        MapData map = EditorManager.dataFor(level);
        if (level.getChunkSource().getGenerator() instanceof dev.worldforge.mod.MapChunkGenerator)
            return map == null ? null : registry(map);
        String dimension = level.dimension().location().toString();
        if ("minecraft:overworld".equals(dimension)) return WORLD_REGISTRY;
        return DIMENSION_REGISTRIES.get(dimension);
    }

    /** Registry lookup without allocation; a non-map dimension never falls back to another dimension's people. */
    public static CharacterRegistry peek(ServerLevel level) {
        if (level == null) return null;
        MapData map = EditorManager.dataFor(level);
        if (level.getChunkSource().getGenerator() instanceof dev.worldforge.mod.MapChunkGenerator)
            return map == null ? null : REGS.get(map);
        String dimension = level.dimension().location().toString();
        if ("minecraft:overworld".equals(dimension)) return WORLD_REGISTRY;
        return DIMENSION_REGISTRIES.get(dimension);
    }

    private static String dimensionPartitionId(String dimension) {
        if (dimension == null || dimension.isBlank() || dimension.length() > 256)
            throw new IllegalArgumentException("Invalid Character dimension partition key");
        return "__dimension__:" + dimension;
    }

    private static Path dimensionRegistryFile(MinecraftServer server, String dimension) {
        String token = UUID.nameUUIDFromBytes(dimension.getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
        return server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("worldforge").resolve("wf_people_dimensions").resolve(token + ".json");
    }

    private static Path characterWalDirectory(MinecraftServer server, String partition) {
        String token = UUID.nameUUIDFromBytes(partition.getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
        return server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("worldforge").resolve("people-wal").resolve(token);
    }

    private static Path characterRecordDirectory(MinecraftServer server, String partition) {
        String token = UUID.nameUUIDFromBytes(partition.getBytes(StandardCharsets.UTF_8)).toString().replace("-", "");
        return server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                .resolve("worldforge").resolve("people-records").resolve(token);
    }

    private static synchronized void openCharacterWal(MinecraftServer server, CharacterRegistry registry,
                                                        String partition, String identityNamespace) throws Exception {
        if (CHARACTER_WALS.containsKey(registry)) return;
        CharacterRecordStore records = new CharacterRecordStore(characterRecordDirectory(server, partition));
        CharacterWal wal = new CharacterWal(characterWalDirectory(server, partition), 16);
        try {
            long[] checkpointRecords = {0L};
            // The record store is the compacted per-UUID checkpoint. Load it after the
            // legacy snapshot and before WAL replay: newer journal frames always win.
            records.forEach(record -> {
                registry.applyJsonRecordIfAbsent(record.payloadUtf8(), identityNamespace, record.globalId());
                checkpointRecords[0]++;
            });
            long[] replayed = {0L};
            wal.replayEach(record -> {
                registry.applyJsonRecord(record.payloadUtf8(), identityNamespace, record.globalId());
                replayed[0]++;
            });
            // Publish the latest replayed frame for each UUID into the addressable record
            // store before eviction is enabled. The WAL is deliberately retained: a crash
            // during this publication simply repeats the idempotent replay at next startup.
            long[] publishedLatest = {0L};
            wal.replayLatestEach(record -> {
                records.put(record);
                publishedLatest[0]++;
            });
            // Independent WAL frames may be replayed before their parent records.
            // Rebuild reciprocal family edges only after the full partition is present.
            registry.reconcileFamilyLinksAfterRecordRestore();
            CHARACTER_RECORD_STORES.put(registry, records);
            CHARACTER_RECORD_STORE_COMPLETE.put(registry, checkpointRecords[0] >= registry.size());
            CHARACTER_RECORD_STORE_MEMBERSHIP.put(registry, registry.membershipGeneration());
            CHARACTER_WALS.put(registry, wal);
            String writerToken = UUID.nameUUIDFromBytes(partition.getBytes(StandardCharsets.UTF_8)).toString().substring(0, 8);
            CharacterWalWriter writer = new CharacterWalWriter(wal, 8192, "wf-character-wal-" + writerToken);
            CHARACTER_WAL_WRITERS.put(registry, writer);
            // Attach the WAL/record-store pipeline before the partition can become eligible
            // for eviction. The bounded eviction service starts only after every canonical
            // partition has completed identity reconciliation and addressable-store recovery.
            registry.access().attachPersistenceCoordinator(new CharacterPersistenceCoordinator(
                    new CharacterEvictionGate(), wal, writer, records));
            LOGGER.info("wf_people: recovered Character partition={} checkpointRecords={} walRecords={} addressableLatest={} characters={}",
                    partition, checkpointRecords[0], replayed[0], publishedLatest[0], registry.size());
        } catch (Exception failure) {
            try { wal.close(); } catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
            try { records.close(); } catch (Exception closeFailure) { failure.addSuppressed(closeFailure); }
            throw failure;
        }
    }

    private static synchronized void checkpointCharacterWal(CharacterRegistry registry) throws java.io.IOException {
        CharacterWal wal = CHARACTER_WALS.get(registry);
        if (wal == null) return;
        CharacterWalWriter writer = CHARACTER_WAL_WRITERS.get(registry);
        // A forced append batch is already durable. Defer checkpointing while the
        // asynchronous writer has queued or in-flight records; never stall the tick.
        // Atomically close only when no accepted record is queued, being batched or in flight.
        // closeIfIdle shares the submit monitor, eliminating the check-then-submit race.
        if (writer != null) {
            if (!writer.closeIfIdle()) return;
            CHARACTER_WAL_WRITERS.remove(registry, writer);
        }
        boolean restartWriter = writer != null;
        CharacterPersistenceCoordinator persistence = registry.access().persistenceCoordinator();
        long checkpointDirtyEpoch = -1L;
        boolean checkpointPublished = false;
        try {
            if (persistence != null) checkpointDirtyEpoch = persistence.beginCheckpoint();
            CharacterRecordStore records = CHARACTER_RECORD_STORES.get(registry);
            if (records == null) throw new java.io.IOException("Character record store is not open");
            long membership = registry.membershipGeneration();
            boolean fullBootstrap = !Boolean.TRUE.equals(CHARACTER_RECORD_STORE_COMPLETE.get(registry))
                    || !Objects.equals(CHARACTER_RECORD_STORE_MEMBERSHIP.get(registry), membership);
            // Hold the WAL monitor across both record-store writes and shard truncation.
            // This prevents a concurrent synchronous append from landing between replay
            // and truncation and being retired without reaching the checkpoint store.
            wal.checkpoint(() -> {
                if (fullBootstrap) {
                    // Bootstrap only missing UUID records. Existing addressable checkpoints
                    // remain on disk and must not be hydrated merely to rewrite them.
                    // New/missing identities are captured under a lease; a missing record
                    // cannot be evicted, so acquire(localId) resolves the resident object.
                    for (int offset = 0; offset < registry.size(); offset += 256) {
                        for (String localId : registry.idPage(offset, 256)) {
                            String globalId = registry.globalIdForLocalId(localId);
                            if (globalId == null)
                                throw new java.io.IOException("Character identity directory is missing UUID for " + localId);
                            if (records.contains(globalId)) continue;
                            try (dev.worldforge.people.CharacterAccessService.Lease lease =
                                         registry.access().acquire(localId)) {
                                if (lease == null)
                                    throw new java.io.IOException("Missing checkpoint identity is not materialized: " + globalId);
                                records.put(globalId, registry.toJsonRecord(lease.get())
                                        .getBytes(StandardCharsets.UTF_8));
                            }
                        }
                    }
                    // Existing checkpoint records may have newer journal frames.
                    wal.replayLatestEach(records::put);
                } else {
                    // Existing records are already durable. Only journaled changes need
                    // compaction; do not serialize or scan unchanged Characters.
                    wal.replayLatestEach(records::put);
                }
                // Every record payload was forced before its atomic rename. Flush the
                // shard directory entries once for the whole batch before WAL retirement.
                records.forceDirectories();
            });
            CHARACTER_RECORD_STORE_COMPLETE.put(registry, true);
            CHARACTER_RECORD_STORE_MEMBERSHIP.put(registry, registry.membershipGeneration());
            if (persistence != null && checkpointDirtyEpoch >= 0L) {
                checkpointPublished = persistence.markCheckpointCompleted(checkpointDirtyEpoch);
                if (!checkpointPublished)
                    LOGGER.debug("wf_people: checkpoint committed but no matching checkpoint reservation was published");
            }
        } finally {
            if (persistence != null && checkpointDirtyEpoch >= 0L && !checkpointPublished)
                persistence.abortCheckpoint();
            if (restartWriter) {
                CharacterWalWriter replacement = new CharacterWalWriter(wal, 8192,
                        "wf-character-wal-checkpoint-" + Integer.toHexString(System.identityHashCode(registry)));
                CHARACTER_WAL_WRITERS.put(registry, replacement);
                registry.access().replacePersistenceWriter(replacement);
            }
        }
    }

    private static synchronized void closeCharacterWals() {
        for (CharacterWalWriter writer : CHARACTER_WAL_WRITERS.values()) {
            try { writer.close(); }
            catch (Exception failure) { LOGGER.error("wf_people: failed to drain Character WAL writer", failure); }
        }
        CHARACTER_WAL_WRITERS.clear();
        // WORLD_REGISTRY and PLAYER_REGISTRY are static reusable instances. Detach their
        // old coordinators so the next integrated server can attach fresh WAL resources.
        for (CharacterRegistry registry : new ArrayList<>(CHARACTER_WALS.keySet()))
            registry.access().detachPersistenceCoordinator();
        for (CharacterWal wal : CHARACTER_WALS.values()) {
            try { wal.close(); }
            catch (Exception failure) { LOGGER.error("wf_people: failed to close Character WAL cleanly", failure); }
        }
        CHARACTER_WALS.clear();
        for (CharacterRecordStore records : CHARACTER_RECORD_STORES.values()) {
            try { records.close(); }
            catch (Exception failure) { LOGGER.error("wf_people: failed to close Character record store", failure); }
        }
        CHARACTER_RECORD_STORES.clear();
        CHARACTER_RECORD_STORE_COMPLETE.clear();
        CHARACTER_RECORD_STORE_MEMBERSHIP.clear();
    }

    @FunctionalInterface
    private interface JsonWriteAction { void write(java.io.Writer writer) throws java.io.IOException; }

    private static void writeAtomic(Path file, String content) throws java.io.IOException {
        writeAtomic(file, writer -> writer.write(content));
    }

    private static void writeAtomic(Path file, CharacterRegistry registry) throws java.io.IOException {
        writeAtomic(file, registry::writeJson);
    }

    private static void writeAtomic(Path file, JsonWriteAction action) throws java.io.IOException {
        Files.createDirectories(file.getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        try {
            // Flush encoded characters and force file contents before publishing the new snapshot.
            // A successful rename must not expose a file whose data was only in the OS page cache.
            try (java.nio.channels.FileChannel channel = java.nio.channels.FileChannel.open(temp,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING, StandardOpenOption.WRITE)) {
                java.io.Writer writer = java.nio.channels.Channels.newWriter(channel, StandardCharsets.UTF_8);
                action.write(writer);
                writer.flush();
                channel.force(true);
            }
            try {
                Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                Files.move(temp, file, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    static void saveAll(MinecraftServer server) {
        if (server == null) return;
        PlayerInventoryBridge.syncOnline(server);
        // Every accepted WAL append batch is already forced to stable storage. Commit the
        // compatibility snapshot but retain the journal instead of replaying every dirty
        // Character into one-file-per-record checkpoints on the server thread. Startup
        // replays the retained WAL after loading the snapshot.
        persistAllRegistries(server, false);
    }

    /**
     * Coordinated identity checkpoint entry point for wf-realms.
     * Online player inventories are reconciled before every canonical Character partition is committed.
     */
    public static boolean persistAllNow(MinecraftServer server) {
        if (server == null) return false;
        PlayerInventoryBridge.syncOnline(server);
        return persistAllRegistries(server);
    }

    /** Persist only the registry that owns this Character; unrelated map failures must not block a safe death snapshot. */
    /** Stable identity-only succession descriptor; never retains an unpinned Character. */
    private record EstateWalTransfer(String deceasedGlobalId, String heirGlobalId, String transferId) { }

    /**
     * Finds only an active, not-yet-WAL-committed succession involving this Character.
     * Both endpoints are inspected under scoped leases; the returned descriptor contains IDs only.
     */
    private static EstateWalTransfer estateWalTransfer(Character character) {
        if (character == null || character.globalId == null || character.globalId.isBlank()) return null;
        try (CharacterAccessService.Lease subjectLease = AUTHORITY.acquireGlobal(character.globalId)) {
            if (subjectLease == null || subjectLease.get() != character) return null;
            Character subject = subjectLease.get();
            Object pending = subject.props.get("estate.transfer_pending");
            Object receipt = subject.props.get("estate.transfer_receipt");
            Object recipient = subject.props.get("estate.recipient_global_id");
            if ((pending instanceof String || receipt instanceof String)
                    && recipient instanceof String recipientId) {
                String transferId = pending instanceof String value ? value : (String) receipt;
                if (!transferId.equals(subject.props.get("estate.transfer_wal_committed"))) {
                    try (CharacterAccessService.Lease heirLease = AUTHORITY.acquireGlobal(recipientId)) {
                        if (heirLease != null && subject.globalId.equals(
                                heirLease.get().props.get("estate.incoming." + transferId))) {
                            return new EstateWalTransfer(subject.globalId, recipientId, transferId);
                        }
                    }
                }
            }
            for (Map.Entry<String, Object> property : subject.props.entrySet()) {
                if (!property.getKey().startsWith("estate.incoming.")
                        || !(property.getValue() instanceof String sourceGlobalId)) continue;
                String transferId = property.getKey().substring("estate.incoming.".length());
                try (CharacterAccessService.Lease deceasedLease = AUTHORITY.acquireGlobal(sourceGlobalId)) {
                    if (deceasedLease == null) continue;
                    Character deceased = deceasedLease.get();
                    if (!subject.globalId.equals(deceased.props.get("estate.recipient_global_id"))
                            || !transferId.equals(deceased.props.getOrDefault("estate.transfer_pending",
                                    deceased.props.get("estate.transfer_receipt")))
                            || transferId.equals(deceased.props.get("estate.transfer_wal_committed"))) continue;
                    return new EstateWalTransfer(sourceGlobalId, subject.globalId, transferId);
                }
            }
            return null;
        }
    }

    /**
     * Succession is a two-partition transaction, not a reason to serialize every population
     * registry. Both canonical endpoints stay leased through snapshot serialization and WAL
     * forcing, so eviction cannot invalidate either side midway through the transaction.
     */
    private static boolean persistEstateWalTransfer(EstateWalTransfer transfer) {
        if (transfer == null) return false;
        try (CharacterAccessService.Lease deceasedLease =
                     AUTHORITY.acquireGlobal(transfer.deceasedGlobalId());
             CharacterAccessService.Lease heirLease =
                     AUTHORITY.acquireGlobal(transfer.heirGlobalId())) {
            if (deceasedLease == null || heirLease == null) return false;
            Character deceased = deceasedLease.get();
            Character heir = heirLease.get();
            String transferId = transfer.transferId();
            // Revalidate both sides after reacquiring the leases; a stale descriptor must
            // never commit a different or already-completed succession.
            if (!transferId.equals(deceased.props.getOrDefault("estate.transfer_pending",
                            deceased.props.get("estate.transfer_receipt")))
                    || transferId.equals(deceased.props.get("estate.transfer_wal_committed"))
                    || !transfer.heirGlobalId().equals(deceased.props.get("estate.recipient_global_id"))
                    || !deceased.globalId.equals(heir.props.get("estate.incoming." + transferId))) return false;

            CharacterRegistry sourceRegistry = AUTHORITY.registryForGlobal(transfer.deceasedGlobalId());
            CharacterRegistry heirRegistry = AUTHORITY.registryForGlobal(transfer.heirGlobalId());
            CharacterWal sourceWal = sourceRegistry == null ? null : CHARACTER_WALS.get(sourceRegistry);
            CharacterWal heirWal = heirRegistry == null ? null : CHARACTER_WALS.get(heirRegistry);
            if (sourceWal == null || heirWal == null) return false;

            Object previousPending = deceased.props.get("estate.transfer_pending");
            Object previousReceipt = deceased.props.get("estate.transfer_receipt");
            Object previousCommitted = deceased.props.get("estate.transfer_wal_committed");
            try {
                // Recipient first: recovery can safely finish the source-side receipt after a crash.
                heirWal.append(heir.globalId,
                        heirRegistry.toJsonRecord(heir).getBytes(StandardCharsets.UTF_8));
                byte[] pendingSource = sourceRegistry.toJsonRecord(deceased).getBytes(StandardCharsets.UTF_8);
                deceased.props.put("estate.transfer_receipt", transferId);
                deceased.props.remove("estate.transfer_pending");
                deceased.props.put("estate.transfer_wal_committed", transferId);
                byte[] committedSource = sourceRegistry.toJsonRecord(deceased).getBytes(StandardCharsets.UTF_8);
                // Keep both ordered recovery states in one forced source-WAL batch.
                sourceWal.appendBatch(List.of(
                        new CharacterWal.Write(deceased.globalId, pendingSource),
                        new CharacterWal.Write(deceased.globalId, committedSource)));
                return true;
            } catch (Exception failure) {
                // Preserve the pending marker so startup reconciliation can finish or retry.
                if (previousPending instanceof String value) deceased.props.put("estate.transfer_pending", value);
                else deceased.props.put("estate.transfer_pending", transferId);
                if (previousReceipt instanceof String value) deceased.props.put("estate.transfer_receipt", value);
                else deceased.props.remove("estate.transfer_receipt");
                if (previousCommitted instanceof String value)
                    deceased.props.put("estate.transfer_wal_committed", value);
                else deceased.props.remove("estate.transfer_wal_committed");
                LOGGER.error("wf_people: estate WAL transaction failed deceased={} heir={}; recovery marker retained",
                        deceased.globalId, heir.globalId, failure);
                return false;
            }
        }
    }

    /**
     * Enqueues a canonical Character record on its partition's bounded WAL writer.
     * The returned future completes only after appendBatch has forced the frame to stable storage.
     * Queue saturation is explicit backpressure; callers must not treat enqueue as durable.
     */
    public static boolean enqueueStressCharacterWrite(Character character, MinecraftServer server,
                                                        CompletableFuture<CharacterWal.Record> durable) {
        if (character == null || server == null || durable == null) return false;
        CharacterRegistry owner = AUTHORITY.registryForGlobal(character.globalId);
        if (owner == null || estateWalTransfer(character) != null
                || CharacterInventory.hasPendingTransfer(character)) return false;
        CharacterPersistenceCoordinator persistence = owner.access().persistenceCoordinator();
        if (persistence == null) return false;
        try (dev.worldforge.people.CharacterAccessService.Lease lease =
                     owner.access().acquireGlobal(character.globalId)) {
            if (lease == null || lease.get() != character) return false;
            // Bulk/stress writes must use the same generation ticket and forced-receipt
            // validation as normal persistence. Never submit directly to the raw writer.
            CompletableFuture<CharacterWal.Record> coordinated = persistence.persistMutation(
                    character.globalId,
                    () -> owner.toJsonRecord(lease.get()).getBytes(StandardCharsets.UTF_8));
            coordinated.whenComplete((record, failure) -> {
                if (failure != null) durable.completeExceptionally(failure);
                else durable.complete(record);
            });
            return !coordinated.isCompletedExceptionally();
        } catch (RuntimeException failure) {
            durable.completeExceptionally(failure);
            LOGGER.error("wf_people: could not enqueue coordinated stress persistence for {}",
                    character.globalId, failure);
            return false;
        }
    }

    public static int characterWalQueueDepth(CharacterRegistry registry) {
        CharacterWalWriter writer = CHARACTER_WAL_WRITERS.get(registry);
        return writer == null ? -1 : writer.pending();
    }

    /**
     * Non-blocking durable Character write for tick-driven materialization.
     * Snapshot capture and WAL enqueue happen on the caller thread; the forced WAL
     * append and addressable-record publication complete on the bounded writer thread.
     * Callers must retain the returned future and advance their cursor only on success.
     */
    public static CompletableFuture<Boolean> persistCharacterAsync(Character character, MinecraftServer server) {
        if (character == null || server == null) return CompletableFuture.completedFuture(false);
        CharacterRegistry owner = AUTHORITY.registryForGlobal(character.globalId);
        if (owner == null) return CompletableFuture.completedFuture(false);
        if (estateWalTransfer(character) != null || CharacterInventory.hasPendingTransfer(character))
            return CompletableFuture.failedFuture(new IllegalStateException(
                    "Tick-driven async persistence cannot commit an estate or inventory transfer"));
        CharacterWal wal = CHARACTER_WALS.get(owner);
        if (wal == null) return CompletableFuture.completedFuture(false);
        CharacterPersistenceCoordinator persistence = owner.access().persistenceCoordinator();
        if (persistence == null) return CompletableFuture.completedFuture(false);
        final CompletableFuture<CharacterWal.Record> durable;
        try (dev.worldforge.people.CharacterAccessService.Lease lease =
                     owner.access().acquireGlobal(character.globalId)) {
            if (lease == null || lease.get() != character) return CompletableFuture.completedFuture(false);
            durable = persistence.persistMutation(character.globalId,
                    () -> owner.toJsonRecord(lease.get()).getBytes(StandardCharsets.UTF_8));
        } catch (RuntimeException failure) {
            LOGGER.error("wf_people: could not enqueue asynchronous Character WAL write for {}",
                    character.globalId, failure);
            return CompletableFuture.completedFuture(false);
        }
        return durable.handle((record, failure) -> {
            if (failure == null) return true;
            Throwable cause = failure instanceof java.util.concurrent.CompletionException
                    && failure.getCause() != null ? failure.getCause() : failure;
            LOGGER.error("wf_people: asynchronous Character WAL write failed for {}",
                    character.globalId, cause);
            if (owner == PLAYER_REGISTRY) playerRegistryAvailable = false;
            return false;
        });
    }

    public static boolean persistCharacter(Character character, MinecraftServer server) {
        if (character == null || server == null) return false;
        CharacterRegistry owner = AUTHORITY.registryForGlobal(character.globalId);
        if (owner == null) return false;
        EstateWalTransfer estateTransfer = estateWalTransfer(character);
        if (estateTransfer != null) return persistEstateWalTransfer(estateTransfer);
        // Inventory transfers still use the existing cross-registry commit path. Estate
        // succession is handled above with endpoint-only WAL records, never a world snapshot.
        if (CharacterInventory.hasPendingTransfer(character)) return persistAllRegistries(server);
        // A durable per-character record is enough for routine transactional writes.
        // Full registry snapshots are reserved for bounded checkpoints and legacy compatibility.
        CharacterWal wal = CHARACTER_WALS.get(owner);
        if (wal != null) {
            try {
                CharacterPersistenceCoordinator persistence = owner.access().persistenceCoordinator();
                if (persistence == null)
                    throw new IllegalStateException("Character persistence coordinator is not attached");
                // One authoritative route: the coordinator captures the dirty generation,
                // queues through the bounded writer, and acknowledges it only after the
                // matching forced WAL receipt. Waiting preserves this method's durable-true contract.
                try (dev.worldforge.people.CharacterAccessService.Lease lease =
                             owner.access().acquireGlobal(character.globalId)) {
                    if (lease == null || lease.get() != character)
                        throw new IllegalStateException("Character identity changed before persistence");
                    persistence.persistMutation(character.globalId,
                            () -> owner.toJsonRecord(lease.get()).getBytes(StandardCharsets.UTF_8)).get();
                }
                return true;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                LOGGER.error("wf_people: interrupted while waiting for Character WAL durability {}; identity writes are blocked",
                        character.globalId, interrupted);
                if (owner == PLAYER_REGISTRY) playerRegistryAvailable = false;
                return false;
            } catch (java.util.concurrent.ExecutionException | RuntimeException walFailure) {
                Throwable cause = walFailure instanceof java.util.concurrent.ExecutionException
                        && walFailure.getCause() != null ? walFailure.getCause() : walFailure;
                LOGGER.error("wf_people: coordinated Character WAL write failed for {}; identity writes are blocked",
                        character.globalId, cause);
                if (owner == PLAYER_REGISTRY) playerRegistryAvailable = false;
                return false;
            }
        }
        if (owner == PLAYER_REGISTRY) {
            if (!playerRegistryAvailable) return false;
            try {
                Path playerFile = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                        .resolve("worldforge").resolve("wf_players.json");
                writeAtomic(playerFile, PLAYER_REGISTRY);
                return true;
            } catch (Exception ex) {
                playerRegistryAvailable = false;
                LOGGER.error("wf_people: failed to persist player Character {}: {}", character.globalId, ex.toString());
                return false;
            }
        }
        if (owner == WORLD_REGISTRY) {
            try {
                Path file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                        .resolve("worldforge").resolve("wf_people_world.json");
                writeAtomic(file, WORLD_REGISTRY);
                return true;
            } catch (Exception ex) {
                LOGGER.error("wf_people: failed to persist ordinary-world Character {}: {}", character.globalId, ex.toString());
                return false;
            }
        }
        for (Map.Entry<String, CharacterRegistry> entry : DIMENSION_REGISTRIES.entrySet()) {
            if (entry.getValue() != owner) continue;
            try {
                writeAtomic(dimensionRegistryFile(server, entry.getKey()), owner);
                return true;
            } catch (Exception ex) {
                LOGGER.error("wf_people: failed to persist Character {} in dimension {}: {}",
                        character.globalId, entry.getKey(), ex.toString());
                return false;
            }
        }
        for (Map.Entry<MapData, CharacterRegistry> entry : REGS.entrySet()) if (entry.getValue() == owner) {
            try {
                Path file = EditorManager.overlayDir(server, entry.getKey()).resolve("wf_people.json");
                writeAtomic(file, owner);
                return true;
            } catch (Exception ex) {
                LOGGER.error("wf_people: failed to persist Character {} in map {}: {}",
                        character.globalId, entry.getKey().name, ex.toString());
                return false;
            }
        }
        return false;
    }

    /** Persist canonical Character ledgers after a changed player inventory snapshot. */
    /**
     * Replays a world-scoped write-ahead journal before any Character partition is loaded.
     * This makes cross-registry succession durable even when estate dependencies form a cycle.
     */
    private static void recoverRegistryJournal(MinecraftServer server) throws Exception {
        Path root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize();
        Path journalFile = root.resolve("worldforge").resolve("wf_people_registry_journal.json");
        if (!Files.exists(journalFile)) return;
        Object parsed = Json.parse(Files.readString(journalFile));
        if (!(parsed instanceof Map<?, ?> journal)
                || !"wf-people-registry-journal/1".equals(journal.get("format"))
                || !(journal.get("files") instanceof List<?> files))
            throw new IllegalStateException("Character registry write-ahead journal is malformed");
        for (Object item : files) {
            if (!(item instanceof Map<?, ?> record)
                    || !(record.get("path") instanceof String relative)
                    || !(record.get("content") instanceof String content))
                throw new IllegalStateException("Character registry write-ahead journal entry is malformed");
            Path target = root.resolve(relative).normalize();
            if (!target.startsWith(root) || target.equals(journalFile))
                throw new IllegalStateException("Character registry journal contains an unsafe target path");
            writeAtomic(target, content);
        }
        Files.deleteIfExists(journalFile);
        LOGGER.warn("wf_people: recovered interrupted cross-registry Character save from write-ahead journal");
    }

    private static boolean persistRegistriesWithJournal(MinecraftServer server,
            List<CharacterRegistry> registries,
            java.util.IdentityHashMap<CharacterRegistry, MapData> mapOwners,
            java.util.IdentityHashMap<CharacterRegistry, String> dimensionOwners) {
        try {
            Path root = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT).toAbsolutePath().normalize();
            List<Map<String, Object>> files = new ArrayList<>();
            java.util.Set<CharacterRegistry> seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (CharacterRegistry registry : registries) {
                if (!seen.add(registry)) continue;
                Path target;
                if (registry == PLAYER_REGISTRY) {
                    target = root.resolve("worldforge").resolve("wf_players.json");
                } else if (registry == WORLD_REGISTRY) {
                    target = root.resolve("worldforge").resolve("wf_people_world.json");
                } else if (dimensionOwners.containsKey(registry)) {
                    target = dimensionRegistryFile(server, dimensionOwners.get(registry));
                } else {
                    MapData map = mapOwners.get(registry);
                    if (map == null) throw new IllegalStateException("Character registry has no durable owner");
                    target = EditorManager.overlayDir(server, map).resolve("wf_people.json");
                }
                target = target.toAbsolutePath().normalize();
                if (!target.startsWith(root)) throw new IllegalStateException("Character registry path escapes world save");
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("path", root.relativize(target).toString().replace('\\', '/'));
                entry.put("content", registry.toJson());
                files.add(entry);
            }
            Map<String, Object> journal = new LinkedHashMap<>();
            journal.put("format", "wf-people-registry-journal/1");
            journal.put("files", files);
            Path journalFile = root.resolve("worldforge").resolve("wf_people_registry_journal.json");
            writeAtomic(journalFile, Json.write(journal));
            for (Map<String, Object> entry : files) {
                Path target = root.resolve(String.valueOf(entry.get("path"))).normalize();
                writeAtomic(target, String.valueOf(entry.get("content")));
            }
            Files.deleteIfExists(journalFile);
            LOGGER.warn("wf_people: cross-registry estate dependency cycle resolved with durable journaled snapshot");
            return true;
        } catch (Exception ex) {
            LOGGER.error("wf_people: journaled Character save failed; recovery journal is retained when available: {}", ex.toString(), ex);
            return false;
        }
    }

    static boolean persistAllRegistries(MinecraftServer server) {
        return persistAllRegistries(server, true);
    }

    private static boolean persistAllRegistries(MinecraftServer server, boolean checkpointWal) {
        if (server == null || !playerRegistryAvailable) return false;

        List<CharacterRegistry> registries = new ArrayList<>();
        registries.add(PLAYER_REGISTRY);
        registries.add(WORLD_REGISTRY);
        java.util.IdentityHashMap<CharacterRegistry, MapData> mapOwners = new java.util.IdentityHashMap<>();
        java.util.IdentityHashMap<CharacterRegistry, String> dimensionOwners = new java.util.IdentityHashMap<>();
        for (Map.Entry<String, CharacterRegistry> entry : DIMENSION_REGISTRIES.entrySet()) {
            registries.add(entry.getValue());
            dimensionOwners.put(entry.getValue(), entry.getKey());
        }
        for (Map.Entry<MapData, CharacterRegistry> entry : REGS.entrySet()) {
            registries.add(entry.getValue());
            mapOwners.put(entry.getValue(), entry.getKey());
        }

        // Recipient partitions must reach disk before source partitions. If a crash occurs
        // between two atomic file replacements, the incoming marker is then enough to finish
        // clearing the deceased source on the next startup.
        java.util.IdentityHashMap<CharacterRegistry, Set<CharacterRegistry>> outgoing = new java.util.IdentityHashMap<>();
        java.util.IdentityHashMap<CharacterRegistry, Integer> indegree = new java.util.IdentityHashMap<>();
        for (CharacterRegistry registry : registries) {
            outgoing.put(registry, new HashSet<>());
            indegree.put(registry, 0);
        }
        // The authority keeps a sparse UUID index of incoming estate markers. Do not
        // materialize every heir just to discover cross-partition save dependencies.
        for (CharacterAuthority.EstateIncoming incoming : AUTHORITY.pendingEstateIncoming()) {
            CharacterRegistry recipientRegistry = AUTHORITY.registryForGlobal(incoming.heirGlobalId());
            CharacterRegistry sourceRegistry = AUTHORITY.registryForGlobal(incoming.deceasedGlobalId());
            if (recipientRegistry == null || sourceRegistry == null) return false;
            if (sourceRegistry != recipientRegistry
                    && outgoing.get(recipientRegistry).add(sourceRegistry))
                indegree.put(sourceRegistry, indegree.getOrDefault(sourceRegistry, 0) + 1);
        }

        // Inventory WAL dependencies are also sparse UUID pairs. Avoid a second
        // population-wide Character scan during coordinated world saves.
        for (CharacterAuthority.InventoryTransfer transfer : AUTHORITY.pendingInventoryTransfers()) {
            CharacterRegistry sourceRegistry = AUTHORITY.registryForGlobal(transfer.sourceGlobalId());
            CharacterRegistry destinationRegistry = AUTHORITY.registryForGlobal(transfer.destinationGlobalId());
            if (sourceRegistry == null || destinationRegistry == null) return false;
            if (sourceRegistry != destinationRegistry
                    && outgoing.get(destinationRegistry).add(sourceRegistry))
                indegree.put(sourceRegistry, indegree.getOrDefault(sourceRegistry, 0) + 1);
        }

        java.util.ArrayDeque<CharacterRegistry> ready = new java.util.ArrayDeque<>();
        for (CharacterRegistry registry : registries)
            if (indegree.getOrDefault(registry, 0) == 0) ready.addLast(registry);
        List<CharacterRegistry> ordered = new ArrayList<>();
        while (!ready.isEmpty()) {
            CharacterRegistry registry = ready.removeFirst();
            ordered.add(registry);
            for (CharacterRegistry source : outgoing.getOrDefault(registry, Set.of())) {
                int nextDegree = indegree.get(source) - 1;
                indegree.put(source, nextDegree);
                if (nextDegree == 0) ready.addLast(source);
            }
        }
        if (ordered.size() != registries.size()) {
            LOGGER.warn("wf_people: active estate dependency cycle detected; committing one write-ahead registry snapshot");
            if (!persistRegistriesWithJournal(server, registries, mapOwners, dimensionOwners)) return false;
            if (!finalizeCommittedEstateTransfers(server, registries, mapOwners, dimensionOwners)) return false;
            if (checkpointWal) {
                try { for (CharacterRegistry registry : registries) checkpointCharacterWal(registry); }
                catch (Exception checkpointFailure) {
                    LOGGER.error("wf_people: journaled snapshot committed but Character WAL checkpoint failed", checkpointFailure);
                    return false;
                }
            } else {
                LOGGER.info("wf_people: shutdown snapshot committed; durable Character WAL retained for startup replay");
            }
            return true;
        }

        for (CharacterRegistry registry : ordered) {
            try {
                if (registry == PLAYER_REGISTRY) {
                    Path playerFile = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                            .resolve("worldforge").resolve("wf_players.json");
                    writeAtomic(playerFile, PLAYER_REGISTRY);
                } else if (registry == WORLD_REGISTRY) {
                    Path worldFile = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                            .resolve("worldforge").resolve("wf_people_world.json");
                    writeAtomic(worldFile, WORLD_REGISTRY);
                } else if (dimensionOwners.containsKey(registry)) {
                    writeAtomic(dimensionRegistryFile(server, dimensionOwners.get(registry)), registry);
                } else {
                    MapData map = mapOwners.get(registry);
                    if (map == null) return false;
                    Path dir = EditorManager.overlayDir(server, map);
                    writeAtomic(dir.resolve("wf_people.json"), registry);
                }
            } catch (Exception ex) {
                if (registry == PLAYER_REGISTRY) {
                    playerRegistryAvailable = false;
                    LOGGER.error("wf_people: failed to save player Character registry; further Genesis identity writes are disabled: {}", ex.toString());
                } else {
                    MapData map = mapOwners.get(registry);
                    String dimension = dimensionOwners.get(registry);
                    if (dimension != null)
                        LOGGER.error("wf_people: failed to save Character partition for dimension '{}': {}", dimension, ex.toString());
                    else
                        LOGGER.error("wf_people: не удалось сохранить людей карты '{}': {}",
                                map == null ? "unknown" : map.name, ex.toString());
                }
                return false;
            }
        }
        if (!finalizeCommittedEstateTransfers(server, registries, mapOwners, dimensionOwners)) return false;
        // Retire WAL records only after every owner snapshot and estate receipt is durable.
        // During shutdown keep the already-forced journal frames; startup applies them
        // after the snapshot, avoiding a population-sized fsync loop on the server thread.
        if (checkpointWal) {
            try { for (CharacterRegistry registry : registries) checkpointCharacterWal(registry); }
            catch (Exception checkpointFailure) {
                LOGGER.error("wf_people: snapshots committed but Character WAL checkpoint failed; replay remains safe", checkpointFailure);
                return false;
            }
        } else {
            LOGGER.info("wf_people: shutdown snapshot committed; durable Character WAL retained for startup replay");
        }
        return true;
    }

    /** Retire pending estate markers only after every source and recipient snapshot is durable. */
    private static boolean finalizeCommittedEstateTransfers(MinecraftServer server,
            List<CharacterRegistry> registries,
            java.util.IdentityHashMap<CharacterRegistry, MapData> mapOwners,
            java.util.IdentityHashMap<CharacterRegistry, String> dimensionOwners) {
        Set<CharacterRegistry> changed = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        List<CharacterAuthority.EstateIncoming> finalized = new ArrayList<>();
        for (CharacterAuthority.EstateIncoming incoming : AUTHORITY.pendingEstateIncoming()) {
            String heirGlobalId = incoming.heirGlobalId();
            String sourceGlobalId = incoming.deceasedGlobalId();
            CharacterRegistry sourceRegistry = AUTHORITY.registryForGlobal(sourceGlobalId);
            if (sourceRegistry == null || AUTHORITY.registryForGlobal(heirGlobalId) == null) return false;
            boolean committed = CharacterAccessService.mutateGlobalsIfChanged(AUTHORITY,
                    List.of(heirGlobalId, sourceGlobalId), people -> {
                Character heir = people.get(heirGlobalId);
                Character deceased = people.get(sourceGlobalId);
                String transferId = null;
                for (Map.Entry<String, Object> property : heir.props.entrySet()) {
                    if (property.getKey().startsWith("estate.incoming.")
                            && sourceGlobalId.equals(property.getValue())) {
                        transferId = property.getKey().substring("estate.incoming.".length());
                        break;
                    }
                }
                if (transferId == null
                        || !transferId.equals(deceased.props.get("estate.transfer_pending"))
                        || !heirGlobalId.equals(deceased.props.get("estate.recipient_global_id"))) return false;
                deceased.props.put("estate.transfer_receipt", transferId);
                deceased.props.remove("estate.transfer_pending");
                return true;
            });
            if (committed) {
                finalized.add(incoming);
                changed.add(sourceRegistry);
            }
        }
        for (CharacterRegistry registry : changed) {
            try {
                if (registry == PLAYER_REGISTRY) {
                    Path file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                            .resolve("worldforge").resolve("wf_players.json");
                    writeAtomic(file, registry);
                } else if (registry == WORLD_REGISTRY) {
                    Path file = server.getWorldPath(net.minecraft.world.level.storage.LevelResource.ROOT)
                            .resolve("worldforge").resolve("wf_people_world.json");
                    writeAtomic(file, registry);
                } else if (dimensionOwners.containsKey(registry)) {
                    writeAtomic(dimensionRegistryFile(server, dimensionOwners.get(registry)), registry);
                } else {
                    MapData map = mapOwners.get(registry);
                    if (map == null) throw new IllegalStateException("Estate source registry has no durable owner");
                    writeAtomic(EditorManager.overlayDir(server, map).resolve("wf_people.json"), registry);
                }
            } catch (Exception ex) {
                LOGGER.error("wf_people: could not finalize committed estate receipts: {}", ex.toString(), ex);
                return false;
            }
        }
        for (CharacterAuthority.EstateIncoming incoming : finalized)
            AUTHORITY.clearEstateIncoming(incoming.heirGlobalId(), incoming.deceasedGlobalId());
        return true;
    }

    @SubscribeEvent
    public void onStopping(ServerStoppingEvent e) {
        NpcSpawner.clearRuntimeState();
        identityPartitionsReady = false;
        saveAll(e.getServer());
        closeCharacterWals();
        // Do not replace static Character registries during ServerStopping. Entity removal
        // and other addon shutdown hooks may still be closing scoped leases at this point.
        // saveAll() above has already committed the durable state; the next server start
        // performs the generation reset after the previous world's entities are gone.
        for (Map.Entry<MapData, CharacterRegistry> entry : REGS.entrySet()) {
            int active = entry.getValue().activeAccessLeaseCount();
            if (active != 0)
                LOGGER.warn("wf_people: shutdown retained {} scoped Character leases for map '{}'; registry replacement deferred",
                        active, entry.getKey().name);
        }
        int worldLeases = WORLD_REGISTRY.activeAccessLeaseCount();
        int playerLeases = PLAYER_REGISTRY.activeAccessLeaseCount();
        if (worldLeases != 0 || playerLeases != 0)
            LOGGER.warn("wf_people: shutdown retained scoped leases: world={} player={}; no in-memory registry replacement attempted",
                    worldLeases, playerLeases);
        REGS.clear();
        DIMENSION_REGISTRIES.clear();
        PLAYER_CHARACTERS.clear();
        AUTHORITY.clear();
        FLAGS.clear();
    }

    @SubscribeEvent
    public void onTick(TickEvent.ServerTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        ticks++;
        try {
            long currentWorldDay = RuntimeStressLab.populationTargetDay(WorldForgeApi.clock().dayNumber());
            YEAR = WorldForgeApi.clock().year();
            boolean rustOwnsPopulation = tryRustPopulationCompute(e.getServer(), currentWorldDay, YEAR);
            long registryGeneration = populationRegistryGeneration;
            if (!rustOwnsPopulation && (currentWorldDay > populationProcessedDay
                    || populationFallbackGeneration != registryGeneration)) {
                long fallbackStartDay = populationBaselineDay == Long.MIN_VALUE ? currentWorldDay : populationBaselineDay;
                boolean fallbackComplete = advancePopulationFallbackBatch(
                        currentWorldDay, fallbackStartDay, YEAR, registryGeneration);
                if (fallbackComplete) {
                    populationProcessedDay = Math.max(populationProcessedDay, currentWorldDay);
                    populationFallbackGeneration = registryGeneration;
                }
            }
            if (ticks % SPAWN_EVERY == 0) NpcSpawner.pass(e.getServer());
            if (ticks % 20 == 0) regenerateNpcResources(e.getServer());
            if (ticks % 20 == 0 && !Boolean.getBoolean("wf.acceptance.contour02"))
                socialInitiatives(e.getServer());
            if (ticks % DIRTY_SAVE_INTERVAL_TICKS == 0) {
                serviceDirtyPersistence(e.getServer());
                servicePendingBereavement();
            }
            if (identityPartitionsReady && ticks % EVICTION_INTERVAL_TICKS == 0)
                serviceCharacterEviction(e.getServer());
            // Routine Character mutations are already committed to the per-partition WAL
            // by persistCharacter(). A population-wide JSON checkpoint here serialized every
            // Character on the server thread and stalled the tick loop at scale. Keep full
            // coordinated snapshots for explicit cross-partition transactions and shutdown.
        } catch (Exception ex) {
            LOGGER.error("wf_people: ошибка тика: {}", ex.toString());
        }
    }


    /** Server-authoritative mana/stamina regeneration for loaded canonical NPC bodies only. */
    private static void regenerateNpcResources(MinecraftServer server) {
        if (server == null) return;
        for (Map.Entry<UUID, Mob> entry : LIVE_COMBAT_BODIES.entrySet()) {
                Mob mob = entry.getValue();
                if (mob == null || !mob.isAlive() || mob.level().getServer() != server
                        || !mob.getPersistentData().contains("wf_people_character", net.minecraft.nbt.Tag.TAG_STRING)) {
                    if (mob != null) LIVE_COMBAT_BODIES.remove(entry.getKey(), mob);
                    else LIVE_COMBAT_BODIES.remove(entry.getKey());
                    continue;
                }
                var data = mob.getPersistentData();
                double manaMax = Math.max(0.0D, data.getDouble("wf_people_mana_max"));
                double mana = Math.max(0.0D, Math.min(manaMax, data.getDouble("wf_people_mana")));
                double manaRegen = Math.max(0.0D, Math.min(100.0D, data.getDouble("wf_people_mana_regen")));
                double staminaMax = Math.max(0.0D, data.getDouble("wf_people_stamina_max"));
                double stamina = Math.max(0.0D, Math.min(staminaMax, data.getDouble("wf_people_stamina")));
                double staminaRegen = Math.max(0.0D, Math.min(100.0D, data.getDouble("wf_people_stamina_regen")));
                if (mana < manaMax) data.putDouble("wf_people_mana", Math.min(manaMax, mana + manaRegen));
                if (stamina < staminaMax) data.putDouble("wf_people_stamina", Math.min(staminaMax, stamina + staminaRegen));
        }
    }

    /**
     * Applies deferred death memories from UUID queues only. Each pass visits at most two
     * partitions and processes at most sixteen recipients, independent of world population.
     */
    private static void servicePendingBereavement() {
        List<CharacterRegistry> registries = populationFallbackRegistries(populationRegistryGeneration);
        int count = registries.size();
        if (count == 0) return;
        int visits = Math.min(2, count);
        int perPartitionBudget = Math.max(1, 16 / visits);
        for (int offset = 0; offset < visits; offset++) {
            int index = (bereavementPartitionCursor + offset) % count;
            CharacterRegistry registry = registries.get(index);
            if (registry.pendingBereavementEvents() > 0)
                registry.processPendingBereavementBatch(perPartitionBudget);
        }
        bereavementPartitionCursor = (bereavementPartitionCursor + visits) % count;
    }

    /**
     * Production dirty-save scheduler. It visits a bounded round-robin window of the cached
     * canonical partition snapshot; it never walks Characters or rebuilds the registry set
     * on every tick. Serialization and queue admission are capped by both count and bytes.
     */
    private static void serviceDirtyPersistence(MinecraftServer server) {
        if (server == null) return;
        long registryGeneration = populationRegistryGeneration;
        List<CharacterRegistry> registries = populationFallbackRegistries(registryGeneration);
        if (registries.isEmpty()) return;
        if (dirtySaveRegistryGeneration != registryGeneration) {
            dirtySaveRegistryGeneration = registryGeneration;
            dirtySavePartitionCursor = 0;
            dirtySaveFailureObserved.clear();
        }

        int partitionVisits = Math.min(DIRTY_SAVE_MAX_PARTITIONS_PER_PASS, registries.size());
        int remainingCharacters = DIRTY_SAVE_MAX_CHARACTERS_PER_PASS;
        long remainingBytes = DIRTY_SAVE_MAX_BYTES_PER_PASS;
        long submittedThisPass = 0L;
        long failedThisPass = 0L;
        long pendingObserved = 0L;
        long bytesUsed = 0L;

        for (int visit = 0; visit < partitionVisits && remainingCharacters > 0 && remainingBytes > 0; visit++) {
            int index = (dirtySavePartitionCursor + visit) % registries.size();
            CharacterRegistry registry = registries.get(index);
            CharacterPersistenceCoordinator persistence = registry.access().persistenceCoordinator();
            if (persistence == null) continue;

            CharacterPersistenceCoordinator.DirtyMetrics before = persistence.dirtyMetrics();
            long previouslyObservedFailures = dirtySaveFailureObserved.getOrDefault(registry, 0L);
            failedThisPass += Math.max(0L, before.failed() - previouslyObservedFailures);
            dirtySaveFailureObserved.put(registry, before.failed());
            pendingObserved += before.pending();
            if (before.pending() == 0) continue;

            int remainingVisits = partitionVisits - visit;
            int fairCharacterShare = (remainingCharacters + remainingVisits - 1) / remainingVisits;
            int countBudget = Math.min(DIRTY_SAVE_MAX_CHARACTERS_PER_PARTITION, fairCharacterShare);
            long byteBudget = Math.min(DIRTY_SAVE_MAX_BYTES_PER_PARTITION, remainingBytes);
            java.util.concurrent.atomic.AtomicLong partitionBytes = new java.util.concurrent.atomic.AtomicLong();
            java.util.concurrent.atomic.AtomicLong passBytes = new java.util.concurrent.atomic.AtomicLong(bytesUsed);
            int accepted = persistence.persistDirtyBatch(globalId -> {
                try (dev.worldforge.people.CharacterAccessService.Lease lease =
                             registry.access().acquireGlobal(globalId)) {
                    if (lease == null)
                        throw new IllegalStateException("Dirty Character identity is absent from its canonical registry: " + globalId);
                    byte[] payload = registry.toJsonRecord(lease.get()).getBytes(StandardCharsets.UTF_8);
                    long local = partitionBytes.get();
                    long global = passBytes.get();
                    if (payload.length > byteBudget - local || payload.length > DIRTY_SAVE_MAX_BYTES_PER_PASS - global)
                        throw new CharacterPersistenceCoordinator.DirtyBatchBudgetExceededException(
                                "Server dirty-save byte budget reached");
                    partitionBytes.addAndGet(payload.length);
                    passBytes.addAndGet(payload.length);
                    return payload;
                }
            }, countBudget, byteBudget);

            long writtenBytes = partitionBytes.get();
            bytesUsed += writtenBytes;
            remainingBytes -= writtenBytes;
            remainingCharacters -= accepted;
            submittedThisPass += accepted;
            CharacterPersistenceCoordinator.DirtyMetrics after = persistence.dirtyMetrics();
            long observedFailures = dirtySaveFailureObserved.getOrDefault(registry, before.failed());
            failedThisPass += Math.max(0L, after.failed() - observedFailures);
            dirtySaveFailureObserved.put(registry, after.failed());
        }
        dirtySavePartitionCursor = (dirtySavePartitionCursor + partitionVisits) % registries.size();
        dirtySavePasses++;

        if (ticks - dirtySaveLastLogTick >= 1200) {
            dirtySaveLastLogTick = ticks;
            LOGGER.info("wf_people: dirty-save scheduler passes={} partitions={} submitted={} failed={} pendingObserved={} bytes={} maxCharacters={} maxBytes={} cursor={}",
                    dirtySavePasses, partitionVisits, submittedThisPass, failedThisPass, pendingObserved,
                    bytesUsed, DIRTY_SAVE_MAX_CHARACTERS_PER_PASS, DIRTY_SAVE_MAX_BYTES_PER_PASS,
                    dirtySavePartitionCursor);
        }
    }

    /**
     * Releases idle Character objects only after their own WAL generation and addressable
     * checkpoint are durable. Physical NPCs inside the player retention radius are protected;
     * leases, transaction pins and dirty-queue entries are checked again by evictMaterialized.
     * Every pass has fixed inspection/eviction budgets and never walks the full population.
     */
    private static void serviceCharacterEviction(MinecraftServer server) {
        if (server == null || !identityPartitionsReady) return;
        long generation = populationRegistryGeneration;
        List<CharacterRegistry> registries = populationFallbackRegistries(generation);
        if (registries.isEmpty()) return;

        Map<CharacterRegistry, Set<String>> playerProtected = new java.util.IdentityHashMap<>();
        for (ServerLevel level : server.getAllLevels()) {
            CharacterRegistry registry = peek(level);
            if (registry == null || registry == PLAYER_REGISTRY) continue;
            for (ServerPlayer player : level.players()) {
                AABB area = player.getBoundingBox().inflate(NpcSpawner.FAR + 2.0);
                for (WFNpc body : level.getEntitiesOfClass(WFNpc.class, area)) {
                    String localId = body.characterId();
                    if (localId != null && !localId.isBlank())
                        playerProtected.computeIfAbsent(registry, ignored -> new HashSet<>()).add(localId);
                }
            }
        }
        // A player-controlled Character may be represented by the player entity rather
        // than WFNpc. Keep its canonical identity resident while that account is online.
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            String globalId = PLAYER_CHARACTERS.get(player.getUUID().toString());
            if (globalId == null) continue;
            CharacterRegistry owner = AUTHORITY.registryForGlobal(globalId);
            if (owner == null || owner == PLAYER_REGISTRY) continue;
            String localId = owner.localIdForGlobalId(globalId);
            if (localId != null)
                playerProtected.computeIfAbsent(owner, ignored -> new HashSet<>()).add(localId);
        }

        int visits = Math.min(EVICTION_PARTITIONS_PER_PASS, registries.size());
        int seeded = 0;
        int inspected = 0;
        int evicted = 0;
        int refused = 0;
        int failures = 0;
        for (int visit = 0; visit < visits; visit++) {
            int index = Math.floorMod(evictionPartitionCursor + visit, registries.size());
            CharacterRegistry registry = registries.get(index);
            if (registry == PLAYER_REGISTRY) continue;
            seeded += registry.seedEvictionCandidates(EVICTION_SEED_IDS_PER_PARTITION);
            List<String> candidates = registry.pollEvictionCandidates(
                    EVICTION_CANDIDATES_PER_PARTITION, EVICTION_MIN_IDLE_NANOS);
            Set<String> protectedIds = playerProtected.getOrDefault(registry, Set.of());
            for (String localId : candidates) {
                inspected++;
                if (protectedIds.contains(localId)) {
                    registry.requeueEvictionCandidate(localId);
                    refused++;
                    continue;
                }
                String globalId = registry.globalIdForLocalId(localId);
                if (globalId == null) {
                    refused++;
                    continue;
                }
                try {
                    if (registry.evictMaterialized(globalId)) evicted++;
                    else {
                        registry.requeueEvictionCandidate(localId);
                        refused++;
                    }
                } catch (java.io.IOException failure) {
                    registry.requeueEvictionCandidate(localId);
                    failures++;
                    LOGGER.error("wf_people: physical Character eviction failed; identity retained globalId={}",
                            globalId, failure);
                }
            }
        }
        evictionPartitionCursor = (evictionPartitionCursor + rotationStride(visits, registries.size())) % registries.size();
        evictionPasses++;
        evictionCount += evicted;
        if (ticks - evictionLastLogTick >= 1200) {
            evictionLastLogTick = ticks;
            int materialized = 0;
            int queued = 0;
            int activeLeases = 0;
            int identities = 0;
            for (CharacterRegistry registry : registries) {
                if (registry == PLAYER_REGISTRY) continue;
                materialized += registry.materializedSize();
                queued += registry.evictionCandidateCount();
                activeLeases += registry.activeAccessLeaseCount();
                identities += registry.size();
            }
            LOGGER.info("wf_people: eviction passes={} evictedTotal={} thisPass={} seeded={} inspected={} refused={} failures={} identities={} materialized={} activeLeases={} candidates={} partitionsVisited={} cursor={} intervalTicks={} seedBudget={} evictionBudget={}",
                    evictionPasses, evictionCount, evicted, seeded, inspected, refused, failures,
                    identities, materialized, activeLeases, queued, visits, evictionPartitionCursor, EVICTION_INTERVAL_TICKS,
                    EVICTION_SEED_IDS_PER_PARTITION, EVICTION_CANDIDATES_PER_PARTITION);
        }
    }

    /**
     * Advances all canonical partitions under one server-wide budget. Partitions are visited
     * round-robin so a large first registry cannot monopolize the tick or starve later dimensions.
     */
    private static List<CharacterRegistry> populationFallbackRegistries(long registryGeneration) {
        if (populationFallbackSnapshotGeneration == registryGeneration)
            return populationFallbackRegistrySnapshot;
        synchronized (PeopleMod.class) {
            if (populationFallbackSnapshotGeneration == registryGeneration)
                return populationFallbackRegistrySnapshot;
            List<Map.Entry<MapData, CharacterRegistry>> mapEntries = new ArrayList<>(REGS.entrySet());
            mapEntries.sort(java.util.Comparator.comparing(entry -> entry.getKey().name));
            List<Map.Entry<String, CharacterRegistry>> dimensionEntries =
                    new ArrayList<>(DIMENSION_REGISTRIES.entrySet());
            dimensionEntries.sort(Map.Entry.comparingByKey());
            List<CharacterRegistry> registries = new ArrayList<>(
                    mapEntries.size() + dimensionEntries.size() + 2);
            Set<CharacterRegistry> seen =
                    java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Map.Entry<MapData, CharacterRegistry> entry : mapEntries) {
                CharacterRegistry registry = entry.getValue();
                if (registry != null && seen.add(registry)) registries.add(registry);
            }
            for (Map.Entry<String, CharacterRegistry> entry : dimensionEntries) {
                CharacterRegistry registry = entry.getValue();
                if (registry != null && seen.add(registry)) registries.add(registry);
            }
            if (seen.add(WORLD_REGISTRY)) registries.add(WORLD_REGISTRY);
            if (seen.add(PLAYER_REGISTRY)) registries.add(PLAYER_REGISTRY);
            populationFallbackRegistrySnapshot = List.copyOf(registries);
            populationFallbackSnapshotGeneration = registryGeneration;
            return populationFallbackRegistrySnapshot;
        }
    }

    /**
     * Advances all canonical partitions under one server-wide budget. A stable snapshot avoids
     * per-tick map copies; a sliding round-robin window prevents starvation even when partitions
     * outnumber the budget (advancing by the window size could cycle over only a subset).
     */
    private static int rotationStride(int minimum, int size) {
        if (size <= 1) return 1;
        int stride = Math.max(1, Math.min(minimum, size - 1));
        while (stride < size && gcd(stride, size) != 1) stride++;
        return stride < size ? stride : 1;
    }

    private static int gcd(int a, int b) {
        while (b != 0) { int next = a % b; a = b; b = next; }
        return Math.abs(a);
    }

    private static boolean advancePopulationFallbackBatch(long targetWorldDay, long fallbackStartDay,
                                                          int year, long registryGeneration) {
        List<CharacterRegistry> registries = populationFallbackRegistries(registryGeneration);
        int count = registries.size();
        if (count == 0) return true;

        if (populationFallbackCursorGeneration != registryGeneration) {
            populationFallbackRegistryCursor = 0;
            populationFallbackCursorGeneration = registryGeneration;
        }
        int visitCount = Math.min(count, POPULATION_FALLBACK_BUDGET_PER_TICK);
        int start = Math.floorMod(populationFallbackRegistryCursor, count);
        int baseBudget = POPULATION_FALLBACK_BUDGET_PER_TICK / visitCount;
        int extra = POPULATION_FALLBACK_BUDGET_PER_TICK % visitCount;
        for (int offset = 0; offset < visitCount; offset++) {
            CharacterRegistry registry = registries.get((start + offset) % count);
            int budget = baseBudget + (offset < extra ? 1 : 0);
            PopulationSimulation.advanceToWorldDayBatch(
                    registry, targetWorldDay, fallbackStartDay, year, budget);
        }
        // Completion is global, not "all partitions visited this tick". This matters when
        // there are more partitions than the per-tick window: completed cursors remain durable
        // in memory while the sliding window advances through the remaining partitions.
        boolean complete = true;
        for (CharacterRegistry registry : registries) {
            PopulationSimulation.WorldDayProgress progress =
                    PopulationSimulation.worldDayProgress(registry);
            if (progress == null || progress.targetDay() != targetWorldDay
                    || progress.membershipGeneration() != registry.membershipGeneration()
                    || progress.catchUpPass() || progress.nextIndex() < registry.size()) {
                complete = false;
                break;
            }
        }
        // If every registry fits, revisit all of them next tick. Otherwise slide one position
        // so every partition is guaranteed to enter the bounded window.
        populationFallbackRegistryCursor = count <= POPULATION_FALLBACK_BUDGET_PER_TICK
                ? 0 : (start + rotationStride(visitCount, count)) % count;
        return complete;
    }

    private static boolean tryRustPopulationCompute(MinecraftServer server,long worldDay,int year) {
        // Contour 02 tests PeopleMod production scheduling with its bounded Java fallback.
        // Native WorldSim compute is covered separately and in full integration.
        if (Boolean.getBoolean("wf.acceptance.contour02")) return false;
        if (!ModList.get().isLoaded("wf_worldsim")) return false;
        try {
            Class<?> coordinator = Class.forName("dev.worldforge.worldsim.mc.PopulationComputeCoordinator");
            Object result = coordinator.getMethod("tick", MinecraftServer.class, long.class, int.class)
                    .invoke(null, server, worldDay, year);
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException | LinkageError failure) {
            // Fail closed: never run Java while an optional native pipeline may still own this interval.
            LOGGER.error("wf_people: optional WorldSim population coordinator failed; Java population fallback is held to prevent double execution", failure);
            return true;
        }
    }

    public static long populationProcessedDay() { return populationProcessedDay; }
    /** Stable world-save baseline for legacy Characters without per-Character receipts. */
    public static long populationBaselineDay() { return populationBaselineDay; }
    public static long populationRegistryGeneration() { return populationRegistryGeneration; }
    public static void markPopulationProcessed(long worldDay) {
        if (worldDay > populationProcessedDay) populationProcessedDay = worldDay;
    }

    /**
     * Optional NPC-initiated conversation. Runs only for explicitly configured characters
     * or characters with unresolved semantic obligations. A per-character/player cooldown
     * prevents repeated popups.
     */
    private static void socialInitiatives(MinecraftServer server) {
        if (!dialogueLoaded()) return;
        for (ServerLevel level : server.getAllLevels()) {
            CharacterRegistry registry = peek(level);
            if (registry == null) continue;
            MapData map = EditorManager.dataFor(level);
            if (map == null || map.titles == null) continue;
            for (ServerPlayer player : level.players()) {
                if (DialogueHook.hasSession(player)) continue;
                List<WFNpc> nearby = level.getEntitiesOfClass(WFNpc.class, player.getBoundingBox().inflate(3.0));
                for (WFNpc body : nearby) {
                    if (player.distanceToSqr(body) > 9.0) continue;
                    try (dev.worldforge.people.CharacterAccessService.Lease lease =
                                 registry.access().acquire(body.characterId())) {
                        if (lease == null) continue;
                        Character person = lease.get();
                        if (!person.alive) continue;
                        Object configured = person.props.get("social.initiative_dialogue");
                        if (!(configured instanceof String dialogueId) || dialogueId.isBlank()) continue;
                        String intent = pendingSocialIntent(person);
                        if (!Boolean.TRUE.equals(person.props.get("social.initiative_enabled")) && intent.isEmpty()) continue;
                        Map<String,Object> cooldowns = new HashMap<>();
                        Object raw = person.props.get("social.initiative_cooldowns");
                        if (raw instanceof Map<?,?> values) for (Map.Entry<?,?> entry : values.entrySet())
                            if (entry.getKey() instanceof String key && entry.getValue() instanceof Number n) cooldowns.put(key,n.longValue());
                        String playerId = player.getUUID().toString();
                        Object last = cooldowns.get(playerId);
                        if (last instanceof Number n && ticks - n.longValue() < 2400) continue;
                        person.props.put("social.initiative_intent", intent.isEmpty() ? "greeting" : intent);
                        if (!DialogueHook.open(player, body, person, dialogueId, ROLES, map.titles,
                                FLAGS.computeIfAbsent(player.getUUID(), k -> new HashSet<>()))) continue;
                        // Dialogue initiation updates durable Character state. Route the
                        // cooldown/intent commit through the coordinator while the outer
                        // read lease still pins the exact object used by the dialogue session.
                        registry.access().mutate(body.characterId(), updated -> {
                            Map<String,Object> committedCooldowns = new HashMap<>();
                            Object committedRaw = updated.props.get("social.initiative_cooldowns");
                            if (committedRaw instanceof Map<?,?> values)
                                for (Map.Entry<?,?> entry : values.entrySet())
                                    if (entry.getKey() instanceof String key && entry.getValue() instanceof Number n)
                                        committedCooldowns.put(key, n.longValue());
                            committedCooldowns.put(playerId, ticks);
                            while (committedCooldowns.size() > 64) {
                                String oldest = null;
                                long oldestTick = Long.MAX_VALUE;
                                for (Map.Entry<String,Object> entry : committedCooldowns.entrySet()) {
                                    if (entry.getValue() instanceof Number value && value.longValue() < oldestTick) {
                                        oldest = entry.getKey();
                                        oldestTick = value.longValue();
                                    }
                                }
                                if (oldest == null) break;
                                committedCooldowns.remove(oldest);
                            }
                            updated.props.put("social.initiative_intent", intent.isEmpty() ? "greeting" : intent);
                            updated.props.put("social.initiative_cooldowns", committedCooldowns);
                        });
                        break;
                    }
                }
            }
        }
    }

    /** First unresolved promise/request/grievance category for a follow-up conversation. */
    private static String pendingSocialIntent(Character person) {
        Object raw = person.props.get("dialogue.memory");
        if (!(raw instanceof Map<?,?> root) || !(root.get("records") instanceof Map<?,?> records)) return "";
        for (String category : List.of("grievance", "request", "promise")) {
            String prefix = category + ".";
            for (Map.Entry<?,?> entry : records.entrySet()) {
                if (!(entry.getKey() instanceof String key) || !key.startsWith(prefix)
                        || !(entry.getValue() instanceof Map<?,?> record)) continue;
                if (!"open".equals(String.valueOf(record.get("status")))) continue;
                person.props.put("social.initiative_subject", String.valueOf(record.containsKey("text") ? record.get("text") : ""));
                return category + "_followup";
            }
        }
        return "";
    }

    @SubscribeEvent
    public void onCommands(RegisterCommandsEvent e) {
        PeopleCommands.register(e.getDispatcher());
        CharacterProfileCommands.register(e.getDispatcher());
    }

    // ------------------------------------------------------------------ вспомогательное

    /** "Имя Дом, Роль". */
    public static String label(Character c) {
        StringBuilder sb = new StringBuilder(c.name);
        if (!c.house.isEmpty()) sb.append(' ').append(c.house);
        else if (c.props.get("identity.surname") instanceof String surname && !surname.isBlank())
            sb.append(' ').append(surname);
        String role = roleName(c);
        if (!role.isEmpty()) sb.append(", ").append(role);
        return sb.toString();
    }

    public static String roleName(Character c) {
        for (Character.Post p : c.posts) {
            Role r = ROLES.get(p.role);
            if (r != null) return r.name;
        }
        return "";
    }

    /** Id диалога. Если wf_dialogue стоит, берётся из bridge.DialogueBridge, иначе по той же логике здесь (мост не трогаем без мода). */
    public static String dialogueId(Character c) {
        if (dialogueLoaded()) {
            try {
                return DialogueBridge.dialogueId(c, ROLES);
            } catch (Throwable t) {
                LOGGER.error("wf_people: DialogueBridge.dialogueId: {}", t.toString());
            }
        }
        Object own = c.props.get("dialogue");
        if (own != null) return String.valueOf(own);
        for (Character.Post p : c.posts) {
            Role r = ROLES.get(p.role);
            if (r != null && !r.dialogue.isEmpty()) return r.dialogue;
        }
        return "default";
    }

    /** Правый клик по телу. */
    static void interact(ServerPlayer sp, WFNpc npc) {
        ServerLevel level = sp.serverLevel();
        CharacterRegistry reg = registryFor(level);
        if (reg == null) {
            sp.sendSystemMessage(Component.literal("Незнакомец молчит."));
            return;
        }
        try (dev.worldforge.people.CharacterAccessService.Lease lease =
                     reg.access().acquire(npc.characterId())) {
            if (lease == null || !lease.get().alive) {
                sp.sendSystemMessage(Component.literal("Незнакомец молчит."));
                return;
            }
            Character c = lease.get();
            String did = dialogueId(c);
            NpcInteractEvent ev = new NpcInteractEvent(sp, npc, c, did);
            MinecraftForge.EVENT_BUS.post(ev);
            if (!ev.isHandled() && dialogueLoaded()) {
                MapData m = EditorManager.dataFor(level);
                Set<String> flags = FLAGS.computeIfAbsent(sp.getUUID(), k -> new HashSet<>());
                if (m != null && m.titles != null) {
                    if (DialogueHook.open(sp, npc, c, did, ROLES, m.titles, flags)) return;
                    if (!did.equals("default") && DialogueHook.open(sp, npc, c, "default", ROLES, m.titles, flags)) return;
                }
            }
            if (!ev.isHandled()) sp.sendSystemMessage(Component.literal(label(c)));
        }
    }

    static Map<String, Integer> tierIndex(TitleData d) {
        Map<String, Integer> out = new HashMap<>();
        for (TitleData.Tier t : d.tiers) out.put(t.key, t.index);
        return out;
    }
}
