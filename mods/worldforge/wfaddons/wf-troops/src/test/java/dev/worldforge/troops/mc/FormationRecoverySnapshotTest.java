package dev.worldforge.troops.mc;

import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FormationRecoverySnapshotTest {
    @Test
    void roundTripsGenerationCanonicalSlotAndDetour() {
        FormationRecoverySnapshot original = new FormationRecoverySnapshot(42L, 10.5D, -8.5D, 12.7D, -8.5D);
        FormationRecoverySnapshot restored = FormationRecoverySnapshot.load(original.save());

        assertNotNull(restored);
        assertEquals(original, restored);
        assertTrue(restored.matches(42L, 10.5D, -8.5D));
        assertFalse(restored.matches(43L, 10.5D, -8.5D));
        assertFalse(restored.matches(42L, 11.5D, -8.5D));
    }

    @Test
    void rejectsMissingAndNonFiniteSnapshots() {
        assertNull(FormationRecoverySnapshot.load(null));
        assertNull(FormationRecoverySnapshot.load(new CompoundTag()));
        CompoundTag malformed = new CompoundTag();
        malformed.putLong("generation", 1L);
        malformed.putDouble("base_x", Double.NaN);
        malformed.putDouble("base_z", 0.0D);
        malformed.putDouble("detour_x", 2.0D);
        malformed.putDouble("detour_z", 0.0D);
        assertNull(FormationRecoverySnapshot.load(malformed));
    }

    @Test
    void serializedSnapshotIsIndependentFromLaterMutation() {
        FormationRecoverySnapshot snapshot = new FormationRecoverySnapshot(7L, 1.0D, 2.0D, 3.0D, 4.0D);
        CompoundTag saved = snapshot.save();
        saved.putDouble("detour_x", 999.0D);
        FormationRecoverySnapshot loaded = FormationRecoverySnapshot.load(snapshot.save());
        assertNotNull(loaded);
        assertEquals(3.0D, loaded.detourX());
    }
}
