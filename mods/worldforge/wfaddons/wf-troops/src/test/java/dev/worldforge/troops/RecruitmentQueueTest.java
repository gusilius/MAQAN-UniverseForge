package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class RecruitmentQueueTest {
    private static RecruitmentQueue.Order order(String id, String candidate, String instructor) {
        return new RecruitmentQueue.Order(id, "barracks-1", "owner-1", "spearman",
                candidate, instructor, Map.of("food", 4, "iron", 2), 3, 0, 100,
                RecruitmentQueue.Phase.RESERVED);
    }

    @Test
    void reservesOneCanonicalCandidateAcrossActiveOrdersAndAllowsReplay() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String candidate = UUID.randomUUID().toString();
        assertTrue(queue.enqueue(order(UUID.randomUUID().toString(), candidate, UUID.randomUUID().toString())));
        assertTrue(queue.candidateReserved(candidate));
        assertThrows(IllegalStateException.class,
                () -> queue.enqueue(order(UUID.randomUUID().toString(), candidate, UUID.randomUUID().toString())));
    }

    @Test
    void persistsProgressAndTerminalReceiptsAcrossRestart() {
        RecruitmentQueue first = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        first.enqueue(order(id, UUID.randomUUID().toString(), UUID.randomUUID().toString()));
        assertTrue(first.begin(id));
        assertTrue(first.advance(id, 45));
        assertTrue(first.advance(id, 80));
        assertEquals(RecruitmentQueue.Phase.READY, first.get(id).phase());

        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(first.toJson());
        assertEquals(100, restored.get(id).progressTicks());
        String entityId = UUID.randomUUID().toString();
        assertTrue(restored.stageSpawn(id, entityId, "minecraft:overworld", 120, 64, -35));
        assertFalse(restored.cancel(id));
        RecruitmentQueue replay = new RecruitmentQueue();
        replay.fromJson(restored.toJson());
        assertEquals(entityId, replay.spawnEntityId(id));
        assertEquals(new RecruitmentQueue.SpawnLocation("minecraft:overworld", 120, 64, -35),
                replay.spawnLocation(id));
        assertFalse(replay.stageSpawn(id, UUID.randomUUID().toString(),
                "minecraft:overworld", 120, 64, -35));
        assertFalse(replay.stageSpawn(id, entityId, "minecraft:the_nether", 120, 64, -35));
        assertTrue(replay.completeSpawn(id, entityId));
        assertFalse(replay.completeSpawn(id, entityId));
        assertEquals(RecruitmentQueue.Phase.COMMITTED, replay.get(id).phase());
        RecruitmentQueue committedReload = new RecruitmentQueue();
        committedReload.fromJson(replay.toJson());
        assertEquals(RecruitmentQueue.Phase.COMMITTED, committedReload.get(id).phase());
        assertEquals(replay.spawnLocation(id), committedReload.spawnLocation(id));
    }

    @Test
    void stagedRecruitmentPersistsRealmAndStrategicArmyContext() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        queue.enqueue(order(id, UUID.randomUUID().toString(), UUID.randomUUID().toString()));
        queue.begin(id);
        queue.advance(id, 100);
        String entityId = UUID.randomUUID().toString();
        var world = dev.worldforge.mod.identity.WorldId.parse("00000000-0000-0000-0000-000000000001");
        var army = new ArmyRef(world, "test-map", 17);
        assertTrue(queue.stageSpawn(id, entityId, "minecraft:overworld", 10, 70, -4,
                "realm:test", army));

        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(queue.toJson());
        assertEquals(new RecruitmentQueue.SpawnContext("realm:test", world.toString(), "test-map", 17),
                restored.spawnContext(id));
        assertFalse(restored.stageSpawn(id, entityId, "minecraft:overworld", 10, 70, -4,
                "another-realm", army));
        assertFalse(restored.stageSpawn(id, entityId, "minecraft:overworld", 10, 70, -4,
                "realm:test", new ArmyRef(world, "other-map", 17)));
    }

    @Test
    void deathAndCancellationReleaseCandidateWithoutDeletingHistory() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        String candidate = UUID.randomUUID().toString();
        queue.enqueue(order(id, candidate, UUID.randomUUID().toString()));
        assertEquals(1, queue.cancelForDeadCandidate(candidate));
        assertFalse(queue.candidateReserved(candidate));
        assertEquals(RecruitmentQueue.Phase.REFUND_PENDING, queue.get(id).phase());
        assertFalse(queue.cancel(id), "dead candidate refund must remain owned by the refund outbox");
        assertTrue(queue.completeRefund(id));
        assertFalse(queue.candidateReserved(candidate));
        assertEquals(RecruitmentQueue.Phase.CANCELLED, queue.get(id).phase());
    }

    @Test
    void pendingPaymentCannotBeCancelledOrReleasedOnCandidateDeath() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        String candidate = UUID.randomUUID().toString();
        var pending = new RecruitmentQueue.Order(id, "barracks-1", "owner-1", "spearman",
                candidate, UUID.randomUUID().toString(), Map.of("food", 4), 0, 0, 100,
                RecruitmentQueue.Phase.PAYMENT_PENDING);
        assertTrue(queue.enqueue(pending));
        assertFalse(queue.cancel(id));
        assertEquals(0, queue.cancelForDeadCandidate(candidate));
        assertEquals(RecruitmentQueue.Phase.PAYMENT_PENDING, queue.get(id).phase());
        assertTrue(queue.candidateReserved(candidate));

        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(queue.toJson());
        assertEquals(RecruitmentQueue.Phase.PAYMENT_PENDING, restored.get(id).phase());
        assertTrue(restored.candidateReserved(candidate));
    }

    @Test
    void deadInstructorBlocksTrainingUntilReplacementIsAssigned() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        String instructor = UUID.randomUUID().toString();
        queue.enqueue(order(id, UUID.randomUUID().toString(), instructor));
        assertTrue(queue.begin(id));
        assertEquals(1, queue.blockForDeadInstructor(instructor));
        assertEquals(RecruitmentQueue.Phase.BLOCKED_INSTRUCTOR, queue.get(id).phase());
        assertTrue(queue.replaceInstructor(id, UUID.randomUUID().toString()));
        assertEquals(RecruitmentQueue.Phase.TRAINING, queue.get(id).phase());
    }

    @Test
    void unavailableInstructorBlocksReservedOrderWithoutBlockingOtherOrders() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String instructor = UUID.randomUUID().toString();
        String reservedId = UUID.randomUUID().toString();
        String trainingId = UUID.randomUUID().toString();
        queue.enqueue(order(reservedId, UUID.randomUUID().toString(), instructor));
        queue.enqueue(order(trainingId, UUID.randomUUID().toString(), instructor));
        assertTrue(queue.begin(trainingId));

        assertTrue(queue.blockOrderForUnavailableInstructor(reservedId));
        assertTrue(queue.blockOrderForUnavailableInstructor(trainingId));
        assertFalse(queue.blockOrderForUnavailableInstructor(reservedId));
        assertEquals(RecruitmentQueue.Phase.BLOCKED_INSTRUCTOR, queue.get(reservedId).phase());
        assertEquals(RecruitmentQueue.Phase.BLOCKED_INSTRUCTOR, queue.get(trainingId).phase());

        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(queue.toJson());
        assertEquals(RecruitmentQueue.Phase.BLOCKED_INSTRUCTOR, restored.get(reservedId).phase());
        assertEquals(RecruitmentQueue.Phase.BLOCKED_INSTRUCTOR, restored.get(trainingId).phase());
    }

    @Test
    void candidateCannotBeTheirOwnInstructor() {
        String same = UUID.randomUUID().toString();
        assertThrows(IllegalArgumentException.class, () -> order(UUID.randomUUID().toString(), same, same));
    }

    @Test
    void rejectsDuplicateActiveCandidatesOnRestore() {
        RecruitmentQueue first = new RecruitmentQueue();
        String candidate = UUID.randomUUID().toString();
        first.enqueue(order(UUID.randomUUID().toString(), candidate, UUID.randomUUID().toString()));
        first.enqueue(order(UUID.randomUUID().toString(), UUID.randomUUID().toString(), UUID.randomUUID().toString()));
        String corrupt = first.toJson().replace("\"candidate\":\"" + first.orders().get(1).candidateCharacterId() + "\"",
                "\"candidate\":\"" + candidate + "\"");
        assertThrows(IllegalArgumentException.class, () -> new RecruitmentQueue().fromJson(corrupt));
    }
    @Test
    void entityProductionUsesSameDurableQueueWithoutFabricatingCandidate() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        String instructor = UUID.randomUUID().toString();
        var order = RecruitmentQueue.Order.entityProduction(id, "stable-3", "owner-1",
                "camel_rider", "example:camel", "camel_rider_profile", instructor,
                Map.of("food", 8, "leather", 3), 2, 2400,
                RecruitmentQueue.Phase.PAYMENT_PENDING);
        assertTrue(queue.enqueue(order));
        assertFalse(queue.candidateReserved(instructor));
        assertFalse(queue.candidateReserved(""));
        assertEquals(RecruitmentQueue.ProductKind.ENTITY_TYPE, queue.get(id).productKind());

        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(queue.toJson());
        var recovered = restored.get(id);
        assertEquals(RecruitmentQueue.ProductKind.ENTITY_TYPE, recovered.productKind());
        assertEquals("example:camel", recovered.entityTypeId());
        assertEquals("camel_rider_profile", recovered.productionProfileId());
        assertEquals("", recovered.candidateCharacterId());
        assertEquals(instructor, recovered.instructorCharacterId());
        assertEquals(Map.of("food", 8, "leather", 3), recovered.reservedResources());
        assertEquals(RecruitmentQueue.Phase.PAYMENT_PENDING, recovered.phase());
    }

    @Test
    void entityProductionRejectsInvalidEntityTypeAndCannotClaimResident() {
        String id = UUID.randomUUID().toString();
        String instructor = UUID.randomUUID().toString();
        assertThrows(IllegalArgumentException.class, () -> RecruitmentQueue.Order.entityProduction(
                id, "stable-1", "owner", "camel", "not-a-resource", "camel_profile",
                instructor, Map.of("food", 1), 0, 100, RecruitmentQueue.Phase.RESERVED));
        assertThrows(IllegalArgumentException.class, () -> new RecruitmentQueue.Order(
                id, "stable-1", "owner", "camel", UUID.randomUUID().toString(), instructor,
                Map.of("food", 1), 0, 0, 100, RecruitmentQueue.Phase.RESERVED,
                RecruitmentQueue.ProductKind.ENTITY_TYPE, "example:camel", "camel_profile"));
    }

    @Test
    void entityProductionCommitReceiptSurvivesAnotherRestartAndCannotBeReplayedTwice() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        String instructor = UUID.randomUUID().toString();
        var order = RecruitmentQueue.Order.entityProduction(id, "colony-2.9", "owner-2",
                "new_guard", "minecraft:iron_golem", "new_guard", instructor,
                Map.of("iron", 8, "food", 4), 0, 900, RecruitmentQueue.Phase.RESERVED);
        assertTrue(queue.enqueue(order));
        assertTrue(queue.begin(id));
        assertTrue(queue.advance(id, 900));
        String physicalUuid = UUID.nameUUIDFromBytes(
                ("wf-entity-production:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        assertTrue(queue.stageSpawn(id, physicalUuid, "minecraft:overworld", 4, 70, 8, "realm:test", null));
        assertTrue(queue.completeSpawn(id, physicalUuid));

        RecruitmentQueue afterRestart = new RecruitmentQueue();
        afterRestart.fromJson(queue.toJson());
        assertEquals(RecruitmentQueue.Phase.COMMITTED, afterRestart.get(id).phase());
        assertEquals(physicalUuid, afterRestart.spawnEntityId(id));
        assertFalse(afterRestart.stageSpawn(id, physicalUuid, "minecraft:overworld", 4, 70, 8, "realm:test", null));
        assertFalse(afterRestart.completeSpawn(id, physicalUuid));
        assertEquals(1, afterRestart.orders().size());
    }

    @Test
    void profileRemainsLockedUntilCancelledEntityOrderRefundIsDurable() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        var order = RecruitmentQueue.Order.entityProduction(id, "stable-8", "owner-8",
                "horse_cavalry", "minecraft:horse", "horse_cavalry", UUID.randomUUID().toString(),
                Map.of("food", 4, "leather", 2), 0, 100, RecruitmentQueue.Phase.RESERVED);
        assertTrue(queue.enqueue(order));
        assertTrue(queue.hasActiveEntityProductOrders("horse_cavalry"));
        assertTrue(queue.cancel(id));
        assertTrue(queue.hasActiveEntityProductOrders("horse_cavalry"),
                "refund pending must keep the profile locked");
        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(queue.toJson());
        assertTrue(restored.hasActiveEntityProductOrders("horse_cavalry"));
        assertTrue(restored.completeRefund(id));
        assertFalse(restored.hasActiveEntityProductOrders("horse_cavalry"));
    }

    @Test
    void profileCannotBeMutatedWhileEntityOrderIsActiveButCanAfterCommit() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        String instructor = UUID.randomUUID().toString();
        var order = RecruitmentQueue.Order.entityProduction(id, "stable-7", "owner-7",
                "horse_cavalry", "minecraft:horse", "horse_cavalry", instructor,
                Map.of("food", 4, "leather", 2), 0, 20, RecruitmentQueue.Phase.RESERVED);
        assertTrue(queue.enqueue(order));
        assertTrue(queue.hasActiveEntityProductOrders("horse_cavalry"));
        assertFalse(queue.hasActiveEntityProductOrders("camel_cavalry"));
        assertTrue(queue.begin(id));
        assertTrue(queue.advance(id, 20));
        String physicalUuid = UUID.nameUUIDFromBytes(
                ("wf-entity-production:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        assertTrue(queue.stageSpawn(id, physicalUuid, "minecraft:overworld", 0, 64, 0, "", null));
        assertTrue(queue.completeSpawn(id, physicalUuid));
        assertFalse(queue.hasActiveEntityProductOrders("horse_cavalry"));
    }

    @Test
    void entityProductionCancellationUsesRefundOutboxAndPersistsAcrossRestart() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        var order = RecruitmentQueue.Order.entityProduction(id, "colony-3.2", "owner-3",
                "new_worker", "minecraft:allay", "new_worker", UUID.randomUUID().toString(),
                Map.of("food", 5, "gold", 2), 0, 500, RecruitmentQueue.Phase.RESERVED);
        assertTrue(queue.enqueue(order));
        assertTrue(queue.begin(id));
        assertTrue(queue.advance(id, 100));
        assertTrue(queue.cancel(id));
        assertEquals(RecruitmentQueue.Phase.REFUND_PENDING, queue.get(id).phase());

        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(queue.toJson());
        assertEquals(RecruitmentQueue.ProductKind.ENTITY_TYPE, restored.get(id).productKind());
        assertEquals(Map.of("food", 5, "gold", 2), restored.get(id).reservedResources());
        assertTrue(restored.completeRefund(id));
        assertEquals(RecruitmentQueue.Phase.CANCELLED, restored.get(id).phase());
        assertFalse(restored.cancel(id));
    }

    @Test
    void legacyQueueSnapshotsRestoreAsResidentRecruitment() {
        String candidate = UUID.randomUUID().toString();
        String instructor = UUID.randomUUID().toString();
        String id = UUID.randomUUID().toString();
        String legacy = String.format("""
                {"format":"wf-recruitment-queue/4","orders":[{"id":"%s","building":"barracks-1",
                "owner":"owner-1","unit":"spearman","candidate":"%s","instructor":"%s",
                "resources":{"food":2},"gold":0,"progress":0,"required":100,"phase":"RESERVED"}],
                "spawn_entity_ids":{},"spawn_locations":{},"spawn_contexts":{}}
                """, id, candidate, instructor);
        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(legacy);
        assertEquals(RecruitmentQueue.ProductKind.RESIDENT_TROOP, restored.get(id).productKind());
        assertEquals(candidate, restored.get(id).candidateCharacterId());
        assertTrue(restored.candidateReserved(candidate));
    }

    @Test
    void entityProductionPersistsSpawnReceiptAndResumesWithReplacementSpecialist() {
        RecruitmentQueue queue = new RecruitmentQueue();
        String id = UUID.randomUUID().toString();
        String oldInstructor = UUID.randomUUID().toString();
        String newInstructor = UUID.randomUUID().toString();
        var order = RecruitmentQueue.Order.entityProduction(id, "colony-1.17", "owner-1",
                "camel_cavalry", "minecraft:camel", "camel_cavalry", oldInstructor,
                Map.of("food", 6, "leather", 3), 0, 3600, RecruitmentQueue.Phase.RESERVED);
        assertTrue(queue.enqueue(order));
        assertTrue(queue.begin(id));
        assertTrue(queue.advance(id, 1200));
        assertTrue(queue.blockOrderForUnavailableInstructor(id));
        assertTrue(queue.replaceInstructor(id, newInstructor));
        assertEquals(RecruitmentQueue.Phase.TRAINING, queue.get(id).phase());
        assertEquals(1200, queue.get(id).progressTicks());
        assertEquals(newInstructor, queue.get(id).instructorCharacterId());

        assertTrue(queue.advance(id, 2400));
        assertEquals(RecruitmentQueue.Phase.READY, queue.get(id).phase());
        String physicalUuid = UUID.nameUUIDFromBytes(
                ("wf-entity-production:" + id).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
        assertTrue(queue.stageSpawn(id, physicalUuid, "minecraft:overworld", 22, 68, -13,
                "realm:desert", null));

        RecruitmentQueue restored = new RecruitmentQueue();
        restored.fromJson(queue.toJson());
        assertEquals(physicalUuid, restored.spawnEntityId(id));
        assertEquals(new RecruitmentQueue.SpawnLocation("minecraft:overworld", 22, 68, -13),
                restored.spawnLocation(id));
        assertEquals("realm:desert", restored.spawnContext(id).realm());
        assertEquals(RecruitmentQueue.ProductKind.ENTITY_TYPE, restored.get(id).productKind());
        assertFalse(restored.stageSpawn(id, UUID.randomUUID().toString(),
                "minecraft:overworld", 22, 68, -13, "realm:desert", null));
        assertTrue(restored.completeSpawn(id, physicalUuid));
        assertEquals(RecruitmentQueue.Phase.COMMITTED, restored.get(id).phase());
    }


}
