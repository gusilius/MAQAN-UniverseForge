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
import java.util.Map;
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
        final double depthScale;
        final double rankSpacing;
        final double frontSpan;
        // One global plan for the complete selected battle group. Per-squad
        // layouts made several selected squads overlap and disagreed with the client ghost.
        private List<double[]> groupPositions;
        private final ServerLevel level;
        private final java.util.Map<Participant, Integer> participantSlots = new java.util.IdentityHashMap<>();
        private final java.util.Map<Squads.Squad, List<Participant>> participantsBySquad = new java.util.IdentityHashMap<>();

        private Context(List<Participant> participants, double centerX, double centerZ,
                        double yaw, Formations.Type type, double spacing, int columns, double depthScale,
                        double rankSpacing, double frontSpan, ServerLevel level) {
            this.participants = List.copyOf(participants);
            this.centerX = centerX;
            this.centerZ = centerZ;
            this.yaw = yaw;
            this.type = type;
            this.spacing = Math.max(1.35D, Math.min(2.15D, spacing));
            this.columns = Math.max(0, Math.min(Squads.MAX_SIZE, columns));
            this.depthScale = Math.max(0.5D, Math.min(3.0D, depthScale));
            this.rankSpacing = Math.max(0.5D, Math.min(8.0D, rankSpacing));
            this.frontSpan = Math.max(0.0D, Math.min(512.0D, frontSpan));
            this.level = level;
            Map<Squads.Squad, List<Participant>> grouped = new java.util.IdentityHashMap<>();
            for (int i = 0; i < this.participants.size(); i++) {
                Participant participant = this.participants.get(i);
                participantSlots.put(participant, i);
                if (participant.squad() != null)
                    grouped.computeIfAbsent(participant.squad(), ignored -> new ArrayList<>()).add(participant);
            }
            grouped.forEach((squad, members) -> participantsBySquad.put(squad, List.copyOf(members)));
        }

        List<Participant> inGroup(Squads.Squad squad) {
            return participantsBySquad.getOrDefault(squad, List.of());
        }

        double[] groupCenter(Squads.Squad squad) {
            return new double[]{centerX, centerZ};
        }

        double[] destinationCenter(Squads.Squad squad) {
            return new double[]{anchorWasExplicit ? explicitX : centerX,
                    anchorWasExplicit ? explicitZ : centerZ};
        }

        int formationSize(Squads.Squad squad) { return Math.max(1, participants.size()); }

        int slot(Participant participant) {
            return participantSlots.getOrDefault(participant, -1);
        }

        List<double[]> positions(Squads.Squad squad) {
            if (groupPositions == null) {
                List<double[]> desired = Formations.place(
                        Formations.slotsWithSpacing(type, participants.size(), spacing, rankSpacing, columns, depthScale, frontSpan),
                        destinationCenter(squad)[0], destinationCenter(squad)[1], yaw);
                List<double[]> resolved = new ArrayList<>(desired.size());
                for (double[] point : desired)
                    resolved.add(FormationSlotAvailability.resolve(level, point, resolved));
                groupPositions = java.util.Collections.unmodifiableList(resolved);
            }
            return groupPositions;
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
            try {
                UUID requested = UUID.fromString(raw);
                entity = requested.equals(player.getUUID())
                        ? player : player.serverLevel().getEntity(requested);
            } catch (RuntimeException invalid) { entity = null; }
            if (entity == null || !seenEntities.add(entity.getUUID())) continue;
            Squads.MemberRef member = null;
            if (entity == player && player.isAlive()) {
                // The controlled player body is a transient formation participant, never a canonical squad member.
                member = new Squads.MemberRef(Squads.MemberKind.PLAYER_BODY, player.getUUID().toString());
            } else if (entity instanceof TroopEntity troop && troop.isAlive() && owner.equals(troop.ownerId())) {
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
        double depthScale = 1.0D;
        double rankSpacing = spacing;
        double frontSpan = 0.0D;
        boolean explicit = packet.queue();
        if (explicit) {
            try {
                String[] orientation = packet.target().split("\\|", -1);
                yaw = Double.parseDouble(orientation[0]);
                if (orientation.length > 1) spacing = Double.parseDouble(orientation[1]);
                if (orientation.length > 2) columns = Integer.parseInt(orientation[2]);
                if (orientation.length > 3) depthScale = Double.parseDouble(orientation[3]);
                if (orientation.length > 4) rankSpacing = Double.parseDouble(orientation[4]);
                if (orientation.length > 5) frontSpan = Double.parseDouble(orientation[5]);
                if (orientation.length > 6) return null;
            } catch (RuntimeException invalid) { return null; }
        }
        if (!Double.isFinite(x) || !Double.isFinite(z) || !Double.isFinite(yaw)
                || !Double.isFinite(spacing) || spacing < 1.35D || spacing > 2.15D
                || !Double.isFinite(depthScale) || depthScale < 0.5D || depthScale > 3.0D
                || !Double.isFinite(rankSpacing) || rankSpacing < 0.5D || rankSpacing > 8.0D
                || !Double.isFinite(frontSpan) || frontSpan < 0.0D || frontSpan > 512.0D
                || columns < 0 || columns > Squads.MAX_SIZE) return null;
        Context context = new Context(selected, x, z, yaw,
                Formations.Type.values()[Math.floorMod(packet.arg(), Formations.Type.values().length)],
                spacing, columns, depthScale, rankSpacing, frontSpan, player.serverLevel());
        context.anchorWasExplicit = explicit;
        context.explicitX = packet.x();
        context.explicitZ = packet.z();
        return context;
    }
}
