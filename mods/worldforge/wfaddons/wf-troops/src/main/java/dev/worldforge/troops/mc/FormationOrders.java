package dev.worldforge.troops.mc;

import dev.worldforge.troops.Formations;
import dev.worldforge.troops.Squads;
import net.minecraft.server.level.ServerPlayer;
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

        private Context(List<Participant> participants, double centerX, double centerZ,
                        double yaw, Formations.Type type) {
            this.participants = List.copyOf(participants);
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.yaw = yaw;
            this.type = type;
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
            int canonical = TroopsMod.SQUADS.ensureFormationSlot(
                    participant.squad().id, participant.member());
            if (canonical < 0) return -1;
            // A marquee/temporary selection has its own compact execution geometry,
            // but keeps each selected member's canonical slot identity and order.
            if (participant.squad().transientSelection) {
                List<Participant> selected = inGroup(participant.squad());
                List<Integer> canonicalSlots = selected.stream()
                        .map(p -> TroopsMod.SQUADS.ensureFormationSlot(
                                participant.squad().id, p.member()))
                        .sorted().toList();
                return canonicalSlots.indexOf(canonical);
            }
            return canonical;
        }

        List<double[]> positions(Squads.Squad squad) {
            double[] center = destinationCenter(squad);
            return Formations.place(Formations.slots(type, formationSize(squad), 1.6D),
                    center[0], center[1], yaw);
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
                Formations.Type.values()[Math.floorMod(packet.arg(), Formations.Type.values().length)]);
        context.anchorWasExplicit = explicit;
        context.explicitX = packet.x();
        context.explicitZ = packet.z();
        return context;
    }
}
