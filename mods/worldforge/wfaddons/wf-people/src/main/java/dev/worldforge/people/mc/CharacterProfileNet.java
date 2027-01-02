package dev.worldforge.people.mc;

import dev.worldforge.mod.WorldForgeMod;
import dev.worldforge.people.CharacterProfileSnapshot;
import dev.worldforge.people.mc.client.NpcTemplateClientCache;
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

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/** Server-authoritative character profile and NPC-template synchronization. */
public final class CharacterProfileNet {
    private static final String PROTOCOL = "3";
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
            ResourceLocation.fromNamespaceAndPath(WorldForgeMod.MOD_ID, "character_profile"),
            () -> PROTOCOL, PROTOCOL::equals, PROTOCOL::equals);
    private static boolean registered;

    private CharacterProfileNet() { }

    public static synchronized void register() {
        if (registered) return;
        CHANNEL.registerMessage(0, Request.class, Request::encode, Request::decode, Request::handle);
        CHANNEL.registerMessage(1, Response.class, Response::encode, Response::decode, Response::handle);
        CHANNEL.registerMessage(2, TemplateRequest.class, TemplateRequest::encode, TemplateRequest::decode, TemplateRequest::handle);
        CHANNEL.registerMessage(3, TemplateResponse.class, TemplateResponse::encode, TemplateResponse::decode, TemplateResponse::handle);
        CHANNEL.registerMessage(4, OpenEditor.class, OpenEditor::encode, OpenEditor::decode, OpenEditor::handle);
        CHANNEL.registerMessage(5, SaveNpcProfile.class, SaveNpcProfile::encode, SaveNpcProfile::decode, SaveNpcProfile::handle);
        registered = true;
    }

    public static void request(UUID entityUuid) {
        if (entityUuid != null && registered) CHANNEL.sendToServer(new Request(entityUuid, ""));
    }

    public static void requestGlobal(String globalId) {
        if (globalId != null && !globalId.isBlank() && registered)
            CHANNEL.sendToServer(new Request(null, globalId));
    }

    public static void requestNpcTemplates() {
        if (registered) CHANNEL.sendToServer(new TemplateRequest(""));
    }

    public static void requestNpcTemplate(String id) {
        if (registered && id != null && !id.isBlank()) CHANNEL.sendToServer(new TemplateRequest(id));
    }

    /** Sends only the template index when id is blank, or the selected template payload otherwise. */
    public static void sendNpcTemplates(ServerPlayer player, String id) {
        if (player == null || !registered) return;
        List<String> ids = NpcTemplateStore.ids(player.getServer());
        Map<String, Object> template = id == null || id.isBlank()
                ? Map.of() : NpcTemplateStore.get(player.getServer(), id);
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player),
                new TemplateResponse(ids, template.isEmpty() ? "" : id,
                        field(template, "entity_type"), field(template, "profession"),
                        field(template, "role"), field(template, "profile"),
                        field(template, "attributes"), field(template, "abilities"),
                        field(template, "skills"), field(template, "equipment"), field(template, "combat_stats")));
    }

    private static String field(Map<String, Object> template, String key) {
        return String.valueOf(template.getOrDefault(key, ""));
    }

    public static void send(ServerPlayer player, CharacterProfileSnapshot snapshot) {
        if (player != null && snapshot != null && registered)
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new Response(snapshot.toPayload()));
    }

    /** Push a changed canonical profile to every client currently tracking this original entity. */
    public static void saveNpcProfile(UUID entityUuid, String name, String profession, String role,
                                       String behavior, String culture, String traits, int age,
                                       String attributes, String abilities, String skills,
                                       String equipment, String combatStats, String visualProfile, String animationMapping, String morphWeights) {
        if (entityUuid == null || !registered) return;
        CHANNEL.sendToServer(new SaveNpcProfile(entityUuid, name, profession, role, behavior,
                culture, traits, age, attributes, abilities, skills, equipment, combatStats, visualProfile, animationMapping, morphWeights));
    }

    public static void openNpcEditor(ServerPlayer player, UUID entityUuid) {
        if (player != null && entityUuid != null && registered)
            CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new OpenEditor(entityUuid));
    }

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
        static void encode(Response message, FriendlyByteBuf buffer) { buffer.writeUtf(message.payload, 64_000); }
        static Response decode(FriendlyByteBuf buffer) { return new Response(buffer.readUtf(64_000)); }
        static void handle(Response message, Supplier<NetworkEvent.Context> supplier) {
            NetworkEvent.Context context = supplier.get();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT,
                    () -> () -> dev.worldforge.people.mc.client.ClientProfileCache.accept(message.payload)));
            context.setPacketHandled(true);
        }
    }

    private record OpenEditor(UUID entityUuid) {
        static void encode(OpenEditor message, FriendlyByteBuf buffer) { buffer.writeUUID(message.entityUuid); }
        static OpenEditor decode(FriendlyByteBuf buffer) { return new OpenEditor(buffer.readUUID()); }
        static void handle(OpenEditor message, Supplier<NetworkEvent.Context> supplier) {
            NetworkEvent.Context context = supplier.get();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () ->
                    () -> dev.worldforge.people.mc.client.NpcCreationScreen.openEditor(message.entityUuid)));
            context.setPacketHandled(true);
        }
    }

    private record SaveNpcProfile(UUID entityUuid, String name, String profession, String role,
                                   String behavior, String culture, String traits, int age,
                                   String attributes, String abilities, String skills,
                                   String equipment, String combatStats, String visualProfile, String animationMapping, String morphWeights) {
        static void encode(SaveNpcProfile m, FriendlyByteBuf b) {
            b.writeUUID(m.entityUuid);
            b.writeUtf(m.name, 128); b.writeUtf(m.profession, 96); b.writeUtf(m.role, 48);
            b.writeUtf(m.behavior, 48); b.writeUtf(m.culture, 48); b.writeUtf(m.traits, 2048); b.writeVarInt(m.age);
            b.writeUtf(m.attributes, 128); b.writeUtf(m.abilities, 1024); b.writeUtf(m.skills, 4096);
            b.writeUtf(m.equipment, 4096); b.writeUtf(m.combatStats, 2048); b.writeUtf(m.visualProfile, 96); b.writeUtf(m.animationMapping, 512); b.writeUtf(m.morphWeights, 2048);
        }
        static SaveNpcProfile decode(FriendlyByteBuf b) {
            return new SaveNpcProfile(b.readUUID(), b.readUtf(128), b.readUtf(96), b.readUtf(48),
                    b.readUtf(48), b.readUtf(48), b.readUtf(2048), b.readVarInt(), b.readUtf(128),
                    b.readUtf(1024), b.readUtf(4096), b.readUtf(4096), b.readUtf(2048), b.readUtf(96), b.readUtf(512), b.readUtf(2048));
        }
        static void handle(SaveNpcProfile m, Supplier<NetworkEvent.Context> supplier) {
            NetworkEvent.Context context = supplier.get();
            ServerPlayer sender = context.getSender();
            context.enqueueWork(() -> {
                if (sender == null) return;
                boolean saved = PeopleMod.updateNpcProfile(sender, m.entityUuid, m.name, m.profession,
                        m.role, m.behavior, m.culture, m.traits, m.age,
                        m.attributes, m.abilities, m.skills, m.equipment, m.combatStats, m.visualProfile, m.animationMapping, m.morphWeights);
                sender.sendSystemMessage(net.minecraft.network.chat.Component.literal(saved
                        ? "Профиль NPC сохранён через Character WAL."
                        : "Не удалось сохранить профиль NPC. Проверьте права, дистанцию и данные."));
            });
            context.setPacketHandled(true);
        }
    }

    private record TemplateRequest(String id) {
        static void encode(TemplateRequest message, FriendlyByteBuf buffer) { buffer.writeUtf(message.id, 64); }
        static TemplateRequest decode(FriendlyByteBuf buffer) { return new TemplateRequest(buffer.readUtf(64)); }
        static void handle(TemplateRequest message, Supplier<NetworkEvent.Context> supplier) {
            NetworkEvent.Context context = supplier.get();
            ServerPlayer sender = context.getSender();
            context.enqueueWork(() -> {
                if (sender != null) sendNpcTemplates(sender, message.id);
            });
            context.setPacketHandled(true);
        }
    }

    private record TemplateResponse(List<String> ids, String id, String entityType, String profession,
                                    String role, String profile, String attributes, String abilities,
                                    String skills, String equipment, String combatStats) {
        static void encode(TemplateResponse message, FriendlyByteBuf buffer) {
            buffer.writeVarInt(message.ids.size());
            for (String value : message.ids) buffer.writeUtf(value, 64);
            buffer.writeUtf(message.id, 64);
            if (!message.id.isBlank()) {
                buffer.writeUtf(message.entityType, 128);
                buffer.writeUtf(message.profession, 64);
                buffer.writeUtf(message.role, 32);
                buffer.writeUtf(message.profile, 32);
                buffer.writeUtf(message.attributes, 64);
                buffer.writeUtf(message.abilities, 1024);
                buffer.writeUtf(message.skills, 2048);
                buffer.writeUtf(message.equipment, 2048);
                buffer.writeUtf(message.combatStats, 2048);
            }
        }
        static TemplateResponse decode(FriendlyByteBuf buffer) {
            int count = buffer.readVarInt();
            if (count < 0 || count > 512) throw new IllegalArgumentException("Invalid NPC template count");
            List<String> ids = new ArrayList<>(count);
            for (int i = 0; i < count; i++) ids.add(buffer.readUtf(64));
            String id = buffer.readUtf(64);
            if (id.isBlank()) return new TemplateResponse(List.copyOf(ids), "", "", "", "", "", "", "", "", "", "");
            return new TemplateResponse(List.copyOf(ids), id, buffer.readUtf(128), buffer.readUtf(64),
                    buffer.readUtf(32), buffer.readUtf(32), buffer.readUtf(64), buffer.readUtf(1024),
                    buffer.readUtf(2048), buffer.readUtf(2048), buffer.readUtf(2048));
        }
        static void handle(TemplateResponse message, Supplier<NetworkEvent.Context> supplier) {
            NetworkEvent.Context context = supplier.get();
            context.enqueueWork(() -> DistExecutor.unsafeRunWhenOn(Dist.CLIENT, () -> () ->
                    NpcTemplateClientCache.accept(message.ids, message.id, message.entityType,
                            message.profession, message.role, message.profile, message.attributes,
                            message.abilities, message.skills, message.equipment, message.combatStats)));
            context.setPacketHandled(true);
        }
    }
}
