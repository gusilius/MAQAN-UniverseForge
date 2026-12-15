package dev.worldforge.people.mc;

import dev.worldforge.mod.WorldForgeMod;
import dev.worldforge.people.CharacterProfileSnapshot;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.PacketDistributor;
import net.minecraftforge.network.simple.SimpleChannel;

import java.util.UUID;
import java.util.function.Supplier;

/** Server-authoritative profile request/response over Forge's existing mod networking layer. */
public final class CharacterProfileNet {
    private static final String PROTOCOL = "1";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.fromNamespaceAndPath(WorldForgeMod.MOD_ID, "character_profile"),
            () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);
    private static boolean registered;

    private CharacterProfileNet() { }

    public static synchronized void register() {
        if (registered) return;
        CHANNEL.registerMessage(0, Request.class, Request::encode, Request::decode, Request::handle);
        CHANNEL.registerMessage(1, Response.class, Response::encode, Response::decode, Response::handle);
        registered = true;
    }

    public static void request(UUID entityUuid) {
        if (entityUuid != null && registered) CHANNEL.sendToServer(new Request(entityUuid, ""));
    }

    public static void requestGlobal(String globalId) {
        if (globalId != null && !globalId.isBlank() && registered)
            CHANNEL.sendToServer(new Request(null, globalId));
    }

    public static void send(ServerPlayer player, CharacterProfileSnapshot snapshot) {
        if (player != null && snapshot != null && registered)
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new Response(snapshot.toPayload()));
    }

    /** Push a changed canonical profile to every client currently tracking this original entity. */
    public static void broadcast(Entity entity, CharacterProfileSnapshot snapshot) {
        if (entity != null && snapshot != null && registered)
            CHANNEL.send(PacketDistributor.TRACKING_ENTITY_AND_SELF.with(() -> entity),
                    new Response(snapshot.toPayload()));
    }

    private record Request(UUID entityUuid, String globalId) {
        static void encode(Request message, FriendlyByteBuf buffer) {
            buffer.writeBoolean(message.entityUuid != null);
            if (message.entityUuid != null) buffer.writeUUID(message.entityUuid);
            buffer.writeUtf(message.globalId == null ? "" : message.globalId, 192);
        }
        static Request decode(FriendlyByteBuf buffer) {
            UUID uuid = buffer.readBoolean() ? buffer.readUUID() : null;
            return new Request(uuid, buffer.readUtf(192));
        }
        static void handle(Request message, Supplier<NetworkEvent.Context> supplier) {
            NetworkEvent.Context context = supplier.get();
            ServerPlayer sender = context.getSender();
            context.enqueueWork(() -> {
                if (sender != null) {
                    if (message.entityUuid != null) PeopleMod.sendCharacterProfile(sender, message.entityUuid);
                    else PeopleMod.sendCharacterProfile(sender, message.globalId);
                }
            });
            context.setPacketHandled(true);
        }
    }

    private record Response(String payload) {
        static void encode(Response message, FriendlyByteBuf buffer) {
            buffer.writeUtf(message.payload, 64_000);
        }
        static Response decode(FriendlyByteBuf buffer) { return new Response(buffer.readUtf(64_000)); }
        static void handle(Response message, Supplier<NetworkEvent.Context> supplier) {
            NetworkEvent.Context context = supplier.get();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> dev.worldforge.people.mc.client.ClientProfileCache.accept(message.payload)));
            context.setPacketHandled(true);
        }
    }
}
