package dev.worldforge.troops.mc;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ExternalMobCombatStunTest {
    @Test
    void stunDurationIsBoundedAndExtendsExistingLease() {
        assertEquals(112L, ExternalMobController.parryStunUntil(100L, 90L, 12));
        assertEquals(150L, ExternalMobController.parryStunUntil(100L, 150L, 12));
        assertEquals(150L, ExternalMobController.parryStunUntil(100L, 150L, -5));
        assertEquals(140L, ExternalMobController.parryStunUntil(100L, 90L, 100));
        assertEquals(100L, ExternalMobController.parryStunUntil(100L, 90L, 0));
    }
}
