package dev.worldforge.settle.mc;

import dev.worldforge.settle.Building;
import dev.worldforge.settle.Worker;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.CharacterDevelopment;
import dev.worldforge.people.CharacterStats;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.PopulationSimulation;
import dev.worldforge.people.mc.PeopleMod;
import net.minecraft.core.BlockPos;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.level.pathfinder.BlockPathTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.chunk.ChunkStatus;

import java.util.ArrayList;
import java.util.List;
import java.util.EnumSet;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Тело рабочего поселения. Хранит только id поселения и рабочего; всё остальное берётся из симуляции.
 * Не сохраняется в мир: тела создаёт и убирает {@link Bodies}.
 */
public class WFWorker extends PathfinderMob {
    private static final EntityDataAccessor<String> SYNC_COLONY = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> SYNC_OWNER = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> SYNC_PERSON = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> SYNC_PROFESSION = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<Integer> SYNC_WORKER_ID = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> SYNC_BUILDING = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> SYNC_STATUS = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> SYNC_WORK_AREA = SynchedEntityData.defineId(WFWorker.class, EntityDataSerializers.STRING);
    public String colonyId = "";
    public int workerId;
    private int age;
    /** Pins the canonical resident for exactly the lifetime of this physical body. */
    private CharacterAccessService.Lease canonicalCharacterLease;
    /** Incremental forestry job state; one log is worked at a time instead of deleting the tree in one tick. */
    private BlockPos fellingSeed;
    private final ArrayDeque<BlockPos> fellingLogs = new ArrayDeque<>();
    private int fellingProgress;
    private double fellingSkillMultiplier = 1.0D;
    /** Incremental breaking state for construction-site clearance and explicit demolition. */
    private BlockPos clearanceTarget;
    private int clearanceProgress;
    private void clearClearance() {
        if (level() instanceof net.minecraft.server.level.ServerLevel server && clearanceTarget != null)
            server.destroyBlockProgress(getId(), clearanceTarget, -1);
        clearanceTarget = null;
        clearanceProgress = 0;
    }
    private void clearFelling() {
        if (level() instanceof net.minecraft.server.level.ServerLevel server && fellingSeed != null)
            server.destroyBlockProgress(getId(), fellingLogs.peekFirst() == null ? fellingSeed : fellingLogs.peekFirst(), -1);
        fellingSeed = null;
        fellingLogs.clear();
        fellingProgress = 0;
        fellingSkillMultiplier = 1.0D;
    }

    public boolean retainCanonicalCharacter() {
        if (canonicalCharacterLease != null && !canonicalCharacterLease.isClosed()) return true;
        String globalId = characterId();
        if (globalId == null || globalId.isBlank()) return false;
        CharacterRegistry registry = PeopleMod.authority().registryForGlobal(globalId);
        if (registry == null) return false;
        CharacterAccessService.Lease lease = registry.access().acquirePresenceGlobal(globalId);
        if (lease == null || !globalId.equals(lease.get().globalId)) {
            if (lease != null) lease.close();
            return false;
        }
        canonicalCharacterLease = lease;
        return true;
    }

    /**
     * Resolves a real work-order mode through the canonical profession catalog.
     * Legacy professions without action metadata retain their previous behavior.
     */
    private boolean canPerformCatalogAction(String mode) {
        if (mode == null || mode.isBlank()) return true;
        var definitions = PeopleMod.PROFESSIONS;
        var definition = definitions == null ? null : definitions.get(professionId());
        if (definition == null || definition.workActions.isEmpty()) return true;
        if (!retainCanonicalCharacter()) return false;
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        if (lease == null || lease.isClosed()) return false;
        try {
            return definition.canPerformWorkMode(lease.get(), mode);
        } catch (RuntimeException unavailableProfile) {
            return false;
        }
    }


    /** Construction speed is derived from the canonical Character, not a second worker-side skill store. */
    public double constructionWorkRate() {
        Worker resident = worker();
        if (resident == null || !resident.canPerform("builder")) return 0.0D;
        double rate = resident.productivity("builder");
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        if (lease == null || lease.isClosed()) return rate;
        try {
            Character person = lease.get();
            int construction = CharacterStats.skillRank(person, "construction");
            int engineering = CharacterStats.skillRank(person, "engineering");
            rate *= 1.0D + Math.min(0.75D, construction * 0.035D)
                    + Math.min(0.25D, engineering * 0.02D);
            if (person.traits.contains("diligent") || person.traits.contains("perfectionist")) rate *= 1.05D;
            if (person.traits.contains("lazy")) rate *= 0.88D;
            String archetype = CharacterDevelopment.characterClass(person).toLowerCase(java.util.Locale.ROOT);
            if (archetype.contains("architect") || archetype.contains("engineer") || archetype.contains("builder"))
                rate *= 1.08D;
            var profession = PeopleMod.PROFESSIONS == null ? null : PeopleMod.PROFESSIONS.get(professionId());
            if (profession != null) rate *= profession.masteryWorkRate(person);
        } catch (RuntimeException ignored) {
            // A missing/evicted optional profile must never stop an otherwise valid build.
        }
        return Math.max(0.65D, Math.min(2.5D, rate));
    }

    /** Bounded canonical skill and trait multiplier for physical extraction work. */
    private double extractionWorkRate(String resource) {
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        if (lease == null || lease.isClosed()) return 1.0D;
        try {
            Character person = lease.get();
            String skill = "stone".equals(resource) ? "craftsmanship" : "engineering";
            double rate = 1.0D + Math.min(0.50D, Math.max(0, CharacterStats.skillRank(person, skill)) * 0.025D);
            if (person.traits.contains("diligent") || person.traits.contains("industrious")) rate *= 1.05D;
            if (person.traits.contains("lazy")) rate *= 0.90D;
            var profession = PeopleMod.PROFESSIONS == null ? null : PeopleMod.PROFESSIONS.get(professionId());
            if (profession != null) rate *= profession.masteryWorkRate(person);
            return Math.max(0.75D, Math.min(1.75D, rate));
        } catch (RuntimeException ignored) {
            return 1.0D;
        }
    }


    /**
     * Credits one unit of canonical profession XP only after a physical settlement task succeeds.
     * Forestry and extraction keep their existing resource-specific progression paths to avoid double credit.
     */
    private void recordProfessionWork(String mode) {
        if (mode == null || mode.isBlank()) return;
        Worker resident = worker();
        if (resident == null || resident.generalist()) return;
        var definitions = PeopleMod.PROFESSIONS;
        var definition = definitions == null ? null : definitions.get(professionId());
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        if (definition == null || lease == null || lease.isClosed()) return;
        try {
            Character person = lease.get();
            String action = definition.actionForWorkMode(mode);
            if (action.isEmpty()) return;
            PopulationSimulation.recordProfessionPractice(person, definition.id, action);
            // Forestry and extraction retain their established resource-specific XP paths.
            if ("wood".equals(mode) || "stone".equals(mode) || "ore".equals(mode)) return;
            String skill = definition.skillForWorkMode(person, mode);
            if (!skill.isEmpty()) CharacterStats.trainSkill(person, skill, 1L);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // Optional career progression must never roll back a completed physical task.
        }
    }

    /**
     * A completed work order can trigger one nearby master-led lesson.
     * Pairing is derived from already-loaded workers in this colony; the apprentice's cooldown
     * is stored on the canonical Character so unloading/restarting cannot reset lesson frequency.
     */
    /**
     * A completed work order can trigger one lesson at the apprentice's actual assigned workplace.
     * Both workers must be rostered to the same active building; its production slots bound the
     * shared classroom capacity while the mentor's rank bounds their personal student load.
     */
    private void recordNearbyMentorship(String mode) {
        if (!(level() instanceof net.minecraft.server.level.ServerLevel server)
                || !retainCanonicalCharacter()) return;
        Worker apprenticeWorker = worker();
        Colony settlement = colony();
        if (apprenticeWorker == null || apprenticeWorker.building <= 0 || settlement == null) return;
        Building workplace = settlement.s.building(apprenticeWorker.building);
        if (workplace == null || workplace.state != Building.State.DONE || workplace.paused) return;
        int workplaceCapacity;
        var definitions = PeopleMod.PROFESSIONS;
        var definition = definitions == null ? null : definitions.get(professionId());
        CharacterAccessService.Lease apprenticeLease = canonicalCharacterLease;
        if (definition == null || apprenticeLease == null || apprenticeLease.isClosed()
                || definition.primarySkill.isEmpty()) return;
        workplaceCapacity = definition.mentorshipWorkplaceCapacity(workplace.def.slots());
        if (workplaceCapacity <= 0) return;
        String action = definition.actionForWorkMode(mode);
        if (action.isEmpty()) return;
        try {
            Character apprentice = apprenticeLease.get();
            if (!apprentice.alive || !professionId().equals(dev.worldforge.people.PopulationSimulation.profession(apprentice))) return;
            Object nextRaw = apprentice.props.get("profession.mentorship.next_game_time");
            long nextLesson = nextRaw instanceof Number number ? Math.max(0L, number.longValue()) : 0L;
            long now = server.getGameTime();
            if (now < nextLesson) return;

            Object storedWorkplace = apprentice.props.get("profession.mentorship.workplace_id");
            Object storedMentor = apprentice.props.get("profession.mentorship.mentor_id");
            WFWorker bestMentor = null;
            int bestRank = -1;
            for (WFWorker candidate : server.getEntitiesOfClass(WFWorker.class, getBoundingBox().inflate(16.0D),
                    other -> other != this && colonyId.equals(other.colonyId)
                            && professionId().equals(other.professionId()) && other.isAlive())) {
                Worker mentorWorker = candidate.worker();
                if (mentorWorker == null || mentorWorker.building != workplace.uid
                        || !candidate.retainCanonicalCharacter()) continue;
                CharacterAccessService.Lease mentorLease = candidate.canonicalCharacterLease;
                if (mentorLease == null || mentorLease.isClosed()) continue;
                Character mentor = mentorLease.get();
                if (!mentor.alive || !professionId().equals(dev.worldforge.people.PopulationSimulation.profession(mentor))
                        || !definition.canPerform(mentor, action)) continue;
                String lessonSkill = definition.mentorshipSkill(mentor, apprentice);
                if (lessonSkill.isEmpty()) continue;
                int rank = CharacterStats.skillRank(mentor, lessonSkill);
                if (rank <= bestRank) continue;
                int mentorCapacity = definition.mentorshipCapacity(mentor, lessonSkill);
                if (mentorCapacity <= 0) continue;
                Object storedSkill = apprentice.props.get("profession.mentorship.skill_id");
                boolean alreadyAssigned = mentor.id.equals(storedMentor)
                        && storedWorkplace instanceof Number id && id.intValue() == workplace.uid
                        && lessonSkill.equals(storedSkill);
                int mentorStudents = 0;
                int workplaceStudents = 0;
                for (WFWorker studentWorker : server.getEntitiesOfClass(WFWorker.class,
                        candidate.getBoundingBox().inflate(16.0D),
                        student -> student != candidate && colonyId.equals(student.colonyId)
                                && professionId().equals(student.professionId()) && student.isAlive())) {
                    Worker roster = studentWorker.worker();
                    if (roster == null || roster.building != workplace.uid
                            || !studentWorker.retainCanonicalCharacter()) continue;
                    CharacterAccessService.Lease studentLease = studentWorker.canonicalCharacterLease;
                    if (studentLease == null || studentLease.isClosed()) continue;
                    Character student = studentLease.get();
                    Object assignedMentor = student.props.get("profession.mentorship.mentor_id");
                    Object assignedWorkplace = student.props.get("profession.mentorship.workplace_id");
                    Object assignedSkill = student.props.get("profession.mentorship.skill_id");
                    boolean sameWorkplace = assignedWorkplace instanceof Number id && id.intValue() == workplace.uid;
                    if (student.alive && sameWorkplace && assignedSkill instanceof String skill
                            && definition.trainingSkills.contains(skill)
                            && CharacterStats.skillRank(student, skill) < definition.expertRank) {
                        workplaceStudents++;
                        if (mentor.id.equals(assignedMentor)) mentorStudents++;
                    }
                }
                // Existing pairs remain stable; new pairs must fit both the mentor and workplace.
                if (!alreadyAssigned && (mentorStudents >= mentorCapacity
                        || workplaceStudents >= workplaceCapacity)) continue;
                bestRank = rank;
                bestMentor = candidate;
            }
            if (bestMentor == null) return;
            Character mentor = bestMentor.canonicalCharacterLease.get();
            String lessonSkill = definition.mentorshipSkill(mentor, apprentice);
            if (lessonSkill.isEmpty()) return;
            definition.mentorApprentice(mentor, apprentice, action, lessonSkill, 5L);
            apprentice.props.put("profession.mentorship.skill_id", lessonSkill);
            apprentice.props.put("profession.mentorship.mentor_id", mentor.id);
            apprentice.props.put("profession.mentorship.workplace_id", workplace.uid);
            apprentice.props.put("profession.mentorship.action_id", action);
            apprentice.props.put("profession.mentorship.stage", definition.mentorshipStage(apprentice, lessonSkill));
            apprentice.props.put("profession.mentorship.next_game_time", now + 2400L);
            apprenticeLease.markDirty();
        } catch (RuntimeException ignored) {
            // Optional mentorship must never interrupt a completed physical work order.
        }
    }

    /** Forestry progression is credited only after a real log was removed and stored. */
    private void recordForestryWork(int logs) {
        if (logs <= 0) return;
        Worker resident = worker();
        if (resident == null || resident.generalist()
                || !"lumberjack".equals(resident.permanentProfession())) return;
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        if (lease == null || lease.isClosed()) return;
        try {
            CharacterStats.trainSkill(lease.get(), "survival", logs);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // Older/custom skill catalogs remain compatible; physical work must still complete.
        }
    }

    /** Credit extraction only after a block was actually removed and its resource entered settlement storage. */
    private void recordExtractionWork(String resource, BlockState state) {
        Worker resident = worker();
        if (resident == null || resident.generalist()) return;
        String profession = resident.permanentProfession();
        String skill;
        if ("stonemason".equals(profession) && "stone".equals(resource)) {
            skill = "craftsmanship";
        } else if ("miner".equals(profession) && (state.is(BlockTags.COAL_ORES)
                || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.COPPER_ORES)
                || state.is(BlockTags.GOLD_ORES) || state.is(BlockTags.REDSTONE_ORES)
                || state.is(BlockTags.LAPIS_ORES) || state.is(BlockTags.DIAMOND_ORES)
                || state.is(BlockTags.EMERALD_ORES) )) {
            skill = "engineering";
        } else {
            return;
        }
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        if (lease == null || lease.isClosed()) return;
        try {
            CharacterStats.trainSkill(lease.get(), skill, 1);
        } catch (IllegalArgumentException | IllegalStateException ignored) {
            // Keep extraction functional for legacy/custom characters without the optional skill.
        }
    }

    /** Credit only a permanent builder; general workers can build but never gain specialist ranks. */
    public void recordConstructionBlocks(int blocks) {
        if (blocks <= 0) return;
        Worker resident = worker();
        if (resident == null || resident.generalist()
                || !"builder".equals(resident.permanentProfession())) return;
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        if (lease == null || lease.isClosed()) return;
        try {
            CharacterStats.trainSkill(lease.get(), "construction", blocks);
        } catch (IllegalStateException ignored) {
            // Legacy/generalist Character professions remain valid; they simply do not train specialist skills.
        }
    }

    public void releaseCanonicalCharacter() {
        CharacterAccessService.Lease lease = canonicalCharacterLease;
        canonicalCharacterLease = null;
        if (lease != null) lease.close();
    }

    @Override
    public void remove(RemovalReason reason) {
        releaseCanonicalCharacter();
        super.remove(reason);
    }

    /** Checks only an already-present FULL chunk; false never schedules a chunk load. */
    private static boolean isChunkLoaded(LevelReader level, BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.FULL, false) != null;
    }

    public WFWorker(EntityType<? extends WFWorker> type, Level level) {
        super(type, level);
        this.setPersistenceRequired();
        this.setMaxUpStep(1.0F);
        setPathfindingMalus(BlockPathTypes.DANGER_FIRE, 16.0F);
        setPathfindingMalus(BlockPathTypes.DAMAGE_FIRE, 16.0F);
        setPathfindingMalus(BlockPathTypes.DAMAGE_OTHER, 12.0F);
        setPathfindingMalus(BlockPathTypes.LAVA, 16.0F);
        setPathfindingMalus(BlockPathTypes.POWDER_SNOW, 8.0F);
        setPathfindingMalus(BlockPathTypes.WATER, 3.0F);
    }

    public static AttributeSupplier.Builder attributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20.0).add(Attributes.MOVEMENT_SPEED, 0.4).add(Attributes.FOLLOW_RANGE, 64.0);
    }

    @Override
    protected void registerGoals() {
        if (getNavigation() instanceof GroundPathNavigation g) {
            g.setCanOpenDoors(true);
            g.setCanFloat(true);
        }
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new OpenDoorGoal(this, true));
        goalSelector.addGoal(2, new WorkGoal(this));
        goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 6.0f));
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        entityData.define(SYNC_COLONY, "");
        entityData.define(SYNC_OWNER, "");
        entityData.define(SYNC_PERSON, "");
        entityData.define(SYNC_PROFESSION, "");
        entityData.define(SYNC_WORKER_ID, 0);
        entityData.define(SYNC_BUILDING,0);
        entityData.define(SYNC_STATUS,"");
        entityData.define(SYNC_WORK_AREA,"");
    }

    public String syncedColonyId() { return entityData.get(SYNC_COLONY); }
    public String ownerId() { return entityData.get(SYNC_OWNER); }
    public String characterId() { return entityData.get(SYNC_PERSON); }
    public String professionId() { return entityData.get(SYNC_PROFESSION); }
    public int syncedWorkerId() { return entityData.get(SYNC_WORKER_ID); }
    public int assignedBuildingId() { return entityData.get(SYNC_BUILDING); }
    public String statusLabel() { return entityData.get(SYNC_STATUS); }
    public String workAreaLabel() { return entityData.get(SYNC_WORK_AREA); }

    public Colony colony() { return SettleMod.colony(colonyId); }

    public Worker worker() {
        Colony c = colony();
        return c == null ? null : c.s.worker(workerId);
    }

    public void refreshName() {
        Colony c = colony();
        if (c == null) return;
        entityData.set(SYNC_COLONY, colonyId == null ? "" : colonyId);
        entityData.set(SYNC_OWNER, c.owner == null ? "" : c.owner);
        entityData.set(SYNC_WORKER_ID, Math.max(0, workerId));
        Worker w = c.s.worker(workerId);
        if (w == null) {
            entityData.set(SYNC_PERSON, "");
            entityData.set(SYNC_PROFESSION, "");
            entityData.set(SYNC_BUILDING,0);
            entityData.set(SYNC_STATUS,"");
            entityData.set(SYNC_WORK_AREA,"");
            return;
        }
        entityData.set(SYNC_PERSON, w.person == null ? "" : w.person);
        entityData.set(SYNC_PROFESSION, w.profession == null ? "" : w.profession);
        entityData.set(SYNC_BUILDING,Math.max(0,w.building));
        entityData.set(SYNC_STATUS,w.status==null?"":w.status);
        Colony.WorkOrder area = c.workOrders.get(w.id);
        entityData.set(SYNC_WORK_AREA, area == null ? "" : area.mode + "|" + area.x + "|" + area.z + "|"
                + area.radius + "|" + area.level + "|" + area.overlay + "|" + area.halfX + "|" + area.halfZ);
        ResidentEquipment.sync(this);
        setCustomName(Component.literal(w.name + " (" + c.s.defs.professionName(w.profession) + ")"));
        setCustomNameVisible(true);
    }

    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide || ++age % 40 != 1) return;
        UUID live = Bodies.LIVE.get(Bodies.key(colonyId, workerId));
        if (worker() == null || !getUUID().equals(live)) {                     // лишнее или осиротевшее тело
            discard();
            return;
        }
        ResidentEquipment.autoMaintain(this);
        refreshName();
    }

    @Override
    public boolean shouldBeSaved() { return false; }

    @Override
    public boolean removeWhenFarAway(double d) { return false; }

    @Override
    public boolean isInvulnerableTo(DamageSource src) { return !src.is(DamageTypeTags.BYPASSES_INVULNERABILITY); }

    /** Идёт к зданию рабочего (стройка или место работы), там машет рукой, пока здание строится или работает; без здания бродит у центра. */
    static final class WorkGoal extends Goal {
        private final WFWorker w;
        private int repath, swing, idleTimer, workScan;
        /** Fixed-size nearest-target window avoids allocating/sorting every resource block on each scan. */
        private final long[] nearestWorkPositions = new long[32];
        private final double[] nearestWorkDistances = new double[32];
        private BlockPos cachedWorkTarget;
        private BlockPos idle;
        private BlockPos lastPosition;
        private int stuckTicks;
        private int approachRetry;
        private BlockPos lastNavigationTarget;
        private BlockPos cachedApproachFor;
        private BlockPos cachedApproachTarget;
        private BlockPos activeDetour;
        private BlockPos detourFor;

        WorkGoal(WFWorker w) {
            this.w = w;
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override
        public boolean canUse() { return w.worker() != null; }

        @Override
        public boolean canContinueToUse() { return canUse(); }

        @Override
        public void tick() {
            Colony c = w.colony();
            Worker wk = w.worker();
            if (c == null || wk == null) return;
            BlockPos currentPosition = w.blockPosition();
            if (lastPosition != null && lastPosition.equals(currentPosition) && !w.getNavigation().isDone()) {
                if (++stuckTicks >= 60) {
                    w.getNavigation().stop();
                    repath = 0;
                    stuckTicks = 0;
                    c.s.updateWorker(wk, current -> current.status = "застрял: перестраивает маршрут");
                }
            } else {
                stuckTicks = 0;
            }
            lastPosition = currentPosition;
            Building b = wk.building == 0 ? null : c.s.building(wk.building);
            BlockPos target;
            boolean working = false;
            Colony.WorkOrder area = (wk.manualOrder || wk.manualFollow || wk.formationHold
                    || "travelling".equals(wk.lifeActionStage) || "performing".equals(wk.lifeActionStage))
                    ? null : c.workOrders.get(wk.id);
            BlockPos resourceTarget = null;
            if (area != null) {
                if (--workScan <= 0 || cachedWorkTarget == null
                        || !isChunkLoaded(w.level(), cachedWorkTarget)
                        || !isWorkTarget(w.level().getBlockState(cachedWorkTarget), area.mode)
                        || ("level".equals(area.mode) && cachedWorkTarget.getY() <= area.heightAt(cachedWorkTarget.getX(), cachedWorkTarget.getZ(), area.level))) {
                    cachedWorkTarget = findWorkTarget(w, c, area);
                    workScan = 30;
                }
                resourceTarget = cachedWorkTarget;
                // Keep the same tree job active while its trunk is being processed log by log.
                if ("wood".equals(area.mode) && !w.fellingLogs.isEmpty()) {
                    resourceTarget = w.fellingLogs.peekFirst();
                    cachedWorkTarget = resourceTarget.immutable();
                } else if (!"wood".equals(area.mode) && !w.fellingLogs.isEmpty()) {
                    w.clearFelling();
                }
            } else if (!w.fellingLogs.isEmpty()) {
                w.clearFelling();
            }
            if (area != null) {
                if (resourceTarget != null) {
                    if (!resourceTarget.equals(cachedApproachFor)
                            || (cachedApproachTarget != null && !isChunkLoaded(w.level(), cachedApproachTarget))
                            || --approachRetry <= 0) {
                        cachedApproachFor = resourceTarget.immutable();
                        cachedApproachTarget = workApproachTarget(w, resourceTarget);
                        if (cachedApproachTarget == null) cachedApproachTarget = placeTemporaryStep(w, c, resourceTarget);
                        approachRetry = 20;
                    }
                    if (cachedApproachTarget == null) {
                        target = w.blockPosition();
                        c.s.updateWorker(wk, current -> current.status = "нет прямого доступа: ищет обход или безопасную опору");
                    } else {
                        target = cachedApproachTarget;
                        working = true;
                    }
                } else {
                    BlockPos waypoint = workWaypoint(w, area);
                    if (waypoint == null) {
                        target = w.blockPosition();
                        c.s.updateWorker(wk, current -> current.status = "участок обработан");
                    } else {
                        int tx = waypoint.getX(), tz = waypoint.getZ();
                        int ty = isChunkLoaded(w.level(), new BlockPos(tx, w.getBlockY(), tz))
                                ? w.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz)
                                : w.getBlockY();
                        target = new BlockPos(tx, ty, tz);
                        c.s.updateWorker(wk, current -> current.status = "проверяет назначенный участок");
                    }
                }
            } else if (wk.manualFollow) {
                net.minecraft.world.entity.Entity followTarget = null;
                if (w.level() instanceof net.minecraft.server.level.ServerLevel serverLevel
                        && wk.manualFollowOwner != null && !wk.manualFollowOwner.isBlank()) {
                    try { followTarget = serverLevel.getEntity(UUID.fromString(wk.manualFollowOwner)); }
                    catch (IllegalArgumentException ignored) { /* persisted follow target is invalid */ }
                }
                if (!(followTarget instanceof net.minecraft.world.entity.LivingEntity living)
                        || !living.isAlive() || followTarget.level() != w.level()) {
                    w.getNavigation().stop();
                    w.setTarget(null);
                    // A deleted/dead escort target ends the temporary order. Restore
                    // the worker's former workplace instead of leaving the profession suspended.
                    int returnBuilding = wk.manualReturnBuilding;
                    c.s.updateWorker(wk, current -> {
                        current.manualFollow = false;
                        current.manualFollowOwner = "";
                        current.status = "цель сопровождения недоступна; возвращается к профессии";
                    });
                    if (returnBuilding > 0 && c.s.building(returnBuilding) != null) {
                        try { c.s.assign(wk.id, returnBuilding); }
                        catch (RuntimeException ignored) { /* keep the worker idle if the workplace is no longer valid */ }
                    }
                    return;
                }
                target = followTarget.blockPosition();
            } else if (wk.manualOrder) {
                int tx = c.cx + (int) Math.floor(wk.orderX);
                int tz = c.cz + (int) Math.floor(wk.orderZ);
                BlockPos probe = new BlockPos(tx, w.getBlockY(), tz);
                int ty = isChunkLoaded(w.level(), probe)
                        ? w.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz)
                        : w.getBlockY();
                target = new BlockPos(tx, ty, tz);
            } else if ("travelling".equals(wk.lifeActionStage)) {
                int tx = c.cx + (int) Math.floor(wk.lifeTargetX);
                int tz = c.cz + (int) Math.floor(wk.lifeTargetZ);
                BlockPos probe = new BlockPos(tx, w.getBlockY(), tz);
                int ty = isChunkLoaded(w.level(), probe)
                        ? w.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, tx, tz)
                        : w.getBlockY();
                target = new BlockPos(tx, ty, tz);
                working = false;
            } else if ("performing".equals(wk.lifeActionStage)) {
                target = w.blockPosition();
            } else if (b != null) {
                target = b.state == Building.State.BUILDING || b.status.startsWith("строится: укладка")
                        ? BuildingSite.builderWorkPoint((net.minecraft.server.level.ServerLevel) w.level(), c, b, w)
                        : c.workPoint(w.level(), b);
                working = b.state == Building.State.BUILDING || b.status.startsWith("строится: укладка");
            } else {
                if (idle == null || --idleTimer <= 0) {
                    idleTimer = 100 + w.random.nextInt(100);
                    int x = c.cx + w.random.nextInt(13) - 6, z = c.cz + w.random.nextInt(13) - 6;
                    idle = new BlockPos(x, w.getBlockY(), z);
                }
                target = idle;
            }
            if (activeDetour != null) {
                if (detourFor == null || !detourFor.equals(target)) {
                    activeDetour = null;
                    detourFor = null;
                } else if (w.distanceToSqr(activeDetour.getX() + 0.5, activeDetour.getY(), activeDetour.getZ() + 0.5) < 6.25) {
                    // Reached the safe waypoint; now retry the actual order destination from here.
                    activeDetour = null;
                    detourFor = null;
                    repath = 0;
                } else {
                    target = activeDetour;
                }
            }
            double targetFeetY = target.getY();
            boolean arrived = w.distanceToSqr(target.getX() + 0.5, targetFeetY, target.getZ() + 0.5) < 6.25;
            if (!arrived) {
                BlockPos route = target;
                if (w.distanceToSqr(target.getX() + 0.5, target.getY(), target.getZ() + 0.5) > 400
                        && w.tickCount % 40 == 0) {
                    BlockPos road = roadWaypoint(w, target);
                    if (road != null) route = road;
                }
                boolean routeChanged = lastNavigationTarget == null || !lastNavigationTarget.equals(route);
                if (routeChanged || w.getNavigation().isDone() || --repath <= 0) {
                    repath = 40;
                    var path = w.getNavigation().createPath(route, 0);
                    if (path == null || !path.canReach()) {
                    BlockPos detour = reachableDetour(w, target);
                    path = detour == null ? null : w.getNavigation().createPath(detour, 0);
                    if (path != null && path.canReach()) {
                        activeDetour = detour.immutable();
                        detourFor = target.immutable();
                        route = detour;
                        c.s.updateWorker(wk, current -> current.status = "обходит препятствие по безопасному маршруту");
                    }
                }
                    if (path != null && path.canReach()) {
                        w.getNavigation().moveTo(path, 1.0);
                        lastNavigationTarget = route.immutable();
                    } else {
                        // Do not push the NPC into a wall, cliff or unloaded chunk. Retry after a short
                        // cooldown so a temporary obstruction can clear without pathfinding every tick.
                        w.getNavigation().stop();
                        lastNavigationTarget = route.immutable();
                        c.s.updateWorker(wk, current -> current.status = "нет безопасного пути: ждёт и повторно ищет обход");
                        repath = 40;
                    }
                }
            }
            if (arrived) {
                w.getNavigation().stop();
                lastNavigationTarget = null;
                if ("travelling".equals(wk.lifeActionStage)) {
                    c.s.updateWorker(wk, current -> {
                        current.lifeActionStage = "performing";
                        current.lifeActionUntil = c.s.worldMinute() + Math.max(1.0, current.lifeActionDuration);
                        current.status = switch (current.lifeAction) {
                        case "eating" -> "принимает пищу";
                        case "sleeping" -> "отдыхает";
                        case "socializing" -> "общается";
                            default -> "выполняет личное дело";
                        };
                    });
                }
                if (area != null && !area.complete && resourceTarget == null && workScan > 0) {
                    if ("trees".equals(area.shapeType)) {
                        // findWorkTarget advances only through the selected seed list.
                        // A missing target completes this order; never scan its AABB.
                        if (area.cursor >= area.points.size()) area.complete = true;
                        workScan = 0;
                    } else {
                        BlockPos waypoint = workWaypoint(w, area);
                        if (waypoint == null || w.distanceToSqr(waypoint.getX() + 0.5, w.getY(), waypoint.getZ() + 0.5) < 6.25) {
                            area.cursor++;
                            int halfX = Math.max(0, Math.min(64, area.halfX < 0 ? area.radius : area.halfX));
                            int halfZ = Math.max(0, Math.min(64, area.halfZ < 0 ? area.radius : area.halfZ));
                            int columns = halfX == 0 && halfZ == 0 ? 1 : Math.max(1, (halfX * 2 + 1 + 11) / 12);
                            int rows = halfX == 0 && halfZ == 0 ? 1 : Math.max(1, (halfZ * 2 + 1 + 11) / 12);
                            if (area.cursor >= columns * rows) {
                                if ("level".equals(area.mode) && area.soil > 0) area.cursor = 0;
                                else area.complete = true;
                            }
                            workScan = 0;
                        }
                    }
                }
                if (area != null && resourceTarget != null) {
                    if (performWork(w, c, area, resourceTarget)) {
                        cachedWorkTarget = null;
                        cachedApproachFor = null;
                        cachedApproachTarget = null;
                        workScan = 0;
                        c.s.updateWorker(wk, current -> current.status = switch (area.mode) {
                            case "wood" -> "вырубает целое дерево";
                            case "stone" -> "добывает камень";
                            case "ore" -> "добывает руду";
                            case "clear" -> "расчищает участок";
                            case "level" -> "выравнивает участок";
                            case "harvest" -> "собирает урожай";
                            case "honey" -> "собирает мёд";
                            case "herbs" -> "собирает лекарственные растения";
                            case "demolish" -> "сносит блоки в выделенной области";
                            default -> "работает на участке";
                        });
                        if (++swing >= 8) { swing = 0; w.swing(InteractionHand.MAIN_HAND); }
                    }
                } else if (area == null && wk.manualOrder && !wk.formationHold) c.s.advanceManualOrder(wk.id);
                if (b != null) w.getLookControl().setLookAt(c.worldX(b) + 0.5, w.getEyeY(), c.worldZ(b) + 0.5);
                if (working && ++swing >= 15) {
                    swing = 0;
                    w.swing(InteractionHand.MAIN_HAND);
                }
            }
        }

        /**
         * If the requested tile is unreachable, search a small ring of safe, standable alternatives.
         * The detour must remain close to the order destination and have a path the vanilla navigator
         * can actually follow; this is a fallback, not permission to tunnel or jump across gaps.
         */
        private static BlockPos reachableDetour(WFWorker worker, BlockPos goal) {
            BlockPos best = null;
            double bestScore = Double.MAX_VALUE;
            for (int radius = 1; radius <= 4; radius++) {
                for (int dx = -radius; dx <= radius; dx++) for (int dz = -radius; dz <= radius; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                    for (int dy = -1; dy <= 1; dy++) {
                        BlockPos candidate = goal.offset(dx, dy, dz);
                        if (!standable(worker, candidate)) continue;
                        var path = worker.getNavigation().createPath(candidate, 0);
                        if (path == null || !path.canReach()) continue;
                        double goalDistance = candidate.distSqr(goal);
                        double travelCost = path.getNodeCount();
                        double score = goalDistance * 4.0 + travelCost;
                        if (score < bestScore) { bestScore = score; best = candidate; }
                    }
                }
                if (best != null) break;
            }
            return best;
        }

        /** Prefer existing roads when a long route has a reachable road tile that advances toward the goal. */
        private static BlockPos roadWaypoint(WFWorker worker, BlockPos target) {
            double current = Math.hypot(target.getX() - worker.getX(), target.getZ() - worker.getZ());
            BlockPos best = null;
            double bestScore = Double.MAX_VALUE;
            for (int x = worker.getBlockX() - 6; x <= worker.getBlockX() + 6; x++)
                for (int z = worker.getBlockZ() - 6; z <= worker.getBlockZ() + 6; z++) {
                    BlockPos probe = new BlockPos(x, worker.getBlockY(), z);
                    if (!isChunkLoaded(worker.level(), probe)) continue;
                    int surface = worker.level().getHeight(
                            net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos feet = new BlockPos(x, surface, z);
                    BlockState road = worker.level().getBlockState(feet.below());
                    if (!(road.is(Blocks.DIRT_PATH) || road.is(Blocks.GRAVEL) || road.is(Blocks.COBBLESTONE)
                            || road.is(Blocks.STONE_BRICKS) || road.is(Blocks.BRICKS)
                            || road.is(Blocks.OAK_PLANKS) || road.is(Blocks.SPRUCE_PLANKS)
                            || road.is(Blocks.DARK_OAK_PLANKS))) continue;
                    if (!standable(worker, feet)) continue;
                    double remaining = Math.hypot(target.getX() - (x + 0.5), target.getZ() - (z + 0.5));
                    if (remaining > current - 2.0) continue;
                    var path = worker.getNavigation().createPath(feet, 0);
                    if (path == null || !path.canReach()) continue;
                    double score = path.getNodeCount() + remaining - 5.0;
                    if (score < bestScore) { bestScore = score; best = feet; }
                }
            return best;
        }

        /** Search only inside the assigned footprint; the worker never picks an unrelated distant resource node. */
        private static BlockPos workWaypoint(WFWorker worker, Colony.WorkOrder order) {
            if (order.complete || "trees".equals(order.shapeType)) return null;
            int halfX = Math.max(0, Math.min(64, order.halfX < 0 ? order.radius : order.halfX));
            int halfZ = Math.max(0, Math.min(64, order.halfZ < 0 ? order.radius : order.halfZ));
            if (halfX == 0 && halfZ == 0)
                return order.cursor > 0 ? null : new BlockPos(order.x, order.level, order.z);
            int columns = Math.max(1, (halfX * 2 + 1 + 11) / 12);
            int rows = Math.max(1, (halfZ * 2 + 1 + 11) / 12);
            int total = columns * rows;
            while (order.cursor < total) {
                int index = order.cursor;
                int x = order.x - halfX + Math.min(halfX * 2, (index % columns) * 12 + 6);
                int z = order.z - halfZ + Math.min(halfZ * 2, (index / columns) * 12 + 6);
                if (order.containsColumn(x, z)) return new BlockPos(x, worker.getBlockY(), z);
                order.cursor++;
            }
            return null;
        }

        /** Find a walkable adjacent cell; pathfinding must never be asked to walk into the solid resource block. */
        private static BlockPos workApproachTarget(WFWorker worker, BlockPos resource) {
            // The five immediate work positions cover normal terrain. Keep path checks bounded;
            // large candidate rings are handled by the higher-level detour planner, not per block.
            List<BlockPos> candidates = new ArrayList<>();
            BlockPos above = resource.above();
            if (standable(worker, above)) candidates.add(above);
            for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos side = resource.relative(direction);
                if (standable(worker, side)) candidates.add(side);
            }
            return candidates.stream().distinct()
                    .filter(pos -> {
                        var path = worker.getNavigation().createPath(pos, 0);
                        return path != null && path.canReach();
                    })
                    .min(java.util.Comparator.comparingDouble(pos ->
                            worker.distanceToSqr(pos.getX() + 0.5, pos.getY(), pos.getZ() + 0.5)))
                    .orElse(null);
        }

        /** Check whether one temporary, removable step can safely bridge a short vertical reach gap. */
        private static boolean canPlaceTemporaryStep(WFWorker worker, Colony colony, BlockPos resource) {
            int rise = resource.getY() - worker.getBlockY();
            if (colony == null || (colony.s.amount("wood") < 1 && colony.s.amount("stone") < 1)
                    || rise < 1 || rise > 4) return false;
            for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos step = worker.blockPosition().relative(direction);
                if (!isChunkLoaded(worker.level(), step) || !isChunkLoaded(worker.level(), step.below())) continue;
                BlockState at = worker.level().getBlockState(step);
                BlockState floor = worker.level().getBlockState(step.below());
                if ((at.isAir() || at.canBeReplaced()) && at.getFluidState().isEmpty()
                        && floor.isFaceSturdy(worker.level(), step.below(), net.minecraft.core.Direction.UP) && worker.level().getBlockState(step.above()).isAir()) return true;
            }
            return false;
        }

        private BlockPos placeTemporaryStep(WFWorker worker, Colony colony, BlockPos resource) {
            if (!canPlaceTemporaryStep(worker, colony, resource)
                    || !(worker.level() instanceof net.minecraft.server.level.ServerLevel level)) return null;
            String material = colony.s.amount("wood") >= 1 ? "wood" : "stone";
            BlockState scaffold = "wood".equals(material)
                    ? Blocks.OAK_PLANKS.defaultBlockState() : Blocks.COBBLESTONE.defaultBlockState();
            if (!colony.s.consumeResource(material, 1)) return null;
            boolean placed = false;
            for (net.minecraft.core.Direction direction : net.minecraft.core.Direction.Plane.HORIZONTAL) {
                BlockPos step = worker.blockPosition().relative(direction);
                if (!isChunkLoaded(level, step) || !isChunkLoaded(level, step.below())) continue;
                BlockState at = level.getBlockState(step);
                if (!(at.isAir() || at.canBeReplaced()) || !at.getFluidState().isEmpty()
                        || !level.getBlockState(step.below()).isFaceSturdy(level, step.below(), net.minecraft.core.Direction.UP) || !level.getBlockState(step.above()).isAir()) continue;
                if (!level.setBlock(step, scaffold, 3)) continue;
                colony.temporaryScaffolds.put(step.immutable(), material);
                placed = true;
                BlockPos feet = step.above();
                var path = worker.getNavigation().createPath(feet, 0);
                if (path != null && path.canReach()) return feet;
                break;
            }
            if (!placed) colony.s.receiveResource(material, 1);
            return null;
        }

        private static boolean standable(WFWorker worker, BlockPos feet) {
            if (!isChunkLoaded(worker.level(), feet) || !isChunkLoaded(worker.level(), feet.below())) return false;
            BlockState at = worker.level().getBlockState(feet);
            BlockState floor = worker.level().getBlockState(feet.below());
            return (at.isAir() || at.canBeReplaced()) && at.getFluidState().isEmpty()
                    && floor.isFaceSturdy(worker.level(), feet.below(), net.minecraft.core.Direction.UP);
        }

        /** Search a small local window, then sweep the larger selected area by persistent waypoints. */
        private BlockPos findWorkTarget(WFWorker worker, Colony colony, Colony.WorkOrder order) {
            if (order.complete) return null;
            int halfX = Math.max(0, Math.min(64, order.halfX < 0 ? order.radius : order.halfX));
            int halfZ = Math.max(0, Math.min(64, order.halfZ < 0 ? order.radius : order.halfZ));
            if ("trees".equals(order.shapeType)) {
                // Keep the ordered list authoritative. A tree can span multiple
                // storage-sized felling batches, so its original trunk seed may be
                // gone while logs from that same tree remain.
                while (order.cursor < order.points.size()) {
                    Colony.WorkPoint point = order.points.get(order.cursor);
                    List<Colony.WorkPoint> capturedLogs = order.cursor < order.treeLogs.size()
                            ? order.treeLogs.get(order.cursor) : List.of(point);
                    BlockPos remaining = remainingTreeLog(worker, capturedLogs);
                    if (remaining == null) {
                        order.cursor++;
                        continue;
                    }
                    BlockPos trunk = treeBaseTarget(worker, remaining);
                    if (!isWorkTarget(worker.level().getBlockState(trunk), "wood")) {
                        order.cursor++;
                        continue;
                    }
                    if (workApproachTarget(worker, trunk) == null
                            && !canPlaceTemporaryStep(worker, colony, trunk)) {
                        Worker resident=colony.s.worker(worker.workerId);
                        if(resident!=null)colony.s.updateWorker(resident,current ->
                                current.status="не может подойти к дереву: нужен свободный проход или безопасная ступень");
                        return null;
                    }
                    return trunk;
                }
                order.complete = true;
                return null;
            }
            int scan = halfX == 0 && halfZ == 0 ? 0 : 8;
            int minX = Math.max(order.x - halfX, worker.getBlockX() - scan);
            int maxX = Math.min(order.x + halfX, worker.getBlockX() + scan);
            int minZ = Math.max(order.z - halfZ, worker.getBlockZ() - scan);
            int maxZ = Math.min(order.z + halfZ, worker.getBlockZ() + scan);
            if (halfX == 0 && halfZ == 0) { minX = maxX = order.x; minZ = maxZ = order.z; }
            int yCenter = order.level >= worker.level().getMinBuildHeight() && order.level < worker.level().getMaxBuildHeight()
                    ? order.level : worker.getBlockY();
            boolean exactBlock = halfX == 0 && halfZ == 0;
            int polygonRelief = "polygon".equals(order.shapeType)
                    ? order.points.stream().mapToInt(point -> Math.abs(point.y() - order.level)).max().orElse(0) : 0;
            int boxRelief = "box".equals(order.shapeType)
                    ? Math.max(Math.abs(order.level - order.minY), Math.abs(order.maxY - order.level)) : 0;
            int yRange = exactBlock ? 0
                    : Math.max(boxRelief, Math.max(polygonRelief + 32,
                        ("ore".equals(order.mode) || "wood".equals(order.mode) || "demolish".equals(order.mode)) ? 32
                        : "stone".equals(order.mode) ? 20 : 10));
            int fromY = exactBlock ? yCenter : Math.max(worker.level().getMinBuildHeight(), yCenter - yRange);
            int toY = exactBlock ? yCenter : Math.min(worker.level().getMaxBuildHeight() - 1, yCenter + yRange);
            java.util.Arrays.fill(nearestWorkDistances, Double.POSITIVE_INFINITY);
            int candidateCount = 0;
            int workerY = worker.getBlockY();
            for (int x = minX; x <= maxX; x++) for (int z = minZ; z <= maxZ; z++) {
                if (!order.containsColumn(x, z)) continue;
                BlockPos probe = new BlockPos(x, workerY, z);
                if (!isChunkLoaded(worker.level(), probe)) continue;
                if ("level".equals(order.mode)) {
                    int desired = order.heightAt(x, z, order.level);
                    int surface = worker.level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) - 1;
                    int candidateY = surface > desired ? surface
                            : surface < desired && order.soil > 0 ? surface + 1 : Integer.MIN_VALUE;
                    if (candidateY != Integer.MIN_VALUE)
                        candidateCount = retainNearest(x, candidateY, z, worker, candidateCount);
                    continue;
                }
                for (int y = Math.max(fromY, order.minY); y <= Math.min(toY, order.maxY); y++) {
                    BlockPos pos = new BlockPos(x, y, z);
                    BlockState candidateState = worker.level().getBlockState(pos);
                    if (isWorkTarget(candidateState, order.mode)) {
                        // Do not route workers to protected inventories/machines or unbreakable blocks.
                        // Filtering here prevents a rejected target from being selected forever.
                        boolean safeDemolitionTarget = !"demolish".equals(order.mode)
                                || (worker.level().getBlockEntity(pos) == null
                                    && candidateState.getDestroySpeed(worker.level(), pos) >= 0.0F);
                        if (safeDemolitionTarget)
                            candidateCount = retainNearest(x, y, z, worker, candidateCount);
                    }
                }
            }
            if (candidateCount == 0) return null;
            // Keep a wider nearest window so several logs from one tree do not hide
            // the next distinct tree; preserve the old eight-unique-target reachability budget.
            Set<Long> evaluated = new HashSet<>(candidateCount * 2);
            int reachableCandidates = 0;
            for (int i = 0; i < candidateCount && reachableCandidates < 8; i++) {
                BlockPos candidate = BlockPos.of(nearestWorkPositions[i]);
                BlockPos selected = "wood".equals(order.mode) ? treeBaseTarget(worker, candidate) : candidate;
                if (!evaluated.add(selected.asLong())) continue;
                if (workApproachTarget(worker, selected) != null) return selected;
                if (canPlaceTemporaryStep(worker, colony, selected)) return selected;
                reachableCandidates++;
            }
            return null;
        }

        private int retainNearest(int x, int y, int z, WFWorker worker, int count) {
            double distance = worker.distanceToSqr(x + 0.5, y + 0.5, z + 0.5);
            int insert = count;
            for (int i = 0; i < count; i++) {
                if (distance < nearestWorkDistances[i]) { insert = i; break; }
            }
            if (insert >= nearestWorkPositions.length) return count;
            int nextCount = Math.min(count + 1, nearestWorkPositions.length);
            for (int i = nextCount - 1; i > insert; i--) {
                nearestWorkDistances[i] = nearestWorkDistances[i - 1];
                nearestWorkPositions[i] = nearestWorkPositions[i - 1];
            }
            nearestWorkDistances[insert] = distance;
            nearestWorkPositions[insert] = BlockPos.asLong(x, y, z);
            return nextCount;
        }

        /** Select only the still-present logs captured for this exact tree at assignment time. */
        private static BlockPos remainingTreeLog(WFWorker worker, List<Colony.WorkPoint> capturedLogs) {
            BlockPos best = null;
            for (Colony.WorkPoint point : capturedLogs) {
                BlockPos candidate = new BlockPos(point.x(), point.y(), point.z());
                if (!isChunkLoaded(worker.level(), candidate)
                        || !worker.level().getBlockState(candidate).is(BlockTags.LOGS)) continue;
                if (best == null || candidate.getY() < best.getY()
                        || candidate.getY() == best.getY()
                        && worker.distanceToSqr(candidate.getX()+0.5,candidate.getY()+0.5,candidate.getZ()+0.5)
                        < worker.distanceToSqr(best.getX()+0.5,best.getY()+0.5,best.getZ()+0.5))
                    best = candidate.immutable();
            }
            return best;
        }

        /** Resolve a clicked upper log to the lowest reachable trunk block so workers do not try to climb the canopy. */
        private static BlockPos treeBaseTarget(WFWorker worker, BlockPos selected) {
            Set<BlockPos> seen = new HashSet<>();
            ArrayDeque<BlockPos> queue = new ArrayDeque<>();
            queue.add(selected.immutable());
            BlockPos best = selected;
            while (!queue.isEmpty() && seen.size() < 256) {
                BlockPos current = queue.removeFirst();
                if (Math.abs(current.getX() - selected.getX()) > 8
                        || Math.abs(current.getZ() - selected.getZ()) > 8
                        || Math.abs(current.getY() - selected.getY()) > 24
                        || !seen.add(current) || !isChunkLoaded(worker.level(), current)
                        || !worker.level().getBlockState(current).is(BlockTags.LOGS)) continue;
                if (current.getY() < best.getY()
                        || (current.getY() == best.getY()
                        && worker.distanceToSqr(current.getX() + 0.5, current.getY() + 0.5, current.getZ() + 0.5)
                        < worker.distanceToSqr(best.getX() + 0.5, best.getY() + 0.5, best.getZ() + 0.5))) best = current;
                for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++)
                    for (int dz = -1; dz <= 1; dz++) {
                        if (dx == 0 && dy == 0 && dz == 0) continue;
                        BlockPos next = current.offset(dx, dy, dz);
                        if (!seen.contains(next) && isChunkLoaded(worker.level(), next)
                                && worker.level().getBlockState(next).is(BlockTags.LOGS)) queue.addLast(next);
                    }
            }
            return best;
        }

        private static boolean isWorkTarget(BlockState state, String mode) {
            return switch (mode) {
                case "wood" -> state.is(BlockTags.LOGS);
                case "stone" -> state.is(Blocks.STONE) || state.is(Blocks.DEEPSLATE) || state.is(Blocks.COBBLESTONE)
                        || state.is(Blocks.COBBLED_DEEPSLATE) || state.is(Blocks.ANDESITE) || state.is(Blocks.DIORITE)
                        || state.is(Blocks.GRANITE) || state.is(Blocks.TUFF);
                case "ore" -> state.is(BlockTags.COAL_ORES) || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.COPPER_ORES)
                        || state.is(BlockTags.GOLD_ORES) || state.is(BlockTags.REDSTONE_ORES) || state.is(BlockTags.LAPIS_ORES)
                        || state.is(BlockTags.DIAMOND_ORES) || state.is(BlockTags.EMERALD_ORES);
                case "clear" -> state.is(BlockTags.LEAVES) || state.is(BlockTags.FLOWERS) || state.is(BlockTags.SAPLINGS)
                        || state.is(BlockTags.CROPS) || state.is(Blocks.GRASS) || state.is(Blocks.TALL_GRASS)
                        || state.is(Blocks.FERN) || state.is(Blocks.LARGE_FERN) || state.is(Blocks.DEAD_BUSH)
                        || state.is(Blocks.VINE);
                case "level" -> true;
                case "harvest" -> isMatureHarvest(state);
                case "honey" -> state.getBlock() instanceof net.minecraft.world.level.block.BeehiveBlock
                        && state.getValue(net.minecraft.world.level.block.BeehiveBlock.HONEY_LEVEL) >= 5;
                case "herbs" -> state.is(BlockTags.FLOWERS) || state.is(Blocks.BROWN_MUSHROOM)
                        || state.is(Blocks.RED_MUSHROOM) || state.is(Blocks.CRIMSON_FUNGUS) || state.is(Blocks.WARPED_FUNGUS);
                // Demolition is an explicit player-assigned task. findWorkTarget additionally
                // excludes block entities and blocks with negative destroy speed.
                case "demolish" -> !state.isAir() && state.getFluidState().isEmpty();
                default -> false;
            };
        }

        private static boolean performWork(WFWorker worker, Colony colony, Colony.WorkOrder order, BlockPos pos) {
            boolean completed = performWorkInternal(worker, colony, order, pos);
            if (completed) {
                worker.recordProfessionWork(order.mode);
                worker.recordNearbyMentorship(order.mode);
                ResidentEquipment.onWork(worker, colony, order.mode);
            }
            return completed;
        }

        private static boolean performWorkInternal(WFWorker worker, Colony colony, Colony.WorkOrder order, BlockPos pos) {
            if (!(worker.level() instanceof net.minecraft.server.level.ServerLevel level) || !isChunkLoaded(level, pos)) return false;
            BlockState state = level.getBlockState(pos);
            if (!isWorkTarget(state, order.mode)) return false;
            if (!worker.canPerformCatalogAction(order.mode)) return false;
            if (!ResidentEquipment.readyForWork(worker, order.mode)) return false;
            if (worker.distanceToSqr(pos.getX() + 0.5, pos.getY() + 0.5, pos.getZ() + 0.5) > 9.0) return false;
            if ("clear".equals(order.mode) || "demolish".equals(order.mode)) {
                // Never dismantle inventories, machines or protected block entities.
                if (level.getBlockEntity(pos) != null || state.getDestroySpeed(level, pos) < 0.0F) {
                    worker.clearClearance();
                    return false;
                }
                return workClearanceBlock(worker, level, state, pos, colony, order);
            }
            if ("wood".equals(order.mode)) return fellWholeTree(worker, colony, level, pos);
            if ("honey".equals(order.mode)) {
                if (!(state.getBlock() instanceof net.minecraft.world.level.block.BeehiveBlock)
                        || state.getValue(net.minecraft.world.level.block.BeehiveBlock.HONEY_LEVEL) < 5) return false;
                if (colony.s.amount("honey") + 1 > colony.s.capacity("honey")) return false;
                if (!level.setBlock(pos, state.setValue(net.minecraft.world.level.block.BeehiveBlock.HONEY_LEVEL, 0), 3)) return false;
                colony.s.receiveResource("honey", 1);
                return true;
            }
            if ("herbs".equals(order.mode)) {
                if (!(state.is(BlockTags.FLOWERS) || state.is(Blocks.BROWN_MUSHROOM) || state.is(Blocks.RED_MUSHROOM)
                        || state.is(Blocks.CRIMSON_FUNGUS) || state.is(Blocks.WARPED_FUNGUS))) return false;
                if (colony.s.amount("medicine") + 1 > colony.s.capacity("medicine")) return false;
                if (!level.destroyBlock(pos, false, worker)) return false;
                colony.s.receiveResource("medicine", 1);
                return true;
            }
            if ("harvest".equals(order.mode)) {
                if (!isMatureHarvest(state)) return false;
                if (colony.s.amount("food") + 1 > colony.s.capacity("food")) {
                    Worker resident = colony.s.worker(worker.workerId);
                    if (resident != null) colony.s.updateWorker(resident, current -> current.status = "склад еды заполнен");
                    return false;
                }
                if (!level.setBlock(pos, resetHarvestBlock(state), 3)) return false;
                colony.s.receiveResource("food", 1);
                return true;
            }
            if ("level".equals(order.mode)) {
                int desired = order.heightAt(pos.getX(), pos.getZ(), order.level);
                if (desired <= level.getMinBuildHeight() || desired >= level.getMaxBuildHeight()) return false;
                if (state.isAir()) {
                    if (order.soil <= 0 || !level.getBlockState(pos.below()).isFaceSturdy(level, pos.below(), net.minecraft.core.Direction.UP)) return false;
                    if (!level.setBlock(pos, Blocks.DIRT.defaultBlockState(), 3)) return false;
                    order.soil--;
                    return true;
                }
                if (pos.getY() <= desired) return false;
                if (state.is(BlockTags.DIRT) || state.is(Blocks.GRASS_BLOCK)) order.soil++;
                return level.destroyBlock(pos, false, worker);
            }
            String resource = "wood".equals(order.mode) ? "wood" : "stone".equals(order.mode) ? "stone" : oreResource(state);
            if (resource == null || !colony.s.defs.resourceNames.containsKey(resource)) resource = "stone";
            if (colony.s.amount(resource) + 1 > colony.s.capacity(resource)) {
                Worker resident = colony.s.worker(worker.workerId);
                final String resourceName = resource;
                if (resident != null) {
                    colony.s.updateWorker(resident, current -> current.status = "склад заполнен: " + resourceName);
                }
                return false;
            }
            return workExtractionBlock(worker, level, state, pos, colony, order, resource);
        }

        /** Mine one resource block over time; progress is persisted on the existing WorkOrder. */
        private static boolean workExtractionBlock(WFWorker worker, net.minecraft.server.level.ServerLevel level,
                                                   BlockState state, BlockPos pos, Colony colony,
                                                   Colony.WorkOrder order, String resource) {
            if (!pos.equals(worker.clearanceTarget)) {
                worker.clearClearance();
                worker.clearanceTarget = pos.immutable();
                order.clearanceProgress = Math.max(0, order.clearanceProgress);
            }
            float hardness = state.getDestroySpeed(level, pos);
            if (hardness < 0.0F || level.getBlockEntity(pos) != null) {
                worker.clearClearance();
                return false;
            }
            net.minecraft.world.item.ItemStack tool = worker.getMainHandItem();
            double toolSpeed = Math.max(0.5D, tool.getDestroySpeed(state));
            if (!tool.isCorrectToolForDrops(state)) toolSpeed *= 0.35D;
            double skillRate = worker.extractionWorkRate(resource);
            double professionRate = colony.s.worker(worker.workerId) == null ? 1.0D
                    : Math.max(0.65D, colony.s.worker(worker.workerId).productivity(
                            "stone".equals(resource) ? "stonemason" : "miner"));
            int calculated = Math.max(8, Math.min(240,
                    (int) Math.ceil(Math.max(0.1F, hardness) * 30.0D / (toolSpeed * professionRate * skillRate))));
            if (order.clearanceRequiredTicks <= 0) order.clearanceRequiredTicks = calculated;
            int required = Math.max(8, Math.min(240, order.clearanceRequiredTicks));
            order.clearanceProgress = Math.min(required, order.clearanceProgress + 1);
            if (order.clearanceProgress % 8 == 1) worker.swing(InteractionHand.MAIN_HAND);
            level.destroyBlockProgress(worker.getId(), pos, Math.min(9, order.clearanceProgress * 10 / required));
            if (order.clearanceProgress < required) return false;
            level.destroyBlockProgress(worker.getId(), pos, -1);
            if (!level.destroyBlock(pos, false, worker)) {
                worker.clearClearance();
                order.clearanceProgress = 0;
                order.clearanceRequiredTicks = 0;
                return false;
            }
            colony.s.receiveResource(resource, 1);
            worker.recordExtractionWork(resource, state);
            worker.clearanceTarget = null;
            worker.clearanceProgress = 0;
            order.clearanceProgress = 0;
            order.clearanceRequiredTicks = 0;
            return true;
        }

        /** Mine one clearance block over time, showing vanilla crack stages and preserving drops. */
        private static boolean workClearanceBlock(WFWorker worker, net.minecraft.server.level.ServerLevel level,
                                                  BlockState state, BlockPos pos, Colony colony,
                                                  Colony.WorkOrder order) {
            if (!pos.equals(worker.clearanceTarget)) {
                worker.clearClearance();
                worker.clearanceTarget = pos.immutable();
                // The authoritative progress lives in the persisted WorkOrder, not the transient entity.
                order.clearanceProgress = Math.max(0, order.clearanceProgress);
            }
            float hardness = state.getDestroySpeed(level, pos);
            if (hardness < 0.0F || level.getBlockEntity(pos) != null) {
                worker.clearClearance();
                return false;
            }
            net.minecraft.world.item.ItemStack tool = worker.getMainHandItem();
            double toolSpeed = Math.max(0.5D, tool.getDestroySpeed(state));
            if (!tool.isCorrectToolForDrops(state)) toolSpeed *= 0.35D;
            Worker resident = colony.s.worker(worker.workerId);
            String profession = "demolish".equals(resident == null ? "" : resident.assignedProfession)
                    ? "stonemason" : (state.is(BlockTags.LOGS) || state.is(BlockTags.LEAVES)
                        ? "lumberjack" : "stonemason");
            double workRate = resident == null ? 1.0D : Math.max(0.65D, resident.productivity(profession));
            int calculatedRequiredTicks = Math.max(8, Math.min(240,
                    (int) Math.ceil(Math.max(0.1F, hardness) * 30.0D / (toolSpeed * workRate))));
            if (order.clearanceRequiredTicks <= 0) order.clearanceRequiredTicks = calculatedRequiredTicks;
            int requiredTicks = Math.max(8, Math.min(240, order.clearanceRequiredTicks));
            order.clearanceProgress = Math.min(requiredTicks, order.clearanceProgress + 1);
            if (order.clearanceProgress % 8 == 1) worker.swing(InteractionHand.MAIN_HAND);
            int crack = Math.min(9, order.clearanceProgress * 10 / requiredTicks);
            level.destroyBlockProgress(worker.getId(), pos, crack);
            if (order.clearanceProgress < requiredTicks) {
                if (resident != null && order.clearanceProgress % 10 == 0)
                    colony.s.updateWorker(resident, current -> current.status =
                            "расчищает блок " + pos.getX() + " " + pos.getY() + " " + pos.getZ()
                                    + " · " + Math.min(99, order.clearanceProgress * 100 / requiredTicks) + "%");
                return false;
            }
            level.destroyBlockProgress(worker.getId(), pos, -1);
            boolean broken = level.destroyBlock(pos, true, worker);
            worker.clearanceTarget = null;
            order.clearanceProgress = 0;
            order.clearanceRequiredTicks = 0;
            worker.clearanceProgress = 0;
            return broken;
        }

        /**
         * Fell the connected tree, not one log. Starting from any selected trunk block, walk the
         * connected log component, then remove leaves attached to that component. The area order
         * selects which tree to fell; once selected, the whole tree is completed even if its crown
         * extends beyond the rectangle.
         */
        /**
         * Stateful forestry: identify one connected tree once, then work one log at a time.
         * Leaves are left to Minecraft's normal decay logic; they are never bulk-deleted.
         */
        private static double characterForestryBonus(WFWorker worker) {
            String globalId = worker.characterId();
            if (globalId == null || globalId.isBlank()) return 1.0D;
            try {
                CharacterRegistry registry = PeopleMod.authority().registryForGlobal(globalId);
                if (registry == null) return 1.0D;
                try (CharacterAccessService.Lease lease = registry.access().acquirePresenceGlobal(globalId)) {
                    if (lease == null) return 1.0D;
                    Character character = lease.get();
                    double bonus = 1.0D + Math.min(0.5D,
                            Math.max(0, CharacterDevelopment.level(character) - 1) * 0.01D);
                    String characterClass = CharacterDevelopment.characterClass(character).toLowerCase(java.util.Locale.ROOT);
                    if (characterClass.contains("lumber") || characterClass.contains("woodcut")
                            || characterClass.contains("forester") || characterClass.contains("ranger")) bonus *= 1.15D;
                    bonus += Math.min(0.30D, Math.max(0, CharacterStats.skillRank(character, "survival")) * 0.02D);
                    var profession = PeopleMod.PROFESSIONS == null ? null : PeopleMod.PROFESSIONS.get(worker.professionId());
                    if (profession != null) bonus *= profession.masteryWorkRate(character);
                    for (Character.Post post : character.posts)
                        if ("lumberjack".equalsIgnoreCase(post.role) || "woodcutter".equalsIgnoreCase(post.role)
                                || "forester".equalsIgnoreCase(post.role)) bonus *= 1.10D;
                    if (character.traits.contains("diligent") || character.traits.contains("industrious")) bonus *= 1.05D;
                    if (character.traits.contains("lazy")) bonus *= 0.85D;
                    return Math.max(0.65D, Math.min(2.0D, bonus));
                }
            } catch (RuntimeException ignored) {
                return 1.0D;
            }
        }

        private static boolean fellWholeTree(WFWorker worker, Colony colony,
                                             net.minecraft.server.level.ServerLevel level, BlockPos selected) {
            if (worker.fellingLogs.isEmpty()) {
                if (worker.fellingSeed != null) {
                    worker.clearFelling();
                    return true;
                }
                if (!level.getBlockState(selected).is(BlockTags.LOGS)) return false;
                Set<BlockPos> logs = new HashSet<>();
                ArrayDeque<BlockPos> queue = new ArrayDeque<>();
                queue.add(selected.immutable());
                while (!queue.isEmpty() && logs.size() < 256) {
                    BlockPos current = queue.removeFirst();
                    if (!logs.add(current) || !isChunkLoaded(level, current)
                            || !level.getBlockState(current).is(BlockTags.LOGS)) continue;
                    for (int dx = -1; dx <= 1; dx++) for (int dy = -1; dy <= 1; dy++)
                        for (int dz = -1; dz <= 1; dz++) {
                            if (dx == 0 && dy == 0 && dz == 0) continue;
                            BlockPos next = current.offset(dx, dy, dz);
                            if (!logs.contains(next) && isChunkLoaded(level, next)
                                    && level.getBlockState(next).is(BlockTags.LOGS)) queue.addLast(next);
                        }
                }
                if (logs.isEmpty()) return false;
                int freeCapacity = (int) Math.max(0, Math.floor(
                        colony.s.capacity("wood") - colony.s.amount("wood")));
                if (freeCapacity <= 0) {
                    Worker resident = colony.s.worker(worker.workerId);
                    if (resident != null) colony.s.updateWorker(resident, current ->
                            current.status = "склад древесины заполнен");
                    return false;
                }
                // Work from the trunk base upward. If storage is nearly full, fell only
                // the amount that fits; the remaining logs stay valid targets for the next pass.
                List<BlockPos> ordered = new ArrayList<>(logs);
                ordered.sort(java.util.Comparator.comparingInt((BlockPos pos) -> pos.getY())
                        .thenComparingInt(pos -> pos.distManhattan(selected)));
                int batchSize = Math.min(freeCapacity, ordered.size());
                if (batchSize < ordered.size()) {
                    Worker resident = colony.s.worker(worker.workerId);
                    if (resident != null) colony.s.updateWorker(resident, current ->
                            current.status = "вырубает дерево частями: место на складе ограничено");
                }
                worker.fellingSeed = selected.immutable();
                worker.fellingLogs.addAll(ordered.subList(0, batchSize));
                worker.fellingProgress = 0;
                worker.fellingSkillMultiplier = characterForestryBonus(worker);
            }

            BlockPos log = worker.fellingLogs.peekFirst();
            if (log == null) {
                worker.clearFelling();
                return true;
            }
            if (!isChunkLoaded(level, log) || !level.getBlockState(log).is(BlockTags.LOGS)) {
                level.destroyBlockProgress(worker.getId(), log, -1);
                worker.fellingLogs.removeFirst();
                worker.fellingProgress = 0;
                return worker.fellingLogs.isEmpty();
            }
            if (worker.distanceToSqr(log.getX() + 0.5D, log.getY() + 0.5D, log.getZ() + 0.5D) > 9.0D)
                return false;

            BlockState state = level.getBlockState(log);
            float hardness = state.getDestroySpeed(level, log);
            if (hardness < 0.0F || level.getBlockEntity(log) != null) {
                worker.clearFelling();
                return false;
            }
            net.minecraft.world.item.ItemStack tool = worker.getMainHandItem();
            double toolSpeed = Math.max(0.5D, tool.getDestroySpeed(state));
            if (!tool.isCorrectToolForDrops(state)) toolSpeed *= 0.35D;
            Worker resident = colony.s.worker(worker.workerId);
            double professionSpeed = (resident == null ? 1.0D
                    : Math.max(0.65D, resident.productivity("lumberjack"))) * worker.fellingSkillMultiplier;
            int requiredTicks = Math.max(18, Math.min(240,
                    (int) Math.ceil(Math.max(0.1F, hardness) * 45.0D / (toolSpeed * professionSpeed))));
            worker.fellingProgress++;
            if (worker.fellingProgress % 8 == 1) worker.swing(InteractionHand.MAIN_HAND);
            int crack = Math.min(9, worker.fellingProgress * 10 / requiredTicks);
            level.destroyBlockProgress(worker.getId(), log, crack);
            if (worker.fellingProgress < requiredTicks) return false;

            level.destroyBlockProgress(worker.getId(), log, -1);
            if (!level.destroyBlock(log, false, worker)) {
                worker.clearFelling();
                return false;
            }
            colony.s.receiveResource("wood", 1);
            worker.recordForestryWork(1);
            worker.fellingLogs.removeFirst();
            worker.fellingProgress = 0;
            if (worker.fellingLogs.isEmpty()) {
                worker.clearFelling();
                return true;
            }
            return true;
        }

        private static boolean isMatureHarvest(BlockState state) {
            if (state.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop)
                return state.getValue(net.minecraft.world.level.block.CropBlock.AGE) >= crop.getMaxAge();
            if (state.getBlock() instanceof net.minecraft.world.level.block.SweetBerryBushBlock)
                return state.getValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE) >= 3;
            if (state.getBlock() instanceof net.minecraft.world.level.block.CocoaBlock)
                return state.getValue(net.minecraft.world.level.block.CocoaBlock.AGE) >= 2;
            return false;
        }

        private static BlockState resetHarvestBlock(BlockState state) {
            if (state.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop)
                return state.setValue(net.minecraft.world.level.block.CropBlock.AGE, 0);
            if (state.getBlock() instanceof net.minecraft.world.level.block.SweetBerryBushBlock)
                return state.setValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE, 1);
            if (state.getBlock() instanceof net.minecraft.world.level.block.CocoaBlock)
                return state.setValue(net.minecraft.world.level.block.CocoaBlock.AGE, 0);
            return state;
        }

        private static String oreResource(BlockState state) {
            if (state.is(BlockTags.COAL_ORES)) return "coal";
            if (state.is(BlockTags.IRON_ORES)) return "iron";
            if (state.is(BlockTags.COPPER_ORES)) return "copper";
            if (state.is(BlockTags.GOLD_ORES)) return "gold";
            if (state.is(BlockTags.REDSTONE_ORES)) return "redstone";
            if (state.is(BlockTags.LAPIS_ORES)) return "lapis";
            if (state.is(BlockTags.DIAMOND_ORES)) return "diamond";
            if (state.is(BlockTags.EMERALD_ORES)) return "emerald";
            return "stone";
        }
    }
}
