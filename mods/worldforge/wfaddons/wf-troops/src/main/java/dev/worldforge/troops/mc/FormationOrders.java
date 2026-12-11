package dev.worldforge.troops.mc;

import dev.worldforge.troops.Formations;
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
        // Formation geometry is immutable for one server command. Cache once per
        // squad so processing N participants is O(N), not O(N²) slot regeneration.
        private final java.util.Map<Squads.Squad, List<double[]>> positionCache =
                new java.util.IdentityHashMap<>();
        private final ServerLevel level;

        private Context(List<Participant> participants, double centerX, double centerZ,
                        double yaw, Formations.Type type, ServerLevel level) {
            this.participants = List.copyOf(participants);
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.yaw = yaw;
            this.type = type;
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
                        Formations.slots(type, formationSize(key), 1.6D),
                        center[0], center[1], yaw);
                List<double[]> resolved = new ArrayList<>(desired.size());
                for (double[] point : desired) {
                    double[] usable = findUsablePosition(point, resolved);
                    // Keep the canonical slot index even if the world is temporarily
                    // blocked; a null point is rejected by the command adapter rather
                    // than compacting later participants into earlier slots.
                    resolved.add(usable);
                }
                return java.util.Collections.unmodifiableList(resolved);
            });
        }

        private double[] findUsablePosition(double[] desired, List<double[]> reserved) {
            if (desired == null || desired.length < 2) return null;
            int baseX = net.minecraft.util.Mth.floor(desired[0]);
            int baseZ = net.minecraft.util.Mth.floor(desired[1]);
            // Search only loaded chunks and a bounded radius. Never force-load terrain
            // while issuing a formation order.
            for (int radius = 0; radius <= 4; radius++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    for (int dx = -radius; dx <= radius; dx++) {
                        if (Math.max(Math.abs(dx), Math.abs(dz)) != radius) continue;
                        int x = baseX + dx, z = baseZ + dz;
                        BlockPos probe = new BlockPos(x, level.getMinBuildHeight() + 1, z);
                        if (!level.hasChunkAt(probe)) continue;
                        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                        if (y <= level.getMinBuildHeight() || y >= level.getMaxBuildHeight() - 2) continue;
                        BlockPos feet = new BlockPos(x, y, z), floor = feet.below();
                        if (!level.getBlockState(floor).isFaceSturdy(level, floor, Direction.UP)
                                || !level.getBlockState(feet).getCollisionShape(level, feet).isEmpty()
                                || !level.getBlockState(feet.above()).getCollisionShape(level, feet.above()).isEmpty())
                            continue;
                        boolean overlaps = false;
                        for (double[] other : reserved) {
                            if (other == null) continue;
                            double ox = other[0] - (x + 0.5D), oz = other[1] - (z + 0.5D);
                            if (ox * ox + oz * oz < 1.0D) { overlaps = true; break; }
                        }
                        if (!overlaps) return new double[]{x + 0.5D, z + 0.5D};
                    }
                }
            }
            // Preserve the original slot as a last resort. The command's existing
            // authoritative validation will reject the order if this position is unsafe;
            // never return null because downstream adapters address positions by slot.
            return new double[]{desired[0], desired[1]};
        }

        private boolean anchorWasExplicit;
        private double explicitX;
        private double explicitZ;
    }

    static Context collect(ServerPlayer player, OrderPacket packet) {
        List<Participant> selected = new ArrayList<>();
        String owner = player.getUUID().toString();
        for (String raw : packet.ids()) {
            Entity entity;
            try { entity = player.serverLevel().getEntity(UUID.fromString(raw)); }
            catch (RuntimeException invalid) { entity = null; }
            if (entity == null) continue;
            Squads.MemberRef member = null;
            if (entity instanceof TroopEntity troop && troop.isAlive() && owner.equals(troop.ownerId())) {
                member = new Squads.MemberRef(Squads.MemberKind.TROOP, troop.getUUID().toString());
            } else {
                member = NpcBodyOrders.memberRef(player, entity);
                if (member == null && net.minecraftforge.fml.ModList.get().isLoaded("wf_settle"))
                    member = WorkerControl.memberRef(player, entity);
            }
            if (member == null) continue;
            Squads.Squad squad = member.kind() == Squads.MemberKind.TROOP
                    ? TroopsMod.SQUADS.squadOf(member.id())
                    : TroopsMod.SQUADS.memberSquadOf(member);
            if (squad != null) for (Squads.MemberRef rosterMember : squad.roster)
                TroopsMod.SQUADS.ensureFormationSlot(squad.id, rosterMember);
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
        boolean explicit = packet.queue();
        if (explicit) {
            try { yaw = Double.parseDouble(packet.target()); }
            catch (RuntimeException invalid) { return null; }
        }
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(yaw)) return null;
        Context context = new Context(selected, x, z, yaw,
                Formations.Type.values()[Math.floorMod(packet.arg(), Formations.Type.values().length)],
                player.serverLevel());
        context.anchorWasExplicit = explicit;
        context.explicitX = packet.x();
        context.explicitZ = packet.z();
        return context;
    }
}
