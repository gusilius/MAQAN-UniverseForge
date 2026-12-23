package dev.worldforge.settle;

import dev.worldforge.mod.Json;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class ConstructionQueueTest {
    private static Defs definitions() {
        Defs defs = new Defs();
        defs.add("""
                {"resources":{"wood":"Дерево"},"buildings":{
                  "hut":{"name":"Хижина","blueprint":"minecraft:oak_planks","category":"housing","size":[3,3]}
                }}
                """);
        return defs;
    }

    @Test
    void urgentReroutePreservesInterruptedSiteAndQueueAcrossReload() {
        Defs defs = definitions();
        Settlement settlement = new Settlement("queue-test", "Тест", defs);
        Worker worker = settlement.addWorker("Строитель");
        Building first = settlement.place("hut", 0, 0);
        Building second = settlement.place("hut", 10, 0);

        settlement.queueBuilder(worker.id, first.uid, false);
        settlement.queueBuilder(worker.id, second.uid, false);
        assertEquals(first.uid, worker.building);
        assertEquals(List.of(second.uid), List.copyOf(worker.constructionQueue));

        settlement.queueBuilder(worker.id, second.uid, true);
        assertEquals(second.uid, worker.building);
        assertEquals(List.of(first.uid), List.copyOf(worker.constructionQueue));

        Settlement restored = Settlement.fromJson(settlement.toJson(), defs);
        Worker restoredWorker = restored.worker(worker.id);
        assertNotNull(restoredWorker);
        assertEquals(second.uid, restoredWorker.building);
        assertEquals(List.of(first.uid), List.copyOf(restoredWorker.constructionQueue));

        assertTrue(restored.advanceConstructionQueue(worker.id, second.uid));
        assertEquals(first.uid, restoredWorker.building);
        assertTrue(restoredWorker.constructionQueue.isEmpty());
    }

    @Test
    @SuppressWarnings("unchecked")
    void legacyWorkerWithoutConstructionQueueLoadsWithEmptyQueue() {
        Defs defs = definitions();
        Settlement settlement = new Settlement("legacy-queue-test", "Старое сохранение", defs);
        Worker worker = settlement.addWorker("Старый рабочий");
        Map<String, Object> root = (Map<String, Object>) Json.parse(settlement.toJson());
        List<Map<String, Object>> workers = (List<Map<String, Object>>) root.get("workers");
        workers.get(0).remove("construction_queue");

        Settlement restored = Settlement.fromJson(Json.write(root), defs);
        Worker restoredWorker = restored.worker(worker.id);
        assertNotNull(restoredWorker);
        assertTrue(restoredWorker.constructionQueue.isEmpty());
    }
}
