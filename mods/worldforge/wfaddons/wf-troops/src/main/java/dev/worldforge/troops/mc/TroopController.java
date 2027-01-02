package dev.worldforge.troops.mc;

import dev.worldforge.troops.ArmyHierarchy;
import dev.worldforge.troops.Formations;
import dev.worldforge.troops.CommandDelegation;
import dev.worldforge.troops.CommanderTactics;
import dev.worldforge.troops.Morale;
import dev.worldforge.troops.Leadership;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.FormationSlotAvailability;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterStats;
import dev.worldforge.people.PopulationSimulation;
import dev.worldforge.people.mc.PeopleMod;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.fml.ModList;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Исполняет приказы отрядов: раз в полсекунды раздаёт каждому солдату точку в строю и режим боя. */
final class TroopController {
    private TroopController() {}

    static final double SPACING = 1.7D;
    private static double spacing(Squads.Squad squad) {
        double value = squad == null ? SPACING : squad.formationSpacing;
        return Double.isFinite(value) ? Math.max(1.35D, Math.min(2.15D, value)) : SPACING;
    }
    /** Reused server-thread spatial hash for commander auras and field-medics. */
    private static final TroopSpatialIndex SPATIAL = new TroopSpatialIndex();
    /** Prevents delegated commanders from re-issuing the same tactical order every half-second. */
    /** Absolute controller-step deadline; retreat decisions receive a longer recovery window. */
    private static final java.util.Map<String, Long> COMMANDER_COOLDOWN = new java.util.HashMap<>();
    private static long controllerStep;
    /** Server-thread urgent lane: only squads touched by a player order are advanced next tick. */
    private static final java.util.LinkedHashSet<String> URGENT_SQUADS = new java.util.LinkedHashSet<>();

    /**
     * FOLLOW/GUARD keeps a stable anchor while the commander makes small movements.
     * Re-anchor only after meaningful translation, rotation, target change or roster edit.
     * This avoids geometry churn without delaying the first response to a new order.
     */
    private record FollowAnchor(String targetId, Squads.Kind kind, Squads.Order order,
                                long rosterRevision, double x, double z, double yaw) {}
    private static final java.util.Map<String, FollowAnchor> FOLLOW_ANCHORS = new java.util.HashMap<>();
    private static final double FOLLOW_REANCHOR_DISTANCE_SQR = 1.25D * 1.25D;
    private static final double FOLLOW_REANCHOR_YAW_DEGREES = 8.0D;

    private static FollowAnchor followAnchor(Squads.Squad squad, Entity target, Squads.Kind kind) {
        String targetId = target.getUUID().toString();
        double x = target.getX(), z = target.getZ();
        double yaw = target.getYRot() + 180.0D;
        long revision = squad.formationRevision();
        FollowAnchor previous = FOLLOW_ANCHORS.get(squad.id);
        boolean changed = previous == null
                || !previous.targetId().equals(targetId)
                || previous.kind() != kind
                || !java.util.Objects.equals(previous.order(), squad.current())
                || previous.rosterRevision() != revision;
        if (!changed) {
            double dx = x - previous.x(), dz = z - previous.z();
            double yawDelta = Math.abs(((yaw - previous.yaw() + 540.0D) % 360.0D) - 180.0D);
            changed = dx * dx + dz * dz >= FOLLOW_REANCHOR_DISTANCE_SQR
                    || yawDelta >= FOLLOW_REANCHOR_YAW_DEGREES;
        }
        if (changed) {
            FollowAnchor next = new FollowAnchor(targetId, kind, squad.current(), revision, x, z, yaw);
            FOLLOW_ANCHORS.put(squad.id, next);
            return next;
        }
        return previous;
    }

    static void requestImmediate(String squadId) {
        if (squadId != null && !squadId.isBlank()) URGENT_SQUADS.add(squadId);
    }

    static boolean hasImmediateWork() { return !URGENT_SQUADS.isEmpty(); }

    static void stepImmediate(MinecraftServer server) {
        if (URGENT_SQUADS.isEmpty()) return;
        Set<String> requested = Set.copyOf(URGENT_SQUADS);
        URGENT_SQUADS.clear();
        step(server, requested);
    }

    private static UUID safeUuid(String value) {
        if (value == null || value.isBlank()) return null;
        try { return UUID.fromString(value); }
        catch (IllegalArgumentException ignored) { return null; }
    }

    private static long lastRosterStepNanos;
    private static long maxRosterStepNanos;
    private static long totalRosterStepNanos;
    private static long rosterSamples;
    private static int lastRosterParticipants;
    private static int lastRosterSquads;

    static RosterMetrics rosterMetrics() {
        return new RosterMetrics(lastRosterStepNanos, maxRosterStepNanos,
                rosterSamples == 0 ? 0 : totalRosterStepNanos / rosterSamples,
                lastRosterParticipants, lastRosterSquads, rosterSamples);
    }

    record RosterMetrics(long lastStepNanos, long maxStepNanos, long averageStepNanos,
                         int participants, int squads, long samples) {}

    static void step(MinecraftServer server) {
        step(server, null);
    }

    private static void step(MinecraftServer server, Set<String> onlySquads) {
        long rosterStartedAt = System.nanoTime();
        int rosterParticipantCount = 0;
        int rosterSquadCount = 0;
        controllerStep++;
        if (controllerStep % 100 == 0) {
            COMMANDER_COOLDOWN.keySet().removeIf(id -> TroopsMod.SQUADS.get(id) == null);
            FOLLOW_ANCHORS.keySet().removeIf(id -> TroopsMod.SQUADS.get(id) == null);
        }
        List<SquadFrame> frames = new ArrayList<>();
        List<Morale.Input> moraleInputs = new ArrayList<>();
        for (Squads.Squad s : TroopsMod.SQUADS.executionSquads()) {
            if (onlySquads != null && !onlySquads.contains(s.id)) continue;
            rosterSquadCount++;
            long generation = s.orderGeneration();
            // Assign slots from the complete canonical roster, not from whichever
            // entity types happen to be loaded this tick.
            TroopsMod.SQUADS.normalizeFormationSlots(s.id);
            List<Squads.MemberRef> canonicalRoster = TroopsMod.SQUADS.rosterOf(s.id);
            // A temporary overlay owns selected members exclusively. The canonical
            // controller must not issue a competing destination to the same entity.
            Set<String> controlled = new HashSet<>(TroopsMod.SQUADS.controlledMembers(s));
            List<TroopEntity> alive = new ArrayList<>();
            for (Squads.MemberRef member : canonicalRoster) {
                if (member.kind() != Squads.MemberKind.TROOP || !controlled.contains(member.id())) continue;
                TroopEntity troop = TroopsMod.LIVE.get(member.id());
                if (troop != null && troop.isAlive()) alive.add(troop);
            }
            ExternalMobController.step(server, s);
            NpcBodyOrders.step(server, s);
            PlayerBodyOrders.step(server, s);
            // wf_settle is an optional addon. Do not resolve its entity classes when absent.
            if (ModList.get().isLoaded("wf_settle")) WorkerControl.step(server, s);
            // Include every canonical participant kind (troop, character, worker,
            // external mob), not only loaded physical troop entities.
            rosterParticipantCount += canonicalRoster.size();
            s.executionTotal = 0;
            s.executionLoaded = 0;
            s.executionMoving = 0;
            s.executionBlocked = 0;
            s.executionWaiting = 0;
            for (Squads.MemberRef member : canonicalRoster) {
                // Count the complete typed roster. CHARACTER and WORKER IDs are
                // canonical domain identities, so resolve their physical UUID through
                // the transient recipient map instead of parsing the domain ID.
                s.executionTotal++;
                String physicalId = TroopsMod.SQUADS.recipientEntityId(s, member);
                UUID entityId = safeUuid(physicalId);
                Entity entity = null;
                if (member.kind() == Squads.MemberKind.TROOP) {
                    TroopEntity troop = TroopsMod.LIVE.get(member.id());
                    entity = troop != null && troop.isAlive() ? troop : null;
                } else if (member.kind() == Squads.MemberKind.PLAYER_BODY) {
                    UUID playerId = safeUuid(member.id());
                    entity = playerId == null ? null : server.getPlayerList().getPlayer(playerId);
                    if (entity != null && !entity.isAlive()) entity = null;
                } else if (entityId != null) {
                    Entity resolved = TroopsMod.find(entityId);
                    if (resolved instanceof net.minecraft.world.entity.LivingEntity living
                            && living.isAlive()) entity = resolved;
                }
                boolean loaded = entity != null;
                Squads.ParticipantFeedback previous = s.participantFeedback.get(member);
                if (s.orderGeneration() != generation
                        || previous != null && previous.generation() != generation) previous = null;
                boolean blocked = previous != null && previous.blocked();
                // Movement/completion must come from the participant adapter, never
                // from velocity: knockback, falling or combat animation are not proof
                // that the issued order is being executed.
                boolean moving = previous != null && previous.moving();
                double distance = previous == null ? -1.0D : previous.distance();
                String state = previous == null ? "WAITING" : previous.state();
                String reason = previous == null
                        ? (loaded ? "Сущность загружена; ожидается подтверждение исполнительного адаптера"
                                  : "Сущность участника не загружена в текущем измерении")
                        : previous.reason();
                if (loaded) {
                    s.executionLoaded++;
                    if (moving) s.executionMoving++;
                } else {
                    s.executionWaiting++;
                    // Chunk unload is not a participant failure and must not erase
                    // a durable terminal receipt from the same order generation.
                    boolean terminalReceipt = previous != null
                            && ("COMPLETED".equals(previous.state()) || "REJECTED".equals(previous.state()));
                    if (!terminalReceipt) {
                        state = "WAITING";
                        reason = "Физическая сущность участника сейчас не загружена";
                        blocked = false;
                        moving = false;
                    } else {
                        state = previous.state();
                        reason = previous.reason();
                        blocked = previous.blocked();
                        moving = false;
                        distance = previous.distance();
                    }
                }
                if (blocked) s.executionBlocked++;
                TroopsMod.SQUADS.setParticipantFeedback(s.id, member, generation,
                        new Squads.ParticipantFeedback(state, reason, loaded, moving, blocked, distance));
            }
            if (alive.isEmpty()) {
                Squads.Order nonTroopOrder = s.current();
                boolean hasControlledTroops = canonicalRoster.stream()
                        .anyMatch(member -> member.kind() == Squads.MemberKind.TROOP
                                && controlled.contains(member.id()));
                if (!hasControlledTroops && nonTroopOrder != null
                        && TroopsMod.SQUADS.nonTroopParticipantsComplete(s, nonTroopOrder.kind())) {
                    ArmyHierarchy.CoordinationTask task = TroopsMod.HIERARCHY.coordinationTask(s.id);
                    long completedOrderGeneration = s.orderGeneration();
                    boolean tracked = task != null && task.orderGeneration() == completedOrderGeneration;
                    boolean succeeded = TroopsMod.SQUADS.nonTroopParticipantsSucceeded(s, nonTroopOrder.kind());
                    TroopsMod.SQUADS.completeCurrent(s.id);
                    if (tracked) TroopsMod.HIERARCHY.updateCoordinationFeedback(s.id, task.generation(),
                            completedOrderGeneration, succeeded ? ArmyHierarchy.CoordinationStatus.COMPLETED
                                    : ArmyHierarchy.CoordinationStatus.FAILED,
                            succeeded ? "Все участники подтвердили выполнение приказа"
                                    : "Приказ завершён с отказом одного или нескольких участников");
                }
                if (s.current() != null) {
                    if (s.executionLoaded > 0) {
                        s.executionState = "EXECUTING";
                        s.executionReason = "Приказ обрабатывают внешние адаптеры";
                    } else if (s.executionTotal > 0) {
                        s.executionState = "WAITING";
                        s.executionReason = "Участники отряда не загружены в активных чанках";
                    } else {
                        s.executionState = "WAITING";
                        s.executionReason = "Ожидается исполнитель NPC или рабочего адаптера";
                    }
                }
                continue;
            }
            double liveX = 0, liveZ = 0;
            for (TroopEntity t : alive) { liveX += t.getX(); liveZ += t.getZ(); }
            liveX /= alive.size(); liveZ /= alive.size();
            Squads.Order activeOrder = s.current();
            // Run the tactical monitor while an order is active as well: this is
            // how a blocked/routed front line can request its reserve without
            // waiting for the old movement order to disappear.
            runCommanderTactics(s, alive, liveX, liveZ);
            boolean anchoredIdle = s.formationLocked
                    && (activeOrder == null || activeOrder.kind() == Squads.Kind.HOLD
                    || activeOrder.kind() == Squads.Kind.STOP);
            boolean fixedDestination = activeOrder != null && activeOrder.kind() == Squads.Kind.REFORM;
            // Do not let stragglers or combat shuffling drag the formation anchor.
            // It is refreshed while travelling/reforming, then remains fixed at rest.
            double cx = anchoredIdle ? s.cx : fixedDestination ? activeOrder.x() : liveX;
            double cz = anchoredIdle ? s.cz : fixedDestination ? activeOrder.z() : liveZ;
            if (!anchoredIdle) { s.cx = cx; s.cz = cz; }
            SquadFrame frame = prepareMorale(s, alive, cx, cz);
            frames.add(frame);
            moraleInputs.add(frame.input());
        }
        double[] moraleValues = Morale.stepBatch(moraleInputs);
        for (int frameIndex = 0; frameIndex < frames.size(); frameIndex++) {
            SquadFrame frame = frames.get(frameIndex);
            Squads.Squad s = frame.squad();
            List<TroopEntity> alive = frame.alive();
            double cx = frame.cx(), cz = frame.cz();
            Squads.Order o = s.current();
            if (o != null && o.kind() == Squads.Kind.STOP) {
                s.executionState = "COMPLETED";
                s.executionReason = "";
                if (s.formationLocked) holdFormation(s, alive, cx, cz);
                else for (TroopEntity troop : alive) {
                    if (troop.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
                    troop.hasDest = false;
                    troop.forced = null;
                    troop.engage = TroopEntity.Engage.NONE;
                    troop.getNavigation().stop();
                }
                if (TroopsMod.SQUADS.nonTroopParticipantsComplete(s, o.kind()))
                    TroopsMod.SQUADS.completeCurrent(s.id);
                continue;
            }
            if (morale(server, frame, moraleValues[frameIndex])) {
                s.executionState = "BLOCKED";
                s.executionReason = "Отряд отступает из-за низкого боевого духа";
                s.executionBlocked = alive.size();
                ArmyHierarchy.CoordinationTask task = TroopsMod.HIERARCHY.coordinationTask(s.id);
                if (task != null && task.orderGeneration() == s.orderGeneration())
                    TroopsMod.HIERARCHY.updateCoordinationFeedback(s.id, task.generation(),
                            s.orderGeneration(), ArmyHierarchy.CoordinationStatus.BLOCKED, s.executionReason);
                continue;
            }
            TroopEntity.Engage defaultEngage = switch (s.stance) {
                case AGGRESSIVE -> TroopEntity.Engage.FULL;
                case DEFENSIVE -> TroopEntity.Engage.LINE;
                case HOLD -> TroopEntity.Engage.LINE;
                case PASSIVE -> TroopEntity.Engage.NONE;
            };
            if (o == null || o.kind() == Squads.Kind.HOLD) {
                if (o != null) {
                    s.executionState = "EXECUTING";
                    s.executionReason = "";
                } else if (!"COMPLETED".equals(s.executionState)
                        && !"BLOCKED".equals(s.executionState)) {
                    s.executionState = "IDLE";
                    s.executionReason = "";
                }
                if (o != null) s.formationLocked = true;
                if (s.formationLocked) holdFormation(s, alive, cx, cz);
                else for (TroopEntity t : alive) {
                    if (t.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
                    t.hasDest = false; t.forced = null;
                    t.engage = o == null ? defaultEngage : TroopEntity.Engage.RANGE;
                }
                continue;
            }
            s.executionState = "EXECUTING";
            s.executionReason = "";
            switch (o.kind()) {
                case MOVE, ATTACK_MOVE, PATROL, REFORM -> {
                    boolean reform = o.kind() == Squads.Kind.REFORM;
                    double yaw = reform ? s.yaw : Formations.yawTo(cx, cz, o.x(), o.z());
                    boolean far = Math.hypot(o.x() - cx, o.z() - cz) > 2;
                    if (!reform) {
                        if (!far) yaw = s.yaw; else s.yaw = yaw;
                    }
                    List<double[]> world = stableWorldSlots(s, Math.max(1, s.formationSlots.size()),
                            o.x(), o.z(), yaw, alive.get(0).level());
                    List<double[]> arrivalTargets = new ArrayList<>(alive.size());
                    List<double[]> arrivalPositions = new ArrayList<>(alive.size());
                    boolean allSlotsAvailable = true;
                    int unavailableSlots = 0;
                    int arrivedSlots = 0;
                    // Advance in assigned ranks; engage threats that reach the line without
                    // making every soldier abandon its slot to chase the same target.
                    TroopEntity.Engage eng = o.kind() == Squads.Kind.ATTACK_MOVE
                            ? (s.stance == Squads.Stance.PASSIVE ? TroopEntity.Engage.NONE : TroopEntity.Engage.LINE)
                            : TroopEntity.Engage.NONE;
                    // Each fighter defends and locally engages around its own persistent
                    // formation slot. A shared moving centroid lets the whole line drift
                    // toward a threat and gradually destroys the assigned frontage.
                    for (int i = 0; i < alive.size(); i++) {
                        TroopEntity t = alive.get(i);
                        if (t.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
                        int slot = TroopsMod.SQUADS.formationSlot(s.id, new Squads.MemberRef(Squads.MemberKind.TROOP, t.getUUID().toString()));
                        double[] w = s.transientSelection
                                ? s.deploymentSlots.getOrDefault(t.getUUID().toString(),
                                        FormationSlotAvailability.assignedSlot(slot, world))
                                : FormationSlotAvailability.assignedSlot(slot, world);
                        Squads.MemberRef memberRef = new Squads.MemberRef(Squads.MemberKind.TROOP, t.getUUID().toString());
                        Squads.ParticipantFeedback feedback = s.participantFeedback.get(memberRef);
                        boolean confirmedStuck = feedback != null && feedback.generation() == s.orderGeneration()
                                && "STUCK".equals(feedback.state());
                        if (!s.transientSelection && slot >= 0) {
                            double[] canonical = w;
                            if (canonical == null && confirmedStuck) {
                                List<double[]> desiredSlots = Formations.place(
                                        Formations.slotsWithSpacing(s.formation, Math.max(1, s.formationSlots.size()),
                                                spacing(s), s.formationRankSpacing, s.formationColumns, s.formationDepthScale), o.x(), o.z(), yaw);
                                if (slot < desiredSlots.size()) canonical = desiredSlots.get(slot);
                            }
                            if (canonical != null && (w != null || confirmedStuck
                                    || t.getPersistentData().contains("wf_troops_formation_recovery"))) {
                                w = FormationRecovery.destination(t, s, memberRef,
                                        canonical[0], canonical[1], yaw,
                                        FormationRecovery.occupiedSlots(t, s));
                            }
                        }
                        if (w == null) {
                            allSlotsAvailable = false;
                            unavailableSlots++;
                            t.hasDest = false;
                            t.getNavigation().stop();
                            continue;
                        }
                        t.hasDest = true; t.destX = w[0]; t.destZ = w[1]; t.destYaw = yaw;
                        t.forced = null;
                        t.engage = eng;
                        t.hasEngageAnchor = eng == TroopEntity.Engage.LINE;
                        if (t.hasEngageAnchor) {
                            t.engageAnchorX = w[0];
                            t.engageAnchorZ = w[1];
                        }
                        arrivalTargets.add(w);
                        arrivalPositions.add(new double[]{t.getX(), t.getZ()});
                        if (t.distanceToSqr(w[0], t.getY(), w[1]) <= (reform ? 1.25D : 1.5D) * (reform ? 1.25D : 1.5D))
                            arrivedSlots++;
                    }
                    s.executionMoving = Math.max(0, alive.size() - arrivedSlots - unavailableSlots);
                    s.executionBlocked = unavailableSlots;
                    s.executionWaiting = Math.max(0, s.executionTotal - s.executionLoaded);
                    if (unavailableSlots > 0) {
                        s.executionState = "BLOCKED";
                        s.executionReason = "Часть назначенных слотов занята, недоступна или находится в незагруженном чанке";
                        ArmyHierarchy.CoordinationTask task = TroopsMod.HIERARCHY.coordinationTask(s.id);
                        if (task != null && task.orderGeneration() == s.orderGeneration())
                            TroopsMod.HIERARCHY.updateCoordinationFeedback(s.id, task.generation(),
                                    s.orderGeneration(), ArmyHierarchy.CoordinationStatus.BLOCKED, s.executionReason);
                    }
                    // Each member must reach its own assigned slot. Averages can hide
                    // blocked stragglers and let the formation unlock prematurely.
                    if (allSlotsAvailable && Formations.allArrived(arrivalTargets, arrivalPositions, reform ? 1.25 : 1.5)) {
                        if (reform || o.kind() == Squads.Kind.ATTACK_MOVE) {
                            // Keep the battle-line anchor after reaching the destination.
                            // Attack-move transitions into a held formation, never a chase.
                            s.cx = o.x();
                            s.cz = o.z();
                            s.yaw = yaw;
                            s.formationLocked = true;
                        }
                        if (s.executionLoaded == s.executionTotal
                                && TroopsMod.SQUADS.nonTroopParticipantsComplete(s, o.kind())) {
                            long taskGeneration = TroopsMod.HIERARCHY.coordinationTask(s.id) == null
                                    ? 0L : TroopsMod.HIERARCHY.coordinationTask(s.id).generation();
                            long completedOrderGeneration = s.orderGeneration();
                            ArmyHierarchy.CoordinationTask task = TroopsMod.HIERARCHY.coordinationTask(s.id);
                            boolean wasCoordinationOrder = task != null
                                    && task.orderGeneration() == completedOrderGeneration;
                            boolean succeeded = TroopsMod.SQUADS.nonTroopParticipantsSucceeded(s, o.kind());
                            TroopsMod.SQUADS.completeCurrent(s.id);
                            if (wasCoordinationOrder) TroopsMod.HIERARCHY.updateCoordinationFeedback(s.id,
                                    taskGeneration, completedOrderGeneration,
                                    succeeded ? ArmyHierarchy.CoordinationStatus.HOLDING
                                            : ArmyHierarchy.CoordinationStatus.FAILED,
                                    succeeded ? "Все участники подтвердили занятие назначенных позиций"
                                            : "Формация достигла точки, но часть участников отказала в выполнении");
                        }
                    }
                }
                case RETREAT -> {
                    // Retreat is a bounded manoeuvre. Recomputing a point 36 blocks
                    // ahead on every controller step makes the destination recede forever.
                    // The order owns one fixed rally point until the squad reaches it.
                    double[] destination = new double[]{o.x(), o.z()};
                    double yaw = Formations.yawTo(cx, cz, destination[0], destination[1]);
                    List<double[]> world = stableWorldSlots(s, Math.max(1, s.formationSlots.size()),
                            destination[0], destination[1], yaw, alive.get(0).level());
                    for (int i = 0; i < alive.size(); i++) {
                        TroopEntity t = alive.get(i);
                        if (t.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
                        int slot = TroopsMod.SQUADS.ensureFormationSlot(s.id, t.getUUID().toString());
                        double[] point = s.transientSelection
                                ? s.deploymentSlots.getOrDefault(t.getUUID().toString(),
                                        FormationSlotAvailability.assignedSlot(slot, world))
                                : FormationSlotAvailability.assignedSlot(slot, world);
                        if (point == null) {
                            t.hasDest = false; t.getNavigation().stop(); continue;
                        }
                        t.hasDest = true; t.destX = point[0]; t.destZ = point[1];
                        t.destYaw = yaw; t.forced = null; t.engage = TroopEntity.Engage.NONE;
                    }
                    if (Math.hypot(destination[0] - cx, destination[1] - cz) < 3.0) {
                        s.cx = destination[0];
                        s.cz = destination[1];
                        s.yaw = yaw;
                        s.formationLocked = true;
                        if (s.executionLoaded == s.executionTotal
                                && TroopsMod.SQUADS.nonTroopParticipantsComplete(s, o.kind())) {
                            long taskGeneration = TroopsMod.HIERARCHY.coordinationTask(s.id) == null
                                    ? 0L : TroopsMod.HIERARCHY.coordinationTask(s.id).generation();
                            long completedOrderGeneration = s.orderGeneration();
                            ArmyHierarchy.CoordinationTask task = TroopsMod.HIERARCHY.coordinationTask(s.id);
                            boolean tracked = task != null && task.orderGeneration() == completedOrderGeneration;
                            boolean succeeded = TroopsMod.SQUADS.nonTroopParticipantsSucceeded(s, o.kind());
                            TroopsMod.SQUADS.completeCurrent(s.id);
                            if (tracked) TroopsMod.HIERARCHY.updateCoordinationFeedback(s.id,
                                    taskGeneration, completedOrderGeneration,
                                    succeeded ? ArmyHierarchy.CoordinationStatus.COMPLETED
                                            : ArmyHierarchy.CoordinationStatus.FAILED,
                                    succeeded ? "Все участники подтвердили достижение точки сбора"
                                            : "Отступление завершено с отказом одного или нескольких участников");
                        }
                    }
                }
                case ATTACK -> {
                    UUID targetId = safeUuid(o.target());
                    Entity target = targetId == null ? null : TroopsMod.find(targetId);
                    if (target == null) {
                        // A missing entity may be in an unloaded chunk/dimension.
                        // Keep the order active so it can resume when the target is materialized.
                        s.executionState = "WAITING";
                        s.executionReason = "Ожидается загрузка цели атаки";
                        s.executionWaiting = Math.max(1, s.executionWaiting);
                        break;
                    }
                    if (!(target instanceof net.minecraft.world.entity.LivingEntity le) || !le.isAlive()) {
                        if (TroopsMod.SQUADS.nonTroopParticipantsComplete(s, o.kind()))
                            TroopsMod.SQUADS.completeCurrent(s.id);
                        s.executionState = "COMPLETED";
                        s.executionReason = "Цель уничтожена";
                        break;
                    }
                    for (TroopEntity t : alive) {
                    if (t.getPersistentData().getBoolean("wf_troops_direct_control")) continue; t.hasDest = false; t.forced = target.getUUID(); t.engage = TroopEntity.Engage.FULL; }
                    s.executionMoving = alive.size();
                    s.executionBlocked = 0;
                }
                case FOLLOW, GUARD -> {
                    UUID targetId = safeUuid(o.target().isEmpty() ? s.owner : o.target());
                    Entity target = targetId == null ? null : TroopsMod.find(targetId);
                    if (target == null) {
                        FOLLOW_ANCHORS.remove(s.id);
                        // FOLLOW/GUARD are persistent. An unloaded commander/guard target
                        // is a wait condition, not completion or a permanent navigation fault.
                        s.executionState = "WAITING";
                        s.executionReason = "Ожидается загрузка командира или охраняемой цели";
                        s.executionWaiting = Math.max(1, s.executionWaiting);
                        break;
                    }
                    FollowAnchor anchor = followAnchor(s, target, o.kind());
                    double yaw = anchor.yaw();
                    List<double[]> world = stableWorldSlots(s, Math.max(1, s.formationSlots.size()),
                            anchor.x(), anchor.z(), yaw, alive.get(0).level());
                    double offsetX = Math.sin(Math.toRadians(yaw)) * 3.0D;
                    double offsetZ = -Math.cos(Math.toRadians(yaw)) * 3.0D;
                    int followMoving = 0;
                    for (int i = 0; i < alive.size(); i++) {
                        TroopEntity t = alive.get(i);
                        if (t.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
                        int slot = TroopsMod.SQUADS.formationSlot(s.id,
                                new Squads.MemberRef(Squads.MemberKind.TROOP, t.getUUID().toString()));
                        double[] point = s.transientSelection
                                ? s.deploymentSlots.getOrDefault(t.getUUID().toString(),
                                        FormationSlotAvailability.assignedSlot(slot, world))
                                : FormationSlotAvailability.assignedSlot(slot, world);
                        if (point == null) { t.hasDest = false; t.getNavigation().stop(); continue; }
                        t.hasDest = true;
                        t.destX = point[0] + offsetX;
                        t.destZ = point[1] + offsetZ;
                        t.destYaw = Double.NaN;
                        t.forced = null;
                        t.engage = defaultEngage;
                        if (t.distanceToSqr(t.destX, t.getY(), t.destZ) > 2.25D) followMoving++;
                    }
                    s.executionMoving = followMoving;
                    s.executionBlocked = 0;
                }
                default -> {
                    if (TroopsMod.SQUADS.nonTroopParticipantsComplete(s, o.kind()))
                        TroopsMod.SQUADS.completeCurrent(s.id);
                }
            }
        }
        long elapsed = Math.max(0L, System.nanoTime() - rosterStartedAt);
        lastRosterStepNanos = elapsed;
        maxRosterStepNanos = Math.max(maxRosterStepNanos, elapsed);
        totalRosterStepNanos += elapsed;
        rosterSamples++;
        lastRosterParticipants = rosterParticipantCount;
        lastRosterSquads = rosterSquadCount;
    }

    /**
     * Delegated commanders make formation-level decisions only while their squad
     * has no player/local order. Engagement uses ATTACK_MOVE so the existing
     * formation executor advances as a line and then holds instead of chasing.
     */
    /** Read the appointed commander's canonical profile through a short-lived Character lease. */
    private static int canonicalCommanderSkill(CommandDelegation.Policy policy) {
        int fallback = Math.max(0, Math.min(100, policy.skill()));
        if (policy.commanderCharacterId() == null || policy.commanderCharacterId().isBlank()
                || !ModList.get().isLoaded("wf_people")) return fallback;
        var authority = PeopleMod.authority();
        if (authority == null) return fallback;
        CharacterRegistry registry = authority.registryForGlobal(policy.commanderCharacterId());
        if (registry == null) return fallback;
        try (var lease = registry.access().acquireGlobal(policy.commanderCharacterId())) {
            if (lease == null) return fallback;
            Character commander = lease.get();
            if (commander == null || !commander.alive
                    || !policy.commanderCharacterId().equals(commander.globalId)) return fallback;
            return CommanderTactics.commanderSkill(
                    CharacterStats.value(commander, "martial"),
                    CharacterStats.skillRank(commander, "tactics"),
                    CharacterStats.skillRank(commander, "command"),
                    CharacterStats.skillRank(commander, "leadership"));
        } catch (RuntimeException unavailable) {
            // A transiently unavailable canonical record must not stop troop execution.
            return fallback;
        }
    }

    private static void runCommanderTactics(Squads.Squad squad, List<TroopEntity> alive,
                                            double centerX, double centerZ) {
        CommandDelegation.Policy policy = TroopsMod.DELEGATION.get(squad.id);
        if (policy.mode() == CommandDelegation.Mode.PLAYER_DIRECT) {
            COMMANDER_COOLDOWN.remove(squad.id);
            return;
        }
        // A delegated policy is not a free-floating AI flag: only its currently
        // appointed canonical commander may make formation-level decisions.
        if (!TroopsMod.DELEGATION.isAppointedCommander(squad, policy)) return;
        ArmyHierarchy.CoordinationTask existingTask = TroopsMod.HIERARCHY.coordinationTask(squad.id);
        // Completed hold assignments are stable; no periodic threat scan is
        // needed unless a new external order replaces them.
        if (existingTask != null
                && ArmyHierarchy.CoordinationStatus.HOLDING.name().equals(existingTask.status())
                && squad.current() == null) return;
        // A live failure/rout is an urgent tactical signal and bypasses the
        // commander cadence. Healthy active orders retain the bounded scan rate.
        boolean urgentRecovery = squad.routed || squad.morale <= 0.45
                || existingTask != null
                && ArmyHierarchy.CoordinationStatus.BLOCKED.name().equals(existingTask.status());
        Long scheduledDecision = COMMANDER_COOLDOWN.get(squad.id);
        if (!urgentRecovery && scheduledDecision != null
                && controllerStep < scheduledDecision) return;
        int commanderSkill = canonicalCommanderSkill(policy);
        // A promoted reserve receives its first movement order even when it is
        // outside the local threat scan radius. The durable task target is the
        // rally point; the regular squad executor handles actual pathing.
        if (existingTask != null && "HOLD".equals(existingTask.role())
                && existingTask.orderGeneration() == 0L && !existingTask.reason().isBlank()
                && squad.current() == null) {
            if (TroopsMod.DELEGATION.mayIssue(squad.id, policy.commanderCharacterId(),
                    CommandDelegation.Action.ENGAGE_VISIBLE_THREAT)) {
                TroopsMod.SQUADS.command(squad.id, new Squads.Order(Squads.Kind.ATTACK_MOVE,
                        existingTask.targetX(), existingTask.targetZ(), ""), false);
                TroopsMod.HIERARCHY.recordCoordinationOrder(squad.id, existingTask.generation(),
                        squad.orderGeneration());
                TroopsMod.HIERARCHY.updateCoordinationFeedback(squad.id, existingTask.generation(),
                        squad.orderGeneration(), ArmyHierarchy.CoordinationStatus.EXECUTING,
                        "Резерв получил приказ выдвинуться на позицию передней линии");
            }
            return;
        }
        // A blocked/routed HOLD line can call its reserve even after the local
        // threat scan becomes empty (for example, enemies moved out of sight).
        if (existingTask != null && "HOLD".equals(existingTask.role())
                && (squad.routed || squad.morale <= 0.45 || "BLOCKED".equals(squad.executionState))) {
            String reason = squad.routed ? "Передняя линия разгромлена"
                    : squad.morale <= 0.45 ? "Низкий боевой дух передней линии"
                    : "Передняя линия заблокирована";
            TroopsMod.HIERARCHY.activateReserve(squad.id, reason, centerX, centerZ);
        }
        // A blocked flank can retry from the persisted threat centroid even
        // after the enemy leaves the local scan. This retry is bounded to one
        // side switch and only replaces the task's own still-current order.
        if (existingTask != null && "FLANK".equals(existingTask.role())
                && ArmyHierarchy.CoordinationStatus.BLOCKED.name().equals(existingTask.status())
                && existingTask.flankRetries() == 0
                && existingTask.orderGeneration() == squad.orderGeneration()
                && squad.current() != null) {
            double[] alternate = CommanderTactics.flankDestination(centerX, centerZ,
                    existingTask.threatX(), existingTask.threatZ(), -existingTask.flankSide());
            if (TroopsMod.HIERARCHY.reverseFlank(squad.id, alternate[0], alternate[1])) {
                ArmyHierarchy.CoordinationTask retry = TroopsMod.HIERARCHY.coordinationTask(squad.id);
                TroopsMod.SQUADS.command(squad.id, new Squads.Order(Squads.Kind.ATTACK_MOVE,
                        retry.targetX(), retry.targetZ(), ""), false);
                TroopsMod.HIERARCHY.recordCoordinationOrder(squad.id, retry.generation(),
                        squad.orderGeneration());
                TroopsMod.HIERARCHY.updateCoordinationFeedback(squad.id, retry.generation(),
                        squad.orderGeneration(), ArmyHierarchy.CoordinationStatus.EXECUTING,
                        "Первый фланговый маршрут заблокирован; выполняется единственный обход с другой стороны");
                COMMANDER_COOLDOWN.put(squad.id, controllerStep
                        + CommanderTactics.decisionInterval(commanderSkill, CommanderTactics.Action.ENGAGE));
                return;
            }
        }
        // Resolve enemies only after servicing a durable reserve deployment.
        double[] enemies = alive.get(0).tacticalEnemiesAround(centerX, centerZ, 28, squad.yaw);
        if (enemies[0] <= 0) {
            COMMANDER_COOLDOWN.put(squad.id, controllerStep
                    + CommanderTactics.decisionInterval(commanderSkill, CommanderTactics.Action.ENGAGE));
            return;
        }

        // Coordinate only permanent, currently delegated squads inside this army.
        // Player-direct squads and squads already executing any order are excluded.
        java.util.List<CommanderTactics.SquadPosition> peers = new java.util.ArrayList<>();
        for (Squads.Squad peer : TroopsMod.HIERARCHY.coordinationGroup(squad.id, TroopsMod.SQUADS)) {
            CommandDelegation.Policy peerPolicy = TroopsMod.DELEGATION.get(peer.id);
            if (peerPolicy.mode() == CommandDelegation.Mode.PLAYER_DIRECT
                    || !TroopsMod.DELEGATION.isAppointedCommander(peer, peerPolicy)) continue;
            double px = peer.id.equals(squad.id) ? centerX : peer.cx;
            double pz = peer.id.equals(squad.id) ? centerZ : peer.cz;
            peers.add(new CommanderTactics.SquadPosition(peer.id, px, pz));
        }
        ArmyHierarchy.CoordinationTask assignment = TroopsMod.HIERARCHY.ensureCoordinationPlan(
                squad.id, peers, enemies[1], enemies[2]);
        if (assignment == null) return;
        // The front can call a reserve when it is routed, blocked, low on morale,
        // or materially outnumbered. The promoted squad receives a durable HOLD task.
        if ("HOLD".equals(assignment.role()) && (squad.routed || squad.morale <= 0.45
                || "BLOCKED".equals(squad.executionState)
                || enemies[0] >= Math.max(1.0, squad.roster.size() * 1.25))) {
            String reason = squad.routed ? "Передняя линия разгромлена"
                    : squad.morale <= 0.45 ? "Низкий боевой дух передней линии"
                    : "Передняя линия заблокирована или перегружена";
            TroopsMod.HIERARCHY.activateReserve(squad.id, reason, centerX, centerZ);
        }
        // Existing local orders remain authoritative; their status is reported
        // without replacing the order or advancing its generation.
        if (squad.current() != null) {
            // Preserve a concrete adapter/formation failure until an actual
            // recovery order is issued; otherwise the monitor would erase BLOCKED
            // on the very next controller pass.
            if (!ArmyHierarchy.CoordinationStatus.BLOCKED.name().equals(assignment.status())
                    && !ArmyHierarchy.CoordinationStatus.FAILED.name().equals(assignment.status())) {
                TroopsMod.HIERARCHY.updateCoordinationFeedback(squad.id,
                        assignment.generation(), assignment.orderGeneration(),
                        ArmyHierarchy.CoordinationStatus.EXECUTING,
                        "Исполняется ранее выданный приказ");
            }
            return;
        }
        if ("RESERVE".equals(assignment.role())) {
            TroopsMod.HIERARCHY.updateCoordinationFeedback(squad.id,
                    ArmyHierarchy.CoordinationStatus.RESERVE, "Ожидает сигнала о перегрузке передней линии");
            COMMANDER_COOLDOWN.put(squad.id, controllerStep
                    + CommanderTactics.decisionInterval(commanderSkill, CommanderTactics.Action.ENGAGE));
            return;
        }
        // HOLDING is a completed, anchored tactical assignment. Keep the line
        // in the normal formation executor; do not turn it into a recurring
        // ATTACK_MOVE whenever the commander cooldown expires.
        if (ArmyHierarchy.CoordinationStatus.HOLDING.name().equals(assignment.status())
                && squad.current() == null) return;
        Long nextDecisionStep = COMMANDER_COOLDOWN.get(squad.id);
        if (nextDecisionStep != null && controllerStep < nextDecisionStep) return;
        CommanderTactics.Decision decision = CommanderTactics.evaluate(policy,
                false, false, centerX, centerZ,
                enemies[0], enemies[1], enemies[2], Math.max(1, squad.roster.size()),
                squad.morale, commanderSkill, enemies[3], enemies[4], enemies[5]);
        if (decision.action() == CommanderTactics.Action.NONE) return;
        if ("FLANK".equals(assignment.role())) {
            decision = new CommanderTactics.Decision(CommanderTactics.Action.ENGAGE,
                    assignment.targetX(), assignment.targetZ());
        } else if ("HOLD".equals(assignment.role())) {
            decision = new CommanderTactics.Decision(CommanderTactics.Action.ENGAGE,
                    assignment.targetX(), assignment.targetZ());
        }

        CommandDelegation.Action authority = decision.action() == CommanderTactics.Action.RETREAT
                ? CommandDelegation.Action.RETREAT : CommandDelegation.Action.ENGAGE_VISIBLE_THREAT;
        if (!TroopsMod.DELEGATION.mayIssue(squad.id, policy.commanderCharacterId(), authority)) return;

        Squads.Order order = decision.action() == CommanderTactics.Action.RETREAT
                ? new Squads.Order(Squads.Kind.RETREAT, decision.x(), decision.z(), "")
                : new Squads.Order(Squads.Kind.ATTACK_MOVE, decision.x(), decision.z(), "");
        TroopsMod.SQUADS.command(squad.id, order, false);
        TroopsMod.HIERARCHY.recordCoordinationOrder(squad.id, assignment.generation(),
                squad.orderGeneration());
        TroopsMod.HIERARCHY.updateCoordinationFeedback(squad.id, assignment.generation(),
                squad.orderGeneration(), ArmyHierarchy.CoordinationStatus.EXECUTING,
                "Задача " + assignment.role() + " передана на уровень " + assignment.echelon());
        // Give a retreat time to reach its rally point and recover before
        // reconsidering the same threat. Engagements can be reconsidered sooner.
        COMMANDER_COOLDOWN.put(squad.id, controllerStep
                + CommanderTactics.decisionInterval(commanderSkill, decision.action()));
    }

    /**
     * Re-issues each soldier's persistent slot every controller step. This is an
     * anchored formation, not a one-shot destination: idle members return to their
     * rank while RANGE engagement lets them defend without chasing enemies out of line.
     */
    private static void holdFormation(Squads.Squad squad, List<TroopEntity> alive,
                                      double cx, double cz) {
        double yaw = squad.yaw;
        List<double[]> world = stableWorldSlots(squad, Math.max(1, squad.formationSlots.size()), cx, cz, yaw, alive.get(0).level());
        for (int i = 0; i < alive.size(); i++) {
            TroopEntity troop = alive.get(i);
            int slot = TroopsMod.SQUADS.formationSlot(squad.id, new Squads.MemberRef(Squads.MemberKind.TROOP, troop.getUUID().toString()));
            double[] point = FormationSlotAvailability.assignedSlot(slot, world);
            if (point == null) {
                troop.hasDest = false;
                troop.getNavigation().stop();
                continue;
            }
            troop.hasDest = true;
            troop.destX = point[0];
            troop.destZ = point[1];
            troop.destYaw = yaw;
            troop.forced = null;
            troop.engage = TroopEntity.Engage.LINE;
            // Defensive idle combat is leashed to this member's assigned slot,
            // not the squad centroid. Otherwise defenders can drift sideways
            // toward one threat and open gaps in the frontage.
            troop.hasEngageAnchor = true;
            troop.engageAnchorX = point[0];
            troop.engageAnchorZ = point[1];
        }
    }

    private record FormationPlanKey(net.minecraft.world.level.LevelReader level, String squadId,
                                    long rosterRevision, long centerX, long centerZ, long yaw,
                                    int type, long spacing, long rankSpacing, long depthScale, int columns, int slotCount) {}
    private record CachedFormationPlan(List<double[]> positions, Set<Long> dependencyChunks) {}

    /** Bounded server-thread LRU: geometry and terrain resolution are shared by all order paths. */
    private static final int MAX_FORMATION_PLANS = 512;
    private static final java.util.LinkedHashMap<FormationPlanKey, CachedFormationPlan> FORMATION_PLANS =
            new java.util.LinkedHashMap<>(64, 0.75F, true) {
                @Override protected boolean removeEldestEntry(java.util.Map.Entry<FormationPlanKey, CachedFormationPlan> eldest) {
                    return size() > MAX_FORMATION_PLANS;
                }
            };

    /** Invalidate only plans whose bounded terrain probes touched this chunk. */
    static void invalidateFormationChunk(net.minecraft.world.level.LevelAccessor level, int chunkX, int chunkZ) {
        if (level == null || level.isClientSide()) return;
        long chunkKey = net.minecraft.world.level.ChunkPos.asLong(chunkX, chunkZ);
        FORMATION_PLANS.entrySet().removeIf(entry ->
                entry.getKey().level() == level
                        && entry.getValue().dependencyChunks().contains(chunkKey));
    }

    static void clearFormationPlans() {
        FORMATION_PLANS.clear();
        FOLLOW_ANCHORS.clear();
    }

    /** Deterministic world positions indexed by persistent member slot, never by load order. */
    private static List<double[]> stableWorldSlots(Squads.Squad squad, int count,
                                                     double cx, double cz, double yaw,
                                                     net.minecraft.world.level.LevelReader level) {
        int highestAssignedSlot = squad.formationSlots.values().stream()
                .filter(java.util.Objects::nonNull).mapToInt(Integer::intValue).max().orElse(-1);
        int slotCount = Math.max(1, Math.min(Squads.MAX_SIZE,
                Math.max(Math.max(count, squad.roster.size()), highestAssignedSlot + 1)));
        double formationSpacing = spacing(squad);
        FormationPlanKey key = new FormationPlanKey(level, squad.id,
                squad.formationRevision(), Double.doubleToLongBits(cx), Double.doubleToLongBits(cz),
                Double.doubleToLongBits(yaw), squad.formation.ordinal(),
                Double.doubleToLongBits(formationSpacing), Double.doubleToLongBits(squad.formationRankSpacing),
                Double.doubleToLongBits(squad.formationDepthScale), squad.formationColumns, slotCount);
        CachedFormationPlan cached = FORMATION_PLANS.get(key);
        if (cached != null && dependenciesLoaded(level, cached.dependencyChunks())) return cached.positions();

        List<double[]> desired = Formations.place(
                Formations.slotsWithSpacing(squad.formation, slotCount, formationSpacing, squad.formationRankSpacing,
                        squad.formationColumns, squad.formationDepthScale),
                cx, cz, yaw);
        List<double[]> resolved = new ArrayList<>(java.util.Collections.nCopies(desired.size(), null));
        List<double[]> reserved = new ArrayList<>();
        Set<Long> dependencies = new HashSet<>();
        for (double[] point : desired) {
            int blockX = net.minecraft.util.Mth.floor(point[0]);
            int blockZ = net.minecraft.util.Mth.floor(point[1]);
            for (int dz = -4; dz <= 4; dz++) for (int dx = -4; dx <= 4; dx++)
                dependencies.add(net.minecraft.world.level.ChunkPos.asLong((blockX + dx) >> 4, (blockZ + dz) >> 4));
        }
        for (int i = 0; i < desired.size(); i++) {
            double[] safe = FormationSlotAvailability.resolve(level, desired.get(i), reserved);
            resolved.set(i, safe);
            if (safe != null) reserved.add(safe);
        }
        List<double[]> immutablePositions = java.util.Collections.unmodifiableList(resolved);
        FORMATION_PLANS.put(key, new CachedFormationPlan(immutablePositions, Set.copyOf(dependencies)));
        return immutablePositions;
    }

    private static boolean dependenciesLoaded(net.minecraft.world.level.LevelReader level, Set<Long> chunks) {
        for (long packed : chunks) {
            net.minecraft.world.level.ChunkPos pos = new net.minecraft.world.level.ChunkPos(packed);
            if (level.getChunk(pos.x, pos.z, net.minecraft.world.level.chunk.ChunkStatus.FULL, false) == null)
                return false;
        }
        return true;
    }

    private record SquadFrame(Squads.Squad squad, List<TroopEntity> alive,
                              double cx, double cz, double[] enemies, boolean near,
                              double lost, boolean moraleSampleValid, List<TroopEntity> leaders) {
        Morale.Input input() {
            int count = alive.size();
            // dt=0 makes the native and Java implementations preserve morale exactly
            // while a partial chunk load makes casualty/outnumber data incomplete.
            return new Morale.Input(squad.morale,
                    moraleSampleValid ? count / (double) Math.max(1, squad.initial) : 1.0,
                    moraleSampleValid ? lost : 0.0,
                    moraleSampleValid && near ? enemies[0] / count : 0,
                    !leaders.isEmpty(), moraleSampleValid && near, moraleSampleValid ? 0.5 : 0.0);
        }
    }

    /** Captures only scalar inputs on the server thread; no entity or mutable squad crosses JNI. */
    private static SquadFrame prepareMorale(Squads.Squad squad, List<TroopEntity> alive,
                                             double cx, double cz) {
        int count = alive.size();
        long expectedTroops = squad.roster.stream()
                .filter(member -> member.kind() == Squads.MemberKind.TROOP).count();
        if (expectedTroops == 0) expectedTroops = squad.members.size();
        boolean sampleValid = count >= expectedTroops && expectedTroops > 0;
        double[] enemies = alive.get(0).enemiesAround(cx, cz, 28);
        boolean near = sampleValid && enemies[0] > 0;
        double lost = sampleValid
                ? Math.max(0, squad.lastAlive < 0 ? 0 : squad.lastAlive - count)
                    / (double) Math.max(1, squad.initial)
                : 0.0;
        List<TroopEntity> leaders = new ArrayList<>();
        for (TroopEntity troop : alive) {
                    if (troop.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
            boolean appointed = !squad.leaderCharacterId.isEmpty()
                    && squad.leaderCharacterId.equals(troop.characterId);
            double aura = Leadership.aura(troop.def() == null ? 0 : troop.def().aura(),
                    appointed, appointed && squad.leaderHero, appointed ? squad.leadershipRank : 0);
            if (aura > 0) leaders.add(troop);
        }
        return new SquadFrame(squad, List.copyOf(alive), cx, cz, enemies, near, lost,
                sampleValid, List.copyOf(leaders));
    }

    /** Applies Rust's batch result and keeps all entity/Character effects on the server thread. */
    private static boolean morale(MinecraftServer server, SquadFrame frame, double nextMorale) {
        Squads.Squad s = frame.squad();
        List<TroopEntity> alive = frame.alive();
        int n = alive.size();
        // Chunk-unloaded members are not casualties. Only a complete roster sample
        // may advance casualty shock, morale, or rout/recovery state.
        if (frame.moraleSampleValid()) {
            s.lastAlive = n;
            s.morale = nextMorale;
        }
        boolean near = frame.near();
        SPATIAL.rebuild(alive);
        double[] auraByIndex = SPATIAL.auraBuffer();
        boolean[] leaderByIndex = SPATIAL.leaderBuffer();
        for (int i = 0; i < n; i++) {
            TroopEntity troop = alive.get(i);
            boolean appointed = !s.leaderCharacterId.isEmpty() && s.leaderCharacterId.equals(troop.characterId);
            double aura = Leadership.aura(troop.def() == null ? 0 : troop.def().aura(),
                    appointed, appointed && s.leaderHero, appointed ? s.leadershipRank : 0);
            auraByIndex[i] = aura;
            leaderByIndex[i] = aura > 0;
        }
        boolean was = s.routed;
        if (frame.moraleSampleValid()) s.routed = Morale.routed(was, s.morale, near);
        if (s.routed != was) {
            UUID ownerId = safeUuid(s.owner);
            var p = ownerId == null ? null : server.getPlayerList().getPlayer(ownerId);
            if (p != null) p.displayClientMessage(net.minecraft.network.chat.Component.literal(s.routed ? "Отряд «" + s.name + "» бежит с поля боя!" : "Отряд «" + s.name + "» пришёл в себя"), false);
            if (s.routed) s.queue.clear();
        }
        for (int i = 0; i < n; i++) {
            TroopEntity t = alive.get(i);
                        if (t.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
            boolean led = false;
            int nearby = SPATIAL.query(t.getX(), t.getZ(), Leadership.MAX_AURA);
            for (int candidate = 0; candidate < nearby; candidate++) {
                int leaderIndex = SPATIAL.candidate(candidate);
                if (!leaderByIndex[leaderIndex]) continue;
                TroopEntity leader = alive.get(leaderIndex);
                double dx = t.getX() - leader.getX(), dy = t.getY() - leader.getY(), dz = t.getZ() - leader.getZ();
                double aura = auraByIndex[leaderIndex];
                if (dx * dx + dy * dy + dz * dz <= aura * aura) { led = true; break; }
            }
            t.setDamageMult(Morale.damage(s.morale, led));
            t.setMorale((int) Math.round(s.morale * 100));
            TroopsMod.syncMilitaryMorale(t);
        }
        // Preserve the original rout behavior: once routed, every soldier receives
        // a concrete retreat destination away from the nearby enemy centroid.
        if (s.routed) {
            double[] retreat = near ? Morale.flee(frame.cx(), frame.cz(),
                    frame.enemies()[1], frame.enemies()[2], 30) : new double[]{frame.cx(), frame.cz()};
            for (TroopEntity troop : alive) {
                    if (troop.getPersistentData().getBoolean("wf_troops_direct_control")) continue;
                troop.hasDest = true;
                troop.destX = retreat[0];
                troop.destZ = retreat[1];
                troop.destYaw = Double.NaN;
                troop.forced = null;
                troop.engage = TroopEntity.Engage.NONE;
            }
        }
        for (int i = 0; i < n; i++) {
            TroopEntity healer = alive.get(i);
            if (healer.def() == null || healer.def().heal() <= 0) continue;
            SPATIAL.healAround(alive, i, Morale.HEAL_RANGE, healer.def().heal() * 0.5, Morale.HEAL_TARGETS);
        }
        return s.routed;
    }
}
