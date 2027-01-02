package dev.worldforge.people.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IronSpellbooksAdapterTest {
    @Test
    void interruptedCastRefundIsBoundedByConfiguredManaMaximum() {
        assertEquals(30.0D, IronSpellbooksAdapter.refundedMana(10.0D, 100.0D, 20));
        assertEquals(100.0D, IronSpellbooksAdapter.refundedMana(95.0D, 100.0D, 20));
        assertEquals(0.0D, IronSpellbooksAdapter.refundedMana(-5.0D, 100.0D, 20));
    }

    @Test
    void committedSpellEffectMustNotRefundReservedMana() {
        assertFalse(IronSpellbooksAdapter.shouldRefundReservedMana(true));
        assertTrue(IronSpellbooksAdapter.shouldRefundReservedMana(false));
    }

    @Test
    void invalidManaStateCannotCreateMana() {
        assertEquals(0.0D, IronSpellbooksAdapter.refundedMana(10.0D, 0.0D, 20));
        assertEquals(0.0D, IronSpellbooksAdapter.refundedMana(Double.NaN, 100.0D, 20));
        assertEquals(10.0D, IronSpellbooksAdapter.refundedMana(10.0D, 100.0D, -20));
    }
}
