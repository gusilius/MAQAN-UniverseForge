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
        FormationRecoverySnapshot saved = FormationRecoverySnapshot.load(persistent.getCompound(KEY));
        Squads.ParticipantFeedback feedback = squad.participantFeedback.get(member);
        boolean stuck = feedback != null && feedback.generation() == squad.orderGeneration()
                && "STUCK".equals(feedback.state());

        if (!stuck) {
            if (saved == null) {
                persistent.remove(KEY);
                return new double[]{baseX, baseZ};
            }
            persistent.remove(KEY);
            return new double[]{saved.baseX(), saved.baseZ()};
        }

        long generation = squad.orderGeneration();
        if (saved != null && saved.matches(generation, baseX, baseZ)) {
            double[] cached = new double[]{saved.detourX(), saved.detourZ()};
            if (FormationSlotAvailability.usable(cached)
                    && FormationRecoveryGeometry.separatedFrom(cached, reserved)
                    && FormationRecoveryGeometry.separatedFrom(cached, List.of(new double[]{baseX, baseZ})))
                return cached;
        }

        List<double[]> occupied = reserved == null ? new ArrayList<>() : new ArrayList<>(reserved);
        // Never let a detour consume the member's own canonical slot.
        occupied.add(new double[]{baseX, baseZ});
        for (double[] candidate : FormationRecoveryGeometry.candidates(baseX, baseZ, yaw)) {
            double[] safe = FormationSlotAvailability.resolve((LevelReader) entity.level(), candidate, occupied);
            if (safe == null) continue;
            if (!FormationRecoveryGeometry.separatedFrom(safe, reserved)
                    || !FormationRecoveryGeometry.separatedFrom(safe, List.of(new double[]{baseX, baseZ})))
                continue;
            FormationRecoverySnapshot next = new FormationRecoverySnapshot(
                    generation, baseX, baseZ, safe[0], safe[1]);
            if (!next.valid()) continue;
            persistent.put(KEY, next.save());
            return new double[]{safe[0], safe[1]};
        }
        return new double[]{baseX, baseZ};
    }

    static List<double[]> occupiedSlots(Entity self, Squads.Squad squad) {
        List<double[]> occupied = new ArrayList<>();
        if (self == null || squad == null) return occupied;
        for (Squads.MemberRef other : TroopsMod.SQUADS.controlledRosterMembers(squad)) {
            String raw = TroopsMod.SQUADS.recipientEntityId(squad, other);
            if (self.getUUID().toString().equals(raw)) continue;
            java.util.UUID id;
            try { id = raw == null || raw.isBlank() ? null : java.util.UUID.fromString(raw); }
            catch (IllegalArgumentException invalid) { id = null; }
            // Formation recovery runs in the per-member command loop. Resolve only
            // participants in this loaded level; TroopsMod.find(UUID) scans dimensions.
            Entity entity = id == null ? null : self.level() instanceof net.minecraft.server.level.ServerLevel level
                    ? level.getEntity(id) : null;
            if (entity != null && entity.isAlive())
                occupied.add(new double[]{entity.getX(), entity.getZ()});
        }
        return occupied;
    }
}
