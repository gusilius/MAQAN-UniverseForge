package dev.worldforge.troops;

import dev.worldforge.mod.Json;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/**
 * Durable outbox for military Character deaths.
 *
 * Pending rows are retried until the canonical Character estate is persisted. Completed
 * rows are retained as terminal tombstones: an entity UUID that vanished from LIVE after
 * a successful death must never be mistaken for an unloaded or missing living soldier.
 */
public final class MilitaryDeathLedger {
    public record Pending(String characterGlobalId, String troopEntityId, int year, String cause) {
        public Pending {
            characterGlobalId = uuid(characterGlobalId, "Character UUID");
            troopEntityId = uuid(troopEntityId, "troop entity UUID");
            if (year < 1) throw new IllegalArgumentException("death year must be positive");
            if (cause == null || cause.isBlank() || cause.length() > 96)
                throw new IllegalArgumentException("death cause is required and must be at most 96 characters");
            cause = cause.trim();
        }
    }

    private final Map<String, Pending> pending = new LinkedHashMap<>();
    private final Map<String, Pending> completedByEntity = new LinkedHashMap<>();

    public synchronized boolean stage(Pending value) {
        if (value == null) throw new IllegalArgumentException("pending death is required");
        Pending existing = pending.get(value.characterGlobalId());
        if (existing != null) {
            if (!existing.equals(value))
                throw new IllegalStateException("death idempotency collision for Character " + value.characterGlobalId());
            return false;
        }
        Pending terminal = completedByEntity.get(value.troopEntityId());
        if (terminal != null) {
            if (terminal.equals(value)) return false;
            throw new IllegalStateException("troop entity already has a completed death receipt: " + value.troopEntityId());
        }
        for (Pending completed : completedByEntity.values()) {
            if (completed.characterGlobalId().equals(value.characterGlobalId()))
                throw new IllegalStateException("Character already has a completed military death receipt: "
                        + value.characterGlobalId());
        }
        for (Pending entry : pending.values()) {
            if (entry.troopEntityId().equals(value.troopEntityId()))
                throw new IllegalStateException("troop entity already has a pending Character death");
        }
        pending.put(value.characterGlobalId(), value);
        return true;
    }

    public synchronized Pending get(String characterGlobalId) {
        return pending.get(characterGlobalId);
    }

    /** Reopens a tombstone only when the caller rolls back a failed snapshot acknowledgement. */
    public synchronized boolean reopen(Pending value) {
        if (value == null || pending.containsKey(value.characterGlobalId())) return false;
        Pending terminal = completedByEntity.get(value.troopEntityId());
        if (!value.equals(terminal)) return false;
        completedByEntity.remove(value.troopEntityId());
        pending.put(value.characterGlobalId(), value);
        return true;
    }

    /** True for a terminal death receipt, including after the Character outbox was acknowledged. */
    public synchronized boolean hasCompletedEntity(String troopEntityId) {
        return completedByEntity.containsKey(troopEntityId);
    }

    public synchronized Pending completedEntity(String troopEntityId) {
        return completedByEntity.get(troopEntityId);
    }

    /** Moves a pending outbox row to a durable terminal tombstone. */
    public synchronized boolean complete(String characterGlobalId) {
        Pending value = pending.get(characterGlobalId);
        if (value == null) return false;
        Pending previous = completedByEntity.putIfAbsent(value.troopEntityId(), value);
        if (previous != null && !previous.equals(value))
            throw new IllegalStateException("completed death tombstone collision for troop " + value.troopEntityId());
        pending.remove(characterGlobalId, value);
        return true;
    }

    public synchronized List<Pending> pending() {
        return List.copyOf(pending.values());
    }

    public synchronized List<Pending> completed() {
        return List.copyOf(completedByEntity.values());
    }

    public synchronized int size() {
        return pending.size();
    }

    public synchronized int completedSize() {
        return completedByEntity.size();
    }

    public synchronized void clear() {
        pending.clear();
        completedByEntity.clear();
    }

    public synchronized String toJson() {
        List<Object> pendingRows = rows(pending.values());
        List<Object> completedRows = rows(completedByEntity.values());
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "wf-military-death-outbox/2");
        root.put("pending", pendingRows);
        root.put("completed", completedRows);
        return Json.write(root);
    }

    private static List<Object> rows(Iterable<Pending> values) {
        List<Object> records = new ArrayList<>();
        for (Pending value : values) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("character", value.characterGlobalId());
            row.put("entity", value.troopEntityId());
            row.put("year", value.year());
            row.put("cause", value.cause());
            records.add(row);
        }
        return records;
    }

    /** Reads legacy v1 pending-only snapshots and v2 snapshots with terminal tombstones. */
    public synchronized void fromJson(String json) {
        Object parsed = Json.parse(json == null ? "" : json);
        if (!(parsed instanceof Map<?, ?> root))
            throw new IllegalArgumentException("Invalid military death outbox format");
        Object format = root.get("format");
        boolean legacy = "wf-military-death-outbox/1".equals(format);
        if (!legacy && !"wf-military-death-outbox/2".equals(format))
            throw new IllegalArgumentException("Invalid military death outbox format");
        if (!(root.get("pending") instanceof List<?> pendingRows))
            throw new IllegalArgumentException("Military death pending rows are missing");
        List<?> completedRows;
        if (legacy) completedRows = List.of();
        else if (root.get("completed") instanceof List<?> rows) completedRows = rows;
        else throw new IllegalArgumentException("Military death completed tombstones are missing");

        Map<String, Pending> restoredPending = new LinkedHashMap<>();
        Map<String, Pending> restoredCompleted = new LinkedHashMap<>();
        Set<String> entityIds = new HashSet<>();
        Set<String> characterIds = new HashSet<>();
        readRows(pendingRows, restoredPending, entityIds, characterIds, "pending");
        readRows(completedRows, restoredCompleted, entityIds, characterIds, "completed");
        pending.clear();
        pending.putAll(restoredPending);
        completedByEntity.clear();
        completedByEntity.putAll(restoredCompleted);
    }

    private static void readRows(List<?> rows, Map<String, Pending> target,
                                 Set<String> entityIds, Set<String> characterIds, String state) {
        for (Object item : rows) {
            if (!(item instanceof Map<?, ?> row))
                throw new IllegalArgumentException("Invalid " + state + " military death row");
            String character = string(row.get("character"), "Character UUID");
            String entity = string(row.get("entity"), "troop entity UUID");
            if (!(row.get("year") instanceof Number year))
                throw new IllegalArgumentException("Military death year is not numeric");
            String cause = string(row.get("cause"), "death cause");
            Pending value = new Pending(character, entity, year.intValue(), cause);
            if (!entityIds.add(value.troopEntityId()))
                throw new IllegalArgumentException("Duplicate pending/completed troop entity death: " + entity);
            if (!characterIds.add(value.characterGlobalId()))
                throw new IllegalArgumentException("Duplicate pending/completed Character death: " + character);
            String key = state.equals("pending") ? value.characterGlobalId() : value.troopEntityId();
            if (target.putIfAbsent(key, value) != null)
                throw new IllegalArgumentException("Duplicate " + state + " Character death: " + character);
        }
    }

    private static String string(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank())
            throw new IllegalArgumentException(field + " is required");
        return text;
    }

    private static String uuid(String value, String field) {
        if (value == null || value.isBlank()) throw new IllegalArgumentException(field + " is required");
        UUID parsed;
        try { parsed = UUID.fromString(value); }
        catch (IllegalArgumentException error) { throw new IllegalArgumentException("Invalid " + field, error); }
        String canonical = parsed.toString();
        if (!canonical.equalsIgnoreCase(value.trim()))
            throw new IllegalArgumentException("Non-canonical " + field);
        return canonical;
    }
}
