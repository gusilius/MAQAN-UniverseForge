package dev.worldforge.troops.mc;

import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

/** Клиент -> сервер: приказ выделенным. requestId is generated once per client intent and reused for packet retries. */
public record OrderPacket(int action, List<String> ids, int kind, double x, double y, double z, String target,
                          boolean queue, int arg, String requestId) {
    public static final int BODY_MOVE=0,BODY_ATTACK=1,BODY_CHOP=2,BODY_BUILD=3,BODY_STOP=4,
            BODY_HOLD=5,BODY_ATTACK_MOVE=6,BODY_FOLLOW=7,BODY_PATROL=8,BODY_GUARD=9;
    public static final int DIRECT_MOVE=0,DIRECT_ATTACK=1,DIRECT_ABILITY=2,DIRECT_RELEASE=3,
            DIRECT_HEAVY=4,DIRECT_RANGED=5,DIRECT_PARRY=6,DIRECT_INTERACT=7,DIRECT_RELOAD=8,DIRECT_FIRE_SELECT=9,DIRECT_FIRE_POINT=10;
    /** Bit flags carried by DIRECT_MOVE.arg; jump is a one-shot pulse, other flags are held state. */
    public static final int DIRECT_SPRINT=1,DIRECT_JUMP=2,DIRECT_DODGE=4,DIRECT_CROUCH=8,DIRECT_BLOCK=16,DIRECT_MOVE_FLAGS=31;
    public static final int ORDER=0,FORMATION=1,STANCE=2,WORK=3,RELEASE=4,GROUP=5,BUILD_LIST=6,BUILD=7,WORK_STOP=8,WORK_HOLD=9,APPOINT=10,WORK_FOLLOW=11,WORK_AREA=12,PLAYER_BODY=13,NPC_TASK=14,SPLIT=15,SQUAD_SELECT=16,SQUAD_LIST=17,SQUAD_ORDER=18,CAMPAIGN_BATTLE_LIST=19,CAMPAIGN_BATTLE_CHOOSE=20,CAMPAIGN_PRISONER_LIST=21,CAMPAIGN_PRISONER_RELEASE=22,CAMPAIGN_FORT_LIST=23,CAMPAIGN_FORT_GARRISON=24,CAMPAIGN_FORT_CREATE=25,CAMPAIGN_FORT_NEARBY_SUPPORT=26,MOB_PROFILE=27,HIERARCHY_ORDER=28,CONSTRUCTION_SITE=29,HEAL_ASSIGN=30,DIRECT_CONTROL=31;

    /** Source-compatible constructors: legacy orders leave altitude unspecified. */
    public OrderPacket(int action, List<String> ids, int kind, double x, double y, double z,
                       String target, boolean queue, int arg) {
        this(action, ids, kind, x, y, z, target, queue, arg, UUID.randomUUID().toString());
    }
    public OrderPacket(int action, List<String> ids, int kind, double x, double z, String target, boolean queue, int arg) {
        this(action, ids, kind, x, Double.NaN, z, target, queue, arg, UUID.randomUUID().toString());
    }
    public OrderPacket(int action, List<String> ids, int kind, double x, double z, String target,
                       boolean queue, int arg, String requestId) {
        this(action, ids, kind, x, Double.NaN, z, target, queue, arg, requestId);
    }

    public static void encode(OrderPacket p, FriendlyByteBuf b) {
        b.writeVarInt(p.action);
        b.writeVarInt(Math.min(p.ids.size(), 200));
        for (int i = 0; i < p.ids.size() && i < 200; i++) b.writeUtf(p.ids.get(i), 40);
        b.writeVarInt(p.kind); b.writeDouble(p.x); b.writeDouble(p.y); b.writeDouble(p.z); b.writeUtf(p.target, p.action == WORK_AREA ? 8192 : (p.action == BUILD || p.action == BUILD_LIST || p.action >= CAMPAIGN_BATTLE_LIST || p.action == SQUAD_SELECT ? 128 : 40));
        b.writeBoolean(p.queue); b.writeVarInt(p.arg); b.writeUtf(p.requestId, 36);
    }

    public static OrderPacket decode(FriendlyByteBuf b) {
        int a = b.readVarInt(), n = Math.min(b.readVarInt(), 200);
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < n; i++) ids.add(b.readUtf(40));
        int kind = b.readVarInt();
        double x = b.readDouble(), y = b.readDouble(), z = b.readDouble();
        String target = b.readUtf(a == WORK_AREA ? 8192 : (a == BUILD || a == BUILD_LIST || a >= CAMPAIGN_BATTLE_LIST || a == SQUAD_SELECT ? 128 : 40));
        boolean queue = b.readBoolean();
        int arg = b.readVarInt();
        String requestId = b.readUtf(36);
        return new OrderPacket(a, ids, kind, x, y, z, target, queue, arg, requestId);
    }

    public boolean valid() {
        if(ids==null||ids.size()>200||target==null||target.length()>(action==WORK_AREA?8192:(action==BUILD||action==BUILD_LIST||action>=CAMPAIGN_BATTLE_LIST||action==SQUAD_SELECT?128:40))||requestId==null||requestId.length()>36)return false;
        try { UUID.fromString(requestId); } catch (RuntimeException ex) { return false; }
        java.util.HashSet<String> unique=new java.util.HashSet<>();
        for(String id:ids)if(id==null||id.isBlank()||id.length()>40||!unique.add(id))return false;
        if(action<ORDER||action>DIRECT_CONTROL)return false;
        if(action==DIRECT_CONTROL) {
            if(ids.size()!=1||kind<DIRECT_MOVE||kind>DIRECT_FIRE_POINT||arg<0||arg>(kind==DIRECT_MOVE?DIRECT_MOVE_FLAGS:3)||queue
                    ||!Double.isFinite(x)||!Double.isFinite(y)||!Double.isFinite(z))return false;
            if (kind == DIRECT_FIRE_POINT) {
                if (arg < 0 || arg > 1 || !target.isEmpty() || Math.abs(x) > 30_000_000.0D
                        || Math.abs(z) > 30_000_000.0D || y < -2048.0D || y > 4096.0D) return false;
                try { UUID.fromString(ids.get(0)); } catch (RuntimeException invalid) { return false; }
                return true;
            }
            if (Math.abs(x)>1.0D||Math.abs(z)>1.0D||Math.abs(y)>360.0D)return false;
            if(kind!=DIRECT_MOVE&&kind!=DIRECT_ABILITY&&arg!=0)return false;
            try{UUID.fromString(ids.get(0));}catch(RuntimeException invalid){return false;}
            if(kind==DIRECT_ATTACK||kind==DIRECT_HEAVY||kind==DIRECT_RANGED){try{UUID.fromString(target);}catch(RuntimeException invalid){return false;}}
            if(kind==DIRECT_ABILITY&&!target.isEmpty()){try{UUID.fromString(target);}catch(RuntimeException invalid){return false;}}
            if((kind==DIRECT_MOVE||kind==DIRECT_RELEASE||kind==DIRECT_PARRY||kind==DIRECT_RELOAD||kind==DIRECT_FIRE_SELECT||kind==DIRECT_FIRE_POINT)&&!target.isEmpty())return false;
            if(kind==DIRECT_INTERACT&&!target.matches("-?[0-9]{1,8},-?[0-9]{1,5},-?[0-9]{1,8}"))return false;
            return true;
        }
        if(action==HEAL_ASSIGN){
            if(ids.isEmpty()||ids.size()>32||kind!=0||arg!=0||queue||!Double.isFinite(x)||x!=0.0D||!Double.isFinite(z)||z!=0.0D)return false;
            try{UUID.fromString(target);}catch(RuntimeException invalid){return false;}
            for(String id:ids)try{UUID.fromString(id);}catch(RuntimeException invalid){return false;}
            return true;
        }
        if(action==CONSTRUCTION_SITE) {
            if (ids.isEmpty() || ids.size() > 200 || kind != 0
                    || !target.matches("[1-9][0-9]{0,8}") || arg < -2048 || arg > 4096
                    || !Double.isFinite(x) || !Double.isFinite(z)
                    || Math.abs(x) > 30_000_000 || Math.abs(z) > 30_000_000) return false;
            for (String id : ids) try { UUID.fromString(id); } catch (RuntimeException invalid) { return false; }
            return true;
        }
        if(action==MOB_PROFILE){
            if(ids.size()!=1||kind!=0||arg!=0||queue||!target.isEmpty())return false;
            try{UUID.fromString(ids.get(0));}catch(RuntimeException invalid){return false;}
            return Double.isFinite(x)&&Double.isFinite(z)&&x==0.0D&&z==0.0D;
        }
        if(action==HIERARCHY_ORDER){
            return validAltitude(y) && ids.isEmpty() && target != null
                    && (target.matches("army:[0-9a-fA-F-]{36}/[A-Za-z0-9_-]{1,512}/[1-9][0-9]{0,8}")
                    || target.matches("corps:[A-Za-z0-9_.-]{1,64}")
                    || target.matches("division:[A-Za-z0-9_.-]{1,64}"))
                    && kind>=0 && kind<dev.worldforge.troops.Squads.Kind.values().length
                    && kind!=dev.worldforge.troops.Squads.Kind.ATTACK.ordinal()
                    && kind!=dev.worldforge.troops.Squads.Kind.FOLLOW.ordinal()
                    && kind!=dev.worldforge.troops.Squads.Kind.GUARD.ordinal()
                    && Double.isFinite(x)&&Double.isFinite(z)
                    && Math.abs(x)<=30_000_000&&Math.abs(z)<=30_000_000;
        }
        if(action==CAMPAIGN_BATTLE_LIST||action==CAMPAIGN_PRISONER_LIST||action==CAMPAIGN_FORT_LIST)
            return ids.isEmpty()&&target.isEmpty();
        if(action==CAMPAIGN_BATTLE_CHOOSE)
            return ids.isEmpty()&&target.matches("[A-Za-z0-9_.:-]{1,128}")&&kind>=0&&kind<=2
                    && arg>=0&&arg<dev.worldforge.troops.Formations.Type.values().length;
        if(action==CAMPAIGN_FORT_CREATE){
            return ids.isEmpty() && kind>=0 && kind<=dev.worldforge.troops.Forts.MAX_TOWERS
                    && arg>=6 && arg<=64 && target.matches("[\\p{L}\\p{N} _.-]{1,48}");
        }
        if(action==CAMPAIGN_FORT_NEARBY_SUPPORT)
            return ids.isEmpty() && kind>=0 && kind<=1 && target.matches("[1-9][0-9]{0,8}");
        if(action==CAMPAIGN_FORT_GARRISON){
            if(!ids.isEmpty()||arg<1||arg>dev.worldforge.troops.Squads.MAX_SIZE)return false;
            return target.matches("[1-9][0-9]{0,8}:[a-z0-9_.-]{1,64}");
        }
        if(action==CAMPAIGN_PRISONER_RELEASE){
            if(!ids.isEmpty())return false;
            try{UUID.fromString(target);return true;}catch(RuntimeException invalid){return false;}
        }
        if(action==SQUAD_LIST&&(!ids.isEmpty()||!target.isEmpty()))return false;
        if(action==SQUAD_SELECT&&(!ids.isEmpty()||target.isBlank()))return false;
        if(action==SQUAD_ORDER&&(ids.size()!=1||arg<0||arg>2))return false;
        if(action==SQUAD_SELECT&&!target.matches("[A-Za-z0-9_.:-]{1,128}"))return false;
        if(action==SQUAD_ORDER){
            if(arg==0&&(kind<0||kind>=dev.worldforge.troops.Squads.Kind.values().length))return false;
            if(arg==1&&(kind<0||kind>=dev.worldforge.troops.Formations.Type.values().length))return false;
            if(arg==2&&(kind<0||kind>=dev.worldforge.troops.Squads.Stance.values().length))return false;
            if(arg==0 && !validAltitude(y)) return false;
            if(arg==0&&kind==dev.worldforge.troops.Squads.Kind.ATTACK.ordinal()){
                try{UUID.fromString(target);}catch(RuntimeException ex){return false;}
            } else if(arg<2&&(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>30_000_000||Math.abs(z)>30_000_000))return false;
        }
        if(action==PLAYER_BODY){
            if(ids.size()!=1||arg<0||arg>9)return false;
            try{UUID.fromString(ids.get(0));}catch(RuntimeException ex){return false;}
            if(arg==BODY_ATTACK){try{UUID.fromString(target);}catch(RuntimeException ex){return false;}}
            if(arg==BODY_CHOP||arg==BODY_BUILD){
                String[] parts=target.split(",",-1);if(parts.length!=3)return false;
                try{int bx=Integer.parseInt(parts[0]),by=Integer.parseInt(parts[1]),bz=Integer.parseInt(parts[2]);
                    if(Math.abs(bx)>30_000_000||Math.abs(bz)>30_000_000||by< -2048||by>4096)return false;
                }catch(NumberFormatException ex){return false;}
            }
            if((arg==BODY_MOVE||arg==BODY_ATTACK_MOVE||arg==BODY_PATROL||arg==BODY_GUARD)&&(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>30_000_000||Math.abs(z)>30_000_000))return false;
            if(arg==BODY_FOLLOW){try{UUID.fromString(target);}catch(RuntimeException ex){return false;}}
        }
        if(action==NPC_TASK){
            if(ids.isEmpty()||arg<1||arg>2)return false;
            String[] parts=target.split(",",-1);if(parts.length!=3)return false;
            try{int bx=Integer.parseInt(parts[0]),by=Integer.parseInt(parts[1]),bz=Integer.parseInt(parts[2]);
                if(Math.abs(bx)>30_000_000||Math.abs(bz)>30_000_000||by< -2048||by>4096)return false;
            }catch(NumberFormatException ex){return false;}
        }
        if(action==APPOINT&&(arg< -1||arg>10))return false;
        if(action==ORDER){
            if(kind<0||kind>=dev.worldforge.troops.Squads.Kind.values().length)return false;
            if(!validAltitude(y))return false;
            if(kind!=dev.worldforge.troops.Squads.Kind.ATTACK.ordinal()
                    &&(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>30_000_000||Math.abs(z)>30_000_000))return false;
            if(kind==dev.worldforge.troops.Squads.Kind.ATTACK.ordinal()){
                try{java.util.UUID.fromString(target);}catch(RuntimeException ex){return false;}
            }
            if(kind==dev.worldforge.troops.Squads.Kind.ATTACK_POINT.ordinal()&&!target.isEmpty())return false;
        }
        if(action==BUILD&&(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>30_000_000||Math.abs(z)>30_000_000
                ||kind<0||kind>3||arg< -64||arg>64))return false;
        if(action==WORK_AREA&&(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>30_000_000||Math.abs(z)>30_000_000
                ||kind<0||kind>8||arg< -1||arg>64))return false;
        if((action==WORK||action==WORK_STOP||action==WORK_HOLD||action==BUILD_LIST)
                &&(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>30_000_000||Math.abs(z)>30_000_000))return false;
        return true;
    }

    private static boolean validAltitude(double y) {
        return Double.isNaN(y) || (Double.isFinite(y) && y >= -2048.0D && y <= 4096.0D);
    }

    public static void handle(OrderPacket p, Supplier<NetworkEvent.Context> ctx) {
        NetworkEvent.Context c = ctx.get();
        ServerPlayer sp = c.getSender();
        if (sp != null && p != null && p.valid()) {
            c.enqueueWork(() -> TroopsMod.handleOrder(sp, p));
        } else if (sp != null) {
            TroopsMod.LOGGER.warn("Rejected invalid RTS order packet from {} (packetPresent={})",
                    sp.getGameProfile().getName(), p != null);
            c.enqueueWork(() -> sp.displayClientMessage(
                    net.minecraft.network.chat.Component.literal("Приказ отклонён: пакет команды некорректен"), true));
        }
        c.setPacketHandled(true);
    }
}
