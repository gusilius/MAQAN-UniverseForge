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
    
    @Test
    void weaponProfilesRecognizeVanillaAndModdedWeaponFamilies() {
        assertEquals(WeaponCombatProfile.Family.SWORD, WeaponCombatProfile.classify("minecraft:iron_sword"));
        assertEquals(WeaponCombatProfile.Family.AXE, WeaponCombatProfile.classify("minecraft:diamond_axe"));
        assertEquals(WeaponCombatProfile.Family.POLEARM, WeaponCombatProfile.classify("examplemod:war_spear"));
        assertEquals(WeaponCombatProfile.Family.BOW, WeaponCombatProfile.classify("minecraft:bow"));
        assertEquals(WeaponCombatProfile.Family.CROSSBOW, WeaponCombatProfile.classify("minecraft:crossbow"));
        assertEquals(WeaponCombatProfile.Family.TRIDENT, WeaponCombatProfile.classify("minecraft:trident"));
        assertEquals(WeaponCombatProfile.Family.MACE, WeaponCombatProfile.classify("minecraft:mace"));
        assertEquals(WeaponCombatProfile.Family.UNARMED, WeaponCombatProfile.classify(""));
    }

    @Test
    void parryStunDurationScalesByAttackerWeaponFamily() {
        assertEquals(8, TacticalAbilityPolicy.parryStunTicks(
                WeaponCombatProfile.resolve("minecraft:iron_dagger", "", false)));
        assertEquals(12, TacticalAbilityPolicy.parryStunTicks(
                WeaponCombatProfile.resolve("minecraft:iron_sword", "", false)));
        assertEquals(18, TacticalAbilityPolicy.parryStunTicks(
                WeaponCombatProfile.resolve("minecraft:iron_axe", "", false)));
        assertEquals(20, TacticalAbilityPolicy.parryStunTicks(
                WeaponCombatProfile.resolve("example:greatsword", "", false)));
        assertEquals(8, TacticalAbilityPolicy.parryStunTicks(
                WeaponCombatProfile.resolve("minecraft:bow", "", false)));
    }

    @Test
    void weaponProfileTracksShieldAndTwoHandedConstraintsSeparately() {
        var shielded = WeaponCombatProfile.resolve(
                "minecraft:iron_sword", "minecraft:shield", true);
        assertEquals(WeaponCombatProfile.Family.SWORD, shielded.family());
        assertTrue(shielded.shieldEquipped());
        assertFalse(shielded.twoHanded());

        var polearm = WeaponCombatProfile.resolve(
                "examplemod:steel_halberd", "minecraft:shield", true);
        assertEquals(WeaponCombatProfile.Family.POLEARM, polearm.family());
        assertTrue(polearm.twoHanded());
        assertFalse(polearm.shieldEquipped());
    }
}
