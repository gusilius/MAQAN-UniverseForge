package dev.worldforge.mod.api;

import dev.worldforge.mod.Json;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Журнал событий мира (как «лог сообщений» Paradox): ограниченный кольцевой буфер на {@link #CAPACITY} записей, категории,
 * фильтры по категории и государству, JSON-выгрузка и загрузка. Без Minecraft; цвета категорий задаёт клиент (EventFeed).
 */
public final class EventLog {
    public static final int CAPACITY = 500;
    /** Bounded idempotency window for domain outbox retries. */
    public static final int DEDUPE_CAPACITY = 10_000;

    public enum Category {
        WAR("Войны"), DIPLOMACY("Дипломатия"), PEOPLE("Люди"), SETTLEMENT("Поселения"), SYSTEM("Система");

        public final String label;

        Category(String label) { this.label = label; }

        public static Category parse(String s) {
            if (s != null) for (Category c : values()) if (c.name().equalsIgnoreCase(s.trim())) return c;
            return SYSTEM;
        }

        public String id() { return name().toLowerCase(Locale.ROOT); }
    }

    public static final class Event {
        public final String eventId;
        public final long seq, time;
        public final Category category;
        public final String text;
        public final List<String> realms;
        public final List<String> scopes;

        Event(String eventId, long seq, Category category, String text,
              List<String> realms, List<String> scopes, long time) {
            this.eventId = eventId; this.seq = seq; this.category = category; this.text = text;
            this.realms = realms; this.scopes = scopes; this.time = time;
        }
    }

    /** A bounded replay page. truncated means the requested cursor predates retained history. */
    public record ReplayWindow(List<Event> events, long afterSequence,
                               long oldestAvailableSequence, long latestSequence, boolean truncated) {
        public ReplayWindow { events = List.copyOf(events); }
    }

    private final Deque<Event> buf = new ArrayDeque<>();
    private final LinkedHashMap<String, Event> byEventId = new LinkedHashMap<>();
    private final List<Consumer<Event>> listeners = new CopyOnWriteArrayList<>();
    private long seq;
    private long revision;

    public Event post(Category c, String text, Collection<String> realmIds, long time) {
        return postScoped(c, text, realmIds, List.of(), time);
    }

    public Event postScoped(Category c, String text, Collection<String> realmIds,
                             Collection<String> scopeIds, long time) {
        return append(null, c, text, realmIds, scopeIds, time);
    }

    /**
     * Idempotent domain publication. Reusing an event ID never increments sequence/revision
     * or notifies listeners twice. Returns null only when the ID is known from the persisted
     * dedupe window but its original event has aged out of the visible ring buffer.
     */
    public Event postOnce(String eventId, Category c, String text,
                          Collection<String> realmIds, long time) {
        return postScopedOnce(eventId, c, text, realmIds, List.of(), time);
    }

    public Event postScopedOnce(String eventId, Category c, String text,
                                Collection<String> realmIds, Collection<String> scopeIds, long time) {
        if (eventId == null || !eventId.matches("[A-Za-z0-9_.:/-]{1,192}"))
            throw new IllegalArgumentException("Invalid stable world event id");
        Category category = c == null ? Category.SYSTEM : c;
        List<String> realms = realmIds == null ? List.of() : List.copyOf(new ArrayList<>(realmIds));
        java.util.LinkedHashSet<String> normalizedScopes = new java.util.LinkedHashSet<>();
        normalizedScopes.add("world");
        for (String realm : realms) if (realm != null && !realm.isBlank()) normalizedScopes.add("realm:" + realm);
        if (scopeIds != null) for (String scope : scopeIds)
            if (scope != null && !scope.isBlank()) normalizedScopes.add(scope.trim());
        List<String> scopes = List.copyOf(normalizedScopes);
        String normalizedText = text == null ? "" : text;
        synchronized (this) {
            if (byEventId.containsKey(eventId)) {
                Event prior = byEventId.get(eventId);
                if (prior != null && (!samePayload(prior, category, normalizedText, realms, scopes, time)))
                    throw new IllegalStateException("World event ID reused with a different payload: " + eventId);
                return prior;
            }
        }
        return append(eventId, category, normalizedText, realms, scopes, time);
    }

    private static boolean samePayload(Event prior, Category category, String text,
                                       List<String> realms, List<String> scopes, long time) {
        return prior.category == category && prior.text.equals(text)
                && prior.realms.equals(realms) && prior.scopes.equals(scopes) && prior.time == time;
    }

    private Event append(String requestedId, Category c, String text,
                         Collection<String> realmIds, Collection<String> scopeIds, long time) {
        Event event;
        try (DomainMutationRevisions.Mutation mutation =
                     WorldForgeApi.revisions().begin(DomainMutationRevisions.Domain.EVENTS_ACTIONS)) {
            synchronized (this) {
                if (requestedId != null && byEventId.containsKey(requestedId)) {
                    Event prior = byEventId.get(requestedId);
                    if (prior != null && !samePayload(prior, c, text,
                            List.copyOf(realmIds == null ? List.of() : realmIds),
                            List.copyOf(scopeIds == null ? List.of() : scopeIds), time))
                        throw new IllegalStateException("World event ID reused with a different payload: " + requestedId);
                    return prior;
                }
                long next = ++seq;
                String id = requestedId == null ? "worldforge-event:" + next : requestedId;
                List<String> ids = realmIds == null ? List.of() : List.copyOf(new ArrayList<>(realmIds));
                java.util.LinkedHashSet<String> scopes = new java.util.LinkedHashSet<>();
                scopes.add("world");
                for (String realm : ids) if (realm != null && !realm.isBlank()) scopes.add("realm:" + realm);
                if (scopeIds != null) for (String scope : scopeIds)
                    if (scope != null && !scope.isBlank()) scopes.add(scope.trim());
                event = new Event(id, next, c == null ? Category.SYSTEM : c, text == null ? "" : text,
                        ids, List.copyOf(scopes), time);
                buf.addLast(event);
                byEventId.put(id, event);
                revision++;
                while (buf.size() > CAPACITY) buf.removeFirst();
                while (byEventId.size() > DEDUPE_CAPACITY) {
                    String oldestId = byEventId.keySet().iterator().next();
                    byEventId.remove(oldestId);
                }
            }
            mutation.commit();
        }
        for (Consumer<Event> listener : listeners) {
            try { listener.accept(event); }
            catch (RuntimeException ex) { System.err.println("WorldForge: ошибка слушателя журнала: " + ex); }
        }
        return event;
    }

    public Event post(String category, String text, Collection<String> realmIds, long time) {
        return post(Category.parse(category), text, realmIds, time);
    }

    public void addListener(Consumer<Event> listener) { listeners.add(listener); }

    public synchronized int size() { return buf.size(); }
    public synchronized long revision() { return revision; }
    public synchronized long latestSequence() { return seq; }
    public synchronized long oldestAvailableSequence() { return buf.isEmpty() ? seq + 1 : buf.peekFirst().seq; }

    /**
     * Read events in sequence order after a durable consumer cursor.
     * A truncated page explicitly signals that the consumer must reconcile from a snapshot.
     */
    public synchronized ReplayWindow readAfter(long afterSequence, int limit) {
        if (afterSequence < 0) throw new IllegalArgumentException("Event cursor cannot be negative");
        if (limit < 1 || limit > CAPACITY) throw new IllegalArgumentException("Replay limit must be 1.." + CAPACITY);
        long oldest = oldestAvailableSequence();
        boolean truncated = afterSequence < oldest - 1;
        List<Event> events = new ArrayList<>(Math.min(limit, buf.size()));
        for (Event event : buf) {
            if (event.seq <= afterSequence) continue;
            events.add(event);
            if (events.size() >= limit) break;
        }
        return new ReplayWindow(events, afterSequence, oldest, seq, truncated);
    }

    public void clear() {
        try (DomainMutationRevisions.Mutation mutation =
                     WorldForgeApi.revisions().begin(DomainMutationRevisions.Domain.EVENTS_ACTIONS)) {
            synchronized (this) { buf.clear(); byEventId.clear(); revision++; }
            mutation.commit();
        }
    }

    public synchronized List<Event> all() { return new ArrayList<>(buf); }

    public synchronized List<Event> filter(java.util.Set<Category> categories, String realmId, int limit) {
        List<Event> out = new ArrayList<>();
        java.util.Iterator<Event> it = buf.descendingIterator();
        while (it.hasNext() && (limit <= 0 || out.size() < limit)) {
            Event event = it.next();
            if (categories != null && !categories.isEmpty() && !categories.contains(event.category)) continue;
            if (realmId != null && !event.realms.contains(realmId)) continue;
            out.add(event);
        }
        return out;
    }

    public synchronized List<Event> recent(int n) { return filter(null, null, n); }

    public synchronized String toJson() {
        List<Object> arr = new ArrayList<>();
        for (Event event : buf) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("event_id", event.eventId);
            item.put("seq", event.seq);
            item.put("time", event.time);
            item.put("category", event.category.id());
            item.put("text", event.text);
            item.put("realms", new ArrayList<Object>(event.realms));
            item.put("scopes", new ArrayList<Object>(event.scopes));
            arr.add(item);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("format", "worldforge-events/2");
        root.put("next_seq", seq);
        root.put("events", arr);
        root.put("dedupe_ids", new ArrayList<>(byEventId.keySet()));
        return Json.write(root);
    }

    /** Loads v1/v2 saves. Legacy events receive deterministic sequence-based IDs. */
    @SuppressWarnings("unchecked")
    public void fromJson(String json) {
        Object parsed = Json.parse(json);
        Map<?, ?> root;
        List<?> arr;
        Object format;
        if (parsed instanceof Map<?, ?> map) {
            root = map;
            format = root.get("format");
            if (!"worldforge-events/1".equals(format) && !"worldforge-events/2".equals(format))
                throw new IllegalArgumentException("Unsupported world event log format");
            if (!(root.get("events") instanceof List<?> events))
                throw new IllegalArgumentException("World event log has no event list");
            arr = events;
        } else if (parsed instanceof List<?> legacyEvents) {
            root = Map.of();
            format = "legacy-array";
            arr = legacyEvents;
        } else {
            throw new IllegalArgumentException("Invalid world event log save");
        }
        if (arr.size() > 100_000) throw new IllegalArgumentException("World event import exceeds safety limit");
        try (DomainMutationRevisions.Mutation mutation =
                     WorldForgeApi.revisions().begin(DomainMutationRevisions.Domain.EVENTS_ACTIONS)) {
            synchronized (this) {
                buf.clear();
                byEventId.clear();
                seq = 0;
                for (Object raw : arr) {
                    if (!(raw instanceof Map<?, ?> item)) throw new IllegalArgumentException("Invalid world event entry");
                    Object rawSeq = item.get("seq");
                    long eventSeq = rawSeq instanceof Number number ? number.longValue() : seq + 1;
                    if (eventSeq <= 0 || eventSeq <= seq) throw new IllegalArgumentException("Non-monotonic world event sequence");
                    seq = eventSeq;
                    List<String> realms = strings(item.get("realms"));
                    List<String> scopes = new ArrayList<>(strings(item.get("scopes")));
                    if (!scopes.contains("world")) scopes.add("world");
                    for (String realm : realms) if (!scopes.contains("realm:" + realm)) scopes.add("realm:" + realm);
                    String eventId = item.get("event_id") instanceof String id && id.matches("[A-Za-z0-9_.:/-]{1,192}")
                            ? id : "worldforge-event:" + eventSeq;
                    Event event = new Event(eventId, eventSeq,
                            Category.parse(item.get("category") == null ? null : item.get("category").toString()),
                            item.get("text") == null ? "" : item.get("text").toString(),
                            realms, List.copyOf(scopes),
                            item.get("time") instanceof Number number ? number.longValue() : 0);
                    if (byEventId.putIfAbsent(eventId, event) != null)
                        throw new IllegalArgumentException("Duplicate world event id: " + eventId);
                    buf.addLast(event);
                    while (buf.size() > CAPACITY) buf.removeFirst();
                }
                Object nextSeq = root.get("next_seq");
                if (nextSeq instanceof Number number) seq = Math.max(seq, number.longValue());
                Object rawDedupe = root.get("dedupe_ids");
                if (rawDedupe instanceof List<?> ids) for (Object rawId : ids) {
                    if (!(rawId instanceof String id) || !id.matches("[A-Za-z0-9_.:/-]{1,192}")) continue;
                    if (!byEventId.containsKey(id)) byEventId.put(id, null);
                    while (byEventId.size() > DEDUPE_CAPACITY) {
                        String oldestId = byEventId.keySet().iterator().next();
                        byEventId.remove(oldestId);
                    }
                }
                // V2 journals may have retained a larger dedupe window than the
                // visible event ring; normalize it to the current bounded contract.
                while (byEventId.size() > DEDUPE_CAPACITY) {
                    String oldestId = byEventId.keySet().iterator().next();
                    byEventId.remove(oldestId);
                }
                revision++;
            }
            mutation.commit();
        }
    }

    private static List<String> strings(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<String> result = new ArrayList<>(list.size());
        for (Object value : list) if (value != null) result.add(String.valueOf(value));
        return List.copyOf(result);
    }
}
