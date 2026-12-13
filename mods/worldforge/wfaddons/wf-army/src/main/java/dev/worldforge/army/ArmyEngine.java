package dev.worldforge.army;

import dev.worldforge.war.War;
import dev.worldforge.war.WarEngine;
import dev.worldforge.war.Attitude;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.WorldAiDifficulty;
import dev.worldforge.mod.TitleData;
import dev.worldforge.mod.TitleEditor;
import dev.worldforge.mod.api.TreasuryApi;
import dev.worldforge.mod.api.WorldForgeApi;

import java.util.*;
import java.nio.charset.StandardCharsets;

/**
 * Армии, сражения и осады поверх {@link WarEngine}. Армии стоят и ходят по баронствам (граф соседства карты). Столкнувшиеся армии
 * воюющих сторон дерутся (камень-ножницы-бумага, мораль, командир, местность), проигравший отступает; армия на земле врага без
 * вражеской армии осаждает баронство и, взяв его, даёт очки войны; взяты все баронства титула - занят и сам титул.
 * Люди берутся из ополчения (запас растёт сам), наёмников и профессиональные отряды покупают за золото.
 * Ходом {@link #tick(double)} управляют днём: движение, бои, осады, содержание, ИИ, затем ход войн.
 */
public final class ArmyEngine {
    public static final double LEVY_PER_BARONY = 40, POOL_REGEN = 0.01, SIEGE_BASE_DAYS = 10, START_GOLD = 60, INCOME_PER_BARONY = 0.4, SUPPLY_DAYS = 25, RESUPPLY_PER_DAY = 0.25, FORAGE_MEN = 80, STARVE_LOSS = 0.02, STARVE_MORALE = 0.03;

    public final WarEngine war;
    public final Map<String, UnitType> types = UnitType.defaults();
    public final Map<Integer, Army> armies = new LinkedHashMap<>();
    public final Map<String, Double> gold = new LinkedHashMap<>(), pool = new LinkedHashMap<>();
    public final Set<String> humans = new LinkedHashSet<>();                 // государства под управлением игроков: ИИ их не трогает
    public final Map<Integer, double[]> sieges = new LinkedHashMap<>();       // баронство -> {id армии, прогресс, нужно дней}
    public final List<String> events = new ArrayList<>();
    /** Bounded, durable encounter ledger used to hand strategic battles to the tactical battle layer. */
    public static final int MAX_BATTLE_HISTORY = 512;
    public record CampaignBattle(String id, long day, int location, String warId,
                                  List<Integer> sideAArmyIds, List<Integer> sideBArmyIds,
                                  Map<Integer, Map<String, Integer>> sideARosters,
                                  Map<Integer, Map<String, Integer>> sideBRosters,
                                  int sideACasualties, int sideBCasualties, String winnerRealm,
                                  String engagement, double centerX, double centerZ) {
        public CampaignBattle {
            if (id == null || id.isBlank() || id.length() > 256 || day < 0 || location <= 0
                    || warId == null || warId.isBlank() || sideACasualties < 0 || sideBCasualties < 0
                    || !Double.isFinite(centerX) || !Double.isFinite(centerZ))
                throw new IllegalArgumentException("Invalid campaign battle record");
            sideAArmyIds = List.copyOf(sideAArmyIds == null ? List.of() : sideAArmyIds);
            sideBArmyIds = List.copyOf(sideBArmyIds == null ? List.of() : sideBArmyIds);
            sideARosters = freezeRosters(sideARosters);
            sideBRosters = freezeRosters(sideBRosters);
            winnerRealm = winnerRealm == null ? "" : winnerRealm;
            engagement = engagement == null || engagement.isBlank() ? "FIELD" : engagement;
        }
        private static Map<Integer, Map<String, Integer>> freezeRosters(Map<Integer, Map<String, Integer>> source) {
            Map<Integer, Map<String, Integer>> copy = new LinkedHashMap<>();
            if (source != null) source.forEach((id, roster) -> {
                if (id == null || id <= 0 || roster == null) throw new IllegalArgumentException("Invalid campaign roster snapshot");
                Map<String, Integer> units = new TreeMap<>();
                roster.forEach((type, count) -> {
                    if (type == null || type.isBlank() || count == null || count < 0)
                        throw new IllegalArgumentException("Invalid campaign unit snapshot");
                    if (count > 0) units.put(type, count);
                });
                copy.put(id, Map.copyOf(units));
            });
            return Map.copyOf(copy);
        }
    }
    private final LinkedHashMap<String, CampaignBattle> battleHistory = new LinkedHashMap<>();
    public boolean ai = true;
    private int nextArmy = 1;
    /** Durable idempotency receipts for roster transitions to/from physical troop entities. */
    public static final int MAX_ROSTER_OPERATIONS = 100_000;
    private final LinkedHashMap<String, String> rosterOperations = new LinkedHashMap<>();
    /** Prepared recruitment transactions; persisted before any TreasuryLedger or roster mutation. */
    public record PendingRecruitment(String operationId, String fingerprint, String kind,
                                     String realm, String type, int count) {
        public PendingRecruitment {
            if (operationId == null || !operationId.matches("[A-Za-z0-9_.:-]{1,128}"))
                throw new IllegalArgumentException("invalid army recruitment operation ID");
            if (fingerprint == null || !fingerprint.matches("[A-Za-z0-9_-]{1,1024}"))
                throw new IllegalArgumentException("invalid army recruitment fingerprint");
            if (!"raise".equals(kind) && !"hire".equals(kind))
                throw new IllegalArgumentException("invalid army recruitment kind");
            if (realm == null || realm.isBlank() || type == null || !type.matches("[a-z0-9_.:-]{1,64}") || count <= 0)
                throw new IllegalArgumentException("invalid army recruitment payload");
        }
    }
    private final LinkedHashMap<String, PendingRecruitment> pendingRecruitments = new LinkedHashMap<>();

    /** Runtime adapter for durable checkpoints; the army domain remains independent of Forge. */
    public interface PersistenceBridge {
        boolean actionsBlocked();
        boolean persist();
    }
    private transient volatile PersistenceBridge persistenceBridge;

    /**
     * Immutable campaign encounter offered to the Minecraft tactical layer before
     * strategic combat can mutate rosters. Returning true means the encounter is
     * owned by the tactical layer (newly launched or already active); false keeps
     * the legacy strategic resolver as the exclusive owner.
     */
    public record TacticalEncounter(String id, long day, int location, String warId,
                                    List<Integer> sideAArmyIds, List<Integer> sideBArmyIds,
                                    Map<Integer, Map<String, Integer>> sideARosters,
                                    Map<Integer, Map<String, Integer>> sideBRosters,
                                    Map<Integer, String> sideARealms, Map<Integer, String> sideBRealms,
                                    boolean defenderA, double centerX, double centerZ) {
        public TacticalEncounter {
            if (id == null || id.isBlank() || day < 0 || location <= 0 || warId == null || warId.isBlank()
                    || !Double.isFinite(centerX) || !Double.isFinite(centerZ))
                throw new IllegalArgumentException("Invalid tactical encounter");
            sideAArmyIds = List.copyOf(sideAArmyIds);
            sideBArmyIds = List.copyOf(sideBArmyIds);
            sideARosters = immutableRosters(sideARosters);
            sideBRosters = immutableRosters(sideBRosters);
            sideARealms = Map.copyOf(sideARealms);
            sideBRealms = Map.copyOf(sideBRealms);
        }
        private static Map<Integer, Map<String, Integer>> immutableRosters(Map<Integer, Map<String, Integer>> source) {
            Map<Integer, Map<String, Integer>> copy = new LinkedHashMap<>();
            source.forEach((id, roster) -> copy.put(id, Map.copyOf(roster)));
            return Map.copyOf(copy);
        }
    }
    @FunctionalInterface
    public interface TacticalBattleBridge {
        /** true: tactical layer accepted/owns this battle; false: use strategic simulation. */
        boolean request(TacticalEncounter encounter);
    }
    private transient volatile TacticalBattleBridge tacticalBattleBridge;
    @FunctionalInterface
    public interface ArmyMovementBridge {
        /** Called after the authoritative strategic army reaches a new barony. */
        void moved(int armyId, String realm, int location);
    }
    private transient volatile ArmyMovementBridge armyMovementBridge;

    public void installArmyMovementBridge(ArmyMovementBridge bridge) {
        armyMovementBridge = Objects.requireNonNull(bridge, "army movement bridge");
    }
    public void clearArmyMovementBridge(ArmyMovementBridge bridge) {
        if (armyMovementBridge == bridge) armyMovementBridge = null;
    }

    public void installTacticalBattleBridge(TacticalBattleBridge bridge) {
        tacticalBattleBridge = Objects.requireNonNull(bridge, "tactical battle bridge");
    }
    public void clearTacticalBattleBridge(TacticalBattleBridge bridge) {
        if (tacticalBattleBridge == bridge) tacticalBattleBridge = null;
    }
    /** WorldSim is the sole strategic recruitment planner when its proposal pipeline is active. */
    private volatile boolean autonomousRecruitmentEnabled = true;

    public void setAutonomousRecruitmentEnabled(boolean enabled) {
        autonomousRecruitmentEnabled = enabled;
    }

    public void installPersistenceBridge(PersistenceBridge bridge) {
        if (bridge == null) throw new IllegalArgumentException("army persistence bridge is required");
        persistenceBridge = bridge;
    }
    /** Дробная часть суток между вызовами tick; сохраняется, чтобы частые малые шаги не терялись. */
    private double dayAccumulator;
    private Map<String, List<Integer>> baronyCache = new HashMap<>();

    public ArmyEngine(WarEngine war) { this.war = war; war.driver = this::tick; }

    private TitleData d() { return war.editor.data(); }

    private static String armyActionKey(String requestId) {
        if (requestId == null || requestId.isBlank())
            throw new TitleEditor.EditException("У стратегического приказа отсутствует стабильный requestId");
        return "army-action:" + UUID.nameUUIDFromBytes(
                requestId.trim().getBytes(StandardCharsets.UTF_8));
    }

    private static String armyActionFingerprint(String... values) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(
                Json.write(Arrays.asList(values)).getBytes(StandardCharsets.UTF_8));
    }

    /** Read-only lookup shared by AI planning and replay-safe player/domain adapters. */
    public synchronized boolean hasArmyActionReceipt(String requestId) {
        return rosterOperations.containsKey(armyActionKey(requestId));
    }

    public synchronized boolean hasPendingRecruitment(String requestId) {
        return pendingRecruitments.containsKey(armyActionKey(requestId));
    }

    /** Resume a prepared recruitment after the action journal was interrupted by a restart. */
    public synchronized Army resumeRecruitmentWithPersistence(String requestId) {
        PersistenceBridge bridge = persistenceBridge;
        if (bridge == null || bridge.actionsBlocked())
            throw new TitleEditor.EditException("Восстановление набора армии заблокировано до восстановления сохранения");
        String operationId = armyActionKey(requestId);
        if (!pendingRecruitments.containsKey(operationId) && !rosterOperations.containsKey(operationId))
            throw new TitleEditor.EditException("Нет подготовленного или завершённого набора для восстановления");
        if (pendingRecruitments.containsKey(operationId) && (!bridge.persist() || bridge.actionsBlocked()))
            throw new TitleEditor.EditException("Не удалось подтвердить подготовленный набор армии");
        Army result = completePendingRecruitment(operationId);
        if (!bridge.persist() || bridge.actionsBlocked())
            throw new TitleEditor.EditException("Восстановленный набор не прошёл финальную проверку сохранения");
        return result;
    }

    /**
     * Stable identity for an autonomous composition or movement order. Merge pair IDs are
     * normalized so iteration order cannot allocate two receipts for the same pair.
     * Movement identity includes origin, target and prior army state so a later replanning
     * after a battle/stop is distinct from replaying the earlier route.
     */
    public static String autonomousArmyActionRequestId(long worldDay, String realm, String operation,
                                                       int armyId, int otherArmyId, int origin,
                                                       int target, String priorState) {
        if (worldDay < 0 || realm == null || realm.isBlank() || operation == null
                || armyId <= 0 || otherArmyId < 0 || origin < 0 || target < 0)
            throw new IllegalArgumentException("Invalid autonomous army order identity");
        String state = priorState == null ? "" : priorState;
        if (state.length() > 256) throw new IllegalArgumentException("Autonomous army order state is too long");
        String canonical;
        if ("merge".equals(operation)) {
            if (otherArmyId <= 0 || otherArmyId == armyId || origin != 0 || target != 0 || !state.isEmpty())
                throw new IllegalArgumentException("Invalid autonomous merge identity");
            int first = Math.min(armyId, otherArmyId), second = Math.max(armyId, otherArmyId);
            canonical = worldDay + "|" + realm + "|merge|" + first + "|" + second;
        } else if ("move".equals(operation)) {
            if (otherArmyId != 0 || target <= 0)
                throw new IllegalArgumentException("Invalid autonomous movement identity");
            canonical = worldDay + "|" + realm + "|move|" + armyId + "|" + origin + "|" + target + "|" + state;
        } else {
            throw new IllegalArgumentException("Unsupported autonomous army order: " + operation);
        }
        return "ai-order:" + UUID.nameUUIDFromBytes(canonical.getBytes(StandardCharsets.UTF_8));
    }

    /** Returns the prior result, or null for a new operation; payload collisions fail closed. */
    private String priorArmyActionResult(String operationId, String fingerprint) {
        String prior = rosterOperations.get(operationId);
        if (prior == null) return null;
        String prefix = "army-action/v1|" + fingerprint + "|";
        if (!prior.startsWith(prefix))
            throw new IllegalStateException("Army action request ID was reused with a different payload: " + operationId);
        return prior.substring(prefix.length());
    }

    private void rememberArmyAction(String operationId, String fingerprint, String result) {
        if (rosterOperations.size() >= MAX_ROSTER_OPERATIONS)
            throw new IllegalStateException("Army action receipt limit reached; reconcile/compact before another command");
        rosterOperations.put(operationId, "army-action/v1|" + fingerprint + "|" + result);
    }

    private void requireReceiptCapacity() {
        if (rosterOperations.size() + pendingRecruitments.size() >= MAX_ROSTER_OPERATIONS)
            throw new IllegalStateException("Army operation journal is full; reconcile/compact before another command");
    }

    public void loadUnits(String json) { Map<String, UnitType> m = UnitType.parse(json); if (!m.isEmpty()) { types.clear(); types.putAll(m); } }

    public final Economy eco = new Economy(this);
    void log(String s) { say(s); }

    private void say(String s) { events.add("[день " + war.day + "] " + s); while (events.size() > 120) events.remove(0); }

    // ------------------------------------------------------------------ земли и ресурсы

    /** Баронства государства (потомки его титулов). */
    public List<Integer> baroniesOf(String realm) {
        return baronyCache.computeIfAbsent(realm, r -> {
            List<Integer> out = new ArrayList<>();
            TitleData.Realm re = d().realms.get(r);
            if (re == null) return out;
            Deque<TitleData.Title> q = new ArrayDeque<>();
            for (String k : re.titleKeys) { TitleData.Title t = d().byKey(k); if (t != null) q.add(t); }
            Set<Integer> seen = new HashSet<>();
            while (!q.isEmpty()) {
                TitleData.Title t = q.poll();
                if (!seen.add(t.id)) continue;
                if (t.tier == 0) out.add(t.id);
                for (int c : t.children) { TitleData.Title ch = d().get(c); if (ch != null) q.add(ch); }
            }
            return out;
        });
    }

    public void invalidate() { baronyCache.clear(); owners.clear(); }

    private final Map<Integer, String> owners = new HashMap<>();

    /** Кто владеет баронством (с учётом того, что вассал - отдельное государство). */
    public String ownerOf(int barony) {
        return owners.computeIfAbsent(barony, id -> { TitleData.Realm r = war.ownerOf(d().get(id)); return r == null ? "" : r.id; });
    }

    public double levyCap(String realm) { return LEVY_PER_BARONY * baroniesOf(realm).size(); }

    public double pool(String realm) { return pool.computeIfAbsent(realm, r -> levyCap(r)); }

    /**
     * Canonical realm wealth is held by TreasuryLedger in silver; this adapter preserves
     * ArmyEngine's historic gold-facing API and migrates a wf_army/1 balance exactly once.
     */
    public double gold(String realm) {
        if (realm == null || realm.isBlank()) return 0;
        Double legacy = gold.remove(realm);
        if (legacy != null) TreasuryApi.migrateLegacyRealmBalance(realm, legacy);
        TreasuryApi.ensureRealmAccount(realm, legacy == null ? START_GOLD : 0);
        return TreasuryApi.netBalance(realm);
    }

    boolean postGoldDelta(String realm, double delta, String category, String reference) {
        long minute = WorldForgeApi.clock().worldMinute();
        return TreasuryApi.postDeltaOnce(realm, delta, category, reference, minute);
    }

    public int capital(String realm) {
        TitleData.Realm re = d().realms.get(realm);
        if (re != null) for (String k : re.titleKeys) {
            TitleData.Title t = d().byKey(k);
            while (t != null && t.tier > 0 && t.children.length > 0) t = d().get(t.children[0]);
            if (t != null && t.tier == 0) return t.id;
        }
        List<Integer> b = baroniesOf(realm);
        return b.isEmpty() ? 0 : b.get(0);
    }

    public String title(int id) { TitleData.Title t = d().get(id); return t == null ? "#" + id : t.name; }

    public String realmName(String id) { TitleData.Realm r = d().realms.get(id); return r == null ? id : r.name; }

    public List<Army> armiesOf(String realm) {
        List<Army> l = new ArrayList<>();
        for (Army a : armies.values()) if (a.realm.equals(realm)) l.add(a);
        return l;
    }

    // ------------------------------------------------------------------ набор

    /** Стоимость найма в золоте (ополчение бесплатно). */
    public double cost(String type, int n, boolean merc) { UnitType u = types.get(type); return u == null || (u.levy && !merc) ? 0 : u.cost * n * (merc ? 2 : 1) / 10.0; }

    private Army armyAt(String realm, int loc, boolean merc) {
        for (Army a : armies.values()) if (a.realm.equals(realm) && a.location == loc && !a.moving() && a.mercenary == merc) return a;
        Army a = new Army(nextArmy++, realm, (armiesOf(realm).size() + 1) + "-я армия", loc);
        a.mercenary = merc;
        TitleData.Realm re = d().realms.get(realm);
        if (re != null && re.props.get("council.commander") instanceof Number n) a.martial = (int) Math.round(n.doubleValue());   // мягкая связь с wf-people: маршал и правитель
        armies.put(a.id, a);
        return a;
    }

    /**
     * Stages a player-requested recruitment intent. Caller must durably persist this snapshot
     * before completePendingRecruitment is allowed to debit the treasury or mutate the roster.
     */
    public synchronized String stageRecruitment(String requestId, String kind, String realm, String type, int n) {
        if (!"raise".equals(kind) && !"hire".equals(kind))
            throw new TitleEditor.EditException("Неизвестный тип набора армии: " + kind);
        if (realm == null || realm.isBlank()) throw new TitleEditor.EditException("Не выбрано государство");
        if (type == null || !type.matches("[a-z0-9_.:-]{1,64}"))
            throw new TitleEditor.EditException("Некорректный тип отряда");
        if (n <= 0 || n > 1_000_000) throw new TitleEditor.EditException("Нужно положительное число в допустимом диапазоне");

        String operationId = armyActionKey(requestId);
        String fingerprint = armyActionFingerprint(kind, realm, type, Integer.toString(n));
        String prior = priorArmyActionResult(operationId, fingerprint);
        if (prior != null) return operationId;
        PendingRecruitment existing = pendingRecruitments.get(operationId);
        if (existing != null) {
            if (!existing.fingerprint().equals(fingerprint))
                throw new IllegalStateException("Army recruitment request ID collision: " + operationId);
            return operationId; // A prepared transaction may already have posted its debit; do not re-check balance.
        }

        UnitType unit = types.get(type);
        if (unit == null) throw new TitleEditor.EditException("Нет типа отряда " + type);
        int capital = capital(realm);
        if (capital == 0) throw new TitleEditor.EditException("У государства нет земель");
        double amount = cost(type, n, "hire".equals(kind));
        if ("raise".equals(kind) && unit.levy && pool(realm) + 1e-9 < n)
            throw new TitleEditor.EditException("Не хватает людей в ополчении: " + (int) pool(realm) + " из " + n);
        if (gold(realm) + 1e-9 < amount)
            throw new TitleEditor.EditException("Не хватает золота: " + (int) gold(realm) + " из " + Math.ceil(amount));
        requireReceiptCapacity();
        pendingRecruitments.put(operationId, new PendingRecruitment(operationId, fingerprint, kind, realm, type, n));
        return operationId;
    }

    /** Completes one persisted recruitment intent. Treasury references make payment replay-safe after restart. */
    public synchronized Army completePendingRecruitment(String operationId) {
        PendingRecruitment pending = pendingRecruitments.get(operationId);
        if (pending == null) {
            String receipt = rosterOperations.get(operationId);
            if (receipt == null || !receipt.startsWith("army-action/v1|"))
                throw new TitleEditor.EditException("Незавершённый приказ набора не найден");
            int separator = receipt.lastIndexOf('|');
            int armyId;
            try { armyId = Integer.parseInt(receipt.substring(separator + 1)); }
            catch (RuntimeException ex) { throw new IllegalStateException("Повреждена квитанция набора армии", ex); }
            return army(armyId);
        }

        UnitType unit = types.get(pending.type());
        if (unit == null) throw new TitleEditor.EditException("Тип армии больше не существует: " + pending.type());
        boolean mercenary = "hire".equals(pending.kind());
        double amount = cost(pending.type(), pending.count(), mercenary);
        if (!mercenary && unit.levy && pool(pending.realm()) + 1e-9 < pending.count())
            throw new TitleEditor.EditException("После подготовки приказа изменился запас ополчения");
        int capital = capital(pending.realm());
        if (capital == 0) throw new TitleEditor.EditException("У государства больше нет земель для размещения армии");
        // Do not pre-check the balance here: after a crash the exact TreasuryLedger receipt may
        // already exist and must replay successfully even though the debit reduced the balance.
        if (amount > 1e-9 && !postGoldDelta(pending.realm(), -amount,
                mercenary ? "army-mercenary-hiring" : "army-recruitment",
                "army-action-treasury:" + pending.operationId()))
            throw new TitleEditor.EditException("Казна отклонила оплату набора армии");

        if (!mercenary && unit.levy) pool.put(pending.realm(), pool(pending.realm()) - pending.count());
        Army army = armyAt(pending.realm(), capital, mercenary);
        army.add(pending.type(), pending.count());
        rememberArmyAction(pending.operationId(), pending.fingerprint(), Integer.toString(army.id));
        pendingRecruitments.remove(pending.operationId());
        say(realmName(pending.realm()) + (mercenary ? " нанимает " : " набирает ")
                + pending.count() + " " + unit.name.toLowerCase());
        return army;
    }

    public synchronized List<String> pendingRecruitmentIds() {
        return List.copyOf(pendingRecruitments.keySet());
    }

    /**
     * Executes autonomous or scripted recruitment through the same durable intent/debit/roster
     * protocol as player commands. The persistence bridge checkpoints the prepared intent before
     * TreasuryLedger is touched and checkpoints the completed army receipt afterwards.
     */
    public synchronized Army recruitWithPersistence(String requestId, String kind, String realm,
                                                     String type, int count) {
        PersistenceBridge bridge = persistenceBridge;
        if (bridge == null)
            throw new TitleEditor.EditException("Для автономного набора не установлен durable persistence bridge");
        if (bridge.actionsBlocked())
            throw new TitleEditor.EditException("Набор армии заблокирован до восстановления стратегического сохранения");
        String operationId = stageRecruitment(requestId, kind, realm, type, count);
        if (!bridge.persist() || bridge.actionsBlocked())
            throw new TitleEditor.EditException("Не удалось сохранить intent набора армии; оплата не выполнялась");
        Army result = completePendingRecruitment(operationId);
        if (!bridge.persist() || bridge.actionsBlocked())
            throw new TitleEditor.EditException("Набор применён в памяти, но финальный checkpoint не подтверждён; операция будет восстановлена из intent");
        return result;
    }



    /** Набрать n человек типа type в столице. Ополченцы тратят запас людей, остальные - золото (n/10 * цена). */
    public Army raise(String realm, String type, int n) {
        UnitType u = types.get(type);
        if (u == null) throw new TitleEditor.EditException("Нет типа отряда " + type);
        if (n <= 0) throw new TitleEditor.EditException("Нужно положительное число");
        if (pool(realm) < n) throw new TitleEditor.EditException("Не хватает людей в ополчении: " + (int) pool(realm) + " из " + n);
        double c = cost(type, n, false);
        if (gold(realm) < c) throw new TitleEditor.EditException("Не хватает золота: " + (int) gold(realm) + " из " + Math.ceil(c));
        int cap = capital(realm);
        if (cap == 0) throw new TitleEditor.EditException("У государства нет земель");
        if (c > 0 && !postGoldDelta(realm, -c, "army-recruitment", "army-recruit:" + nextArmy + ":" + type + ":" + n))
            throw new TitleEditor.EditException("Казна отклонила оплату набора армии");
        pool.put(realm, pool(realm) - n);
        Army a = armyAt(realm, cap, false);
        a.add(type, n);
        say(realmName(realm) + " набирает " + n + " " + u.name.toLowerCase());
        return a;
    }

    /** Нанять наёмников: дорого (x2), не тратит запас людей, содержание x2. */
    public Army hire(String realm, String type, int n) {
        UnitType u = types.get(type);
        if (u == null) throw new TitleEditor.EditException("Нет типа отряда " + type);
        if (n <= 0) throw new TitleEditor.EditException("Нужно положительное число");
        int cap = capital(realm);
        if (cap == 0) throw new TitleEditor.EditException("У государства нет земель для размещения наёмников");
        double c = Math.max(1, cost(type, n, true));
        if (gold(realm) < c) throw new TitleEditor.EditException("Не хватает золота: " + (int) gold(realm) + " из " + Math.ceil(c));
        if (!postGoldDelta(realm, -c, "army-mercenary-hiring", "army-mercenary:" + nextArmy + ":" + type + ":" + n))
            throw new TitleEditor.EditException("Казна отклонила оплату наёмников");
        Army a = armyAt(realm, cap, true);
        a.add(type, n);
        say(realmName(realm) + " нанимает " + n + " " + u.name.toLowerCase() + " (наёмники)");
        return a;
    }

    /** Creates an explicitly placed campaign army for administrator-authored scenarios. No treasury or levy is consumed. */
    public synchronized Army createScenarioArmy(String realm, int location, String name, Map<String, Integer> roster) {
        if (realm == null || realm.isBlank() || !d().realms.containsKey(realm))
            throw new TitleEditor.EditException("Неизвестное государство для сценарной армии");
        TitleData.Title place = d().get(location);
        if (place == null || place.tier != 0 || d().realmOf(place) == null || !realm.equals(d().realmOf(place).id))
            throw new TitleEditor.EditException("Точка размещения должна быть баронством выбранного государства");
        if (roster == null || roster.isEmpty() || roster.size() > 32)
            throw new TitleEditor.EditException("Состав армии должен содержать от 1 до 32 типов войск");
        int total = 0;
        for (Map.Entry<String, Integer> entry : roster.entrySet()) {
            String type = entry.getKey(); Integer count = entry.getValue();
            if (type == null || !types.containsKey(type) || count == null || count <= 0 || count > 100_000)
                throw new TitleEditor.EditException("Некорректный тип или численность войск");
            if (total > 100_000 - count) throw new TitleEditor.EditException("Сценарная армия превышает 100000 бойцов");
            total += count;
        }
        String armyName = name == null ? "" : name.trim();
        if (armyName.isEmpty()) armyName = "Сценарная армия " + nextArmy;
        if (armyName.length() > 64 || armyName.indexOf('\n') >= 0 || armyName.indexOf('\r') >= 0)
            throw new TitleEditor.EditException("Название армии должно быть не длиннее 64 символов");
        Army army = new Army(nextArmy++, realm, armyName, location);
        roster.forEach(army::add);
        armies.put(army.id, army);
        invalidate();
        return army;
    }


    /**
     * Detaches the exact newly recruited composition into its own strategic army.
     * Recruitment receipts remain attached to the source roster, while this stable
     * operation receipt makes the resulting army identity replay-safe.
     */
    public synchronized Army separateCompositionOnce(String requestId, int sourceArmyId, String realm,
                                                       String name, Map<String, Integer> composition) {
        return separateCompositionOnceInternal(requestId, sourceArmyId, realm, name, composition, null);
    }

    /** Splits a real roster into a typed independent formation without creating duplicate manpower. */
    public synchronized Army separateFormationOnce(String requestId, int sourceArmyId, String realm,
                                                   String name, Army.FormationKind kind,
                                                   Map<String, Integer> composition) {
        if (kind == null) throw new TitleEditor.EditException("Не указан тип соединения");
        return separateCompositionOnceInternal(requestId, sourceArmyId, realm, name, composition, kind);
    }

    private Army separateCompositionOnceInternal(String requestId, int sourceArmyId, String realm,
                                                  String name, Map<String, Integer> composition,
                                                  Army.FormationKind kind) {
        String operationId = armyActionKey(requestId);
        TreeMap<String, Integer> ordered = new TreeMap<>();
        if (composition == null || composition.isEmpty() || composition.size() > 32)
            throw new TitleEditor.EditException("Состав новой армии пуст или слишком велик");
        for (var entry : composition.entrySet()) {
            if (entry.getKey() == null || !types.containsKey(entry.getKey())
                    || entry.getValue() == null || entry.getValue() <= 0)
                throw new TitleEditor.EditException("Некорректный состав новой армии");
            ordered.put(entry.getKey(), entry.getValue());
        }
        String fingerprint = kind == null
                ? armyActionFingerprint("separate-composition", realm, Integer.toString(sourceArmyId),
                        name == null ? "" : name, Json.write(ordered))
                : armyActionFingerprint("separate-formation", kind.name(), realm, Integer.toString(sourceArmyId),
                        name == null ? "" : name, Json.write(ordered));
        String prior = priorArmyActionResult(operationId, fingerprint);
        if (prior != null) return army(Integer.parseInt(prior));
        requireReceiptCapacity();
        Army source = army(sourceArmyId);
        if (!Objects.equals(source.realm, realm) || source.moving() || source.siegeTitle != 0)
            throw new TitleEditor.EditException("Исходная армия изменила государство, движется или участвует в осаде");
        for (var entry : ordered.entrySet())
            if (source.count(entry.getKey()) < entry.getValue())
                throw new TitleEditor.EditException("В исходном соединении не хватает " + types.get(entry.getKey()).name);
        String armyName = name == null ? "" : name.trim();
        if (armyName.isEmpty()) armyName = "Армия " + nextArmy;
        if (armyName.length() > 64 || armyName.indexOf('\n') >= 0 || armyName.indexOf('\r') >= 0)
            throw new TitleEditor.EditException("Название армии должно быть не длиннее 64 символов");
        Army formed = new Army(nextArmy++, realm, armyName, source.location);
        formed.formationKind = kind == null ? Army.FormationKind.ARMY : kind;
        formed.martial = source.martial;
        for (var entry : ordered.entrySet()) {
            source.units.merge(entry.getKey(), -entry.getValue(), Integer::sum);
            if (source.count(entry.getKey()) <= 0) source.units.remove(entry.getKey());
            formed.add(entry.getKey(), entry.getValue());
        }
        armies.put(formed.id, formed);
        rememberArmyAction(operationId, fingerprint, Integer.toString(formed.id));
        invalidate();
        PersistenceBridge bridge = persistenceBridge;
        if (bridge == null || bridge.actionsBlocked() || !bridge.persist() || bridge.actionsBlocked())
            throw new TitleEditor.EditException("Новая армия сформирована в памяти, но checkpoint не подтверждён");
        return formed;
    }

    public Army army(int id) { Army a = armies.get(id); if (a == null) throw new TitleEditor.EditException("Нет армии " + id); return a; }

    /**
     * Applies a strategic roster delta exactly once. The operation receipt is part of
     * wf_army.json, so a physical soldier that survives a crash during demobilization
     * cannot be credited to the abstract army twice.
     *
     * @return true when the roster changed; false when the same operation was already committed
     */
    public synchronized boolean applyRosterDeltaOnce(String operationId, int armyId, Map<String, Integer> delta) {
        if (operationId == null || !operationId.matches("[A-Za-z0-9_.:-]{1,128}"))
            throw new IllegalArgumentException("Invalid army roster operation id");
        if (armyId <= 0 || delta == null || delta.isEmpty() || delta.size() > 64)
            throw new IllegalArgumentException("Invalid army roster delta");

        TreeMap<String, Integer> normalized = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : delta.entrySet()) {
            String type = entry.getKey();
            Integer amount = entry.getValue();
            if (type == null || !type.matches("[a-z0-9_.:-]{1,64}") || amount == null
                    || amount == 0 || Math.abs((long) amount) > 1_000_000_000L)
                throw new IllegalArgumentException("Invalid army roster delta entry");
            normalized.put(type, amount);
        }

        StringBuilder canonical = new StringBuilder().append(armyId);
        for (Map.Entry<String, Integer> entry : normalized.entrySet())
            canonical.append('|').append(entry.getKey()).append(':').append(entry.getValue());
        String payload = canonical.toString();

        String prior = rosterOperations.get(operationId);
        if (prior != null) {
            if (!prior.equals(payload))
                throw new IllegalStateException("Army roster operation id was reused with a different payload: " + operationId);
            return false;
        }
        if (rosterOperations.size() >= MAX_ROSTER_OPERATIONS)
            throw new IllegalStateException("Army roster receipt limit reached; reconcile/compact receipts before another transition");

        Army target = armies.get(armyId);
        if (target == null) throw new IllegalArgumentException("Нет армии " + armyId);

        Map<String, Integer> next = new TreeMap<>();
        for (Map.Entry<String, Integer> entry : normalized.entrySet()) {
            long value = (long) target.units.getOrDefault(entry.getKey(), 0) + entry.getValue();
            if (value < 0 || value > Integer.MAX_VALUE)
                throw new IllegalArgumentException("Army roster delta would create an invalid count for " + entry.getKey());
            next.put(entry.getKey(), (int) value);
        }

        for (Map.Entry<String, Integer> entry : next.entrySet()) {
            if (entry.getValue() == 0) target.units.remove(entry.getKey());
            else target.units.put(entry.getKey(), entry.getValue());
        }
        rosterOperations.put(operationId, payload);
        return true;
    }

    /** Read-only durable receipt lookup used to reconcile late-loaded physical troop chunks. */
    public synchronized boolean hasRosterOperation(String operationId) {
        return operationId != null && rosterOperations.containsKey(operationId);
    }

    private Army own(int id, String realm) {
        Army a = army(id);
        if (realm != null && !a.realm.equals(realm)) throw new TitleEditor.EditException("Это армия другого государства");
        return a;
    }

    private boolean hasActiveSiege(Army army) {
        if (army.siegeTitle != 0) return true;
        for (double[] siege : sieges.values())
            if (siege != null && siege.length > 0 && (int) siege[0] == army.id) return true;
        return false;
    }

    private void disbandInternal(int id, String realm) {
        Army army = own(id, realm);
        if (army.moving() || hasActiveSiege(army))
            throw new TitleEditor.EditException("Сначала остановите армию и завершите осаду");
        if (!army.mercenary) {
            long levy = army.units.entrySet().stream()
                    .filter(entry -> types.get(entry.getKey()) != null && types.get(entry.getKey()).levy)
                    .mapToLong(Map.Entry::getValue).sum();
            pool.put(army.realm, Math.min(levyCap(army.realm), pool(army.realm) + levy));
        }
        armies.remove(id);
        sieges.values().removeIf(siege -> (int) siege[0] == id);
    }

    public void disband(int id, String realm) { disbandInternal(id, realm); }

    public synchronized boolean disbandOnce(String requestId, int id, String realm) {
        String operationId = armyActionKey(requestId);
        String fingerprint = armyActionFingerprint("disband", realm, Integer.toString(id));
        String prior = priorArmyActionResult(operationId, fingerprint);
        if (prior != null) return false;
        requireReceiptCapacity();
        disbandInternal(id, realm);
        rememberArmyAction(operationId, fingerprint, "done");
        return true;
    }

    private void mergeInternal(int into, int from, String realm) {
        Army target = own(into, realm), source = own(from, realm);
        if (target == source) throw new TitleEditor.EditException("Нельзя слить армию с самой собой");
        if (target.moving() || source.moving() || hasActiveSiege(target) || hasActiveSiege(source))
            throw new TitleEditor.EditException("Для слияния обе армии должны стоять вне осады");
        if (target.location != source.location) throw new TitleEditor.EditException("Армии должны стоять в одном месте");
        if (target.mercenary != source.mercenary) throw new TitleEditor.EditException("Наёмников нельзя сливать с войском");
        long targetMen = target.men(), sourceMen = source.men(), totalMen = targetMen + sourceMen;
        if (totalMen <= 0 || totalMen > Integer.MAX_VALUE * 64L)
            throw new TitleEditor.EditException("Недопустимая общая численность армии");
        for (Map.Entry<String, Integer> entry : source.units.entrySet()) {
            long next = (long) target.units.getOrDefault(entry.getKey(), 0) + entry.getValue();
            if (next > Integer.MAX_VALUE) throw new TitleEditor.EditException("Переполнение численности типа " + entry.getKey());
        }
        double targetWeight = targetMen / (double) totalMen;
        double sourceWeight = sourceMen / (double) totalMen;
        target.morale = Math.max(0, Math.min(1, target.morale * targetWeight + source.morale * sourceWeight));
        target.supply = Math.max(0, Math.min(1, target.supply * targetWeight + source.supply * sourceWeight));
        if (target.commander == null || target.commander.isBlank()) target.commander = source.commander == null ? "" : source.commander;
        if (target.commanderGlobalId == null || target.commanderGlobalId.isBlank())
            target.setCommanderGlobalId(source.commanderGlobalId);
        target.martial = Math.max(target.martial, source.martial);
        for (Map.Entry<String, Integer> entry : source.units.entrySet()) target.add(entry.getKey(), entry.getValue());
        armies.remove(from);
        sieges.values().removeIf(siege -> (int) siege[0] == from);
    }

    public void merge(int into, int from, String realm) { mergeInternal(into, from, realm); }

    public synchronized Army mergeOnce(String requestId, int into, int from, String realm) {
        String operationId = armyActionKey(requestId);
        String fingerprint = armyActionFingerprint("merge", realm, Integer.toString(into), Integer.toString(from));
        String prior = priorArmyActionResult(operationId, fingerprint);
        if (prior != null) return army(Integer.parseInt(prior));
        requireReceiptCapacity();
        mergeInternal(into, from, realm);
        rememberArmyAction(operationId, fingerprint, Integer.toString(into));
        return army(into);
    }

    private Army splitInternal(int id, String type, int n, String realm) {
        Army source = own(id, realm);
        if (source.moving() || hasActiveSiege(source))
            throw new TitleEditor.EditException("Для разделения армия должна стоять вне осады");
        if (n <= 0 || source.count(type) < n) throw new TitleEditor.EditException("В армии нет столько: " + type);
        if (n >= source.men()) throw new TitleEditor.EditException("Нельзя оставить исходную армию без войск");
        if (nextArmy <= 0 || nextArmy == Integer.MAX_VALUE) throw new TitleEditor.EditException("Достигнут предел ID стратегических армий");
        source.units.merge(type, -n, Integer::sum);
        if (source.units.get(type) == 0) source.units.remove(type);
        Army split = new Army(nextArmy++, source.realm, (armiesOf(source.realm).size() + 1) + "-я армия", source.location);
        split.mercenary = source.mercenary;
        split.martial = source.martial;
        // A split preserves command authority by UUID without pinning the commander object.
        split.commander = source.commander == null ? "" : source.commander;
        split.setCommanderGlobalId(source.commanderGlobalId);
        split.morale = source.morale;
        split.supply = source.supply;
        split.add(type, n);
        armies.put(split.id, split);
        return split;
    }

    /** Отделить часть армии; оба соединения сохраняют боеспособность, снабжение и принадлежность. */
    public Army split(int id, String type, int n, String realm) { return splitInternal(id, type, n, realm); }

    public synchronized Army splitOnce(String requestId, int id, String type, int n, String realm) {
        String operationId = armyActionKey(requestId);
        String fingerprint = armyActionFingerprint("split", realm, Integer.toString(id), type, Integer.toString(n));
        String prior = priorArmyActionResult(operationId, fingerprint);
        if (prior != null) return army(Integer.parseInt(prior));
        requireReceiptCapacity();
        Army split = splitInternal(id, type, n, realm);
        rememberArmyAction(operationId, fingerprint, Integer.toString(split.id));
        return split;
    }

    public synchronized boolean moveOnce(String requestId, int id, int target, String realm) {
        String operationId = armyActionKey(requestId);
        String fingerprint = armyActionFingerprint("move", realm, Integer.toString(id), Integer.toString(target));
        if (priorArmyActionResult(operationId, fingerprint) != null) return false;
        requireReceiptCapacity();
        move(id, target, realm);
        rememberArmyAction(operationId, fingerprint, Integer.toString(id));
        return true;
    }

    public synchronized void stopOnce(String requestId, int id, String realm) {
        String operationId = armyActionKey(requestId);
        String fingerprint = armyActionFingerprint("stop", realm, Integer.toString(id));
        if (priorArmyActionResult(operationId, fingerprint) != null) return;
        requireReceiptCapacity();
        stop(id, realm);
        rememberArmyAction(operationId, fingerprint, Integer.toString(id));
    }

    // ------------------------------------------------------------------ движение

    private int[] nb(int t) { TitleData.Title x = d().get(t); return x == null ? new int[0] : x.neighbors; }

    /** Кратчайший путь по баронствам (без начала); пусто - нет пути. */
    public List<Integer> route(int from, int to) {
        if (from == to) return new ArrayList<>();
        Map<Integer, Integer> prev = new HashMap<>();
        Deque<Integer> q = new ArrayDeque<>();
        prev.put(from, 0);
        q.add(from);
        while (!q.isEmpty()) {
            int c = q.poll();
            if (c == to) break;
            for (int n : nb(c)) if (!prev.containsKey(n)) { prev.put(n, c); q.add(n); }
        }
        if (!prev.containsKey(to)) return new ArrayList<>();
        LinkedList<Integer> p = new LinkedList<>();
        for (int c = to; c != from; c = prev.get(c)) p.addFirst(c);
        return p;
    }

    /** Приказ идти в баронство. */
    public void move(int id, int target, String realm) {
        Army a = own(id, realm);
        TitleData.Title t = d().get(target);
        if (t == null || t.tier != 0) throw new TitleEditor.EditException("Армии ходят по баронствам");
        List<Integer> p = route(a.location, target);
        if (p.isEmpty() && a.location != target) throw new TitleEditor.EditException("Нет пути в " + t.name);
        a.path.clear();
        a.path.addAll(p);
        endSiege(a);
        a.lastEvent = p.isEmpty() ? "стоит" : "идёт в " + t.name;
    }

    public void stop(int id, String realm) { Army a = own(id, realm); a.path.clear(); a.lastEvent = "стоит"; }

    private void endSiege(Army a) {
        if (a.siegeTitle != 0) { sieges.remove(a.siegeTitle); a.siegeTitle = 0; }
    }

    // ------------------------------------------------------------------ отношения

    /** Активная война, в которой a и b на разных сторонах. */
    public War enemyWar(String a, String b) {
        if (a.isEmpty() || b.isEmpty() || a.equals(b)) return null;
        for (War w : war.wars.values()) {
            if (!w.active) continue;
            War.Side sa = w.sides.get(a), sb = w.sides.get(b);
            if (sa != null && sb != null && sa != sb) return w;
        }
        return null;
    }

    // ------------------------------------------------------------------ ход времени

    public void tick(double days) {
        if (!Double.isFinite(days) || days <= 0) return;
        if (days > 3650) throw new IllegalArgumentException("За один вызов можно обработать не более 3650 игровых дней");
        dayAccumulator += days;
        long wholeDays = (long) Math.floor(dayAccumulator);
        if (wholeDays <= 0) return;
        dayAccumulator -= wholeDays;
        long target = war.day + wholeDays;
        while (war.day < target) {
            if (war.day % 30 == 0) invalidate();
            upkeep();
            movement();
            supplies();
            battles();
            sieges();
            if (ai && war.day % 2 == 0) aiTurn();
            war.tick(1);
            armies.values().removeIf(a -> a.men() <= 0);
        }
    }

    // ---- торговые договоры: взаимный доход золота, пока нет войны между сторонами
    public final Set<String> pacts = new TreeSet<>();
    public static final double PACT_RATE = 0.12;

    private static String pk(String a, String b) { return a.compareTo(b) < 0 ? a + "|" + b : b + "|" + a; }
    public boolean hasPact(String a, String b) { return pacts.contains(pk(a, b)); }
    public Set<String> partners(String r) {
        Set<String> out = new TreeSet<>();
        for (String k : pacts) { String[] p = k.split("\\|"); if (p[0].equals(r)) out.add(p[1]); else if (p[1].equals(r)) out.add(p[0]); }
        return out;
    }
    /** Доход каждой стороны в день: растёт с корнем из произведения числа баронств сторон. */
    public double pactIncome(String a, String b) { return PACT_RATE * Math.sqrt((double) Math.max(1, baroniesOf(a).size()) * Math.max(1, baroniesOf(b).size())); }
    public double pactIncome(String r) { double t = 0; for (String o : partners(r)) t += pactIncome(r, o); return t; }

    /** Предложение торгового договора: принимается, если отношение другой стороны не хуже нуля и войны нет. Возвращает причину отказа или null. */
    public String proposePact(String from, String to) {
        if (from.equals(to) || !d().realms.containsKey(from) || !d().realms.containsKey(to)) throw new TitleEditor.EditException("Нужно другое государство");
        if (hasPact(from, to)) throw new TitleEditor.EditException("Договор уже есть");
        if (war.warBetween(from, to) != null) return "Идёт война";
        Attitude at = Attitude.of(war, to, from);
        if (at.total < -10) return "Недоверие (" + at.total + ")";
        pacts.add(pk(from, to));
        say("Торговый договор: " + realmName(from) + " и " + realmName(to));
        return null;
    }
    public void cancelPact(String a, String b) {
        if (!pacts.remove(pk(a, b))) throw new TitleEditor.EditException("Договора нет");
        say("Торговый договор расторгнут: " + realmName(a) + " и " + realmName(b));
    }

    private void pactsDaily() {
        for (String k : new ArrayList<>(pacts)) {
            String[] p = k.split("\\|");
            if (war.warBetween(p[0], p[1]) != null) { pacts.remove(k); say("Война разорвала торговый договор: " + realmName(p[0]) + " и " + realmName(p[1])); continue; }
        }
    }

    private void upkeep() {
        pactsDaily();
        Set<String> realms = new LinkedHashSet<>();
        for (TitleData.Realm r : d().realmList()) if (!r.titleKeys.isEmpty()) realms.add(r.id);
        Map<String, List<Army>> armiesByRealm = new HashMap<>();
        for (Army army : armies.values())
            armiesByRealm.computeIfAbsent(army.realm, ignored -> new ArrayList<>()).add(army);
        for (String r : realms) {
            List<Army> realmArmies = armiesByRealm.getOrDefault(r, List.of());
            if (!TreasuryApi.hasRealmAccount(r) && !pool.containsKey(r) && realmArmies.isEmpty() && !isAtWar(r)) continue;
            gold(r);
            double inc = eco.net(r), cost = 0;
            for (Army a : realmArmies) for (Map.Entry<String, Integer> e : a.units.entrySet()) {
                UnitType u = types.get(e.getKey());
                if (u != null) cost += e.getValue() * u.upkeep * (a.mercenary ? 2 : 1) / 10.0;
            }
            double g = inc - cost;
            boolean treasuryPosted = postGoldDelta(r, g, "army-daily-net", "army-day:" + (war.day + 1));
            if (!treasuryPosted) say("Казна " + realmName(r) + " достигла кредитного лимита; армейские расходы не оплачены");
            double cap = levyCap(r);
            pool.put(r, Math.min(cap, pool(r) + cap * POOL_REGEN));
            if (g < 0) for (Army a : realmArmies) {
                a.morale = Math.max(0.1, a.morale - 0.03);
                for (String k : new ArrayList<>(a.units.keySet())) {
                    int left = (int) Math.floor(a.units.get(k) * 0.98);
                    if (left <= 0) a.units.remove(k); else a.units.put(k, left);
                }
            }
        }
    }

    private boolean isAtWar(String r) { for (War w : war.wars.values()) if (w.active && w.sides.containsKey(r)) return true; return false; }

    private void movement() {
        Map<Integer, List<Army>> byLocation = new HashMap<>();
        for (Army army : armies.values())
            byLocation.computeIfAbsent(army.location, ignored -> new ArrayList<>()).add(army);
        for (Army a : armies.values()) {
            if (a.moving()) {
                a.moveAcc += a.speed(types);
                while (a.moveAcc >= 1 && a.moving()) {
                    a.moveAcc -= 1;
                    List<Army> oldLocation = byLocation.get(a.location);
                    if (oldLocation != null) {
                        oldLocation.remove(a);
                        if (oldLocation.isEmpty()) byLocation.remove(a.location);
                    }
                    a.location = a.path.remove(0);
                    byLocation.computeIfAbsent(a.location, ignored -> new ArrayList<>()).add(a);
                    boolean encounteredHostile = hostileArmyAt(a, byLocation);
                    if (encounteredHostile) {
                        // Stop the strategic route before publishing the physical target:
                        // the real troops converge on the encounter barony, never march
                        // through it toward a node behind the opposing army.
                        a.path.clear();
                        a.lastEvent = "встретила врага в " + title(a.location);
                    }
                    ArmyMovementBridge movementBridge = armyMovementBridge;
                    if (movementBridge != null) {
                        // Keep physical troops moving along the same authoritative route.
                        // While the token is between baronies, its next route node is the
                        // current marching target; once stopped/engaged, converge on the
                        // current barony instead.
                        int physicalTarget = a.moving() ? a.path.get(0) : a.location;
                        try {
                            movementBridge.moved(a.id, a.realm, physicalTarget);
                        } catch (RuntimeException failure) {
                            throw new IllegalStateException("Physical army march synchronization failed for army "
                                    + a.id + " toward barony " + physicalTarget, failure);
                        }
                    }
                    if (encounteredHostile) break;
                }
                if (!a.moving()) { a.moveAcc = 0; if (a.lastEvent.startsWith("идёт")) a.lastEvent = "прибыла в " + title(a.location); }
            } else a.morale = Math.min(1.0, a.morale + 0.02);
        }
    }

    private boolean hostileArmyAt(Army a) {
        for (Army b : armies.values()) if (b != a && b.location == a.location && enemyWar(a.realm, b.realm) != null) return true;
        return false;
    }

    private boolean hostileArmyAt(Army army, Map<Integer, List<Army>> byLocation) {
        for (Army other : byLocation.getOrDefault(army.location, List.of()))
            if (other != army && enemyWar(army.realm, other.realm) != null) return true;
        return false;
    }

    // ------------------------------------------------------------------ сражения

    private record BattlePlan(War war, int location, War.Side sideOfA,
                              List<Army> sideA, List<Army> sideB, boolean defenderA) {}

    private void battles() {
        Map<Integer, List<Army>> byLoc = new LinkedHashMap<>();
        for (Army a : armies.values()) byLoc.computeIfAbsent(a.location, k -> new ArrayList<>()).add(a);

        // Battles at different baronies are independent: capture all immutable inputs
        // before applying any outcome, then cross JNI once for the complete strategic day.
        List<BattlePlan> plans = new ArrayList<>();
        for (Map.Entry<Integer, List<Army>> entry : byLoc.entrySet()) {
            List<Army> here = entry.getValue();
            if (here.size() < 2) continue;
            boolean done = false;
            for (Army a : here) {
                if (done) break;
                for (Army b : here) {
                    if (a.men() <= 0 || b.men() <= 0) continue;
                    War activeWar = enemyWar(a.realm, b.realm);
                    if (activeWar == null) continue;
                    War.Side sideOfA = activeWar.sides.get(a.realm);
                    List<Army> sideA = new ArrayList<>(), sideB = new ArrayList<>();
                    for (Army candidate : here) {
                        War.Side side = activeWar.sides.get(candidate.realm);
                        if (candidate.men() <= 0 || side == null) continue;
                        (side == sideOfA ? sideA : sideB).add(candidate);
                    }
                    boolean defenderA = sideA.stream().anyMatch(x -> x.realm.equals(ownerOf(entry.getKey())))
                            || !sideA.stream().anyMatch(Army::moving) && sideB.stream().anyMatch(Army::moving);
                    plans.add(new BattlePlan(activeWar, entry.getKey(), sideOfA,
                            List.copyOf(sideA), List.copyOf(sideB), defenderA));
                    done = true;
                    break;
                }
            }
        }
        if (plans.isEmpty()) return;

        // Offer encounters to the physical Minecraft battle layer before any strategic
        // casualty calculation. Once accepted, the tactical layer exclusively owns the
        // outcome and must later commit its result through the campaign result API.
        TacticalBattleBridge bridge = tacticalBattleBridge;
        List<BattlePlan> strategicPlans = new ArrayList<>(plans.size());
        for (BattlePlan plan : plans) {
            if (bridge == null) {
                strategicPlans.add(plan);
                continue;
            }
            TacticalEncounter encounter = tacticalEncounter(plan);
            final boolean accepted;
            try {
                accepted = bridge.request(encounter);
            } catch (RuntimeException failure) {
                // Fail closed: never silently resolve a physical encounter strategically
                // after the tactical provider has partially accepted it.
                throw new IllegalStateException("Tactical battle bridge failed for " + encounter.id(), failure);
            }
            if (!accepted) strategicPlans.add(plan);
        }
        if (strategicPlans.isEmpty()) return;

        List<ArmyCombatCompute.Battle> requests = new ArrayList<>(strategicPlans.size());
        for (BattlePlan plan : strategicPlans) requests.add(new ArmyCombatCompute.Battle(
                plan.sideA(), plan.sideB(), war.day * 7919L + plan.location(), plan.defenderA()));
        List<ArmyCombatCompute.Result> results = ArmyCombatCompute.trySimulateBatch(requests, types);

        for (int i = 0; i < strategicPlans.size(); i++) {
            BattlePlan plan = strategicPlans.get(i);
            // A missing provider selects the exclusive Java fallback for every battle.
            // A discovered provider failure throws and never mixes Java/Rust ownership.
            fight(plan.war(), plan.location(), plan.sideOfA(), plan.sideA(), plan.sideB(),
                    plan.defenderA(), results == null ? null : results.get(i));
        }
    }

    private TacticalEncounter tacticalEncounter(BattlePlan plan) {
        Map<Integer, Map<String, Integer>> rosterA = snapshotRosters(plan.sideA());
        Map<Integer, Map<String, Integer>> rosterB = snapshotRosters(plan.sideB());
        Map<Integer, String> realmsA = new LinkedHashMap<>(), realmsB = new LinkedHashMap<>();
        for (Army army : plan.sideA()) realmsA.put(army.id, army.realm);
        for (Army army : plan.sideB()) realmsB.put(army.id, army.realm);
        TitleData.Title place = d().get(plan.location());
        String id = "campaign:" + war.day + ":" + plan.war().id + ":" + plan.location();
        return new TacticalEncounter(id, war.day, plan.location(), Integer.toString(plan.war().id),
                plan.sideA().stream().map(army -> army.id).sorted().toList(),
                plan.sideB().stream().map(army -> army.id).sorted().toList(),
                rosterA, rosterB, realmsA, realmsB, plan.defenderA(),
                place == null ? 0 : place.capX, place == null ? 0 : place.capZ);
    }

    /**
     * Applies a completed physical battle exactly once. Casualties are deltas from the
     * immutable encounter rosters; army IDs and realm ownership are revalidated before
     * any campaign state is changed. The existing strategic battle/war ledger remains
     * the single source of truth for campaign consequences.
     */
    public synchronized boolean completeTacticalBattle(TacticalEncounter encounter,
                                                        Map<Integer, Map<String, Integer>> survivorsA,
                                                        Map<Integer, Map<String, Integer>> survivorsB,
                                                        String winnerRealm) {
        if (encounter == null)
            throw new IllegalArgumentException("Missing tactical battle result");
        Map<Integer, Map<String, Integer>> deployedA = new LinkedHashMap<>();
        Map<Integer, Map<String, Integer>> deployedB = new LinkedHashMap<>();
        encounter.sideAArmyIds().forEach(id -> deployedA.put(id, Map.of()));
        encounter.sideBArmyIds().forEach(id -> deployedB.put(id, Map.of()));
        return completeTacticalBattleInternal(encounter, survivorsA, survivorsB, deployedA, deployedB,
                winnerRealm, false, false);
    }

    /**
     * Completes a battle that includes already-mustered physical soldiers. The strategic
     * encounter snapshots remain the debited reserve; deployed rosters are supplied as
     * separately validated additions and are folded back only for survivors.
     */
    public synchronized boolean completeTacticalBattle(TacticalEncounter encounter,
                                                        Map<Integer, Map<String, Integer>> survivorsA,
                                                        Map<Integer, Map<String, Integer>> survivorsB,
                                                        Map<Integer, Map<String, Integer>> deployedA,
                                                        Map<Integer, Map<String, Integer>> deployedB,
                                                        String winnerRealm) {
        return completeTacticalBattleInternal(encounter, survivorsA, survivorsB, deployedA, deployedB,
                winnerRealm, true, false);
    }

    /** Allows a realm whose only surviving physical defenders are in a fort garrison to win. */
    public synchronized boolean completeTacticalBattle(TacticalEncounter encounter,
                                                        Map<Integer, Map<String, Integer>> survivorsA,
                                                        Map<Integer, Map<String, Integer>> survivorsB,
                                                        Map<Integer, Map<String, Integer>> deployedA,
                                                        Map<Integer, Map<String, Integer>> deployedB,
                                                        String winnerRealm,
                                                        boolean survivingFortGarrison) {
        return completeTacticalBattle(encounter, survivorsA, survivorsB, deployedA, deployedB,
                winnerRealm, survivingFortGarrison, true);
    }

    /**
     * Completes a campaign battle where the entire strategic reserve was represented
     * by canonical virtual participants. In that case reserve casualties are legitimate
     * and must not be protected by the legacy undeployed-reserve floor.
     */
    public synchronized boolean completeTacticalBattle(TacticalEncounter encounter,
                                                        Map<Integer, Map<String, Integer>> survivorsA,
                                                        Map<Integer, Map<String, Integer>> survivorsB,
                                                        Map<Integer, Map<String, Integer>> deployedA,
                                                        Map<Integer, Map<String, Integer>> deployedB,
                                                        String winnerRealm,
                                                        boolean survivingFortGarrison,
                                                        boolean preserveUndeployedReserve) {
        return completeTacticalBattleInternal(encounter, survivorsA, survivorsB, deployedA, deployedB,
                winnerRealm, preserveUndeployedReserve, survivingFortGarrison);
    }

    private synchronized boolean completeTacticalBattleInternal(TacticalEncounter encounter,
                                                        Map<Integer, Map<String, Integer>> survivorsA,
                                                        Map<Integer, Map<String, Integer>> survivorsB,
                                                        Map<Integer, Map<String, Integer>> deployedA,
                                                        Map<Integer, Map<String, Integer>> deployedB,
                                                        String winnerRealm,
                                                        boolean preserveUndeployedReserve,
                                                        boolean survivingFortGarrison) {
        if (encounter == null || survivorsA == null || survivorsB == null
                || deployedA == null || deployedB == null)
            throw new IllegalArgumentException("Missing tactical battle result");
        String battleId = encounter.id();
        if (battleHistory.containsKey(battleId)) return false;
        if (!survivorsA.keySet().equals(encounter.sideARosters().keySet())
                || !survivorsB.keySet().equals(encounter.sideBRosters().keySet()))
            throw new IllegalArgumentException("Tactical result does not match the original army roster");
        if (winnerRealm == null || winnerRealm.isBlank()
                || !encounter.sideARealms().containsValue(winnerRealm)
                && !encounter.sideBRealms().containsValue(winnerRealm))
            throw new IllegalArgumentException("Winner must belong to one of the participating sides");

        War battleWar = null;
        for (String realmA : new LinkedHashSet<>(encounter.sideARealms().values()))
            for (String realmB : new LinkedHashSet<>(encounter.sideBRealms().values())) {
                War candidate = enemyWar(realmA, realmB);
                if (candidate != null && Integer.toString(candidate.id).equals(encounter.warId())) {
                    battleWar = candidate;
                    break;
                }
            }
        if (battleWar == null) throw new IllegalStateException("Tactical battle no longer belongs to an active war");

        List<Army> sideA = new ArrayList<>(), sideB = new ArrayList<>();
        validateTacticalSide(encounter.sideAArmyIds(), encounter.sideARosters(), encounter.sideARealms(),
                survivorsA, deployedA, encounter.location(), preserveUndeployedReserve, sideA);
        validateTacticalSide(encounter.sideBArmyIds(), encounter.sideBRosters(), encounter.sideBRealms(),
                survivorsB, deployedB, encounter.location(), preserveUndeployedReserve, sideB);

        // Enforce the winner invariant at the authoritative campaign boundary too:
        // callers that bypass CampaignBattleSession must not be able to award a win
        // to a realm whose physical force has no survivors.
        long winnerSurvivors = 0;
        for (Army army : sideA) if (winnerRealm.equals(army.realm))
            winnerSurvivors += rosterMen(Map.of(army.id, survivorsA.get(army.id)));
        for (Army army : sideB) if (winnerRealm.equals(army.realm))
            winnerSurvivors += rosterMen(Map.of(army.id, survivorsB.get(army.id)));
        if (winnerSurvivors <= 0 && !survivingFortGarrison)
            throw new IllegalArgumentException("Tactical battle winner has no surviving campaign troops or fort garrison");

        Map<Integer, Map<String, Integer>> originalA = mergeRosters(encounter.sideARosters(), deployedA);
        Map<Integer, Map<String, Integer>> originalB = mergeRosters(encounter.sideBRosters(), deployedB);
        int casualtiesA = rosterMen(originalA) - rosterMen(survivorsA);
        int casualtiesB = rosterMen(originalB) - rosterMen(survivorsB);
        for (Army army : sideA) {
            army.units.clear(); army.units.putAll(survivorsA.get(army.id));
            army.path.clear(); army.moveAcc = 0; army.lastEvent = "завершила тактическое сражение";
        }
        for (Army army : sideB) {
            army.units.clear(); army.units.putAll(survivorsB.get(army.id));
            army.path.clear(); army.moveAcc = 0; army.lastEvent = "завершила тактическое сражение";
        }

        boolean aWins = encounter.sideARealms().containsValue(winnerRealm);
        War.Side sideOfA = battleWar.sides.get(sideA.get(0).realm);
        if (sideOfA == null) throw new IllegalStateException("Encounter side no longer belongs to the recorded war");
        double weight = Math.max(1, Math.min(5, (casualtiesA + casualtiesB) / 150.0));
        String summary = "Тактическая битва за " + title(encounter.location()) + ": победа "
                + realmName(winnerRealm) + " (потери " + casualtiesA + " / " + casualtiesB + ")";
        war.battle(battleWar.id, aWins ? sideOfA : sideOfA.opposite(), weight, summary);
        recordCampaignBattle(battleWar, encounter.location(), sideA, sideB,
                originalA, originalB, casualtiesA, casualtiesB, winnerRealm, encounter.id());
        for (Army army : (aWins ? sideB : sideA)) {
            army.lastEvent = "отступает после тактического поражения";
            retreat(army);
        }
        for (Army army : (aWins ? sideA : sideB)) army.lastEvent = "победила в " + title(encounter.location());
        say(summary);
        return true;
    }

    private void validateTacticalSide(List<Integer> ids, Map<Integer, Map<String, Integer>> originals,
                                      Map<Integer, String> realms, Map<Integer, Map<String, Integer>> survivors,
                                      Map<Integer, Map<String, Integer>> deployed,
                                      int location, boolean preserveUndeployedReserve, List<Army> output) {
        for (int id : ids) {
            Army army = army(id);
            Map<String, Integer> original = originals.get(id), result = survivors.get(id);
            Map<String, Integer> deployedRoster = deployed.getOrDefault(id, Map.of());
            if (original == null || result == null || !Objects.equals(realms.get(id), army.realm)
                    || army.location != location || !army.units.equals(original))
                throw new IllegalStateException("Campaign army #" + id + " changed while tactical battle was active");
            if (result.size() > 64 || deployedRoster.size() > 64)
                throw new IllegalArgumentException("Too many unit types in tactical result");
            for (Map.Entry<String, Integer> unit : deployedRoster.entrySet())
                if (unit.getKey() == null || unit.getKey().isBlank() || unit.getValue() == null || unit.getValue() < 0)
                    throw new IllegalArgumentException("Invalid deployed roster for army #" + id);
            for (Map.Entry<String, Integer> unit : original.entrySet()) {
                int surviving = result.getOrDefault(unit.getKey(), 0);
                int deployedCount = deployedRoster.getOrDefault(unit.getKey(), 0);
                if (preserveUndeployedReserve && surviving < unit.getValue())
                    throw new IllegalArgumentException("Tactical battle cannot remove un-deployed strategic reserve for army #" + id);
                // Deployed physical bodies are additional to the strategic roster snapshot
                // in both modes. The flag controls only whether the untouched reserve has a floor.
                long maximum = (long) unit.getValue() + deployedCount;
                if (surviving > maximum)
                    throw new IllegalArgumentException("Tactical survivors exceed the original campaign roster for army #" + id);
            }
            for (Map.Entry<String, Integer> unit : result.entrySet()) {
                if (unit.getKey() == null || unit.getValue() == null || unit.getValue() < 0
                        || !original.containsKey(unit.getKey()) && !deployedRoster.containsKey(unit.getKey()))
                    throw new IllegalArgumentException("Tactical survivors contain an unknown unit type for army #" + id);
            }
            output.add(army);
        }
    }

    private static Map<Integer, Map<String, Integer>> mergeRosters(
            Map<Integer, Map<String, Integer>> reserve,
            Map<Integer, Map<String, Integer>> deployed) {
        if (!reserve.keySet().equals(deployed.keySet()))
            throw new IllegalArgumentException("Deployed roster must identify every campaign army exactly once");
        Map<Integer, Map<String, Integer>> combined = new LinkedHashMap<>();
        for (Integer armyId : reserve.keySet()) {
            Map<String, Integer> units = new TreeMap<>(reserve.get(armyId));
            Map<String, Integer> additions = deployed.get(armyId);
            if (additions == null) throw new IllegalArgumentException("Missing deployed roster for army #" + armyId);
            additions.forEach((type, count) -> {
                if (type == null || type.isBlank() || count == null || count < 0)
                    throw new IllegalArgumentException("Invalid deployed roster entry");
                if (count > 0) units.merge(type, count, Math::addExact);
            });
            combined.put(armyId, Map.copyOf(units));
        }
        return Map.copyOf(combined);
    }

    private static int rosterMen(Map<Integer, Map<String, Integer>> rosters) {
        long total = 0;
        for (Map<String, Integer> roster : rosters.values())
            for (Integer count : roster.values()) {
                if (count == null || count < 0) throw new IllegalArgumentException("Invalid survivor count");
                total += count;
                if (total > Integer.MAX_VALUE) throw new IllegalArgumentException("Survivor roster exceeds supported size");
            }
        return (int) total;
    }

    private double[] strength(List<Army> side, List<Army> foe) {
        Map<String, Double> share = new TreeMap<>();
        double tot = 0;
        for (Army f : foe) for (Map.Entry<String, Integer> u : f.units.entrySet()) { share.merge(u.getKey(), (double) u.getValue(), Double::sum); tot += u.getValue(); }
        double off = 0, def = 0;
        for (Army a : side) {
            double cmd = (1 + 0.03 * a.martial) * (0.5 + 0.5 * a.morale);
            for (Map.Entry<String, Integer> e : a.units.entrySet()) {
                UnitType u = types.get(e.getKey());
                if (u == null) continue;
                double mult = 1;
                if (tot > 0) for (Map.Entry<String, Double> s : share.entrySet()) mult += s.getValue() / tot * (u.counter(s.getKey()) - 1);
                off += e.getValue() * u.attack * mult * cmd;
                def += e.getValue() * u.defense * cmd;
            }
        }
        return new double[]{off, def};
    }

    private void fight(War w, int loc, War.Side sideOfA, List<Army> A, List<Army> B,
                       boolean defA, ArmyCombatCompute.Result nativeCombat) {
        fight(w, loc, sideOfA, A, B, defA, nativeCombat, null);
    }

    /** Uses a frozen campaign encounter ID when the player explicitly chose auto-resolve. */
    private void fight(War w, int loc, War.Side sideOfA, List<Army> A, List<Army> B,
                       boolean defA, ArmyCombatCompute.Result nativeCombat, String stableBattleId) {
        int menA0 = men(A), menB0 = men(B);
        Map<Integer, Map<String, Integer>> rosterA0 = snapshotRosters(A);
        Map<Integer, Map<String, Integer>> rosterB0 = snapshotRosters(B);
        double tA = 1, tB = 1;
        if (defA) tA = 1.15; else tB = 1.15;
        if (nativeCombat == null) {
            // The native provider was unavailable before taking ownership: execute the exclusive Java path.
            Random rnd = new Random(war.day * 7919L + loc);
            for (int round = 0; round < 8 && men(A) > 0 && men(B) > 0; round++) {
                double[] sa = strength(A, B), sb = strength(B, A);
                double dmgToB = sa[0] * tA * 0.10 * (0.85 + 0.3 * rnd.nextDouble());
                double dmgToA = sb[0] * tB * 0.10 * (0.85 + 0.3 * rnd.nextDouble());
                double kB = Math.min(men(B), dmgToB * (men(B) / Math.max(1, sb[1] + dmgToB)));
                double kA = Math.min(men(A), dmgToA * (men(A) / Math.max(1, sa[1] + dmgToA)));
                casualties(B, kB);
                casualties(A, kA);
                double lossShareA = kA / Math.max(1, men(A) + kA), lossShareB = kB / Math.max(1, men(B) + kB);
                for (Army x : A) x.morale = Math.max(0, x.morale - lossShareA * 2.2 - 0.03);
                for (Army x : B) x.morale = Math.max(0, x.morale - lossShareB * 2.2 - 0.03);
                if (avgMorale(A) <= 0.15 || avgMorale(B) <= 0.15) break;
            }
        } else {
            // Rust owns the complete immutable combat calculation; Java applies its validated deltas.
            for (ArmyCombatCompute.Round round : nativeCombat.rounds()) {
                casualties(B, round.killB());
                casualties(A, round.killA());
                for (Army x : A) x.morale = Math.max(0, x.morale - round.lossShareA() * 2.2 - 0.03);
                for (Army x : B) x.morale = Math.max(0, x.morale - round.lossShareB() * 2.2 - 0.03);
            }
        }
        int la = menA0 - men(A), lb = menB0 - men(B);
        boolean aWins = men(A) > 0 && (men(B) == 0 || avgMorale(A) * Math.sqrt(men(A)) >= avgMorale(B) * Math.sqrt(men(B)));
        List<Army> win = aWins ? A : B, lose = aWins ? B : A;
        War.Side ws = aWins ? sideOfA : sideOfA.opposite();
        double weight = Math.max(1, Math.min(5, (la + lb) / 150.0));
        String txt = "Битва за " + title(loc) + ": победа " + realmName(win.get(0).realm) + " (потери " + (aWins ? la : lb) + " против " + (aWins ? lb : la) + ")";
        war.battle(w.id, ws, weight, txt);
        recordCampaignBattle(w, loc, A, B, rosterA0, rosterB0, aWins ? la : lb, aWins ? lb : la,
                win.isEmpty() ? "" : win.get(0).realm, stableBattleId);
        say(txt);
        for (Army x : lose) retreat(x);
        for (Army x : win) { x.lastEvent = "победила в " + title(loc); x.path.clear(); }
        for (Army x : A) x.path.clear();
        for (Army x : B) x.path.clear();
    }

    private static Map<Integer, Map<String, Integer>> snapshotRosters(List<Army> side) {
        Map<Integer, Map<String, Integer>> snapshot = new LinkedHashMap<>();
        for (Army army : side) snapshot.put(army.id, new TreeMap<>(army.units));
        return snapshot;
    }

    private void recordCampaignBattle(War battleWar, int location, List<Army> sideA, List<Army> sideB,
                                      Map<Integer, Map<String, Integer>> rosterA,
                                      Map<Integer, Map<String, Integer>> rosterB,
                                      int casualtiesA, int casualtiesB, String winnerRealm, String stableBattleId) {
        String battleId = stableBattleId == null || stableBattleId.isBlank()
                ? "campaign:" + war.day + ":" + battleWar.id + ":" + location : stableBattleId;
        if (battleHistory.containsKey(battleId)) return;
        TitleData.Title terrain = d().get(location);
        double centerX = terrain == null ? 0 : terrain.capX;
        double centerZ = terrain == null ? 0 : terrain.capZ;
        List<Integer> idsA = sideA.stream().map(army -> army.id).sorted().toList();
        List<Integer> idsB = sideB.stream().map(army -> army.id).sorted().toList();
        CampaignBattle battle = new CampaignBattle(battleId, war.day, location, Integer.toString(battleWar.id),
                idsA, idsB, rosterA, rosterB, Math.max(0, casualtiesA), Math.max(0, casualtiesB),
                winnerRealm, "FIELD", centerX, centerZ);
        battleHistory.put(battleId, battle);
        while (battleHistory.size() > MAX_BATTLE_HISTORY)
            battleHistory.remove(battleHistory.keySet().iterator().next());
    }

    /**
     * Explicit player-selected auto-resolve. This uses the same strategic combat resolver
     * as ordinary campaign battles, but only after revalidating the frozen encounter snapshot.
     * It never runs merely because two armies share a barony.
     */
    public synchronized boolean resolveTacticalBattleAutomatically(TacticalEncounter encounter) {
        if (encounter != null && battleHistory.containsKey(encounter.id())) return true;
        List<Army> sideA = validatedEncounterSide(encounter, true);
        List<Army> sideB = validatedEncounterSide(encounter, false);
        War active = encounterWar(encounter);
        War.Side sideOfA = active.sides.get(sideA.get(0).realm);
        if (sideOfA == null) throw new IllegalStateException("campaign encounter side is no longer part of its war");
        List<ArmyCombatCompute.Battle> request = List.of(new ArmyCombatCompute.Battle(
                sideA, sideB, war.day * 7919L + encounter.location(), encounter.defenderA()));
        List<ArmyCombatCompute.Result> result = ArmyCombatCompute.trySimulateBatch(request, types);
        fight(active, encounter.location(), sideOfA, sideA, sideB, encounter.defenderA(),
                result == null ? null : result.get(0), encounter.id());
        return true;
    }

    /**
     * Explicit withdrawal before combat. The initiating side must have a safe adjacent
     * destination; otherwise no roster, path or siege state is mutated.
     */
    /** Side-effect-free preflight used before the player's retreat choice is durably committed. */
    public synchronized boolean canWithdrawFromEncounter(TacticalEncounter encounter, String withdrawingRealm) {
        try {
            List<Army> sideA = validatedEncounterSide(encounter, true);
            List<Army> sideB = validatedEncounterSide(encounter, false);
            encounterWar(encounter);
            boolean sideAWithdraws = encounter.sideARealms().containsValue(withdrawingRealm);
            boolean sideBWithdraws = encounter.sideBRealms().containsValue(withdrawingRealm);
            if (sideAWithdraws == sideBWithdraws) return false;
            List<Army> withdrawing = sideAWithdraws ? sideA : sideB;
            for (Army army : withdrawing) if (safeRetreatLocation(army) == 0) return false;
            return true;
        } catch (RuntimeException invalid) {
            return false;
        }
    }

    public synchronized boolean withdrawFromEncounter(TacticalEncounter encounter, String withdrawingRealm) {
        List<Army> sideA = validatedEncounterSide(encounter, true);
        List<Army> sideB = validatedEncounterSide(encounter, false);
        encounterWar(encounter);
        boolean sideAWithdraws = encounter.sideARealms().containsValue(withdrawingRealm);
        boolean sideBWithdraws = encounter.sideBRealms().containsValue(withdrawingRealm);
        if (sideAWithdraws == sideBWithdraws)
            throw new IllegalArgumentException("withdrawing realm must belong to exactly one encounter side");
        List<Army> withdrawing = sideAWithdraws ? sideA : sideB;
        Map<Army, Integer> destinations = new LinkedHashMap<>();
        for (Army army : withdrawing) {
            int destination = safeRetreatLocation(army);
            if (destination == 0)
                throw new IllegalStateException("no safe adjacent retreat location for campaign army " + army.id);
            destinations.put(army, destination);
        }
        for (Map.Entry<Army, Integer> entry : destinations.entrySet()) {
            Army army = entry.getKey();
            if (army.siegeTitle > 0) sieges.remove(army.siegeTitle);
            army.siegeTitle = 0;
            army.location = entry.getValue();
            army.path.clear();
            army.moveAcc = 0;
            army.lastEvent = "отступила до начала сражения";
        }
        return true;
    }

    private int safeRetreatLocation(Army army) {
        int fallback = 0;
        for (int neighbour : nb(army.location)) {
            if (ownerOf(neighbour).equals(army.realm)) return neighbour;
            boolean occupiedByEnemy = false;
            for (Army other : armies.values()) {
                if (other != army && other.location == neighbour && other.men() > 0
                        && enemyWar(army.realm, other.realm) != null) {
                    occupiedByEnemy = true;
                    break;
                }
            }
            if (!occupiedByEnemy && fallback == 0) fallback = neighbour;
        }
        return fallback;
    }

    private List<Army> validatedEncounterSide(TacticalEncounter encounter, boolean sideA) {
        if (encounter == null || battleHistory.containsKey(encounter.id()))
            throw new IllegalStateException("campaign encounter is missing or already resolved");
        List<Integer> ids = sideA ? encounter.sideAArmyIds() : encounter.sideBArmyIds();
        Map<Integer, Map<String, Integer>> rosters = sideA ? encounter.sideARosters() : encounter.sideBRosters();
        Map<Integer, String> realms = sideA ? encounter.sideARealms() : encounter.sideBRealms();
        if (!rosters.keySet().equals(new HashSet<>(ids)) || !realms.keySet().equals(new HashSet<>(ids)))
            throw new IllegalArgumentException("campaign encounter snapshot is incomplete");
        List<Army> result = new ArrayList<>();
        for (int id : ids) {
            Army army = armies.get(id);
            if (army == null || army.men() <= 0 || army.location != encounter.location()
                    || !Objects.equals(army.realm, realms.get(id))
                    || !army.units.equals(rosters.get(id)))
                throw new IllegalStateException("campaign army changed since encounter was offered: " + id);
            result.add(army);
        }
        if (result.isEmpty()) throw new IllegalStateException("campaign encounter side is empty");
        return result;
    }

    private War encounterWar(TacticalEncounter encounter) {
        for (String realmA : new LinkedHashSet<>(encounter.sideARealms().values()))
            for (String realmB : new LinkedHashSet<>(encounter.sideBRealms().values())) {
                War candidate = enemyWar(realmA, realmB);
                if (candidate != null && Integer.toString(candidate.id).equals(encounter.warId()))
                    return candidate;
            }
        throw new IllegalStateException("campaign encounter no longer belongs to an active war");
    }

    public CampaignBattle campaignBattle(String battleId) { return battleHistory.get(battleId); }

    private int men(List<Army> l) { int n = 0; for (Army a : l) n += a.men(); return n; }

    private double avgMorale(List<Army> l) { double s = 0; int n = 0; for (Army a : l) { s += a.morale * a.men(); n += a.men(); } return n == 0 ? 0 : s / n; }

    /** Распределить потери пропорционально по всем отрядам стороны. */
    /** Свои и союзные земли кормят войско; в чужих припасы тают (быстрее у больших армий), а без них идут потери и падает мораль. */
    private void supplies() {
        List<Army> snapshot = new ArrayList<>(armies.values());
        Map<Integer, Boolean> homeByArmy = new HashMap<>();
        for (Army a : snapshot) {
            if (a.men() <= 0) continue;
            String owner = ownerOf(a.location);
            boolean home = owner == null || owner.equals(a.realm) || war.alliesOf(a.realm).contains(owner);
            if (!home) {
                War active = enemyWar(a.realm, owner);
                if (active != null && active.occupied.get(a.location) == active.sides.get(a.realm)) home = true;
            }
            homeByArmy.put(a.id, home);
        }
        List<ArmyStrategicCompute.Result> nativeResults =
                ArmyStrategicCompute.tryComputeSupply(snapshot, homeByArmy, war.day);
        if (nativeResults != null) {
            Map<Integer, Army> byId = new HashMap<>();
            for (Army army : snapshot) byId.put(army.id, army);
            for (ArmyStrategicCompute.Result result : nativeResults) {
                Army army = byId.get(result.armyId());
                if (army == null) throw new IllegalStateException("Strategic army result references unknown army " + result.armyId());
                army.supply = result.supply();
                army.morale = result.morale();
                if (result.casualties() > 0) casualties(List.of(army), result.casualties());
                if (result.starved()) {
                    if (war.day % 5 == 0) say(army.name + " голодает вдали от своих земель");
                    army.lastEvent = "голодает";
                } else if (result.lowSupply() && war.day % 5 == 0) {
                    say(army.name + ": припасы на исходе");
                }
            }
            return;
        }
        for (Army a : new ArrayList<>(armies.values())) {
            if (a.men() <= 0) continue;
            String owner = ownerOf(a.location);
            boolean home = owner == null || owner.equals(a.realm) || war.alliesOf(a.realm).contains(owner);
            if (!home) {
                War w = enemyWar(a.realm, owner);
                if (w != null && w.occupied.get(a.location) == w.sides.get(a.realm)) home = true;       // занятая земля работает на нас
            }
            if (home) { a.supply = Math.min(1, a.supply + RESUPPLY_PER_DAY); continue; }
            double use = Math.max(1, Math.min(3, a.men() / FORAGE_MEN)) / SUPPLY_DAYS;
            a.supply = Math.max(0, a.supply - use);
            if (a.supply <= 0) {
                a.morale = Math.max(0.05, a.morale - STARVE_MORALE);
                casualties(List.of(a), Math.max(1, Math.round(a.men() * STARVE_LOSS)));
                if (war.day % 5 == 0) say(a.name + " голодает вдали от своих земель");
                a.lastEvent = "голодает";
            } else if (a.supply < 0.25 && war.day % 5 == 0) say(a.name + ": припасы на исходе");
        }
    }

    private void casualties(List<Army> side, double kill) {
        int total = men(side);
        if (total <= 0 || kill <= 0) return;
        double frac = Math.min(1, kill / total);
        for (Army a : side) for (String k : new ArrayList<>(a.units.keySet())) {
            int left = (int) Math.round(a.units.get(k) * (1 - frac));
            if (left <= 0) a.units.remove(k); else a.units.put(k, left);
        }
    }

    private void retreat(Army a) {
        endSiege(a);
        a.path.clear();
        a.lastEvent = "разбита, отступает";
        if (a.men() < 0.1 * Math.max(1, a.men() + 1) && a.men() < 5) { a.units.clear(); return; }
        // отступить в ближайшее своё баронство в соседях; иначе в любого соседа без врагов
        int best = 0;
        for (int n : nb(a.location)) {
            if (ownerOf(n).equals(a.realm)) { best = n; break; }
            boolean hostile = false;
            for (Army b : armies.values()) if (b.location == n && enemyWar(a.realm, b.realm) != null) hostile = true;
            if (!hostile && best == 0) best = n;
        }
        if (best != 0) a.location = best;
        else a.units.clear();
    }

    // ------------------------------------------------------------------ осады

    private void sieges() {
        for (Army a : new ArrayList<>(armies.values())) {
            if (a.moving() || a.men() <= 0) continue;
            String owner = ownerOf(a.location);
            War w = enemyWar(a.realm, owner);
            if (w == null) { endSiege(a); continue; }
            if (hostileArmyAt(a)) continue;                                  // сначала бой
            War.Side me = w.sides.get(a.realm);
            if (w.occupied.get(a.location) == me) continue;                  // уже занято мной
            double[] s = sieges.get(a.location);
            if (s == null || (int) s[0] != a.id) {
                TitleData.Title t = d().get(a.location);
                double fort = t != null && t.props.get("fort") instanceof Number n ? n.doubleValue() : 1;
                s = new double[]{a.id, 0, SIEGE_BASE_DAYS + 6 * (fort - 1)};
                sieges.put(a.location, s);
                a.siegeTitle = a.location;
                a.lastEvent = "осаждает " + title(a.location);
                say(realmName(a.realm) + " осаждает " + title(a.location));
            }
            double engines = a.count("siege");
            s[1] += Math.min(4, 1 + 0.002 * a.men() + 0.25 * engines) * (0.6 + 0.4 * a.morale);
            if (s[1] >= s[2]) {
                // Strategic siege progress is only a readiness signal. It must never
                // transfer a fortified province by itself: the physical fort layer owns
                // wall damage, tower fire, garrison combat and the final assault/capture.
                // Once the blockade is complete, keep the siege active until FortService
                // records that assault and transfers the fort/province in one result.
                s[1] = s[2];
                a.lastEvent = "осада подготовлена; требуется тактический штурм " + title(a.location);
            }
        }
        // освобождение: армия хозяина стоит на занятой врагом земле без осаждающих
        for (Army a : armies.values()) {
            if (a.moving() || a.men() <= 0) continue;
            for (War w : war.wars.values()) {
                if (!w.active) continue;
                War.Side mine = w.sides.get(a.realm), occ = w.occupied.get(a.location);
                if (mine != null && occ != null && occ != mine && ownerOf(a.location).equals(a.realm) && !hostileArmyAt(a)) { w.occupied.remove(a.location); war.liberate(w.id, a.location); say(title(a.location) + " освобождено"); }
            }
        }
    }

    private void takeBarony(War w, War.Side side, int barony) {
        war.occupy(w.id, side, barony);
        say(title(barony) + " взято");
        // все баронства титула заняты - занят и титул
        for (TitleData.Title t = d().get(barony); t != null && t.parent != 0; ) {
            TitleData.Title p = d().get(t.parent);
            if (p == null) break;
            if (!allOccupied(w, side, p)) break;
            try { war.occupy(w.id, side, p.id); } catch (TitleEditor.EditException ex) { break; }
            t = p;
        }
    }

    private boolean allOccupied(War w, War.Side side, TitleData.Title t) {
        for (int c : t.children) {
            TitleData.Title ch = d().get(c);
            if (ch == null) continue;
            if (ch.tier == 0 ? w.occupied.get(c) != side : !allOccupied(w, side, ch)) return false;
        }
        return t.children.length > 0;
    }

    // ------------------------------------------------------------------ ИИ

    private void aiTurn() {
        PersistenceBridge bridge = persistenceBridge;
        if (bridge != null && bridge.actionsBlocked()) return;
        for (War w : new ArrayList<>(war.wars.values())) {
            if (!w.active) continue;
            for (String r : new ArrayList<>(w.sides.keySet())) {
                if (humans.contains(r) || d().realms.get(r) == null) continue;
                aiRealm(w, r);
                if (!w.active) break;
            }
        }
    }

    /** Difficulty changes strategic risk assessment, never army statistics or available resources. */
    public static boolean aiAcceptableEnemyPower(double ownPower, double enemyPower) {
        if (!Double.isFinite(ownPower) || !Double.isFinite(enemyPower) || ownPower <= 0 || enemyPower < 0)
            return false;
        int judgement = WorldAiDifficulty.effectiveSkill(50);
        double acceptedRatio = 0.75 + judgement * 0.005;
        return enemyPower <= ownPower * acceptedRatio;
    }

    private void aiRealm(War w, String r) {
        War.Side me = w.sides.get(r);
        // 1. набор
        if (autonomousRecruitmentEnabled
                && armiesOf(r).stream().mapToInt(Army::men).sum() < 0.3 * levyCap(r)) {
            double availablePool = pool(r);
            int n = (int) Math.min(availablePool, levyCap(r) * 0.6);
            if (n >= 20) {
                try {
                    if (persistenceBridge == null) {
                        // Pure-domain compatibility for deterministic tests and standalone simulations.
                        raise(r, "levy", (int) (n * 0.5));
                        if (n * 0.25 >= 5) raise(r, "spear", (int) (n * 0.25));
                        if (gold(r) > 40 && n * 0.15 >= 3) raise(r, "archer", (int) (n * 0.15));
                        if (gold(r) > 120 && n * 0.1 >= 2) raise(r, "cavalry", (int) (n * 0.1));
                        if (gold(r) > 120) hire(r, "siege", 2);
                    } else {
                        recruitWithPersistence(autonomousRecruitmentRequestId(war.day, r, "raise", "levy"),
                                "raise", r, "levy", (int) (n * 0.5));
                        if (persistenceBridge.actionsBlocked()) return;
                        if (n * 0.25 >= 5)
                            recruitWithPersistence(autonomousRecruitmentRequestId(war.day, r, "raise", "spear"),
                                    "raise", r, "spear", (int) (n * 0.25));
                        if (persistenceBridge.actionsBlocked()) return;
                        if (gold(r) > 40 && n * 0.15 >= 3)
                            recruitWithPersistence(autonomousRecruitmentRequestId(war.day, r, "raise", "archer"),
                                    "raise", r, "archer", (int) (n * 0.15));
                        if (persistenceBridge.actionsBlocked()) return;
                        if (gold(r) > 120 && n * 0.1 >= 2)
                            recruitWithPersistence(autonomousRecruitmentRequestId(war.day, r, "raise", "cavalry"),
                                    "raise", r, "cavalry", (int) (n * 0.1));
                        if (persistenceBridge.actionsBlocked()) return;
                        if (gold(r) > 120)
                            recruitWithPersistence(autonomousRecruitmentRequestId(war.day, r, "hire", "siege"),
                                    "hire", r, "siege", 2);
                    }
                } catch (TitleEditor.EditException ignored) { }
                if (persistenceBridge != null && persistenceBridge.actionsBlocked()) return;
            }
        }
        // 2. Слияние и перемещение используют те же durable receipts, что и приказы игрока.
        boolean armyOrdersChanged = false;
        List<Army> mine = new ArrayList<>(armiesOf(r));
        mine.sort(Comparator.comparingInt(army -> army.id));
        for (int i = 0; i < mine.size(); i++) {
            Army a = mine.get(i);
            for (int j = i + 1; j < mine.size(); j++) {
                Army b = mine.get(j);
                if (!armies.containsKey(a.id) || !armies.containsKey(b.id)
                        || a.location != b.location || a.moving() || b.moving()
                        || a.mercenary != b.mercenary) continue;
                if (persistenceBridge == null) {
                    // Standalone deterministic simulations keep the pure-domain path.
                    merge(a.id, b.id, r);
                    armyOrdersChanged = true;
                } else {
                    String requestId = autonomousArmyActionRequestId(
                            war.day, r, "merge", a.id, b.id, 0, 0, "");
                    boolean replay = hasArmyActionReceipt(requestId);
                    mergeOnce(requestId, a.id, b.id, r);
                    armyOrdersChanged |= !replay;
                    if (persistenceBridge.actionsBlocked()) return;
                }
            }
        }

        // 3. Приказы простаивающим соединениям. Новый target/state образует новый приказ;
        // повтор того же маршрута после рестарта возвращает ранее сохранённый receipt.
        for (Army a : new ArrayList<>(armiesOf(r))) {
            if (a.moving() || a.siegeTitle != 0 || a.men() < 10) continue;
            Army foe = nearestEnemyArmy(a);
            if (foe != null && aiAcceptableEnemyPower(a.power(types), foe.power(types))) {
                armyOrdersChanged |= tryMove(war.day, a, foe.location);
                continue;
            }
            int target = nearestEnemyBarony(w, a, me);
            if (target != 0) armyOrdersChanged |= tryMove(war.day, a, target);
            else if (a.location != capital(r)) armyOrdersChanged |= tryMove(war.day, a, capital(r));
            if (persistenceBridge != null && persistenceBridge.actionsBlocked()) return;
        }

        // Сохраняем весь пакет приказов государства одним checkpoint, а не отдельным save на юнит.
        if (armyOrdersChanged && persistenceBridge != null
                && (!persistenceBridge.persist() || persistenceBridge.actionsBlocked())) return;

        // 4. мир
        boolean leader = r.equals(w.attacker) || r.equals(w.defender);
        if (!leader) return;
        double mineScore = w.scoreFor(me);
        try {
            boolean politicalMutation = false;
            if (w.offerFrom != null && w.offerFrom != me) {
                if (mineScore < 10 || (w.offerWhite && war.day - w.startDay > 360)) {
                    if (persistenceBridge == null) war.acceptPeace(w.id, r);
                    else {
                        war.acceptPeaceOnce(WarEngine.autonomousActionRequestId(war.day, r, "accept-peace", w.id), w.id, r);
                        politicalMutation = true;
                    }
                }
            } else if (mineScore >= war.goalCost(w) && !w.goals.isEmpty()) {
                if (persistenceBridge == null) war.enforce(w.id, r);
                else {
                    war.enforceOnce(WarEngine.autonomousActionRequestId(war.day, r, "enforce-peace", w.id), w.id, r);
                    politicalMutation = true;
                }
            } else if (mineScore <= -45 && w.offerFrom == null) {
                if (persistenceBridge == null) war.offerPeace(w.id, r, true);
                else {
                    war.offerPeaceOnce(WarEngine.autonomousActionRequestId(war.day, r, "offer-white-peace", w.id), w.id, r, true);
                    politicalMutation = true;
                }
            }
            if (politicalMutation && persistenceBridge != null
                    && (!persistenceBridge.persist() || persistenceBridge.actionsBlocked())) return;
        } catch (TitleEditor.EditException ignored) { }
    }

    /**
     * Stable identity per world day, realm and unit category. A realm participating in two wars
     * on the same day must not recruit twice merely because aiRealm was reached from two campaigns.
     */
    public static String autonomousRecruitmentRequestId(long worldDay, String realm, String kind, String type) {
        if (worldDay < 0 || realm == null || realm.isBlank()
                || kind == null || (!"raise".equals(kind) && !"hire".equals(kind))
                || type == null || !type.matches("[a-z0-9_.:-]{1,64}"))
            throw new IllegalArgumentException("Invalid autonomous recruitment identity");
        String canonical = worldDay + "|" + realm + "|" + kind + "|" + type;
        return "ai:" + UUID.nameUUIDFromBytes(canonical.getBytes(StandardCharsets.UTF_8));
    }

    private boolean tryMove(long worldDay, Army army, int target) {
        try {
            if (persistenceBridge == null) {
                move(army.id, target, army.realm);
                return true;
            }
            String requestId = autonomousArmyActionRequestId(
                    worldDay, army.realm, "move", army.id, 0, army.location, target, army.lastEvent);
            return moveOnce(requestId, army.id, target, army.realm);
        } catch (TitleEditor.EditException ignored) {
            return false;
        }
    }

    /**
     * One bounded BFS per source army, rather than one full route BFS per enemy pair.
     * The returned distances preserve route()'s unweighted shortest-path semantics.
     */
    private Map<Integer, Integer> nearbyRouteDistances(int from, int maxDistance) {
        Map<Integer, Integer> distance = new HashMap<>();
        Deque<Integer> queue = new ArrayDeque<>();
        distance.put(from, 0);
        queue.add(from);
        while (!queue.isEmpty()) {
            int current = queue.poll();
            int nextDistance = distance.get(current) + 1;
            if (nextDistance > maxDistance) continue;
            for (int next : nb(current)) {
                if (distance.containsKey(next)) continue;
                distance.put(next, nextDistance);
                queue.add(next);
            }
        }
        return distance;
    }

    private Army nearestEnemyArmy(Army a) {
        Army best = null;
        int bestDistance = Integer.MAX_VALUE;
        Map<Integer, Integer> distances = nearbyRouteDistances(a.location, 8);
        // Keep armies.values() iteration order and strict '<' tie handling exactly as before.
        for (Army b : armies.values()) {
            if (enemyWar(a.realm, b.realm) == null) continue;
            int distance = distances.getOrDefault(b.location, 0);
            if (distance > 0 && distance < bestDistance) {
                bestDistance = distance;
                best = b;
            }
        }
        return best;
    }

    /** Ближайшее ещё не занятое баронство врага, цели войны предпочтительнее. */
    private int nearestEnemyBarony(War w, Army a, War.Side me) {
        Set<Integer> goalBaronies = new HashSet<>();
        for (int g : w.goals) collect(d().get(g), goalBaronies);
        Map<Integer, Integer> dist = new HashMap<>();
        Deque<Integer> q = new ArrayDeque<>();
        dist.put(a.location, 0);
        q.add(a.location);
        int best = 0, bestScore = Integer.MAX_VALUE;
        while (!q.isEmpty()) {
            int c = q.poll();
            int dd = dist.get(c);
            // Do not cap campaign AI target search at an arbitrary map distance.
            // Neighboring realms can be separated by more than 25 barony edges on large maps.
            String o = ownerOf(c);
            War ow = enemyWar(a.realm, o);
            if (ow == w && w.occupied.get(c) != me) {
                int sc = dd * 2 - (goalBaronies.contains(c) ? 12 : 0);
                if (sc < bestScore) { bestScore = sc; best = c; }
            }
            for (int n : nb(c)) if (!dist.containsKey(n)) { dist.put(n, dd + 1); q.add(n); }
        }
        return best;
    }

    private void collect(TitleData.Title t, Set<Integer> out) {
        if (t == null) return;
        if (t.tier == 0) { out.add(t.id); return; }
        for (int c : t.children) collect(d().get(c), out);
    }

    // ------------------------------------------------------------------ сохранение

    public String toJson() {
        for (String realm : new ArrayList<>(gold.keySet())) gold(realm); // migrate every wf-army/1 balance before dropping the legacy field
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "wf-army/5");
        root.put("next", nextArmy);
        root.put("dayAccumulator", dayAccumulator);
        root.put("pool", new LinkedHashMap<String, Object>(pool));
        root.put("humans", new ArrayList<Object>(humans)); root.put("pacts", new ArrayList<Object>(pacts)); root.put("eco", eco.save());
        List<Object> al = new ArrayList<>();
        for (Army a : armies.values()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("id", a.id); m.put("realm", a.realm); m.put("name", a.name);
            m.put("formationKind", a.formationKind == null ? Army.FormationKind.ARMY.name() : a.formationKind.name());
            m.put("commander", a.commander); m.put("commanderGlobalId", a.commanderGlobalId == null ? "" : a.commanderGlobalId);
            m.put("martial", a.martial);
            m.put("loc", a.location); m.put("morale", a.morale); m.put("supply", a.supply); m.put("merc", a.mercenary); m.put("siege", a.siegeTitle);
            m.put("units", new LinkedHashMap<String, Object>(a.units));
            m.put("path", new ArrayList<Object>(a.path));
            al.add(m);
        }
        root.put("armies", al);
        List<Object> rosterReceipts = new ArrayList<>();
        for (Map.Entry<String, String> entry : rosterOperations.entrySet())
            rosterReceipts.add(Map.of("id", entry.getKey(), "payload", entry.getValue()));
        root.put("rosterOperations", rosterReceipts);
        List<Object> pendingRows = new ArrayList<>();
        for (PendingRecruitment pending : pendingRecruitments.values())
            pendingRows.add(Map.of("id", pending.operationId(), "fingerprint", pending.fingerprint(),
                    "kind", pending.kind(), "realm", pending.realm(), "type", pending.type(), "count", pending.count()));
        root.put("pendingRecruitments", pendingRows);
        Map<String, Object> sg = new LinkedHashMap<>();
        for (Map.Entry<Integer, double[]> e : sieges.entrySet()) sg.put(String.valueOf(e.getKey()), List.of(e.getValue()[0], e.getValue()[1], e.getValue()[2]));
        root.put("sieges", sg);
        List<Object> battleRows = new ArrayList<>();
        for (CampaignBattle battle : battleHistory.values()) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", battle.id()); row.put("day", battle.day()); row.put("location", battle.location());
            row.put("warId", battle.warId()); row.put("sideAArmyIds", battle.sideAArmyIds());
            row.put("sideBArmyIds", battle.sideBArmyIds()); row.put("sideARosters", encodeRosters(battle.sideARosters()));
            row.put("sideBRosters", encodeRosters(battle.sideBRosters())); row.put("sideACasualties", battle.sideACasualties());
            row.put("sideBCasualties", battle.sideBCasualties()); row.put("winnerRealm", battle.winnerRealm());
            row.put("engagement", battle.engagement()); row.put("centerX", battle.centerX()); row.put("centerZ", battle.centerZ());
            battleRows.add(row);
        }
        root.put("battleHistory", battleRows);
        return Json.write(root);
    }

    /** JSON object keys are strings; campaign army IDs remain numeric in the domain model. */
    private static Map<String, Object> encodeRosters(Map<Integer, Map<String, Integer>> rosters) {
        Map<String, Object> encoded = new TreeMap<>();
        if (rosters != null) rosters.forEach((armyId, units) -> {
            if (armyId == null || armyId <= 0 || units == null)
                throw new IllegalArgumentException("Invalid campaign roster snapshot");
            encoded.put(Integer.toString(armyId), new TreeMap<>(units));
        });
        return encoded;
    }

    @SuppressWarnings("unchecked")
    private static CampaignBattle decodeCampaignBattle(Map<?, ?> row) {
        String id = requireString(row.get("id"), "battle id");
        String warId = requireString(row.get("warId"), "war id");
        String winner = row.get("winnerRealm") instanceof String value ? value : "";
        String engagement = row.get("engagement") instanceof String value ? value : "FIELD";
        return new CampaignBattle(id, requireNumber(row.get("day"), "battle day").longValue(),
                requireNumber(row.get("location"), "battle location").intValue(), warId,
                decodeIds(row.get("sideAArmyIds")), decodeIds(row.get("sideBArmyIds")),
                decodeRosters(row.get("sideARosters")), decodeRosters(row.get("sideBRosters")),
                requireNumber(row.get("sideACasualties"), "side A casualties").intValue(),
                requireNumber(row.get("sideBCasualties"), "side B casualties").intValue(), winner, engagement,
                requireNumber(row.get("centerX"), "battle center X").doubleValue(),
                requireNumber(row.get("centerZ"), "battle center Z").doubleValue());
    }

    private static String requireString(Object value, String field) {
        if (!(value instanceof String text) || text.isBlank() || text.length() > 256)
            throw new IllegalArgumentException("Повреждено поле " + field);
        return text;
    }
    private static Number requireNumber(Object value, String field) {
        if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue()))
            throw new IllegalArgumentException("Повреждено поле " + field);
        return number;
    }
    private static List<Integer> decodeIds(Object value) {
        if (!(value instanceof List<?> rows) || rows.size() > 4096) throw new IllegalArgumentException("Повреждён список армий боя");
        List<Integer> ids = new ArrayList<>();
        for (Object raw : rows) { int id = requireNumber(raw, "army id").intValue(); if (id <= 0) throw new IllegalArgumentException("Invalid army id"); ids.add(id); }
        return ids;
    }
    private static Map<Integer, Map<String, Integer>> decodeRosters(Object value) {
        if (!(value instanceof Map<?, ?> rows) || rows.size() > 4096) throw new IllegalArgumentException("Повреждён состав сторон боя");
        Map<Integer, Map<String, Integer>> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : rows.entrySet()) {
            int armyId;
            try { armyId = Integer.parseInt(String.valueOf(entry.getKey())); }
            catch (NumberFormatException malformed) { throw new IllegalArgumentException("Повреждён ID армии в составе боя", malformed); }
            if (!(entry.getValue() instanceof Map<?, ?> units) || units.size() > 64) throw new IllegalArgumentException("Повреждён состав армии в записи боя");
            Map<String, Integer> roster = new TreeMap<>();
            for (Map.Entry<?, ?> unit : units.entrySet()) {
                String type = requireString(unit.getKey(), "unit type");
                int count = requireNumber(unit.getValue(), "unit count").intValue();
                if (count < 0) throw new IllegalArgumentException("Отрицательное число бойцов в записи боя");
                if (count > 0) roster.put(type, count);
            }
            result.put(armyId, roster);
        }
        return result;
    }

    public List<CampaignBattle> battleHistory() { return List.copyOf(battleHistory.values()); }
    public CampaignBattle latestBattle() {
        CampaignBattle latest = null;
        for (CampaignBattle battle : battleHistory.values()) latest = battle;
        return latest;
    }

    @SuppressWarnings("unchecked")
    public void fromJson(String json) {
        Map<String, Object> root = (Map<String, Object>) Json.parse(json);
        String format = String.valueOf(root.get("format"));
        if (!"wf-army/1".equals(format) && !"wf-army/2".equals(format) && !"wf-army/3".equals(format) && !"wf-army/4".equals(format) && !"wf-army/5".equals(format))
            throw new IllegalArgumentException("Неверный формат армий");
        armies.clear(); sieges.clear(); pacts.clear(); gold.clear(); pool.clear(); humans.clear(); rosterOperations.clear(); pendingRecruitments.clear(); battleHistory.clear();
        nextArmy = ((Number) root.get("next")).intValue();
        Object savedAccumulator = root.get("dayAccumulator");
        dayAccumulator = savedAccumulator instanceof Number n && Double.isFinite(n.doubleValue()) && n.doubleValue() >= 0 && n.doubleValue() < 1 ? n.doubleValue() : 0;
        if ("wf-army/1".equals(format) && root.get("gold") instanceof Map<?, ?> legacyGold)
            for (Map.Entry<?, ?> e : legacyGold.entrySet())
                if (e.getKey() instanceof String realm && e.getValue() instanceof Number amount && Double.isFinite(amount.doubleValue()))
                    gold.put(realm, amount.doubleValue());
        for (Map.Entry<String, Object> e : ((Map<String, Object>) root.get("pool")).entrySet()) pool.put(e.getKey(), ((Number) e.getValue()).doubleValue());
        for (Object o : (List<Object>) root.get("humans")) humans.add((String) o);
        eco.load(root.get("eco"));
        pacts.clear();
        if (root.get("pacts") instanceof List<?> pl) for (Object o : pl) pacts.add(String.valueOf(o));
        for (Object o : (List<Object>) root.get("armies")) {
            Map<String, Object> m = (Map<String, Object>) o;
            Army a = new Army(((Number) m.get("id")).intValue(), (String) m.get("realm"), (String) m.get("name"), ((Number) m.get("loc")).intValue());
            a.formationKind = Army.FormationKind.parse(m.get("formationKind"));
            a.commander = (String) m.get("commander");
            Object commanderId = m.get("commanderGlobalId");
            if (commanderId != null && !(commanderId instanceof String))
                throw new IllegalArgumentException("Повреждён UUID командира армии #" + a.id);
            try { a.setCommanderGlobalId((String) commanderId); }
            catch (IllegalArgumentException malformed) {
                throw new IllegalArgumentException("Повреждён UUID командира армии #" + a.id, malformed);
            }
            a.martial = ((Number) m.get("martial")).intValue();
            a.morale = ((Number) m.get("morale")).doubleValue(); if (m.get("supply") instanceof Number sp) a.supply = sp.doubleValue(); a.mercenary = Boolean.TRUE.equals(m.get("merc")); a.siegeTitle = ((Number) m.get("siege")).intValue();
            for (Map.Entry<String, Object> e : ((Map<String, Object>) m.get("units")).entrySet()) a.units.put(e.getKey(), ((Number) e.getValue()).intValue());
            for (Object p : (List<Object>) m.get("path")) a.path.add(((Number) p).intValue());
            armies.put(a.id, a);
        }
        if (root.get("rosterOperations") instanceof List<?> savedReceipts) {
            if (savedReceipts.size() > MAX_ROSTER_OPERATIONS)
                throw new IllegalArgumentException("Слишком много квитанций состава армии");
            for (Object raw : savedReceipts) {
                if (!(raw instanceof Map<?, ?> receipt)
                        || !(receipt.get("id") instanceof String operationId)
                        || !(receipt.get("payload") instanceof String payload)
                        || !operationId.matches("[A-Za-z0-9_.:-]{1,128}")
                        || payload.isBlank() || payload.length() > 4096
                        || rosterOperations.putIfAbsent(operationId, payload) != null)
                    throw new IllegalArgumentException("Повреждена квитанция состава армии");
            }
        }
        if (root.get("pendingRecruitments") instanceof List<?> pendingRows) {
            if (pendingRows.size() > MAX_ROSTER_OPERATIONS)
                throw new IllegalArgumentException("Слишком много незавершённых операций набора армии");
            for (Object raw : pendingRows) {
                if (!(raw instanceof Map<?, ?> pending)
                        || !(pending.get("id") instanceof String operationId)
                        || !(pending.get("fingerprint") instanceof String fingerprint)
                        || !(pending.get("kind") instanceof String kind)
                        || !(pending.get("realm") instanceof String realm)
                        || !(pending.get("type") instanceof String type)
                        || !(pending.get("count") instanceof Number count))
                    throw new IllegalArgumentException("Повреждена ожидающая операция набора армии");
                PendingRecruitment value = new PendingRecruitment(operationId, fingerprint, kind, realm, type, count.intValue());
                if (rosterOperations.containsKey(operationId)
                        || pendingRecruitments.putIfAbsent(operationId, value) != null)
                    throw new IllegalArgumentException("Повторный ID операции набора армии: " + operationId);
            }
        }
        for (Map.Entry<String, Object> e : ((Map<String, Object>) root.get("sieges")).entrySet()) {
            List<Object> v = (List<Object>) e.getValue();
            sieges.put(Integer.parseInt(e.getKey()), new double[]{((Number) v.get(0)).doubleValue(), ((Number) v.get(1)).doubleValue(), ((Number) v.get(2)).doubleValue()});
        }
        if (root.get("battleHistory") instanceof List<?> rows) {
            if (rows.size() > MAX_BATTLE_HISTORY) throw new IllegalArgumentException("Слишком много записей сражений");
            for (Object raw : rows) {
                if (!(raw instanceof Map<?, ?> row)) throw new IllegalArgumentException("Повреждена запись сражения");
                CampaignBattle battle = decodeCampaignBattle(row);
                if (battleHistory.putIfAbsent(battle.id(), battle) != null)
                    throw new IllegalArgumentException("Повторный ID сражения: " + battle.id());
            }
        }
        invalidate();
    }
}
