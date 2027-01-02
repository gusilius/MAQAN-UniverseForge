package dev.worldforge.people.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TacticalAbilityPolicyTest {

    @Test
    void onlyPositiveFiniteDamageInterruptsQueuedCombo() {
        assertTrue(TacticalAbilityPolicy.shouldInterruptCombo(0.01F));
        assertTrue(TacticalAbilityPolicy.shouldInterruptCombo(4.0F));
        assertFalse(TacticalAbilityPolicy.shouldInterruptCombo(0.0F));
        assertFalse(TacticalAbilityPolicy.shouldInterruptCombo(-1.0F));
        assertFalse(TacticalAbilityPolicy.shouldInterruptCombo(Float.NaN));
        assertFalse(TacticalAbilityPolicy.shouldInterruptCombo(Float.POSITIVE_INFINITY));
    }

    @Test
    void shieldBlocksOnlyWhenShieldIsAvailableAndThreatComesFromFront() {
        assertTrue(TacticalAbilityPolicy.shouldBlockIncomingHit(1.0D, true, false));
        assertTrue(TacticalAbilityPolicy.shouldBlockIncomingHit(0.5D, true, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(0.49D, true, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(-1.0D, true, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(1.0D, false, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(1.0D, true, true));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(Double.NaN, true, false));
    }

    @Test
    void shieldBlocksOnlyDuringGuardAndOnlyAgainstFrontThreats() {
        assertTrue(TacticalAbilityPolicy.shouldBlockIncomingHit(1.0D, true, true, false));
        assertTrue(TacticalAbilityPolicy.shouldBlockIncomingHit(0.5D, true, true, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(1.0D, true, false, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(1.0D, false, true, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(0.49D, true, true, false));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(1.0D, true, true, true));
        assertFalse(TacticalAbilityPolicy.shouldBlockIncomingHit(Double.NaN, true, true, false));
    }

    @Test
    void parryStunDurationIsBoundedAndNeverNegative() {
        assertEquals(0, TacticalAbilityPolicy.parryStunTicks(-5));
        assertEquals(0, TacticalAbilityPolicy.parryStunTicks(0));
        assertEquals(12, TacticalAbilityPolicy.parryStunTicks(12));
        assertEquals(40, TacticalAbilityPolicy.parryStunTicks(100));
    }

    @Test
    void parryRequiresFreshGuardWindowAndDirectMeleeHit() {
        assertTrue(TacticalAbilityPolicy.shouldParryIncomingHit(1.0D, true, true, true, false));
        assertFalse(TacticalAbilityPolicy.shouldParryIncomingHit(1.0D, true, false, true, false));
        assertFalse(TacticalAbilityPolicy.shouldParryIncomingHit(1.0D, true, true, false, false));
        assertFalse(TacticalAbilityPolicy.shouldParryIncomingHit(0.49D, true, true, true, false));
        assertFalse(TacticalAbilityPolicy.shouldParryIncomingHit(1.0D, false, true, true, false));
        assertFalse(TacticalAbilityPolicy.shouldParryIncomingHit(1.0D, true, true, true, true));
    }

    @Test
    void autonomousNpcMayUseOffensiveAbilitiesWithoutAnRtsOrder() {
        assertTrue(TacticalAbilityPolicy.mayStartOffensiveCast(""));
        assertTrue(TacticalAbilityPolicy.mayStartOffensiveCast(null));
    }

    @Test
    void attackOrdersAllowOffenseAndAllOrdersRespectStances() {
        for (String order : new String[]{"ATTACK", "ATTACK_MOVE", "PATROL"})
            for (TacticalAbilityPolicy.Kind kind : TacticalAbilityPolicy.Kind.values())
                assertTrue(TacticalAbilityPolicy.mayUse(kind, order), order + "/" + kind);
        for (String order : new String[]{"HOLD", "GUARD"})
            assertFalse(TacticalAbilityPolicy.mayUse(TacticalAbilityPolicy.Kind.OFFENSIVE, order));
        for (String order : new String[]{"FOLLOW"})
            assertFalse(TacticalAbilityPolicy.mayUse(TacticalAbilityPolicy.Kind.OFFENSIVE, order));
        for (String order : new String[]{"RETREAT", "MOVE", "STOP", "REFORM"})
            assertFalse(TacticalAbilityPolicy.mayUse(TacticalAbilityPolicy.Kind.OFFENSIVE, order));
    }

    @Test
    void defensiveAbilitiesNeedAThreatButHealingDoesNot() {
        var woundedWithoutThreat = new TacticalAbilityPolicy.Context(
                0.2D, 1.0D, 0, 3, 0.0D, 12.0D, true, false);
        assertFalse(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.DEFENSIVE,
                TacticalAbilityPolicy.Role.MELEE, woundedWithoutThreat, "HOLD"));
        var woundedUnderThreat = new TacticalAbilityPolicy.Context(
                0.2D, 1.0D, 1, 3, 2.0D, 12.0D, true, false);
        assertTrue(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.DEFENSIVE,
                TacticalAbilityPolicy.Role.MELEE, woundedUnderThreat, "HOLD"));
    }

    @Test
    void defensiveAndHealingActionsRemainAvailableDuringHoldGuardFollowAndRetreat() {
        for (String order : new String[]{"HOLD", "GUARD", "FOLLOW", "RETREAT"}) {
            assertTrue(TacticalAbilityPolicy.mayUse(TacticalAbilityPolicy.Kind.HEALING, order), order);
            assertTrue(TacticalAbilityPolicy.mayUse(TacticalAbilityPolicy.Kind.DEFENSIVE, order), order);
        }
    }

    @Test
    void offensiveActionsRequireEnemyValidTargetRangeAndNoFriendlyFire() {
        var safe = new TacticalAbilityPolicy.Context(1.0D, 2, 0, 5.0D, 12.0D, true, false);
        assertTrue(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.OFFENSIVE,
                TacticalAbilityPolicy.Role.MAGE, safe, "ATTACK"));
        var allyInArea = new TacticalAbilityPolicy.Context(1.0D, 2, 2, 5.0D, 12.0D, true, true);
        assertFalse(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.OFFENSIVE,
                TacticalAbilityPolicy.Role.MAGE, allyInArea, "ATTACK"));
        var outOfRange = new TacticalAbilityPolicy.Context(1.0D, 2, 0, 20.0D, 12.0D, true, false);
        assertFalse(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.OFFENSIVE,
                TacticalAbilityPolicy.Role.MAGE, outOfRange, "ATTACK"));
    }

    @Test
    void supportHealingDependsOnHealthAndRole() {
        var injured = new TacticalAbilityPolicy.Context(0.4D, 1, 2, 4.0D, 12.0D, true, false);
        assertTrue(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.HEALING,
                TacticalAbilityPolicy.Role.SUPPORT, injured, "HOLD"));
        assertFalse(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.HEALING,
                TacticalAbilityPolicy.Role.MELEE, injured, "HOLD"));
    }

    @Test
    void healthySupportHealsWoundedAllyBasedOnTargetHealthNotCasterHealth() {
        var woundedAlly = new TacticalAbilityPolicy.Context(
                1.0D, 0.25D, 0, 2, 5.0D, 16.0D, true, false);
        assertTrue(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.HEALING,
                TacticalAbilityPolicy.Role.SUPPORT, woundedAlly, "HOLD"));

        var healthyAlly = new TacticalAbilityPolicy.Context(
                1.0D, 0.95D, 0, 2, 5.0D, 16.0D, true, false);
        assertFalse(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.HEALING,
                TacticalAbilityPolicy.Role.SUPPORT, healthyAlly, "HOLD"));
    }

    @Test
    void healingRequiresAValidSelectedTarget() {
        var noTarget = new TacticalAbilityPolicy.Context(
                0.2D, 0.2D, 0, 0, Double.MAX_VALUE, 16.0D, false, false);
        assertFalse(TacticalAbilityPolicy.shouldUse(TacticalAbilityPolicy.Kind.HEALING,
                TacticalAbilityPolicy.Role.SUPPORT, noTarget, "HOLD"));
    }


    @Test
    void rotatedFrontlineCasualtyGetsHealingPriorityOnlyInsideItsOwnSquad() {
        assertTrue(TacticalAbilityPolicy.prioritizeRotatedPatient(true, true));
        assertFalse(TacticalAbilityPolicy.prioritizeRotatedPatient(true, false));
        assertFalse(TacticalAbilityPolicy.prioritizeRotatedPatient(false, true));
    }


    @Test
    void healerApproachIsSquadBoundShortRangeAndAvoidsActiveThreats() {
        assertTrue(TacticalAbilityPolicy.shouldApproachHealingPatient(9.0D, 6.0D, true, false));
        assertFalse(TacticalAbilityPolicy.shouldApproachHealingPatient(20.0D, 6.0D, true, false));
        assertFalse(TacticalAbilityPolicy.shouldApproachHealingPatient(9.0D, 6.0D, false, false));
        assertFalse(TacticalAbilityPolicy.shouldApproachHealingPatient(9.0D, 6.0D, true, true));
        assertFalse(TacticalAbilityPolicy.shouldApproachHealingPatient(5.0D, 6.0D, true, false));
    }

    @Test
    void emergencyHealerDisplacementRequiresNearbyLiveThreatAndSquadPatient() {
        assertTrue(TacticalAbilityPolicy.shouldDisplaceHealer(4.0D, true, true, true));
        assertFalse(TacticalAbilityPolicy.shouldDisplaceHealer(14.0D, true, true, true));
        assertFalse(TacticalAbilityPolicy.shouldDisplaceHealer(4.0D, false, true, true));
        assertFalse(TacticalAbilityPolicy.shouldDisplaceHealer(4.0D, true, false, true));
        assertFalse(TacticalAbilityPolicy.shouldDisplaceHealer(Double.NaN, true, true, true));
    }

    @Test
    void threatenedHealerPausesOnlyOutOfRangeSameSquadApproach() {
        assertTrue(TacticalAbilityPolicy.shouldPauseHealingApproach(12.0D, 6.0D, true, true));
        assertFalse(TacticalAbilityPolicy.shouldPauseHealingApproach(5.0D, 6.0D, true, true));
        assertFalse(TacticalAbilityPolicy.shouldPauseHealingApproach(12.0D, 6.0D, true, false));
        assertFalse(TacticalAbilityPolicy.shouldPauseHealingApproach(12.0D, 6.0D, false, true));
    }

    @Test
    void healerUsesDetourOnlyWhenReachableAndNotThreatened() {
        assertTrue(TacticalAbilityPolicy.shouldUseHealingDetour(true, false, true));
        assertFalse(TacticalAbilityPolicy.shouldUseHealingDetour(false, false, true));
        assertFalse(TacticalAbilityPolicy.shouldUseHealingDetour(true, true, true));
        assertFalse(TacticalAbilityPolicy.shouldUseHealingDetour(true, false, false));
    }

    @Test
    void healerDoesNotApproachThroughEnemyCorridorOrWhileEngaged() {
        assertFalse(TacticalAbilityPolicy.shouldApproachHealingPatient(9.0D, 6.0D, true, false, true));
        assertFalse(TacticalAbilityPolicy.shouldApproachHealingPatient(9.0D, 6.0D, true, true, false));
        assertTrue(TacticalAbilityPolicy.shouldApproachHealingPatient(9.0D, 6.0D, true, false, false));
    }

    @Test
    void areaAttacksAreRejectedWhenAllyOrCasterIsInsideArea() {
        assertTrue(TacticalAbilityPolicy.areaAttackSafe(0, false));
        assertFalse(TacticalAbilityPolicy.areaAttackSafe(1, false));
        assertFalse(TacticalAbilityPolicy.areaAttackSafe(0, true));
    }

    @Test
    void sharedCombatSelectorPrioritizesSupportAndDefenseBeforeAttacks() {
        var wounded = new TacticalAbilityPolicy.Context(0.4D, 3, 1, 3.0D, 20.0D, true, false);
        assertEquals(TacticalAbilityPolicy.CombatAction.HEAL,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.SUPPORT, wounded,
                        "HOLD", true, true, true, true, true, true));
        assertEquals(TacticalAbilityPolicy.CombatAction.DEFEND,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, wounded,
                        "ATTACK", false, true, true, true, true, true));
    }

    @Test
    void sharedCombatSelectorChoosesSpellAtRangeAndMeleeWhenClose() {
        var distant = new TacticalAbilityPolicy.Context(1.0D, 2, 1, 12.0D, 24.0D, true, false);
        assertEquals(TacticalAbilityPolicy.CombatAction.SPELL,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MAGE, distant,
                        "ATTACK", false, false, false, true, false, true));
        var close = new TacticalAbilityPolicy.Context(1.0D, 1, 1, 2.0D, 24.0D, true, false);
        assertEquals(TacticalAbilityPolicy.CombatAction.MELEE,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, close,
                        "ATTACK", false, false, false, true, false, true));
    }

    @Test
    void retreatDoesNotSelectOffensiveActions() {
        var threatened = new TacticalAbilityPolicy.Context(1.0D, 2, 0, 2.0D, 24.0D, true, false);
        assertEquals(TacticalAbilityPolicy.CombatAction.DODGE,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, threatened,
                        "RETREAT", false, false, true, true, true, true));
    }

    @Test
    void defensiveAndDodgeActionsRequireAnActualNearbyThreat() {
        var noThreat = new TacticalAbilityPolicy.Context(
                0.2D, 0, 0, 3.0D, 12.0D, true, false);
        assertEquals(TacticalAbilityPolicy.CombatAction.HOLD,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, noThreat,
                        "ATTACK", false, true, true, false, false, true));
        assertEquals(TacticalAbilityPolicy.CombatAction.HOLD,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, noThreat,
                        "MOVE", false, false, true, false, false, true));
        assertEquals(TacticalAbilityPolicy.CombatAction.HOLD,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, noThreat,
                        "STOP", false, false, true, false, false, true));
    }

    @Test
    void defensiveAndDodgeActionsRemainAvailableWhenThreatened() {
        var threat = new TacticalAbilityPolicy.Context(
                0.2D, 2, 0, 3.0D, 12.0D, true, false);
        assertEquals(TacticalAbilityPolicy.CombatAction.DEFEND,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, threat,
                        "ATTACK", false, true, true, false, false, true));
        assertEquals(TacticalAbilityPolicy.CombatAction.DODGE,
                TacticalAbilityPolicy.chooseCombatAction(TacticalAbilityPolicy.Role.MELEE, threat,
                        "RETREAT", false, false, true, false, false, true));
    }

    @Test
    void orderMatchingIsCaseInsensitiveAndWhitespaceTolerant() {
        assertTrue(TacticalAbilityPolicy.mayStartOffensiveCast(" attack_move "));
        assertFalse(TacticalAbilityPolicy.mayStartOffensiveCast(" hold "));
    }
}
