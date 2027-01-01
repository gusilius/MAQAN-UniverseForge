package dev.worldforge.people.mc;

import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterDevelopment;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.mod.api.SimulationLod;
import dev.worldforge.mod.api.StatApi;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterInventory;
import dev.worldforge.people.CharacterStats;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;
import java.util.EnumSet;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

/** Тело персонажа: только изображение. Истина о человеке лежит в CharacterRegistry, здесь хранится лишь id. */
public class WFNpc extends PathfinderMob {
    private static final EntityDataAccessor<Integer> VARIANT = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> OWNER = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> CONTROLLER = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> CHARACTER = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> VISUAL_PROFILE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> VISUAL_ANIMATION_MAPPING = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> VISUAL_BIOLOGY = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> VISUAL_ORGANS = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> VISUAL_ORGAN_POTENTIAL = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Boolean> VISUAL_WORKING = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.BOOLEAN);
    /** Monotonic client-synchronized combat presentation events; not persisted across entity lifetime. */
    private static final EntityDataAccessor<Integer> ATTACK_SEQUENCE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> CONFIRMED_HIT_SEQUENCE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Boolean> COMBAT_STUNNED = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> COMBAT_STUN_SEQUENCE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> PROFESSION = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> RACE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> HOUSE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> CULTURE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> RARITY = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> TRAITS = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Integer> AGE = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> CHARACTER_LEVEL = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.INT);
    private static final double LEASH = 12.0;

    private String charId = "";
    /** Deduplicates vanilla swing and Epic Fight behavior callbacks in the same server tick. */
    private long lastAttackSequenceTick = Long.MIN_VALUE;
    private int postX, postZ;
    private boolean hasPost;
    private String ownerId="";
    private BlockPos commandedBlock;
    private final java.util.ArrayDeque<BlockPos> commandedBlocks = new java.util.ArrayDeque<>();
    private int commandedBlockMode; // 1 chop, 2 place from equipped BlockItem
    private boolean commandedBlockFailed;
    private long lastCommandedBlockAction = Long.MIN_VALUE;
    private BlockPos commandedProgressBlock;
    private int commandedBlockProgress;
    private double commandedWorkSkillMultiplier = 1.0D;
    private boolean hasCommandedMove;
    /** Bounded wing-powered travel layered over the existing path navigation. */
    private boolean biologicalFlightActive;
    private boolean biologicalFlightLanding;
    private int biologicalFlightTicks;
    private BlockPos biologicalLandingPos;
    /** Throttles collision-triggered route recovery to avoid pathfinder churn. */
    private long biologicalFlightRepathAt = Long.MIN_VALUE;
    /** Short grounded recovery window prevents follow refreshes from causing instant take-off. */
    private long biologicalFlightTakeoffBlockedUntil = Long.MIN_VALUE;
    private double commandedMoveX, commandedMoveZ;
    private double commandedFinalX, commandedFinalZ;
    /** Server-authoritative Shift-queued destinations; bounded and persisted with the NPC. */
    private final java.util.ArrayDeque<Vec3> queuedMoveOrders = new java.util.ArrayDeque<>();
    /** A player order permanently releases this body from its original post leash. */
    private boolean playerCommandOverridesPost;
    private boolean attackMoveOrder;
    private boolean patrolOrder;
    private boolean patrolReturning;
    private boolean holdPosition;
    private boolean guardOrder;
    /** Ephemeral start tick for the short manual-GUARD parry window; never persisted. */
    private long guardParryWindowStart = Long.MIN_VALUE;
    /** Ephemeral combat reaction; does not overwrite or persist the NPC's active order. */
    private long combatStunnedUntil = Long.MIN_VALUE;
    /** Persistent mixed-squad formation post and bounded local-combat anchor. */
    private boolean hasFormationHold;
    private double formationHoldX, formationHoldZ;
    private String followPlayerId = "";
    private double patrolOriginX, patrolOriginZ, patrolDestinationX, patrolDestinationZ;

    public WFNpc(EntityType<? extends WFNpc> type, Level level) {
        super(type, level);
        // Canonical Characters are not invulnerable: physical NPC bodies must
        // participate in Minecraft combat while their Character UUID remains the
        // durable identity. Health/death synchronization is handled by the existing
        // People lifecycle rather than by making the entity immune to damage.
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder attributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.25)
                .add(Attributes.ATTACK_DAMAGE, 2.0)
                .add(Attributes.FOLLOW_RANGE, 24.0);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(VARIANT, 0);
        this.entityData.define(OWNER, "");
        this.entityData.define(CONTROLLER, "");
        this.entityData.define(CHARACTER, "");
        this.entityData.define(VISUAL_PROFILE, "");
        this.entityData.define(VISUAL_ANIMATION_MAPPING, "");
        this.entityData.define(VISUAL_BIOLOGY, "");
        this.entityData.define(VISUAL_ORGANS, "");
        this.entityData.define(VISUAL_ORGAN_POTENTIAL, "");
        this.entityData.define(VISUAL_WORKING, false);
        this.entityData.define(ATTACK_SEQUENCE, 0);
        this.entityData.define(CONFIRMED_HIT_SEQUENCE, 0);
        this.entityData.define(COMBAT_STUNNED, false);
        this.entityData.define(COMBAT_STUN_SEQUENCE, 0);
        this.entityData.define(PROFESSION, "unassigned");
        this.entityData.define(RACE, "unassigned");
        this.entityData.define(HOUSE, "");
        this.entityData.define(CULTURE, "");
        this.entityData.define(RARITY, "COMMON");
        this.entityData.define(TRAITS, "");
        this.entityData.define(AGE, 0);
        this.entityData.define(CHARACTER_LEVEL, 1);
    }

    public int variant() { return this.entityData.get(VARIANT); }

    /** Map-local registry key retained for wf-people internal lookups and legacy compatibility. */
    public String characterId() { return charId; }
    /** Stable world-wide identity used by RTS, maps, UI and cross-module integrations. */
    public String globalCharacterId() { return this.entityData.get(CHARACTER); }
    private static final String ORGAN_ENERGY_KEY = "wf_biology_organ_energy";
    private static final double ORGAN_ENERGY_MAX = 100.0D;

    private double organPotential(String organ) {
        String encoded = visualOrganPotential();
        if (encoded == null || encoded.isBlank()) return 0.0D;
        for (String entry : encoded.split("\\|", -1)) {
            int separator = entry.indexOf(':');
            if (separator <= 0 || !entry.substring(0, separator).equals(organ)) continue;
            try {
                double value = Double.parseDouble(entry.substring(separator + 1));
                return Double.isFinite(value) ? Math.max(0.0D, Math.min(1.0D, value)) : 0.0D;
            } catch (NumberFormatException ignored) { return 0.0D; }
        }
        return 0.0D;
    }

    private double organMaturity(String organ) {
        if (!hasVisualOrgan(organ)) return 0.0D;
        double potential = organPotential(organ);
        double age = Math.max(0.0D, Math.min(10_000.0D, inspectorAge()));
        return Math.max(0.0D, Math.min(1.0D, age / 18.0D)) * potential;
    }

    private double organEnergy() {
        CompoundTag data = getPersistentData();
        if (!data.contains(ORGAN_ENERGY_KEY)) return ORGAN_ENERGY_MAX;
        return Math.max(0.0D, Math.min(ORGAN_ENERGY_MAX, data.getDouble(ORGAN_ENERGY_KEY)));
    }

    private void setOrganEnergy(double energy) {
        getPersistentData().putDouble(ORGAN_ENERGY_KEY,
                Math.max(0.0D, Math.min(ORGAN_ENERGY_MAX, energy)));
    }

    private boolean biologicalOrganActive(String organ, double minimumMaturity) {
        return organMaturity(organ) >= minimumMaturity;
    }

    /** Resolve biological senses from the canonical Origins tag provider; no duplicate race state is cached on the entity. */
    private double biologicalDetectionRange(double baseRange) {
        String id = characterId();
        if (id == null || id.isBlank()) return baseRange;
        String sense = StatApi.tag("n:" + id, "origin.primary_sense");
        double multiplier = switch (sense) {
            case "darkvision" -> 1.15D;
            case "echolocation" -> 1.25D;
            case "scent" -> 1.20D;
            case "vibration" -> 1.10D;
            case "thermal" -> 1.15D;
            default -> 1.0D;
        };
        if (biologicalOrganActive("antennae", 0.20D)) multiplier *= 1.0D + 0.15D * organMaturity("antennae");
        return Math.max(2.0D, Math.min(24.0D, baseRange * multiplier));
    }
    /** Client-synchronized visual-only profile ID; never changes physical entity identity. */
    public String visualProfileId() { return this.entityData.get(VISUAL_PROFILE); }
    public String visualAnimationMapping() { return this.entityData.get(VISUAL_ANIMATION_MAPPING); }
    /** Compact client-synchronized biology tags used only for deterministic visual profile selection. */
    public String visualBiologyProfile() { return this.entityData.get(VISUAL_BIOLOGY); }
    /** Canonical expressed optional organs, synchronized for the existing visual adapters. */
    public String visualOrganProfile() { return this.entityData.get(VISUAL_ORGANS); }
    /** Bounded genetic/developmental potential per organ, kept separate from expressed organs. */
    public String visualOrganPotential() { return this.entityData.get(VISUAL_ORGAN_POTENTIAL); }
    public boolean hasVisualOrgan(String organId) {
        if (organId == null || organId.isBlank() || organId.length() > 32) return false;
        return java.util.Arrays.asList(visualOrganProfile().split("\\|", -1)).contains(organId);
    }
    /** Client-visible work intent used only to select the visual animation clip. */
    public boolean visualWorking() { return this.entityData.get(VISUAL_WORKING); }
    /** New value means a new authoritative attack animation event occurred on the server. */
    public int attackSequence() { return this.entityData.get(ATTACK_SEQUENCE); }
    /** New value means this NPC actually dealt positive final damage to a living target. */
    public int confirmedHitSequence() { return this.entityData.get(CONFIRMED_HIT_SEQUENCE); }
    /** Server-authoritative stun state mirrored to clients for vanilla/GLB/GeckoLib presentation. */
    public boolean visualStunned() { return this.entityData.get(COMBAT_STUNNED); }
    public int combatStunSequence() { return this.entityData.get(COMBAT_STUN_SEQUENCE); }
    void recordConfirmedHit() {
        if (!level().isClientSide) this.entityData.set(CONFIRMED_HIT_SEQUENCE,
                this.entityData.get(CONFIRMED_HIT_SEQUENCE) + 1);
    }
    /** Called by vanilla swing and the optional Epic Fight behavior executor; deduplicated per tick. */
    public void recordAttackStarted() {
        if (level().isClientSide) return;
        long now = level().getGameTime();
        if (lastAttackSequenceTick == now) return;
        lastAttackSequenceTick = now;
        this.entityData.set(ATTACK_SEQUENCE, this.entityData.get(ATTACK_SEQUENCE) + 1);
    }
    /** Compatibility alias for integrations that consume synchronized Character identity. */
    public String syncedCharacterId() { return globalCharacterId(); }
    public String ownerId() { return this.entityData.get(OWNER); }
    public void setOwnerId(String owner) {
        ownerId=owner==null?"":owner;
        this.entityData.set(OWNER,ownerId);
    }
    /** Command authority is deliberately separate from legal Character ownership. */
    public String controllerId() { return this.entityData.get(CONTROLLER); }
    public String inspectorProfession() { return this.entityData.get(PROFESSION); }
    public String inspectorRace() { return this.entityData.get(RACE); }
    public String inspectorHouse() { return this.entityData.get(HOUSE); }
    public String inspectorCulture() { return this.entityData.get(CULTURE); }
    public String inspectorRarity() { return this.entityData.get(RARITY); }
    public String inspectorTraits() { return this.entityData.get(TRAITS); }
    public int inspectorAge() { return this.entityData.get(AGE); }
    public int inspectorLevel() { return this.entityData.get(CHARACTER_LEVEL); }
    /** Compact client-synchronized canonical dossier fields for the shared RTS inspector. */
    public String inspectorSummary() {
        StringBuilder out = new StringBuilder("Возраст: ").append(inspectorAge())
                .append(" · Профессия: ").append(inspectorProfession())
                .append(" · Раса: ").append(inspectorRace())
                .append(" · Уровень: ").append(inspectorLevel())
                .append(" · Редкость: ").append(inspectorRarity());
        if (!inspectorHouse().isBlank()) out.append(" · Дом: ").append(inspectorHouse());
        if (!inspectorCulture().isBlank()) out.append(" · Культура: ").append(inspectorCulture());
        if (!inspectorTraits().isBlank()) out.append(" · Черты: ").append(inspectorTraits());
        return out.toString();
    }
    public void setControllerId(String controller) {
        this.entityData.set(CONTROLLER, controller == null ? "" : controller);
    }

    public void setPost(int x, int z) {
        postX = x;
        postZ = z;
        hasPost = true;
    }

    /** Привязывает тело к персонажу: имя, облик. */
    public void bind(Character c) {
        // Keep the map-local key for this body's local registry lookups and old-save compatibility.
        // Every cross-module/client-facing reference must use the stable world-wide UUID.
        charId = c.id;
        String globalCharacterId = c.globalId == null ? "" : c.globalId;
        if (!level().isClientSide && !globalCharacterId.equals(this.entityData.get(CHARACTER)))
            this.entityData.set(CHARACTER, globalCharacterId);
        this.entityData.set(VARIANT, "f".equals(c.gender) ? 1 : 0);
        if (!level().isClientSide) {
            Object visual = c.props.get("visual.model_profile");
            String visualId = visual instanceof String value ? value.trim() : "";
            if (visualId.length() > 96) visualId = visualId.substring(0, 96);
            this.entityData.set(VISUAL_PROFILE, visualId);
            Object mapping = c.props.get("visual.animation_mapping");
            String mappingValue = mapping instanceof String value ? value.trim() : "";
            if (mappingValue.length() > 512) mappingValue = mappingValue.substring(0, 512);
            this.entityData.set(VISUAL_ANIMATION_MAPPING, mappingValue);
            String biology = String.join("|",
                    StatApi.tag("n:" + c.id, "origin.body_plan"),
                    StatApi.tag("n:" + c.id, "origin.covering"),
                    StatApi.tag("n:" + c.id, "origin.locomotion"),
                    StatApi.tag("n:" + c.id, "origin.primary_sense"),
                    StatApi.tag("n:" + c.id, "origin.habitat"));
            this.entityData.set(VISUAL_BIOLOGY, biology.length() <= 320 ? biology : "");
            String organs = StatApi.tag("n:" + c.id, "origin.organs");
            String organPotential = StatApi.tag("n:" + c.id, "origin.organ_potential");
            // Keep synchronized payloads bounded; malformed/oversized tags fall back to no
            // optional visual parts instead of overflowing entity metadata packets.
            this.entityData.set(VISUAL_ORGANS, organs != null && organs.length() <= 256 ? organs : "");
            this.entityData.set(VISUAL_ORGAN_POTENTIAL,
                    organPotential != null && organPotential.length() <= 384 ? organPotential : "");
            this.entityData.set(PROFESSION, safeInspectorValue(CharacterDevelopment.characterClass(c), "unassigned"));
            this.entityData.set(RACE, safeInspectorValue(CharacterDevelopment.race(c), "unassigned"));
            this.entityData.set(HOUSE, safeInspectorValue(c.house, ""));
            this.entityData.set(CULTURE, safeInspectorValue(c.culture, ""));
            this.entityData.set(RARITY, CharacterDevelopment.rarity(c).name());
            this.entityData.set(AGE, Math.max(0, Math.min(10_000, PeopleMod.YEAR - c.birthYear)));
            this.entityData.set(CHARACTER_LEVEL, CharacterDevelopment.level(c));
            this.entityData.set(TRAITS, c.traits.stream().limit(8).collect(java.util.stream.Collectors.joining(", ")));
        }
        setCustomName(Component.literal(PeopleMod.label(c)));
        setCustomNameVisible(true);
        syncEquipment(c);
    }

    private static String safeInspectorValue(String value,String fallback) {
        if(value==null||value.isBlank())return fallback;
        String clean=value.replace('\n',' ').replace('\r',' ').trim();
        return clean.length()>48?clean.substring(0,48):clean;
    }

    /** Server-side RTS order: validate a reachable server path before acknowledging the command. */
    public boolean commandMove(double x, double z) {
        if (level().isClientSide || !Double.isFinite(x) || !Double.isFinite(z)
                || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000
                || !(level() instanceof ServerLevel serverLevel)) return false;
        BlockPos requestedColumn = new BlockPos(net.minecraft.util.Mth.floor(x),
                serverLevel.getMinBuildHeight() + 1, net.minecraft.util.Mth.floor(z));
        if (!isChunkLoaded(serverLevel, requestedColumn)) return false;
        queuedMoveOrders.clear();
        commandedFinalX = x;
        commandedFinalZ = z;
        attackMoveOrder = false;
        patrolOrder = false;
        patrolReturning = false;
        holdPosition = false;
        guardOrder = false;
        hasFormationHold = false;
        followPlayerId = "";
        playerCommandOverridesPost = true;
        if (!setNextCommandWaypoint(serverLevel)) {
            // Accept a loaded strategic destination even if the first local path query
            // fails. ManualMoveGoal will keep searching for a safe reachable waypoint.
            commandedMoveX = x;
            commandedMoveZ = z;
            hasCommandedMove = true;
            getNavigation().stop();
            notifyController("приказ принят: ищет безопасный обходной маршрут");
        }
        clearCommandedBlockProgress();
        commandedBlock = null;
        commandedBlocks.clear();
        commandedBlockMode = 0;
        commandedBlockFailed = false;
        setTarget(null);
        hasCommandedMove = true;
        boolean canStartFlight = organMaturity("wings") >= 0.45D && organEnergy() >= 20.0D
                && !isInWater() && !isPassenger()
                && (!(level() instanceof ServerLevel flightLevel)
                    || flightLevel.getGameTime() >= biologicalFlightTakeoffBlockedUntil)
                && distanceToSqr(x, getY(), z) >= 144.0D;
        if (canStartFlight && !biologicalFlightActive) {
            // Repeated follow/waypoint refreshes are still the same flight order.
            // Do not reset the flight timer or cancel an established landing on
            // every refresh; only a genuinely inactive flyer may enter take-off.
            biologicalFlightActive = true;
            biologicalFlightLanding = false;
            biologicalFlightTicks = 0;
            biologicalLandingPos = null;
        } else if (!canStartFlight && biologicalFlightActive) {
            // A replacement short order must not inherit the old flight mode.
            // Finish with a controlled landing instead of continuing powered flight.
            biologicalFlightLanding = true;
            biologicalLandingPos = null;
        }
        // setNextCommandWaypoint() is also used by ground units and stops their old
        // path before returning. Since this order may only become a flight order after
        // that call, explicitly install a fresh navigation path once take-off is enabled.
        // Flight steering reads the next node from this exact Pathfinder path.
        if (biologicalFlightActive && !biologicalFlightLanding) {
            BlockPos waypointColumn = new BlockPos(net.minecraft.util.Mth.floor(commandedMoveX),
                    serverLevel.getMinBuildHeight() + 1,
                    net.minecraft.util.Mth.floor(commandedMoveZ));
            if (isChunkLoaded(serverLevel, waypointColumn)) {
                int waypointY = serverLevel.getHeight(
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        waypointColumn.getX(), waypointColumn.getZ());
                if (!getNavigation().moveTo(commandedMoveX, waypointY, commandedMoveZ, 1.0D)) {
                    // Never keep powered flight alive without a live route to steer it.
                    biologicalFlightLanding = true;
                    biologicalLandingPos = null;
                }
            } else {
                biologicalFlightLanding = true;
                biologicalLandingPos = null;
            }
        } else if (!biologicalFlightActive) {
            getNavigation().stop();
        }
        return true;
    }

    /** Append a waypoint without replacing the active order (Shift + right-click). */
    public boolean commandQueueMove(double x, double z) {
        if (level().isClientSide || !Double.isFinite(x) || !Double.isFinite(z)
                || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000) return false;
        if (!(level() instanceof ServerLevel serverLevel)) return false;
        BlockPos requestedColumn = new BlockPos(net.minecraft.util.Mth.floor(x),
                serverLevel.getMinBuildHeight() + 1, net.minecraft.util.Mth.floor(z));
        if (!isChunkLoaded(serverLevel, requestedColumn)) return false;
        if (!hasCommandedMove || commandedBlock != null) return commandMove(x, z);
        if (queuedMoveOrders.size() >= 32) return false;
        queuedMoveOrders.addLast(new Vec3(x, 0.0D, z));
        return true;
    }

    /** Starts the next queued destination after the current one is reached. */
    private boolean advanceQueuedMove(ServerLevel level) {
        Vec3 next = queuedMoveOrders.pollFirst();
        if (next == null) return false;
        commandedFinalX = next.x;
        commandedFinalZ = next.z;
        attackMoveOrder = false;
        patrolOrder = false;
        patrolReturning = false;
        if (!setNextCommandWaypoint(level)) {
            queuedMoveOrders.clear();
            hasCommandedMove = false;
            getNavigation().stop();
            notifyController("очередь остановлена: следующая точка недоступна");
            return false;
        }
        hasCommandedMove = true;
        if (!biologicalFlightActive) getNavigation().stop();
        return true;
    }

    /**
     * Navigation's pathfinder has a finite local search radius. Treat the requested
     * world coordinate as the strategic destination and advance through short,
     * server-reachable waypoints instead of rejecting every distant RTS order.
     */
    private boolean setNextCommandWaypoint(ServerLevel level) {
        double dx = commandedFinalX - getX(), dz = commandedFinalZ - getZ();
        double remaining = Math.hypot(dx, dz);
        if (!Double.isFinite(remaining) || remaining < 0.05D) return false;
        // Try progressively shorter legs. This handles obstacles and pathfinder
        // horizon differences without rejecting the whole strategic destination.
        double[] segments = {Math.min(24.0D, remaining), Math.min(16.0D, remaining),
                Math.min(8.0D, remaining), Math.min(4.0D, remaining)};
        int previousX = Integer.MIN_VALUE, previousZ = Integer.MIN_VALUE;
        for (double segment : segments) {
            int bx = net.minecraft.util.Mth.floor(getX() + dx / remaining * segment);
            int bz = net.minecraft.util.Mth.floor(getZ() + dz / remaining * segment);
            if (bx == previousX && bz == previousZ) continue;
            previousX = bx;
            previousZ = bz;
            BlockPos destination = null;
            int bestCost = Integer.MAX_VALUE;
            // A clicked column may be a tree, wall or roof. Find a real standing tile
            // near the next waypoint, with headroom and a path reachable from this NPC.
            for (int radius = 0; radius <= 3; radius++) {
                for (int ox = -radius; ox <= radius; ox++) for (int oz = -radius; oz <= radius; oz++) {
                    if (Math.max(Math.abs(ox), Math.abs(oz)) != radius) continue;
                    int tx = bx + ox, tz = bz + oz;
                    BlockPos sample = new BlockPos(tx, level.getMinBuildHeight() + 1, tz);
                    if (!isChunkLoaded(level, sample)) continue;
                    int ty = level.getHeight(
                            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz);
                    BlockPos feet = new BlockPos(tx, ty, tz);
                    BlockPos floor = feet.below();
                    if (ty <= level.getMinBuildHeight() || ty >= level.getMaxBuildHeight() - 2
                            || !level.getBlockState(floor).isFaceSturdy(level, floor, net.minecraft.core.Direction.UP)
                            || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                            || !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty())
                        continue;
                    net.minecraft.world.level.pathfinder.Path candidate = getNavigation().createPath(feet, 0);
                    if (candidate == null || !candidate.canReach()) continue;
                    int cost = candidate.getNodeCount() * 16 + ox * ox + oz * oz;
                    if (cost < bestCost) {
                        bestCost = cost;
                        destination = feet;
                    }
                }
                if (destination != null) break;
            }
            if (destination != null) {
                commandedMoveX = destination.getX() + 0.5D;
                commandedMoveZ = destination.getZ() + 0.5D;
                // A powered flyer needs the navigator's active path to calculate
                // lift from its next node. Ground movement still resets the old path
                // so ManualMoveGoal can rebuild it for the new waypoint.
                if (!biologicalFlightActive) getNavigation().stop();
                return true;
            }
        }
        return false;
    }
    public boolean commandAttack(String entityUuid){
        if(level().isClientSide||entityUuid==null)return false;
        try{
            java.util.UUID id=java.util.UUID.fromString(entityUuid);
            net.minecraft.world.entity.Entity target=((ServerLevel)level()).getEntity(id);
            if(target instanceof net.minecraft.world.entity.LivingEntity living&&living.isAlive()&&living!=this){
                if(living.level()!=level() || living instanceof net.minecraft.world.entity.player.Player)return false;
                hasCommandedMove=false;commandedBlock=null;commandedBlocks.clear();commandedBlockMode=0;commandedBlockFailed=false;
                clearCommandedBlockProgress();
                queuedMoveOrders.clear();
                attackMoveOrder=false;patrolOrder=false;holdPosition=false;guardOrder=false;followPlayerId="";
                playerCommandOverridesPost = true;
                setTarget(living);getNavigation().moveTo(living,1.0);
                return true;
            }
        }catch(RuntimeException ignored){}
        return false;
    }
    /** Switches an airborne biological flyer to its normal safe-landing phase. */
    private void requestBiologicalLanding() {
        if (!biologicalFlightActive) return;
        biologicalFlightLanding = true;
        biologicalLandingPos = null;
    }

    public void commandStop(){
        if(level().isClientSide)return;
        requestBiologicalLanding();
        hasCommandedMove=false;commandedBlock=null;commandedBlocks.clear();commandedBlockMode=0;
        clearCommandedBlockProgress();
        queuedMoveOrders.clear();
        attackMoveOrder=false;patrolOrder=false;patrolReturning=false;holdPosition=false;guardOrder=false;followPlayerId="";
        playerCommandOverridesPost = false;
        hasFormationHold = false;
        setTarget(null);getNavigation().stop();
    }

    /** RTS attack-move: advance to the destination while engaging hostile mobs encountered en route. */
    public boolean commandAttackMove(double x, double z) {
        if (!commandMove(x, z)) return false;
        attackMoveOrder = true;
        return true;
    }

    /** RTS patrol: continuously travel between the current position and the selected endpoint. */
    public boolean commandPatrol(double x, double z) {
        double startX = getX(), startZ = getZ();
        if (!commandMove(x, z)) return false;
        patrolOriginX = startX; patrolOriginZ = startZ;
        patrolDestinationX = x; patrolDestinationZ = z;
        patrolReturning = false;
        patrolOrder = true;
        return true;
    }

    /** Follow the selected living unit (player, owned NPC, troop or worker) as it moves. */
    public boolean commandFollow(String targetUuid) {
        if (level().isClientSide || !(level() instanceof ServerLevel serverLevel)
                || targetUuid == null || targetUuid.isBlank()) return false;
        try {
            java.util.UUID id = java.util.UUID.fromString(targetUuid);
            net.minecraft.world.entity.Entity target = serverLevel.getEntity(id);
            if (!(target instanceof net.minecraft.world.entity.LivingEntity living)
                    || !living.isAlive() || living == this || living.level() != serverLevel) return false;
            if (!commandMove(living.getX(), living.getZ())) return false;
            followPlayerId = targetUuid;
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    /** True only while the persistent GUARD order is active (HOLD is not GUARD). */
    public boolean isGuarding() {
        return guardOrder;
    }

    /** A short server-authoritative combat stun that preserves target, orders and formation. */
    public boolean isCombatStunned() {
        return this.entityData.get(COMBAT_STUNNED);
    }

    public void applyCombatStun(int durationTicks) {
        if (level().isClientSide || durationTicks <= 0) return;
        int boundedDuration = Math.min(durationTicks, 40);
        long until = level().getGameTime() + boundedDuration;
        combatStunnedUntil = Math.max(combatStunnedUntil, until);
        this.entityData.set(COMBAT_STUNNED, true);
        this.entityData.set(COMBAT_STUN_SEQUENCE, this.entityData.get(COMBAT_STUN_SEQUENCE) + 1);
        getNavigation().stop();
        EpicFightIntegration.interruptMaqanCombat(this);
        EpicFightCompatibility.playHumanoidAnimationSynchronized(this, "epicfight:biped/living/hurt");
    }

    /** Parry is available only briefly after an explicit GUARD command, never after reload. */
    public boolean isParryWindowActive() {
        if (!guardOrder || level().isClientSide || guardParryWindowStart == Long.MIN_VALUE) return false;
        long elapsed = level().getGameTime() - guardParryWindowStart;
        return elapsed >= 0L && elapsed <= 6L;
    }

    /** Consumes a successful parry so one GUARD input cannot parry several hits. */
    public boolean consumeParryWindow() {
        if (!isParryWindowActive()) return false;
        guardParryWindowStart = Long.MIN_VALUE;
        return true;
    }

    /** Hold ground and actively engage hostile mobs entering the local guard radius. */
    public void commandGuard() {
        commandHold();
        guardOrder = true;
        guardParryWindowStart = level().isClientSide ? Long.MIN_VALUE : level().getGameTime();
    }

    /** Hold the current ground; autonomous strolling is suppressed until another order arrives. */
    public void commandHold() {
        commandStop();
        guardOrder = false;
        guardParryWindowStart = Long.MIN_VALUE;
        holdPosition = true;
        hasPost = true;
        postX = net.minecraft.util.Mth.floor(getX());
        postZ = net.minecraft.util.Mth.floor(getZ());
        playerCommandOverridesPost = true;
    }

    /**
     * Move to a persistent mixed-squad slot, then defend only the local formation area.
     * Combat may pull the NPC a short distance; after contact it returns to its own post.
     */
    public boolean commandFormationHold(double x, double z) {
        if (!commandMove(x, z)) return false;
        hasFormationHold = true;
        formationHoldX = x;
        formationHoldZ = z;
        holdPosition = true;
        guardOrder = true;
        attackMoveOrder = false;
        return true;
    }

    /** Deliver execution outcomes to the player who currently controls this physical NPC. */
    private void notifyController(String message) {
        if (level().isClientSide || !(level() instanceof ServerLevel serverLevel)) return;
        String authority = controllerId();
        if (authority == null || authority.isBlank()) authority = ownerId();
        if (authority == null || authority.isBlank()) return;
        try {
            java.util.UUID id = java.util.UUID.fromString(authority);
            ServerPlayer controller = serverLevel.getServer().getPlayerList().getPlayer(id);
            if (controller != null)
                controller.displayClientMessage(Component.literal(getName().getString() + ": " + message), true);
        } catch (IllegalArgumentException ignored) {
            // Legacy or malformed ownership must not interrupt entity ticking.
        }
    }
    public boolean commandBlock(int x,int y,int z,int mode){
        if(level().isClientSide||mode<1||mode>2)return false;
        BlockPos target=new BlockPos(x,y,z);
        if(!isChunkLoaded(level(), target)||level().getBlockState(target).isAir())return false;
        if (mode == 1 && level().getBlockState(target).is(BlockTags.LEAVES)) {
            BlockPos nearest = null;
            double bestLogDistance = Double.MAX_VALUE;
            for (int dy = -4; dy <= 10; dy++) for (int dx = -8; dx <= 8; dx++)
                for (int dz = -8; dz <= 8; dz++) {
                    BlockPos candidate = target.offset(dx, dy, dz);
                    if (!isChunkLoaded(level(), candidate) || !level().getBlockState(candidate).is(BlockTags.LOGS)) continue;
                    double distance = dx * dx + dy * dy + dz * dz;
                    if (distance < bestLogDistance) { bestLogDistance = distance; nearest = candidate.immutable(); }
                }
            if (nearest == null) return false;
            target = nearest;
        }
        x = target.getX(); y = target.getY(); z = target.getZ();
        // For a tree trunk, approach its base rather than the clicked log's height.
        // Heightmap-based placement here used to send NPCs onto the canopy/top of tall trees.
        int interactionBaseY = y;
        if (mode == 1 && level().getBlockState(target).is(BlockTags.LOGS)) {
            while (interactionBaseY > level().getMinBuildHeight()
                    && level().getBlockState(new BlockPos(x, interactionBaseY - 1, z)).is(BlockTags.LOGS))
                interactionBaseY--;
        }
        BlockPos approach = null;
        double best = Double.POSITIVE_INFINITY;
        for (int[] d : new int[][]{{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}}) {
            int ax = x + d[0], az = z + d[1];
            if (!isChunkLoaded(level(), new BlockPos(ax, level().getMinBuildHeight() + 1, az))) continue;
            // Search down from the target/base level for a real standing position.
            for (int ay = Math.min(interactionBaseY + 1, level().getMaxBuildHeight() - 2);
                 ay > level().getMinBuildHeight(); ay--) {
                BlockPos candidate = new BlockPos(ax, ay, az);
                if (!level().getBlockState(candidate.below()).isFaceSturdy(level(), candidate.below(),
                        net.minecraft.core.Direction.UP)
                        || !level().getBlockState(candidate).getCollisionShape(level(), candidate).isEmpty()
                        || !level().getBlockState(candidate.above()).getCollisionShape(level(), candidate.above()).isEmpty())
                    continue;
                net.minecraft.world.level.pathfinder.Path path = getNavigation().createPath(candidate, 0);
                if (path == null || !path.canReach()) continue;
                double distance = distanceToSqr(ax + 0.5, ay, az + 0.5);
                if (distance < best) { best = distance; approach = candidate; }
                break;
            }
        }
        if (approach == null) return false;
        queuedMoveOrders.clear();
        attackMoveOrder=false;patrolOrder=false;patrolReturning=false;followPlayerId="";holdPosition=false;guardOrder=false;
        playerCommandOverridesPost=true;
        clearCommandedBlockProgress();
        commandedBlock=target;commandedBlocks.clear();commandedBlockMode=mode;commandedBlockFailed=false;setTarget(null);
        commandedWorkSkillMultiplier = mode == 1 ? commandedWorkSkill() : 1.0D;
        commandedMoveX=approach.getX()+0.5;commandedMoveZ=approach.getZ()+0.5;
        commandedFinalX=commandedMoveX;commandedFinalZ=commandedMoveZ;
        hasCommandedMove=true;lastCommandedBlockAction=Long.MIN_VALUE;getNavigation().stop();
        return true;
    }

    /** Collect only the connected logs belonging to the clicked tree; bounded to prevent runaway scans. */
    private static java.util.List<BlockPos> collectTreeLogs(ServerLevel level,BlockPos clicked){
        java.util.ArrayDeque<BlockPos> open=new java.util.ArrayDeque<>();
        java.util.HashSet<BlockPos> seen=new java.util.HashSet<>();
        java.util.ArrayList<BlockPos> logs=new java.util.ArrayList<>();
        if(!level.getBlockState(clicked).is(BlockTags.LOGS))return java.util.List.of(clicked);
        open.add(clicked.immutable());seen.add(clicked.immutable());
        while(!open.isEmpty()&&logs.size()<256){
            BlockPos current=open.removeFirst();logs.add(current);
            for(int dx=-1;dx<=1;dx++)for(int dy=-1;dy<=1;dy++)for(int dz=-1;dz<=1;dz++){
                if(dx==0&&dy==0&&dz==0)continue;
                BlockPos next=current.offset(dx,dy,dz);
                if(Math.abs(next.getX()-clicked.getX())>8||Math.abs(next.getZ()-clicked.getZ())>8
                        ||Math.abs(next.getY()-clicked.getY())>24||!isChunkLoaded(level, next)
                        ||seen.contains(next)||!level.getBlockState(next).is(BlockTags.LOGS))continue;
                seen.add(next.immutable());open.addLast(next.immutable());
            }
        }
        logs.sort((left, right) -> Integer.compare(left.getY(), right.getY()));
        return java.util.List.copyOf(logs);
    }

    private void clearCommandedBlockProgress() {
        if (level() instanceof ServerLevel server && commandedProgressBlock != null)
            server.destroyBlockProgress(getId(), commandedProgressBlock, -1);
        commandedProgressBlock = null;
        commandedBlockProgress = 0;
        commandedWorkSkillMultiplier = 1.0D;
    }

    /** Skill and role affect work speed, but never bypass the visible per-block work cycle. */
    private double commandedWorkSkill() {
        if (!(level() instanceof ServerLevel server) || charId == null || charId.isBlank()) return 1.0D;
        CharacterRegistry registry = PeopleMod.peek(server);
        if (registry == null) return 1.0D;
        try (CharacterAccessService.Lease lease = registry.access().acquire(charId)) {
            if (lease == null) return 1.0D;
            Character character = lease.get();
            int level = CharacterDevelopment.level(character);
            double speed = 1.0D + Math.min(0.5D, Math.max(0, level - 1) * 0.01D);
            String characterClass = CharacterDevelopment.characterClass(character).toLowerCase(java.util.Locale.ROOT);
            if (characterClass.contains("lumber") || characterClass.contains("woodcut")
                    || characterClass.contains("forester") || characterClass.contains("ranger")) speed *= 1.15D;
            int survivalSkill = CharacterStats.skillRank(character, "survival");
            speed += Math.min(0.30D, Math.max(0, survivalSkill) * 0.02D);
            for (Character.Post post : character.posts) {
                if ("lumberjack".equalsIgnoreCase(post.role) || "woodcutter".equalsIgnoreCase(post.role)
                        || "forester".equalsIgnoreCase(post.role)) speed *= 1.25D;
            }
            if (character.traits.contains("diligent") || character.traits.contains("industrious")) speed *= 1.10D;
            if (character.traits.contains("lazy")) speed *= 0.80D;
            return Math.max(0.55D, Math.min(2.0D, speed));
        }
    }

    private void tickCommandedBlock(ServerLevel level){
        if(commandedBlock==null)return;
        if(!isChunkLoaded(level, commandedBlock)){notifyController("приказ отменён: целевой блок выгружен");commandStop();return;}
        double dx=commandedMoveX-getX(),dz=commandedMoveZ-getZ();
        if(dx*dx+dz*dz>2.25D)return;
        if(lastCommandedBlockAction!=Long.MIN_VALUE&&level.getGameTime()-lastCommandedBlockAction<2)return;
        lastCommandedBlockAction=level.getGameTime();
        if(commandedBlocks.isEmpty()){
            if(commandedBlockMode==1)commandedBlocks.addAll(collectTreeLogs(level,commandedBlock));
            else commandedBlocks.add(commandedBlock);
        }
        BlockPos target=commandedBlocks.peekFirst();
        if(target==null){
            clearCommandedBlockProgress();
            commandedBlock=null;commandedBlockMode=0;hasCommandedMove=false;
            requestBiologicalLanding();
            playerCommandOverridesPost=false;getNavigation().stop();
            notifyController(commandedBlockFailed
                    ? "приказ на работу с блоком не выполнен: блок недоступен или действие невозможно"
                    : "приказ на работу с блоком выполнен");
            commandedBlockFailed=false;
            return;
        }
        if(!isChunkLoaded(level, target)){commandedBlockFailed=true;commandedBlocks.removeFirst();clearCommandedBlockProgress();return;}
        if(commandedBlockMode==1){
            net.minecraft.world.level.block.state.BlockState state=level.getBlockState(target);
            if(state.isAir() || !state.is(BlockTags.LOGS)){
                commandedBlocks.removeFirst();
                clearCommandedBlockProgress();
                return;
            }
            float hardness=state.getDestroySpeed(level,target);
            if(hardness<0.0F || level.getBlockEntity(target)!=null){
                commandedBlockFailed=true;commandedBlocks.removeFirst();clearCommandedBlockProgress();return;
            }
            if(commandedProgressBlock==null || !commandedProgressBlock.equals(target)){
                clearCommandedBlockProgress();
                commandedProgressBlock=target.immutable();
                commandedBlockProgress=0;
            }
            double toolSpeed=Math.max(0.5D,getMainHandItem().getDestroySpeed(state));
            if(!getMainHandItem().isCorrectToolForDrops(state))toolSpeed*=0.35D;
            int requiredTicks=Math.max(18,Math.min(240,
                    (int)Math.ceil(Math.max(0.1F,hardness)*45.0D/(toolSpeed*commandedWorkSkillMultiplier))));
            commandedBlockProgress++;
            if (commandedBlockProgress % 8 == 1) swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            level.destroyBlockProgress(getId(),target,Math.min(9,commandedBlockProgress*10/requiredTicks));
            if(commandedBlockProgress<requiredTicks)return;
            level.destroyBlockProgress(getId(),target,-1);
            if(!level.destroyBlock(target,true,this))commandedBlockFailed=true;
            commandedBlocks.removeFirst();
            commandedProgressBlock=null;
            commandedBlockProgress=0;
        }else{
            BlockPos place=target.above();
            boolean placed=false;
            if(getMainHandItem().getItem() instanceof net.minecraft.world.item.BlockItem block
                    &&level.getBlockState(place).canBeReplaced()){
                var state=block.getBlock().defaultBlockState();
                if(state.canSurvive(level,place)&&level.setBlock(place,state,3)
                        &&!getMainHandItem().isEmpty()){
                    getMainHandItem().shrink(1);
                    placed=true;
                }
            }
            if(!placed)commandedBlockFailed=true;
            commandedBlocks.clear();
        }
        if(commandedBlocks.isEmpty()){
            clearCommandedBlockProgress();
            commandedBlock=null;commandedBlockMode=0;hasCommandedMove=false;
            requestBiologicalLanding();
            playerCommandOverridesPost=false;getNavigation().stop();
            notifyController(commandedBlockFailed
                    ? "приказ на работу с блоком не выполнен: блок недоступен или действие невозможно"
                    : "приказ на работу с блоком выполнен");
            commandedBlockFailed=false;
        }
    }

    /** Refresh the physical projection after an administrator/player changes the canonical NPC equipment. */
    public void refreshEquipmentFromLedger() {
        if (level().isClientSide) return;
        String globalId = globalCharacterId();
        if(globalId.isBlank())return;
        CharacterRegistry registry=PeopleMod.authority().registryForGlobal(globalId);
        if(registry==null)return;
        try(CharacterAccessService.Lease lease=registry.access().acquirePresenceGlobal(globalId)){
            if(lease!=null&&globalId.equals(lease.get().globalId))syncEquipment(lease.get());
        }
    }

    /** The Character owns equipment; this entity only renders the saved slots. */
    private void syncEquipment(Character character) {
        Map<String, EquipmentSlot> slots = Map.of(
                "head", EquipmentSlot.HEAD, "chest", EquipmentSlot.CHEST,
                "legs", EquipmentSlot.LEGS, "feet", EquipmentSlot.FEET,
                "mainhand", EquipmentSlot.MAINHAND, "offhand", EquipmentSlot.OFFHAND);
        Map<String, CharacterInventory.Item> saved = CharacterInventory.equipment(character);
        for (Map.Entry<String, EquipmentSlot> entry : slots.entrySet()) {
            CharacterInventory.Item item = saved.get(entry.getKey());
            ItemStack stack = ItemStack.EMPTY;
            if (item != null) {
                try {
                    if (!item.data().isBlank()) {
                        CompoundTag tag = TagParser.parseTag(item.data());
                        stack = tag.contains("id") ? ItemStack.of(tag) : ItemStack.EMPTY;
                    }
                } catch (Exception ignored) { stack = ItemStack.EMPTY; }
                if (stack.isEmpty()) {
                    ResourceLocation id = ResourceLocation.tryParse(item.id());
                    if (id != null) {
                        net.minecraft.world.item.Item registered = ForgeRegistries.ITEMS.getValue(id);
                        if (registered != null && registered != net.minecraft.world.item.Items.AIR)
                            stack = new ItemStack(registered, item.count());
                    }
                    if (!stack.isEmpty() && !item.data().isBlank()) try {
                        CompoundTag tag = TagParser.parseTag(item.data());
                        if (!tag.contains("id")) stack.setTag(tag);
                    } catch (Exception ignored) { /* malformed optional NBT does not erase the item */ }
                }
            }
            setItemSlot(entry.getValue(), stack);
        }
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        // A player-issued move/work order takes precedence over autonomous combat.
        this.goalSelector.addGoal(1, new CommandAwareMeleeAttackGoal(this));
        this.goalSelector.addGoal(2, new ManualMoveGoal(this));
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(4, new PostStrollGoal(this));
        this.goalSelector.addGoal(5, new RandomLookAroundGoal(this));
        this.targetSelector.addGoal(1, new CommandAwareHurtByTargetGoal(this));
        // Civilian and military NPCs defend themselves against hostile world mobs.
        // Explicit player movement/work orders still take precedence in the paired
        // CommandAwareMeleeAttackGoal and ManualMoveGoal.
        this.targetSelector.addGoal(2,
                new net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal<>(
                        this, net.minecraft.world.entity.monster.Monster.class, true));
    }

    /** Prevents an autonomous melee goal from replacing a player-issued movement/work order. */
    private static final class CommandAwareMeleeAttackGoal extends MeleeAttackGoal {
        private final WFNpc npc;

        CommandAwareMeleeAttackGoal(WFNpc npc) {
            super(npc, 1.0D, true);
            this.npc = npc;
        }

        @Override public boolean canUse() {
            return !npc.isCombatStunned() && !npc.holdPosition && !npc.guardOrder
                    && (!npc.hasCommandedMove || npc.attackMoveOrder) && super.canUse();
        }

        @Override public boolean canContinueToUse() {
            return !npc.isCombatStunned() && !npc.holdPosition && !npc.guardOrder
                    && (!npc.hasCommandedMove || npc.attackMoveOrder) && super.canContinueToUse();
        }

        @Override
        protected void checkAndPerformAttack(LivingEntity target, double distanceToTargetSqr) {
            if (npc.level().isClientSide || target == null || !target.isAlive()) return;
            if (npc.holdPosition || npc.guardOrder) return;

            // An active Epic Fight animation/series must advance even if the target
            // briefly leaves melee reach; otherwise its animation state can stall.
            if (EpicFightIntegration.isMaqanCombatActive(npc)) {
                EpicFightIntegration.tickMaqanCombat(npc);
                return;
            }
            if (!npc.hasLineOfSight(target) || distanceToTargetSqr > getAttackReachSqr(target)) return;
            if (getTicksUntilNextAttack() > 0) return;
            if (EpicFightIntegration.tickMaqanCombat(npc)) {
                resetAttackCooldown();
                return;
            }

            // Safe fallback for unsupported/absent Epic Fight: retain the source vanilla attack.
            super.checkAndPerformAttack(target, distanceToTargetSqr);
        }
    }

    /** Damage retaliation must not steal MOVE from an explicit RTS order. */
    private static final class CommandAwareHurtByTargetGoal extends HurtByTargetGoal {
        private final WFNpc npc;

        CommandAwareHurtByTargetGoal(WFNpc npc) {
            super(npc);
            this.npc = npc;
        }

        @Override public boolean canUse() {
            return !npc.isCombatStunned() && !npc.hasCommandedMove && super.canUse();
        }

        @Override public boolean canContinueToUse() {
            return !npc.isCombatStunned() && !npc.hasCommandedMove && super.canContinueToUse();
        }
    }

    /** Checks only an already-present FULL chunk; never requests chunk generation/loading. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    /** Holds a player-issued path above autonomous strolling until the order is reached. */
    private static final class ManualMoveGoal extends Goal {
        private final WFNpc npc;
        private int repath;
        private int failedPaths;

        ManualMoveGoal(WFNpc npc) {
            this.npc = npc;
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override public boolean canUse() {
            return !npc.isCombatStunned() && npc.hasCommandedMove && npc.getTarget() == null && npc.isAlive();
        }

        @Override public boolean canContinueToUse() { return canUse(); }

        @Override public void start() { repath = 0; failedPaths = 0; }

        @Override public void tick() {
            if (!(npc.level() instanceof ServerLevel level)) return;
            int x = net.minecraft.util.Mth.floor(npc.commandedMoveX);
            int z = net.minecraft.util.Mth.floor(npc.commandedMoveZ);
            BlockPos sample = new BlockPos(x, level.getMinBuildHeight() + 1, z);
            if (!isChunkLoaded(level, sample)) {
                npc.hasCommandedMove = false;
                npc.requestBiologicalLanding();
                npc.playerCommandOverridesPost = false;
                npc.commandedBlock = null;
                npc.commandedBlocks.clear();
                npc.commandedBlockMode = 0;
                npc.commandedBlockFailed = false;
                npc.getNavigation().stop();
                npc.notifyController("приказ отменён: целевой чанк недоступен");
                return;
            }
            double dx = npc.commandedMoveX - npc.getX();
            double dz = npc.commandedMoveZ - npc.getZ();
            if (dx * dx + dz * dz <= 2.25D) {
                double remainingX = npc.commandedFinalX - npc.getX();
                double remainingZ = npc.commandedFinalZ - npc.getZ();
                if (remainingX * remainingX + remainingZ * remainingZ <= 2.25D) {
                    if (npc.patrolOrder) {
                        npc.patrolReturning = !npc.patrolReturning;
                        npc.commandedFinalX = npc.patrolReturning ? npc.patrolOriginX : npc.patrolDestinationX;
                        npc.commandedFinalZ = npc.patrolReturning ? npc.patrolOriginZ : npc.patrolDestinationZ;
                        if (!npc.setNextCommandWaypoint(level)) {
                            npc.patrolOrder = false;
                            npc.hasCommandedMove = false;
                            npc.requestBiologicalLanding();
                            npc.notifyController("патруль остановлен: обратный маршрут недоступен");
                        }
                        if (!npc.biologicalFlightActive) npc.getNavigation().stop();
                        repath = 0;
                        return;
                    }
                    if (npc.advanceQueuedMove(level)) {
                        repath = 0;
                        failedPaths = 0;
                        return;
                    }
                    npc.hasCommandedMove = false;
                    npc.attackMoveOrder = false;
                    npc.playerCommandOverridesPost = false;
                    npc.requestBiologicalLanding();
                    npc.getNavigation().stop();
                    npc.notifyController("маршрут завершён; прежняя профессия и пост восстановлены");
                    return;
                }
                if (--repath <= 0) {
                    repath = 20;
                    if (!npc.setNextCommandWaypoint(level)) {
                        if (++failedPaths >= 12) {
                            npc.hasCommandedMove = false;
                            npc.playerCommandOverridesPost = false;
                            npc.requestBiologicalLanding();
                            npc.getNavigation().stop();
                            npc.notifyController("маршрут остановлен: следующий участок недоступен после 12 попыток; профессия восстановлена");
                        }
                        return;
                    }
                    if (!npc.biologicalFlightActive) npc.getNavigation().stop();
                    repath = 0;
                    failedPaths = 0;
                }
                return;
            }
            if (--repath <= 0 || npc.getNavigation().isDone()) {
                repath = 10;
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (!npc.getNavigation().moveTo(npc.commandedMoveX, y, npc.commandedMoveZ, 1.0D)) {
                    if (!npc.setNextCommandWaypoint(level)) {
                        if (++failedPaths >= 12) {
                            npc.hasCommandedMove = false;
                            npc.requestBiologicalLanding();
                            npc.commandedBlock = null;
                            npc.commandedBlocks.clear();
                            npc.commandedBlockMode = 0;
                            npc.commandedBlockFailed = false;
                            npc.clearCommandedBlockProgress();
                            npc.getNavigation().stop();
                            npc.notifyController("приказ остановлен: после 12 попыток не найден безопасный маршрут");
                        } else repath = 20;
                    } else {
                        failedPaths = 0;
                        repath = 0;
                    }
                } else failedPaths = 0;
            }
        }

        @Override public void stop() {
            if (npc.getTarget() != null) npc.getNavigation().stop();
        }
    }

    /** Гуляет недалеко от своего поста. */
    private static final class PostStrollGoal extends RandomStrollGoal {
        private final WFNpc npc;

        PostStrollGoal(WFNpc npc) {
            super(npc, 0.6, 120);
            this.npc = npc;
        }

        @Override
        protected Vec3 getPosition() {
            Vec3 v = DefaultRandomPos.getPos(this.mob, 6, 3);
            if (npc.holdPosition) return null;
            if (!npc.hasPost || npc.playerCommandOverridesPost || npc.hasCommandedMove
                    || npc.getTarget() != null || npc.commandedBlock != null) return v;
            double dx = npc.getX() - npc.postX, dz = npc.getZ() - npc.postZ;
            if (dx * dx + dz * dz > LEASH * LEASH) return new Vec3(npc.postX + 0.5, npc.getY(), npc.postZ + 0.5);
            if (v == null) return null;
            double vx = v.x - npc.postX, vz = v.z - npc.postZ;
            return vx * vx + vz * vz > LEASH * LEASH ? null : v;
        }
    }

    @Override
    public boolean removeWhenFarAway(double distance) { return false; }

    /**
     * Biological locomotion uses the existing PathfinderMob travel pipeline. Wings provide
     * a controlled glide (not creative flight); fins improve submerged movement.
     */
    private Vec3 constrainBiologicalFlightVelocity(ServerLevel serverLevel, Vec3 velocity) {
        AABB body = getBoundingBox();
        double x = velocity.x;
        double y = velocity.y;
        double z = velocity.z;
        // Test axes independently so a ceiling does not cancel forward movement and
        // a wall does not prevent a safe vertical descent.
        if (Math.abs(y) > 1.0E-4D && !serverLevel.noCollision(this, body.move(0.0D, y, 0.0D)))
            y = 0.0D;
        if (Math.abs(x) > 1.0E-4D && !serverLevel.noCollision(this, body.move(x, y, 0.0D)))
            x = 0.0D;
        if (Math.abs(z) > 1.0E-4D && !serverLevel.noCollision(this, body.move(x, y, z)))
            z = 0.0D;
        return new Vec3(x, y, z);
    }

    private boolean isSafeBiologicalLanding(ServerLevel serverLevel, BlockPos feet) {
        if (feet == null || !serverLevel.hasChunkAt(feet) || !serverLevel.hasChunkAt(feet.above()))
            return false;
        BlockPos floor = feet.below();
        if (!serverLevel.getBlockState(floor).isFaceSturdy(
                serverLevel, floor, net.minecraft.core.Direction.UP)) return false;
        net.minecraft.world.level.block.state.BlockState floorState = serverLevel.getBlockState(floor);
        net.minecraft.world.level.block.state.BlockState feetState = serverLevel.getBlockState(feet);
        net.minecraft.world.level.block.state.BlockState headState = serverLevel.getBlockState(feet.above());
        // A collision-free column is not necessarily a survivable landing surface.
        if (isBiologicalLandingHazard(floorState) || isBiologicalLandingHazard(feetState)
                || isBiologicalLandingHazard(headState)) return false;
        if (!serverLevel.getFluidState(feet).isEmpty()
                || !serverLevel.getFluidState(feet.above()).isEmpty()) return false;
        AABB box = getBoundingBox().move(feet.getX() + 0.5D - getX(),
                feet.getY() - getY(), feet.getZ() + 0.5D - getZ());
        return serverLevel.noCollision(this, box);
    }

    private boolean isBiologicalLandingHazard(net.minecraft.world.level.block.state.BlockState state) {
        return state.is(net.minecraft.world.level.block.Blocks.CACTUS)
                || state.is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK)
                || state.is(net.minecraft.world.level.block.Blocks.CAMPFIRE)
                || state.is(net.minecraft.world.level.block.Blocks.SOUL_CAMPFIRE)
                || state.is(net.minecraft.world.level.block.Blocks.FIRE)
                || state.is(net.minecraft.world.level.block.Blocks.SOUL_FIRE)
                || state.is(net.minecraft.world.level.block.Blocks.SWEET_BERRY_BUSH)
                || state.is(net.minecraft.world.level.block.Blocks.WITHER_ROSE);
    }

    private net.minecraft.world.level.pathfinder.Path findBiologicalLandingPath(
            ServerLevel serverLevel, BlockPos feet) {
        if (!isSafeBiologicalLanding(serverLevel, feet)) return null;
        // Use the existing PathfinderMob navigation graph. A clear destination box alone
        // does not prove that the NPC can reach it around walls, ceilings or cliffs.
        net.minecraft.world.level.pathfinder.Path path = getNavigation().createPath(feet, 0);
        return path != null && path.canReach() ? path : null;
    }

    private BlockPos findSafeBiologicalLanding(ServerLevel serverLevel, double centerX, double centerZ) {
        int baseX = net.minecraft.util.Mth.floor(centerX);
        int baseZ = net.minecraft.util.Mth.floor(centerZ);
        for (int radius = 0; radius <= 6; radius++) {
            for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                BlockPos column = new BlockPos(baseX + dx, serverLevel.getMinBuildHeight(), baseZ + dz);
                // Never force-load a neighbouring chunk merely to find a landing site.
                if (!serverLevel.hasChunkAt(column)) continue;
                BlockPos feet = serverLevel.getHeightmapPos(
                        net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,
                        column);
                if (findBiologicalLandingPath(serverLevel, feet) != null) return feet.immutable();
            }
        }
        return null;
    }

    /**
     * Wings provide bounded powered flight only during an accepted long navigation order.
     * Pathfinder navigation retains horizontal authority; this state machine supplies lift,
     * glide and a collision-checked landing target.
     */
    @Override
    public void travel(Vec3 input) {
        boolean serverAi = isEffectiveAi() && !level().isClientSide;
        double wings = serverAi ? organMaturity("wings") : 0.0D;
        if (serverAi) {
            double fins = organMaturity("fins");
            if (isInWater() && fins >= 0.20D) {
                double boost = 1.0D + 0.22D * fins;
                input = new Vec3(input.x * boost, input.y, input.z * boost);
            }
            double tail = organMaturity("tail");
            if (tail >= 0.25D && input.lengthSqr() > 1.0E-5D)
                input = new Vec3(input.x * (1.0D + 0.04D * tail), input.y,
                        input.z * (1.0D + 0.04D * tail));
        }
        // A grounded take-off must inject lift before vanilla movement resolves ground
        // friction/collision; otherwise the grounded branch would cancel flight every tick.
        if (serverAi && biologicalFlightActive && wings >= 0.45D
                && onGround() && !isInWater() && !isPassenger() && organEnergy() > 0.0D) {
            Vec3 takeoff = getDeltaMovement();
            setDeltaMovement(takeoff.x, Math.max(takeoff.y, 0.34D), takeoff.z);
            hasImpulse = true;
        }
        super.travel(input);
        if (!serverAi) return;
        // Flight cannot remain latched while the body is swimming, mounted, or no
        // longer has mature wings. Otherwise it can unexpectedly resume later from
        // an obsolete movement order when the condition clears.
        if (biologicalFlightActive
                && (isInWater() || isPassenger() || wings < 0.45D)) {
            biologicalFlightActive = false;
            biologicalFlightLanding = false;
            biologicalFlightTicks = 0;
            biologicalLandingPos = null;
        }
        if (onGround()) {
            if (biologicalFlightActive && biologicalFlightLanding) {
                // Any confirmed ground contact ends the landing transition. Do not
                // re-trigger take-off from the same still-active navigation order.
                biologicalFlightActive = false;
                biologicalFlightLanding = false;
                biologicalFlightTicks = 0;
                biologicalLandingPos = null;
                biologicalFlightTakeoffBlockedUntil = level().getGameTime() + 60L;
                setDeltaMovement(getDeltaMovement().x, 0.0D, getDeltaMovement().z);
                getNavigation().stop();
            }
            if (!biologicalFlightActive && tickCount % 10 == 0)
                setOrganEnergy(organEnergy() + 1.0D);
            if (!biologicalFlightActive) return;
        }
        if (biologicalFlightActive && wings >= 0.45D && !isInWater() && !isPassenger()) {
            if (!(level() instanceof ServerLevel serverLevel)) return;
            biologicalFlightTicks++;
            if (organEnergy() <= 0.0D || biologicalFlightTicks >= 360
                    || !hasCommandedMove) biologicalFlightLanding = true;
            if (!biologicalFlightLanding && distanceToSqr(commandedFinalX, getY(), commandedFinalZ) < 100.0D)
                biologicalFlightLanding = true;
            if (biologicalFlightLanding && biologicalLandingPos != null
                    && !isSafeBiologicalLanding(serverLevel, biologicalLandingPos)) {
                // Terrain may change while the NPC is airborne; never trust a cached
                // landing point without checking its support, hazards and full body box.
                biologicalLandingPos = null;
            }
            if (biologicalFlightLanding && biologicalLandingPos == null) {
                // Prefer a safe site near the destination, then search around the NPC.
                biologicalLandingPos = findSafeBiologicalLanding(serverLevel,
                        hasCommandedMove ? commandedFinalX : getX(),
                        hasCommandedMove ? commandedFinalZ : getZ());
                if (biologicalLandingPos == null)
                    biologicalLandingPos = findSafeBiologicalLanding(serverLevel, getX(), getZ());
                // If terrain is unsuitable or unloaded, keep a controlled descent over
                // the current column instead of cancelling landing or hovering forever.
            }
            Vec3 velocity = getDeltaMovement();
            double lift;
            if (biologicalFlightLanding) {
                if (biologicalLandingPos != null) {
                    double targetY = biologicalLandingPos.getY() + 0.15D;
                    lift = getY() > targetY + 0.35D ? -0.075D : -0.025D;
                    // Repath at a low cadence; rebuilding the same path every tick
                    // prevents the navigator from making stable progress.
                    if (tickCount % 10 == 0 || getNavigation().isDone()) {
                        net.minecraft.world.level.pathfinder.Path landingPath =
                                findBiologicalLandingPath(serverLevel, biologicalLandingPos);
                        if (landingPath == null) {
                            // The route can become blocked after target selection. Discard
                            // it and search again instead of repeatedly pushing into a wall.
                            biologicalLandingPos = null;
                        } else {
                            getNavigation().moveTo(landingPath, 0.9D);
                        }
                    }
                } else {
                    // No collision-free landing column is currently available. Descend
                    // slowly and retry the local search periodically without force-loading.
                    lift = -0.045D;
                    if (tickCount % 20 == 0)
                        biologicalLandingPos = findSafeBiologicalLanding(serverLevel, getX(), getZ());
                }
            } else {
                net.minecraft.world.level.pathfinder.Path path = getNavigation().getPath();
                net.minecraft.world.level.pathfinder.Node next = path == null || path.isDone()
                        ? null : path.getNextNode();
                if (next == null) {
                    // A powered flyer without a live route has no meaningful altitude
                    // target. Begin the normal landing flow rather than climbing in place
                    // and draining energy indefinitely.
                    biologicalFlightLanding = true;
                    biologicalLandingPos = findSafeBiologicalLanding(serverLevel, getX(), getZ());
                    lift = -0.045D;
                } else {
                    double targetY = next.y + 2.5D;
                    lift = getY() < targetY ? 0.095D : -0.012D;
                }
            }
            double horizontal = 1.0D + 0.10D * wings;
            Vec3 requestedFlightVelocity = new Vec3(
                    velocity.x * horizontal, lift, velocity.z * horizontal);
            Vec3 collisionSafeVelocity = constrainBiologicalFlightVelocity(
                    serverLevel, requestedFlightVelocity);
            // When a wall blocks the commanded horizontal leg, ask the existing
            // strategic waypoint planner for a reachable detour. Keep a cooldown so
            // a tight corner cannot trigger path construction every tick.
            boolean horizontalBlocked = Math.abs(requestedFlightVelocity.x) > 0.015D
                    && Math.abs(collisionSafeVelocity.x) < Math.abs(requestedFlightVelocity.x) * 0.25D
                    || Math.abs(requestedFlightVelocity.z) > 0.015D
                    && Math.abs(collisionSafeVelocity.z) < Math.abs(requestedFlightVelocity.z) * 0.25D;
            if (!biologicalFlightLanding && horizontalBlocked && hasCommandedMove
                    && serverLevel.getGameTime() >= biologicalFlightRepathAt) {
                biologicalFlightRepathAt = serverLevel.getGameTime() + 20L;
                if (setNextCommandWaypoint(serverLevel)) {
                    // setNextCommandWaypoint updates the active leg and resets the
                    // navigator; ManualMoveGoal resumes it on its next tick.
                    getNavigation().stop();
                }
            }
            // A blocked upward impulse is not retained: this prevents repeated
            // acceleration against ceilings while allowing horizontal escape.
            setDeltaMovement(collisionSafeVelocity);
            fallDistance = 0.0F;
            // Energy represents actual wing work. Do not drain it when collision
            // resolution has stopped every component of the requested movement.
            // In particular, a flyer pressed against a wall must not exhaust itself
            // while waiting for the collision-triggered waypoint retry.
            if (collisionSafeVelocity.lengthSqr() > 0.0025D) {
                setOrganEnergy(organEnergy()
                        - (biologicalFlightLanding ? 0.10D : 0.20D + 0.15D * wings));
            }
        } else if (wings >= 0.25D && !isInWater() && getDeltaMovement().y < -0.08D
                && organEnergy() > 0.0D) {
            Vec3 velocity = getDeltaMovement();
            double horizontal = 1.0D + 0.08D * wings;
            double descentLimit = -0.12D - 0.10D * (1.0D - wings);
            setDeltaMovement(velocity.x * horizontal, Math.max(velocity.y, descentLimit),
                    velocity.z * horizontal);
            fallDistance = Math.max(0.0F, fallDistance - 0.35F * (float) wings);
            setOrganEnergy(organEnergy() - (0.10D + 0.12D * wings));
        }
    }

    /**
     * A mature tail stabilizes the body against horizontal knockback. Vertical force is
     * deliberately preserved so explosions, falls and launch effects keep their semantics.
     */
    @Override
    public void knockback(double strength, double x, double z) {
        double tail = organMaturity("tail");
        double stability = biologicalOrganActive("tail", 0.25D) ? 0.18D * tail : 0.0D;
        super.knockback(strength * (1.0D - stability), x, z);
    }

    /** Horns and tusks add a small, maturity-scaled impact bonus to successful melee hits. */
    @Override
    public boolean doHurtTarget(net.minecraft.world.entity.Entity target) {
        boolean hit = super.doHurtTarget(target);
        if (!hit || level().isClientSide || !(target instanceof LivingEntity living) || !living.isAlive()) return hit;
        double horn = organMaturity("horns");
        double tusk = organMaturity("tusks");
        double extraArms = organMaturity("extra_arms");
        double bonus = (horn >= 0.25D ? 1.5D * horn : 0.0D)
                + (tusk >= 0.25D ? 1.0D * tusk : 0.0D)
                + (extraArms >= 0.30D ? 0.75D * extraArms : 0.0D);
        if (bonus > 0.0D) living.hurt(damageSources().mobAttack(this), (float) bonus);
        return true;
    }

    /**
     * Keep vanilla/MAQAN attack authority, but let an installed Epic Fight humanoid
     * patch supply the visual attack animation. Global stun-only patches are ignored.
     * A profile may override the animation with wf_people_epicfight_attack_animation.
     */
    @Override
    public void swing(InteractionHand hand) {
        super.swing(hand);
        if (level().isClientSide || hand != InteractionHand.MAIN_HAND) return;
        // Work/tool swings also call swing(); only a live combat target represents an attack.
        if (getTarget() == null || !getTarget().isAlive()) return;
        recordAttackStarted();
        // The registered MAQAN HumanoidMobPatch owns Epic Fight attack clips. Do not
        // start a second one-shot animation on top of its weapon behavior series.
        if (!EpicFightIntegration.hasMaqanPatch(this)) {
            String animation = getPersistentData().getString("wf_people_epicfight_attack_animation");
            if (!animation.isBlank()) EpicFightCompatibility.playHumanoidAnimation(this, animation);
        }
    }

    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (!this.level().isClientSide && player instanceof ServerPlayer sp) PeopleMod.interact(sp, this);
        return InteractionResult.sidedSuccess(this.level().isClientSide);
    }

    /** Раз в 5 секунд: тело исчезает, если рядом нет игроков или персонаж умер/неизвестен; иначе обновляет имя. */
    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        if (combatStunnedUntil != Long.MIN_VALUE && this.level().getGameTime() >= combatStunnedUntil) {
            combatStunnedUntil = Long.MIN_VALUE;
            this.entityData.set(COMBAT_STUNNED, false);
        }
        if (!(this.level() instanceof ServerLevel sl)) return;
        if (!followPlayerId.isBlank() && tickCount % 20 == 0) {
            try {
                net.minecraft.world.entity.Entity followed = sl.getEntity(java.util.UUID.fromString(followPlayerId));
                if (!(followed instanceof net.minecraft.world.entity.LivingEntity living)
                        || !living.isAlive() || followed == this || followed.level() != sl) {
                    followPlayerId = "";
                    hasCommandedMove = false;
                    requestBiologicalLanding();
                    getNavigation().stop();
                    notifyController("следование прекращено: выбранная цель недоступна в этом измерении");
                } else if (distanceToSqr(living) > 16.0D) {
                    String followedId = followPlayerId;
                    if (commandMove(living.getX(), living.getZ())) followPlayerId = followedId;
                } else {
                    hasCommandedMove = false;
                    requestBiologicalLanding();
                    getNavigation().stop();
                }
            } catch (IllegalArgumentException ignored) {
                followPlayerId = "";
                hasCommandedMove = false;
                requestBiologicalLanding();
                getNavigation().stop();
            }
        }
        if (guardOrder && hasFormationHold) {
            // Combat is a short local detour around the assigned formation post, not a
            // release from squad duty. Role changes reach this policy through Character projection.
            double engagementRadius = biologicalDetectionRange(CombatDoctrine.formationEngagementRadius(this));
            net.minecraft.world.entity.LivingEntity currentTarget = getTarget();
            if (currentTarget != null) {
                double dx = currentTarget.getX() - formationHoldX;
                double dz = currentTarget.getZ() - formationHoldZ;
                if (dx * dx + dz * dz > engagementRadius * engagementRadius) {
                    setTarget(null);
                    getNavigation().stop();
                }
            }
            if (getTarget() == null && tickCount % 20 == 0) {
                net.minecraft.world.entity.LivingEntity nearest = null;
                double best = engagementRadius * engagementRadius;
                AABB combatArea = new AABB(formationHoldX - engagementRadius, getY() - 4.0D,
                        formationHoldZ - engagementRadius, formationHoldX + engagementRadius,
                        getY() + 4.0D, formationHoldZ + engagementRadius);
                for (net.minecraft.world.entity.LivingEntity candidate : sl.getEntitiesOfClass(
                        net.minecraft.world.entity.LivingEntity.class, combatArea)) {
                    if (candidate == this || !candidate.isAlive() || !hasLineOfSight(candidate)
                            || !(candidate instanceof net.minecraft.world.entity.monster.Enemy)) continue;
                    double dx = candidate.getX() - formationHoldX;
                    double dz = candidate.getZ() - formationHoldZ;
                    double distance = dx * dx + dz * dz;
                    if (distance < best) { best = distance; nearest = candidate; }
                }
                if (nearest != null) setTarget(nearest);
                else if (!hasCommandedMove) {
                    double dx = getX() - formationHoldX, dz = getZ() - formationHoldZ;
                    if (dx * dx + dz * dz > 2.25D)
                        getNavigation().moveTo(formationHoldX, getY(), formationHoldZ, 0.9D);
                }
            }
        } else if (guardOrder && getTarget() == null && tickCount % 20 == 0) {
            net.minecraft.world.entity.LivingEntity nearest = null;
            double guardSenseRange = biologicalDetectionRange(10.0D);
            double best = guardSenseRange * guardSenseRange;
            for (net.minecraft.world.entity.LivingEntity candidate : sl.getEntitiesOfClass(
                    net.minecraft.world.entity.LivingEntity.class, getBoundingBox().inflate(guardSenseRange))) {
                if (candidate == this || !candidate.isAlive() || !hasLineOfSight(candidate)
                        || !(candidate instanceof net.minecraft.world.entity.monster.Enemy)) continue;
                double distance = distanceToSqr(candidate);
                if (distance < best) { best = distance; nearest = candidate; }
            }
            if (nearest != null) setTarget(nearest);
        }
        if (attackMoveOrder && hasCommandedMove && getTarget() == null && tickCount % 10 == 0) {
            net.minecraft.world.entity.LivingEntity nearest = null;
            double attackSenseRange = biologicalDetectionRange(8.0D);
            double best = attackSenseRange * attackSenseRange;
            for (net.minecraft.world.entity.LivingEntity candidate : sl.getEntitiesOfClass(
                    net.minecraft.world.entity.LivingEntity.class, getBoundingBox().inflate(attackSenseRange))) {
                if (candidate == this || !candidate.isAlive() || !hasLineOfSight(candidate)
                        || !(candidate instanceof net.minecraft.world.entity.monster.Enemy)) continue;
                double distance = distanceToSqr(candidate);
                if (distance < best) { best = distance; nearest = candidate; }
            }
            if (nearest != null) setTarget(nearest);
        }
        tickCommandedBlock(sl);
        // Replicate only the visual state; the authoritative work order remains server-owned.
        this.entityData.set(VISUAL_WORKING, commandedBlock != null);
        if (this.tickCount % 100 != 7) return;
        if (!SimulationLod.shouldRetainPeople(sl.dimension().location().toString(), getX(), getZ())) {
            // Do not despawn a body while it is still executing a player order.
            // Once the order is complete, normal distance-based materialization resumes.
            if (hasCommandedMove || getTarget() != null || commandedBlock != null) return;
            discard();
            return;
        }
        CharacterRegistry reg = PeopleMod.peek(sl);
        if (reg == null) return;
        try (CharacterAccessService.Lease lease = reg.access().acquire(charId)) {
            if (lease == null || !lease.get().alive) {
                discard();
                return;
            }
            bind(lease.get());
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("wf_char", charId); // legacy/map-local lookup key
        tag.putString("wf_global_char", globalCharacterId()); // canonical cross-system identity
        tag.putString("wf_owner",ownerId());
        tag.putString("wf_controller",controllerId());
        tag.putBoolean("wf_has_post", hasPost);
        tag.putBoolean("wf_post_override", playerCommandOverridesPost);
        tag.putBoolean("wf_attack_move", attackMoveOrder);
        // Persist the active leg as well as the queued tail. Without these fields an
        // entity restored after chunk unload keeps flight state but loses its actual
        // destination, causing an unnecessary landing or a stranded movement order.
        tag.putBoolean("wf_has_commanded_move", hasCommandedMove);
        tag.putDouble("wf_command_move_x", commandedMoveX);
        tag.putDouble("wf_command_move_z", commandedMoveZ);
        tag.putDouble("wf_command_final_x", commandedFinalX);
        tag.putDouble("wf_command_final_z", commandedFinalZ);
        tag.putBoolean("wf_patrol", patrolOrder);
        tag.putBoolean("wf_patrol_returning", patrolReturning);
        tag.putBoolean("wf_hold", holdPosition);
        tag.putBoolean("wf_guard", guardOrder);
        tag.putBoolean("wf_formation_hold", hasFormationHold);
        tag.putDouble("wf_formation_x", formationHoldX);
        tag.putDouble("wf_formation_z", formationHoldZ);
        tag.putString("wf_follow_player", followPlayerId);
        tag.putDouble("wf_patrol_ox", patrolOriginX);
        tag.putDouble("wf_patrol_oz", patrolOriginZ);
        tag.putDouble("wf_patrol_dx", patrolDestinationX);
        tag.putDouble("wf_patrol_dz", patrolDestinationZ);
        tag.putInt("wf_post_x", postX);
        tag.putInt("wf_post_z", postZ);
        ListTag queued = new ListTag();
        for (Vec3 point : queuedMoveOrders) {
            CompoundTag entry = new CompoundTag();
            entry.putDouble("x", point.x);
            entry.putDouble("z", point.z);
            queued.add(entry);
        }
        tag.put("wf_move_queue", queued);
        // Block work is an active order too: persist its target and mode so a chunk
        // unload cannot silently turn a gather/build task into an ordinary move.
        if (commandedBlock != null) {
            tag.putLong("wf_commanded_block", commandedBlock.asLong());
            tag.putInt("wf_commanded_block_mode", commandedBlockMode);
            tag.putBoolean("wf_commanded_block_failed", commandedBlockFailed);
        }
        if (commandedProgressBlock != null) {
            tag.putLong("wf_work_progress_pos", commandedProgressBlock.asLong());
            tag.putInt("wf_work_progress", commandedBlockProgress);
        }
        tag.putBoolean("wf_bio_flight", biologicalFlightActive);
        tag.putBoolean("wf_bio_flight_landing", biologicalFlightLanding);
        tag.putInt("wf_bio_flight_ticks", Math.max(0, Math.min(360, biologicalFlightTicks)));
        if (biologicalLandingPos != null)
            tag.putLong("wf_bio_landing_pos", biologicalLandingPos.asLong());
        tag.putInt("wf_variant", variant());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        charId = tag.getString("wf_char");
        // Older entity saves only have wf_char (the local ID). Do not publish that as a UUID;
        // the next authoritative registry bind will repopulate the canonical synchronized ID.
        String globalCharacterId = tag.getString("wf_global_char");
        this.entityData.set(CHARACTER, globalCharacterId);
        ownerId=tag.getString("wf_owner");
        this.entityData.set(OWNER,ownerId);
        this.entityData.set(CONTROLLER, tag.getString("wf_controller"));
        hasPost = tag.getBoolean("wf_has_post");
        playerCommandOverridesPost = tag.getBoolean("wf_post_override");
        attackMoveOrder = tag.getBoolean("wf_attack_move");
        double savedMoveX = tag.getDouble("wf_command_move_x");
        double savedMoveZ = tag.getDouble("wf_command_move_z");
        double savedFinalX = tag.getDouble("wf_command_final_x");
        double savedFinalZ = tag.getDouble("wf_command_final_z");
        boolean validSavedMove = Double.isFinite(savedMoveX) && Double.isFinite(savedMoveZ)
                && Double.isFinite(savedFinalX) && Double.isFinite(savedFinalZ)
                && Math.abs(savedMoveX) <= 30_000_000 && Math.abs(savedMoveZ) <= 30_000_000
                && Math.abs(savedFinalX) <= 30_000_000 && Math.abs(savedFinalZ) <= 30_000_000;
        hasCommandedMove = tag.getBoolean("wf_has_commanded_move") && validSavedMove;
        if (validSavedMove) {
            commandedMoveX = savedMoveX;
            commandedMoveZ = savedMoveZ;
            commandedFinalX = savedFinalX;
            commandedFinalZ = savedFinalZ;
        }
        patrolOrder = tag.getBoolean("wf_patrol") && hasCommandedMove;
        patrolReturning = tag.getBoolean("wf_patrol_returning");
        holdPosition = tag.getBoolean("wf_hold");
        guardOrder = tag.getBoolean("wf_guard");
        hasFormationHold = tag.getBoolean("wf_formation_hold");
        formationHoldX = tag.getDouble("wf_formation_x");
        formationHoldZ = tag.getDouble("wf_formation_z");
        followPlayerId = tag.getString("wf_follow_player");
        patrolOriginX = tag.getDouble("wf_patrol_ox");
        patrolOriginZ = tag.getDouble("wf_patrol_oz");
        patrolDestinationX = tag.getDouble("wf_patrol_dx");
        patrolDestinationZ = tag.getDouble("wf_patrol_dz");
        // Old or corrupted entity NBT can contain NaN/infinite patrol coordinates.
        // Keep a valid active movement leg, but disable the cyclic patrol transition
        // so reaching its endpoint cannot poison the next waypoint calculation.
        boolean validPatrol = Double.isFinite(patrolOriginX) && Double.isFinite(patrolOriginZ)
                && Double.isFinite(patrolDestinationX) && Double.isFinite(patrolDestinationZ)
                && Math.abs(patrolOriginX) <= 30_000_000 && Math.abs(patrolOriginZ) <= 30_000_000
                && Math.abs(patrolDestinationX) <= 30_000_000 && Math.abs(patrolDestinationZ) <= 30_000_000;
        if (patrolOrder && !validPatrol) {
            patrolOrder = false;
            patrolReturning = false;
        }
        postX = tag.getInt("wf_post_x");
        postZ = tag.getInt("wf_post_z");
        queuedMoveOrders.clear();
        commandedBlock = null;
        commandedBlocks.clear();
        commandedBlockMode = 0;
        commandedBlockFailed = false;
        if (tag.contains("wf_commanded_block")) {
            BlockPos savedBlock = BlockPos.of(tag.getLong("wf_commanded_block"));
            int savedMode = tag.getInt("wf_commanded_block_mode");
            if (savedBlock.getY() >= level().getMinBuildHeight()
                    && savedBlock.getY() < level().getMaxBuildHeight()
                    && Math.abs((long) savedBlock.getX()) <= 30_000_000L
                    && Math.abs((long) savedBlock.getZ()) <= 30_000_000L
                    && (savedMode == 1 || savedMode == 2)) {
                commandedBlock = savedBlock.immutable();
                commandedBlockMode = savedMode;
                commandedBlockFailed = tag.getBoolean("wf_commanded_block_failed");
                hasCommandedMove = validSavedMove && tag.getBoolean("wf_has_commanded_move");
            }
        }
        ListTag queued = tag.getList("wf_move_queue", net.minecraft.nbt.Tag.TAG_COMPOUND);
        for (int i = 0; i < queued.size() && i < 32; i++) {
            CompoundTag entry = queued.getCompound(i);
            double x = entry.getDouble("x"), z = entry.getDouble("z");
            if (Double.isFinite(x) && Double.isFinite(z)
                    && Math.abs(x) <= 30_000_000 && Math.abs(z) <= 30_000_000)
                queuedMoveOrders.addLast(new Vec3(x, 0.0D, z));
        }
        clearCommandedBlockProgress();
        if (tag.contains("wf_work_progress_pos") && commandedBlock != null) {
            BlockPos progressPos = BlockPos.of(tag.getLong("wf_work_progress_pos"));
            if (progressPos.equals(commandedBlock) && isChunkLoaded(level(), progressPos)) {
                commandedProgressBlock = progressPos.immutable();
                commandedBlockProgress = Math.max(0, Math.min(199, tag.getInt("wf_work_progress")));
            }
        }
        biologicalFlightActive = tag.getBoolean("wf_bio_flight");
        biologicalFlightLanding = tag.getBoolean("wf_bio_flight_landing");
        biologicalFlightTicks = Math.max(0, Math.min(360, tag.getInt("wf_bio_flight_ticks")));
        biologicalLandingPos = tag.contains("wf_bio_landing_pos")
                ? BlockPos.of(tag.getLong("wf_bio_landing_pos")).immutable() : null;
        // Do not restore powered flight if the entity is grounded, has lost its wings,
        // or its persisted energy is exhausted. Airborne entities resume in landing mode.
        if (onGround() || organMaturity("wings") < 0.45D || organEnergy() <= 0.0D) {
            biologicalFlightActive = false;
            biologicalFlightLanding = false;
            biologicalFlightTicks = 0;
            biologicalLandingPos = null;
        } else if (biologicalFlightActive) {
            biologicalFlightLanding = true;
            biologicalLandingPos = null; // Revalidate the site against the newly loaded world.
        }
        this.entityData.set(VARIANT, tag.getInt("wf_variant"));
    }
}
