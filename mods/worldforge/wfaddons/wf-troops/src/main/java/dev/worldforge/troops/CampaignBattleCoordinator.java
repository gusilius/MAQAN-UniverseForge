package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;

import java.util.*;

/**
 * Owns strategic encounter offers until an explicit player decision is made.
 * It deliberately does not launch a physical battle or calculate casualties.
 */
public final class CampaignBattleCoordinator {
    private final Map<String, ArmyEngine.TacticalEncounter> encounters = new LinkedHashMap<>();
    private final Map<String, CampaignBattleDecision> decisions = new LinkedHashMap<>();

    /**
     * Registers an encounter once. Repeated strategic ticks refresh the immutable snapshot
     * only while the decision remains pending; a changed snapshot under the same ID is rejected.
     */
    public synchronized CampaignBattleDecision offer(ArmyEngine.TacticalEncounter encounter) {
        Objects.requireNonNull(encounter, "encounter");
        CampaignBattleDecision existing = decisions.get(encounter.id());
        if (existing != null) {
            ArmyEngine.TacticalEncounter prior = encounters.get(encounter.id());
            if (!sameSnapshot(prior, encounter))
                throw new IllegalStateException("campaign encounter snapshot changed while awaiting player choice: "
                        + encounter.id());
            return existing;
        }
        // ArmyEngine's encounter ID contains the campaign day. A paused unresolved
        // confrontation must not generate a new offer every strategic day.
        for (Map.Entry<String, ArmyEngine.TacticalEncounter> pending : encounters.entrySet()) {
            CampaignBattleDecision decision = decisions.get(pending.getKey());
            ArmyEngine.TacticalEncounter prior = pending.getValue();
            if (decision != null && !decision.completed() && sameConfrontation(prior, encounter))
                return decision;
        }
        String initiator = encounter.defenderA()
                ? encounter.sideBRealms().values().stream().sorted().findFirst().orElseThrow()
                : encounter.sideARealms().values().stream().sorted().findFirst().orElseThrow();
        String defender = encounter.defenderA()
                ? encounter.sideARealms().values().stream().sorted().findFirst().orElseThrow()
                : encounter.sideBRealms().values().stream().sorted().findFirst().orElseThrow();
        CampaignBattleDecision decision = new CampaignBattleDecision(encounter.id(), initiator, defender);
        encounters.put(encounter.id(), encounter);
        decisions.put(encounter.id(), decision);
        return decision;
    }

    public synchronized CampaignBattleDecision choose(String encounterId, CampaignBattleDecision.Choice choice) {
        CampaignBattleDecision decision = decisions.get(encounterId);
        if (decision == null) throw new IllegalArgumentException("unknown or expired campaign encounter: " + encounterId);
        decision.choose(choice);
        return decision;
    }

    public synchronized ArmyEngine.TacticalEncounter encounter(String encounterId) {
        return encounters.get(encounterId);
    }

    public synchronized CampaignBattleDecision decision(String encounterId) {
        return decisions.get(encounterId);
    }

    public synchronized List<CampaignBattleDecision> pending() {
        return decisions.values().stream().filter(CampaignBattleDecision::pending).toList();
    }

    /** All encounters that have not yet been durably completed, including retryable choices. */
    public synchronized List<CampaignBattleDecision> active() {
        return decisions.values().stream().filter(decision -> !decision.completed()).toList();
    }

    public synchronized void complete(String encounterId) {
        CampaignBattleDecision decision = decisions.get(encounterId);
        if (decision == null || decision.choice() == null)
            throw new IllegalStateException("only a decided campaign encounter can be completed");
        decision.complete();
    }

    /** Remove only after the completed marker itself has been durably saved. */
    public synchronized int purgeCompleted() {
        List<String> completed = decisions.entrySet().stream()
                .filter(entry -> entry.getValue().completed()).map(Map.Entry::getKey).toList();
        for (String id : completed) {
            decisions.remove(id);
            encounters.remove(id);
        }
        return completed.size();
    }

    /** Stable JSON snapshot for world-save persistence; no entity is inferred alive from this ledger. */
    public synchronized String toJson() {
        List<Object> rows = new ArrayList<>();
        for (Map.Entry<String, ArmyEngine.TacticalEncounter> entry : encounters.entrySet()) {
            ArmyEngine.TacticalEncounter e = entry.getValue();
            CampaignBattleDecision d = decisions.get(entry.getKey());
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", e.id()); row.put("day", e.day()); row.put("location", e.location());
            row.put("war", e.warId()); row.put("sideA", e.sideAArmyIds()); row.put("sideB", e.sideBArmyIds());
            row.put("rosterA", encodeRosters(e.sideARosters())); row.put("rosterB", encodeRosters(e.sideBRosters()));
            row.put("realmsA", encodeRealmMap(e.sideARealms())); row.put("realmsB", encodeRealmMap(e.sideBRealms()));
            row.put("defenderA", e.defenderA()); row.put("centerX", e.centerX()); row.put("centerZ", e.centerZ());
            row.put("initiator", d.initiatorRealm()); row.put("defender", d.defenderRealm());
            row.put("choice", d.choice() == null ? "" : d.choice().name());
            row.put("completed", d.completed());
            rows.add(row);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1); root.put("encounters", rows);
        return dev.worldforge.mod.Json.write(root);
    }

    /** Restores decisions and immutable encounter snapshots; physical sessions must revalidate all entities. */
    @SuppressWarnings("unchecked")
    public synchronized void fromJson(String json) {
        Object parsed = dev.worldforge.mod.Json.parse(Objects.requireNonNull(json, "json"));
        if (!(parsed instanceof Map<?, ?> root) || number(root.get("version")) != 1
                || !(root.get("encounters") instanceof List<?> rows))
            throw new IllegalArgumentException("invalid campaign battle coordinator snapshot");
        Map<String, ArmyEngine.TacticalEncounter> restoredEncounters = new LinkedHashMap<>();
        Map<String, CampaignBattleDecision> restoredDecisions = new LinkedHashMap<>();
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row)) throw new IllegalArgumentException("invalid campaign encounter row");
            String id = string(row.get("id"));
            ArmyEngine.TacticalEncounter e = new ArmyEngine.TacticalEncounter(id, longNumber(row.get("day")),
                    (int) number(row.get("location")), string(row.get("war")),
                    intList(row.get("sideA")), intList(row.get("sideB")),
                    decodeRosters(row.get("rosterA")), decodeRosters(row.get("rosterB")),
                    stringMap(row.get("realmsA")), stringMap(row.get("realmsB")),
                    Boolean.TRUE.equals(row.get("defenderA")), decimal(row.get("centerX")), decimal(row.get("centerZ")));
            CampaignBattleDecision d = new CampaignBattleDecision(id, string(row.get("initiator")), string(row.get("defender")));
            String choice = string(row.get("choice"));
            if (!choice.isBlank()) d.choose(CampaignBattleDecision.Choice.valueOf(choice));
            if (Boolean.TRUE.equals(row.get("completed"))) d.complete();
            if (restoredEncounters.putIfAbsent(id, e) != null || restoredDecisions.putIfAbsent(id, d) != null)
                throw new IllegalArgumentException("duplicate campaign encounter in snapshot: " + id);
        }
        encounters.clear(); encounters.putAll(restoredEncounters);
        decisions.clear(); decisions.putAll(restoredDecisions);
    }

    private static Map<String, Object> encodeRealmMap(Map<Integer, String> source) {
        Map<String, Object> result = new TreeMap<>();
        source.forEach((id, realm) -> result.put(Integer.toString(id), realm));
        return result;
    }
    private static Map<String, Object> encodeRosters(Map<Integer, Map<String, Integer>> source) {
        Map<String, Object> result = new TreeMap<>();
        source.forEach((id, roster) -> result.put(Integer.toString(id), roster));
        return result;
    }
    private static Map<Integer, Map<String, Integer>> decodeRosters(Object value) {
        if (!(value instanceof Map<?, ?> source)) throw new IllegalArgumentException("invalid campaign rosters");
        Map<Integer, Map<String, Integer>> result = new TreeMap<>();
        source.forEach((key, rosterValue) -> {
            if (!(rosterValue instanceof Map<?, ?> roster)) throw new IllegalArgumentException("invalid campaign roster");
            Map<String, Integer> counts = new TreeMap<>();
            roster.forEach((unit, count) -> counts.put(string(unit), (int) number(count)));
            result.put(Integer.parseInt(string(key)), counts);
        });
        return result;
    }
    private static Map<Integer, String> stringMap(Object value) {
        if (!(value instanceof Map<?, ?> source)) throw new IllegalArgumentException("invalid campaign realm map");
        Map<Integer, String> result = new TreeMap<>();
        source.forEach((key, item) -> result.put(Integer.parseInt(string(key)), string(item)));
        return result;
    }
    private static List<Integer> intList(Object value) {
        if (!(value instanceof List<?> source)) throw new IllegalArgumentException("invalid campaign army IDs");
        return source.stream().map(v -> (int) number(v)).toList();
    }
    private static String string(Object value) {
        if (!(value instanceof String s)) throw new IllegalArgumentException("invalid campaign snapshot string");
        return s;
    }
    private static double number(Object value) {
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()))
            throw new IllegalArgumentException("invalid campaign snapshot number");
        return n.doubleValue();
    }
    private static long longNumber(Object value) {
        double n = number(value);
        if (n != Math.rint(n) || n < 0 || n > Long.MAX_VALUE)
            throw new IllegalArgumentException("invalid campaign snapshot integer");
        return (long) n;
    }
    private static double decimal(Object value) { return number(value); }

    public synchronized void clear() {
        encounters.clear();
        decisions.clear();
    }

    private static boolean sameConfrontation(ArmyEngine.TacticalEncounter a, ArmyEngine.TacticalEncounter b) {
        return a != null && b != null && a.location() == b.location() && a.warId().equals(b.warId())
                && a.sideAArmyIds().equals(b.sideAArmyIds()) && a.sideBArmyIds().equals(b.sideBArmyIds())
                && a.sideARealms().equals(b.sideARealms()) && a.sideBRealms().equals(b.sideBRealms());
    }

    private static boolean sameSnapshot(ArmyEngine.TacticalEncounter a, ArmyEngine.TacticalEncounter b) {
        return a != null && a.id().equals(b.id()) && a.day() == b.day() && a.location() == b.location()
                && a.warId().equals(b.warId()) && a.sideAArmyIds().equals(b.sideAArmyIds())
                && a.sideBArmyIds().equals(b.sideBArmyIds()) && a.sideARosters().equals(b.sideARosters())
                && a.sideBRosters().equals(b.sideBRosters()) && a.sideARealms().equals(b.sideARealms())
                && a.sideBRealms().equals(b.sideBRealms()) && a.defenderA() == b.defenderA()
                && Double.compare(a.centerX(), b.centerX()) == 0 && Double.compare(a.centerZ(), b.centerZ()) == 0;
    }
}
