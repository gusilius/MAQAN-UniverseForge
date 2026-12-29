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

}

