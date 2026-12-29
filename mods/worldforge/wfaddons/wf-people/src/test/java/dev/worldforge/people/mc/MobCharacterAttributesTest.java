package dev.worldforge.people.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MobCharacterAttributesTest {
    @Test
    void canonicalStatsScaleOriginalMobHealthAndAttackWithoutReplacingBaseValues() {
        assertEquals(1.0D, MobCharacterAttributes.healthMultiplier(10));
        assertEquals(0.5D, MobCharacterAttributes.healthMultiplier(0));
        assertEquals(1.5D, MobCharacterAttributes.healthMultiplier(20));
        assertEquals(1.0D, MobCharacterAttributes.attackMultiplier(10));
        assertEquals(0.5D, MobCharacterAttributes.attackMultiplier(0));
        assertEquals(1.5D, MobCharacterAttributes.attackMultiplier(20));
        assertEquals(0.0D, MobCharacterAttributes.armorBonus(10));
        assertEquals(5.0D, MobCharacterAttributes.armorBonus(20));
        assertEquals(0.0D, MobCharacterAttributes.followRangeBonus(10));
        assertEquals(7.5D, MobCharacterAttributes.followRangeBonus(20));
    }

    @Test
    void outOfRangeStatsAreClampedBeforeApplyingModifiers() {
        assertEquals(0.5D, MobCharacterAttributes.healthMultiplier(-50));
        assertEquals(1.5D, MobCharacterAttributes.healthMultiplier(500));
        assertEquals(0.5D, MobCharacterAttributes.attackMultiplier(-1));
        assertEquals(1.5D, MobCharacterAttributes.attackMultiplier(21));
    }
    @Test
    void builtinAbilityExecutionSupportMatchesConcreteAttributeProjection() {
        for (String id : java.util.List.of("power_strike", "martial_mastery", "iron_skin",
                "shield_training", "swift", "fleet_footed", "vitality", "toughness")) {
            assertTrue(MobCharacterAttributes.supportsBuiltinAbility(id), id);
        }
        assertFalse(MobCharacterAttributes.supportsBuiltinAbility("modded:shadow_blink"));
        assertFalse(MobCharacterAttributes.supportsBuiltinAbility("unknown_ability"));
        assertFalse(MobCharacterAttributes.supportsBuiltinAbility(null));
    }

    @Test
    void abilityProjectionIsDeterministicAndUnknownIdsAreInert() {
        var none = MobCharacterAttributes.abilityModifiers(java.util.List.of());
        assertEquals(0.0D, none.attack());
        assertEquals(0.0D, none.armor());
        assertEquals(0.0D, none.speed());
        assertEquals(0.0D, none.health());

        var configured = MobCharacterAttributes.abilityModifiers(java.util.List.of(
                "power_strike", "iron_skin", "swift", "vitality", "modded:shadow_blink"));
        assertEquals(1.5D, configured.attack());
        assertEquals(2.0D, configured.armor());
        assertEquals(0.05D, configured.speed());
        assertEquals(4.0D, configured.health());

        var unknownOnly = MobCharacterAttributes.abilityModifiers(java.util.List.of("modded:shadow_blink"));
        assertEquals(0.0D, unknownOnly.attack());
        assertEquals(0.0D, unknownOnly.armor());
        assertEquals(0.0D, unknownOnly.speed());
        assertEquals(0.0D, unknownOnly.health());
    }

    @Test
    void assignedExternalAbilityIdsPreferCanonicalFallbackAndRemainBounded() {
        assertEquals(java.util.List.of("irons_spellbooks:firebolt", "example_magic:arcane_blast"),
                ExternalAbilityBridge.assignedIds("", "irons_spellbooks:firebolt,example_magic:arcane_blast"));
        assertEquals(java.util.List.of("irons_spellbooks:firebolt"),
                ExternalAbilityBridge.assignedIds("irons_spellbooks:firebolt", "example_magic:arcane_blast"));
        assertEquals(java.util.List.of(),
                ExternalAbilityBridge.assignedIds("not_a_namespaced_id", ""));
        assertEquals(java.util.List.of("irons_spellbooks:firebolt"),
                ExternalAbilityBridge.assignedIds("irons_spellbooks:firebolt,irons_spellbooks:firebolt", ""));
    }

    @Test
    void epicFightDiagnosticsDistinguishStunFromHumanoidCombat() {
        assertEquals(EpicFightCompatibility.PatchKind.NONE,
                EpicFightCompatibility.classifyHierarchy(java.util.Set.of()));
        assertEquals(EpicFightCompatibility.PatchKind.GLOBAL_STUN_ONLY,
                EpicFightCompatibility.classifyHierarchy(java.util.Set.of(
                        "yesman.epicfight.world.capabilities.entitypatch.GlobalMobPatch")));
        assertEquals(EpicFightCompatibility.PatchKind.MOB_COMBAT,
                EpicFightCompatibility.classifyHierarchy(java.util.Set.of(
                        "yesman.epicfight.world.capabilities.entitypatch.MobPatch")));
        assertEquals(EpicFightCompatibility.PatchKind.HUMANOID_COMBAT,
                EpicFightCompatibility.classifyHierarchy(java.util.Set.of(
                        "yesman.epicfight.world.capabilities.entitypatch.MobPatch",
                        "yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch")));
    }

    @Test
    void epicFightAnimationBridgeRejectsMalformedOrUnboundedIds() {
        assertTrue(EpicFightCompatibility.validAnimationId("epicfight:biped/combat/mob_onehand1"));
        assertTrue(EpicFightCompatibility.validAnimationId("custompack:animations/warrior/attack"));
        assertFalse(EpicFightCompatibility.validAnimationId(""));
        assertFalse(EpicFightCompatibility.validAnimationId("epicfight:../outside"));
        assertFalse(EpicFightCompatibility.validAnimationId("epicfight:animation with spaces"));
        assertFalse(EpicFightCompatibility.validAnimationId("a".repeat(129)));
        assertFalse(EpicFightCompatibility.validAnimationId(null));
    }

    @Test
    void removingLastAbilityProducesAnEmptyModifierProjection() {
        var before = MobCharacterAttributes.abilityModifiers(java.util.List.of("vitality", "power_strike"));
        var after = MobCharacterAttributes.abilityModifiers(java.util.List.of());
        assertEquals(4.0D, before.health());
        assertEquals(1.5D, before.attack());
        assertEquals(0.0D, after.health());
        assertEquals(0.0D, after.attack());
    }

}
