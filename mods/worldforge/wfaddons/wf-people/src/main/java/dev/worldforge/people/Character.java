package dev.worldforge.people;

import java.util.*;

/** Человек как данные. Тело в мире (моб) лишь изображает его и может исчезать, персонаж живёт в {@link CharacterRegistry}. */
public final class Character {
    /** Должность: роль и место ("realm:<id>" или "title:<id>"). */
    public static final class Post {
        public final String role, place;

        public Post(String role, String place) { this.role = role; this.place = place; }
    }

    /** Stable world-wide UUID; legacy id remains only as a map-local compatibility key. */
    public final String globalId;
    public final String id;
    public String name, house = "", culture = "", gender = "m";
    public int birthYear;
    public boolean alive = true;
    public String father = "", mother = "", spouse = "";
    public final List<String> children = new ArrayList<>();
    public final List<Post> posts = new ArrayList<>();
    public final Set<String> traits = new TreeSet<>();
    public final Map<String, Object> props = new LinkedHashMap<>();
    /** Runtime-only back-reference used to route direct domain mutations to the owning WAL queue. */
    private transient CharacterAccessService accessService;

    void attachAccessService(CharacterAccessService accessService) {
        this.accessService = Objects.requireNonNull(accessService, "accessService");
    }

    void markDirty() {
        CharacterAccessService owner = accessService;
        if (owner != null) owner.markDirty(globalId);
    }

    Character(String id, String name) { this(id, java.util.UUID.randomUUID().toString(), name); }

    Character(String id, String globalId, String name) {
        this.id = Objects.requireNonNull(id, "id");
        this.globalId = Objects.requireNonNull(globalId, "globalId");
        java.util.UUID.fromString(this.globalId);
        this.name = name;
    }

    /** Persistent lightweight inventory shared by every canonical NPC, even while no body is loaded. */
    public static final int INVENTORY_MAX_SLOTS = 24;
    public static final int INVENTORY_MAX_STACK = 64;
    public static final int INVENTORY_MAX_ITEMS = INVENTORY_MAX_SLOTS * INVENTORY_MAX_STACK;
    private static final String INVENTORY_PROPERTY = "inventory.items";

    public Map<String, Integer> inventorySnapshot() {
        return Map.copyOf(readInventory());
    }

    public int inventoryCount(String itemId) {
        if (!validInventoryId(itemId)) return 0;
        return readInventory().getOrDefault(itemId, 0);
    }

    public int inventoryFreeCapacity() {
        int total = 0;
        for (int count : readInventory().values()) total += count;
        return Math.max(0, INVENTORY_MAX_ITEMS - total);
    }

    /** Inserts as much as fits; returns the accepted amount. */
    public int inventoryInsert(String itemId, int amount) {
        if (!validInventoryId(itemId) || amount <= 0) return 0;
        Map<String, Integer> items = readInventory();
        int current = items.getOrDefault(itemId, 0);
        if (current == 0 && items.size() >= INVENTORY_MAX_SLOTS) return 0;
        int total = 0;
        for (int count : items.values()) total += count;
        int accepted = Math.min(amount, Math.min(INVENTORY_MAX_STACK - current, INVENTORY_MAX_ITEMS - total));
        if (accepted <= 0) return 0;
        items.put(itemId, current + accepted);
        writeInventory(items);
        return accepted;
    }

    /** Removes only items actually carried. */
    public int inventoryExtract(String itemId, int amount) {
        if (!validInventoryId(itemId) || amount <= 0) return 0;
        Map<String, Integer> items = readInventory();
        int current = items.getOrDefault(itemId, 0);
        int removed = Math.min(current, amount);
        if (removed <= 0) return 0;
        if (removed == current) items.remove(itemId);
        else items.put(itemId, current - removed);
        writeInventory(items);
        return removed;
    }

    private Map<String, Integer> readInventory() {
        Map<String, Integer> items = new TreeMap<>();
        Object raw = props.get(INVENTORY_PROPERTY);
        if (raw instanceof Map<?, ?> map) {
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!(entry.getKey() instanceof String id) || !(entry.getValue() instanceof Number count)
                        || !validInventoryId(id)) continue;
                int amount = Math.max(0, Math.min(INVENTORY_MAX_STACK, count.intValue()));
                if (amount > 0 && items.size() < INVENTORY_MAX_SLOTS) items.put(id, amount);
            }
        }
        return items;
    }

    private void writeInventory(Map<String, Integer> items) {
        Map<String, Object> stored = new LinkedHashMap<>();
        new TreeMap<>(items).forEach((id, count) -> { if (count > 0) stored.put(id, count); });
        props.put(INVENTORY_PROPERTY, stored);
        markDirty();
    }

    private static boolean validInventoryId(String id) {
        return id != null && id.matches("[a-z0-9_.-]+:[a-z0-9_./-]{1,192}");
    }

    public boolean has(String role, String place) {
        for (Post p : posts) if (p.role.equals(role) && p.place.equals(place)) return true;
        return false;
    }

    public boolean hasRole(String role) {
        for (Post p : posts) if (p.role.equals(role)) return true;
        return false;
    }
}
