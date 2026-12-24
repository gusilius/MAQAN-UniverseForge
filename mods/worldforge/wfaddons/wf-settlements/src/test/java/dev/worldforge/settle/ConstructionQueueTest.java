package dev.worldforge.settle;

import org.junit.jupiter.api.Test;

import java.util.List;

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
    void workerDeathTombstoneSurvivesReloadAndCanBeAcknowledgedWithoutRevival() {
        Defs defs = definitions();
        Settlement settlement = new Settlement("death-test", "Тест", defs);
        Worker worker = settlement.addWorker("Погибший строитель");
        Building site = settlement.place("hut", 0, 0);
        settlement.queueBuilder(worker.id, site.uid, false);
        settlement.updateWorker(worker, current -> current.person = "character:dead-worker-uuid");

        assertTrue(settlement.recordWorkerDeathProjectionByPerson("character:dead-worker-uuid", "death:canonical"));
        assertNull(settlement.worker(worker.id));
        assertEquals(1, settlement.workerDeaths.size());
        Settlement restored = Settlement.fromJson(settlement.toJson(), defs);
        assertEquals(1, restored.workerDeaths.size());
        Settlement.WorkerDeath death = restored.workerDeaths.get(0);
        assertEquals(worker.id, death.workerId());
        assertEquals("character:dead-worker-uuid", death.personId());
        assertEquals(site.uid, death.buildingId());
        assertTrue(restored.clearWorkerDeath(worker.id));
        assertTrue(Settlement.fromJson(restored.toJson(), defs).workerDeaths.isEmpty());
        assertTrue(restored.workers.isEmpty(), "acknowledging a death notice must never recreate a resident");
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

}
