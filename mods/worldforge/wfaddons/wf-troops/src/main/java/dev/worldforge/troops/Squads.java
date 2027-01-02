package dev.worldforge.troops;

import java.util.*;

/** Отряды и приказы. Чистая логика: игровые сущности адресуются строками UUID. */
public final class Squads {
    public enum Kind { MOVE("Идти"), ATTACK_MOVE("Атаковать по пути"), ATTACK("Атаковать цель"), HOLD("Держать позицию"), PATROL("Патруль"), FOLLOW("Следовать"), GUARD("Охранять"), RETREAT("Отступить"), STOP("Стоп"), REFORM("Перестроиться"), ATTACK_POINT("Атаковать позицию");
        public final String title; Kind(String t) { title = t; } }
    public enum MemberKind { TROOP, CHARACTER, WORKER, EXTERNAL_MOB, PLAYER_BODY }
    public record ParticipantFeedback(String state, String reason, boolean loaded,
                                       boolean moving, boolean blocked, double distance, long generation) {
        public ParticipantFeedback(String state, String reason, boolean loaded,
                                   boolean moving, boolean blocked, double distance) {
            this(state, reason, loaded, moving, blocked, distance, -1L);
        }
        public ParticipantFeedback {
            state = state == null || state.isBlank() ? "UNKNOWN" : state;
            reason = reason == null ? "" : reason;
            distance = Double.isFinite(distance) ? Math.max(0.0D, distance) : -1.0D;
        }
    }
    /** Stable roster identity, independent of a currently loaded Minecraft entity. */
    public record MemberRef(MemberKind kind, String id) {
        public MemberRef {
            Objects.requireNonNull(kind, "kind");
            if (id == null || id.isBlank() || id.length() > 128)
                throw new IllegalArgumentException("member identity must contain 1..128 characters");
        }
    }

    public enum Stance { AGGRESSIVE("Агрессивно"), DEFENSIVE("Оборонительно"), HOLD("Не двигаться"), PASSIVE("Не драться");
        public final String title; Stance(String t) { title = t; } public Stance next() { return values()[(ordinal() + 1) % values().length]; } }

    /** NaN Y preserves legacy ground-plane semantics / current altitude. */
    public record Order(Kind kind, double x, double y, double z, String target) {
        public Order(Kind kind, double x, double z, String target) { this(kind, x, Double.NaN, z, target); }
        public static Order move(double x, double z) { return new Order(Kind.MOVE, x, Double.NaN, z, ""); }
        public static Order move3d(double x, double y, double z) { return new Order(Kind.MOVE, x, y, z, ""); }
        public static Order of(Kind k) { return new Order(k, 0, Double.NaN, 0, ""); }
        public boolean hasAltitude() { return Double.isFinite(y); }
    }

    public static final class Squad {
        public final String id; public String name; public String owner; public String realm = "";
        public final List<String> members = new ArrayList<>();
        /** Physical UUIDs for typed roster entries; used only for live selection/feedback. */
        public final Map<MemberRef, String> recipientEntities = new LinkedHashMap<>();
        /** Generation-scoped per-member execution receipts; physical UUID bindings remain runtime-only. */
        public final Map<MemberRef, ParticipantFeedback> participantFeedback = new LinkedHashMap<>();
        /** Last adapter-dispatched order; prevents identical commands from resetting live navigation. */
        public final Map<MemberRef, String> dispatchedParticipantOrders = new HashMap<>();
        /** Monotonic command epoch; late adapter feedback from older epochs is rejected. */
        private long orderGeneration;
        public long orderGeneration() { return orderGeneration; }
        private void advanceOrderGeneration() {
            // Never wrap: reusing an old epoch could make a delayed adapter result look current.
            orderGeneration = Math.incrementExact(orderGeneration);
            invalidateParticipantExecution(this);
        }
        /** Stable per-body formation slot IDs; independent of the currently loaded subset. */
        /** Mutations are tracked so hot controller ticks never rebuild/repair a stable roster. */
        private boolean formationSlotsDirty = true;
        /** Monotonic generation used by the controller's immutable geometry cache. */
        private long formationRevision;
        public final Map<String, Integer> formationSlots;

        private void markFormationSlotsDirty() {
            formationSlotsDirty = true;
            formationRevision++;
        }

        public long formationRevision() { return formationRevision; }

        private final class FormationSlotMap extends LinkedHashMap<String, Integer> {
            @Override public Integer put(String key, Integer value) {
                Integer previous = super.put(key, value);
                if (!Objects.equals(previous, value)) markFormationSlotsDirty();
                return previous;
            }
            @Override public void putAll(Map<? extends String, ? extends Integer> values) {
                if (values == null || values.isEmpty()) return;
                super.putAll(values);
                markFormationSlotsDirty();
            }
            @Override public Integer remove(Object key) {
                boolean existed = containsKey(key);
                Integer previous = super.remove(key);
                if (existed) markFormationSlotsDirty();
                return previous;
            }
            @Override public void clear() {
                if (!isEmpty()) { super.clear(); markFormationSlotsDirty(); }
            }
        }
        /** Per-command deployment overrides. Empty means use the canonical preset slots. */
        public final Map<String, double[]> deploymentSlots = new LinkedHashMap<>();
        /** Members temporarily ordered outside their permanent formation; persisted until a squad-wide order. */
        public final Set<String> detachedMembers = new LinkedHashSet<>();
        /** Typed permanent roster. members remains the legacy troop-execution projection. */
        public final List<MemberRef> roster = new RosterList();

        private final class RosterList extends AbstractList<MemberRef> {
            private final List<MemberRef> values = new ArrayList<>();

            @Override public MemberRef get(int index) { return values.get(index); }
            @Override public int size() { return values.size(); }

            @Override public MemberRef set(int index, MemberRef member) {
                MemberRef previous = values.set(index, Objects.requireNonNull(member, "member"));
                if (!Objects.equals(previous, member)) markFormationSlotsDirty();
                return previous;
            }

            @Override public void add(int index, MemberRef member) {
                values.add(index, Objects.requireNonNull(member, "member"));
                modCount++;
                markFormationSlotsDirty();
            }

            @Override public boolean addAll(Collection<? extends MemberRef> members) {
                return addAll(size(), members);
            }

            @Override public boolean addAll(int index, Collection<? extends MemberRef> members) {
                Objects.requireNonNull(members, "members");
                if (members.isEmpty()) return false;
                List<MemberRef> checked = new ArrayList<>(members.size());
                for (MemberRef member : members) checked.add(Objects.requireNonNull(member, "member"));
                boolean changed = values.addAll(index, checked);
                if (changed) {
                    modCount++;
                    markFormationSlotsDirty();
                }
                return changed;
            }

            @Override public MemberRef remove(int index) {
                MemberRef removed = values.remove(index);
                modCount++;
                markFormationSlotsDirty();
                return removed;
            }

            @Override protected void removeRange(int fromIndex, int toIndex) {
                if (fromIndex == toIndex) return;
                values.subList(fromIndex, toIndex).clear();
                modCount++;
                markFormationSlotsDirty();
            }

            @Override public void clear() {
                removeRange(0, size());
            }
        }
        public Formations.Type formation = Formations.Type.BLOCK; public Stance stance = Stance.DEFENSIVE;
        /** Persistent distance between canonical formation slots (blocks). */
        public double formationSpacing = 1.7D;
        /** Independent distance between formation ranks, persisted with the canonical squad. */
        public double formationRankSpacing = 1.7D;
        public int formationColumns;
        /** Longitudinal scale of the explicitly deployed formation footprint. */
        public double formationDepthScale = 1.0D;
        /** Persisted frontage width in world blocks; zero means derive from legacy columns/spacing. */
        public double formationFrontSpan;
        /** Once explicitly formed, members keep their assigned slots while idle/holding. */
        public boolean formationLocked;
        public final Deque<Order> queue = new ArrayDeque<>();
        public double cx, cz, yaw;
        public int initial;                      // начальный состав: от него считаются потери для морали
        public double morale = 1.0;
        public boolean routed;
        public int lastAlive = -1;               // для шага морали (не сохраняется)
        /** Canonical wf-people Character ID appointed to command this squad. */
        public String leaderCharacterId = "";
        public boolean leaderHero;
        public int leadershipRank;
        /** Ephemeral RTS selection overlay; never changes canonical squad membership. */
        public boolean transientSelection;
        /** Completed temporary overlays remain visible as receipts but leave the execution loop. */
        public boolean finishedTransient;
        /** Ephemeral server-authoritative execution feedback; never persisted in the canonical roster snapshot. */
        public String executionState = "IDLE";
        public String executionReason = "";
        public int executionLoaded, executionTotal, executionMoving, executionBlocked, executionWaiting;
        public double patrolOriginX,patrolOriginZ,patrolDestinationX,patrolDestinationZ;
        public boolean patrolReturning;
        Squad(String id, String name, String owner) {
            this.id = id;
            this.name = name;
            this.owner = owner;
            this.formationSlots = new FormationSlotMap();
        }
        public Order current() { return queue.peekFirst(); }
    }

    public static final int MAX_SIZE = 40;
    private final Map<String, Squad> squads = new LinkedHashMap<>();
    private final Map<String, String> transientByMember = new HashMap<>();
    private final Map<MemberRef, String> transientByRosterMember = new HashMap<>();
    /** Formation-only checkpoints for temporary groups; never become canonical squads. */
    private final Map<String, SavedTransientLayout> savedTransientLayouts = new LinkedHashMap<>();
    private record SavedTransientLayout(String owner, List<MemberRef> roster, Formations.Type formation,
                                        double spacing, double rankSpacing, int columns, double depthScale,
                                        double frontSpan, boolean locked, Stance stance, String realm,
                                        double cx, double cz, double yaw, Map<String, Integer> slots) {}
    /** Source squads fully leased by explicit multi-squad battle-group commands. */
    private final Map<String, String> transientBySourceSquad = new HashMap<>();
    private int counter = 1;

    /**
     * Idempotent squad creation for durable RTS deployment plans. Existing members are
     * reconciled into the requested stable squad ID instead of allocating duplicate groups.
     */
    public Squad createWithId(String stableId, String owner, String name, String realm,
                              double centerX, double centerZ, Collection<String> members) {
        if (stableId == null || !stableId.matches("[A-Za-z0-9_.:-]{1,128}"))
            throw new IllegalArgumentException("stable squad ID is invalid");
        if (owner == null || owner.isBlank() || members == null || members.isEmpty() || members.size() > MAX_SIZE)
            throw new IllegalArgumentException("stable squad owner and 1..40 members are required");
        if (!Double.isFinite(centerX) || !Double.isFinite(centerZ))
            throw new IllegalArgumentException("stable squad center must be finite");
        Squad squad = squads.get(stableId);
        if (squad != null && !squad.owner.equals(owner))
            throw new IllegalStateException("stable squad ID belongs to another owner");
        if (squad == null) {
            squad = new Squad(stableId, name == null || name.isBlank() ? "Отряд" : name, owner);
            squads.put(stableId, squad);
        }
        squad.name = name == null || name.isBlank() ? squad.name : name;
        squad.realm = realm == null ? "" : realm;
        squad.cx = centerX;
        squad.cz = centerZ;
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String member : members) {
            if (member == null || member.isBlank()) continue;
            unique.add(member);
        }
        if (unique.size() > MAX_SIZE) throw new IllegalArgumentException("stable squad exceeds maximum size");
        for (String member : unique) {
            Squad current = squadOf(member);
            if (current != null && current != squad) remove(member);
            if (!squad.members.contains(member)) squad.members.add(member);
            MemberRef ref = new MemberRef(MemberKind.TROOP, member);
            if (!squad.roster.contains(ref)) squad.roster.add(ref);
        }
        squad.initial = Math.max(squad.initial, squad.members.size());
        return squad;
    }

    /** Idempotent one-or-more external-Mob roster creation; original Mob UUID remains the roster identity. */
    public Squad createExternalOnlyWithId(String stableId, String owner, String name, String realm,
                                          double centerX, double centerZ) {
        if (stableId == null || !stableId.matches("[A-Za-z0-9_.:-]{1,128}")
                || owner == null || owner.isBlank() || !Double.isFinite(centerX) || !Double.isFinite(centerZ))
            throw new IllegalArgumentException("external-only squad identity/owner/center is invalid");
        Squad squad = squads.get(stableId);
        if (squad != null && !owner.equals(squad.owner))
            throw new IllegalStateException("stable external squad ID belongs to another owner");
        if (squad == null) {
            squad = new Squad(stableId, name == null || name.isBlank() ? "Внешний отряд" : name, owner);
            squads.put(stableId, squad);
        }
        squad.name = name == null || name.isBlank() ? squad.name : name;
        squad.realm = realm == null ? "" : realm;
        squad.cx = centerX;
        squad.cz = centerZ;
        return squad;
    }

    public Squad create(String owner, String name, Collection<String> members) {
        if (owner == null || owner.isBlank()) throw new IllegalArgumentException("owner is required");
        if (members == null) throw new IllegalArgumentException("members are required");
        int id = counter++;
        Squad s = new Squad("s" + id, name == null || name.isBlank() ? "Отряд " + id : name, owner);
        Set<String> unique = new LinkedHashSet<>();
        for (String member : members) {
            if (member == null || member.isBlank() || !unique.add(member) || s.members.size() >= MAX_SIZE) continue;
            remove(member);
            s.members.add(member);
            s.roster.add(new MemberRef(MemberKind.TROOP, member));
        }
        s.initial = s.members.size();
        squads.put(s.id, s);
        return s;
    }

    /** Creates one permanent mixed roster; foreign ownership rejects the operation before mutation. */
    public Squad createMixed(String owner, String name, Collection<String> troopIds, Collection<MemberRef> otherMembers) {
        if (owner == null || owner.isBlank() || troopIds == null || otherMembers == null) throw new IllegalArgumentException("owner and member collections are required");
        LinkedHashSet<String> troops = new LinkedHashSet<>();
        for (String id : troopIds) if (id != null && !id.isBlank()) troops.add(id);
        LinkedHashSet<MemberRef> others = new LinkedHashSet<>();
        for (MemberRef member : otherMembers) { if (member == null || member.kind() == MemberKind.TROOP || member.kind() == MemberKind.PLAYER_BODY) throw new IllegalArgumentException("permanent rosters accept CHARACTER, WORKER or EXTERNAL_MOB; player bodies are transient command participants"); others.add(member); }
        if (troops.size() + others.size() < 2 || troops.size() + others.size() > MAX_SIZE) throw new IllegalArgumentException("mixed squad must contain 2.." + MAX_SIZE + " unique members");
        for (String id : troops) { Squad current = squadOf(id); if (current != null && !owner.equals(current.owner)) throw new IllegalStateException("troop belongs to another owner"); }
        for (MemberRef member : others) { Squad current = memberSquadOf(member); if (current != null && !owner.equals(current.owner)) throw new IllegalStateException("character or worker belongs to another owner"); }
        Squad created = create(owner, name, troops);
        for (MemberRef member : others) { Squad previous = memberSquadOf(member); if (previous != null) removeMember(previous.id, member); created.roster.add(member); }
        return created;
    }

    /** Assigns the canonical character identity; empty id clears the appointment. */
    public boolean appointLeader(String squadId, String characterId, boolean hero, int rank) {
        Squad squad = squads.get(squadId);
        if (squad == null) return false;
        String id = characterId == null ? "" : characterId.trim();
        if (id.isEmpty()) {
            squad.leaderCharacterId = "";
            squad.leaderHero = false;
            squad.leadershipRank = 0;
            return true;
        }
        if (id.length() > 64 || !id.matches("[A-Za-z0-9_.:-]+")) return false;
        squad.leaderCharacterId = id;
        squad.leaderHero = hero;
        squad.leadershipRank = Math.max(0, Math.min(10, rank));
        return true;
    }

    /** Add a canonical Character.globalId or stable worker ID to a permanent squad. */
    public boolean addMember(String squadId, MemberRef member) {
        Squad squad = squads.get(squadId);
        if (squad == null || squad.transientSelection || member == null || member.kind() == MemberKind.PLAYER_BODY
                || squad.roster.size() >= MAX_SIZE || memberSquadOf(member) != null) return false;
        squad.roster.add(member);
        return true;
    }

    /** Removes only a non-troop roster entry; troop lifecycle remains owned by remove(String). */
    public boolean removeMember(String squadId, MemberRef member) {
        Squad squad = squads.get(squadId);
        if (squad == null || squad.transientSelection || member == null || member.kind() == MemberKind.TROOP
                || member.kind() == MemberKind.PLAYER_BODY) return false;
        boolean removed = squad.roster.remove(member);
        if (removed) {
            String overlayId = transientByRosterMember.remove(member);
            Squad overlay = overlayId == null ? null : squads.get(overlayId);
            if (overlay != null && overlay.transientSelection) {
                overlay.roster.remove(member);
                overlay.recipientEntities.remove(member);
                overlay.participantFeedback.remove(member);
                overlay.dispatchedParticipantOrders.remove(member);
                overlay.formationSlots.remove(formationSlotKey(member));
                if (overlay.roster.isEmpty()) { releaseSourceSquadLeases(overlay.id); squads.remove(overlay.id); }
            }
            squad.formationSlots.remove(formationSlotKey(member));
        }
        if (removed && member.kind() == MemberKind.CHARACTER && member.id().equals(squad.leaderCharacterId)) { squad.leaderCharacterId = ""; squad.leaderHero = false; squad.leadershipRank = 0; }
        if (removed && squad.roster.isEmpty() && squad.members.isEmpty()) squads.remove(squad.id);
        return removed;
    }

    public Squad memberSquadOf(MemberRef member) {
        if (member == null) return null;
        for (Squad squad : squads.values())
            if (!squad.transientSelection && squad.roster.contains(member)) return squad;
        return null;
    }

    public List<MemberRef> rosterOf(String squadId) {
        Squad squad = squads.get(squadId);
        return squad == null ? List.of() : List.copyOf(squad.roster);
    }

    public int memberCount(Squad squad) { return squad == null ? 0 : squad.roster.size(); }

    /** Repair every canonical roster slot once; safe to call once per controller pass. */
    public void normalizeFormationSlots(String squadId) {
        Squad squad = squads.get(squadId);
        if (squad == null || !squad.formationSlotsDirty) return;
        Map<Integer, MemberRef> firstOwnerBySlot = new LinkedHashMap<>();
        Map<MemberRef, Integer> existingByMember = new LinkedHashMap<>();
        Set<String> rosterKeys = new HashSet<>();
        for (MemberRef rosterMember : squad.roster) {
            String key = formationSlotKey(rosterMember);
            rosterKeys.add(key);
            Integer existing = readFormationSlot(squad, rosterMember);
            existingByMember.put(rosterMember, existing);
            if (existing != null && existing >= 0 && existing < MAX_SIZE)
                firstOwnerBySlot.putIfAbsent(existing, rosterMember);
        }
        // Temporary overlays reserve slots for unselected members of their source
        // squads. Their slot map is a frozen deployment snapshot, not a roster map.
        // For canonical squads, prune only valid orphaned slots; preserve corrupt
        // legacy values untouched while excluding them from occupancy below.
        if (squad.transientSelection) {
            squad.formationSlotsDirty = false;
            return;
        }
        squad.formationSlots.entrySet().removeIf(entry ->
                !rosterKeys.contains(entry.getKey()) && entry.getValue() != null
                        && entry.getValue() >= 0 && entry.getValue() < MAX_SIZE);
        boolean[] occupied = new boolean[MAX_SIZE];
        for (Integer slot : firstOwnerBySlot.keySet()) occupied[slot] = true;
        for (MemberRef rosterMember : squad.roster) {
            Integer existing = existingByMember.get(rosterMember);
            if (existing != null && existing >= 0 && existing < MAX_SIZE
                    && rosterMember.equals(firstOwnerBySlot.get(existing))) continue;
            int slot = firstFreeFormationSlot(occupied);
            if (slot < 0) break;
            squad.formationSlots.put(formationSlotKey(rosterMember), slot);
            occupied[slot] = true;
        }
        squad.formationSlotsDirty = false;
    }

    /** Read an already-normalized canonical slot without mutating persistent state. */
    public int formationSlot(String squadId, MemberRef member) {
        Squad squad = squads.get(squadId);
        if (squad == null || member == null) return -1;
        if (squad.formationSlotsDirty) normalizeFormationSlots(squadId);
        Integer slot = readFormationSlot(squad, member);
        return slot == null || slot < 0 || slot >= MAX_SIZE ? -1 : slot;
    }

    /** Ensure one slot for interactive/legacy callers; controller loops should normalize once. */
    public int ensureFormationSlot(String squadId, MemberRef member) {
        Squad squad = squads.get(squadId);
        if (squad == null || member == null) return -1;
        normalizeFormationSlots(squadId);
        int existing = formationSlot(squadId, member);
        if (existing >= 0) return existing;
        boolean[] occupied = new boolean[MAX_SIZE];
        for (Integer slot : squad.formationSlots.values())
            if (slot != null && slot >= 0 && slot < MAX_SIZE) occupied[slot] = true;
        int allocated = firstFreeFormationSlot(occupied);
        if (allocated >= 0) squad.formationSlots.put(formationSlotKey(member), allocated);
        return allocated;
    }


    /**
     * Atomically exchange two permanent roster members' canonical formation slots.
     * Used by frontline rotation: the wounded member receives the reserve's rear slot
     * and the reserve receives the wounded member's frontline slot. No roster identity,
     * order generation, or unrelated participant slot is changed.
     */
    public boolean swapFormationSlots(String squadId, MemberRef first, MemberRef second) {
        Squad squad = squads.get(squadId);
        if (squad == null || squad.transientSelection || first == null || second == null
                || first.equals(second) || !squad.roster.contains(first) || !squad.roster.contains(second))
            return false;
        normalizeFormationSlots(squadId);
        String firstKey = formationSlotKey(first);
        String secondKey = formationSlotKey(second);
        Integer firstSlot = squad.formationSlots.get(firstKey);
        Integer secondSlot = squad.formationSlots.get(secondKey);
        if (firstSlot == null || secondSlot == null || firstSlot.equals(secondSlot)
                || firstSlot < 0 || secondSlot < 0 || firstSlot >= MAX_SIZE || secondSlot >= MAX_SIZE)
            return false;
        // LinkedHashMap updates preserve key order and the stable member-to-slot mapping.
        squad.formationSlots.put(firstKey, secondSlot);
        squad.formationSlots.put(secondKey, firstSlot);
        return true;
    }

    private static String formationSlotKey(MemberRef member) {
        return member.kind().name() + ":" + member.id();
    }

    private static Integer readFormationSlot(Squad squad, MemberRef member) {
        String key = formationSlotKey(member);
        Integer existing = squad.formationSlots.get(key);
        if (existing == null && member.kind() == MemberKind.TROOP) {
            existing = squad.formationSlots.remove(member.id());
            if (existing != null) squad.formationSlots.put(key, existing);
        }
        return existing;
    }

    private static int firstFreeFormationSlot(boolean[] occupied) {
        for (int slot = 0; slot < occupied.length; slot++)
            if (!occupied[slot]) return slot;
        return -1;
    }

    /** Compatibility overload for legacy troop UUID call sites. */
    public int ensureFormationSlot(String squadId, String troopId) {
        return ensureFormationSlot(squadId, new MemberRef(MemberKind.TROOP, troopId));
    }

    /** Finished transient controllers are receipts, not live squads or command targets. */
    public Squad get(String id) {
        Squad squad = squads.get(id);
        return squad == null || squad.finishedTransient ? null : squad;
    }
    public Collection<Squad> all() { return squads.values().stream().filter(s -> !s.transientSelection).toList(); }
    /** Read-only snapshot of canonical and ephemeral groups for diagnostics/rendering/tests. */
    public Collection<Squad> allIncludingTransient() { return List.copyOf(squads.values()); }
    public List<Squad> of(String owner) { List<Squad> l = new ArrayList<>(); for (Squad s : squads.values()) if (!s.transientSelection && s.owner.equals(owner)) l.add(s); return l; }

    public Squad squadOf(String unit) { for (Squad s : squads.values()) if (!s.transientSelection && s.members.contains(unit)) return s; return null; }

    /**
     * Transfers complete permanent troop squads with a captured fort. Partial squad
     * transfers are rejected so a campaign result cannot silently split a fixed roster.
     */
    public int transferTroopSquads(Collection<String> troopIds, String newOwner, String newRealm) {
        if (troopIds == null || newOwner == null || newOwner.isBlank()
                || newRealm == null || newRealm.isBlank())
            throw new IllegalArgumentException("fort squad transfer requires troop IDs, owner and realm");
        Set<String> transferred = new HashSet<>(troopIds);
        List<Squad> affected = squads.values().stream()
                .filter(s -> !s.transientSelection && s.members.stream().anyMatch(transferred::contains))
                .toList();
        int changed = 0;
        for (Squad source : affected) {
            List<String> moving = source.members.stream().filter(transferred::contains).toList();
            if (moving.isEmpty()) continue;
            if (moving.size() == source.members.size()) {
                source.owner = newOwner;
                source.realm = newRealm;
                changed++;
                continue;
            }
            // A mixed/field squad may contain members that did not take part in this fort
            // battle. Split only the transferred physical bodies; never transfer command
            // ownership of unrelated workers or soldiers with them.
            String id = "s" + counter++;
            Squad garrison = new Squad(id, source.name + " · гарнизон", newOwner);
            garrison.realm = newRealm;
            garrison.formation = source.formation;
            garrison.formationSpacing = source.formationSpacing;
            garrison.formationRankSpacing = source.formationRankSpacing;
            garrison.formationColumns = source.formationColumns;
            garrison.formationDepthScale = source.formationDepthScale;
            garrison.formationFrontSpan = source.formationFrontSpan;
            garrison.formationLocked = source.formationLocked;
            garrison.stance = source.stance;
            garrison.morale = source.morale;
            garrison.routed = source.routed;
            garrison.cx = source.cx;
            garrison.cz = source.cz;
            garrison.yaw = source.yaw;
            garrison.initial = moving.size();
            for (String member : moving) {
                source.members.remove(member);
                source.roster.remove(new MemberRef(MemberKind.TROOP, member));
                Integer slot = source.formationSlots.remove("TROOP:" + member);
                if (slot == null) slot = source.formationSlots.remove(member);
                garrison.members.add(member);
                garrison.roster.add(new MemberRef(MemberKind.TROOP, member));
                if (slot != null) garrison.formationSlots.put("TROOP:" + member, slot);
            }
            squads.put(garrison.id, garrison);
            if (source.members.isEmpty() && source.roster.isEmpty()) squads.remove(source.id);
            changed++;
        }
        return changed;
    }

    public List<String> fullySelectedSquadIds(String owner, Collection<String> selectedUnits) {
        if (owner == null || owner.isBlank() || selectedUnits == null || selectedUnits.isEmpty())
            return List.of();
        Set<String> unique = new LinkedHashSet<>();
        for (String id : selectedUnits) if (id != null && !id.isBlank()) unique.add(id);
        Map<Squad, Integer> selectedBySquad = new LinkedHashMap<>();
        for (String id : unique) {
            Squad squad = squadOf(id);
            if (squad != null && owner.equals(squad.owner))
                selectedBySquad.merge(squad, 1, Integer::sum);
        }
        List<String> result = new ArrayList<>();
        for (Map.Entry<Squad, Integer> entry : selectedBySquad.entrySet()) {
            Squad squad = entry.getKey();
            if (!squad.members.isEmpty() && entry.getValue() == squad.members.size())
                result.add(squad.id);
        }
        return List.copyOf(result);
    }

    public List<Squad> executionSquads() {
        return squads.values().stream().filter(s -> !s.finishedTransient).toList();
    }

    public List<String> controlledMembers(Squad squad) {
        if (squad == null) return List.of();
        if (squad.transientSelection) return squad.finishedTransient ? List.of() : List.copyOf(squad.members);
        // Explicit battle groups lease each source squad as a whole. Ordinary partial
        // selections lease only their selected members and leave the rest executable.
        if (transientBySourceSquad.containsKey(squad.id)) return List.of();
        List<String> available = new ArrayList<>(squad.members.size());
        for (String member : squad.members) {
            MemberRef ref = new MemberRef(MemberKind.TROOP, member);
            if (transientByMember.containsKey(member) || transientByRosterMember.containsKey(ref)
                    || squad.detachedMembers.contains(member)) continue;
            available.add(member);
        }
        return List.copyOf(available);
    }

    private void releaseSourceSquadLeases(String overlayId) {
        if (overlayId == null || overlayId.isBlank()) return;
        transientBySourceSquad.entrySet().removeIf(entry -> overlayId.equals(entry.getValue()));
    }

    /** Adds typed participants to an existing ephemeral controller without changing canonical rosters. */
    public boolean addTransientMembers(String owner, String squadId, Collection<MemberRef> members,
                                       Map<MemberRef, String> physicalEntityIds) {
        Squad overlay = squads.get(squadId);
        if (overlay == null || !overlay.transientSelection || overlay.finishedTransient
                || owner == null || !owner.equals(overlay.owner) || members == null
                || physicalEntityIds == null) return false;
        for (MemberRef member : members) {
            if (member == null || member.kind() == MemberKind.TROOP
                    || overlay.roster.contains(member)) continue;
            Squad canonical = memberSquadOf(member);
            if (canonical == null || !owner.equals(canonical.owner)) continue;
            if (overlay.roster.size() >= MAX_SIZE) break;
            if (overlay.roster.isEmpty()) {
                overlay.formation = canonical.formation;
                overlay.formationSpacing = canonical.formationSpacing;
                overlay.formationRankSpacing = canonical.formationRankSpacing;
                overlay.formationColumns = canonical.formationColumns;
                overlay.formationDepthScale = canonical.formationDepthScale;
                overlay.formationFrontSpan = canonical.formationFrontSpan;
                overlay.stance = canonical.stance;
                overlay.realm = canonical.realm;
                overlay.cx = canonical.cx;
                overlay.cz = canonical.cz;
                overlay.yaw = canonical.yaw;
            }
            overlay.roster.add(member);
            Integer stableSlot = readFormationSlot(canonical, member);
            if (stableSlot != null && stableSlot >= 0 && stableSlot < MAX_SIZE)
                overlay.formationSlots.put(formationSlotKey(member), stableSlot);
            transientByRosterMember.put(member, overlay.id);
            String entityId = physicalEntityIds.get(member);
            if (entityId != null && !entityId.isBlank()) overlay.recipientEntities.put(member, entityId);
            overlay.participantFeedback.put(member, new ParticipantFeedback(
                    "ACCEPTED", "Приказ принят адаптером; ожидается подтверждение исполнения",
                    entityId != null && !entityId.isBlank(), false, false, -1.0D));
        }
        overlay.initial = overlay.roster.size();
        return !overlay.roster.isEmpty();
    }

    public boolean isTransientControlled(MemberRef member) {
        return member != null && (member.kind() == MemberKind.TROOP
                ? transientByMember.containsKey(member.id())
                : transientByRosterMember.containsKey(member));
    }

    public Squad transientSquadFor(MemberRef member) {
        if (member == null) return null;
        String id = member.kind() == MemberKind.TROOP
                ? transientByMember.get(member.id()) : transientByRosterMember.get(member);
        Squad squad = id == null ? null : squads.get(id);
        return squad != null && squad.transientSelection && !squad.finishedTransient ? squad : null;
    }

    public List<MemberRef> controlledRosterMembers(Squad squad) {
        if (squad == null || squad.finishedTransient) return List.of();
        if (squad.transientSelection) return List.copyOf(squad.roster);
        // A cross-squad battle group leases each source squad as a whole. An ordinary
        // partial selection leases only its selected identities; the rest keep control.
        if (transientBySourceSquad.containsKey(squad.id)) return List.of();
        List<MemberRef> available = new ArrayList<>(squad.roster.size());
        for (MemberRef member : squad.roster) {
            if (isTransientControlled(member)
                    || (member.kind() == MemberKind.TROOP && squad.detachedMembers.contains(member.id())))
                continue;
            available.add(member);
        }
        return List.copyOf(available);
    }

    public void setParticipantFeedback(String squadId, MemberRef member, long generation,
                                        ParticipantFeedback feedback) {
        Squad squad = squads.get(squadId);
        if (squad == null || member == null || !squad.roster.contains(member)
                || generation != squad.orderGeneration) return;
        if (feedback == null) squad.participantFeedback.remove(member);
        else squad.participantFeedback.put(member, new ParticipantFeedback(feedback.state(), feedback.reason(),
                feedback.loaded(), feedback.moving(), feedback.blocked(), feedback.distance(), generation));
    }

    /**
     * Queue advancement waits for every non-troop executor to reach a terminal outcome.
     * TroopEntity completion is evaluated by TroopController's native formation path.
     * A rejected participant must not deadlock the whole mixed group; its failure remains
     * visible in feedback while the other participants finish the current order.
     * Civilian workers are intentionally excluded from direct ATTACK orders.
     */
    public boolean nonTroopParticipantsComplete(Squad squad, Kind orderKind) {
        if (squad == null || orderKind == null) return false;
        for (MemberRef member : squad.roster) {
            if (member.kind() == MemberKind.TROOP) continue;
            if (orderKind == Kind.ATTACK && member.kind() == MemberKind.WORKER) continue;
            ParticipantFeedback feedback = squad.participantFeedback.get(member);
            if (feedback == null || feedback.generation() != squad.orderGeneration
                    || !("COMPLETED".equals(feedback.state()) || "REJECTED".equals(feedback.state()))) return false;
        }
        return true;
    }

    /** True only when every applicable non-troop participant reported successful completion. */
    public boolean nonTroopParticipantsSucceeded(Squad squad, Kind orderKind) {
        if (squad == null || orderKind == null) return false;
        for (MemberRef member : squad.roster) {
            if (member.kind() == MemberKind.TROOP) continue;
            if (orderKind == Kind.ATTACK && member.kind() == MemberKind.WORKER) continue;
            ParticipantFeedback feedback = squad.participantFeedback.get(member);
            if (feedback == null || feedback.generation() != squad.orderGeneration
                    || !"COMPLETED".equals(feedback.state())) return false;
        }
        return true;
    }

    /** Compatibility path for non-adapter callers; adapters use an explicitly captured generation. */
    public void setParticipantFeedback(String squadId, MemberRef member, ParticipantFeedback feedback) {
        Squad squad = squads.get(squadId);
        if (squad != null) setParticipantFeedback(squadId, member, squad.orderGeneration, feedback);
    }

    /** Clears adapter results when a different order becomes active. */
    private static void invalidateParticipantExecution(Squad squad) {
        if (squad == null) return;
        // Lifecycle receipts belong to the participant identity, not to the active
        // order epoch. Keep death/capture history when a surviving squad gets a new order.
        squad.participantFeedback.entrySet().removeIf(entry -> {
            ParticipantFeedback feedback = entry.getValue();
            return feedback == null || (!"DEAD".equals(feedback.state())
                    && !"CAPTURED".equals(feedback.state()));
        });
        squad.dispatchedParticipantOrders.clear();
    }

    public String recipientEntityId(Squad squad, MemberRef member) {
        if (squad == null || member == null) return "";
        if (member.kind() == MemberKind.TROOP || member.kind() == MemberKind.EXTERNAL_MOB
                || member.kind() == MemberKind.PLAYER_BODY) return member.id();
        return squad.recipientEntities.getOrDefault(member, "");
    }

    /**
     * Rebinds a loaded physical body to its canonical roster identity after chunk/world reload.
     * The mapping is intentionally runtime-only; entity UUIDs remain owned by Minecraft.
     */
    public boolean bindRecipient(MemberRef member, String physicalEntityId) {
        if (member == null || physicalEntityId == null || physicalEntityId.isBlank()) return false;
        try { java.util.UUID.fromString(physicalEntityId); }
        catch (IllegalArgumentException invalid) { return false; }
        Squad squad = memberSquadOf(member);
        if (squad == null || squad.transientSelection || !squad.roster.contains(member)) return false;
        // A runtime entity UUID must never resolve to two different canonical members,
        // even when those members belong to different permanent squads.
        for (Squad candidate : squads.values()) {
            if (candidate.transientSelection) continue;
            for (Map.Entry<MemberRef, String> binding : candidate.recipientEntities.entrySet()) {
                if (physicalEntityId.equals(binding.getValue()) && !member.equals(binding.getKey())) return false;
            }
        }
        squad.recipientEntities.put(member, physicalEntityId);
        return true;
    }

    /** True only when an adapter must receive a new order; WAITING retries after an entity reload. */
    public boolean claimParticipantOrder(String squadId, MemberRef member, String signature) {
        Squad squad = squads.get(squadId);
        if (squad == null || member == null || signature == null || !squad.roster.contains(member)) return false;
        String previous = squad.dispatchedParticipantOrders.get(member);
        ParticipantFeedback feedback = squad.participantFeedback.get(member);
        if (signature.equals(previous) && feedback != null
                && !"WAITING".equals(feedback.state()) && !"BLOCKED".equals(feedback.state())) return false;
        squad.dispatchedParticipantOrders.put(member, signature);
        return true;
    }

    private void reclaimTransientMembers(Squad canonical) {
        if (canonical == null || canonical.transientSelection) return;
        transientBySourceSquad.remove(canonical.id);
        canonical.detachedMembers.clear();
        for (MemberRef member : new ArrayList<>(canonical.roster)) {
            String overlayId = member.kind() == MemberKind.TROOP
                    ? transientByMember.remove(member.id()) : transientByRosterMember.remove(member);
            Squad overlay = overlayId == null ? null : squads.get(overlayId);
            if (overlay == null || !overlay.transientSelection) continue;
            overlay.members.remove(member.id());
            overlay.roster.remove(member);
            overlay.recipientEntities.remove(member);
            overlay.participantFeedback.remove(member);
            overlay.dispatchedParticipantOrders.remove(member);
            overlay.formationSlots.remove(formationSlotKey(member));
            if (member.kind() == MemberKind.TROOP) overlay.formationSlots.remove(member.id());
            if (overlay.roster.isEmpty()) { releaseSourceSquadLeases(overlay.id); squads.remove(overlay.id); }
        }
    }

    /** Preserve a terminal lifecycle receipt before the physical member leaves its canonical roster. */
    public boolean recordTroopTerminalReceipt(String troopId, String state, String reason) {
        Squad squad = squadOf(troopId);
        if (squad == null || state == null
                || !("DEAD".equals(state) || "CAPTURED".equals(state))) return false;
        MemberRef member = new MemberRef(MemberKind.TROOP, troopId);
        squad.participantFeedback.put(member, new ParticipantFeedback(state,
                reason == null ? "" : reason, false, false, false, -1.0D, squad.orderGeneration));
        return true;
    }

    /** Убирает солдата из его отряда (смерть, роспуск). Пустой отряд исчезает. */
    public void remove(String unit) {
        String overlayId = transientByMember.remove(unit);
        Squad overlay = overlayId == null ? null : squads.get(overlayId);
        if (overlay != null && overlay.transientSelection) {
            MemberRef ref = new MemberRef(MemberKind.TROOP, unit);
            overlay.members.remove(unit);
            overlay.roster.remove(ref);
            overlay.recipientEntities.remove(ref);
            overlay.participantFeedback.remove(ref);
            overlay.dispatchedParticipantOrders.remove(ref);
            overlay.formationSlots.remove(formationSlotKey(ref));
            overlay.formationSlots.remove(unit);
            if (overlay.roster.isEmpty()) { releaseSourceSquadLeases(overlay.id); squads.remove(overlay.id); }
        }
        Squad s = squadOf(unit);
        if (s == null) return;
        s.members.remove(unit);
        s.detachedMembers.remove(unit);
        s.roster.remove(new MemberRef(MemberKind.TROOP, unit));
        s.formationSlots.remove("TROOP:" + unit);
        s.formationSlots.remove(unit);
        if (s.members.isEmpty() && s.roster.isEmpty()) squads.remove(s.id);
    }

    public void command(String squadId, Order o, boolean queue) {
        Squad s = squads.get(squadId);
        if (s == null) return;
        // A new order to the canonical permanent squad reclaims any temporary
        // execution overlays created by partial RTS selection. Membership and
        // formation slots stay canonical; only the temporary control lease ends.
        if (!s.transientSelection) reclaimTransientMembers(s);
        // Any ordinary command returns to the canonical preset footprint. A drag
        // deployment is a temporary override, never a mutation of the base preset.
        if (o.kind() != Kind.REFORM) s.deploymentSlots.clear();
        if (o.kind() == Kind.STOP) {
            s.advanceOrderGeneration();
            s.queue.clear();
            s.patrolReturning = false;
            s.queue.addLast(o);
            s.executionState = "ACCEPTED";
            s.executionReason = "";
            return;
        }
        boolean hadActiveOrder = queue && s.current() != null;
        if (!hadActiveOrder) s.advanceOrderGeneration();
        if(o.kind()==Kind.PATROL&&!queue){
            s.patrolOriginX=Double.isFinite(s.cx)?s.cx:0;
            s.patrolOriginZ=Double.isFinite(s.cz)?s.cz:0;
            s.patrolDestinationX=o.x();s.patrolDestinationZ=o.z();
            s.patrolReturning=false;
        }
        if (!queue) s.queue.clear();
        s.queue.addLast(o);
        s.executionState = hadActiveOrder ? "EXECUTING" : "ACCEPTED";
        s.executionReason = "";
    }

    /** Temporary RTS overlay: execution takeover without changing permanent membership. */
    public Squad commandUnits(String owner, Collection<String> units, Order o, boolean queue) {
        return commandUnits(owner, units, o, queue, false);
    }

    /** Creates one temporary battle-group controller even when selection covers several whole squads. */
    public Squad commandBattleGroup(String owner, Collection<String> units, Order o) {
        return commandUnits(owner, units, o, false, true);
    }

    /** One ephemeral controller for a mixed selection; typed identities stay canonical. */
    public Squad commandBattleGroup(String owner, Collection<String> troopIds,
                                    Collection<MemberRef> otherMembers,
                                    Map<MemberRef, String> physicalEntityIds, Order order) {
        return commandUnits(owner, troopIds, otherMembers, physicalEntityIds, order, false, true);
    }

    /** Immediate/queued unified command for selected troops, Characters, workers and adopted mobs. */
    public Squad commandMixedUnits(String owner, Collection<String> troopIds,
                                   Collection<MemberRef> otherMembers,
                                   Map<MemberRef, String> physicalEntityIds, Order order, boolean queue) {
        return commandUnits(owner, troopIds, otherMembers, physicalEntityIds, order, queue, true);
    }

    private Squad commandUnits(String owner, Collection<String> units, Order o, boolean queue, boolean forceOverlay) {
        return commandUnits(owner, units, List.of(), Map.of(), o, queue, forceOverlay);
    }

    private Squad commandUnits(String owner, Collection<String> units, Collection<MemberRef> otherMembers,
                               Map<MemberRef, String> physicalEntityIds, Order o,
                               boolean queue, boolean forceOverlay) {
        if (owner == null || owner.isBlank() || units == null || otherMembers == null
                || physicalEntityIds == null || o == null) return null;
        for (Squad existing : new ArrayList<>(squads.values())) {
            if (existing.transientSelection && existing.finishedTransient && owner.equals(existing.owner)) {
                releaseSourceSquadLeases(existing.id);
                squads.remove(existing.id);
            }
        }

        LinkedHashSet<MemberRef> selected = new LinkedHashSet<>();
        for (String unit : units) {
            if (unit == null || unit.isBlank()) continue;
            Squad canonical = squadOf(unit);
            String overlayId = transientByMember.get(unit);
            Squad previous = overlayId == null ? null : squads.get(overlayId);
            if ((canonical != null && owner.equals(canonical.owner))
                    || (previous != null && previous.transientSelection && owner.equals(previous.owner)))
                selected.add(new MemberRef(MemberKind.TROOP, unit));
        }
        for (MemberRef member : otherMembers) {
            if (member == null || member.kind() == MemberKind.TROOP) continue;
            Squad canonical = memberSquadOf(member);
            String previousId = transientByRosterMember.get(member);
            Squad previous = previousId == null ? null : squads.get(previousId);
            if ((canonical != null && owner.equals(canonical.owner))
                    || (previous != null && previous.transientSelection && owner.equals(previous.owner))
                    || physicalEntityIds.containsKey(member))
                selected.add(member);
        }
        if (selected.isEmpty()) return null;

        // Preserve the temporary group's own layout when a later command recreates
        // the same selection (or a subset of it). Never fall back to one source
        // squad's preset merely because that member happens to be iterated first.
        Squad priorOverlay = squads.values().stream()
                .filter(candidate -> candidate.transientSelection && !candidate.finishedTransient
                        && owner.equals(candidate.owner) && candidate.roster.containsAll(selected))
                .min(Comparator.comparingInt(candidate -> candidate.roster.size()))
                .orElse(null);
        SavedTransientLayout savedLayout = priorOverlay == null ? savedTransientLayouts.values().stream()
                .filter(layout -> owner.equals(layout.owner()) && layout.roster().containsAll(selected))
                .min(Comparator.comparingInt(layout -> layout.roster().size())).orElse(null) : null;

        for (MemberRef member : selected) {
            if (member.kind() == MemberKind.TROOP) {
                String previousId = transientByMember.remove(member.id());
                Squad previous = previousId == null ? null : squads.get(previousId);
                if (previous != null && previous.transientSelection) {
                    previous.members.remove(member.id());
                    previous.roster.remove(member);
                    previous.recipientEntities.remove(member);
                    if (previous.members.isEmpty() && previous.roster.isEmpty()) { releaseSourceSquadLeases(previous.id); squads.remove(previous.id); }
                }
            } else {
                String previousId = transientByRosterMember.remove(member);
                Squad previous = previousId == null ? null : squads.get(previousId);
                if (previous != null && previous.transientSelection) {
                    previous.roster.remove(member);
                    previous.recipientEntities.remove(member);
                    if (previous.members.isEmpty() && previous.roster.isEmpty()) { releaseSourceSquadLeases(previous.id); squads.remove(previous.id); }
                }
            }
        }

        Map<Squad, Integer> bySquad = new LinkedHashMap<>();
        for (MemberRef member : selected) {
            Squad canonical = member.kind() == MemberKind.TROOP
                    ? squadOf(member.id()) : memberSquadOf(member);
            if (canonical != null && owner.equals(canonical.owner))
                bySquad.merge(canonical, 1, Integer::sum);
        }
        boolean completeSquads = !bySquad.isEmpty() && bySquad.entrySet().stream()
                .allMatch(entry -> entry.getValue() == entry.getKey().roster.size());
        if (selected.stream().allMatch(member -> member.kind() == MemberKind.TROOP)
                && completeSquads && bySquad.size() == 1 && !forceOverlay) {
            Squad only = bySquad.keySet().iterator().next();
            command(only.id, o, queue);
            return only;
        }

        String temporaryId = "rts" + counter++;
        Squad overlay = new Squad(temporaryId, "Боевая группа " + temporaryId.substring(3), owner);
        overlay.transientSelection = true;
        if (priorOverlay != null) {
            overlay.formation = priorOverlay.formation;
            overlay.formationSpacing = priorOverlay.formationSpacing;
            overlay.formationRankSpacing = priorOverlay.formationRankSpacing;
            overlay.formationColumns = priorOverlay.formationColumns;
            overlay.formationDepthScale = priorOverlay.formationDepthScale;
            overlay.formationFrontSpan = priorOverlay.formationFrontSpan;
            overlay.formationLocked = priorOverlay.formationLocked;
            overlay.stance = priorOverlay.stance;
            overlay.realm = priorOverlay.realm;
            overlay.cx = priorOverlay.cx;
            overlay.cz = priorOverlay.cz;
            overlay.yaw = priorOverlay.yaw;
            for (MemberRef member : selected) {
                Integer slot = priorOverlay.formationSlots.get(formationSlotKey(member));
                if (slot != null) overlay.formationSlots.put(formationSlotKey(member), slot);
                double[] deployment = priorOverlay.deploymentSlots.get(formationSlotKey(member));
                if (deployment != null) overlay.deploymentSlots.put(formationSlotKey(member), deployment.clone());
            }
        } else if (savedLayout != null) {
            overlay.formation = savedLayout.formation();
            overlay.formationSpacing = savedLayout.spacing();
            overlay.formationRankSpacing = savedLayout.rankSpacing();
            overlay.formationColumns = savedLayout.columns();
            overlay.formationDepthScale = savedLayout.depthScale();
            overlay.formationFrontSpan = savedLayout.frontSpan();
            overlay.formationLocked = savedLayout.locked();
            overlay.stance = savedLayout.stance();
            overlay.realm = savedLayout.realm();
            overlay.cx = savedLayout.cx(); overlay.cz = savedLayout.cz(); overlay.yaw = savedLayout.yaw();
            for (MemberRef member : selected) {
                String key = formationSlotKey(member);
                Integer slot = savedLayout.slots().get(key);
                if (slot != null) overlay.formationSlots.put(key, slot);
            }
            savedTransientLayouts.remove(transientLayoutKey(savedLayout.owner(), savedLayout.roster()));
        }
        Map<Squad, Map<MemberRef, Integer>> sourceSlotMaps = new IdentityHashMap<>();
        boolean[] reservedSlots = new boolean[MAX_SIZE];
        // Slots already assigned by the previous temporary group take precedence
        // over source-roster slots when its selection is narrowed or reissued.
        if (priorOverlay != null || savedLayout != null) for (MemberRef member : selected) {
            String key = formationSlotKey(member);
            Integer slot = priorOverlay != null ? priorOverlay.formationSlots.get(key) : savedLayout.slots().get(key);
            if (slot != null && slot >= 0 && slot < MAX_SIZE) reservedSlots[slot] = true;
        }
        for (MemberRef member : selected) {
            Squad canonical = member.kind() == MemberKind.TROOP
                    ? squadOf(member.id()) : memberSquadOf(member);
            boolean standalone = canonical == null && physicalEntityIds.containsKey(member);
            if (!standalone && (canonical == null || !owner.equals(canonical.owner))) continue;
            Map<MemberRef, Integer> remappedSlots = sourceSlotMaps.get(canonical);
            if (remappedSlots == null) {
                remappedSlots = new LinkedHashMap<>();
                if (canonical != null) {
                    // A partial selection from one permanent squad keeps the complete
                    // source slot map, including unselected members. This preserves their
                    // relative positions and prevents selected members from borrowing them.
                    // When merging several squads, reserve only selected members so a
                    // collection of large source rosters cannot exhaust the 40-slot overlay.
                    Collection<MemberRef> sourceMembers = bySquad.size() == 1
                            ? canonical.roster : selected;
                    for (MemberRef sourceMember : sourceMembers) {
                        Squad sourceOwner = sourceMember.kind() == MemberKind.TROOP
                                ? squadOf(sourceMember.id()) : memberSquadOf(sourceMember);
                        if (sourceOwner != canonical) continue;
                        String sourceKey = formationSlotKey(sourceMember);
                        Integer sourceSlot = priorOverlay != null ? priorOverlay.formationSlots.get(sourceKey)
                                : savedLayout != null ? savedLayout.slots().get(sourceKey) : null;
                        if (sourceSlot == null) sourceSlot = readFormationSlot(canonical, sourceMember);
                        boolean retainedLayoutSlot = (priorOverlay != null
                                && sourceSlot != null && sourceSlot.equals(priorOverlay.formationSlots.get(sourceKey)))
                                || (savedLayout != null && sourceSlot != null
                                && sourceSlot.equals(savedLayout.slots().get(sourceKey)));
                        int targetSlot = sourceSlot != null && sourceSlot >= 0 && sourceSlot < MAX_SIZE
                                && (!reservedSlots[sourceSlot] || retainedLayoutSlot)
                                ? sourceSlot : firstFreeFormationSlot(reservedSlots);
                        if (targetSlot < 0) break;
                        remappedSlots.put(sourceMember, targetSlot);
                        overlay.formationSlots.put(formationSlotKey(sourceMember), targetSlot);
                        reservedSlots[targetSlot] = true;
                    }
                }
                sourceSlotMaps.put(canonical, remappedSlots);
            }
            if (standalone && !remappedSlots.containsKey(member)) {
                int targetSlot = firstFreeFormationSlot(reservedSlots);
                if (targetSlot < 0) continue;
                remappedSlots.put(member, targetSlot);
                overlay.formationSlots.put(formationSlotKey(member), targetSlot);
                reservedSlots[targetSlot] = true;
            }
            if (overlay.roster.isEmpty() && canonical != null && priorOverlay == null && savedLayout == null && bySquad.size() <= 1) {
                overlay.formation = canonical.formation;
                overlay.formationSpacing = canonical.formationSpacing;
                overlay.formationRankSpacing = canonical.formationRankSpacing;
                overlay.formationColumns = canonical.formationColumns;
                overlay.formationDepthScale = canonical.formationDepthScale;
                overlay.formationFrontSpan = canonical.formationFrontSpan;
                overlay.stance = canonical.stance;
                overlay.realm = canonical.realm;
                overlay.morale = canonical.morale;
                overlay.routed = canonical.routed;
                overlay.formationLocked = canonical.formationLocked;
                overlay.cx = canonical.cx;
                overlay.cz = canonical.cz;
                overlay.yaw = canonical.yaw;
            }
            overlay.roster.add(member);
            Integer stableSlot = remappedSlots.get(member);
            if (member.kind() == MemberKind.TROOP) {
                overlay.members.add(member.id());
                transientByMember.put(member.id(), overlay.id);
            } else {
                transientByRosterMember.put(member, overlay.id);
            }
            String physicalId = physicalEntityIds.get(member);
            if (physicalId != null && !physicalId.isBlank())
                overlay.recipientEntities.put(member, physicalId);
            overlay.participantFeedback.put(member,
                    new ParticipantFeedback("ACCEPTED", "Приказ принят; ожидается подтверждение адаптера",
                            physicalId != null, false, false, -1.0D));
        }
        if (overlay.roster.isEmpty()) return null;
        overlay.initial = overlay.roster.size();
        if (priorOverlay == null && savedLayout == null && bySquad.size() > 1) {
            // A newly assembled mixed group starts from a neutral group-owned preset;
            // source squad presets may differ and must not be selected by iteration order.
            overlay.formation = Formations.Type.BLOCK;
            overlay.formationSpacing = 1.7D;
            overlay.formationRankSpacing = 1.7D;
            overlay.formationColumns = 0;
            overlay.formationDepthScale = 1.0D;
            overlay.formationFrontSpan = 0.0D;
            double sin = 0.0D, cos = 0.0D, centerX = 0.0D, centerZ = 0.0D;
            int sourceCount = 0;
            for (Squad source : bySquad.keySet()) {
                double angle = Math.toRadians(source.yaw);
                sin += Math.sin(angle); cos += Math.cos(angle);
                centerX += source.cx; centerZ += source.cz; sourceCount++;
            }
            if (sourceCount > 0) {
                overlay.yaw = Math.hypot(sin, cos) > 1.0e-8D ? Math.toDegrees(Math.atan2(sin, cos)) : 0.0D;
                overlay.cx = centerX / sourceCount;
                overlay.cz = centerZ / sourceCount;
            } else {
                overlay.cx = o.x(); overlay.cz = o.z();
            }
        }
        if (forceOverlay || bySquad.size() > 1) for (Squad source : bySquad.keySet())
            transientBySourceSquad.put(source.id, overlay.id);
        squads.put(overlay.id, overlay);
        command(overlay.id, o, queue);
        return overlay;
    }

    /**
     * Recreates saved temporary groups only when every canonical member is present,
     * owned by the same player, and resolves to a currently loaded physical entity.
     * The caller returns the physical UUID or an empty string for unavailable members.
     */
    public boolean hasPendingTransientLayouts() { return !savedTransientLayouts.isEmpty(); }

    public int restorePendingTransientGroups(java.util.function.Function<MemberRef, String> physicalResolver) {
        if (physicalResolver == null || savedTransientLayouts.isEmpty()) return 0;
        int restored = 0;
        for (SavedTransientLayout layout : new ArrayList<>(savedTransientLayouts.values())) {
            if (layout.roster().isEmpty() || layout.roster().size() > MAX_SIZE) continue;
            String layoutKey = transientLayoutKey(layout.owner(), layout.roster());
            Set<MemberRef> expectedRoster = new LinkedHashSet<>(layout.roster());
            if (expectedRoster.size() != layout.roster().size()) continue;
            // A join event can retry the same checkpoint after the overlay was already
            // rebuilt. Treat an exact live overlay as success instead of recreating it.
            Squad alreadyRestored = squads.values().stream()
                    .filter(candidate -> candidate.transientSelection && !candidate.finishedTransient
                            && layout.owner().equals(candidate.owner)
                            && candidate.roster.size() == expectedRoster.size()
                            && new LinkedHashSet<>(candidate.roster).equals(expectedRoster))
                    .findFirst().orElse(null);
            if (alreadyRestored != null) {
                savedTransientLayouts.remove(layoutKey);
                continue;
            }
            List<String> troops = new ArrayList<>();
            List<MemberRef> others = new ArrayList<>();
            Map<MemberRef, String> physical = new LinkedHashMap<>();
            Set<String> physicalIds = new HashSet<>();
            boolean complete = true;
            for (MemberRef member : layout.roster()) {
                Squad canonical = member.kind() == MemberKind.TROOP
                        ? squadOf(member.id()) : memberSquadOf(member);
                if (canonical == null || !layout.owner().equals(canonical.owner)
                        || !canonical.roster.contains(member)) { complete = false; break; }
                String entityId;
                try { entityId = physicalResolver.apply(member); }
                catch (RuntimeException unresolved) { entityId = ""; }
                if (entityId == null || entityId.isBlank()) { complete = false; break; }
                try { java.util.UUID.fromString(entityId); }
                catch (IllegalArgumentException invalid) { complete = false; break; }
                // One physical entity may represent only one canonical roster member.
                if (!physicalIds.add(entityId)) { complete = false; break; }
                if (member.kind() == MemberKind.TROOP) {
                    if (!member.id().equals(entityId)) { complete = false; break; }
                    troops.add(member.id());
                } else {
                    others.add(member);
                    physical.put(member, entityId);
                }
            }
            if (!complete || troops.size() + others.size() != layout.roster().size()) continue;
            Squad restoredGroup = commandUnits(layout.owner(), troops, others, physical,
                    new Order(Kind.REFORM, layout.cx(), layout.cz(), ""), false, true);
            if (restoredGroup != null && restoredGroup.transientSelection
                    && restoredGroup.roster.size() == layout.roster().size()
                    && new LinkedHashSet<>(restoredGroup.roster).equals(expectedRoster)) {
                savedTransientLayouts.remove(layoutKey);
                restored++;
            }
        }
        return restored;
    }

    public Squad split(Squad from, Collection<String> units) {
        if (from == null || units == null || !squads.containsKey(from.id)) return null;
        int oldCurrent = from.members.size(), oldInitial = Math.max(oldCurrent, from.initial);
        double oldMorale = from.morale;
        Squad n = create(from.owner, from.name + " (часть)", units);
        int moved = n.members.size();
        if (moved == 0) { squads.remove(n.id); return null; }
        int movedInitial = Math.max(moved, (int) Math.round(oldInitial * moved / (double) Math.max(1, oldCurrent)));
        n.initial = movedInitial;
        from.initial = Math.max(from.members.size(), oldInitial - movedInitial);
        n.morale = oldMorale; n.routed = from.routed; n.realm = from.realm;
        n.formation=from.formation;n.formationSpacing=from.formationSpacing;n.formationRankSpacing=from.formationRankSpacing;n.formationColumns=from.formationColumns;n.formationDepthScale=from.formationDepthScale;n.formationFrontSpan=from.formationFrontSpan;n.formationLocked=from.formationLocked;n.stance=from.stance;n.cx=from.cx;n.cz=from.cz;n.yaw=from.yaw;
        for (String member : n.members) {
            String key = "TROOP:" + member;
            Integer slot = from.formationSlots.remove(key);
            if (slot == null) slot = from.formationSlots.remove(member);
            if (slot != null) n.formationSlots.put(key, slot);
        }
        n.queue.addAll(from.queue);
        n.patrolOriginX=from.patrolOriginX;n.patrolOriginZ=from.patrolOriginZ;
        n.patrolDestinationX=from.patrolDestinationX;n.patrolDestinationZ=from.patrolDestinationZ;
        n.patrolReturning=from.patrolReturning;
        return n;
    }

    /** Split selected stable identities while preserving canonical IDs and troop execution projection. */
    public Squad splitRoster(String squadId, Collection<MemberRef> selected) {
        Squad from = squads.get(squadId); if (from == null || from.transientSelection || selected == null || selected.isEmpty()) return null;
        LinkedHashSet<MemberRef> moving = new LinkedHashSet<>(selected); moving.removeIf(member -> member == null || !from.roster.contains(member));
        if (moving.isEmpty()) return null;
        Squad target = new Squad("s" + counter++, from.name + " (часть)", from.owner);
        target.realm = from.realm; target.formation = from.formation; target.formationSpacing = from.formationSpacing; target.formationRankSpacing = from.formationRankSpacing; target.formationColumns = from.formationColumns; target.formationDepthScale = from.formationDepthScale; target.formationFrontSpan = from.formationFrontSpan; target.formationLocked = from.formationLocked; target.stance = from.stance;
        target.cx = from.cx; target.cz = from.cz; target.yaw = from.yaw; target.morale = from.morale; target.routed = from.routed;
        // Both halves continue the same queued plan independently. Keep the local
        // epoch and move only the selected members' execution projections.
        target.orderGeneration = from.orderGeneration;
        for (MemberRef member : moving) {
            String key = member.kind().name() + ":" + member.id();
            Integer slot = from.formationSlots.remove(key);
            if (slot == null && member.kind() == MemberKind.TROOP) slot = from.formationSlots.remove(member.id());
            if (slot != null) target.formationSlots.put(key, slot);
        }
        target.queue.addAll(from.queue);
        target.patrolOriginX = from.patrolOriginX; target.patrolOriginZ = from.patrolOriginZ;
        target.patrolDestinationX = from.patrolDestinationX; target.patrolDestinationZ = from.patrolDestinationZ; target.patrolReturning = from.patrolReturning;
        for (MemberRef member : moving) {
            from.roster.remove(member); target.roster.add(member);
            String entityId = from.recipientEntities.remove(member);
            if (entityId != null) target.recipientEntities.put(member, entityId);
            ParticipantFeedback feedback = from.participantFeedback.remove(member);
            if (feedback != null && feedback.generation() == from.orderGeneration)
                target.participantFeedback.put(member, new ParticipantFeedback(feedback.state(), feedback.reason(),
                        feedback.loaded(), feedback.moving(), feedback.blocked(), feedback.distance(), target.orderGeneration));
            String dispatched = from.dispatchedParticipantOrders.remove(member);
            if (dispatched != null) target.dispatchedParticipantOrders.put(member, dispatched);
            if (member.kind() == MemberKind.TROOP && from.members.remove(member.id())) target.members.add(member.id());
            if (member.kind() == MemberKind.CHARACTER && member.id().equals(from.leaderCharacterId)) {
                target.leaderCharacterId = from.leaderCharacterId; target.leaderHero = from.leaderHero; target.leadershipRank = from.leadershipRank;
                from.leaderCharacterId = ""; from.leaderHero = false; from.leadershipRank = 0;
            }
        }
        target.initial = target.roster.size(); from.initial = Math.max(from.roster.size(), from.initial - target.roster.size());
        if (from.roster.isEmpty()) squads.remove(from.id); squads.put(target.id, target); return target;
    }

    public boolean merge(String aId, String bId) {
        Squad a = squads.get(aId), b = squads.get(bId);
        if (a == null || b == null || a == b || a.transientSelection || b.transientSelection
                || !a.owner.equals(b.owner)) return false;
        for (MemberRef member : b.roster) if (a.roster.contains(member)) return false;
        int available = MAX_SIZE - a.roster.size();
        if (available <= 0) return false;
        List<MemberRef> movingMembers = b.roster.stream().limit(available).toList();
        if (movingMembers.isEmpty()) return false;

        // Merging is transactional: never silently discard one squad's active plan,
        // incompatible stance, commander, or independently anchored formation.
        if (a.stance != b.stance) return false;
        if (!a.queue.isEmpty() && !b.queue.isEmpty()
                && !List.copyOf(a.queue).equals(List.copyOf(b.queue))) return false;
        if (!a.leaderCharacterId.isBlank() && !b.leaderCharacterId.isBlank()
                && !a.leaderCharacterId.equals(b.leaderCharacterId)) return false;
        if (a.formationLocked && b.formationLocked) {
            double centerDistance = Math.hypot(a.cx - b.cx, a.cz - b.cz);
            double yawDelta = Math.abs(((a.yaw - b.yaw + 540.0) % 360.0) - 180.0);
            if (a.formation != b.formation || Math.abs(a.formationSpacing - b.formationSpacing) > 0.05D
                    || Math.abs(a.formationRankSpacing - b.formationRankSpacing) > 0.05D
                    || a.formationColumns != b.formationColumns
                    || Math.abs(a.formationDepthScale - b.formationDepthScale) > 0.05D
                    || Math.abs(a.formationFrontSpan - b.formationFrontSpan) > 0.5D
                    || centerDistance > 4.0 || yawDelta > 15.0) return false;
        }

        int oldASize = a.roster.size(), oldBSize = b.roster.size(), oldBInitial = Math.max(oldBSize, b.initial);
        double oldMorale = a.morale;
        boolean adoptsDonorPlan = a.queue.isEmpty() && !b.queue.isEmpty();
        boolean sameActivePlan = adoptsDonorPlan || (!a.queue.isEmpty() && !b.queue.isEmpty()
                && List.copyOf(a.queue).equals(List.copyOf(b.queue)));
        if (adoptsDonorPlan) {
            a.queue.addAll(b.queue);
            a.patrolOriginX = b.patrolOriginX; a.patrolOriginZ = b.patrolOriginZ;
            a.patrolDestinationX = b.patrolDestinationX; a.patrolDestinationZ = b.patrolDestinationZ;
            a.patrolReturning = b.patrolReturning;
            // The receiver is now executing a different active plan; invalidate any
            // completion or navigation feedback left by its previous command.
            a.advanceOrderGeneration();
        }
        if (!a.formationLocked && b.formationLocked) {
            a.formation = b.formation; a.formationSpacing = b.formationSpacing; a.formationRankSpacing = b.formationRankSpacing; a.formationColumns = b.formationColumns; a.formationDepthScale = b.formationDepthScale; a.formationFrontSpan = b.formationFrontSpan; a.formationLocked = true;
            a.cx = b.cx; a.cz = b.cz; a.yaw = b.yaw;
        } else if (a.formationLocked && b.formationLocked) {
            double total = Math.max(1, oldASize + movingMembers.size());
            a.cx = (a.cx * oldASize + b.cx * movingMembers.size()) / total;
            a.cz = (a.cz * oldASize + b.cz * movingMembers.size()) / total;
            double ax = Math.cos(Math.toRadians(a.yaw)) * oldASize
                    + Math.cos(Math.toRadians(b.yaw)) * movingMembers.size();
            double ay = Math.sin(Math.toRadians(a.yaw)) * oldASize
                    + Math.sin(Math.toRadians(b.yaw)) * movingMembers.size();
            if (Math.hypot(ax, ay) > 1.0e-6) a.yaw = Math.toDegrees(Math.atan2(ay, ax));
        }
        if (a.leaderCharacterId.isBlank() && !b.leaderCharacterId.isBlank()) {
            a.leaderCharacterId = b.leaderCharacterId; a.leaderHero = b.leaderHero; a.leadershipRank = b.leadershipRank;
        }
        for (MemberRef member : movingMembers) {
            b.roster.remove(member);
            a.roster.add(member);
            if (member.kind() == MemberKind.TROOP && b.members.remove(member.id()))
                a.members.add(member.id());
            String key = member.kind().name() + ":" + member.id();
            Integer slot = b.formationSlots.remove(key);
            if (slot == null && member.kind() == MemberKind.TROOP) slot = b.formationSlots.remove(member.id());
            if (slot != null && !a.formationSlots.containsKey(key)) {
                Set<Integer> occupied = new HashSet<>(a.formationSlots.values());
                int assigned = occupied.contains(slot)
                        ? occupied.stream().mapToInt(Integer::intValue).max().orElse(-1) + 1 : slot;
                if (assigned < MAX_SIZE) a.formationSlots.put(key, assigned);
            }
            String entityId = b.recipientEntities.remove(member);
            if (entityId != null) a.recipientEntities.put(member, entityId);
            ParticipantFeedback feedback = b.participantFeedback.remove(member);
            if (sameActivePlan && feedback != null && feedback.generation() == b.orderGeneration)
                a.participantFeedback.put(member, new ParticipantFeedback(feedback.state(), feedback.reason(),
                        feedback.loaded(), feedback.moving(), feedback.blocked(), feedback.distance(), a.orderGeneration()));
            else a.participantFeedback.remove(member);
            String dispatched = b.dispatchedParticipantOrders.remove(member);
            if (sameActivePlan && dispatched != null) a.dispatchedParticipantOrders.put(member, dispatched);
            else a.dispatchedParticipantOrders.remove(member);
        }
        int moved = a.roster.size() - oldASize; if (moved == 0) return false;
        int movedInitial = Math.max(moved, (int) Math.round(oldBInitial * moved / (double) Math.max(1, oldBSize)));
        a.initial = Math.min(1_000_000, Math.max(oldASize + moved, a.initial + movedInitial));
        b.initial = Math.max(b.roster.size(), oldBInitial - movedInitial);
        a.morale = (oldMorale * oldASize + b.morale * moved) / Math.max(1, oldASize + moved);
        if (b.roster.isEmpty()) squads.remove(b.id); return true;
    }
    public void disband(String id) {
        Squad squad = squads.remove(id);
        if (squad == null || !squad.transientSelection) return;
        releaseSourceSquadLeases(squad.id);
        for (MemberRef member : squad.roster) {
            if (member.kind() == MemberKind.TROOP) transientByMember.remove(member.id(), squad.id);
            else transientByRosterMember.remove(member, squad.id);
        }
    }

    /**
     * Ends a temporary partial-selection controller without sending its members
     * back to stale canonical slots. The members stay in their permanent roster,
     * but the permanent controller ignores them until the next squad-wide order.
     */
    private void finishTransient(Squad overlay) {
        if (overlay == null || !overlay.transientSelection) return;
        releaseSourceSquadLeases(overlay.id);
        boolean mixedOverlay = overlay.roster.stream().anyMatch(member -> member.kind() != MemberKind.TROOP);
        for (MemberRef member : new ArrayList<>(overlay.roster)) {
            if (member.kind() == MemberKind.TROOP) {
                transientByMember.remove(member.id(), overlay.id);
                Squad canonical = squadOf(member.id());
                // Preserve the historical troop-only selection lease semantics.
                // Mixed groups return all participant kinds to their canonical
                // controller when the common order completes.
                if (canonical != null && !mixedOverlay) canonical.detachedMembers.add(member.id());
            } else {
                transientByRosterMember.remove(member, overlay.id);
            }
        }
        overlay.deploymentSlots.clear();
        overlay.finishedTransient = true;
        overlay.executionState = "COMPLETED";
        overlay.executionReason = "";
    }

    /** Шаг приказа: подтвердить выполнение (достигли точки / цель мертва) и перейти к следующему. */
    public void completeCurrent(String squadId) {
        Squad s = squads.get(squadId);
        if (s == null || s.queue.isEmpty()) return;
        Order o = s.queue.peekFirst();
        // Advance before mutating the queue: epoch exhaustion must leave the active order intact.
        s.advanceOrderGeneration();
        s.queue.pollFirst();
        if(o.kind()==Kind.PATROL){
            if(!s.patrolReturning){
                s.patrolReturning=true;
                s.queue.addLast(new Order(Kind.PATROL,s.patrolOriginX,s.patrolOriginZ,""));
            }else{
                s.patrolReturning=false;
                s.queue.addLast(new Order(Kind.PATROL,s.patrolDestinationX,s.patrolDestinationZ,""));
            }
        }
        // The new generation was advanced before queue mutation above.
        // queueCount separately reports only commands still waiting behind it.
        s.executionState = s.queue.isEmpty() ? "COMPLETED" : "EXECUTING";
        s.executionReason = "";
        if (s.transientSelection && s.queue.isEmpty()) finishTransient(s);
    }

    /** Release all kinds of participants when a permanent squad receives a new order. */
    public void reclaimTransientRoster(String squadId) {
        Squad canonical = squads.get(squadId);
        if (canonical == null || canonical.transientSelection) return;
        reclaimTransientMembers(canonical);
    }

    private static String jsonString(String value) {
        if (value == null) value = "";
        StringBuilder out = new StringBuilder(value.length() + 2).append('"');
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) out.append(String.format("\\u%04x", (int) c));
                    else out.append(c);
                }
            }
        }
        return out.append('"').toString();
    }

    /** Owner-scoped execution catalogue. Temporary groups are visible but remain ephemeral. */
    public String viewCardsJson(String owner) {
        StringBuilder b = new StringBuilder("[");
        boolean first = true;
        for (Squad s : squads.values()) {
            if (s == null || !Objects.equals(owner, s.owner)) continue;
            if (!first) b.append(',');
            first = false;
            Order order = s.current();
            b.append("{\"id\":").append(jsonString(s.id))
                    .append(",\"name\":").append(jsonString(s.name))
                    .append(",\"n\":").append(memberCount(s))
                    .append(",\"formation\":").append(jsonString(s.formation.title))
                    .append(",\"spacing\":").append(Double.isFinite(s.formationSpacing) ? Math.max(1.35D, Math.min(2.15D, s.formationSpacing)) : 1.7D)
                    .append(",\"columns\":").append(Math.max(0, Math.min(MAX_SIZE, s.formationColumns)))
                    .append(",\"rankSpacing\":").append(Double.isFinite(s.formationRankSpacing) ? Math.max(0.5D, Math.min(8.0D, s.formationRankSpacing)) : 1.7D)
                    .append(",\"depthScale\":").append(Double.isFinite(s.formationDepthScale) ? Math.max(0.5D, Math.min(3.0D, s.formationDepthScale)) : 1.0D)
                    .append(",\"frontSpan\":").append(Double.isFinite(s.formationFrontSpan) ? Math.max(0.0D, Math.min(512.0D, s.formationFrontSpan)) : 0.0D)
                    .append(",\"cx\":").append(Double.isFinite(s.cx) ? s.cx : 0.0D)
                    .append(",\"cz\":").append(Double.isFinite(s.cz) ? s.cz : 0.0D)
                    .append(",\"yaw\":").append(Double.isFinite(s.yaw) ? s.yaw : 0.0D)
                    .append(",\"stance\":").append(jsonString(s.stance.title))
                    .append(",\"order\":").append(jsonString(order == null ? "Нет активного приказа" : order.kind().title))
                    .append(",\"queueCount\":").append(Math.max(0, s.queue.size() - (order == null ? 0 : 1)))
                    .append(",\"transient\":").append(s.transientSelection)
                    .append(",\"state\":").append(jsonString(s.executionState))
                    .append(",\"reason\":").append(jsonString(s.executionReason))
                    .append(",\"loaded\":").append(s.executionLoaded)
                    .append(",\"total\":").append(s.executionTotal)
                    .append(",\"moving\":").append(s.executionMoving)
                    .append(",\"blocked\":").append(s.executionBlocked)
                    .append(",\"waiting\":").append(s.executionWaiting)
                    .append(",\"leader\":").append(jsonString(s.leaderCharacterId))
                    .append(",\"members\":[");
            boolean firstMember = true;
            if (s.transientSelection) {
                for (MemberRef member : s.roster) {
                    String entityId = member.kind() == MemberKind.TROOP ? member.id()
                            : s.recipientEntities.get(member);
                    if (entityId == null || entityId.isBlank()) continue;
                    if (!firstMember) b.append(',');
                    firstMember = false;
                    b.append(jsonString(entityId));
                }
            } else {
                for (String member : s.members) {
                    if (!firstMember) b.append(',');
                    firstMember = false;
                    b.append(jsonString(member));
                }
            }
            b.append("],\"recipients\":[");
            boolean firstRecipient = true;
            List<String> physicalIds = new ArrayList<>();
            Set<String> sources = new LinkedHashSet<>();
            for (MemberRef member : s.roster) {
                if (!firstRecipient) b.append(',');
                firstRecipient = false;
                Squad source = member.kind() == MemberKind.TROOP
                        ? squadOf(member.id()) : memberSquadOf(member);
                if (source != null) sources.add(source.name);
                String entityId = s.recipientEntities.get(member);
                if (member.kind() == MemberKind.TROOP) entityId = member.id();
                if (entityId != null && !entityId.isBlank()) physicalIds.add(entityId);
                ParticipantFeedback feedback = s.participantFeedback.get(member);
                b.append("{\"id\":").append(jsonString(member.id()))
                        .append(",\"kind\":").append(jsonString(member.kind().name()))
                        .append(",\"entityId\":").append(jsonString(entityId == null ? "" : entityId))
                        .append(",\"source\":").append(jsonString(source == null ? "" : source.name))
                        .append(",\"state\":").append(jsonString(feedback == null ? "UNKNOWN" : feedback.state()))
                        .append(",\"reason\":").append(jsonString(feedback == null ? "" : feedback.reason()))
                        .append(",\"loaded\":").append(feedback != null && feedback.loaded())
                        .append(",\"moving\":").append(feedback != null && feedback.moving())
                        .append(",\"blocked\":").append(feedback != null && feedback.blocked())
                        .append(",\"distance\":").append(feedback == null ? -1.0D : feedback.distance())
                        .append('}');
            }
            b.append("],\"entityIds\":[");
            for (int i = 0; i < physicalIds.size(); i++) {
                if (i > 0) b.append(',');
                b.append(jsonString(physicalIds.get(i)));
            }
            b.append("],\"sourceSquads\":[");
            boolean firstSource = true;
            if (s.transientSelection) for (String source : sources) {
                if (!firstSource) b.append(',');
                firstSource = false;
                b.append(jsonString(source));
            }
            b.append("]}");
        }
        return b.append(']').toString();
    }

    public String viewJson(String owner) {
        StringBuilder b = new StringBuilder("[");
        boolean first = true;
        for (Squad s : of(owner)) {
            if (!first) b.append(',');
            first = false;
            Order o = s.current();
            b.append("{\"id\":").append(jsonString(s.id))
                    .append(",\"name\":").append(jsonString(s.name))
                    .append(",\"n\":").append(memberCount(s))
                    .append(",\"formation\":").append(jsonString(s.formation.title))
                    .append(",\"stance\":").append(jsonString(s.stance.title))
                    .append(",\"order\":").append(jsonString(o == null ? "Ожидает" : o.kind().title))
                    .append(",\"leader\":").append(jsonString(s.leaderCharacterId))
                    .append(",\"members\":[");
            for (int i = 0; i < s.roster.size(); i++) { if (i > 0) b.append(','); MemberRef member = s.roster.get(i);
                b.append("{\"kind\":").append(jsonString(member.kind().name())).append(",\"id\":").append(jsonString(member.id())).append('}'); }
            b.append("]}");
        }
        return b.append(']').toString();
    }

    // ---- сохранение ----
    public String toJson() {
        StringBuilder b = new StringBuilder("{\"v\":\"wf-squads/3\",\"counter\":")
                .append(Math.max(1, counter)).append(",\"squads\":[");
        boolean first = true;
        for (Squad s : squads.values()) {
            if (s == null || s.transientSelection) continue;
            if (!first) b.append(',');
            first = false;
            b.append("{\"id\":").append(jsonString(s.id))
                    .append(",\"name\":").append(jsonString(s.name))
                    .append(",\"owner\":").append(jsonString(s.owner))
                    .append(",\"realm\":").append(jsonString(s.realm))
                    .append(",\"formation\":").append(jsonString(s.formation.name()))
                     .append(",\"formationSpacing\":").append(Double.isFinite(s.formationSpacing) ? Math.max(1.35D, Math.min(2.15D, s.formationSpacing)) : 1.7D)
                    .append(",\"formationRankSpacing\":").append(Double.isFinite(s.formationRankSpacing) ? Math.max(0.5D, Math.min(8.0D, s.formationRankSpacing)) : 1.7D)
                    .append(",\"formationColumns\":").append(Math.max(0, Math.min(MAX_SIZE, s.formationColumns)))
                    .append(",\"formationDepthScale\":").append(Double.isFinite(s.formationDepthScale) ? Math.max(0.5D, Math.min(3.0D, s.formationDepthScale)) : 1.0D)
                    .append(",\"formationFrontSpan\":").append(Double.isFinite(s.formationFrontSpan) ? Math.max(0.0D, Math.min(512.0D, s.formationFrontSpan)) : 0.0D)
                    .append(",\"formationLocked\":").append(s.formationLocked)
                    .append(",\"formationSlots\":[");
            boolean firstSlot = true;
            for (Map.Entry<String, Integer> slot : s.formationSlots.entrySet()) {
                if (slot.getKey() == null || slot.getValue() == null || slot.getValue() < 0 || slot.getValue() >= MAX_SIZE) continue;
                if (!firstSlot) b.append(',');
                firstSlot = false;
                b.append("{\"id\":").append(jsonString(slot.getKey()))
                        .append(",\"slot\":").append(slot.getValue()).append('}');
            }
            b.append(']')
                    .append(",\"detachedMembers\":[");
            boolean firstDetached = true;
            for (String member : s.detachedMembers) {
                if (member == null || member.isBlank() || !s.members.contains(member)) continue;
                if (!firstDetached) b.append(',');
                firstDetached = false;
                b.append(jsonString(member));
            }
            b.append(']')
                    .append(",\"stance\":").append(jsonString(s.stance.name()))
                    .append(",\"initial\":").append(Math.max(s.members.size(), s.initial))
                    .append(",\"morale\":").append(Double.isFinite(s.morale) ? Math.max(0, Math.min(1, s.morale)) : 1.0)
                    .append(",\"routed\":").append(s.routed)
                    .append(",\"leaderCharacterId\":").append(jsonString(s.leaderCharacterId))
                    .append(",\"leaderHero\":").append(s.leaderHero)
                    .append(",\"leadershipRank\":").append(Math.max(0, Math.min(10, s.leadershipRank)))
                    .append(",\"cx\":").append(Double.isFinite(s.cx) ? s.cx : 0)
                    .append(",\"cz\":").append(Double.isFinite(s.cz) ? s.cz : 0)
                    .append(",\"yaw\":").append(Double.isFinite(s.yaw) ? s.yaw : 0)
                    .append(",\"patrolOriginX\":").append(Double.isFinite(s.patrolOriginX)?s.patrolOriginX:0)
                    .append(",\"patrolOriginZ\":").append(Double.isFinite(s.patrolOriginZ)?s.patrolOriginZ:0)
                    .append(",\"patrolDestinationX\":").append(Double.isFinite(s.patrolDestinationX)?s.patrolDestinationX:0)
                    .append(",\"patrolDestinationZ\":").append(Double.isFinite(s.patrolDestinationZ)?s.patrolDestinationZ:0)
                    .append(",\"patrolReturning\":").append(s.patrolReturning)
                    .append(",\"orderGeneration\":").append(Math.max(0L, s.orderGeneration))
                     .append(",\"queue\":[");
            boolean firstOrder = true;
            for (Order order : s.queue) {
                if (order == null || order.kind() == Kind.STOP) continue;
                if (!firstOrder) b.append(',');
                firstOrder = false;
                b.append("{\"kind\":").append(jsonString(order.kind().name()))
                        .append(",\"x\":").append(Double.isFinite(order.x()) ? order.x() : 0);
                if (order.hasAltitude()) b.append(",\"y\":").append(order.y());
                b.append(",\"z\":").append(Double.isFinite(order.z()) ? order.z() : 0)
                        .append(",\"target\":").append(jsonString(order.target())).append('}');
            }
            b.append("],\"members\":[");
            for (int i = 0; i < s.members.size(); i++) {
                if (i > 0) b.append(',');
                b.append(jsonString(s.members.get(i)));
            }
            b.append("],\"roster\":[");
            for (int i = 0; i < s.roster.size(); i++) {
                if (i > 0) b.append(',');
                MemberRef member = s.roster.get(i);
                b.append("{\"kind\":").append(jsonString(member.kind().name()))
                        .append(",\"id\":").append(jsonString(member.id())).append('}');
            }
            b.append("],\"receipts\":[");
            boolean firstReceipt = true;
            for (Map.Entry<MemberRef, ParticipantFeedback> receipt : s.participantFeedback.entrySet()) {
                MemberRef member = receipt.getKey();
                ParticipantFeedback feedback = receipt.getValue();
                boolean retainedTerminal = feedback != null
                        && ("DEAD".equals(feedback.state()) || "CAPTURED".equals(feedback.state()));
                if (member == null || feedback == null
                        || !s.roster.contains(member) && !retainedTerminal
                        || !retainedTerminal && feedback.generation() != s.orderGeneration) continue;
                if (!firstReceipt) b.append(',');
                firstReceipt = false;
                b.append("{\"kind\":").append(jsonString(member.kind().name()))
                        .append(",\"id\":").append(jsonString(member.id()))
                        .append(",\"state\":").append(jsonString(feedback.state()))
                        .append(",\"reason\":").append(jsonString(feedback.reason()))
                        .append(",\"loaded\":").append(feedback.loaded())
                        .append(",\"moving\":").append(feedback.moving())
                        .append(",\"blocked\":").append(feedback.blocked())
                        .append(",\"distance\":").append(Double.isFinite(feedback.distance())
                                ? feedback.distance() : -1.0D)
                        .append(",\"generation\":").append(feedback.generation()).append('}');
            }
            b.append("]}");
        }
        b.append("],\"transientLayouts\":[");
        Map<String, SavedTransientLayout> layouts = new LinkedHashMap<>(savedTransientLayouts);
        for (Squad squad : squads.values()) {
            if (squad == null || !squad.transientSelection || squad.finishedTransient) continue;
            List<MemberRef> persistentRoster = squad.roster.stream()
                    .filter(member -> member.kind() != MemberKind.PLAYER_BODY).toList();
            if (persistentRoster.isEmpty()) continue;
            Map<String, Integer> slots = new LinkedHashMap<>();
            for (MemberRef member : persistentRoster) {
                Integer slot = squad.formationSlots.get(formationSlotKey(member));
                if (slot != null && slot >= 0 && slot < MAX_SIZE) slots.put(formationSlotKey(member), slot);
            }
            SavedTransientLayout layout = new SavedTransientLayout(squad.owner, List.copyOf(persistentRoster),
                    squad.formation, squad.formationSpacing, squad.formationRankSpacing,
                    squad.formationColumns, squad.formationDepthScale, squad.formationFrontSpan,
                    squad.formationLocked, squad.stance, squad.realm, squad.cx, squad.cz, squad.yaw, Map.copyOf(slots));
            layouts.put(transientLayoutKey(layout.owner(), layout.roster()), layout);
        }
        boolean firstLayout = true;
        for (SavedTransientLayout layout : layouts.values()) {
            if (layout.roster().isEmpty() || layout.roster().size() > MAX_SIZE) continue;
            if (!firstLayout) b.append(','); firstLayout = false;
            b.append("{\"owner\":").append(jsonString(layout.owner()))
                    .append(",\"formation\":").append(jsonString(layout.formation().name()))
                    .append(",\"spacing\":").append(finiteNumber(layout.spacing(), 1.7D))
                    .append(",\"rankSpacing\":").append(finiteNumber(layout.rankSpacing(), 1.7D))
                    .append(",\"columns\":").append(Math.max(0, Math.min(MAX_SIZE, layout.columns())))
                    .append(",\"depthScale\":").append(finiteNumber(layout.depthScale(), 1.0D))
                    .append(",\"frontSpan\":").append(finiteNumber(layout.frontSpan(), 0.0D))
                    .append(",\"locked\":").append(layout.locked())
                    .append(",\"stance\":").append(jsonString(layout.stance().name()))
                    .append(",\"realm\":").append(jsonString(layout.realm()))
                    .append(",\"cx\":").append(finiteNumber(layout.cx(), 0.0D))
                    .append(",\"cz\":").append(finiteNumber(layout.cz(), 0.0D))
                    .append(",\"yaw\":").append(finiteNumber(layout.yaw(), 0.0D))
                    .append(",\"roster\":[");
            for (int i = 0; i < layout.roster().size(); i++) {
                if (i > 0) b.append(','); MemberRef member = layout.roster().get(i);
                b.append("{\"kind\":").append(jsonString(member.kind().name()))
                        .append(",\"id\":").append(jsonString(member.id())).append('}');
            }
            b.append("],\"slots\":[");
            boolean firstSlot = true;
            for (Map.Entry<String, Integer> slot : layout.slots().entrySet()) {
                if (slot.getValue() == null || slot.getValue() < 0 || slot.getValue() >= MAX_SIZE) continue;
                if (!firstSlot) b.append(','); firstSlot = false;
                b.append("{\"id\":").append(jsonString(slot.getKey()))
                        .append(",\"slot\":").append(slot.getValue()).append('}');
            }
            b.append("]}");
        }
        return b.append("]}").toString();
    }

    private static String transientLayoutKey(String owner, Collection<MemberRef> roster) {
        return owner + "|" + roster.stream().filter(Objects::nonNull)
                .map(member -> member.kind().name() + ":" + member.id()).sorted()
                .reduce((a, b) -> a + "|" + b).orElse("");
    }

    /** Повреждённые записи пропускаются; одна плохая запись не уничтожает все сохранённые отряды. */
    @SuppressWarnings("unchecked")
    public void fromJson(String json) {
        squads.clear(); transientByMember.clear(); transientByRosterMember.clear();
        savedTransientLayouts.clear();
        counter = 1;
        Object root;
        try {
            root = dev.worldforge.mod.Json.parse(json == null ? "" : json);
        } catch (RuntimeException ex) {
            return;
        }
        if (!(root instanceof Map<?, ?> raw)) return;
        Object rawCounter = raw.get("counter");
        if (rawCounter instanceof Number n && n.doubleValue() >= 1 && n.doubleValue() <= Integer.MAX_VALUE)
            counter = Math.max(1, n.intValue());
        if (raw.get("transientLayouts") instanceof List<?> savedLayouts) {
            for (Object rawLayout : savedLayouts) {
                if (!(rawLayout instanceof Map<?, ?> data)) continue;
                String layoutOwner = data.get("owner") instanceof String value ? value.trim() : "";
                if (layoutOwner.isEmpty()) continue;
                List<MemberRef> roster = new ArrayList<>();
                if (data.get("roster") instanceof List<?> members) for (Object rawMember : members) {
                    if (!(rawMember instanceof Map<?, ?> memberData)) continue;
                    try {
                        MemberKind kind = MemberKind.valueOf(String.valueOf(memberData.get("kind")));
                        if (kind == MemberKind.PLAYER_BODY) continue;
                        String memberId = memberData.get("id") instanceof String value ? value : "";
                        MemberRef member = new MemberRef(kind, memberId);
                        if (!roster.contains(member) && roster.size() < MAX_SIZE) roster.add(member);
                    } catch (RuntimeException ignored) { }
                }
                if (roster.isEmpty()) continue;
                Formations.Type formation;
                try { formation = Formations.Type.valueOf(String.valueOf(data.get("formation"))); }
                catch (RuntimeException ignored) { formation = Formations.Type.BLOCK; }
                Stance stance;
                try { stance = Stance.valueOf(String.valueOf(data.get("stance"))); }
                catch (RuntimeException ignored) { stance = Stance.DEFENSIVE; }
                Map<String, Integer> slots = new LinkedHashMap<>(); Set<Integer> used = new HashSet<>();
                if (data.get("slots") instanceof List<?> slotEntries) for (Object rawSlot : slotEntries) {
                    if (!(rawSlot instanceof Map<?, ?> slotData)
                            || !(slotData.get("id") instanceof String slotId)
                            || !(slotData.get("slot") instanceof Number slotNumber)) continue;
                    int slot = slotNumber.intValue();
                    if (slot < 0 || slot >= MAX_SIZE || !used.add(slot)) continue;
                    slots.put(slotId, slot);
                }
                SavedTransientLayout layout = new SavedTransientLayout(layoutOwner, List.copyOf(roster), formation,
                        Math.max(1.35D, Math.min(2.15D, finiteNumber(data.get("spacing"), 1.7D))),
                        Math.max(0.5D, Math.min(8.0D, finiteNumber(data.get("rankSpacing"), 1.7D))),
                        Math.max(0, Math.min(MAX_SIZE, (int) finiteNumber(data.get("columns"), 0))),
                        Math.max(0.5D, Math.min(3.0D, finiteNumber(data.get("depthScale"), 1.0D))),
                        Math.max(0.0D, Math.min(512.0D, finiteNumber(data.get("frontSpan"), 0.0D))),
                        Boolean.TRUE.equals(data.get("locked")), stance,
                        data.get("realm") instanceof String value ? value : "",
                        finiteNumber(data.get("cx"), 0.0D), finiteNumber(data.get("cz"), 0.0D),
                        finiteNumber(data.get("yaw"), 0.0D), Map.copyOf(slots));
                savedTransientLayouts.put(transientLayoutKey(layout.owner(), layout.roster()), layout);
            }
        }
        if (!(raw.get("squads") instanceof List<?> entries)) return;

        Set<String> seenIds = new HashSet<>();
        Set<String> seenMembers = new HashSet<>();
        Set<MemberRef> seenRosterMembers = new HashSet<>();
        for (Object value : entries) {
            if (!(value instanceof Map<?, ?> e)) continue;
            String id = e.get("id") instanceof String v ? v.trim() : "";
            String owner = e.get("owner") instanceof String v ? v.trim() : "";
            if (id.isEmpty() || owner.isEmpty() || !seenIds.add(id)) continue;
            String name = e.get("name") instanceof String v && !v.isBlank() ? v : "Отряд";
            Squad s = new Squad(id, name, owner);
            s.realm = e.get("realm") instanceof String v ? v : "";
            try { s.formation = Formations.Type.valueOf(String.valueOf(e.get("formation"))); } catch (RuntimeException ignored) {}
            s.formationLocked = Boolean.TRUE.equals(e.get("formationLocked"));
            if (e.get("formationSpacing") instanceof Number spacing && Double.isFinite(spacing.doubleValue()))
                s.formationSpacing = Math.max(1.35D, Math.min(2.15D, spacing.doubleValue()));
            if (e.get("formationRankSpacing") instanceof Number rankSpacing && Double.isFinite(rankSpacing.doubleValue()))
                s.formationRankSpacing = Math.max(0.5D, Math.min(8.0D, rankSpacing.doubleValue()));
            else s.formationRankSpacing = s.formationSpacing;
            if (e.get("formationColumns") instanceof Number columns)
                s.formationColumns = Math.max(0, Math.min(MAX_SIZE, columns.intValue()));
            if (e.get("formationDepthScale") instanceof Number depth && Double.isFinite(depth.doubleValue()))
                s.formationDepthScale = Math.max(0.5D, Math.min(3.0D, depth.doubleValue()));
            if (e.get("formationFrontSpan") instanceof Number frontSpan && Double.isFinite(frontSpan.doubleValue()))
                s.formationFrontSpan = Math.max(0.0D, Math.min(512.0D, frontSpan.doubleValue()));
            if (e.get("formationSlots") instanceof List<?> slotEntries) {
                Set<Integer> usedSlots = new HashSet<>();
                for (Object rawSlot : slotEntries) {
                    if (!(rawSlot instanceof Map<?, ?> slotData)) continue;
                    if (!(slotData.get("id") instanceof String memberId) || memberId.isBlank()) continue;
                    if (!(slotData.get("slot") instanceof Number slotNumber)) continue;
                    int slot = slotNumber.intValue();
                    if (slot < 0 || slot >= MAX_SIZE || !usedSlots.add(slot)) continue;
                    s.formationSlots.put(memberId, slot);
                }
            }
            if (e.get("detachedMembers") instanceof List<?> detached) {
                for (Object rawMember : detached)
                    if (rawMember instanceof String member && !member.isBlank()) s.detachedMembers.add(member);
            }
            try { s.stance = Stance.valueOf(String.valueOf(e.get("stance"))); } catch (RuntimeException ignored) {}
            s.cx = finiteNumber(e.get("cx"), 0);
            s.cz = finiteNumber(e.get("cz"), 0);
            s.yaw=finiteNumber(e.get("yaw"),0);
            s.patrolOriginX=finiteNumber(e.get("patrolOriginX"),s.cx);
            s.patrolOriginZ=finiteNumber(e.get("patrolOriginZ"),s.cz);
            s.patrolDestinationX=finiteNumber(e.get("patrolDestinationX"),s.cx);
            s.patrolDestinationZ=finiteNumber(e.get("patrolDestinationZ"),s.cz);
            s.patrolReturning=Boolean.TRUE.equals(e.get("patrolReturning"));
            if (e.get("orderGeneration") instanceof Number generation)
                s.orderGeneration = Math.max(0L, generation.longValue());
            s.morale = Math.max(0, Math.min(1, finiteNumber(e.get("morale"), 1)));
            s.routed = Boolean.TRUE.equals(e.get("routed"));
            s.leaderCharacterId = e.get("leaderCharacterId") instanceof String leader ? leader : "";
            if (s.leaderCharacterId.length() > 64 || !s.leaderCharacterId.matches("[A-Za-z0-9_.:-]*")) s.leaderCharacterId = "";
            s.leaderHero = Boolean.TRUE.equals(e.get("leaderHero")) && !s.leaderCharacterId.isEmpty();
            s.leadershipRank = Math.max(0, Math.min(10, (int) finiteNumber(e.get("leadershipRank"), 0)));
            if (e.get("queue") instanceof List<?> orders) {
                for (Object rawOrder : orders) {
                    if (s.queue.size() >= 64) break;
                    if (!(rawOrder instanceof Map<?, ?> orderData)) continue;
                    Kind kind;
                    try { kind = Kind.valueOf(String.valueOf(orderData.get("kind"))); }
                    catch (RuntimeException ignored) { continue; }
                    if (kind == Kind.STOP) continue;
                    double x = finiteNumber(orderData.get("x"), 0);
                    double z = finiteNumber(orderData.get("z"), 0);
                    Object savedY = orderData.get("y");
                    double y = savedY instanceof Number savedAltitude && Double.isFinite(savedAltitude.doubleValue())
                            ? savedAltitude.doubleValue() : Double.NaN;
                    if (!Double.isNaN(y) && (y < -2048.0D || y > 4096.0D)) continue;
                    String target = orderData.get("target") instanceof String v ? v : "";
                    s.queue.addLast(new Order(kind, x, y, z, target));
                }
            }
            if (e.get("members") instanceof List<?> members) {
                for (Object member : members) {
                    if (!(member instanceof String unit) || unit.isBlank() || !seenMembers.add(unit)) continue;
                    if (s.members.size() >= MAX_SIZE) break;
                    s.members.add(unit);
                }
            }
            if (e.get("roster") instanceof List<?> roster) {
                for (Object rawMember : roster) {
                    if (!(rawMember instanceof Map<?, ?> data)) continue;
                    try {
                        MemberKind kind = MemberKind.valueOf(String.valueOf(data.get("kind")));
                        if (kind == MemberKind.PLAYER_BODY) continue; // Player bodies are never persistent roster members.
                        String memberId = data.get("id") instanceof String memberIdValue ? memberIdValue : "";
                        MemberRef member = new MemberRef(kind, memberId);
                        if (seenRosterMembers.add(member) && s.roster.size() < MAX_SIZE)
                            s.roster.add(member);
                    } catch (RuntimeException ignored) { }
                }
            }
            // Restore per-participant receipts for the current command generation.
            // Loaded/moving are runtime facts: after restart, non-terminal execution
            // resumes as WAITING and adapters will rebind/re-dispatch it.
            if (e.get("receipts") instanceof List<?> receipts) {
                for (Object rawReceipt : receipts) {
                    if (!(rawReceipt instanceof Map<?, ?> data)) continue;
                    try {
                        MemberKind kind = MemberKind.valueOf(String.valueOf(data.get("kind")));
                        if (kind == MemberKind.PLAYER_BODY) continue;
                        String memberId = data.get("id") instanceof String receiptMemberId ? receiptMemberId : "";
                        MemberRef member = new MemberRef(kind, memberId);
                        String savedState = data.get("state") instanceof String stateValue ? stateValue : "WAITING";
                        boolean retainedTerminal = "DEAD".equals(savedState) || "CAPTURED".equals(savedState);
                        if (!s.roster.contains(member) && !retainedTerminal) continue;
                        long receiptGeneration = data.get("generation") instanceof Number n
                                ? n.longValue() : -1L;
                        if (receiptGeneration < 0L || receiptGeneration > s.orderGeneration) continue;
                        String state = data.get("state") instanceof String receiptState ? receiptState : "WAITING";
                        String reason = data.get("reason") instanceof String receiptReason ? receiptReason : "";
                        boolean lifecycleTerminal = "DEAD".equals(state) || "CAPTURED".equals(state);
                        if (!lifecycleTerminal && receiptGeneration != s.orderGeneration) continue;
                        boolean terminal = "COMPLETED".equals(state) || "REJECTED".equals(state)
                                || lifecycleTerminal;
                        boolean blocked = Boolean.TRUE.equals(data.get("blocked"));
                        if (!terminal && !"BLOCKED".equals(state)) {
                            state = "WAITING";
                            reason = "Выполнение возобновлено после загрузки мира";
                            blocked = false;
                        }
                        double distance = finiteNumber(data.get("distance"), -1.0D);
                        s.participantFeedback.put(member, new ParticipantFeedback(state, reason,
                                false, false, blocked, distance, receiptGeneration));
                    } catch (RuntimeException ignored) { }
                }
            }
            // Upgrade legacy wf-squads/1 troop UUIDs without changing their identity.
            for (String troopId : s.members) {
                MemberRef ref = new MemberRef(MemberKind.TROOP, troopId);
                if (seenRosterMembers.add(ref) && !s.roster.contains(ref)) s.roster.add(ref);
            }
            if (s.members.isEmpty() && s.roster.isEmpty()) continue;
            int requestedInitial = e.get("initial") instanceof Number n
                    ? Math.max(0, Math.min(1_000_000, n.intValue())) : s.members.size();
            s.initial = Math.max(s.members.size(), requestedInitial);
            squads.put(s.id, s);
            if (id.matches("s[0-9]+")) {
                try { counter = Math.max(counter, Math.addExact(Integer.parseInt(id.substring(1)), 1)); }
                catch (RuntimeException ignored) {}
            }
        }
    }

    private static double finiteNumber(Object value, double fallback) {
        if (!(value instanceof Number n)) return fallback;
        double result = n.doubleValue();
        return Double.isFinite(result) ? result : fallback;
    }
}
