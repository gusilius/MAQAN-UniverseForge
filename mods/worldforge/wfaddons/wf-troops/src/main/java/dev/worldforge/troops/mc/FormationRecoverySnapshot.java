package dev.worldforge.troops.mc;

import net.minecraft.nbt.CompoundTag;

/** Immutable persisted identity and coordinates for one temporary formation detour. */
record FormationRecoverySnapshot(long generation, double baseX, double baseZ,
                                 double detourX, double detourZ) {
    private static final String GENERATION = "generation";
    private static final String BASE_X = "base_x";
    private static final String BASE_Z = "base_z";
    private static final String DETOUR_X = "detour_x";
    private static final String DETOUR_Z = "detour_z";

    boolean valid() {
        return Double.isFinite(baseX) && Double.isFinite(baseZ)
                && Double.isFinite(detourX) && Double.isFinite(detourZ);
    }

    boolean matches(long expectedGeneration, double expectedBaseX, double expectedBaseZ) {
        return valid() && generation == expectedGeneration
                && Math.abs(baseX - expectedBaseX) < 0.01D
                && Math.abs(baseZ - expectedBaseZ) < 0.01D;
    }

    CompoundTag save() {
        CompoundTag tag = new CompoundTag();
        tag.putLong(GENERATION, generation);
        tag.putDouble(BASE_X, baseX);
        tag.putDouble(BASE_Z, baseZ);
        tag.putDouble(DETOUR_X, detourX);
        tag.putDouble(DETOUR_Z, detourZ);
        return tag;
    }

    static FormationRecoverySnapshot load(CompoundTag tag) {
        if (tag == null || !tag.contains(GENERATION) || !tag.contains(BASE_X)
                || !tag.contains(BASE_Z) || !tag.contains(DETOUR_X) || !tag.contains(DETOUR_Z))
            return null;
        FormationRecoverySnapshot snapshot = new FormationRecoverySnapshot(
                tag.getLong(GENERATION), tag.getDouble(BASE_X), tag.getDouble(BASE_Z),
                tag.getDouble(DETOUR_X), tag.getDouble(DETOUR_Z));
        return snapshot.valid() ? snapshot : null;
    }
}
