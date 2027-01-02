package dev.worldforge.troops.mc;

import dev.worldforge.troops.mc.client.EntityProductEditorScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.fml.DistExecutor;
import net.minecraftforge.network.NetworkEvent;
import java.util.function.Supplier;

/** Server-authorized snapshot for editing one existing physical Mob. */
public record MobEditorOpenPacket(String entityUuid,String profileJson){
    private static final int MAX_PROFILE=32768;
    public MobEditorOpenPacket{
        entityUuid=entityUuid==null?"":entityUuid;
        profileJson=profileJson==null?"{}":profileJson;
        if(profileJson.length()>MAX_PROFILE)profileJson="{}";
    }
    public static void encode(MobEditorOpenPacket p,FriendlyByteBuf b){
        b.writeUtf(p.entityUuid,36);b.writeUtf(p.profileJson,MAX_PROFILE);
    }
    public static MobEditorOpenPacket decode(FriendlyByteBuf b){
        return new MobEditorOpenPacket(b.readUtf(36),b.readUtf(MAX_PROFILE));
    }
    public static void handle(MobEditorOpenPacket p,Supplier<NetworkEvent.Context> supplier){
        NetworkEvent.Context c=supplier.get();
        c.enqueueWork(()->DistExecutor.unsafeRunWhenOn(Dist.CLIENT,()->()->{
            Minecraft minecraft=Minecraft.getInstance();
            EntityProductEditorScreen.openForLiveMob(minecraft.screen,p.entityUuid(),p.profileJson());
        }));
        c.setPacketHandled(true);
    }
}
