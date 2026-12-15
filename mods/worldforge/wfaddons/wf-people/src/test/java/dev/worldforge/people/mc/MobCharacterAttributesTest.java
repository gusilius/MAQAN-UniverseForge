package dev.worldforge.people.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class MobCharacterAttributesTest {
    @Test
    void canonicalStatsProduceBoundedAdditiveCombatBonuses() {
        assertEquals(0.0D, MobCharacterAttributes.healthBonus(10));
        assertEquals(-5.0D, MobCharacterAttributes.healthBonus(0));
        assertEquals(5.0D, MobCharacterAttributes.healthBonus(20));
        assertEquals(0.0D, MobCharacterAttributes.armorBonus(10));
        assertEquals(5.0D, MobCharacterAttributes.armorBonus(20));
        assertEquals(0.0D, MobCharacterAttributes.attackBonus(10));
        assertEquals(0.4D, MobCharacterAttributes.attackBonus(20));
        assertEquals(0.0D, MobCharacterAttributes.followRangeBonus(10));
        assertEquals(7.5D, MobCharacterAttributes.followRangeBonus(20));
    }

    @Test
    void outOfRangeStatsAreClampedBeforeApplyingModifiers() {
        assertEquals(-5.0D, MobCharacterAttributes.healthBonus(-50));
        assertEquals(5.0D, MobCharacterAttributes.healthBonus(500));
        assertEquals(-0.4D, MobCharacterAttributes.attackBonus(-1));
        assertEquals(0.4D, MobCharacterAttributes.attackBonus(21));
    }
}
