package dev.worldforge.troops.mc;

import dev.worldforge.mod.api.ActionResult;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.MoverType;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.world.entity.RelativeMovement;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.nbt.CompoundTag;

import java.util.*;

/** Server-authoritative orders for the actual player entity; movement is collision-resolved and never teleports or loads chunks. */
final class PlayerBodyOrders {
    /** Checks an existing FULL chunk without requesting generation or loading absent chunks. */
    private static boolean isChunkLoaded(net.minecraft.world.level.LevelReader level, net.minecraft.core.BlockPos pos) {
        return level.getChunk(pos.getX() >> 4, pos.getZ() >> 4,
                net.minecraft.world.level.chunk.ChunkStatus.FULL, false) != null;
    }

    enum Kind { MOVE, ATTACK, ATTACK_MOVE, FOLLOW, PATROL, HOLD, CHOP, BUILD }
    static final class Order {
        final Kind kind; final double x,z,anchorX,anchorZ; final UUID target; final BlockPos block;
        List<TraversalPlanner.Node> path=List.of(); long lastPathTick=Long.MIN_VALUE; long lastActionTick=Long.MIN_VALUE;
        int failedPathAttempts; boolean patrolReverse;
        Order(Kind kind,double x,double z,UUID target,BlockPos block){this(kind,x,z,target,block,Double.NaN,Double.NaN);}
        Order(Kind kind,double x,double z,UUID target,BlockPos block,double anchorX,double anchorZ){
            this.kind=kind;this.x=x;this.z=z;this.target=target;this.block=block;this.anchorX=anchorX;this.anchorZ=anchorZ;
        }
    }
    private static final String SAVE_KEY="wf_troops_player_body_order";
    private static final Map<UUID,Order> ORDERS=new HashMap<>();
    /** Execution epoch belongs to the transient squad lease, never to player identity. */
    private static final Map<UUID,Long> ACTIVE_GENERATIONS=new HashMap<>();
    private static final Map<UUID,Long> COMPLETED_GENERATIONS=new HashMap<>();
    private static final Map<UUID,Long> FAILED_GENERATIONS=new HashMap<>();
    private static final Map<UUID,net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>> ACTIVE_DIMENSIONS=new HashMap<>();
    private static final int MAX_VISITED=2600;
    private static final double SPEED=0.19;
    private record Node(BlockPos pos,double g,double f) {}
    private PlayerBodyOrders() {}

    static CompoundTag writeSnapshot(Order order) {
        CompoundTag tag=new CompoundTag();
        if(order==null)return tag;
        tag.putInt("version",1);tag.putString("kind",order.kind.name());
        tag.putDouble("x",order.x);tag.putDouble("z",order.z);
        tag.putDouble("anchorX",order.anchorX);tag.putDouble("anchorZ",order.anchorZ);
        tag.putBoolean("patrolReverse",order.patrolReverse);
        if(order.target!=null)tag.putString("target",order.target.toString());
        if(order.block!=null){tag.putInt("blockX",order.block.getX());tag.putInt("blockY",order.block.getY());tag.putInt("blockZ",order.block.getZ());}
        return tag;
    }

    static Order readSnapshot(CompoundTag tag) {
        if(tag==null||tag.getInt("version")!=1)return null;
        try {
            Kind kind=Kind.valueOf(tag.getString("kind"));
            double x=tag.getDouble("x"),z=tag.getDouble("z"),ax=tag.getDouble("anchorX"),az=tag.getDouble("anchorZ");
            UUID target=tag.contains("target")?UUID.fromString(tag.getString("target")):null;
            BlockPos block=tag.contains("blockX")&&tag.contains("blockY")&&tag.contains("blockZ")
                    ?new BlockPos(tag.getInt("blockX"),tag.getInt("blockY"),tag.getInt("blockZ")):null;
            if((kind==Kind.MOVE||kind==Kind.ATTACK_MOVE||kind==Kind.PATROL)
                    &&(!Double.isFinite(x)||!Double.isFinite(z)||Math.abs(x)>30_000_000||Math.abs(z)>30_000_000))return null;
            if(kind==Kind.PATROL&&(!Double.isFinite(ax)||!Double.isFinite(az)))return null;
            if((kind==Kind.ATTACK||kind==Kind.FOLLOW)&&target==null)return null;
            if((kind==Kind.CHOP||kind==Kind.BUILD)&&block==null)return null;
            Order order=new Order(kind,x,z,target,block,ax,az);
            order.patrolReverse=tag.getBoolean("patrolReverse");
            return order;
        } catch(RuntimeException invalid){return null;}
    }

    private static void storeOrder(ServerPlayer player,Order order) {
        // The transient Squads overlay owns the durable command queue. This map is
        // only the loaded player's execution projection, never a second save source.
        ORDERS.put(player.getUUID(),order);
    }
    private static void removeOrder(ServerPlayer player) {
        if(player==null)return;
        ORDERS.remove(player.getUUID());
        player.getPersistentData().remove(SAVE_KEY);
    }
    static void restore(ServerPlayer player) {
        if(player==null)return;
        // The temporary mixed squad is the authoritative command queue. Never revive
        // a stale per-player snapshot as an independent order after login/server reload.
        removeOrder(player);
        dev.worldforge.troops.Squads.MemberRef member=new dev.worldforge.troops.Squads.MemberRef(dev.worldforge.troops.Squads.MemberKind.PLAYER_BODY,player.getUUID().toString());
        dev.worldforge.troops.Squads.Squad overlay=TroopsMod.SQUADS.transientSquadFor(member);
        if(overlay!=null&&overlay.current()!=null) {
            TroopsMod.SQUADS.setParticipantFeedback(overlay.id,member,overlay.orderGeneration(),
                    new dev.worldforge.troops.Squads.ParticipantFeedback("WAITING","Игрок переподключился; ожидается повторная выдача текущего приказа",false,false,false,-1.0D));
        }
    }
    static void logout(ServerPlayer player) {
        if(player==null)return;
        dev.worldforge.troops.Squads.MemberRef member=new dev.worldforge.troops.Squads.MemberRef(dev.worldforge.troops.Squads.MemberKind.PLAYER_BODY,player.getUUID().toString());
        dev.worldforge.troops.Squads.Squad overlay=TroopsMod.SQUADS.transientSquadFor(member);
        if(overlay!=null&&overlay.current()!=null) {
            TroopsMod.SQUADS.setParticipantFeedback(overlay.id,member,overlay.orderGeneration(),
                    new dev.worldforge.troops.Squads.ParticipantFeedback("WAITING","Игрок отключился; приказ ожидает переподключения",false,false,false,-1.0D));
        }
        removeOrder(player);
        ACTIVE_GENERATIONS.remove(player.getUUID());
        ACTIVE_DIMENSIONS.remove(player.getUUID());
        COMPLETED_GENERATIONS.remove(player.getUUID());
        FAILED_GENERATIONS.remove(player.getUUID());
    }
    static void cancelForLifecycle(ServerPlayer player,String reason) {
        if(player==null)return;
        dev.worldforge.troops.Squads.MemberRef member=new dev.worldforge.troops.Squads.MemberRef(dev.worldforge.troops.Squads.MemberKind.PLAYER_BODY,player.getUUID().toString());
        dev.worldforge.troops.Squads.Squad overlay=TroopsMod.SQUADS.transientSquadFor(member);
        Long generation=ACTIVE_GENERATIONS.get(player.getUUID());
        fail(player);
        if(overlay!=null&&overlay.current()!=null) {
            long epoch=overlay.orderGeneration();
            if(generation==null)generation=epoch;
            if(generation==epoch)TroopsMod.SQUADS.setParticipantFeedback(overlay.id,member,epoch,
                    new dev.worldforge.troops.Squads.ParticipantFeedback("REJECTED",reason,true,false,true,-1.0D));
        }
    }
    static void clear(ServerPlayer player) {
        if(player==null)return;
        removeOrder(player);
        ACTIVE_GENERATIONS.remove(player.getUUID());
        COMPLETED_GENERATIONS.remove(player.getUUID());
        FAILED_GENERATIONS.remove(player.getUUID());
        ACTIVE_DIMENSIONS.remove(player.getUUID());
    }

    private static void complete(ServerPlayer player) {
        if(player==null)return;
        Long generation=ACTIVE_GENERATIONS.get(player.getUUID());
        if(generation!=null)COMPLETED_GENERATIONS.put(player.getUUID(),generation);
        ACTIVE_GENERATIONS.remove(player.getUUID());
        ACTIVE_DIMENSIONS.remove(player.getUUID());
        FAILED_GENERATIONS.remove(player.getUUID());
        removeOrder(player);
    }

    private static void fail(ServerPlayer player) {
        if(player==null)return;
        Long generation=ACTIVE_GENERATIONS.remove(player.getUUID());
        if(generation!=null)FAILED_GENERATIONS.put(player.getUUID(),generation);
        COMPLETED_GENERATIONS.remove(player.getUUID());
        ACTIVE_DIMENSIONS.remove(player.getUUID());
        removeOrder(player);
    }

    /** Execute player bodies through the same transient typed roster and feedback epoch as other participants. */
    static void step(net.minecraft.server.MinecraftServer server, dev.worldforge.troops.Squads.Squad squad) {
        if(server==null||squad==null)return;
        long generation=squad.orderGeneration();
        dev.worldforge.troops.Squads.Order order=squad.current();
        for(dev.worldforge.troops.Squads.MemberRef member:TroopsMod.SQUADS.controlledRosterMembers(squad)) {
            if(member.kind()!=dev.worldforge.troops.Squads.MemberKind.PLAYER_BODY)continue;
            UUID id;
            try{id=UUID.fromString(member.id());}
            catch(IllegalArgumentException invalid){continue;}
            ServerPlayer player=server.getPlayerList().getPlayer(id);
            if(player==null) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                        new dev.worldforge.troops.Squads.ParticipantFeedback("WAITING",
                                "Игрок отключён; приказ ожидает переподключения",false,false,false,-1.0D));
                continue;
            }
            if(!player.isAlive()) {
                cancelForLifecycle(player,"Приказ тела отменён: игрок погиб");
                TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                        new dev.worldforge.troops.Squads.ParticipantFeedback("REJECTED",
                                "Приказ тела отменён: игрок погиб",true,false,true,-1.0D));
                continue;
            }
            net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> activeDimension=ACTIVE_DIMENSIONS.get(id);
            if(activeDimension!=null&&!activeDimension.equals(player.level().dimension())) {
                fail(player);
                TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                        new dev.worldforge.troops.Squads.ParticipantFeedback("REJECTED",
                                "Приказ тела отменён: игрок сменил измерение",true,false,true,-1.0D));
                continue;
            }
            if(Objects.equals(FAILED_GENERATIONS.get(id),generation)) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                        new dev.worldforge.troops.Squads.ParticipantFeedback("REJECTED",
                                "Приказ тела завершился ошибкой и не будет автоматически повторяться",true,false,true,-1.0D));
                continue;
            }
            if(order==null) {
                boolean completed=Objects.equals(COMPLETED_GENERATIONS.get(id),generation);
                TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                        new dev.worldforge.troops.Squads.ParticipantFeedback(completed?"COMPLETED":"IDLE",
                                "",true,false,false,0.0D));
                continue;
            }
            if(order.kind()!=dev.worldforge.troops.Squads.Kind.REFORM)
                player.getPersistentData().remove("wf_troops_player_formation_target");
            double commandX=order.x(),commandZ=order.z();
            int action=switch(order.kind()) {
                case MOVE, RETREAT -> OrderPacket.BODY_MOVE;
                case ATTACK -> OrderPacket.BODY_ATTACK;
                case ATTACK_MOVE -> OrderPacket.BODY_ATTACK_MOVE;
                case FOLLOW -> Objects.equals(order.target(), id.toString())
                        ? OrderPacket.BODY_HOLD : OrderPacket.BODY_FOLLOW;
                case GUARD -> OrderPacket.BODY_HOLD;
                case PATROL -> OrderPacket.BODY_PATROL;
                case HOLD -> OrderPacket.BODY_HOLD;
                case STOP -> OrderPacket.BODY_STOP;
                case REFORM -> {
                    net.minecraft.nbt.CompoundTag slot=player.getPersistentData()
                            .getCompound("wf_troops_player_formation_target");
                    if(slot.isEmpty()) {
                        TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                                new dev.worldforge.troops.Squads.ParticipantFeedback("WAITING",
                                        "Ожидается назначение индивидуального слота построения",true,false,false,-1.0D));
                        yield OrderPacket.BODY_HOLD;
                    }
                    commandX=slot.getDouble("x");
                    commandZ=slot.getDouble("z");
                    yield OrderPacket.BODY_MOVE;
                }
            };
            String target=(action==OrderPacket.BODY_ATTACK||action==OrderPacket.BODY_FOLLOW)
                    ?(order.kind()==dev.worldforge.troops.Squads.Kind.GUARD?squad.owner:order.target()):"";
            String signature=generation+":"+order.kind()+":"+commandX+":"+commandZ+":"+target;
            if(TroopsMod.SQUADS.claimParticipantOrder(squad.id,member,signature)) {
                ACTIVE_GENERATIONS.put(id,generation);
                ACTIVE_DIMENSIONS.put(id,player.level().dimension());
                COMPLETED_GENERATIONS.remove(id);
                FAILED_GENERATIONS.remove(id);
                OrderPacket packet=new OrderPacket(OrderPacket.PLAYER_BODY,List.of(id.toString()),0,
                        commandX,commandZ,target,false,action);
                ActionResult accepted=issue(player,packet);
                if(!accepted.ok) {
                    FAILED_GENERATIONS.put(id,generation);
                    ACTIVE_GENERATIONS.remove(id);
                    ACTIVE_DIMENSIONS.remove(id);
                    TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                            new dev.worldforge.troops.Squads.ParticipantFeedback("REJECTED",accepted.message,true,false,true,-1.0D));
                    continue;
                }
            }
            Order active=ORDERS.get(id);
            boolean completed=active==null&&Objects.equals(COMPLETED_GENERATIONS.get(id),generation);
            double distance=(order.kind()==dev.worldforge.troops.Squads.Kind.ATTACK
                    ||order.kind()==dev.worldforge.troops.Squads.Kind.FOLLOW
                    ||order.kind()==dev.worldforge.troops.Squads.Kind.GUARD)?-1.0D
                    :Math.hypot(commandX-player.getX(),commandZ-player.getZ());
            boolean moving=active!=null&&active.kind!=Kind.HOLD&&active.path.size()>1;
            if(completed&&order.kind()==dev.worldforge.troops.Squads.Kind.REFORM)
                player.getPersistentData().remove("wf_troops_player_formation_target");
            // An accepted live order must not be re-issued merely because its first
            // route has not been planned yet. WAITING is reserved for unloaded bodies.
            String state=completed?"COMPLETED":active==null?"WAITING"
                    :active.kind==Kind.HOLD?"HOLDING":"EXECUTING";
            TroopsMod.SQUADS.setParticipantFeedback(squad.id,member,generation,
                    new dev.worldforge.troops.Squads.ParticipantFeedback(state,
                            active==null&&!completed?"Ожидается исполнитель тела игрока":active!=null&&active.kind==Kind.HOLD?"Удерживает назначенную позицию":"",true,moving,false,distance));
        }
    }

    static ActionResult issue(ServerPlayer player,OrderPacket packet){
        if(player==null||packet==null||packet.action()!=OrderPacket.PLAYER_BODY
                ||packet.ids().size()!=1||!packet.ids().get(0).equals(player.getUUID().toString()))
            return ActionResult.fail("Приказ тела отклонён: неверный владелец");
        int action=packet.arg();
        if (action == OrderPacket.BODY_STOP) {
            complete(player);
            player.setDeltaMovement(Vec3.ZERO);
            return ActionResult.ok("Персонаж остановлен; приказ снят");
        }
        if (action == OrderPacket.BODY_HOLD) {
            storeOrder(player,new Order(Kind.HOLD,player.getX(),player.getZ(),null,null));
            player.setDeltaMovement(Vec3.ZERO);
            return ActionResult.ok("Персонаж удерживает текущую позицию");
        }
        Order order;
        if(action==OrderPacket.BODY_MOVE)order=new Order(Kind.MOVE,packet.x(),packet.z(),null,null);
        else if(action==OrderPacket.BODY_ATTACK_MOVE)order=new Order(Kind.ATTACK_MOVE,packet.x(),packet.z(),null,null);
        else if(action==OrderPacket.BODY_FOLLOW){
            UUID target;try{target=UUID.fromString(packet.target());}catch(RuntimeException ex){return ActionResult.fail("Цель следования не найдена");}
            if(target.equals(player.getUUID()))return ActionResult.fail("Нельзя приказать персонажу следовать за самим собой");
            order=new Order(Kind.FOLLOW,0,0,target,null);
        }
        else if(action==OrderPacket.BODY_PATROL)order=new Order(Kind.PATROL,packet.x(),packet.z(),null,null,player.getX(),player.getZ());
        else if(action==OrderPacket.BODY_ATTACK){
            UUID target;try{target=UUID.fromString(packet.target());}catch(RuntimeException ex){return ActionResult.fail("Цель атаки не найдена");}
            order=new Order(Kind.ATTACK,0,0,target,null);
        }else{
            String[] parts=packet.target().split(",",-1);if(parts.length!=3)return ActionResult.fail("Неверные координаты блока");
            try{BlockPos block=new BlockPos(Integer.parseInt(parts[0]),Integer.parseInt(parts[1]),Integer.parseInt(parts[2]));
                order=new Order(action==OrderPacket.BODY_CHOP?Kind.CHOP:Kind.BUILD,0,0,null,block);
            }catch(NumberFormatException ex){return ActionResult.fail("Неверные координаты блока");}
        }
        storeOrder(player,order);
        String accepted = switch(order.kind){case MOVE->"Персонаж получил приказ на перемещение";case ATTACK->"Персонаж получил приказ атаковать";case ATTACK_MOVE->"Персонаж получил приказ атаковать по пути";case FOLLOW->"Персонаж следует за выбранной целью";case PATROL->"Персонаж патрулирует маршрут";case HOLD->"Персонаж удерживает позицию";case CHOP->"Персонаж получил приказ добыть блок";case BUILD->"Персонаж получил приказ построить блок";};
        player.displayClientMessage(net.minecraft.network.chat.Component.literal(accepted), true);
        return ActionResult.ok(accepted);
    }

    static void tick(ServerPlayer player){
        if(player==null||!player.isAlive())return;
        Order order=ORDERS.get(player.getUUID());if(order==null)return;
        ServerLevel level=player.serverLevel();
        if(order.kind==Kind.ATTACK){
            Entity entity=level.getEntity(order.target);
            if(!(entity instanceof LivingEntity target)||!target.isAlive()||target==player||target instanceof net.minecraft.world.entity.player.Player){
                complete(player);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ атаки завершён: цель больше недоступна"), true);
                return;
            }
            if(player.distanceTo(target)<=3.0){
                player.setDeltaMovement(Vec3.ZERO);
                if(level.getGameTime()-order.lastActionTick>=12){player.attack(target);order.lastActionTick=level.getGameTime();}
                return;
            }
            BlockPos approach=approach(player,level,target.getX(),target.getZ());
            if(approach==null){
                player.setDeltaMovement(Vec3.ZERO);fail(player);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ атаки отменён: нет доступного пути к цели"), true);
                return;
            }
            moveToward(player,level,order,approach.getX()+0.5,approach.getZ()+0.5,0.9);return;
        }
        if(order.kind==Kind.HOLD){player.setDeltaMovement(Vec3.ZERO);return;}
        if(order.kind==Kind.FOLLOW){
            Entity followed=level.getEntity(order.target);
            if(!(followed instanceof LivingEntity target)||!target.isAlive()||target==player){
                fail(player);player.setDeltaMovement(Vec3.ZERO);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Следование прекращено: цель недоступна"),true);return;
            }
            if(order.lastPathTick==Long.MIN_VALUE||level.getGameTime()-order.lastPathTick>=10){order.path=List.of();order.lastPathTick=level.getGameTime()-30;}
            moveToward(player,level,order,target.getX(),target.getZ(),2.5);return;
        }
        if(order.kind==Kind.ATTACK_MOVE){
            LivingEntity enemy=level.getEntitiesOfClass(LivingEntity.class,player.getBoundingBox().inflate(3.0D),
                    candidate->candidate!=player&&candidate.isAlive()&&candidate instanceof net.minecraft.world.entity.monster.Enemy
                            &&!(candidate instanceof net.minecraft.world.entity.player.Player))
                    .stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
            if(enemy!=null&&player.distanceTo(enemy)<=3.0D){
                player.setDeltaMovement(Vec3.ZERO);
                if(level.getGameTime()-order.lastActionTick>=12){player.attack(enemy);order.lastActionTick=level.getGameTime();}
                return;
            }
            moveToward(player,level,order,order.x,order.z,1.25);return;
        }
        if(order.kind==Kind.PATROL){
            double tx=order.patrolReverse?order.anchorX:order.x,tz=order.patrolReverse?order.anchorZ:order.z;
            if(Math.hypot(tx-player.getX(),tz-player.getZ())<=1.25D){order.patrolReverse=!order.patrolReverse;order.path=List.of();player.getPersistentData().put(SAVE_KEY,writeSnapshot(order));}
            moveToward(player,level,order,tx,tz,1.25);return;
        }
        if(order.kind==Kind.MOVE){moveToward(player,level,order,order.x,order.z,1.25);return;}
        BlockPos target=order.block;
        if(target==null||!isChunkLoaded(level, target)){
            fail(player);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ отменён: целевой блок или чанк недоступен"), true);
            return;
        }
        if(player.distanceToSqr(Vec3.atCenterOf(target))<=16.0){
            if(level.getGameTime()-order.lastActionTick<8)return;
            order.lastActionTick=level.getGameTime();
            if(order.kind==Kind.CHOP){
                if(level.destroyBlock(target,true,player)){
                    player.swing(net.minecraft.world.InteractionHand.MAIN_HAND);complete(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Указанный блок добыт"), true);
                } else {
                    fail(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Не удалось добыть указанный блок"), true);
                }
            }else{
                BlockPos place=target.above();ItemStack held=player.getMainHandItem();
                if(!(held.getItem() instanceof BlockItem blockItem)||!level.getBlockState(place).canBeReplaced()){
                    fail(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Строительство отменено: нужен подходящий блок в основной руке и свободное место"), true);
                    return;
                }
                BlockState state=blockItem.getBlock().defaultBlockState();
                if(!state.canSurvive(level,place)||!level.setBlock(place,state,3)){
                    fail(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Блок нельзя разместить в выбранной позиции"), true);
                    return;
                }
                if(!player.isCreative())held.shrink(1);
                player.swing(net.minecraft.world.InteractionHand.MAIN_HAND);complete(player);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Блок построен в выбранной позиции"), true);
            }
            return;
        }
        BlockPos approach=approach(player,level,target.getX(),target.getZ());
        if(approach==null){
            player.setDeltaMovement(Vec3.ZERO);fail(player);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ отменён: нет доступного подхода к цели"), true);
            return;
        }
        moveToward(player,level,order,approach.getX()+0.5,approach.getZ()+0.5,0.9);
    }

    private static void moveToward(ServerPlayer player,ServerLevel level,Order order,double tx,double tz,double stopDistance){
        double dx=tx-player.getX(),dz=tz-player.getZ(),distance=Math.hypot(dx,dz);
        if(distance<=stopDistance){
            player.setDeltaMovement(Vec3.ZERO);
            if(order.kind==Kind.MOVE||order.kind==Kind.ATTACK_MOVE){
                complete(player);
                player.getPersistentData().remove("wf_troops_player_formation_target");
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Точка назначения достигнута"), true);
            }
            return;
        }
        long tick=level.getGameTime();
        if(order.path.isEmpty() || order.lastPathTick==Long.MIN_VALUE || tick-order.lastPathTick>=30){
            if(order.path.isEmpty() && order.lastPathTick!=Long.MIN_VALUE && tick-order.lastPathTick<5){player.setDeltaMovement(Vec3.ZERO);return;}
            order.path=findPath(player,level,(int)Math.floor(tx),(int)Math.floor(tz));
            order.lastPathTick=tick;
            if(order.path.size()<2){
                if(++order.failedPathAttempts>=3){
                    fail(player);
                    player.setDeltaMovement(Vec3.ZERO);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ отменён: не удалось найти путь к точке (препятствие, высота или выгруженный чанк)"), true);
                }
                return;
            }
            // A successful route replaces prior failed route-search attempts.
            order.failedPathAttempts = 0;
        }
        if(order.path.size()<2){
            order.path=List.of();
            player.setDeltaMovement(Vec3.ZERO);
            return;
        }
        TraversalPlanner.Node next=order.path.get(1);
        MinecraftTraversalEnvironment validation = new MinecraftTraversalEnvironment(player, TraversalProfile.player());
        if (!validation.isChunkLoaded(next.x(), next.z()) || !validation.isSafe(next, TraversalProfile.player())) {
            // A route can outlive its chunk or the terrain it was planned against.
            // Never walk a stale step into an unloaded or newly obstructed position.
            order.path = List.of();
            order.lastPathTick = tick - 5L;
            player.setDeltaMovement(Vec3.ZERO);
            return;
        }
        double nx=next.x()+0.5-player.getX(),nz=next.z()+0.5-player.getZ(),horizontal=Math.hypot(nx,nz);
        if(horizontal<0.24 && Math.abs(next.y()-player.getY())<0.45D){order.path=List.copyOf(order.path.subList(1,order.path.size()));return;}
        double step=Math.min(SPEED,horizontal);
        double vertical=0.0D;
        if(next.mode()==TraversalPlanner.Mode.JUMP && player.onGround() && next.y()>player.getY()+0.25D) vertical=0.42D;
        else if(next.mode()==TraversalPlanner.Mode.CLIMB) vertical=Math.max(-0.18D,Math.min(0.18D,next.y()+0.1D-player.getY()));
        else if(next.mode()==TraversalPlanner.Mode.SWIM || next.mode()==TraversalPlanner.Mode.DIVE) vertical=Math.max(-0.12D,Math.min(0.12D,next.y()+0.1D-player.getY()));
        else if(next.mode()==TraversalPlanner.Mode.WALK) vertical=Math.max(-0.12D,Math.min(0.12D,next.y()-player.getY()));
        Vec3 motion=new Vec3(horizontal<1.0E-4D?0.0D:nx/horizontal*step,vertical,horizontal<1.0E-4D?0.0D:nz/horizontal*step);
        player.setYRot((float)Math.toDegrees(Math.atan2(-motion.x,motion.z)));
        player.move(MoverType.SELF,motion);
        // Server-side movement of ServerPlayer is not automatically reflected by the
        // owning client's local player simulation. Send an authoritative position update
        // after collision resolution so vanilla client movement packets cannot leave the
        // rendered body behind the server-side commanded body.
        // Do not call ServerGamePacketListenerImpl.teleport every tick: it creates
        // a new pending teleport acknowledgement each time. At normal tick rates the
        // client cannot acknowledge the previous ID before it is replaced, so its
        // movement packets are rejected and the body appears to stop after a few blocks.
        // This is a position correction only; it deliberately does not arm the
        // server's pending-teleport gate. The server remains authoritative for movement.
        player.connection.send(new ClientboundPlayerPositionPacket(
                player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(),
                java.util.Set.<RelativeMovement>of(), 0));
        player.hurtMarked=true;
    }

    /** Finds a reachable adjacent position through the same 3D planner used by MOVE. */
    private static BlockPos approach(ServerPlayer player,ServerLevel level,double targetX,double targetZ){
        TraversalProfile profile=TraversalProfile.player();
        MinecraftTraversalEnvironment environment=new MinecraftTraversalEnvironment(player,profile);
        TraversalPlanner.Result route=environment.findPath(targetX,targetZ,MAX_VISITED,16);
        if(!route.complete()||route.path().isEmpty())return null;
        TraversalPlanner.Node last=route.path().get(route.path().size()-1);
        return new BlockPos(last.x(),last.y(),last.z());
    }

    private static List<TraversalPlanner.Node> findPath(ServerPlayer player,ServerLevel level,int goalX,int goalZ){
        TraversalProfile profile=TraversalProfile.player();
        MinecraftTraversalEnvironment environment=new MinecraftTraversalEnvironment(player,profile);
        TraversalPlanner.Result result=environment.findPath(goalX+0.5D,goalZ+0.5D,MAX_VISITED,16);
        return result.complete()?result.path():List.of();
    }
}
