package dev.worldforge.troops.mc;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraftforge.network.NetworkEvent;
import java.util.UUID;
import java.util.function.Supplier;

/** Requests editing the exact Mob under the crosshair; the server ray trace is authoritative. */
public record MobEditorRequestPacket(String entityUuid){
    public MobEditorRequestPacket{entityUuid=entityUuid==null?"":entityUuid;}
    public static void encode(MobEditorRequestPacket p,FriendlyByteBuf b){b.writeUtf(p.entityUuid,36);}
    public static MobEditorRequestPacket decode(FriendlyByteBuf b){return new MobEditorRequestPacket(b.readUtf(36));}
    public static void handle(MobEditorRequestPacket p,Supplier<NetworkEvent.Context> supplier){
        NetworkEvent.Context c=supplier.get();ServerPlayer player=c.getSender();
        if(player!=null && p!=null)c.enqueueWork(()->{
            try{
                UUID requested=UUID.fromString(p.entityUuid());
                HitResult hit=player.pick(12.0D,0.0F,false);
                if(hit instanceof EntityHitResult e && e.getEntity().getUUID().equals(requested)
                        && e.getEntity() instanceof net.minecraft.world.entity.Mob)
                    TroopsMod.openLiveMobEditor(player,requested.toString());
                else player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                        "Сервер не подтвердил выбранного моба. Наведитесь на него и повторите."),true);
            }catch(RuntimeException invalid){player.displayClientMessage(net.minecraft.network.chat.Component.literal(
                    "Не удалось открыть карточку выбранного моба."),true);}
        });
        c.setPacketHandled(true);
    }
}
