package dev.worldforge.troops.mc;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.function.Supplier;

/** Client -> server request; the server alone constructs the probe and inspects adapters. */
public record MobCompatibilityRequestPacket(String entityType) {
    public MobCompatibilityRequestPacket {
        entityType = entityType == null ? "" : entityType;
    }

    public static void encode(MobCompatibilityRequestPacket packet, FriendlyByteBuf buffer) {
        buffer.writeUtf(packet.entityType, 128);
    }

    public static MobCompatibilityRequestPacket decode(FriendlyByteBuf buffer) {
        return new MobCompatibilityRequestPacket(buffer.readUtf(128));
    }

    public static void handle(MobCompatibilityRequestPacket packet,
                              Supplier<NetworkEvent.Context> contextSupplier) {
        NetworkEvent.Context context = contextSupplier.get();
        ServerPlayer player = context.getSender();
        if (player != null && packet != null) context.enqueueWork(() -> {
            ResourceLocation id = ResourceLocation.tryParse(packet.entityType());
            var type = id == null ? null : ForgeRegistries.ENTITY_TYPES.getValue(id);
            MobCompatibilityPacket result;
            if (type == null) {
                result = new MobCompatibilityPacket(packet.entityType(), "неизвестно", "неизвестно",
                        "неизвестно", "неизвестно", "неизвестно", java.util.List.of());
            } else {
                Entity probe = null;
                try {
                    probe = type.create(player.serverLevel());
                    if (probe instanceof Mob mob) {
                        result = ExternalMobController.compatibilitySnapshot(mob);
                    } else {
                        result = new MobCompatibilityPacket(id.toString(), "не поддерживается",
                                "не применимо", "не применимо", "не применимо",
                                "нет Mob/GoalSelector", java.util.List.of());
                    }
                } catch (RuntimeException failure) {
                    result = new MobCompatibilityPacket(id.toString(), "ошибка проверки",
                            "не определено", "не определено", "не определено",
                            failure.getClass().getSimpleName(), java.util.List.of());
                } finally {
                    if (probe != null) probe.discard();
                }
            }
            TroopsMod.NET.send(PacketDistributor.PLAYER.with(() -> player), result);
        });
        context.setPacketHandled(true);
    }
}
