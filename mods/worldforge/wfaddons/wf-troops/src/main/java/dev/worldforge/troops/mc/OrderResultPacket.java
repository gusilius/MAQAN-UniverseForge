package dev.worldforge.troops.mc;

import dev.worldforge.troops.mc.client.CommandMode;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Server -> client terminal receipt; destinations are confirmed by durable server execution, not client previews. */
public record OrderResultPacket(String requestId, boolean accepted, String message,
                                int action, int kind, int arg, List<String> ids,
                                double x, double y, double z, String target, boolean queue) {
    private static final int MAX_IDS = 200;
    private static final int MAX_TEXT = 512;
    private static final int MAX_TARGET = 32768;

    public OrderResultPacket {
        requestId = requestId == null ? "" : requestId;
        message = message == null ? "" : message;
        ids = ids == null ? List.of() : List.copyOf(ids.subList(0, Math.min(ids.size(), MAX_IDS)));
        target = target == null ? "" : target;
    }

    public static void encode(OrderResultPacket packet, FriendlyByteBuf buffer) {
        buffer.writeUtf(packet.requestId, 36);
        buffer.writeBoolean(packet.accepted);
        buffer.writeUtf(packet.message, MAX_TEXT);
        buffer.writeVarInt(packet.action);
        buffer.writeVarInt(packet.kind);
        buffer.writeVarInt(packet.arg);
        buffer.writeVarInt(packet.ids.size());
        for (String id : packet.ids) buffer.writeUtf(id, 40);
        buffer.writeDouble(packet.x);
        buffer.writeDouble(packet.y);
        buffer.writeDouble(packet.z);
        buffer.writeUtf(packet.target, MAX_TARGET);
        buffer.writeBoolean(packet.queue);
    }

    public static OrderResultPacket decode(FriendlyByteBuf buffer) {
        String requestId = buffer.readUtf(36);
        boolean accepted = buffer.readBoolean();
        String message = buffer.readUtf(MAX_TEXT);
        int action = buffer.readVarInt();
        int kind = buffer.readVarInt();
        int arg = buffer.readVarInt();
        int count = Math.min(buffer.readVarInt(), MAX_IDS);
        List<String> ids = new ArrayList<>(count);
        for (int i = 0; i < count; i++) ids.add(buffer.readUtf(40));
        double x = buffer.readDouble(), y = buffer.readDouble(), z = buffer.readDouble();
        String target = buffer.readUtf(MAX_TARGET);
        boolean queue = buffer.readBoolean();
        return new OrderResultPacket(requestId, accepted, message, action, kind, arg,
                ids, x, y, z, target, queue);
    }

    public static void handle(OrderResultPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> CommandMode.handleOrderResult(packet)));
        context.setPacketHandled(true);
    }
}
