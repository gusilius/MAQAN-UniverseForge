package dev.worldforge.troops;

import dev.worldforge.mod.Json;

import java.util.*;

/**
 * Durable training orders for existing settlement residents.
 * This ledger stores reservations and identity claims only; the settlement stock
 * and CharacterAuthority remain the authorities for payment and person ownership.
 */
public final class RecruitmentQueue {
    public enum Phase { PAYMENT_PENDING, RESERVED, TRAINING, READY, SPAWNING, COMMITTED, REFUND_PENDING, CANCELLED, BLOCKED_CANDIDATE, BLOCKED_INSTRUCTOR }
    public enum ProductKind { RESIDENT_TROOP, ENTITY_TYPE }

    public record Order(String id, String buildingId, String ownerId, String unitId,
                        String candidateCharacterId, String instructorCharacterId,
                        Map<String, Integer> reservedResources, int reservedGold,
                        int progressTicks, int requiredTicks, Phase phase,
                        ProductKind productKind, String entityTypeId, String productionProfileId) {
        public Order(String id, String buildingId, String ownerId, String unitId,
                     String candidateCharacterId, String instructorCharacterId,
                     Map<String, Integer> reservedResources, int reservedGold,
                     int progressTicks, int requiredTicks, Phase phase) {
            this(id, buildingId, ownerId, unitId, candidateCharacterId, instructorCharacterId,
                    reservedResources, reservedGold, progressTicks, requiredTicks, phase,
                    ProductKind.RESIDENT_TROOP, "", "");
        }

        public static Order entityProduction(String id, String buildingId, String ownerId, String productId,
                                             String entityTypeId, String profileId, String instructorCharacterId,
                                             Map<String, Integer> resources, int gold, int requiredTicks, Phase phase) {
            return new Order(id, buildingId, ownerId, productId, "", instructorCharacterId,
                    resources, gold, 0, requiredTicks, phase, ProductKind.ENTITY_TYPE, entityTypeId, profileId);
        }
        public Order {
            id = uuid(id, "order UUID");
            buildingId = token(buildingId, "building ID");
            ownerId = required(ownerId, "owner ID", 128);
            unitId = token(unitId, "unit ID");
            productKind = Objects.requireNonNull(productKind, "recruitment product kind");
            candidateCharacterId = candidateCharacterId == null ? "" : candidateCharacterId.trim();
            if (productKind == ProductKind.RESIDENT_TROOP) {
                candidateCharacterId = uuid(candidateCharacterId, "candidate Character UUID");
                entityTypeId = "";
                productionProfileId = "";
            } else {
                if (!candidateCharacterId.isEmpty())
                    throw new IllegalArgumentException("entity production cannot reserve a resident candidate");
                entityTypeId = required(entityTypeId, "entity type ID", 256);
                if (!entityTypeId.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                    throw new IllegalArgumentException("invalid Forge entity type ID");
                productionProfileId = token(productionProfileId, "production profile ID");
            }
            instructorCharacterId = uuid(instructorCharacterId, "instructor Character UUID");
            if (!candidateCharacterId.isEmpty() && candidateCharacterId.equals(instructorCharacterId))
                throw new IllegalArgumentException("candidate cannot be their own instructor");
            reservedResources = positiveMap(reservedResources);
            if (reservedGold < 0 || progressTicks < 0 || requiredTicks <= 0 || progressTicks > requiredTicks)
                throw new IllegalArgumentException("invalid recruitment cost or training progress");
            if (phase == null) throw new IllegalArgumentException("recruitment phase is required");
            if (phase == Phase.READY && progressTicks != requiredTicks)
                throw new IllegalArgumentException("ready order must have completed training");
            if (phase == Phase.TRAINING && progressTicks >= requiredTicks)
                throw new IllegalArgumentException("completed training must be READY");
        }

        public boolean holdsCandidate() {
            return !candidateCharacterId.isEmpty() && (phase == Phase.PAYMENT_PENDING || phase == Phase.RESERVED
                    || phase == Phase.TRAINING || phase == Phase.READY
                    || phase == Phase.BLOCKED_INSTRUCTOR || phase == Phase.SPAWNING);
        }

        public boolean terminal() {
            return phase == Phase.COMMITTED || phase == Phase.CANCELLED || phase == Phase.BLOCKED_CANDIDATE;
        }

        Order withProgress(int next) {
            Phase nextPhase = next >= requiredTicks ? Phase.READY : Phase.TRAINING;
            return copy(next, nextPhase);
        }

        Order withPhase(Phase next) { return copy(progressTicks, next); }

        private Order copy(int progress, Phase next) {
            return new Order(id, buildingId, ownerId, unitId, candidateCharacterId, instructorCharacterId,
                    reservedResources, reservedGold, progress, requiredTicks, next,
                    productKind, entityTypeId, productionProfileId);
        }
    }

    public record SpawnLocation(String dimension, int x, int y, int z) {
        public SpawnLocation {
            dimension = required(dimension, "spawn dimension", 256);
            if (!dimension.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                throw new IllegalArgumentException("invalid spawn dimension");
        }
    }

    public record SpawnContext(String realm, String armyWorldId, String armyMapId, int armyId) {
        public SpawnContext {
            realm = realm == null ? "" : realm.trim();
            if (realm.length() > 256) throw new IllegalArgumentException("spawn realm is too long");
            armyWorldId = armyWorldId == null ? "" : armyWorldId.trim();
            armyMapId = armyMapId == null ? "" : armyMapId.trim();
            boolean hasArmy = !armyWorldId.isEmpty() || !armyMapId.isEmpty() || armyId != 0;
            if (hasArmy) {
                dev.worldforge.mod.identity.WorldId.parse(armyWorldId);
                if (armyMapId.isEmpty() || armyMapId.length() > 256 || armyId <= 0)
                    throw new IllegalArgumentException("incomplete strategic army context");
            }
        }
        public boolean hasArmy() { return !armyWorldId.isEmpty(); }
    }

    public static final int MAX_ORDERS = 20_000;
    private final Map<String, Order> orders = new LinkedHashMap<>();
    /** Immutable physical-entity UUID receipt, retained after commit for crash-safe replay. */
    private final Map<String, String> spawnEntityIds = new LinkedHashMap<>();
    /** Exact world position staged atomically with the physical UUID before entity creation. */
    private final Map<String, SpawnLocation> spawnLocations = new LinkedHashMap<>();
    /** Realm and existing strategic army assignment captured before the first physical write. */
    private final Map<String, SpawnContext> spawnContexts = new LinkedHashMap<>();

    /** Returns false for an exact replay; rejects reused IDs and duplicate active candidates. */
    public synchronized boolean enqueue(Order order) {
        Objects.requireNonNull(order, "order");
        Order old = orders.get(order.id());
        if (old != null) {
            if (!old.equals(order)) throw new IllegalStateException("recruitment order ID reused with different payload");
            return false;
        }
        if (orders.size() >= MAX_ORDERS) throw new IllegalStateException("recruitment queue capacity reached");
        if (order.phase() != Phase.RESERVED && order.phase() != Phase.PAYMENT_PENDING)
            throw new IllegalArgumentException("new order must be PAYMENT_PENDING or RESERVED");
        if (!order.candidateCharacterId().isEmpty() && candidateReserved(order.candidateCharacterId()))
            throw new IllegalStateException("candidate Character is already reserved by another recruitment order");
        orders.put(order.id(), order);
        return true;
    }

    /** Clears world-scoped runtime state before a different save is loaded. */
    public synchronized void clear() { orders.clear(); spawnEntityIds.clear(); spawnLocations.clear(); spawnContexts.clear(); }

    public synchronized Order get(String id) { return orders.get(id); }
    public synchronized List<Order> orders() { return List.copyOf(orders.values()); }
    public synchronized List<Order> activeForBuilding(String buildingId) {
        return orders.values().stream().filter(o -> o.buildingId().equals(buildingId) && !o.terminal()).toList();
    }

    /** A profile cannot be mutated while a paid or in-flight entity order still depends on it. */
    public synchronized boolean hasActiveEntityProductOrders(String profileId) {
        if (profileId == null || profileId.isBlank()) return false;
        return orders.values().stream().anyMatch(order ->
                order.productKind() == ProductKind.ENTITY_TYPE
                        && profileId.equals(order.productionProfileId()) && !order.terminal());
    }
    public synchronized boolean candidateReserved(String characterId) {
        return characterId != null && !characterId.isBlank() && orders.values().stream()
                .anyMatch(o -> o.candidateCharacterId().equals(characterId) && o.holdsCandidate());
    }

    /** Payment is a separate durable phase: a restart can replay the same Treasury receipt safely. */
    public synchronized boolean markPaid(String id) {
        Order order = orders.get(id);
        if (order == null || order.phase() != Phase.PAYMENT_PENDING) return false;
        orders.put(id, order.withPhase(Phase.RESERVED));
        return true;
    }

    public synchronized boolean begin(String id) {
        Order order = orders.get(id);
        if (order == null || order.phase() != Phase.RESERVED) return false;
        orders.put(id, order.withPhase(Phase.TRAINING));
        return true;
    }

    /** Progress is monotonic and capped; duplicate tick/replay cannot over-train an order. */
    public synchronized boolean advance(String id, int workTicks) {
        if (workTicks <= 0) return false;
        Order order = orders.get(id);
        if (order == null || order.phase() != Phase.TRAINING) return false;
        int next = (int) Math.min((long) order.requiredTicks(), (long) order.progressTicks() + workTicks);
        if (next == order.progressTicks()) return false;
        orders.put(id, order.withProgress(next));
        return true;
    }

    public synchronized boolean cancel(String id) {
        Order order = orders.get(id);
        // Once a physical entity UUID has been staged, cancellation could release the
        // resident while a spawned body is waiting for its Character binding to recover.
        // PAYMENT_PENDING is deliberately non-cancellable: the treasury debit may
        // already have committed while the queue's PAID snapshot did not. Resolve/replay
        // that same idempotent debit first; the next maintenance pass can then refund it.
        if (order == null || order.terminal() || order.phase() == Phase.PAYMENT_PENDING
                || order.phase() == Phase.REFUND_PENDING || order.phase() == Phase.SPAWNING
                || order.phase() == Phase.COMMITTED) return false;
        orders.put(id, order.withPhase(Phase.REFUND_PENDING));
        return true;
    }

    /** Completes a one-time treasury refund after its ledger receipt and settlement snapshot persist. */
    public synchronized boolean completeRefund(String id) {
        Order order = orders.get(id);
        if (order == null || order.phase() != Phase.REFUND_PENDING) return false;
        orders.put(id, order.withPhase(Phase.CANCELLED));
        return true;
    }

    public synchronized int cancelForDeadCandidate(String characterId) {
        int changed = 0;
        for (Order order : new ArrayList<>(orders.values())) {
            if (!order.candidateCharacterId().equals(characterId) || order.terminal()
                    || order.phase() == Phase.PAYMENT_PENDING || order.phase() == Phase.REFUND_PENDING
                    || order.phase() == Phase.SPAWNING || order.phase() == Phase.COMMITTED) continue;
            // A pending debit must be replayed before candidate death can release its
            // reservation; otherwise a crash between Treasury and queue snapshots leaks payment.
            orders.put(order.id(), order.withPhase(Phase.REFUND_PENDING));
            changed++;
        }
        return changed;
    }

    public synchronized int blockForDeadInstructor(String characterId) {
        return transitionMatching(o -> o.instructorCharacterId().equals(characterId)
                && (o.phase() == Phase.RESERVED || o.phase() == Phase.TRAINING), Phase.BLOCKED_INSTRUCTOR);
    }

    /** Blocks only the affected order when its assigned instructor is no longer available at its building. */
    public synchronized boolean blockOrderForUnavailableInstructor(String id) {
        Order order = orders.get(id);
        if (order == null || (order.phase() != Phase.RESERVED && order.phase() != Phase.TRAINING)) return false;
        orders.put(id, order.withPhase(Phase.BLOCKED_INSTRUCTOR));
        return true;
    }

    public synchronized boolean replaceInstructor(String id, String replacementCharacterId) {
        Order order = orders.get(id);
        if (order == null || order.phase() != Phase.BLOCKED_INSTRUCTOR) return false;
        String replacement = uuid(replacementCharacterId, "replacement instructor UUID");
        if (replacement.equals(order.candidateCharacterId())) throw new IllegalArgumentException("candidate cannot instruct itself");
        orders.put(id, new Order(order.id(), order.buildingId(), order.ownerId(), order.unitId(),
                order.candidateCharacterId(), replacement, order.reservedResources(), order.reservedGold(),
                order.progressTicks(), order.requiredTicks(), Phase.TRAINING,
                order.productKind(), order.entityTypeId(), order.productionProfileId()));
        return true;
    }

    /**
     * Stages the immutable physical entity UUID before spawning. Replays must use the same
     * UUID; callers persist this transition before addFreshEntity so a restart can discover
     * the body instead of creating a duplicate.
     */
    public synchronized boolean stageSpawn(String id, String entityUuid,
                                             String dimension, int x, int y, int z,
                                             String realm, ArmyRef armyRef) {
        Order order = orders.get(id);
        if (order == null) return false;
        String canonical = uuid(entityUuid, "physical troop UUID");
        SpawnLocation location = new SpawnLocation(dimension, x, y, z);
        SpawnContext context = new SpawnContext(realm,
                armyRef == null ? "" : armyRef.worldId().toString(),
                armyRef == null ? "" : armyRef.mapId(),
                armyRef == null ? 0 : armyRef.armyId());
        String previous = spawnEntityIds.get(id);
        if (previous != null) return previous.equals(canonical)
                && location.equals(spawnLocations.get(id))
                && context.equals(spawnContexts.get(id)) && order.phase() == Phase.SPAWNING;
        if (order.phase() != Phase.READY) return false;
        spawnEntityIds.put(id, canonical);
        spawnLocations.put(id, location);
        spawnContexts.put(id, context);
        orders.put(id, order.withPhase(Phase.SPAWNING));
        return true;
    }

    /** Backward-compatible queue-only location staging without an army assignment. */
    @Deprecated
    public synchronized boolean stageSpawn(String id, String entityUuid,
                                             String dimension, int x, int y, int z) {
        return stageSpawn(id, entityUuid, dimension, x, y, z, "", null);
    }

    /** Legacy queue-only transition; physical finalization must use the location-aware overload. */
    @Deprecated
    public synchronized boolean stageSpawn(String id, String entityUuid) {
        Order order = orders.get(id);
        if (order == null || order.phase() != Phase.READY) return false;
        spawnEntityIds.put(id, uuid(entityUuid, "physical troop UUID"));
        orders.put(id, order.withPhase(Phase.SPAWNING));
        return true;
    }

    public synchronized SpawnLocation spawnLocation(String id) { return spawnLocations.get(id); }
    public synchronized SpawnContext spawnContext(String id) { return spawnContexts.get(id); }

    /** Completes only the exact staged entity after its Character binding and troop snapshot persist. */
    public synchronized boolean completeSpawn(String id, String entityUuid) {
        Order order = orders.get(id);
        String expected = spawnEntityIds.get(id);
        if (order == null || expected == null || !expected.equals(entityUuid)
                || order.phase() != Phase.SPAWNING) return false;
        orders.put(id, order.withPhase(Phase.COMMITTED));
        return true;
    }

    public synchronized String spawnEntityId(String id) { return spawnEntityIds.get(id); }

    /** Legacy direct commit is deliberately disabled: physical completion requires a staged entity receipt. */
    @Deprecated
    public synchronized boolean commit(String id) { return false; }

    private int transitionMatching(java.util.function.Predicate<Order> predicate, Phase phase) {
        int changed = 0;
        for (Order order : new ArrayList<>(orders.values())) {
            if (predicate.test(order)) {
                orders.put(order.id(), order.withPhase(phase));
                changed++;
            }
        }
        return changed;
    }

    public synchronized String toJson() {
        List<Object> rows = new ArrayList<>();
        for (Order o : orders.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", o.id()); row.put("building", o.buildingId()); row.put("owner", o.ownerId());
            row.put("unit", o.unitId()); row.put("candidate", o.candidateCharacterId());
            row.put("instructor", o.instructorCharacterId()); row.put("resources", o.reservedResources());
            row.put("product_kind", o.productKind().name());
            row.put("entity_type", o.entityTypeId());
            row.put("production_profile", o.productionProfileId());
            row.put("gold", o.reservedGold()); row.put("progress", o.progressTicks());
            row.put("required", o.requiredTicks()); row.put("phase", o.phase().name());
            rows.add(row);
        }
        Map<String, Object> locations = new LinkedHashMap<>();
        spawnLocations.forEach((id, location) -> locations.put(id, Map.of(
                "dimension", location.dimension(), "x", location.x(), "y", location.y(), "z", location.z())));
        Map<String, Object> contexts = new LinkedHashMap<>();
        spawnContexts.forEach((id, context) -> contexts.put(id, Map.of(
                "realm", context.realm(), "army_world", context.armyWorldId(),
                "army_map", context.armyMapId(), "army_id", context.armyId())));
        return Json.write(Map.of("format", "wf-recruitment-queue/5", "orders", rows,
                "spawn_entity_ids", new LinkedHashMap<>(spawnEntityIds), "spawn_locations", locations,
                "spawn_contexts", contexts));
    }

    public synchronized void fromJson(String json) {
        Object parsed = Json.parse(json == null ? "" : json);
        if (!(parsed instanceof Map<?, ?> root))
            throw new IllegalArgumentException("Invalid recruitment queue format");
        Object format = root.get("format");
        boolean locationAwareFormat = "wf-recruitment-queue/3".equals(format)
                || "wf-recruitment-queue/4".equals(format) || "wf-recruitment-queue/5".equals(format);
        boolean contextAwareFormat = "wf-recruitment-queue/4".equals(format)
                || "wf-recruitment-queue/5".equals(format);
        boolean productAwareFormat = "wf-recruitment-queue/5".equals(format);
        if (!("wf-recruitment-queue/1".equals(format)
                || "wf-recruitment-queue/2".equals(format) || locationAwareFormat)
                || !(root.get("orders") instanceof List<?> rows) || rows.size() > MAX_ORDERS)
            throw new IllegalArgumentException("Invalid recruitment queue format");
        Map<String, Order> restored = new LinkedHashMap<>();
        Set<String> activeCandidates = new HashSet<>();
        for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row)) throw new IllegalArgumentException("Invalid recruitment order");
            String id = string(row, "id"), building = string(row, "building"), owner = string(row, "owner");
            String unit = string(row, "unit"), candidate = string(row, "candidate"), instructor = string(row, "instructor");
            int gold = integer(row, "gold"), progress = integer(row, "progress"), required = integer(row, "required");
            Phase phase;
            try { phase = Phase.valueOf(string(row, "phase")); }
            catch (RuntimeException invalid) { throw new IllegalArgumentException("Invalid recruitment phase", invalid); }
            ProductKind productKind = ProductKind.RESIDENT_TROOP;
            String entityTypeId = "", productionProfileId = "";
            if (productAwareFormat) {
                try { productKind = ProductKind.valueOf(string(row, "product_kind")); }
                catch (RuntimeException invalid) { throw new IllegalArgumentException("Invalid recruitment product kind", invalid); }
                entityTypeId = string(row, "entity_type");
                productionProfileId = string(row, "production_profile");
            }
            Order order = new Order(id, building, owner, unit, candidate, instructor,
                    integerMap(row.get("resources")), gold, progress, required, phase,
                    productKind, entityTypeId, productionProfileId);
            if (restored.putIfAbsent(id, order) != null) throw new IllegalArgumentException("Duplicate recruitment order " + id);
            if (order.holdsCandidate() && !activeCandidates.add(candidate))
                throw new IllegalArgumentException("Candidate reserved by multiple active recruitment orders: " + candidate);
        }
        Map<String, String> restoredSpawnIds = new LinkedHashMap<>();
        Object spawnRaw = root.get("spawn_entity_ids"); // absent in v1 snapshots
        if (spawnRaw != null) {
            if (!(spawnRaw instanceof Map<?, ?> spawnMap) || spawnMap.size() > MAX_ORDERS)
                throw new IllegalArgumentException("Invalid recruitment spawn receipts");
            spawnMap.forEach((key, value) -> {
                if (!(key instanceof String orderId) || !(value instanceof String entityId)
                        || !restored.containsKey(orderId))
                    throw new IllegalArgumentException("Invalid recruitment spawn receipt");
                Order order = restored.get(orderId);
                if (order.phase() != Phase.SPAWNING && order.phase() != Phase.COMMITTED)
                    throw new IllegalArgumentException("Spawn receipt on order outside spawning/committed phase");
                restoredSpawnIds.put(orderId, uuid(entityId, "physical troop UUID"));
            });
        }
        Map<String, SpawnLocation> restoredLocations = new LinkedHashMap<>();
        Object locationsRaw = root.get("spawn_locations");
        if (locationsRaw != null) {
            if (!(locationsRaw instanceof Map<?, ?> locationMap) || locationMap.size() > MAX_ORDERS)
                throw new IllegalArgumentException("Invalid recruitment spawn locations");
            locationMap.forEach((key, value) -> {
                if (!(key instanceof String orderId) || !(value instanceof Map<?, ?> row)
                        || !restoredSpawnIds.containsKey(orderId))
                    throw new IllegalArgumentException("Invalid recruitment spawn location");
                restoredLocations.put(orderId, new SpawnLocation(string(row, "dimension"),
                        signedInteger(row, "x"), signedInteger(row, "y"),
                        signedInteger(row, "z")));
            });
        }
        Map<String, SpawnContext> restoredContexts = new LinkedHashMap<>();
        Object contextsRaw = root.get("spawn_contexts");
        if (contextsRaw != null) {
            if (!(contextsRaw instanceof Map<?, ?> contextMap) || contextMap.size() > MAX_ORDERS)
                throw new IllegalArgumentException("Invalid recruitment spawn contexts");
            contextMap.forEach((key, value) -> {
                if (!(key instanceof String orderId) || !(value instanceof Map<?, ?> row)
                        || !restoredSpawnIds.containsKey(orderId) || !restoredLocations.containsKey(orderId))
                    throw new IllegalArgumentException("Invalid recruitment spawn context");
                restoredContexts.put(orderId, new SpawnContext(string(row, "realm"),
                        string(row, "army_world"), string(row, "army_map"), signedInteger(row, "army_id")));
            });
        }
        for (Order order : restored.values()) {
            if ((order.phase() == Phase.SPAWNING || order.phase() == Phase.COMMITTED)
                    && !restoredSpawnIds.containsKey(order.id()))
                throw new IllegalArgumentException("Missing physical troop receipt for " + order.id());
            if (locationAwareFormat && order.phase() == Phase.COMMITTED
                    && !restoredLocations.containsKey(order.id()))
                throw new IllegalArgumentException("Missing committed recruitment spawn location for " + order.id());
            if (contextAwareFormat && order.phase() == Phase.COMMITTED
                    && !restoredContexts.containsKey(order.id()))
                throw new IllegalArgumentException("Missing committed recruitment spawn context for " + order.id());
        }
        orders.clear();
        orders.putAll(restored);
        spawnEntityIds.clear();
        spawnEntityIds.putAll(restoredSpawnIds);
        spawnLocations.clear();
        spawnLocations.putAll(restoredLocations);
        spawnContexts.clear();
        spawnContexts.putAll(restoredContexts);
    }

    private static Map<String, Integer> positiveMap(Map<String, Integer> source) {
        if (source == null || source.size() > 64) throw new IllegalArgumentException("invalid reserved resources");
        TreeMap<String, Integer> result = new TreeMap<>();
        source.forEach((key, amount) -> {
            String clean = token(key, "resource ID");
            if (amount == null || amount <= 0) throw new IllegalArgumentException("resource reservation must be positive");
            result.put(clean, amount);
        });
        return Collections.unmodifiableMap(result);
    }

    private static Map<String, Integer> integerMap(Object value) {
        if (!(value instanceof Map<?, ?> raw)) throw new IllegalArgumentException("resources must be an object");
        Map<String, Integer> result = new LinkedHashMap<>();
        raw.forEach((key, amount) -> {
            if (!(key instanceof String name) || !(amount instanceof Number number)
                    || number.doubleValue() != Math.rint(number.doubleValue())
                    || number.intValue() <= 0) throw new IllegalArgumentException("invalid resource reservation");
            result.put(name, number.intValue());
        });
        return result;
    }

    private static int signedInteger(Map<?, ?> row, String key) {
        Object value = row.get(key);
        if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())
                || number.doubleValue() < Integer.MIN_VALUE || number.doubleValue() > Integer.MAX_VALUE)
            throw new IllegalArgumentException("invalid " + key);
        return number.intValue();
    }

    private static int integer(Map<?, ?> row, String key) {
        Object value = row.get(key);
        if (!(value instanceof Number number) || number.doubleValue() != Math.rint(number.doubleValue())
                || number.doubleValue() < 0 || number.doubleValue() > Integer.MAX_VALUE)
            throw new IllegalArgumentException("invalid " + key);
        return number.intValue();
    }

    private static String string(Map<?, ?> row, String key) {
        Object value = row.get(key);
        if (!(value instanceof String text)) throw new IllegalArgumentException("missing " + key);
        return text;
    }

    private static String required(String value, String field, int max) {
        if (value == null || value.isBlank() || value.trim().length() > max)
            throw new IllegalArgumentException("invalid " + field);
        return value.trim();
    }

    private static String token(String value, String field) {
        String clean = required(value, field, 128);
        if (!clean.matches("[A-Za-z0-9_.:-]{1,128}")) throw new IllegalArgumentException("invalid " + field);
        return clean;
    }

    private static String uuid(String value, String field) {
        try {
            String canonical = UUID.fromString(required(value, field, 36)).toString();
            if (!canonical.equalsIgnoreCase(value.trim())) throw new IllegalArgumentException("non-canonical " + field);
            return canonical;
        } catch (IllegalArgumentException invalid) {
            throw new IllegalArgumentException("invalid " + field, invalid);
        }
    }
}
