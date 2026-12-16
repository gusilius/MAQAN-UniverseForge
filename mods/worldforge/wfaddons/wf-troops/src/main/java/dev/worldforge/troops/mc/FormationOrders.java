package dev.worldforge.troops.mc;

import dev.worldforge.troops.Formations;
import dev.worldforge.troops.FormationSlotAvailability;
import dev.worldforge.troops.Squads;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.entity.Entity;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * One formation snapshot shared by soldiers, Characters and settlement workers.
 * It resolves ownership and canonical roster slots once per command; adapters only
 * translate the resulting world positions into their native movement APIs.
 */
final class FormationOrders {
    private FormationOrders() {}

    record Participant(Entity entity, Squads.MemberRef member, Squads.Squad squad) {}

    static final class Context {
        final List<Participant> participants;
        final double centerX;
        final double centerZ;
        final double yaw;
        final Formations.Type type;
        final double spacing;
        final int columns;
        // Formation geometry is immutable for one server command. Cache once per
        // squad so processing N participants is O(N), not O(N²) slot regeneration.
        private final java.util.Map<Squads.Squad, List<double[]>> positionCache =
                new java.util.IdentityHashMap<>();
        private final ServerLevel level;

        private Context(List<Participant> participants, double centerX, double centerZ,
                        double yaw, Formations.Type type, double spacing, int columns, ServerLevel level) {
            this.participants = List.copyOf(participants);
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.yaw = yaw;
            this.type = type;
            this.spacing = Math.max(1.35D, Math.min(2.15D, spacing));
            this.columns = Math.max(0, Math.min(512, columns));
            this.level = level;
        }

        List<Participant> inGroup(Squads.Squad squad) {
            return participants.stream().filter(p -> p.squad() == squad).toList();
        }

        double[] groupCenter(Squads.Squad squad) {
            List<Participant> group = inGroup(squad);
            if (group.isEmpty()) return new double[]{centerX, centerZ};
            double x = 0, z = 0;
            for (Participant p : group) { x += p.entity().getX(); z += p.entity().getZ(); }
            return new double[]{x / group.size(), z / group.size()};
        }

        double[] destinationCenter(Squads.Squad squad) {
            double[] group = groupCenter(squad);
            if (participants.isEmpty()) return new double[]{centerX, centerZ};
            if (anchorWasExplicit) return new double[]{
                    explicitX + group[0] - centerX, explicitZ + group[1] - centerZ};
            return group;
        }

        int formationSize(Squads.Squad squad) {
            if (squad == null) return Math.max(1, inGroup(null).size());
            int highestReservedSlot = squad.formationSlots.values().stream()
                    .filter(java.util.Objects::nonNull).mapToInt(Integer::intValue)
                    .filter(slot -> slot >= 0 && slot < Squads.MAX_SIZE).max().orElse(-1);
            return Math.max(1, Math.max(squad.roster.size(), highestReservedSlot + 1));
        }

        int slot(Participant participant) {
            if (participant.squad() == null)
                return inGroup(null).indexOf(participant);
            // Temporary overlays copy the entire canonical slot map, including
            // unselected members. Keep the original index so a marquee order never
            // compacts or reshuffles the permanent formation.
            return TroopsMod.SQUADS.formationSlot(
                    participant.squad().id, participant.member());
        }

        List<double[]> positions(Squads.Squad squad) {
            return positionCache.computeIfAbsent(squad, key -> {
                double[] center = destinationCenter(key);
                List<double[]> desired = Formations.place(
                        Formations.slots(type, formationSize(key), spacing, columns),
                        center[0], center[1], yaw);
                List<double[]> resolved = new ArrayList<>(desired.size());
                for (double[] point : desired) {
                    double[] usable = findUsablePosition(point, resolved);
                    // Keep the canonical slot index even if the world is temporarily
                    // blocked. Adapters skip this participant without compacting later slots.
                    resolved.add(usable);
                }
                return java.util.Collections.unmodifiableList(resolved);
            });
        }

        private double[] findUsablePosition(double[] desired, List<double[]> reserved) {
            return FormationSlotAvailability.resolve(level, desired, reserved);
        }

        private boolean anchorWasExplicit;
        private double explicitX;
        private double explicitZ;
    }

    static Context collect(ServerPlayer player, OrderPacket packet) {
        List<Participant> selected = new ArrayList<>();
        java.util.Set<UUID> seenEntities = new java.util.HashSet<>();
        String owner = player.getUUID().toString();
        for (String raw : packet.ids()) {
            Entity entity;
            try { entity = player.serverLevel().getEntity(UUID.fromString(raw)); }
            catch (RuntimeException invalid) { entity = null; }
            if (entity == null || !seenEntities.add(entity.getUUID())) continue;
            Squads.MemberRef member = null;
            if (entity instanceof TroopEntity troop && troop.isAlive() && owner.equals(troop.ownerId())) {
                member = new Squads.MemberRef(Squads.MemberKind.TROOP, troop.getUUID().toString());
            } else {
                member = NpcBodyOrders.memberRef(player, entity);
                if (member == null) member = ExternalMobController.memberRef(player, entity);
                if (member == null && net.minecraftforge.fml.ModList.get().isLoaded("wf_settle"))
                    member = WorkerControl.memberRef(player, entity);
            }
            if (member == null) continue;
            Squads.Squad squad = member.kind() == Squads.MemberKind.TROOP
                    ? TroopsMod.SQUADS.squadOf(member.id())
                    : TroopsMod.SQUADS.memberSquadOf(member);
            if (squad != null) TroopsMod.SQUADS.normalizeFormationSlots(squad.id);
            selected.add(new Participant(entity, member, squad));
        }
        if (selected.isEmpty()) return null;

        double x = 0, z = 0;
        for (Participant participant : selected) {
            x += participant.entity().getX();
            z += participant.entity().getZ();
        }
        x /= selected.size();
        z /= selected.size();

        double yaw = selected.get(0).entity().getYRot();
        double spacing = 1.7D;
        int columns = 0;
        boolean explicit = packet.queue();
        if (explicit) {
            try {
                String[] orientation = packet.target().split("\\|", -1);
                yaw = Double.parseDouble(orientation[0]);
                if (orientation.length > 1) spacing = Double.parseDouble(orientation[1]);
                if (orientation.length > 2) columns = Integer.parseInt(orientation[2]);
                if (orientation.length > 3) return null;
            } catch (RuntimeException invalid) { return null; }
        }
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(yaw)
                || !Double.isFinite(spacing) || spacing < 1.35D || spacing > 2.15D
                || columns < 0 || columns > Squads.MAX_SIZE) return null;
        Context context = new Context(selected, x, z, yaw,
                Formations.Type.values()[Math.floorMod(packet.arg(), Formations.Type.values().length)],
                spacing, columns, player.serverLevel());
        context.anchorWasExplicit = explicit;
        context.explicitX = packet.x();
        context.explicitZ = packet.z();
        return context;
    }
}
