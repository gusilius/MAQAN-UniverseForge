package dev.worldforge.troops.mc;

import dev.worldforge.troops.mc.client.MobCatalogScreen;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;

/** Server-authoritative capability snapshot for one registered EntityType. */
public record MobCompatibilityPacket(String entityType, String movement, String melee,
                                     String ranged, String special, String targetControl,
                                     List<String> adapters) {
    public MobCompatibilityPacket {
        entityType = entityType == null ? "" : entityType;
        movement = safe(movement);
        melee = safe(melee);
        ranged = safe(ranged);
        special = safe(special);
        targetControl = safe(targetControl);
        adapters = adapters == null ? List.of() : List.copyOf(adapters.subList(0, Math.min(24, adapters.size())));
    }

    private static String safe(String value) {
        if (value == null || value.isBlank()) return "не определено";
        return value.length() > 160 ? value.substring(0, 160) : value;
    }

    public static void encode(MobCompatibilityPacket packet, FriendlyByteBuf buffer) {
        buffer.writeUtf(packet.entityType, 128);
        buffer.writeUtf(packet.movement, 160);
        buffer.writeUtf(packet.melee, 160);
        buffer.writeUtf(packet.ranged, 160);
        buffer.writeUtf(packet.special, 160);
        buffer.writeUtf(packet.targetControl, 160);
        buffer.writeVarInt(packet.adapters.size());
        for (String adapter : packet.adapters) buffer.writeUtf(adapter, 256);
    }

    public static MobCompatibilityPacket decode(FriendlyByteBuf buffer) {
        String type = buffer.readUtf(128);
        String movement = buffer.readUtf(160);
        String melee = buffer.readUtf(160);
        String ranged = buffer.readUtf(160);
        String special = buffer.readUtf(160);
        String target = buffer.readUtf(160);
        int count = Math.max(0, Math.min(24, buffer.readVarInt()));
        List<String> adapters = new ArrayList<>(count);
        for (int i = 0; i < count; i++) adapters.add(buffer.readUtf(256));
        return new MobCompatibilityPacket(type, movement, melee, ranged, special, target, adapters);
    }

    public static void handle(MobCompatibilityPacket packet, Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                () -> () -> MobCatalogScreen.acceptCompatibility(packet)));
        context.setPacketHandled(true);
    }
}
