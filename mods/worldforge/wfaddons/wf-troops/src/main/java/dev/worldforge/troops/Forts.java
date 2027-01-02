package dev.worldforge.troops;

import dev.worldforge.mod.Json;

import java.util.*;

/**
 * Укрепления: стены с прочностью, башни, гарнизон и захват. Чистая модель: игровой слой раз в секунду подаёт, сколько осадного урона нанесено,
 * сколько врагов в радиусе, сколько защитников живо, и применяет результат (урон башен, смена владельца).
 */
public final class Forts {
    public static final double TOWER_DPS = 2.0, TOWER_BLIND = 0.3, REPAIR_PER_SEC = 0.8, CAPTURE_SECONDS = 20, CAPTURE_DECAY_SECONDS = 10, REPAIR_IDLE_SECONDS = 10;
    public static final int MAX_TOWERS = 8;

    public static final class Fort {
        public int id;
        public String name = "", owner = "", realm = "", dim = "minecraft:overworld";
        public double x, z, radius = 16, wall, wallMax = 400, capture, sinceHit = 999;
        public int towers = 2, garrison;
        /** Strategic province defended by this fort; 0 means a legacy/unassigned fort. */
        public int locationId;
        /** Nearby campaign battles are opt-in; a battle at this fort's own location always includes it. */
        public boolean supportsNearbyCampaignBattles;

        /**
         * Кто для крепости враг: безхозная (бандитская) - все; свой владелец и то же государство - нет; два частных владельца без государств
         * друг другу не враги (чтобы игроки не громили друг друга); во всех остальных случаях - враг.
         */
        public boolean hostileTo(String otherOwner, String otherRealm) {
            // Isolated battle-lab realms deliberately place both sides in one temporary realm.
            // Distinct owners must remain hostile there, unlike ordinary same-realm campaign armies.
            if (realm != null && realm.startsWith("wf_ai_test:")) {
                // A battle-lab fort interacts only with participants in that exact isolated realm.
                // Campaign realms must not become accidental enemies of a temporary test battle.
                return realm.equals(otherRealm) && !Objects.equals(owner, otherOwner);
            }
            if (owner.isEmpty() && realm.isEmpty()) return true;
            if (!owner.isEmpty() && owner.equals(otherOwner)) return false;
            if (!realm.isEmpty() && realm.equals(otherRealm)) return false;
            return !(realm.isEmpty() && (otherRealm == null || otherRealm.isEmpty()));
        }

        public boolean breached() { return wall <= 0; }
        public double wallShare() { return wallMax <= 0 ? 0 : wall / wallMax; }
        public boolean inside(double px, double pz) { return Math.hypot(px - x, pz - z) <= radius; }

        /**
         * A fort always defends a battle taking place at its own location.
         * Participation in a nearby field battle is explicitly opt-in per fort.
         */
        public boolean participatesInCampaignBattle(int battleLocationId,
                                                    double battleX, double battleZ, double battleRadius) {
            if (!Double.isFinite(battleX) || !Double.isFinite(battleZ)
                    || !Double.isFinite(battleRadius) || battleRadius < 0) return false;
            if (battleLocationId > 0 && locationId > 0 && battleLocationId == locationId) return true;
            if ((battleLocationId <= 0 || locationId <= 0) && inside(battleX, battleZ)) return true;
            return supportsNearbyCampaignBattles
                    && Math.hypot(battleX - x, battleZ - z) <= battleRadius;
        }

        public boolean participatesInCampaignBattle(double battleX, double battleZ, double battleRadius) {
            return participatesInCampaignBattle(0, battleX, battleZ, battleRadius);
        }
    }

    public record Tick(boolean captured, double towerDps, boolean wallFell) {}

    private final Map<Integer, Fort> forts = new LinkedHashMap<>();
    /** Canonical garrison roster keyed by fort and stable Minecraft entity UUID. */
    private final Map<Integer, LinkedHashMap<String, GarrisonMember>> garrisonRosters = new TreeMap<>();
    public record GarrisonMember(String entityId, String characterId, String troopUnitId,
                                 int morale, int supply, double x, double z) {
        public GarrisonMember {
            if (entityId == null || entityId.isBlank() || troopUnitId == null || troopUnitId.isBlank()
                    || morale < 0 || morale > 100 || supply < 0 || supply > 100
                    || !Double.isFinite(x) || !Double.isFinite(z))
                throw new IllegalArgumentException("invalid canonical garrison member");
            characterId = characterId == null ? "" : characterId;
        }
        public GarrisonMember(String entityId, String characterId, String troopUnitId, int morale, int supply) {
            this(entityId, characterId, troopUnitId, morale, supply, 0, 0);
        }
    }
    /** Durable per-encounter receipts prevent casualty/capture replay after restart. */
    private final Map<String, String> campaignOutcomeReceipts = new TreeMap<>();
    private int next = 1;

    public Collection<Fort> all() { return forts.values(); }
    public Fort get(int id) { return forts.get(id); }

    public Fort create(String name, String owner, String realm, String dim, double x, double z, double radius, int towers) {
        return create(name, owner, realm, dim, x, z, radius, towers, 0);
    }

    public Fort create(String name, String owner, String realm, String dim, double x, double z,
                       double radius, int towers, int locationId) {
        if (locationId < 0) throw new IllegalArgumentException("fort location ID cannot be negative");
        Fort f = new Fort();
        f.locationId = locationId;
        f.id = next++; f.name = name == null || name.isBlank() ? "Крепость " + f.id : name; f.owner = owner == null ? "" : owner; f.realm = realm == null ? "" : realm;
        f.dim = dim; f.x = x; f.z = z; f.radius = Math.max(6, Math.min(64, radius)); f.towers = Math.max(0, Math.min(MAX_TOWERS, towers));
        f.wallMax = 200 + f.radius * 10 + f.towers * 50;
        f.wall = f.wallMax;
        forts.put(f.id, f);
        return f;
    }

    public boolean remove(int id) {
        garrisonRosters.remove(id);
        return forts.remove(id) != null;
    }

    /** Adds one successfully materialized recruit to the durable fort roster. */
    public synchronized void registerGarrisonMember(int fortId, GarrisonMember member) {
        Fort fort = forts.get(fortId);
        if (fort == null || member == null) throw new IllegalArgumentException("unknown fort or null garrison member");
        LinkedHashMap<String, GarrisonMember> roster = garrisonRosters.computeIfAbsent(fortId, ignored -> new LinkedHashMap<>());
        if (roster.putIfAbsent(member.entityId(), member) != null)
            throw new IllegalStateException("duplicate garrison entity UUID: " + member.entityId());
        fort.garrison = roster.size();
    }

    /** Updates canonical Character identity and readiness without changing the troop UUID. */
    public synchronized boolean updateGarrisonMember(int fortId, GarrisonMember member) {
        if (member == null) throw new IllegalArgumentException("garrison member is required");
        LinkedHashMap<String, GarrisonMember> roster = garrisonRosters.get(fortId);
        if (roster == null || !roster.containsKey(member.entityId())) return false;
        roster.put(member.entityId(), member);
        return true;
    }

    public synchronized boolean removeGarrisonMember(int fortId, String entityId) {
        LinkedHashMap<String, GarrisonMember> roster = garrisonRosters.get(fortId);
        if (roster == null || entityId == null || roster.remove(entityId) == null) return false;
        Fort fort = forts.get(fortId);
        if (fort != null) fort.garrison = roster.size();
        if (roster.isEmpty()) garrisonRosters.remove(fortId);
        return true;
    }

    public synchronized List<GarrisonMember> garrisonRoster(int fortId) {
        LinkedHashMap<String, GarrisonMember> roster = garrisonRosters.get(fortId);
        return roster == null ? List.of() : List.copyOf(roster.values());
    }

    /** Replaces a roster only after the caller has reconciled every canonical UUID. */
    public synchronized void replaceGarrisonRoster(int fortId, Collection<GarrisonMember> members) {
        if (!forts.containsKey(fortId) || members == null)
            throw new IllegalArgumentException("unknown fort or null garrison roster");
        LinkedHashMap<String, GarrisonMember> replacement = new LinkedHashMap<>();
        for (GarrisonMember member : members)
            if (member == null || replacement.putIfAbsent(member.entityId(), member) != null)
                throw new IllegalArgumentException("null or duplicate garrison member UUID");
        if (replacement.isEmpty()) garrisonRosters.remove(fortId);
        else garrisonRosters.put(fortId, replacement);
        forts.get(fortId).garrison = replacement.size();
    }

    /**
     * Applies the final garrison state of a campaign battle exactly once.
     * The receipt and the ownership/count mutation are part of the same persisted Forts snapshot.
     */
    public synchronized boolean applyCampaignBattleOutcome(String encounterId, int fortId,
                                                             String expectedRealm, String winnerRealm,
                                                             int survivingDefenders) {
        if (encounterId == null || encounterId.isBlank() || expectedRealm == null || expectedRealm.isBlank()
                || winnerRealm == null || winnerRealm.isBlank() || survivingDefenders < 0)
            throw new IllegalArgumentException("invalid campaign fort outcome");
        Fort fort = forts.get(fortId);
        if (fort == null) throw new IllegalStateException("campaign fort no longer exists: " + fortId);
        String receiptId = encounterId + "|" + fortId;
        String payload = expectedRealm + "|" + winnerRealm + "|" + survivingDefenders;
        String previous = campaignOutcomeReceipts.get(receiptId);
        if (previous != null) {
            if (!previous.equals(payload))
                throw new IllegalStateException("campaign fort outcome conflicts with its durable receipt: " + receiptId);
            return false;
        }
        if (!expectedRealm.equals(fort.realm) && !winnerRealm.equals(fort.realm))
            throw new IllegalStateException("fort ownership changed outside this campaign outcome: " + fortId);
        LinkedHashMap<String, GarrisonMember> roster = garrisonRosters.get(fortId);
        if (roster != null && roster.size() != survivingDefenders)
            throw new IllegalStateException("count-only campaign outcome cannot alter a canonical garrison UUID roster");
        if (!expectedRealm.equals(winnerRealm)) {
            // Campaign control belongs to the winning realm. A player-owner UUID is not transferable
            // to another realm, so the new realm controls the fort without retaining the old owner.
            fort.owner = "fort:" + fort.id;
            fort.realm = winnerRealm;
            fort.capture = 0;
            fort.wall = Math.max(fort.wall, fort.wallMax * 0.25);
        }
        fort.garrison = roster == null ? survivingDefenders : roster.size();
        campaignOutcomeReceipts.put(receiptId, payload);
        return true;
    }

    /** Commits exact survivor UUIDs; no count-only reconstruction or UUID substitution. */
    public synchronized boolean applyCampaignBattleOutcome(String encounterId, int fortId,
                                                             String expectedRealm, String winnerRealm,
                                                             Collection<GarrisonMember> survivors) {
        if (survivors == null) throw new IllegalArgumentException("surviving garrison UUID roster is required");
        LinkedHashMap<String, GarrisonMember> replacement = new LinkedHashMap<>();
        for (GarrisonMember member : survivors)
            if (member == null || replacement.putIfAbsent(member.entityId(), member) != null)
                throw new IllegalArgumentException("null or duplicate surviving garrison UUID");
        if (encounterId == null || encounterId.isBlank() || expectedRealm == null || expectedRealm.isBlank()
                || winnerRealm == null || winnerRealm.isBlank())
            throw new IllegalArgumentException("invalid campaign fort outcome");
        Fort fort = forts.get(fortId);
        if (fort == null) throw new IllegalStateException("campaign fort no longer exists: " + fortId);
        String receiptId = encounterId + "|" + fortId;
        String payload = expectedRealm + "|" + winnerRealm + "|" + garrisonRosterFingerprint(replacement.values());
        String previous = campaignOutcomeReceipts.get(receiptId);
        if (previous != null) {
            if (!previous.equals(payload))
                throw new IllegalStateException("campaign fort outcome conflicts with its durable UUID receipt: " + receiptId);
            return false;
        }
        if (!expectedRealm.equals(fort.realm) && !winnerRealm.equals(fort.realm))
            throw new IllegalStateException("fort ownership changed outside this campaign outcome: " + fortId);
        if (!expectedRealm.equals(winnerRealm)) {
            fort.owner = "fort:" + fort.id;
            fort.realm = winnerRealm;
            fort.capture = 0;
            fort.wall = Math.max(fort.wall, fort.wallMax * 0.25);
        }
        // Prepare and persist the exact UUID receipt together with the roster in the same snapshot.
        if (replacement.isEmpty()) garrisonRosters.remove(fortId);
        else garrisonRosters.put(fortId, replacement);
        fort.garrison = replacement.size();
        campaignOutcomeReceipts.put(receiptId, payload);
        return true;
    }

    /**
     * Fingerprints the complete canonical survivor records, not only entity UUIDs.
     * A replay with the same IDs but altered Character identity, unit, readiness or
     * last-known position is a conflicting outcome and must not be accepted.
     */
    private static String garrisonRosterFingerprint(Collection<GarrisonMember> members) {
        List<String> rows = new ArrayList<>();
        for (GarrisonMember member : members) {
            rows.add(String.join("|",
                    receiptField(member.entityId()),
                    receiptField(member.characterId()),
                    receiptField(member.troopUnitId()),
                    Integer.toString(member.morale()),
                    Integer.toString(member.supply()),
                    Double.toHexString(member.x()),
                    Double.toHexString(member.z())));
        }
        return String.join(";", rows);
    }

    private static String receiptField(String value) {
        return Base64.getUrlEncoder().withoutPadding()
                .encodeToString(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }

    public synchronized boolean hasCampaignOutcome(String encounterId, int fortId) {
        return campaignOutcomeReceipts.containsKey(encounterId + "|" + fortId);
    }

    /** Урон стене; возвращает true, если стена только что рухнула. */
    public boolean damageWall(Fort f, double dmg) {
        if (dmg <= 0 || f.wall <= 0) return false;
        f.wall = Math.max(0, f.wall - dmg);
        f.sinceHit = 0;
        return f.wall <= 0;
    }

    /**
     * Секундный шаг.
     * @param siegeDmg   осадный урон по стене за секунду от врагов
     * @param attackers  вражеских солдат внутри радиуса
     * @param defenders  живых защитников гарнизона
     * @param enemiesNearWalls есть ли враги рядом с укреплением (башни стреляют и пока стена цела)
     */
    public Tick tick(Fort f, double siegeDmg, int attackers, int defenders, boolean enemiesNearWalls, double dt) {
        // The loaded entity scan is only a view. A canonical UUID roster may include
        // defenders in unloaded chunks and must remain the source of the durable headcount.
        LinkedHashMap<String, GarrisonMember> canonical = garrisonRosters.get(f.id);
        f.garrison = canonical == null ? defenders : canonical.size();
        boolean fell = damageWall(f, siegeDmg * dt);
        f.sinceHit = siegeDmg > 0 ? 0 : f.sinceHit + dt;
        if (f.sinceHit >= REPAIR_IDLE_SECONDS && f.wall < f.wallMax && defenders > 0) f.wall = Math.min(f.wallMax, f.wall + REPAIR_PER_SEC * defenders * dt);
        boolean captured = false;
        if (!f.breached() || defenders > 0 || attackers == 0) f.capture = Math.max(0, f.capture - dt / CAPTURE_DECAY_SECONDS);
        else { f.capture += dt / CAPTURE_SECONDS; if (f.capture >= 1) { f.capture = 0; captured = true; } }
        double dps = !enemiesNearWalls || f.towers == 0 ? 0 : f.towers * TOWER_DPS * (defenders > 0 ? 1 : TOWER_BLIND);
        return new Tick(captured, dps, fell);
    }

    /**
     * Campaign-owned siege tick: walls, repairs and towers remain active during the
     * tactical encounter, but this method can never capture the fort. Ownership is
     * committed only by the campaign battle result transaction.
     */
    public Tick tickCampaignSiege(Fort f, double siegeDmg, int defenders,
                                  boolean enemiesNearWalls, double dt) {
        if (f == null || !Double.isFinite(siegeDmg) || siegeDmg < 0
                || defenders < 0 || !Double.isFinite(dt) || dt <= 0)
            throw new IllegalArgumentException("invalid campaign siege tick");
        // The campaign session owns the immutable garrison roster until its result
        // transaction commits. A local scan only sees loaded entities and must never
        // overwrite the durable headcount with a partial/zero loaded subset.
        boolean fell = damageWall(f, siegeDmg * dt);
        f.sinceHit = siegeDmg > 0 ? 0 : f.sinceHit + dt;
        if (f.sinceHit >= REPAIR_IDLE_SECONDS && f.wall < f.wallMax && defenders > 0)
            f.wall = Math.min(f.wallMax, f.wall + REPAIR_PER_SEC * defenders * dt);
        double dps = !enemiesNearWalls || f.towers == 0 ? 0
                : f.towers * TOWER_DPS * (defenders > 0 ? 1 : TOWER_BLIND);
        return new Tick(false, dps, fell);
    }

    /** Смена владельца: новая власть, стена наполовину разрушена, гарнизона нет. */
    public synchronized void capture(Fort f, String newOwner, String newRealm) {
        if (f == null || forts.get(f.id) != f)
            throw new IllegalArgumentException("fort is not owned by this registry");
        f.owner = newOwner == null ? "" : newOwner;
        f.realm = newRealm == null ? "" : newRealm;
        f.capture = 0;
        // This legacy direct-capture operation explicitly creates an empty garrison.
        // Keep the canonical UUID roster and the displayed count in the same mutation.
        garrisonRosters.remove(f.id);
        f.garrison = 0;
        f.wall = Math.max(f.wall, f.wallMax * 0.25);
    }

    // ---- сохранение ----
    public String toJson() {
        List<Object> l = new ArrayList<>();
        for (Fort f : forts.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", f.id); m.put("name", f.name); m.put("owner", f.owner); m.put("realm", f.realm); m.put("dim", f.dim); m.put("x", f.x); m.put("z", f.z);
            m.put("radius", f.radius); m.put("wall", f.wall); m.put("wallMax", f.wallMax); m.put("towers", f.towers); m.put("capture", f.capture); m.put("sinceHit", f.sinceHit); m.put("garrison", f.garrison);
            m.put("supportsNearbyCampaignBattles", f.supportsNearbyCampaignBattles);
            m.put("locationId", f.locationId);
            l.add(m);
        }
        List<Object> rosterRows = new ArrayList<>();
        for (Map.Entry<Integer, LinkedHashMap<String, GarrisonMember>> entry : garrisonRosters.entrySet())
            for (GarrisonMember member : entry.getValue().values()) {
                Map<String, Object> row = new LinkedHashMap<>();
                row.put("fortId", entry.getKey()); row.put("entityId", member.entityId());
                row.put("characterId", member.characterId()); row.put("troopUnitId", member.troopUnitId());
                row.put("morale", member.morale()); row.put("supply", member.supply());
                row.put("x", member.x()); row.put("z", member.z());
                rosterRows.add(row);
            }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("v", "wf-forts/4"); root.put("next", next); root.put("forts", l);
        root.put("garrisonRoster", rosterRows);
        root.put("campaignOutcomes", new TreeMap<>(campaignOutcomeReceipts));
        return Json.write(root);
    }

    @SuppressWarnings("unchecked")
    public void fromJson(String json) {
        forts.clear();
        garrisonRosters.clear();
        campaignOutcomeReceipts.clear();
        Object o = Json.parse(json);
        if (!(o instanceof Map)) return;
        Map<String, Object> root = (Map<String, Object>) o;
        next = root.get("next") instanceof Number n ? n.intValue() : 1;
        if (root.get("campaignOutcomes") instanceof Map<?, ?> receipts)
            for (Map.Entry<?, ?> entry : receipts.entrySet()) {
                if (entry.getKey() instanceof String id && entry.getValue() instanceof String payload)
                    campaignOutcomeReceipts.put(id, payload);
            }
        if (root.get("forts") instanceof List<?> l) for (Object x : l) {
            Map<String, Object> m = (Map<String, Object>) x;
            Fort f = new Fort();
            f.id = ((Number) m.get("id")).intValue(); f.name = String.valueOf(m.get("name")); f.owner = String.valueOf(m.get("owner")); f.realm = String.valueOf(m.get("realm"));
            f.dim = String.valueOf(m.get("dim")); f.x = ((Number) m.get("x")).doubleValue(); f.z = ((Number) m.get("z")).doubleValue();
            f.radius = ((Number) m.get("radius")).doubleValue(); f.wall = ((Number) m.get("wall")).doubleValue(); f.wallMax = ((Number) m.get("wallMax")).doubleValue();
            f.towers = ((Number) m.get("towers")).intValue(); f.capture = ((Number) m.get("capture")).doubleValue();
            f.sinceHit = m.get("sinceHit") instanceof Number sinceHit ? Math.max(0, sinceHit.doubleValue()) : 999;
            f.garrison = m.get("garrison") instanceof Number garrison ? Math.max(0, garrison.intValue()) : 0;
            f.supportsNearbyCampaignBattles = Boolean.TRUE.equals(m.get("supportsNearbyCampaignBattles"));
            f.locationId = m.get("locationId") instanceof Number locationId ? Math.max(0, locationId.intValue()) : 0;
            forts.put(f.id, f);
            next = Math.max(next, f.id + 1);
        }
        if (root.get("garrisonRoster") instanceof List<?> rows) for (Object value : rows) {
            if (!(value instanceof Map<?, ?> row) || !(row.get("fortId") instanceof Number fortId)
                    || !(row.get("entityId") instanceof String entityId)
                    || !(row.get("troopUnitId") instanceof String troopUnitId)) continue;
            int id = fortId.intValue();
            if (!forts.containsKey(id)) continue;
            String characterId = row.get("characterId") instanceof String character ? character : "";
            int morale = row.get("morale") instanceof Number number ? number.intValue() : 100;
            int supply = row.get("supply") instanceof Number number ? number.intValue() : 100;
            GarrisonMember member = new GarrisonMember(entityId, characterId, troopUnitId,
                    Math.max(0, Math.min(100, morale)), Math.max(0, Math.min(100, supply)),
                    row.get("x") instanceof Number x ? x.doubleValue() : forts.get(id).x,
                    row.get("z") instanceof Number z ? z.doubleValue() : forts.get(id).z);
            LinkedHashMap<String, GarrisonMember> roster = garrisonRosters.computeIfAbsent(id, ignored -> new LinkedHashMap<>());
            if (roster.putIfAbsent(entityId, member) != null)
                throw new IllegalArgumentException("duplicate persisted garrison UUID: " + entityId);
        }
        for (Map.Entry<Integer, LinkedHashMap<String, GarrisonMember>> entry : garrisonRosters.entrySet())
            forts.get(entry.getKey()).garrison = entry.getValue().size();
    }
}
