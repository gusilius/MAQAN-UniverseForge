package dev.worldforge.tests;

import dev.worldforge.mod.api.EventLog;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

public final class EventLogTest {
    private static int failures;
    private static void check(boolean value, String label) {
        System.out.println((value ? "PASS " : "FAIL ") + label);
        if (!value) failures++;
    }

    public static void main(String[] args) {
        EventLog log = new EventLog();
        AtomicInteger deliveries = new AtomicInteger();
        log.addListener(event -> deliveries.incrementAndGet());

        EventLog.Event first = log.postScopedOnce("settlement:mill:build:42",
                EventLog.Category.SETTLEMENT, "Мельница построена",
                List.of("realm_river"), List.of("settlement:river"), 120);
        long revisionAfterFirst = log.revision();
        EventLog.Event duplicate = log.postScopedOnce("settlement:mill:build:42",
                EventLog.Category.SETTLEMENT, "Мельница построена",
                List.of("realm_river"), List.of("settlement:river"), 120);
        check(first == duplicate && log.size() == 1 && deliveries.get() == 1
                        && log.revision() == revisionAfterFirst,
                "повторная публикация stable event ID не создаёт запись и не вызывает слушателей повторно");
        check(first.eventId.equals("settlement:mill:build:42") && first.seq == 1
                        && first.scopes.contains("settlement:river"),
                "событие сохраняет стабильный ID, последовательность и области");
        boolean payloadCollisionRejected = false;
        try {
            log.postOnce("settlement:mill:build:42", EventLog.Category.SETTLEMENT,
                    "Другая постройка", List.of("realm_river"), 120);
        } catch (IllegalStateException expected) { payloadCollisionRejected = true; }
        check(payloadCollisionRejected && log.size() == 1 && deliveries.get() == 1,
                "повторное использование event ID с другим содержимым отклоняется");

        log.post("war", "Война объявлена", List.of("realm_river"), 130);
        log.post("people", "Персонаж назначен", List.of(), 140);
        EventLog.ReplayWindow page = log.readAfter(1, 1);
        check(page.events().size() == 1 && page.events().get(0).seq == 2
                        && !page.truncated() && page.latestSequence() == 3,
                "чтение после курсора возвращает следующую страницу в порядке sequence");
        EventLog.ReplayWindow next = log.readAfter(2, 10);
        check(next.events().size() == 1 && next.events().get(0).seq == 3,
                "последующая страница не повторяет уже подтверждённые события");

        String saved = log.toJson();
        EventLog restored = new EventLog();
        restored.fromJson(saved);
        AtomicInteger restoredDeliveries = new AtomicInteger();
        restored.addListener(event -> restoredDeliveries.incrementAndGet());
        EventLog.Event duplicateAfterRestore = restored.postScopedOnce("settlement:mill:build:42",
                EventLog.Category.SETTLEMENT, "Мельница построена",
                List.of("realm_river"), List.of("settlement:river"), 120);
        check(duplicateAfterRestore != null && duplicateAfterRestore.seq == 1
                        && duplicateAfterRestore.text.equals("Мельница построена")
                        && duplicateAfterRestore.realms.equals(List.of("realm_river"))
                        && restored.size() == 3 && restoredDeliveries.get() == 0,
                "dedupe window и stable event IDs переживают сохранение и загрузку");

        EventLog legacy = new EventLog();
        legacy.fromJson("{\"format\":\"worldforge-events/1\",\"events\":["
                + "{\"seq\":7,\"time\":70,\"category\":\"people\",\"text\":\"legacy\","
                + "\"realms\":[\"realm_old\"],\"scopes\":[\"character:old\"]}]}");
        check(legacy.all().get(0).eventId.equals("worldforge-event:7")
                        && legacy.readAfter(6, 10).events().size() == 1,
                "legacy v1 saves migrate to deterministic IDs and replay cursors");

        EventLog bounded = new EventLog();
        AtomicInteger boundedDeliveries = new AtomicInteger();
        bounded.addListener(event -> boundedDeliveries.incrementAndGet());
        EventLog.Event oldest = bounded.postOnce("domain:event:0", EventLog.Category.SYSTEM,
                "event 0", List.of(), 0);
        for (int i = 1; i <= EventLog.CAPACITY; i++)
            bounded.post("system", "event " + i, List.of(), i);
        EventLog.ReplayWindow expired = bounded.readAfter(0, 20);
        check(bounded.size() == EventLog.CAPACITY && expired.truncated()
                        && expired.events().get(0).seq == 2,
                "ограниченный журнал явно сообщает потребителю об утраченном префиксе");
        int beforeRetry = boundedDeliveries.get();
        EventLog.Event agedOutRetry = bounded.postOnce("domain:event:0", EventLog.Category.SYSTEM,
                "event 0", List.of(), 0);
        check(agedOutRetry == oldest && boundedDeliveries.get() == beforeRetry
                        && bounded.latestSequence() == EventLog.CAPACITY + 1L,
                "повтор старого ID возвращает исходное событие даже после вытеснения из видимого кольца");

        boolean invalidRejected = false;
        try { bounded.postOnce("bad event id", EventLog.Category.SYSTEM, "invalid", List.of(), 1); }
        catch (IllegalArgumentException expected) { invalidRejected = true; }
        check(invalidRejected, "некорректные event IDs отклоняются до публикации");

        if (failures > 0) throw new AssertionError(failures + " EventLog tests failed");
        System.out.println("EVENT_LOG_STATUS=PASS");
    }
}
