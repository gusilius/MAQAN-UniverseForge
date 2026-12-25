package dev.worldforge.troops;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.identity.WorldId;

import java.util.*;
import java.util.function.Function;

/**
 * Persistent command hierarchy over canonical strategic armies and physical Squads:
 * WorldId + mapId + armyId -> Corps -> Squad -> Character-backed TroopEntity.
 */
public final class ArmyHierarchy {
    public record LegacyArmy(int armyId, String realm, String owner) { }

    public static final class ArmyNode {
        public final ArmyRef ref;
        /** Compatibility projection; never use this field as a global identity. */
        public final int strategicArmyId;
        public String name, owner, realm, commanderCharacterId = "";
        public final List<String> corpsIds = new ArrayList<>();

        ArmyNode(ArmyRef ref, String name, String owner, String realm) {
            this.ref = ref;
            this.strategicArmyId = ref.armyId();
            this.name = name;
            this.owner = owner;
            this.realm = realm;
        }
    }

    public static final class Corps {
        public final String id;
        public final ArmyRef armyRef;
        /** Compatibility projection; use armyRef for lookup. */
        public final int armyId;
        public String name, commanderCharacterId = "";
        public final List<String> squadIds = new ArrayList<>();
        public final List<String> divisionIds = new ArrayList<>();

        Corps(String id, ArmyRef armyRef, String name) {
            this.id = id;
            this.armyRef = armyRef;
            this.armyId = armyRef.armyId();
            this.name = name;
        }
    }

    private final Map<ArmyRef, ArmyNode> armies = new LinkedHashMap<>();
    public static final class Division {
        public final String id;
        public final String corpsId;
        public String name, commanderCharacterId = "";
        public final List<String> squadIds = new ArrayList<>();
        Division(String id, String corpsId, String name) {
            this.id = id; this.corpsId = corpsId; this.name = name;
        }
    }

    private final Map<String, Corps> corps = new LinkedHashMap<>();
    private final Map<String, Division> divisions = new LinkedHashMap<>();
    public enum CoordinationStatus { ASSIGNED, EXECUTING, HOLDING, COMPLETED, BLOCKED, FAILED, RESERVE }
    public record CoordinationTask(String squadId, String role, String echelon, String parentId,
                                   int flankSide, String status, String reason,
                                   double targetX, double targetZ, double threatX, double threatZ,
                                   long generation, long orderGeneration, int flankRetries) { }
    private static final class CoordinationPlan {
        double threatX, threatZ;
        long generation;
        boolean reserveActivated;
        final Map<String, CoordinationTask> tasks = new LinkedHashMap<>();
    }
    private final Map<ArmyRef, CoordinationPlan> coordinationPlans = new LinkedHashMap<>();
    private int nextCorps = 1;
    private int nextDivision = 1;

    public Collection<ArmyNode> armies() { return Collections.unmodifiableCollection(armies.values()); }
    public Collection<Corps> corps() { return Collections.unmodifiableCollection(corps.values()); }
    public Collection<Division> divisions() { return Collections.unmodifiableCollection(divisions.values()); }
    public Division division(String id) { return divisions.get(id); }
    public ArmyNode army(ArmyRef ref) { return ref == null ? null : armies.get(ref); }

    /**
     * Legacy numeric lookup is deliberately fail-closed when more than one map contains
     * the same map-local army ID.
     */
    @Deprecated
    public ArmyNode army(int id) {
        ArmyNode match = null;
        for (ArmyNode candidate : armies.values()) {
            if (candidate.strategicArmyId != id) continue;
            if (match != null) return null;
            match = candidate;
        }
        return match;
    }

    public Corps corps(String id) { return corps.get(id); }

    public Division divisionForSquad(String squadId) {
        if (squadId == null) return null;
        for (Division value : divisions.values()) if (value.squadIds.contains(squadId)) return value;
        return null;
    }

    public Corps corpsForSquad(String squadId) {
        if (squadId == null) return null;
        for (Corps value : corps.values()) if (value.squadIds.contains(squadId)) return value;
        return null;
    }

    /**
     * Permanent, owner-scoped squads in the same strategic army. The returned
     * live squad objects are the canonical registry entries; transient RTS
     * selection overlays and squads from other armies are never included.
     */
    public CoordinationTask coordinationTask(String squadId) {
        Corps parent = corpsForSquad(squadId);
        ArmyNode army = parent == null ? null : armies.get(parent.armyRef);
        CoordinationPlan plan = army == null ? null : coordinationPlans.get(army.ref);
        return plan == null ? null : plan.tasks.get(squadId);
    }

    /** Stable until the threat moves materially or the eligible army roster changes. */
    public CoordinationTask ensureCoordinationPlan(String squadId,
            List<CommanderTactics.SquadPosition> candidates, double threatX, double threatZ) {
        Corps source = corpsForSquad(squadId);
        ArmyNode army = source == null ? null : armies.get(source.armyRef);
        if (army == null || candidates == null || candidates.isEmpty()
                || !Double.isFinite(threatX) || !Double.isFinite(threatZ)) return null;
        List<CommanderTactics.SquadPosition> valid = candidates.stream()
                .filter(p -> p != null && p.squadId() != null && !p.squadId().isBlank()
                        && Double.isFinite(p.x()) && Double.isFinite(p.z()))
                .collect(java.util.stream.Collectors.toMap(CommanderTactics.SquadPosition::squadId,
                        p -> p, (first, ignored) -> first, LinkedHashMap::new))
                .values().stream().sorted(Comparator.comparing(CommanderTactics.SquadPosition::squadId)).toList();
        if (valid.stream().noneMatch(p -> p.squadId().equals(squadId))) return null;
        CoordinationPlan plan = coordinationPlans.get(army.ref);
        Set<String> ids = new LinkedHashSet<>();
        for (CommanderTactics.SquadPosition p : valid) ids.add(p.squadId());
        boolean sameRoster = plan != null && plan.tasks.keySet().equals(ids);
        boolean sameThreat = plan != null && Math.hypot(plan.threatX - threatX, plan.threatZ - threatZ) < 16.0;
        if (!sameRoster || !sameThreat) {
            long nextGeneration = plan == null ? 1L : Math.incrementExact(plan.generation);
            plan = new CoordinationPlan();
            plan.generation = nextGeneration;
            plan.threatX = threatX;
            plan.threatZ = threatZ;
            for (CommanderTactics.SquadPosition position : valid) {
                CommanderTactics.CoordinationAssignment assignment =
                        CommanderTactics.coordinationAssignment(valid, position.squadId(), threatX, threatZ);
                if (assignment == null) continue;
                int side = (position.squadId().hashCode() & 1) == 0 ? -1 : 1;
                double targetX = position.x(), targetZ = position.z();
                if (assignment.role() == CommanderTactics.CoordinationRole.HOLD) {
                    targetX = threatX; targetZ = threatZ;
                } else if (assignment.role() == CommanderTactics.CoordinationRole.FLANK) {
                    double[] flank = CommanderTactics.flankDestination(position.x(), position.z(), threatX, threatZ, side);
                    targetX = flank[0]; targetZ = flank[1];
                }
                Division division = divisionForSquad(position.squadId());
                Corps corps = corpsForSquad(position.squadId());
                String echelon = division != null ? "DIVISION" : "CORPS";
                String parentId = division != null ? division.id : corps == null ? "" : corps.id;
                String status = assignment.role() == CommanderTactics.CoordinationRole.RESERVE
                        ? CoordinationStatus.RESERVE.name() : CoordinationStatus.ASSIGNED.name();
                plan.tasks.put(position.squadId(), new CoordinationTask(position.squadId(),
                        assignment.role().name(), echelon, parentId, side, status, "",
                        targetX, targetZ, threatX, threatZ, plan.generation, 0L, 0));
            }
            coordinationPlans.put(army.ref, plan);
        }
        return plan.tasks.get(squadId);
    }

    public boolean updateCoordinationFeedback(String squadId, CoordinationStatus status, String reason) {
        CoordinationTask task = coordinationTask(squadId);
        if (task == null || status == null) return false;
        String detail = reason == null ? "" : reason.substring(0, Math.min(256, reason.length()));
        CoordinationTask updated = new CoordinationTask(task.squadId(), task.role(), task.echelon(),
                task.parentId(), task.flankSide(), status.name(), detail, task.targetX(), task.targetZ(),
                task.threatX(), task.threatZ(), task.generation(), task.orderGeneration(),
                task.flankRetries());
        if (updated.equals(task)) return false;
        Corps parent = corpsForSquad(squadId);
        coordinationPlans.get(parent.armyRef).tasks.put(squadId, updated);
        return true;
    }

    public boolean recordCoordinationOrder(String squadId, long taskGeneration, long orderGeneration) {
        CoordinationTask task = coordinationTask(squadId);
        if (task == null || task.generation() != taskGeneration || orderGeneration < task.orderGeneration()) return false;
        Corps parent = corpsForSquad(squadId);
        CoordinationPlan plan = parent == null ? null : coordinationPlans.get(parent.armyRef);
        if (plan == null) return false;
        plan.tasks.put(squadId, new CoordinationTask(task.squadId(), task.role(), task.echelon(),
                task.parentId(), task.flankSide(), task.status(), task.reason(), task.targetX(),
                task.targetZ(), task.threatX(), task.threatZ(), task.generation(),
                orderGeneration, task.flankRetries()));
        return true;
    }

    public boolean updateCoordinationFeedback(String squadId, long taskGeneration,
                                               long orderGeneration, CoordinationStatus status, String reason) {
        CoordinationTask task = coordinationTask(squadId);
        if (task == null || task.generation() != taskGeneration
                || task.orderGeneration() != orderGeneration) return false;
        return updateCoordinationFeedback(squadId, status, reason);
    }

    public boolean reverseFlank(String squadId, double targetX, double targetZ) {
        CoordinationTask task = coordinationTask(squadId);
        if (task == null || !"FLANK".equals(task.role()) || task.flankRetries() >= 1
                || !Double.isFinite(targetX) || !Double.isFinite(targetZ)) return false;
        Corps parent = corpsForSquad(squadId);
        CoordinationPlan plan = parent == null ? null : coordinationPlans.get(parent.armyRef);
        if (plan == null) return false;
        CoordinationTask updated = new CoordinationTask(task.squadId(), task.role(), task.echelon(),
                task.parentId(), -task.flankSide(), CoordinationStatus.ASSIGNED.name(),
                "Однократная смена флангового маршрута",
                targetX, targetZ, task.threatX(), task.threatZ(), task.generation(),
                task.orderGeneration(), task.flankRetries() + 1);
        plan.tasks.put(squadId, updated);
        return true;
    }

    public CoordinationTask activateReserve(String squadId, String reason) {
        CoordinationTask front = coordinationTask(squadId);
        if (front == null) return null;
        return activateReserve(squadId, reason, front.targetX(), front.targetZ());
    }

    /** Promotes one reserve and assigns the actual front-line position, not the enemy centroid. */
    public CoordinationTask activateReserve(String squadId, String reason,
                                               double frontX, double frontZ) {
        if (!Double.isFinite(frontX) || !Double.isFinite(frontZ)) return null;
        Corps parent = corpsForSquad(squadId);
        ArmyNode army = parent == null ? null : armies.get(parent.armyRef);
        CoordinationPlan plan = army == null ? null : coordinationPlans.get(army.ref);
        if (plan == null || plan.reserveActivated) return null;
        CoordinationTask reserve = plan.tasks.values().stream()
                .filter(task -> "RESERVE".equals(task.role())
                        && CoordinationStatus.RESERVE.name().equals(task.status()))
                .sorted(Comparator.comparing(CoordinationTask::squadId)).findFirst().orElse(null);
        if (reserve == null) return null;
        CoordinationTask promoted = new CoordinationTask(reserve.squadId(), "HOLD", reserve.echelon(),
                reserve.parentId(), reserve.flankSide(), CoordinationStatus.ASSIGNED.name(),
                reason == null ? "Резерв введён в бой" : reason,
                frontX, frontZ, reserve.threatX(), reserve.threatZ(),
                reserve.generation(), reserve.orderGeneration(), reserve.flankRetries());
        plan.tasks.put(promoted.squadId(), promoted);
        plan.reserveActivated = true;
        return promoted;
    }

    public List<Squads.Squad> coordinationGroup(String squadId, Squads squads) {
        if (squadId == null || squads == null) return List.of();
        Corps source = corpsForSquad(squadId);
        ArmyNode army = source == null ? null : armies.get(source.armyRef);
        if (army == null) return List.of();
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String corpsId : army.corpsIds) {
            Corps child = corps.get(corpsId);
            if (child == null || !child.armyRef.equals(army.ref)) continue;
            ids.addAll(child.squadIds);
            // Divisional squads are owned by their division, not duplicated in
            // Corps.squadIds. Include them in the same army-level coordination
            // roster so corps and division tasks participate in one plan.
            for (String divisionId : child.divisionIds) {
                Division division = divisions.get(divisionId);
                if (division != null && division.corpsId.equals(child.id)) ids.addAll(division.squadIds);
            }
        }
        List<Squads.Squad> result = new ArrayList<>();
        for (String id : ids) {
            Squads.Squad candidate = squads.get(id);
            if (candidate != null && !candidate.transientSelection
                    && army.owner.equals(candidate.owner)) result.add(candidate);
        }
        return List.copyOf(result);
    }

    public ArmyNode ensureArmy(ArmyRef ref, String name, String owner, String realm) {
        if (ref == null || blank(owner)) throw new IllegalArgumentException("army reference and owner are required");
        ArmyNode node = armies.get(ref);
        if (node == null) {
            node = new ArmyNode(ref, safe(name, "Армия " + ref.armyId()), owner, safe(realm, ""));
            armies.put(ref, node);
        } else {
            if (!node.owner.equals(owner)) throw new IllegalStateException("army belongs to another owner");
            if (!blank(name)) node.name = name;
            if (!blank(realm)) node.realm = realm;
        }
        return node;
    }

    /** Legacy API retained for old integrations; its synthetic scope cannot collide with real worlds. */
    @Deprecated
    public ArmyNode ensureArmy(int strategicId, String name, String owner, String realm) {
        return ensureArmy(legacyRef(strategicId), name, owner, realm);
    }

    public Corps defaultCorps(ArmyRef ref) {
        ArmyNode army = requireArmy(ref);
        for (String id : army.corpsIds) {
            Corps existing = corps.get(id);
            if (existing != null) return existing;
        }
        return createCorps(ref, "1-й корпус");
    }

    @Deprecated
    public Corps defaultCorps(int armyId) {
        ArmyNode army = army(armyId);
        if (army == null) throw new IllegalArgumentException("No unique strategic army " + armyId);
        return defaultCorps(army.ref);
    }

    public Corps createCorps(ArmyRef ref, String name) {
        ArmyNode army = requireArmy(ref);
        String id = "corps-" + nextCorps++;
        Corps value = new Corps(id, ref, safe(name, "Корпус " + nextCorps));
        corps.put(id, value);
        army.corpsIds.add(id);
        return value;
    }

    @Deprecated
    public Corps createCorps(int armyId, String name) {
        ArmyNode army = army(armyId);
        if (army == null) throw new IllegalArgumentException("No unique strategic army " + armyId);
        return createCorps(army.ref, name);
    }

    public Division createDivision(String corpsId, String name) {
        Corps parent = corps.get(corpsId);
        if (parent == null) throw new IllegalArgumentException("No corps " + corpsId);
        String id = "division-" + nextDivision++;
        Division value = new Division(id, corpsId, safe(name, "Дивизия " + nextDivision));
        divisions.put(id, value);
        parent.divisionIds.add(id);
        return value;
    }

    public boolean assignSquadToDivision(String divisionId, String squadId, Squads squads) {
        Division target = divisions.get(divisionId);
        if (target == null || !assignSquad(target.corpsId, squadId, squads)) return false;
        for (Division value : divisions.values()) value.squadIds.remove(squadId);
        target.squadIds.add(squadId);
        return true;
    }

    public boolean appointDivisionCommander(String divisionId, String characterId) {
        Division value = divisions.get(divisionId);
        if (value == null) return false;
        String id = safe(characterId, "");
        if (!validCharacterId(id)) return false;
        value.commanderCharacterId = id;
        return true;
    }

    public boolean clearDivisionCommander(String divisionId) {
        Division value = divisions.get(divisionId);
        if (value == null) return false;
        value.commanderCharacterId = "";
        return true;
    }

    public boolean clearArmyCommander(ArmyRef ref) {
        ArmyNode value = armies.get(ref);
        if (value == null) return false;
        value.commanderCharacterId = "";
        return true;
    }

    public boolean clearCorpsCommander(String corpsId) {
        Corps value = corps.get(corpsId);
        if (value == null) return false;
        value.commanderCharacterId = "";
        return true;
    }

    public boolean assignSquad(String corpsId, String squadId, Squads squads) {
        Corps target = corps.get(corpsId);
        Squads.Squad squad = squads == null ? null : squads.get(squadId);
        if (target == null || squad == null) return false;
        ArmyNode army = armies.get(target.armyRef);
        if (army == null || !army.owner.equals(squad.owner)) return false;
        for (Corps value : corps.values()) value.squadIds.remove(squadId);
        for (Division value : divisions.values()) value.squadIds.remove(squadId);
        target.squadIds.add(squadId);
        return true;
    }

    public boolean appointArmyCommander(ArmyRef ref, String characterId) {
        ArmyNode army = armies.get(ref);
        if (army == null) return false;
        String id = safe(characterId, "");
        if (!validCharacterId(id)) return false;
        army.commanderCharacterId = id;
        return true;
    }

    @Deprecated
    public boolean appointArmyCommander(int armyId, String characterId) {
        ArmyNode army = army(armyId);
        return army != null && appointArmyCommander(army.ref, characterId);
    }

    public boolean appointCorpsCommander(String corpsId, String characterId) {
        Corps value = corps.get(corpsId);
        if (value == null) return false;
        String id = safe(characterId, "");
        if (!validCharacterId(id)) return false;
        value.commanderCharacterId = id;
        return true;
    }

    public void unassignSquad(String squadId) {
        if (squadId == null) return;
        for (Corps value : corps.values()) value.squadIds.remove(squadId);
        for (Division value : divisions.values()) value.squadIds.remove(squadId);
    }

    public void pruneSquads(Squads squads) {
        if (squads == null) return;
        for (Corps value : corps.values()) value.squadIds.removeIf(id -> squads.get(id) == null);
        for (Division value : divisions.values()) value.squadIds.removeIf(id -> squads.get(id) == null);
    }

    public record DispatchStats(int issued, int delegated, int missing) {}

    public int commandArmy(ArmyRef ref, Squads squads, Squads.Order order, boolean queue) {
        return commandArmy(ref, squads, order, queue, null).issued();
    }

    public DispatchStats commandArmy(ArmyRef ref, Squads squads, Squads.Order order, boolean queue,
                                     CommandDelegation delegation) {
        ArmyNode army = armies.get(ref);
        if (army == null || squads == null || order == null) return new DispatchStats(0, 0, 0);
        int sent = 0, delegated = 0, missing = 0;
        for (String corpsId : army.corpsIds) {
            Corps child = this.corps.get(corpsId);
            if (child == null || !child.armyRef.equals(ref)) continue;
            DispatchStats stats = commandSquads(child.squadIds, army.owner, squads, order, queue, delegation);
            sent += stats.issued(); delegated += stats.delegated(); missing += stats.missing();
        }
        return new DispatchStats(sent, delegated, missing);
    }

    @Deprecated
    public int commandArmy(int armyId, Squads squads, Squads.Order order, boolean queue) {
        ArmyNode army = army(armyId);
        return army == null ? 0 : commandArmy(army.ref, squads, order, queue);
    }

    public int commandDivision(String divisionId, Squads squads, Squads.Order order, boolean queue) {
        return commandDivision(divisionId, squads, order, queue, null).issued();
    }

    public DispatchStats commandDivision(String divisionId, Squads squads, Squads.Order order, boolean queue,
                                         CommandDelegation delegation) {
        Division child = divisions.get(divisionId);
        if (child == null || squads == null || order == null) return new DispatchStats(0, 0, 0);
        Corps parent = corps.get(child.corpsId);
        ArmyNode army = parent == null ? null : armies.get(parent.armyRef);
        return army == null ? new DispatchStats(0, 0, 0)
                : commandSquads(child.squadIds, army.owner, squads, order, queue, delegation);
    }

    public int commandCorps(String corpsId, Squads squads, Squads.Order order, boolean queue) {
        return commandCorps(corpsId, squads, order, queue, null).issued();
    }

    public DispatchStats commandCorps(String corpsId, Squads squads, Squads.Order order, boolean queue,
                                      CommandDelegation delegation) {
        Corps child = this.corps.get(corpsId);
        if (child == null || squads == null || order == null) return new DispatchStats(0, 0, 0);
        ArmyNode army = armies.get(child.armyRef);
        return army == null ? new DispatchStats(0, 0, 0)
                : commandSquads(child.squadIds, army.owner, squads, order, queue, delegation);
    }

    private DispatchStats commandSquads(Collection<String> ids, String owner, Squads squads,
                                        Squads.Order order, boolean queue, CommandDelegation delegation) {
        int sent = 0, delegated = 0, missing = 0;
        for (String id : ids) {
            Squads.Squad squad = squads.get(id);
            if (squad == null || !owner.equals(squad.owner)) { missing++; continue; }
            if (delegation != null && !delegation.acceptsInheritedOrder(id)) { delegated++; continue; }
            squads.command(id, order, queue);
            sent++;
        }
        return new DispatchStats(sent, delegated, missing);
    }

    private List<String> armySquadIds(ArmyRef ref) {
        List<String> ids = new ArrayList<>();
        ArmyNode army = armies.get(ref);
        if (army == null) return ids;
        for (String corpsId : army.corpsIds) {
            Corps child = corps.get(corpsId);
            if (child == null || !child.armyRef.equals(ref)) continue;
            ids.addAll(child.squadIds);
            for (String divisionId : child.divisionIds) {
                Division division = divisions.get(divisionId);
                if (division != null && division.corpsId.equals(child.id)) ids.addAll(division.squadIds);
            }
        }
        return ids.stream().distinct().toList();
    }

    private Map<String, Object> coordinationSummary(Collection<String> squadIds) {
        int total = 0, assigned = 0, executing = 0, holding = 0, completed = 0,
                blocked = 0, failed = 0, reserve = 0;
        for (String squadId : squadIds) {
            CoordinationTask task = coordinationTask(squadId);
            if (task == null) continue;
            total++;
            switch (task.status()) {
                case "ASSIGNED" -> assigned++;
                case "EXECUTING" -> executing++;
                case "HOLDING" -> holding++;
                case "COMPLETED" -> completed++;
                case "BLOCKED" -> blocked++;
                case "FAILED" -> failed++;
                case "RESERVE" -> reserve++;
                default -> { }
            }
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("total", total); result.put("assigned", assigned);
        result.put("executing", executing); result.put("holding", holding);
        result.put("completed", completed); result.put("blocked", blocked);
        result.put("failed", failed); result.put("reserve", reserve);
        return result;
    }

    public String viewJson(ArmyRef ref) {
        return viewJson(ref, null);
    }

    /** Owner-scoped staff projection enriched from the canonical live squad registry. */
    public String viewJson(ArmyRef ref, Squads squads) {
        ArmyNode army = armies.get(ref);
        if (army == null) return "{}";
        List<Object> children = new ArrayList<>();
        for (String id : army.corpsIds) {
            Corps corps = this.corps.get(id);
            if (corps == null || !corps.armyRef.equals(ref)) continue;
            List<Object> savedDivisions = new ArrayList<>();
            for (String divisionId : corps.divisionIds) {
                Division division = this.divisions.get(divisionId);
                if (division == null || !division.corpsId.equals(corps.id)) continue;
                savedDivisions.add(Map.of("id", division.id, "name", division.name,
                        "commander", division.commanderCharacterId,
                        "squads", squadCards(division.squadIds, squads),
                        "taskSummary", coordinationSummary(division.squadIds)));
            }
            List<String> corpsSquads = new ArrayList<>(corps.squadIds);
            for (String divisionId : corps.divisionIds) {
                Division division = divisions.get(divisionId);
                if (division != null && division.corpsId.equals(corps.id)) corpsSquads.addAll(division.squadIds);
            }
            children.add(Map.of("id", corps.id, "name", corps.name,
                    "commander", corps.commanderCharacterId, "squads", squadCards(corps.squadIds, squads),
                    "divisions", savedDivisions, "taskSummary", coordinationSummary(corpsSquads)));
        }
        return Json.write(Map.of("worldId", ref.worldId().toString(), "mapId", ref.mapId(),
                "armyId", army.strategicArmyId, "name", army.name, "realm", army.realm,
                "commander", army.commanderCharacterId, "corps", children,
                "taskSummary", coordinationSummary(armySquadIds(ref))));
    }

    private List<Object> squadCards(Collection<String> ids, Squads squads) {
        List<Object> cards = new ArrayList<>();
        for (String id : ids) {
            Squads.Squad squad = squads == null ? null : squads.get(id);
            if (squad == null || squad.transientSelection) {
                Map<String, Object> missing = new LinkedHashMap<>();
                missing.put("id", id); missing.put("name", id); missing.put("n", 0);
                missing.put("formation", ""); missing.put("stance", "");
                missing.put("order", "Отсутствует"); missing.put("leader", "");
                missing.put("morale", 0); missing.put("routed", false);
                missing.put("x", 0); missing.put("z", 0);
                cards.add(missing);
                continue;
            }
            Squads.Order order = squad.current();
            Map<String, Object> card = new LinkedHashMap<>();
            card.put("id", squad.id);
            card.put("name", squad.name);
            card.put("n", squads.memberCount(squad));
            card.put("formation", squad.formation.title);
            card.put("stance", squad.stance.title);
            card.put("order", order == null ? "Ожидает" : order.kind().title);
            CoordinationTask task = coordinationTask(squad.id);
            card.put("taskRole", task == null ? "" : task.role());
            card.put("taskStatus", task == null ? "" : task.status());
            card.put("taskReason", task == null ? "" : task.reason());
            card.put("taskEchelon", task == null ? "" : task.echelon());
            card.put("taskTargetX", task == null ? 0 : task.targetX());
            card.put("taskTargetZ", task == null ? 0 : task.targetZ());
            card.put("leader", squad.leaderCharacterId);
            card.put("morale", Double.isFinite(squad.morale) ? Math.max(0, Math.min(1, squad.morale)) : 0);
            card.put("routed", squad.routed);
            card.put("x", Double.isFinite(squad.cx) ? squad.cx : 0);
            card.put("z", Double.isFinite(squad.cz) ? squad.cz : 0);
            cards.add(card);
        }
        return cards;
    }

    @Deprecated
    public String viewJson(int armyId) {
        ArmyNode army = army(armyId);
        return army == null ? "{}" : viewJson(army.ref);
    }

    public String toJson() {
        List<Object> savedArmies = new ArrayList<>();
        for (ArmyNode army : armies.values()) savedArmies.add(Map.of(
                "worldId", army.ref.worldId().toString(), "mapId", army.ref.mapId(),
                "id", army.strategicArmyId, "name", army.name, "owner", army.owner, "realm", army.realm,
                "commander", army.commanderCharacterId, "corps", new ArrayList<>(army.corpsIds)));
        List<Object> savedCorps = new ArrayList<>();
        for (Corps value : corps.values()) savedCorps.add(Map.of(
                "id", value.id, "worldId", value.armyRef.worldId().toString(),
                "mapId", value.armyRef.mapId(), "army", value.armyId, "name", value.name,
                "commander", value.commanderCharacterId, "squads", new ArrayList<>(value.squadIds)));
        List<Object> savedDivisions = new ArrayList<>();
        for (Division value : divisions.values()) savedDivisions.add(Map.of(
                "id", value.id, "corps", value.corpsId, "name", value.name,
                "commander", value.commanderCharacterId, "squads", new ArrayList<>(value.squadIds)));
        List<Object> savedCoordination = new ArrayList<>();
        for (Map.Entry<ArmyRef, CoordinationPlan> entry : coordinationPlans.entrySet()) {
            List<Object> tasks = new ArrayList<>();
            for (CoordinationTask task : entry.getValue().tasks.values()) {
                Map<String, Object> savedTask = new LinkedHashMap<>();
                savedTask.put("squad", task.squadId());
                savedTask.put("role", task.role());
                savedTask.put("echelon", task.echelon());
                savedTask.put("parent", task.parentId());
                savedTask.put("side", task.flankSide());
                savedTask.put("status", task.status());
                savedTask.put("reason", task.reason());
                savedTask.put("x", task.targetX());
                savedTask.put("z", task.targetZ());
                savedTask.put("threatX", task.threatX());
                savedTask.put("threatZ", task.threatZ());
                savedTask.put("generation", task.generation());
                savedTask.put("orderGeneration", task.orderGeneration());
                savedTask.put("flankRetries", task.flankRetries());
                tasks.add(savedTask);
            }
            savedCoordination.add(Map.of("worldId", entry.getKey().worldId().toString(),
                    "mapId", entry.getKey().mapId(), "army", entry.getKey().armyId(),
                    "threatX", entry.getValue().threatX, "threatZ", entry.getValue().threatZ,
                    "generation", entry.getValue().generation,
                    "reserveActivated", entry.getValue().reserveActivated, "tasks", tasks));
        }
        return Json.write(Map.of("format", "wf-army-hierarchy/4", "nextCorps", nextCorps,
                "nextDivision", nextDivision, "armies", savedArmies, "corps", savedCorps,
                "divisions", savedDivisions, "coordination", savedCoordination));
    }

    public void fromJson(String json) {
        Object parsed = Json.parse(json == null ? "" : json);
        if (!(parsed instanceof Map<?, ?> root)) throw new IllegalArgumentException("Invalid army hierarchy save");
        String format = string(root.get("format"));
        if ("wf-army-hierarchy/1".equals(format)) {
            WorldId legacyWorld = WorldId.parse("00000000-0000-0000-0000-000000000000");
            fromJson(json, legacyWorld, ignored -> "legacy-map");
            return;
        }
        fromJson(json, null, null);
    }

    /**
     * Loads v2 saves with world validation and migrates v1 map-local numeric references.
     * A legacy army is migrated only when the caller resolves its realm to one unambiguous map.
     */
    @SuppressWarnings("unchecked")
    public void fromJson(String json, WorldId currentWorld, Function<LegacyArmy, String> legacyMapResolver) {
        Object parsed = Json.parse(json == null ? "" : json);
        if (!(parsed instanceof Map<?, ?> root)) throw new IllegalArgumentException("Invalid army hierarchy save");
        String format = string(root.get("format"));
        boolean legacy = "wf-army-hierarchy/1".equals(format);
        boolean hasDivisions = "wf-army-hierarchy/3".equals(format) || "wf-army-hierarchy/4".equals(format);
        boolean hasCoordination = "wf-army-hierarchy/4".equals(format);
        if (!legacy && !hasDivisions && !"wf-army-hierarchy/2".equals(format))
            throw new IllegalArgumentException("Invalid army hierarchy save format");

        Map<Integer, ArmyRef> legacyRefs = new HashMap<>();
        Map<ArmyRef, ArmyNode> stagedArmies = new LinkedHashMap<>();
        Map<String, Corps> stagedCorps = new LinkedHashMap<>();
        Map<String, Division> stagedDivisions = new LinkedHashMap<>();
        int stagedNextCorps = 1, stagedNextDivision = 1;

        if (root.get("armies") instanceof List<?> values) for (Object item : values) {
            if (!(item instanceof Map<?, ?> m)) throw new IllegalArgumentException("Invalid army hierarchy army entry");
            int id = integer(m.get("id"), 0);
            String owner = string(m.get("owner")), realm = string(m.get("realm"));
            if (id <= 0 || owner.isBlank()) throw new IllegalArgumentException("Invalid army hierarchy army identity");
            ArmyRef ref;
            if (legacy) {
                if (currentWorld == null || legacyMapResolver == null)
                    throw new IllegalStateException("Legacy army hierarchy requires a world/map migration resolver");
                String mapId = legacyMapResolver.apply(new LegacyArmy(id, realm, owner));
                if (mapId == null || mapId.isBlank())
                    throw new IllegalStateException("Cannot unambiguously migrate legacy army " + id + " in realm " + realm);
                ref = new ArmyRef(currentWorld, mapId, id);
                if (legacyRefs.putIfAbsent(id, ref) != null)
                    throw new IllegalStateException("Legacy army hierarchy contains duplicate map-local army id " + id);
            } else {
                WorldId savedWorld = WorldId.parse(string(m.get("worldId")));
                if (currentWorld != null && !currentWorld.equals(savedWorld))
                    throw new IllegalStateException("Army hierarchy belongs to another WorldId");
                ref = new ArmyRef(savedWorld, string(m.get("mapId")), id);
            }
            if (stagedArmies.containsKey(ref)) throw new IllegalStateException("Duplicate army reference " + ref.stableKey());
            ArmyNode node = new ArmyNode(ref, safe(string(m.get("name")), "Армия " + id), owner, realm);
            String commander = string(m.get("commander"));
            if (validCharacterId(commander)) node.commanderCharacterId = commander;
            stagedArmies.put(ref, node);
        }

        if (root.get("corps") instanceof List<?> values) for (Object item : values) {
            if (!(item instanceof Map<?, ?> m)) throw new IllegalArgumentException("Invalid army hierarchy corps entry");
            String id = string(m.get("id"));
            if (id.isBlank() || stagedCorps.containsKey(id)) throw new IllegalArgumentException("Invalid or duplicate corps id");
            ArmyRef ref;
            if (legacy) {
                ref = legacyRefs.get(integer(m.get("army"), 0));
            } else {
                WorldId savedWorld = WorldId.parse(string(m.get("worldId")));
                if (currentWorld != null && !currentWorld.equals(savedWorld))
                    throw new IllegalStateException("Corps belongs to another WorldId");
                ref = new ArmyRef(savedWorld, string(m.get("mapId")), integer(m.get("army"), 0));
            }
            ArmyNode parent = ref == null ? null : stagedArmies.get(ref);
            if (parent == null) throw new IllegalStateException("Corps " + id + " references a missing army");
            Corps value = new Corps(id, ref, safe(string(m.get("name")), id));
            String commander = string(m.get("commander"));
            if (validCharacterId(commander)) value.commanderCharacterId = commander;
            if (m.get("squads") instanceof List<?> list)
                for (Object squad : list) if (squad instanceof String squadId && !squadId.isBlank()
                        && !value.squadIds.contains(squadId)) value.squadIds.add(squadId);
            stagedCorps.put(id, value);
            parent.corpsIds.add(id);
            if (id.startsWith("corps-")) try {
                stagedNextCorps = Math.max(stagedNextCorps, Math.addExact(Integer.parseInt(id.substring(6)), 1));
            } catch (RuntimeException ignored) { }
        }
        if (hasDivisions && root.get("divisions") instanceof List<?> values) for (Object item : values) {
            if (!(item instanceof Map<?, ?> m)) throw new IllegalArgumentException("Invalid army hierarchy division entry");
            String id = string(m.get("id")), corpsId = string(m.get("corps"));
            Corps parent = stagedCorps.get(corpsId);
            if (id.isBlank() || stagedDivisions.containsKey(id) || parent == null)
                throw new IllegalStateException("Invalid division identity or missing corps " + corpsId);
            Division value = new Division(id, corpsId, safe(string(m.get("name")), id));
            String commander = string(m.get("commander"));
            if (validCharacterId(commander)) value.commanderCharacterId = commander;
            if (m.get("squads") instanceof List<?> list)
                for (Object squad : list) if (squad instanceof String squadId && !squadId.isBlank()
                        && parent.squadIds.contains(squadId) && !value.squadIds.contains(squadId))
                    value.squadIds.add(squadId);
            stagedDivisions.put(id, value);
            parent.divisionIds.add(id);
            if (id.startsWith("division-")) try {
                stagedNextDivision = Math.max(stagedNextDivision, Math.addExact(Integer.parseInt(id.substring(9)), 1));
            } catch (RuntimeException ignored) { }
        }
        Map<ArmyRef, CoordinationPlan> stagedCoordination = new LinkedHashMap<>();
        if (hasCoordination && root.get("coordination") instanceof List<?> plans) for (Object item : plans) {
            if (!(item instanceof Map<?, ?> m)) throw new IllegalArgumentException("Invalid coordination plan");
            WorldId savedWorld = WorldId.parse(string(m.get("worldId")));
            if (currentWorld != null && !currentWorld.equals(savedWorld))
                throw new IllegalStateException("Coordination plan belongs to another WorldId");
            ArmyRef ref = new ArmyRef(savedWorld, string(m.get("mapId")), integer(m.get("army"), 0));
            if (!stagedArmies.containsKey(ref)) continue;
            CoordinationPlan plan = new CoordinationPlan();
            plan.threatX = decimal(m.get("threatX"), 0);
            plan.threatZ = decimal(m.get("threatZ"), 0);
            plan.generation = Math.max(1L, longValue(m.get("generation"), 1L));
            plan.reserveActivated = Boolean.TRUE.equals(m.get("reserveActivated"));
            if (m.get("tasks") instanceof List<?> tasks) for (Object raw : tasks) {
                if (!(raw instanceof Map<?, ?> t)) continue;
                String squadId = string(t.get("squad")), role = string(t.get("role"));
                if (squadId.isBlank() || !(role.equals("HOLD") || role.equals("FLANK") || role.equals("RESERVE"))
                        || plan.tasks.containsKey(squadId)) continue;
                plan.tasks.put(squadId, new CoordinationTask(squadId, role, string(t.get("echelon")),
                        string(t.get("parent")), integer(t.get("side"), 1), string(t.get("status")),
                        string(t.get("reason")), decimal(t.get("x"), 0), decimal(t.get("z"), 0),
                        decimal(t.get("threatX"), plan.threatX), decimal(t.get("threatZ"), plan.threatZ),
                        Math.max(1L, longValue(t.get("generation"), plan.generation)),
                        Math.max(0L, longValue(t.get("orderGeneration"), 0L)),
                        Math.max(0, Math.min(1, integer(t.get("flankRetries"), 0)))));
            }
            if (!plan.tasks.isEmpty()) stagedCoordination.put(ref, plan);
        }
        if (root.get("nextCorps") instanceof Number n) stagedNextCorps = Math.max(stagedNextCorps, n.intValue());
        if (root.get("nextDivision") instanceof Number n) stagedNextDivision = Math.max(stagedNextDivision, n.intValue());

        Set<String> seen = new HashSet<>();
        for (Corps value : stagedCorps.values()) value.squadIds.removeIf(id -> !seen.add(id));
        Set<String> divisionSeen = new HashSet<>();
        for (Division value : stagedDivisions.values()) value.squadIds.removeIf(id -> !divisionSeen.add(id));
        armies.clear();
        armies.putAll(stagedArmies);
        corps.clear();
        corps.putAll(stagedCorps);
        divisions.clear();
        divisions.putAll(stagedDivisions);
        coordinationPlans.clear();
        coordinationPlans.putAll(stagedCoordination);
        nextCorps = Math.max(1, stagedNextCorps);
        nextDivision = Math.max(1, stagedNextDivision);
    }

    private ArmyNode requireArmy(ArmyRef ref) {
        ArmyNode army = armies.get(ref);
        if (army == null) throw new IllegalArgumentException("No strategic army " + (ref == null ? "<null>" : ref.stableKey()));
        return army;
    }

    private static ArmyRef legacyRef(int id) {
        if (id <= 0) throw new IllegalArgumentException("army id must be positive");
        return new ArmyRef(WorldId.parse("00000000-0000-0000-0000-000000000000"), "legacy-map", id);
    }

    private static boolean validCharacterId(String id) { return id.isEmpty() || id.length() <= 64 && id.matches("[A-Za-z0-9_.:-]+"); }
    private static String safe(String value, String fallback) { return value == null || value.isBlank() ? fallback : value.trim(); }
    private static boolean blank(String value) { return value == null || value.isBlank(); }
    private static String string(Object value) { return value instanceof String s ? s : ""; }
    private static int integer(Object value, int fallback) { return value instanceof Number n ? n.intValue() : fallback; }
    private static long longValue(Object value, long fallback) {
        return value instanceof Number n ? n.longValue() : fallback;
    }
    private static double decimal(Object value, double fallback) {
        return value instanceof Number n && Double.isFinite(n.doubleValue()) ? n.doubleValue() : fallback;
    }
}
