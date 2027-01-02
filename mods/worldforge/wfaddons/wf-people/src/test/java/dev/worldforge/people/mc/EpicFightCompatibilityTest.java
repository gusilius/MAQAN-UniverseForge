package dev.worldforge.people.mc;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class EpicFightCompatibilityTest {
    @Test
    void humanoidPatchIsDistinguishedFromGlobalStunPatch() {
        assertEquals(EpicFightCompatibility.PatchKind.HUMANOID_COMBAT,
                EpicFightCompatibility.classifyHierarchy(Set.of(
                        "yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch",
                        "yesman.epicfight.world.capabilities.entitypatch.MobPatch",
                        "yesman.epicfight.world.capabilities.entitypatch.GlobalMobPatch")));
        assertEquals(EpicFightCompatibility.PatchKind.GLOBAL_STUN_ONLY,
                EpicFightCompatibility.classifyHierarchy(Set.of(
                        "yesman.epicfight.world.capabilities.entitypatch.GlobalMobPatch")));
    }

    @Test
    void unknownAndMissingPatchTypesAreNotTreatedAsHumanoidCombat() {
        assertEquals(EpicFightCompatibility.PatchKind.NONE,
                EpicFightCompatibility.classifyHierarchy(Set.of()));
        assertEquals(EpicFightCompatibility.PatchKind.OTHER,
                EpicFightCompatibility.classifyHierarchy(Set.of("thirdparty.CustomPatch")));
        assertFalse(EpicFightCompatibility.validAnimationId("not-a-namespaced-id"));
        assertFalse(EpicFightCompatibility.validAnimationId("epicfight:../unsafe"));
        assertTrue(EpicFightCompatibility.validAnimationId("epicfight:biped/combat/mob_onehand1"));
    }
}
