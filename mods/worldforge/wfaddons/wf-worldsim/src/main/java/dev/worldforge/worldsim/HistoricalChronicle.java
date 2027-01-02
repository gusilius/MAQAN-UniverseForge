package dev.worldforge.worldsim;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.api.EventLog;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Read-only, book-oriented presentation of events emitted by authoritative game domains.
 * It has no decision engine, RNG, simulation clock, or domain-state mutation. It only
 * turns confirmed EventLog facts into readable prose; disabling it cannot affect gameplay.
 */
public final class HistoricalChronicle {
    public static final int DAYS_PER_YEAR = 365;
    public static final int YEARS_PER_CYCLE = 5;
    public static final int YEARS_PER_EPOCH = 25;
    public static final int MAX_ENTRIES = 100_000;
    private static final int PREFIX_COMPACTION_BATCH = 4_096;

    public static final class Entry {
        public final String id;
        public final long day;
        public final int year;
        public final int epoch;
        public final int cycle;
        public final String category;
        public final String text;
        public final List<String> realms;
        public final List<String> scopes;

        private Entry(String id, long day, int year, int epoch, int cycle,
                      String category, String text, List<String> realms, List<String> scopes) {
            this.id = id;
            this.day = day;
            this.year = year;
            this.epoch = epoch;
            this.cycle = cycle;
            this.category = category;
            this.text = text;
            this.realms = List.copyOf(realms);
            this.scopes = List.copyOf(scopes);
        }
    }

    private final List<Entry> entries = new ArrayList<>();
    private final Set<String> knownIds = new HashSet<>();
    // Logical prefix is evicted immediately; physical ArrayList compaction is amortized.
    private int firstEntryIndex;
    private int startingYear = 300;

    public synchronized void setStartingYear(int year) {
        startingYear = year;
    }

    /** Adds only a real event published by a domain owner. Repeated delivery is harmless. */
    public synchronized boolean record(EventLog.Event event, long worldDay, int calendarYear) {
        if (event == null || event.text == null || event.text.isBlank()) return false;
        // Rejected AI proposals are diagnostics, not events in the world's history.
        if (event.text.startsWith("Отклонено исполнительной системой")) return false;
        String id = event.eventId == null || event.eventId.isBlank()
                ? "worldforge-event:" + event.seq : event.eventId;
        if (!knownIds.add(id)) return false;
        int safeYear = Math.max(startingYear, calendarYear);
        int epoch = Math.max(0, (safeYear - startingYear) / YEARS_PER_EPOCH);
        int cycle = Math.max(0, (safeYear - startingYear) / YEARS_PER_CYCLE);
        Entry added = new Entry(id, Math.max(0L, worldDay), safeYear, epoch, cycle,
                event.category == null ? "system" : event.category.id(),
                event.text.trim(), event.realms == null ? List.of() : event.realms,
                event.scopes == null ? List.of() : event.scopes);
        // The normal path is chronological: append in O(1) instead of sorting the
        // complete history after every event. Delayed facts retain exact ordering via
        // binary search; only the exceptional insertion shifts the suffix.
        if (firstEntryIndex == entries.size() || compareEntries(entries.get(entries.size() - 1), added) <= 0) {
            entries.add(added);
        } else {
            int low = firstEntryIndex, high = entries.size();
            while (low < high) {
                int middle = (low + high) >>> 1;
                if (compareEntries(entries.get(middle), added) <= 0) low = middle + 1;
                else high = middle;
            }
            entries.add(low, added);
        }
        while (entries.size() - firstEntryIndex > MAX_ENTRIES) {
            Entry removed = entries.get(firstEntryIndex++);
            knownIds.remove(removed.id);
        }
        // ArrayList prefix removal is O(n). Compact only once per batch, while keeping
        // the public logical history strictly capped at MAX_ENTRIES.
        if (firstEntryIndex >= PREFIX_COMPACTION_BATCH) {
            entries.subList(0, firstEntryIndex).clear();
            firstEntryIndex = 0;
        }
        return true;
    }

    public synchronized int size() { return entries.size() - firstEntryIndex; }

    public synchronized void clear() {
        entries.clear();
        firstEntryIndex = 0;
        knownIds.clear();
    }

    public synchronized List<Entry> entries() {
        return Collections.unmodifiableList(new ArrayList<>(entries.subList(firstEntryIndex, entries.size())));
    }

    /**
     * Produces chronological book pages. The epoch/cycle headings are editorial
     * calendar divisions, not claims that a political era actually began.
     */
    public synchronized List<String> book(int requestedEntries) {
        int logicalSize = entries.size() - firstEntryIndex;
        int from = requestedEntries <= 0 ? 0 : Math.max(0, logicalSize - requestedEntries);
        List<Entry> selected = entries.subList(firstEntryIndex + from, entries.size());
        List<String> pages = new ArrayList<>();
        pages.add("ЛЕТОПИСЬ ЖИВОГО МИРА");
        pages.add("История, записанная не заранее, а прожитая самим миром.");
        int previousEpoch = -1;
        int previousCycle = -1;
        for (Entry entry : selected) {
            if (entry.epoch != previousEpoch) {
                int firstYear = startingYear + entry.epoch * YEARS_PER_EPOCH;
                pages.add("КНИГА " + roman(entry.epoch + 1) + " · ЭПОХА " + roman(entry.epoch + 1)
                        + " · " + firstYear + "–" + (firstYear + YEARS_PER_EPOCH - 1));
                previousEpoch = entry.epoch;
                previousCycle = -1;
            }
            if (entry.cycle != previousCycle) {
                int firstYear = startingYear + entry.cycle * YEARS_PER_CYCLE;
                pages.add("Глава " + (entry.cycle + 1) + ". Пятилетие " + firstYear
                        + "–" + (firstYear + YEARS_PER_CYCLE - 1));
                previousCycle = entry.cycle;
            }
            pages.add(narrate(entry));
        }
        if (selected.isEmpty()) pages.add("Пока страницы чисты. История начнётся тогда, когда в мире произойдёт первое подтверждённое событие.");
        return pages;
    }

    /** A filtered chronicle for one planet, realm, dynasty, settlement or Character. */
    public synchronized List<String> bookForScope(String scopeId, int requestedEntries) {
        String scope = scopeId == null ? "" : scopeId.trim();
        List<Entry> matching = new ArrayList<>();
        for (int i = firstEntryIndex; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            if (entry.scopes.contains(scope)) matching.add(entry);
        }
        int from = requestedEntries <= 0 ? 0 : Math.max(0, matching.size() - requestedEntries);
        return renderBook(matching.subList(from, matching.size()));
    }

    public List<String> bookForPlanet(String planetId, int requestedEntries) {
        return bookForScope("planet:" + planetId, requestedEntries);
    }
    public List<String> bookForRealm(String realmId, int requestedEntries) {
        return bookForScope("realm:" + realmId, requestedEntries);
    }
    public List<String> bookForDynasty(String dynastyId, int requestedEntries) {
        return bookForScope("dynasty:" + dynastyId, requestedEntries);
    }
    public List<String> bookForSettlement(String settlementId, int requestedEntries) {
        return bookForScope("settlement:" + settlementId, requestedEntries);
    }
    public List<String> bookForCharacter(String characterId, int requestedEntries) {
        return bookForScope("character:" + characterId, requestedEntries);
    }

    private List<String> renderBook(List<Entry> selected) {
        List<String> pages = new ArrayList<>();
        pages.add("ЛЕТОПИСЬ ЖИВОГО МИРА");
        pages.add("История, записанная не заранее, а прожитая самим миром.");
        int previousEpoch = -1;
        int previousCycle = -1;
        for (Entry entry : selected) {
            if (entry.epoch != previousEpoch) {
                int firstYear = startingYear + entry.epoch * YEARS_PER_EPOCH;
                pages.add("КНИГА " + roman(entry.epoch + 1) + " · ЭПОХА " + roman(entry.epoch + 1)
                        + " · " + firstYear + "–" + (firstYear + YEARS_PER_EPOCH - 1));
                previousEpoch = entry.epoch;
                previousCycle = -1;
            }
            if (entry.cycle != previousCycle) {
                int firstYear = startingYear + entry.cycle * YEARS_PER_CYCLE;
                pages.add("Глава " + (entry.cycle + 1) + ". Пятилетие " + firstYear
                        + "–" + (firstYear + YEARS_PER_CYCLE - 1));
                previousCycle = entry.cycle;
            }
            pages.add(narrate(entry));
        }
        if (selected.isEmpty()) pages.add("Пока страницы чисты. История начнётся тогда, когда в мире произойдёт первое подтверждённое событие.");
        return pages;
    }

    private static String narrate(Entry entry) {
        String fact = cleanFact(entry.text);
        String opening = switch (entry.category) {
            case "war" -> "В летописи этого времени появилась суровая запись: ";
            case "diplomacy" -> "Между державами и их правителями произошло следующее: ";
            case "people" -> "Судьбы людей складывались не менее стремительно, чем судьбы государств: ";
            case "settlement" -> "В поселениях тем временем менялась повседневная жизнь: ";
            default -> "Летописцы сохранили для потомков такую запись: ";
        };
        return "Год " + entry.year + ", день " + entry.day + ". " + opening + fact + punctuation(fact);
    }

    private static int compareEntries(Entry left, Entry right) {
        int byDay = Long.compare(left.day, right.day);
        return byDay != 0 ? byDay : Long.compare(eventSequence(left), eventSequence(right));
    }

    private static long eventSequence(Entry entry) {
        String prefix = "worldforge-event:";
        if (entry == null || !entry.id.startsWith(prefix)) return Long.MAX_VALUE;
        try { return Long.parseLong(entry.id.substring(prefix.length())); }
        catch (NumberFormatException ignored) { return Long.MAX_VALUE; }
    }

    private static String cleanFact(String value) {
        String fact = value == null ? "" : value.trim();
        if (fact.startsWith("Исполнено: ")) fact = fact.substring("Исполнено: ".length());
        if (fact.endsWith(".")) fact = fact.substring(0, fact.length() - 1);
        return fact;
    }

    private static String punctuation(String value) {
        if (value.endsWith("!") || value.endsWith("?") || value.endsWith("…")) return "";
        return ".";
    }

    public synchronized String toJson() {
        List<Object> serialized = new ArrayList<>();
        for (int i = firstEntryIndex; i < entries.size(); i++) {
            Entry entry = entries.get(i);
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", entry.id);
            item.put("day", entry.day);
            item.put("year", entry.year);
            item.put("epoch", entry.epoch);
            item.put("cycle", entry.cycle);
            item.put("category", entry.category);
            item.put("text", entry.text);
            item.put("realms", new ArrayList<>(entry.realms));
            item.put("scopes", new ArrayList<>(entry.scopes));
            serialized.add(item);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "maqan-historical-chronicle/1");
        root.put("starting_year", startingYear);
        root.put("entries", serialized);
        return Json.write(root);
    }

    @SuppressWarnings("unchecked")
    public synchronized void fromJson(String json) {
        Object parsed = Json.parse(json);
        if (!(parsed instanceof Map<?, ?> root)) throw new IllegalArgumentException("Chronicle root must be an object");
        Object start = root.get("starting_year");
        startingYear = start instanceof Number n ? n.intValue() : 300;
        Object rawEntries = root.get("entries");
        if (!(rawEntries instanceof List<?> list)) throw new IllegalArgumentException("Chronicle entries are missing");
        List<Entry> restored = new ArrayList<>();
        Set<String> restoredIds = new HashSet<>();
        for (Object raw : list) {
            if (!(raw instanceof Map<?, ?> item)) continue;
            String id = string(item.get("id"));
            String category = string(item.get("category"));
            String text = string(item.get("text"));
            if (id.isBlank() || text.isBlank() || !restoredIds.add(id)) continue;
            long day = number(item.get("day"), 0).longValue();
            int year = number(item.get("year"), startingYear).intValue();
            int epoch = number(item.get("epoch"), Math.max(0, (year - startingYear) / YEARS_PER_EPOCH)).intValue();
            int cycle = number(item.get("cycle"), Math.max(0, (year - startingYear) / YEARS_PER_CYCLE)).intValue();
            List<String> realms = new ArrayList<>();
            Object rawRealms = item.get("realms");
            if (rawRealms instanceof List<?> values) for (Object value : values) realms.add(String.valueOf(value));
            List<String> scopes = new ArrayList<>();
            Object rawScopes = item.get("scopes");
            if (rawScopes instanceof List<?> values) for (Object value : values) scopes.add(String.valueOf(value));
            scopes.add("world");
            for (String realm : realms) if (!scopes.contains("realm:" + realm)) scopes.add("realm:" + realm);
            restored.add(new Entry(id, day, year, Math.max(0, epoch), Math.max(0, cycle),
                    category.isBlank() ? "system" : category, text, realms, scopes));
        }
        if (restored.size() > MAX_ENTRIES) restored = new ArrayList<>(restored.subList(restored.size() - MAX_ENTRIES, restored.size()));
        restored.sort(java.util.Comparator.comparingLong((Entry entry) -> entry.day)
                .thenComparingLong(HistoricalChronicle::eventSequence));
        entries.clear();
        entries.addAll(restored);
        firstEntryIndex = 0;
        knownIds.clear();
        for (Entry entry : entries) knownIds.add(entry.id);
    }

    private static String string(Object value) { return value == null ? "" : String.valueOf(value); }
    private static Number number(Object value, Number fallback) { return value instanceof Number n ? n : fallback; }

    private static String roman(int value) {
        String[] thousands = {"", "M", "MM", "MMM"};
        String[] hundreds = {"", "C", "CC", "CCC", "CD", "D", "DC", "DCC", "DCCC", "CM"};
        String[] tens = {"", "X", "XX", "XXX", "XL", "L", "LX", "LXX", "LXXX", "XC"};
        String[] ones = {"", "I", "II", "III", "IV", "V", "VI", "VII", "VIII", "IX"};
        int n = Math.max(1, Math.min(3999, value));
        return thousands[n / 1000] + hundreds[(n % 1000) / 100] + tens[(n % 100) / 10] + ones[n % 10];
    }
}
