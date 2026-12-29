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
    void attackOrdersMayUseOffensiveAbilities() {
        for (String order : new String[]{"ATTACK", "ATTACK_MOVE", "PATROL"}) {
            assertTrue(TacticalAbilityPolicy.mayStartOffensiveCast(order), order);
            assertTrue(TacticalAbilityPolicy.mayContinueOffensiveCast(order), order);
        }
    }

    @Test
    void nonAttackOrdersBlockAndInterruptOffensiveAbilities() {
        for (String order : new String[]{"MOVE", "HOLD", "GUARD", "FOLLOW", "RETREAT", "STOP", "REFORM"}) {
            assertFalse(TacticalAbilityPolicy.mayStartOffensiveCast(order), order);
            assertFalse(TacticalAbilityPolicy.mayContinueOffensiveCast(order), order);
        }
    }

    @Test
    void orderMatchingIsCaseInsensitiveAndWhitespaceTolerant() {
        assertTrue(TacticalAbilityPolicy.mayStartOffensiveCast(" attack_move "));
        assertFalse(TacticalAbilityPolicy.mayStartOffensiveCast(" hold "));
    }
}
