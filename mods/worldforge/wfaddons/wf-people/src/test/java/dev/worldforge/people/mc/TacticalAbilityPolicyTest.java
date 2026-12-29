package dev.worldforge.people.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TacticalAbilityPolicyTest {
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
    void areaAttacksAreRejectedWhenAllyOrCasterIsInsideArea() {
        assertTrue(TacticalAbilityPolicy.areaAttackSafe(0, false));
        assertFalse(TacticalAbilityPolicy.areaAttackSafe(1, false));
        assertFalse(TacticalAbilityPolicy.areaAttackSafe(0, true));
    }

    @Test
    void orderMatchingIsCaseInsensitiveAndWhitespaceTolerant() {
        assertTrue(TacticalAbilityPolicy.mayStartOffensiveCast(" attack_move "));
        assertFalse(TacticalAbilityPolicy.mayStartOffensiveCast(" hold "));
    }
}
