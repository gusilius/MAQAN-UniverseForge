package dev.worldforge.tests;

import dev.worldforge.mod.api.EventLog;
import dev.worldforge.worldsim.HistoricalChronicle;

import java.util.List;

public final class HistoricalChronicleTest {
    private static int failures;
    private static void check(boolean condition, String label) {
        System.out.println((condition ? "PASS " : "FAIL ") + label);
        if (!condition) failures++;
    }

    public static void main(String[] args) {
        EventLog source = new EventLog();
        HistoricalChronicle book = new HistoricalChronicle();
        book.setStartingYear(300);
        source.addListener(event -> book.record(event, event.time / 1440L, 300 + (int) (event.time / 1440L / 365L)));

        EventLog.Event war = source.post("war", "Исполнено: Объявление войны realm_north против realm_south. Причина: спор о наследовании",
                List.of("realm_north", "realm_south"), 12L * 1440L);
        source.post("settlement", "В поселении riverstead завершено строительство мельницы",
                List.of("realm_north"), 6L * 365L * 1440L);
        source.post("system", "Отклонено исполнительной системой: недостаточно ресурсов",
                List.of("realm_north"), 7L * 365L * 1440L);

        check(book.size() == 2, "only published world facts enter the chronicle; rejected proposals stay out");
        check(source.size() == 3, "the book is a read-only projection and never changes the source event journal");
        check(!book.record(war, 12, 300), "duplicate event delivery is idempotent");

        EventLog stableIds = new EventLog();
        HistoricalChronicle stableChronicle = new HistoricalChronicle();
        stableChronicle.setStartingYear(300);
        stableIds.addListener(event -> stableChronicle.record(event, event.time / 1440L, 300));
        stableIds.postOnce("war:realm_north:realm_south:cb-17", EventLog.Category.WAR,
                "Стабильное событие войны", List.of("realm_north", "realm_south"), 20L * 1440L);
        check(stableChronicle.entries().size() == 1
                        && stableChronicle.entries().get(0).id.equals("war:realm_north:realm_south:cb-17"),
                "летопись сохраняет доменный stable event ID вместо локального номера журнала");
        List<String> pages = book.book(10);
        String rendered = String.join("\n", pages);
        check(pages.get(0).equals("ЛЕТОПИСЬ ЖИВОГО МИРА"), "book has a distinct literary title page");
        check(rendered.contains("ЭПОХА I") && rendered.contains("Пятилетие 300–304")
                        && rendered.contains("Пятилетие 305–309"),
                "events are grouped into chronological epochs and five-year cycles");
        check(rendered.contains("спор о наследовании") && rendered.contains("строительство мельницы"),
                "narrative preserves the exact confirmed domain facts");
        check(rendered.contains("В летописи этого времени") && rendered.contains("В поселениях тем временем"),
                "category-aware prose makes the history readable as a book");

        HistoricalChronicle restored = new HistoricalChronicle();
        restored.fromJson(book.toJson());
        check(restored.size() == 2 && restored.book(10).equals(pages),
                "chronicle survives JSON save/restore without changing its pages");
        check(!restored.record(war, 12, 300), "restored event identity prevents replay duplicates");

        EventLog scopedSource = new EventLog();
        HistoricalChronicle scopedBook = new HistoricalChronicle();
        scopedBook.setStartingYear(300);
        scopedSource.addListener(event -> scopedBook.record(event, event.time / 1440L, 300));
        scopedSource.postScoped(EventLog.Category.PEOPLE,
                "Дом основателя поселился у реки и основал новую династию",
                List.of("realm_river"), List.of("planet:real-map", "dynasty:house_river",
                        "settlement:riverstead", "character:founder-uuid"), 3L * 1440L);
        check(String.join("\\n", scopedBook.bookForPlanet("real-map", 10)).contains("основал новую династию")
                        && String.join("\\n", scopedBook.bookForRealm("realm_river", 10)).contains("основал новую династию")
                        && String.join("\\n", scopedBook.bookForDynasty("house_river", 10)).contains("основал новую династию")
                        && String.join("\\n", scopedBook.bookForSettlement("riverstead", 10)).contains("основал новую династию")
                        && String.join("\\n", scopedBook.bookForCharacter("founder-uuid", 10)).contains("основал новую династию"),
                "planet, realm, dynasty, settlement and Character books filter the same confirmed event by scope");
        check(!String.join("\\n", scopedBook.bookForPlanet("another-planet", 10)).contains("основал новую династию"),
                "scoped chronicles do not leak events across planets");
        HistoricalChronicle scopedRestored = new HistoricalChronicle();
        scopedRestored.fromJson(scopedBook.toJson());
        check(String.join("\\n", scopedRestored.bookForPlanet("real-map", 10)).contains("основал новую династию"),
                "entity scopes survive chronicle save and restore");

        EventLog delayedSource = new EventLog();
        HistoricalChronicle delayedBook = new HistoricalChronicle();
        delayedBook.setStartingYear(300);
        delayedSource.addListener(event -> delayedBook.record(event, event.time / 1440L,
                300 + (int) (event.time / 1440L / HistoricalChronicle.DAYS_PER_YEAR)));
        delayedSource.post("people", "Поздно доставленное событие с ранней датой",
                List.of("realm_north"), 5L * 1440L);
        delayedSource.post("war", "Событие, произошедшее позже",
                List.of("realm_north", "realm_south"), 40L * 1440L);
        check(delayedBook.entries().get(0).day == 5 && delayedBook.entries().get(1).day == 40,
                "delayed event delivery is reordered by actual occurrence time, not listener arrival");

        EventLog orderedSource = new EventLog();
        HistoricalChronicle orderedBook = new HistoricalChronicle();
        orderedBook.setStartingYear(300);
        orderedSource.addListener(event -> orderedBook.record(event, event.time / 1440L,
                300 + (int) (event.time / 1440L / HistoricalChronicle.DAYS_PER_YEAR)));
        for (int i = 0; i < 2_000; i++) {
            orderedSource.post("people", "Chronological event " + i, List.of(),
                    (long) i * 1440L);
        }
        List<HistoricalChronicle.Entry> orderedEntries = orderedBook.entries();
        check(orderedEntries.size() == 2_000
                        && orderedEntries.get(0).day == 0
                        && orderedEntries.get(1_999).day == 1_999,
                "large in-order event streams preserve full chronological order on the append fast path");

        HistoricalChronicle boundedBook = new HistoricalChronicle();
        boundedBook.setStartingYear(300);
        EventLog boundedSource = new EventLog();
        boundedSource.addListener(event -> boundedBook.record(event, event.time, 300));
        for (int i = 0; i < HistoricalChronicle.MAX_ENTRIES + 50; i++) {
            boundedSource.post("people", "Bounded history event " + i, List.of(), i);
        }
        List<HistoricalChronicle.Entry> boundedEntries = boundedBook.entries();
        check(boundedBook.size() == HistoricalChronicle.MAX_ENTRIES
                        && boundedEntries.get(0).day == 50
                        && boundedEntries.get(boundedEntries.size() - 1).day == HistoricalChronicle.MAX_ENTRIES + 49L,
                "history remains strictly bounded and preserves the newest 100,000 entries after prefix compaction");
        HistoricalChronicle restoredOutOfOrder = new HistoricalChronicle();
        restoredOutOfOrder.fromJson("{\"starting_year\":300,\"entries\":["
                + "{\"id\":\"worldforge-event:2\",\"day\":40,\"year\":300,\"epoch\":0,\"cycle\":0,\"category\":\"war\",\"text\":\"later\",\"realms\":[]},"
                + "{\"id\":\"worldforge-event:1\",\"day\":5,\"year\":300,\"epoch\":0,\"cycle\":0,\"category\":\"people\",\"text\":\"earlier\",\"realms\":[]}]}" );
        check(restoredOutOfOrder.entries().get(0).day == 5,
                "legacy or imported chronicle saves are normalized into chronological order");

        if (failures > 0) throw new AssertionError(failures + " historical chronicle checks failed");
        System.out.println("HISTORICAL_CHRONICLE_STATUS=PASS");
    }
}
