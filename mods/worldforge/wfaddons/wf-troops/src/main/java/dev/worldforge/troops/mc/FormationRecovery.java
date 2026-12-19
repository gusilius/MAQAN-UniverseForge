package dev.worldforge.troops.mc;

import dev.worldforge.troops.FormationRecoveryGeometry;
import dev.worldforge.troops.FormationSlotAvailability;
import dev.worldforge.troops.Squads;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelReader;

import java.util.ArrayList;
import java.util.List;

/**
 * Shared, reversible formation detours for the existing typed participant adapters.
 * The canonical slot is persisted separately from the temporary destination.
 */
final class FormationRecovery {
    private static final String KEY = "wf_troops_formation_recovery";

    private FormationRecovery() { }

    static double[] destination(Entity entity, Squads.Squad squad, Squads.MemberRef member,
                                double baseX, double baseZ, double yaw, List<double[]> reserved) {
        if (entity == null || squad == null || member == null
                || !Double.isFinite(baseX) || !Double.isFinite(baseZ) || !Double.isFinite(yaw))
            return new double[]{baseX, baseZ};
        CompoundTag persistent = entity.getPersistentData();
        CompoundTag saved = persistent.getCompound(KEY);
        Squads.ParticipantFeedback feedback = squad.participantFeedback.get(member);
        boolean stuck = feedback != null && feedback.generation() == squad.orderGeneration()
                && "STUCK".equals(feedback.state());

        if (!stuck) {
            if (saved.isEmpty()) return new double[]{baseX, baseZ};
            double restoreX = saved.getDouble("base_x");
            double restoreZ = saved.getDouble("base_z");
            persistent.remove(KEY);
            return new double[]{restoreX, restoreZ};
        }

        long generation = squad.orderGeneration();
        if (!saved.isEmpty() && saved.getLong("generation") == generation
                && Math.abs(saved.getDouble("base_x") - baseX) < 0.01D
                && Math.abs(saved.getDouble("base_z") - baseZ) < 0.01D) {
            double[] cached = new double[]{saved.getDouble("detour_x"), saved.getDouble("detour_z")};
            if (FormationSlotAvailability.usable(cached)) return cached;
        }

        List<double[]> occupied = reserved == null ? new ArrayList<>() : new ArrayList<>(reserved);
        for (double[] candidate : FormationRecoveryGeometry.candidates(baseX, baseZ, yaw)) {
            double[] safe = FormationSlotAvailability.resolve((LevelReader) entity.level(), candidate, occupied);
            if (safe == null) continue;
            CompoundTag next = new CompoundTag();
            next.putLong("generation", generation);
            next.putDouble("base_x", baseX);
            next.putDouble("base_z", baseZ);
            next.putDouble("detour_x", safe[0]);
            next.putDouble("detour_z", safe[1]);
            persistent.put(KEY, next);
            return new double[]{safe[0], safe[1]};
        }
        return new double[]{baseX, baseZ};
    }

    static List<double[]> occupiedSlots(Entity self, Squads.Squad squad) {
        List<double[]> occupied = new ArrayList<>();
        if (self == null || squad == null) return occupied;
        for (Squads.MemberRef other : TroopsMod.SQUADS.controlledRosterMembers(squad)) {
            if (other.equals(new Squads.MemberRef(Squads.MemberKind.TROOP, self.getUUID().toString()))
                    || other.equals(new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, self.getUUID().toString())))
                continue;
            String raw = TroopsMod.SQUADS.recipientEntityId(squad, other);
            java.util.UUID id;
            try { id = raw == null || raw.isBlank() ? null : java.util.UUID.fromString(raw); }
            catch (IllegalArgumentException invalid) { id = null; }
            Entity entity = id == null ? null : TroopsMod.find(id);
            if (entity != null && entity.isAlive() && entity.level() == self.level())
                occupied.add(new double[]{entity.getX(), entity.getZ()});
        }
        return occupied;
    }
}
