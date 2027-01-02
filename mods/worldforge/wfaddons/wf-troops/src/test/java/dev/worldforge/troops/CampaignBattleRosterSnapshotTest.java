package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class CampaignBattleRosterSnapshotTest {
    private static final String WORLD = "00000000-0000-0000-0000-000000000001";
    private static final String REALM = "realm-a";
    private static final String DIM = "minecraft:overworld";

    private static MilitaryMusterLedger.Operation operation(String opId, String entityId,
                                                              MilitaryMusterLedger.Phase phase) {
        String squadId = "squad-" + opId;
        return new MilitaryMusterLedger.Operation(opId, WORLD, "map-a", 7, REALM, "owner-a",
                Map.of("levy", -10), List.of(),
                List.of(new MilitaryMusterLedger.SquadPlan(squadId, "Infantry", "owner-a",
                        REALM, 0, 0, List.of(entityId))),
                List.of(new MilitaryMusterLedger.Spawn(entityId, "levy_spear", "levy",
                        squadId, DIM, 10, 64, 10, 0, UUID.nameUUIDFromBytes(
                        ("character:" + entityId).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString())), phase);
    }

    private static CampaignBattleRosterSnapshot.PhysicalBody deployed() {
        return new CampaignBattleRosterSnapshot.PhysicalBody(
                CampaignBattleRosterSnapshot.BodyState.DEPLOYED, DIM, 10, 64, "levy_spear", REALM, 7);
    }

    private static CampaignBattleRosterSnapshot.Snapshot build(
            Collection<MilitaryMusterLedger.Operation> operations,
            Map<String, CampaignBattleRosterSnapshot.PhysicalBody> states) {
        return CampaignBattleRosterSnapshot.build(WORLD, "map-a", 7, REALM,
                Map.of("levy", 30), Map.of("levy", "levy_spear"), operations, states);
    }

    @Test
    void reserveOnlyArmyWithNoMusterHistoryProducesEmptyPhysicalProjection() {
        var result = build(List.of(), Map.of());
        assertTrue(result.projection().participants().isEmpty());
        assertTrue(result.participants().isEmpty());
        assertEquals(Map.of("levy", 30), result.projection().strategicReserve());
        assertTrue(result.projection().deployedByStrategicType().isEmpty());
    }

    @Test
    void physicalBodyWithoutMusterHistoryIsRejected() {
        assertThrows(IllegalStateException.class, () -> build(List.of(),
                Map.of("00000000-0000-0000-0000-000000000031", deployed())));
    }

    @Test
    void acceptsCommittedMusterAndKeepsStrategicReserveSeparate() {
        var result = build(List.of(operation("00000000-0000-0000-0000-000000000011",
                        "00000000-0000-0000-0000-000000000021", MilitaryMusterLedger.Phase.COMMITTED)),
                Map.of("00000000-0000-0000-0000-000000000021", deployed()));
        assertEquals(Map.of("levy", 30), result.projection().strategicReserve());
        assertEquals(Map.of("levy", 10), result.projection().deployedByStrategicType());
        assertEquals(Map.of("levy", 40), result.projection().combinedRoster());
        assertEquals(1, result.participants().size());
    }

    @Test
    void rejectsPendingMusterButKeepsExplicitlyUnloadedCommittedBodyAsVirtualParticipant() {
        var pending = operation("00000000-0000-0000-0000-000000000012",
                "00000000-0000-0000-0000-000000000022", MilitaryMusterLedger.Phase.ENTITIES_SPAWNED);
        assertThrows(IllegalStateException.class, () -> build(List.of(pending),
                Map.of("00000000-0000-0000-0000-000000000022", deployed())));
        var committed = operation("00000000-0000-0000-0000-000000000013",
                "00000000-0000-0000-0000-000000000023", MilitaryMusterLedger.Phase.COMMITTED);
        assertThrows(IllegalStateException.class, () -> build(List.of(committed), Map.of()));
        var unresolved = new CampaignBattleRosterSnapshot.PhysicalBody(
                CampaignBattleRosterSnapshot.BodyState.UNRESOLVED, "", 0, 0, "", REALM, 7);
        var result = build(List.of(committed),
                Map.of("00000000-0000-0000-0000-000000000023", unresolved));
        assertTrue(result.projection().participants().isEmpty());
        assertTrue(result.participants().isEmpty());
        assertEquals(1, result.virtualParticipants().size());
        var virtual = result.virtualParticipants().get(0);
        assertEquals("00000000-0000-0000-0000-000000000023", virtual.entityId());
        assertEquals(Muster.SCALE, virtual.strategicCount());
        assertFalse(virtual.reserveBacked());
    }

    @Test
    void rejectsDuplicatePhysicalUuidAcrossReceiptsAndWrongDimensionOrArmy() {
        String entity = "00000000-0000-0000-0000-000000000024";
        var first = operation("00000000-0000-0000-0000-000000000014", entity,
                MilitaryMusterLedger.Phase.COMMITTED);
        var second = operation("00000000-0000-0000-0000-000000000015", entity,
                MilitaryMusterLedger.Phase.COMMITTED);
        assertThrows(IllegalStateException.class, () -> build(List.of(first, second), Map.of(entity, deployed())));
        var wrongDimension = new CampaignBattleRosterSnapshot.PhysicalBody(
                CampaignBattleRosterSnapshot.BodyState.DEPLOYED, "minecraft:the_nether",
                10, 64, "levy_spear", REALM, 7);
        assertThrows(IllegalStateException.class, () -> build(List.of(first), Map.of(entity, wrongDimension)));
        var wrongArmy = new CampaignBattleRosterSnapshot.PhysicalBody(
                CampaignBattleRosterSnapshot.BodyState.DEPLOYED, DIM, 10, 64, "levy_spear", REALM, 8);
        assertThrows(IllegalStateException.class, () -> build(List.of(first), Map.of(entity, wrongArmy)));
    }

    @Test
    void durableDeathReceiptClosesMissingBodyWithoutTreatingChunkUnloadAsDeath() {
        String entity = "00000000-0000-0000-0000-000000000027";
        String character = "00000000-0000-0000-0000-000000000028";
        var op = new MilitaryMusterLedger.Operation(
                "00000000-0000-0000-0000-000000000018", WORLD, "map-a", 7, REALM, "owner-a",
                Map.of("levy", -10), List.of(),
                List.of(new MilitaryMusterLedger.SquadPlan("squad-death", "Infantry", "owner-a",
                        REALM, 0, 0, List.of(entity))),
                List.of(new MilitaryMusterLedger.Spawn(entity, "levy_spear", "levy",
                        "squad-death", DIM, 10, 64, 10, 0, character)),
                MilitaryMusterLedger.Phase.COMMITTED);
        var receipt = new MilitaryDeathLedger.Pending(character, entity, 42, "mob");
        var result = CampaignBattleRosterSnapshot.build(WORLD, "map-a", 7, REALM,
                Map.of("levy", 30), Map.of("levy", "levy_spear"),
                List.of(op), Map.of(), List.of(receipt));
        assertTrue(result.projection().participants().isEmpty());
        assertTrue(result.participants().isEmpty());
    }

    @Test
    void missingBodyWithoutTerminalDeathReceiptStillFailsClosed() {
        String entity = "00000000-0000-0000-0000-000000000029";
        String character = "00000000-0000-0000-0000-000000000030";
        var op = new MilitaryMusterLedger.Operation(
                "00000000-0000-0000-0000-000000000019", WORLD, "map-a", 7, REALM, "owner-a",
                Map.of("levy", -10), List.of(),
                List.of(new MilitaryMusterLedger.SquadPlan("squad-unloaded", "Infantry", "owner-a",
                        REALM, 0, 0, List.of(entity))),
                List.of(new MilitaryMusterLedger.Spawn(entity, "levy_spear", "levy",
                        "squad-unloaded", DIM, 10, 64, 10, 0, character)),
                MilitaryMusterLedger.Phase.COMMITTED);
        assertThrows(IllegalStateException.class, () -> CampaignBattleRosterSnapshot.build(
                WORLD, "map-a", 7, REALM, Map.of("levy", 30),
                Map.of("levy", "levy_spear"), List.of(op), Map.of(), List.of()));
    }

    @Test
    void durableReturnReceiptIsRequiredAndExcludesReturnedBody() {
        String entity = "00000000-0000-0000-0000-000000000041";
        var op = operation("00000000-0000-0000-0000-000000000042", entity,
                MilitaryMusterLedger.Phase.COMMITTED);
        var returned = new CampaignBattleRosterSnapshot.PhysicalBody(
                CampaignBattleRosterSnapshot.BodyState.RETURNED, "", 0, 0, "", REALM, 7);
        assertThrows(IllegalStateException.class, () -> build(List.of(op), Map.of(entity, returned)));
        var result = CampaignBattleRosterSnapshot.build(WORLD, "map-a", 7, REALM,
                Map.of("levy", 30), Map.of("levy", "levy_spear"), List.of(op),
                Map.of(entity, returned), List.of(), Set.of(entity));
        assertTrue(result.projection().participants().isEmpty());
        assertEquals(Map.of("levy", 30), result.projection().strategicReserve());
    }

    @Test
    void explicitDeathAndReturnReceiptsAreNotCountedAsDeployedBodies() {
        String deadId = "00000000-0000-0000-0000-000000000025";
        var deadOperation = operation("00000000-0000-0000-0000-000000000016", deadId,
                MilitaryMusterLedger.Phase.COMMITTED);
        var dead = new CampaignBattleRosterSnapshot.PhysicalBody(
                CampaignBattleRosterSnapshot.BodyState.DEAD, "", 0, 0, "", REALM, 7);
        assertThrows(IllegalStateException.class, () -> build(List.of(deadOperation), Map.of(deadId, dead)));

        String returnedId = "00000000-0000-0000-0000-000000000026";
        var returnedOperation = operation("00000000-0000-0000-0000-000000000017", returnedId,
                MilitaryMusterLedger.Phase.COMMITTED);
        var returned = new CampaignBattleRosterSnapshot.PhysicalBody(
                CampaignBattleRosterSnapshot.BodyState.RETURNED, "", 0, 0, "", REALM, 7);
        assertThrows(IllegalStateException.class, () -> build(List.of(returnedOperation), Map.of(returnedId, returned)));
    }
}
