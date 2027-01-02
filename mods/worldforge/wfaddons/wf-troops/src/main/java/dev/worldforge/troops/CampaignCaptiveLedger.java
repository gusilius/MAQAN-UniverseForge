package dev.worldforge.troops;

import dev.worldforge.mod.Json;

import java.util.*;

/**
 * Durable register for living soldiers captured after a physical campaign battle.
 * Prisoners are deliberately not members of a fort garrison or an active squad.
 */
public final class CampaignCaptiveLedger {
    public enum Status { HELD, RELEASE_PENDING, RELEASED, RECRUITED }

    public record Captive(String entityId, String characterId, String unitId,
                          String sourceRealm, String captorRealm, String encounterId,
                          int fortId, String dimension, double x, double z,
                          boolean wounded, int woundSeverity, int healingTicks,
                          Status status) {
        public Captive {
            if (entityId == null || entityId.isBlank() || unitId == null || unitId.isBlank()
                    || sourceRealm == null || sourceRealm.isBlank()
                    || captorRealm == null || captorRealm.isBlank()
                    || encounterId == null || encounterId.isBlank()
                    || fortId < 0 || dimension == null || dimension.isBlank()
                    || !Double.isFinite(x) || !Double.isFinite(z) || woundSeverity < 0
                    || woundSeverity > 5 || healingTicks < 0 || status == null)
                throw new IllegalArgumentException("invalid campaign captive");
            characterId = characterId == null ? "" : characterId;
        }

        public Captive withStatus(Status next) {
            return new Captive(entityId, characterId, unitId, sourceRealm, captorRealm,
                    encounterId, fortId, dimension, x, z, wounded, woundSeverity,
                    healingTicks, next);
        }

        public Captive withHealing(int ticks, int severity) {
            int remainingSeverity = Math.max(0, severity);
            return new Captive(entityId, characterId, unitId, sourceRealm, captorRealm,
                    encounterId, fortId, dimension, x, z, remainingSeverity > 0,
                    remainingSeverity, ticks, status);
        }
    }

    /** Immutable healing proposal; applying it is a separate step after canonical Character persistence. */
    public record HealingStep(String entityId, String characterId, int expectedSeverity,
                              int expectedHealingTicks, int nextSeverity, int nextHealingTicks,
                              int healedPoints) { }

    private final Map<String, Captive> captives = new TreeMap<>();
    private final Map<String, String> receipts = new TreeMap<>();

    public synchronized boolean capture(Captive captive) {
        Objects.requireNonNull(captive, "captive");
        String receiptId = captive.encounterId() + "|" + captive.entityId();
        String payload = String.join("|",
                receiptField(captive.characterId()),
                receiptField(captive.unitId()),
                receiptField(captive.sourceRealm()),
                receiptField(captive.captorRealm()),
                Integer.toString(captive.fortId()),
                receiptField(captive.dimension()),
                Double.toHexString(captive.x()),
                Double.toHexString(captive.z()),
                Boolean.toString(captive.wounded()),
                Integer.toString(captive.woundSeverity()),
                Integer.toString(captive.healingTicks()));
        String previous = receipts.get(receiptId);
        if (previous != null) {
            if (!previous.equals(payload))
                throw new IllegalStateException("conflicting prisoner receipt: " + receiptId);
            return false;
        }
        Captive existing = captives.get(captive.entityId());
        if (existing != null && existing.status() == Status.HELD)
            throw new IllegalStateException("soldier is already held as a prisoner: " + captive.entityId());
        captives.put(captive.entityId(), captive);
        receipts.put(receiptId, payload);
        return true;
    }

    private static String receiptField(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public synchronized Captive get(String entityId) { return captives.get(entityId); }
    public synchronized boolean hasEntity(String entityId) { return captives.containsKey(entityId); }

    public synchronized List<Captive> heldBy(String captorRealm) {
        return captives.values().stream()
                .filter(c -> (c.status() == Status.HELD || c.status() == Status.RELEASE_PENDING) && c.captorRealm().equals(captorRealm))
                .toList();
    }

    public synchronized List<Captive> all() { return List.copyOf(captives.values()); }

    public synchronized Captive transition(String entityId, String captorRealm, Status next) {
        if (next == Status.RELEASED) {
            Captive pending = transitionFrom(entityId, captorRealm, Status.HELD, Status.RELEASE_PENDING);
            if (pending == null) return null;
            return transitionFrom(entityId, captorRealm, Status.RELEASE_PENDING, Status.RELEASED);
        }
        return transitionFrom(entityId, captorRealm, Status.HELD, next);
    }

    /** Compare-and-set transition used by the durable release saga, including safe rollback. */
    public synchronized Captive transitionFrom(String entityId, String captorRealm,
                                                 Status expected, Status next) {
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(next, "next");
        if (expected == next || (next == Status.HELD && expected != Status.RELEASE_PENDING)
                || (next == Status.RELEASE_PENDING && expected != Status.HELD)
                || (next == Status.RELEASED && expected != Status.RELEASE_PENDING)
                || (next == Status.RECRUITED && expected != Status.HELD))
            throw new IllegalArgumentException("invalid captive status transition: " + expected + " -> " + next);
        Captive current = captives.get(entityId);
        if (current == null || current.status() != expected
                || !current.captorRealm().equals(captorRealm)) return null;
        Captive changed = current.withStatus(next);
        captives.put(entityId, changed);
        return changed;
    }

    /**
     * Plans gradual healing without mutating the ledger. The caller first persists the
     * canonical Character injury change, then commits this exact step.
     */
    public synchronized List<HealingStep> planHealing(int ticks) {
        if (ticks <= 0) return List.of();
        List<HealingStep> plan = new ArrayList<>();
        for (Captive current : captives.values()) {
            if (current.status() != Status.HELD || current.healingTicks() <= 0
                    || current.woundSeverity() <= 0) continue;
            int remaining = Math.max(0, current.healingTicks() - ticks);
            int points = Math.max(0, (current.healingTicks() + 1199) / 1200
                    - (remaining + 1199) / 1200);
            int severity = Math.max(0, current.woundSeverity() - points);
            plan.add(new HealingStep(current.entityId(), current.characterId(),
                    current.woundSeverity(), current.healingTicks(), severity, remaining, points));
        }
        return List.copyOf(plan);
    }

    /** Commits a previously planned step only if the captive has not changed since planning. */
    public synchronized boolean applyHealing(HealingStep step) {
        Objects.requireNonNull(step, "step");
        Captive current = captives.get(step.entityId());
        if (current == null || current.status() != Status.HELD
                || current.woundSeverity() != step.expectedSeverity()
                || current.healingTicks() != step.expectedHealingTicks()) return false;
        captives.put(current.entityId(), current.withHealing(step.nextHealingTicks(), step.nextSeverity()));
        return true;
    }

    /** Compatibility helper for domain-only callers; production uses planHealing/applyHealing. */
    public synchronized Map<String, Integer> advanceHealing(int ticks) {
        Map<String, Integer> healed = new TreeMap<>();
        for (HealingStep step : planHealing(ticks)) {
            if (!applyHealing(step) || step.healedPoints() <= 0 || step.characterId().isBlank()) continue;
            healed.merge(step.characterId(), step.healedPoints(), Integer::sum);
        }
        return Map.copyOf(healed);
    }

    public synchronized String toJson() {
        List<Object> rows = new ArrayList<>();
        for (Captive c : captives.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("entity", c.entityId()); row.put("character", c.characterId());
            row.put("unit", c.unitId()); row.put("sourceRealm", c.sourceRealm());
            row.put("captorRealm", c.captorRealm()); row.put("encounter", c.encounterId());
            row.put("fortId", c.fortId()); row.put("dimension", c.dimension());
            row.put("x", c.x()); row.put("z", c.z()); row.put("wounded", c.wounded());
            row.put("woundSeverity", c.woundSeverity()); row.put("healingTicks", c.healingTicks());
            row.put("status", c.status().name()); rows.add(row);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "wf-campaign-captives/1");
        root.put("captives", rows);
        root.put("receipts", new TreeMap<>(receipts));
        return Json.write(root);
    }

    @SuppressWarnings("unchecked")
    public synchronized void fromJson(String json) {
        Object parsed = Json.parse(Objects.requireNonNull(json, "json"));
        if (!(parsed instanceof Map<?, ?> root)
                || !"wf-campaign-captives/1".equals(root.get("format"))
                || !(root.get("captives") instanceof List<?> rows)
                || !(root.get("receipts") instanceof Map<?, ?> savedReceipts))
            throw new IllegalArgumentException("invalid campaign captive ledger");
        Map<String, Captive> restored = new TreeMap<>();
        for (Object raw : rows) {
            if (!(raw instanceof Map<?, ?> row)) throw new IllegalArgumentException("invalid captive row");
            String id = required(row.get("entity")), unit = required(row.get("unit"));
            Captive c = new Captive(id, optional(row.get("character")), unit,
                    required(row.get("sourceRealm")), required(row.get("captorRealm")),
                    required(row.get("encounter")), number(row.get("fortId")).intValue(),
                    required(row.get("dimension")), number(row.get("x")).doubleValue(),
                    number(row.get("z")).doubleValue(), Boolean.TRUE.equals(row.get("wounded")),
                    number(row.get("woundSeverity")).intValue(), number(row.get("healingTicks")).intValue(),
                    Status.valueOf(required(row.get("status"))));
            if (restored.putIfAbsent(id, c) != null) throw new IllegalArgumentException("duplicate captive UUID");
        }
        Map<String, String> restoredReceipts = new TreeMap<>();
        for (Map.Entry<?, ?> entry : savedReceipts.entrySet()) {
            if (!(entry.getKey() instanceof String key) || !(entry.getValue() instanceof String value))
                throw new IllegalArgumentException("invalid captive receipt");
            restoredReceipts.put(key, value);
        }
        captives.clear(); captives.putAll(restored);
        receipts.clear(); receipts.putAll(restoredReceipts);
    }

    private static String required(Object value) {
        if (!(value instanceof String s) || s.isBlank()) throw new IllegalArgumentException("missing captive field");
        return s;
    }
    private static String optional(Object value) { return value instanceof String s ? s : ""; }
    private static Number number(Object value) {
        if (!(value instanceof Number n) || !Double.isFinite(n.doubleValue()))
            throw new IllegalArgumentException("invalid captive number");
        return n;
    }
}
