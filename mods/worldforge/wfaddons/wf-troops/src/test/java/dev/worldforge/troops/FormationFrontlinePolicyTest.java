package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FormationFrontlinePolicyTest {
    @Test
    void recognizesRearLineCombatRolesWithoutOptionalModIds() {
        assertTrue(FormationFrontlinePolicy.isRearSupportRole("archer"));
        assertTrue(FormationFrontlinePolicy.isRearSupportRole("spellcaster"));
        assertTrue(FormationFrontlinePolicy.isRearSupportRole("healer"));
        assertFalse(FormationFrontlinePolicy.isRearSupportRole("spearman"));
        assertFalse(FormationFrontlinePolicy.isRearSupportRole("shieldbearer"));
        assertFalse(FormationFrontlinePolicy.isRearSupportRole(null));
    }

    @Test
    void rearLineCannotAdvanceThroughFrontlineButCanCloseWithinItsDepth() {
        // Facing +Z. Rear member is at Z=-3, enemy is at Z=+2: must not advance.
        assertFalse(FormationFrontlinePolicy.mayAdvanceToTarget(
                "archer", 0, 0, 0, 0, -3, 0, 2, 0.75));
        // Enemy remains behind the member's forward boundary: local repositioning is allowed.
        assertTrue(FormationFrontlinePolicy.mayAdvanceToTarget(
                "mage", 0, 0, 0, 0, -3, 1, -2.5, 0.75));
    }

    @Test
    void frontOrientationRotatesWithSquadYaw() {
        // Facing -X at yaw 90: enemy farther forward than the rear member is blocked.
        assertFalse(FormationFrontlinePolicy.mayAdvanceToTarget(
                "crossbowman", 0, 0, 90, 3, 0, -2, 0, 0.75));
    }

    @Test
    void invalidFormationGeometryFailsClosedForRearRoles() {
        assertFalse(FormationFrontlinePolicy.mayAdvanceToTarget(
                "archer", Double.NaN, 0, 0, 0, -2, 0, 2, 0.75));
        assertFalse(FormationFrontlinePolicy.mayAdvanceToTarget(
                "mage", 0, 0, 0, 0, -2, 0, 2, -1));
        // Unknown/frontline roles retain existing combat movement rather than being immobilized.
        assertTrue(FormationFrontlinePolicy.mayAdvanceToTarget(
                "spearman", Double.NaN, 0, 0, 0, 0, 10, 10, 0.75));
    }
    @Test
    void detectsOnlyAlliesInsideTheMemberToTargetMovementCorridor() {
        assertTrue(FormationFrontlinePolicy.allyBlocksAdvance(0, 0, 0, 10, 0.2, 5, 0.75, 0.75));
        assertFalse(FormationFrontlinePolicy.allyBlocksAdvance(0, 0, 0, 10, 2.0, 5, 0.75, 0.75));
        assertFalse(FormationFrontlinePolicy.allyBlocksAdvance(0, 0, 0, 10, 0.1, 10, 0.75, 0.75));
        assertFalse(FormationFrontlinePolicy.allyBlocksAdvance(0, 0, 0, 10, 0.1, 0.2, 0.75, 0.75));
    }

    @Test
    void corridorGeometryRotatesAndRejectsInvalidData() {
        assertTrue(FormationFrontlinePolicy.allyBlocksAdvance(0, 0, -10, 0, -5, 0.2, 0.75, 0.75));
        assertFalse(FormationFrontlinePolicy.allyBlocksAdvance(0, 0, 10, 0, Double.NaN, 5, 0.75, 0.75));
    }
    @Test
    void rangedUnitsSwitchToMeleeAtContactOrWhenTrackedAmmunitionRunsOut() {
        assertTrue(FormationFrontlinePolicy.shouldUseMelee(
                FormationFrontlinePolicy.CombatMode.AUTO, true, 4.0D, 2.0D, false, 0));
        assertTrue(FormationFrontlinePolicy.shouldUseMelee(
                FormationFrontlinePolicy.CombatMode.AUTO, true, 100.0D, 2.0D, true, 0));
        assertFalse(FormationFrontlinePolicy.shouldUseMelee(
                FormationFrontlinePolicy.CombatMode.AUTO, true, 100.0D, 2.0D, true, 5));
        assertTrue(FormationFrontlinePolicy.shouldUseMelee(
                FormationFrontlinePolicy.CombatMode.MELEE, true, 100.0D, 2.0D, true, 5));
        assertFalse(FormationFrontlinePolicy.shouldUseMelee(
                FormationFrontlinePolicy.CombatMode.RANGED, true, 1.0D, 2.0D, true, 0));
    }

    @Test
    void unknownCombatModeSafelyDefaultsToAutomatic() {
        assertEquals(FormationFrontlinePolicy.CombatMode.AUTO,
                FormationFrontlinePolicy.combatMode("unknown"));
        assertEquals(FormationFrontlinePolicy.CombatMode.MELEE,
                FormationFrontlinePolicy.combatMode("melee"));
    }

    @Test
    void woundedFrontlineRotationRequiresConfiguredLowHealth() {
        assertTrue(FormationFrontlinePolicy.shouldRotateOut(0.20D, 0.30D));
        assertFalse(FormationFrontlinePolicy.shouldRotateOut(0.45D, 0.30D));
        assertFalse(FormationFrontlinePolicy.shouldRotateOut(Double.NaN, 0.30D));
    }

    @Test
    void rotationChoosesNearestHealthyReserveBehindTheFront() {
        var reserve = FormationFrontlinePolicy.nearestRearReserve(0.0D, 0.0D, 0.0D, 0.2D,
                java.util.List.of(
                        new FormationFrontlinePolicy.RotationCandidate("front", 0.0D, 1.5D, 1.0D),
                        new FormationFrontlinePolicy.RotationCandidate("far", 0.0D, -5.0D, 1.0D),
                        new FormationFrontlinePolicy.RotationCandidate("near", 0.5D, -2.0D, 0.8D),
                        new FormationFrontlinePolicy.RotationCandidate("wounded", 0.0D, -1.0D, 0.1D)),
                0.55D);
        assertNotNull(reserve);
        assertEquals("near", reserve.id());
    }

    @Test
    void rotationRespectsSquadYawAndDoesNotSelectUnhealthyReserve() {
        var reserve = FormationFrontlinePolicy.nearestRearReserve(90.0D, 0.0D, 0.0D, 0.2D,
                java.util.List.of(
                        new FormationFrontlinePolicy.RotationCandidate("wrong-side", 0.0D, -3.0D, 1.0D),
                        new FormationFrontlinePolicy.RotationCandidate("injured", 2.0D, 0.0D, 0.2D)),
                0.55D);
        assertNull(reserve);
    }

    @Test
    void automaticWoundedRotationRequiresFrontlineReserveAndNoActiveRotation() {
        assertTrue(FormationFrontlinePolicy.shouldAutoRotate(0.20D, 0.30D, true, true, false));
        assertFalse(FormationFrontlinePolicy.shouldAutoRotate(0.20D, 0.30D, true, false, false));
        assertFalse(FormationFrontlinePolicy.shouldAutoRotate(0.20D, 0.30D, true, true, true));
        assertFalse(FormationFrontlinePolicy.shouldAutoRotate(0.20D, 0.30D, false, true, false));
        assertFalse(FormationFrontlinePolicy.shouldAutoRotate(0.50D, 0.30D, true, true, false));
    }

    @Test
    void woundedRetreatModeDefaultsSafelyAndSupportsPlayerOverride() {
        assertEquals(FormationFrontlinePolicy.WoundedRetreatMode.AUTO,
                FormationFrontlinePolicy.woundedRetreatMode(""));
        assertEquals(FormationFrontlinePolicy.WoundedRetreatMode.OFF,
                FormationFrontlinePolicy.woundedRetreatMode("off"));
        assertEquals(FormationFrontlinePolicy.WoundedRetreatMode.MANUAL,
                FormationFrontlinePolicy.woundedRetreatMode("manual"));
    }


    @Test
    void medicalCoverPointStaysBetweenHealerAndHostileAndBoundsTravel() {
        var point = FormationFrontlinePolicy.medicalCoverPoint(0, 0, 0, 10, 3, 0, 2, 4);
        assertNotNull(point);
        assertEquals(0.0D, point.x(), 1.0E-9D);
        // The defender starts 3 blocks sideways from the interception line.
        // A 4-block movement budget therefore reaches sqrt(4^2 - 3^2), not 4 blocks
        // along the line; the interception point must remain on the healer-hostile axis.
        assertEquals(Math.sqrt(7.0D), point.z(), 1.0E-9D);
        assertEquals(0.0D, point.x(), 1.0E-9D);
        assertTrue(Math.hypot(point.x() - 3.0D, point.z()) <= 4.0D + 1.0E-9D);
        assertTrue(point.z() > 0.0D && point.z() < 10.0D);
        assertNull(FormationFrontlinePolicy.medicalCoverPoint(0, 0, 0, 0.2, 0, 0, 2, 4));
        assertNull(FormationFrontlinePolicy.medicalCoverPoint(0, 0, 0, 10, 0, 0, 2, 0));
        assertNull(FormationFrontlinePolicy.medicalCoverPoint(Double.NaN, 0, 0, 10, 0, 0, 2, 4));
    }

    @Test
    void medicalCoverRequiresLiveThreatAndExclusiveHealthySameSquadDefender() {
        assertTrue(FormationFrontlinePolicy.mayMaintainMedicalCover(true, true, true, true, false, false));
        assertFalse(FormationFrontlinePolicy.mayMaintainMedicalCover(false, true, true, true, false, false));
        assertFalse(FormationFrontlinePolicy.mayMaintainMedicalCover(true, false, true, true, false, false));
        assertFalse(FormationFrontlinePolicy.mayMaintainMedicalCover(true, true, false, true, false, false));
        assertFalse(FormationFrontlinePolicy.mayMaintainMedicalCover(true, true, true, false, false, false));
        assertFalse(FormationFrontlinePolicy.mayMaintainMedicalCover(true, true, true, true, true, false));
        assertFalse(FormationFrontlinePolicy.mayMaintainMedicalCover(true, true, true, true, false, true));
    }


    @Test
    void medicalCoverSelectionChoosesNearestLoadedHealthyUnclaimedFrontliner() {
        var selected = FormationFrontlinePolicy.selectMedicalCoverDefender(0, 0, java.util.List.of(
                new FormationFrontlinePolicy.CoverCandidate("rear", 1, 0, 1.0, false, false, false, true, true),
                new FormationFrontlinePolicy.CoverCandidate("claimed", 0.5, 0, 1.0, true, true, false, true, true),
                new FormationFrontlinePolicy.CoverCandidate("busy", 0.25, 0, 1.0, true, false, true, true, true),
                new FormationFrontlinePolicy.CoverCandidate("unloaded", 0.1, 0, 1.0, true, false, false, false, true),
                new FormationFrontlinePolicy.CoverCandidate("near", 2, 0, 0.9, true, false, false, true, true),
                new FormationFrontlinePolicy.CoverCandidate("far", 4, 0, 1.0, true, false, false, true, true)
        ), 0.55, 8.0);
        assertNotNull(selected);
        assertEquals("near", selected.id());
    }

    @Test
    void medicalCoverSelectionFailsClosedForInvalidRangeOrDimension() {
        var wrongDimension = new FormationFrontlinePolicy.CoverCandidate(
                "other-world", 1, 0, 1.0, true, false, false, true, false);
        assertNull(FormationFrontlinePolicy.selectMedicalCoverDefender(
                0, 0, java.util.List.of(wrongDimension), 0.55, 8.0));
        assertNull(FormationFrontlinePolicy.selectMedicalCoverDefender(
                0, 0, java.util.List.of(), 0.55, 0.0));
        assertNull(FormationFrontlinePolicy.selectMedicalCoverDefender(
                Double.NaN, 0, java.util.List.of(), 0.55, 8.0));
    }

}
