package dev.worldforge.people.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CombatDoctrineTest {
    @Test
    void authoredRoleAliasesResolveToMaqanRolesWithoutOptionalMods() {
        assertEquals(TacticalAbilityPolicy.Role.MELEE, CombatDoctrine.parseRole("shield"));
        assertEquals(TacticalAbilityPolicy.Role.MELEE, CombatDoctrine.parseRole("spearman"));
        assertEquals(TacticalAbilityPolicy.Role.RANGED, CombatDoctrine.parseRole("crossbowman"));
        assertEquals(TacticalAbilityPolicy.Role.CAVALRY, CombatDoctrine.parseRole("horseman"));
        assertEquals(TacticalAbilityPolicy.Role.SUPPORT, CombatDoctrine.parseRole("healer"));
        assertEquals(TacticalAbilityPolicy.Role.MAGE, CombatDoctrine.parseRole("spellcaster"));
        assertEquals(TacticalAbilityPolicy.Role.SIEGE, CombatDoctrine.parseRole("artillery"));
    }

    @Test
    void missingOrUnknownRoleUsesSafeGenericDoctrine() {
        assertEquals(TacticalAbilityPolicy.Role.UNKNOWN, CombatDoctrine.parseRole(null));
        assertEquals(TacticalAbilityPolicy.Role.UNKNOWN, CombatDoctrine.parseRole(""));
        assertEquals(TacticalAbilityPolicy.Role.UNKNOWN, CombatDoctrine.parseRole("unregistered_role"));
    }

    @Test
    void roleEngagementRadiusHasAUsefulFallbackWithoutAnEntity() {
        assertEquals(8.0D, CombatDoctrine.formationEngagementRadius(null));
    }
}
