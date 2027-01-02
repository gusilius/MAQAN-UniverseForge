package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ArmyStaffLedgerTest {
    @Test
    void staffAppointmentsOperationsAndSharedDossierSurviveReload() {
        ArmyStaffLedger ledger = new ArmyStaffLedger();
        assertTrue(ledger.appoint("world:map:army:7", ArmyStaffLedger.Office.CHIEF_OF_STAFF,
                "character-commander-1", 42));
        assertTrue(ledger.appoint("world:map:army:7", ArmyStaffLedger.Office.QUARTERMASTER,
                "character-quartermaster-1", 42));

        ArmyStaffLedger.Operation operation = ledger.createOperation("op-7", "world:map:army:7",
                "player-owner", ArmyStaffLedger.Objective.DEFEND, 120.5, -80.25, 43);
        assertNotNull(operation);
        assertTrue(operation.assign("squad-alpha", "player-owner", 43));
        assertTrue(operation.addWaypoint(100, -60, "Северный рубеж", 43));
        assertTrue(operation.setMinimumSupplyReadiness(0.72, 43));
        assertTrue(operation.transition(ArmyStaffLedger.Phase.ASSEMBLING, "Сбор соединений", 44, 1.0));
        assertTrue(operation.transition(ArmyStaffLedger.Phase.ADVANCING, "Выход на рубеж", 45, 0.9));

        ArmyStaffLedger.IntelligenceReport report = new ArmyStaffLedger.IntelligenceReport(
                "intel-source-event-91", "realm-own", "realm-rival", ArmyStaffLedger.IntelKind.MILITARY,
                "army_recon", "scout-report-91", "Перемещение противника",
                "Замечено движение войск к северному рубежу.", 0.84, 45, 60, true);
        assertTrue(ledger.publishIntelligence(report));
        assertTrue(ledger.publishIntelligence(report), "replayed source event is an idempotent upsert");

        ArmyStaffLedger restored = new ArmyStaffLedger();
        restored.fromJson(ledger.toJson());

        assertEquals("character-commander-1",
                restored.appointment("world:map:army:7", ArmyStaffLedger.Office.CHIEF_OF_STAFF).characterId());
        assertEquals("character-quartermaster-1",
                restored.appointment("world:map:army:7", ArmyStaffLedger.Office.QUARTERMASTER).characterId());
        List<ArmyStaffLedger.Operation> operations =
                restored.operationsForArmy("world:map:army:7", "player-owner");
        assertEquals(1, operations.size());
        ArmyStaffLedger.Operation restoredOperation = operations.get(0);
        assertEquals(ArmyStaffLedger.Phase.ADVANCING, restoredOperation.phase);
        assertEquals(0.72, restoredOperation.minimumSupplyReadiness, 1.0e-9);
        assertTrue(restoredOperation.squadIds.contains("squad-alpha"));
        assertEquals(1, restoredOperation.waypoints.size());
        assertEquals("Северный рубеж", restoredOperation.waypoints.get(0).note());

        List<ArmyStaffLedger.IntelligenceReport> reports = restored.intelligenceForRealm("realm-own", 50);
        assertEquals(1, reports.size());
        assertEquals("intel-source-event-91", reports.get(0).id());
        assertEquals(0.84, reports.get(0).confidence(), 1.0e-9);
    }

    @Test
    void operationsEnforceOwnerSupplyGateAndTerminalState() {
        ArmyStaffLedger ledger = new ArmyStaffLedger();
        ArmyStaffLedger.Operation operation = ledger.createOperation("op-8", "army-8", "owner-a",
                ArmyStaffLedger.Objective.CAPTURE, 10, 20, 1);
        assertNotNull(operation);
        assertFalse(operation.assign("squad-foreign", "owner-b", 1));
        assertTrue(operation.assign("squad-own", "owner-a", 1));
        assertTrue(operation.transition(ArmyStaffLedger.Phase.ASSEMBLING, "Сбор", 2, 1));
        assertFalse(operation.transition(ArmyStaffLedger.Phase.ADVANCING, "Марш", 3, 0.4));
        assertEquals(ArmyStaffLedger.Phase.RESUPPLYING, operation.phase);
        assertTrue(operation.transition(ArmyStaffLedger.Phase.ADVANCING, "Марш после снабжения", 4, 0.8));
        assertTrue(operation.transition(ArmyStaffLedger.Phase.COMPLETED, "Цель достигнута", 5, 0.8));
        assertFalse(operation.transition(ArmyStaffLedger.Phase.ABORTED, "Повтор", 6, 1));
    }

    @Test
    void invalidSnapshotDoesNotPartiallyReplaceCurrentLedger() {
        ArmyStaffLedger ledger = new ArmyStaffLedger();
        assertTrue(ledger.appoint("army-1", ArmyStaffLedger.Office.ENGINEER, "character-engineer", 1));
        String invalid = "{\"format\":\"wf-army-staff/1\",\"appointments\":[{\"army\":\"army-2\",\"office\":\"NO_SUCH_OFFICE\",\"character\":\"character-x\",\"day\":2}],\"operations\":[],\"intelligence\":[]}";
        assertThrows(IllegalArgumentException.class, () -> ledger.fromJson(invalid));
        assertEquals("character-engineer",
                ledger.appointment("army-1", ArmyStaffLedger.Office.ENGINEER).characterId());
        assertNull(ledger.appointment("army-2", ArmyStaffLedger.Office.ENGINEER));
    }
}
