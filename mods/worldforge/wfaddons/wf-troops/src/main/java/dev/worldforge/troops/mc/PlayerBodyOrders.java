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
        List<BlockPos> path=List.of(); long lastPathTick=Long.MIN_VALUE; long lastActionTick=Long.MIN_VALUE;
        int failedPathAttempts; int stuckTicks; boolean patrolReverse;
        Order(Kind kind,double x,double z,UUID target,BlockPos block){this(kind,x,z,target,block,Double.NaN,Double.NaN);}
        Order(Kind kind,double x,double z,UUID target,BlockPos block,double anchorX,double anchorZ){
            this.kind=kind;this.x=x;this.z=z;this.target=target;this.block=block;this.anchorX=anchorX;this.anchorZ=anchorZ;
        }
    }
    private static final String SAVE_KEY="wf_troops_player_body_order";
    private static final Map<UUID,Order> ORDERS=new HashMap<>();
    private static final int MAX_VISITED=2600;
    private static final double MIN_COMMAND_SPEED=0.035D, MAX_COMMAND_SPEED=0.28D;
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
        ORDERS.put(player.getUUID(),order);
        player.getPersistentData().put(SAVE_KEY,writeSnapshot(order));
    }
    private static void removeOrder(ServerPlayer player) {
        if(player==null)return;
        ORDERS.remove(player.getUUID());
        player.getPersistentData().remove(SAVE_KEY);
    }
    static void restore(ServerPlayer player) {
        if(player==null)return;
        Order restored=readSnapshot(player.getPersistentData().getCompound(SAVE_KEY));
        if(restored==null){player.getPersistentData().remove(SAVE_KEY);removeOrder(player);return;}
        restored.path=List.of();restored.lastPathTick=Long.MIN_VALUE;restored.lastActionTick=Long.MIN_VALUE;
        ORDERS.put(player.getUUID(),restored);
        player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ тела восстановлен: "+restored.kind.name()),true);
    }
    static void logout(ServerPlayer player) { if(player!=null)ORDERS.remove(player.getUUID()); }
    static void clear(ServerPlayer player) { removeOrder(player); }

    static ActionResult issue(ServerPlayer player,OrderPacket packet){
        if(player==null||packet==null||packet.action()!=OrderPacket.PLAYER_BODY
                ||packet.ids().size()!=1||!packet.ids().get(0).equals(player.getUUID().toString()))
            return ActionResult.fail("Приказ тела отклонён: неверный владелец");
        int action=packet.arg();
        if (action == OrderPacket.BODY_STOP) {
            removeOrder(player);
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
            if(!(entity instanceof LivingEntity target)||!target.isAlive()||target==player||target instanceof net.minecraft.world.entity.player.Player||target.isAlliedTo(player)){
                removeOrder(player);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ атаки отменён: цель больше недоступна"), true);
                return;
            }
            if(player.distanceTo(target)<=3.0){
                player.setDeltaMovement(Vec3.ZERO);
                if(level.getGameTime()-order.lastActionTick>=attackIntervalTicks(player)){player.attack(target);order.lastActionTick=level.getGameTime();}
                return;
            }
            BlockPos approach=approach(player,level,target.getX(),target.getZ());
            if(approach==null){
                player.setDeltaMovement(Vec3.ZERO);removeOrder(player);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ атаки отменён: нет доступного пути к цели"), true);
                return;
            }
            moveToward(player,level,order,approach.getX()+0.5,approach.getZ()+0.5,0.9);return;
        }
        if(order.kind==Kind.HOLD){player.setDeltaMovement(Vec3.ZERO);return;}
        if(order.kind==Kind.FOLLOW){
            Entity followed=level.getEntity(order.target);
            if(!(followed instanceof LivingEntity target)||!target.isAlive()||target==player){
                removeOrder(player);player.setDeltaMovement(Vec3.ZERO);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Следование прекращено: цель недоступна"),true);return;
            }
            if(order.lastPathTick==Long.MIN_VALUE||level.getGameTime()-order.lastPathTick>=10){order.path=List.of();order.lastPathTick=level.getGameTime()-30;}
            moveToward(player,level,order,target.getX(),target.getZ(),2.5);return;
        }
        if(order.kind==Kind.ATTACK_MOVE){
            LivingEntity enemy=level.getEntitiesOfClass(LivingEntity.class,player.getBoundingBox().inflate(8.0D),
                    candidate->candidate!=player&&candidate.isAlive()&&candidate instanceof net.minecraft.world.entity.monster.Enemy
                            &&!(candidate instanceof net.minecraft.world.entity.player.Player)&&!candidate.isAlliedTo(player))
                    .stream().min(Comparator.comparingDouble(player::distanceToSqr)).orElse(null);
            if(enemy!=null){
                if(player.distanceTo(enemy)<=3.0D){
                    player.setDeltaMovement(Vec3.ZERO);
                    if(level.getGameTime()-order.lastActionTick>=attackIntervalTicks(player)){player.attack(enemy);order.lastActionTick=level.getGameTime();}
                    return;
                }
                BlockPos enemyApproach=approach(player,level,enemy.getX(),enemy.getZ());
                if(enemyApproach!=null){moveToward(player,level,order,enemyApproach.getX()+0.5,enemyApproach.getZ()+0.5,0.9);return;}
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
            removeOrder(player);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ отменён: целевой блок или чанк недоступен"), true);
            return;
        }
        if(player.distanceToSqr(Vec3.atCenterOf(target))<=16.0){
            if(level.getGameTime()-order.lastActionTick<8)return;
            order.lastActionTick=level.getGameTime();
            if(order.kind==Kind.CHOP){
                if(level.destroyBlock(target,true,player)){
                    player.swing(net.minecraft.world.InteractionHand.MAIN_HAND);removeOrder(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Указанный блок добыт"), true);
                } else {
                    removeOrder(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Не удалось добыть указанный блок"), true);
                }
            }else{
                BlockPos place=target.above();ItemStack held=player.getMainHandItem();
                if(!(held.getItem() instanceof BlockItem blockItem)||!level.getBlockState(place).canBeReplaced()){
                    removeOrder(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Строительство отменено: нужен подходящий блок в основной руке и свободное место"), true);
                    return;
                }
                BlockState state=blockItem.getBlock().defaultBlockState();
                if(!state.canSurvive(level,place)||!level.setBlock(place,state,3)){
                    removeOrder(player);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Блок нельзя разместить в выбранной позиции"), true);
                    return;
                }
                if(!player.isCreative())held.shrink(1);
                player.swing(net.minecraft.world.InteractionHand.MAIN_HAND);removeOrder(player);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Блок построен в выбранной позиции"), true);
            }
            return;
        }
        BlockPos approach=approach(player,level,target.getX(),target.getZ());
        if(approach==null){
            player.setDeltaMovement(Vec3.ZERO);removeOrder(player);
            player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ отменён: нет доступного подхода к цели"), true);
            return;
        }
        moveToward(player,level,order,approach.getX()+0.5,approach.getZ()+0.5,0.9);
    }

    private static int attackIntervalTicks(ServerPlayer player) {
        double attackSpeed=player.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED);
        return net.minecraft.util.Mth.clamp((int)Math.ceil(20.0D/Math.max(0.1D,attackSpeed)),1,100);
    }

    private static void moveToward(ServerPlayer player,ServerLevel level,Order order,double tx,double tz,double stopDistance){
        double dx=tx-player.getX(),dz=tz-player.getZ(),distance=Math.hypot(dx,dz);
        if(distance<=stopDistance){
            player.setDeltaMovement(Vec3.ZERO);
            if(order.kind==Kind.MOVE){
                removeOrder(player);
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
                    removeOrder(player);
                    player.setDeltaMovement(Vec3.ZERO);
                    player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ отменён: не удалось найти путь к точке (препятствие, высота или выгруженный чанк)"), true);
                }
                return;
            }
            order.failedPathAttempts=0;
        }
        if(order.path.size()<2){
            order.path=List.of();
            player.setDeltaMovement(Vec3.ZERO);
            return;
        }
        BlockPos next=order.path.get(1);
        double nx=next.getX()+0.5-player.getX(),nz=next.getZ()+0.5-player.getZ(),horizontal=Math.hypot(nx,nz);
        if(horizontal<0.24){order.path=List.copyOf(order.path.subList(1,order.path.size()));return;}
        double attributeSpeed=player.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        double commandSpeed=net.minecraft.util.Mth.clamp(attributeSpeed*1.3D,MIN_COMMAND_SPEED,MAX_COMMAND_SPEED);
        double step=Math.min(commandSpeed,horizontal),dy=Math.max(-0.12,Math.min(0.12,next.getY()-player.getY()));
        double beforeX=player.getX(),beforeZ=player.getZ();
        Vec3 motion=new Vec3(nx/horizontal*step,dy,nz/horizontal*step);
        player.setYRot((float)Math.toDegrees(Math.atan2(-motion.x,motion.z)));
        player.move(MoverType.SELF,motion);
        double moved=Math.hypot(player.getX()-beforeX,player.getZ()-beforeZ);
        if(moved<Math.max(0.01D,step*0.2D)){
            order.stuckTicks++;
            if(order.stuckTicks>=4){order.path=List.of();order.lastPathTick=tick-25L;}
            if(order.stuckTicks>=20){
                player.setDeltaMovement(Vec3.ZERO);removeOrder(player);
                player.displayClientMessage(net.minecraft.network.chat.Component.literal("Приказ отменён: персонаж заблокирован препятствием или столкновением"),true);
                return;
            }
        }else order.stuckTicks=0;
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

    /** Walkable adjacent tile; never route into the target's occupied block/entity cell. */
    private static BlockPos approach(ServerPlayer player,ServerLevel level,double targetX,double targetZ){
        int tx=(int)Math.floor(targetX),tz=(int)Math.floor(targetZ);
        BlockPos best=null;double bestDistance=Double.POSITIVE_INFINITY;
        for(int[] d:new int[][]{{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}}){
            BlockPos candidate=surface(player,level,tx+d[0],tz+d[1]);if(candidate==null)continue;
            double distance=player.distanceToSqr(candidate.getX()+0.5,player.getY(),candidate.getZ()+0.5);
            if(distance<bestDistance){bestDistance=distance;best=candidate;}
        }
        return best;
    }

    private static List<BlockPos> findPath(ServerPlayer player,ServerLevel level,int goalX,int goalZ){
        int sx=(int)Math.floor(player.getX()),sz=(int)Math.floor(player.getZ());
        // Keep each server A* request comfortably inside the navigation horizon.
        // Distant player-body orders advance through these 16-block waypoints.
        int dx = goalX - sx, dz = goalZ - sz;
        int span = Math.max(Math.abs(dx), Math.abs(dz));
        if (span > 16) {
            goalX = sx + (int)Math.round(dx * (16.0D / span));
            goalZ = sz + (int)Math.round(dz * (16.0D / span));
        }
        BlockPos start=surface(player,level,sx,sz),goal=surface(player,level,goalX,goalZ);
        if(start==null||goal==null)return List.of();
        if(sx==goalX&&sz==goalZ)return List.of(start,goal);
        PriorityQueue<Node> open=new PriorityQueue<>(Comparator.comparingDouble(Node::f));
        Map<Long,Double> cost=new HashMap<>();Map<Long,BlockPos> came=new HashMap<>();
        cost.put(key(sx,sz),0.0);open.add(new Node(start,0,Math.hypot(goalX-sx,goalZ-sz)));
        BlockPos reached=null;int visited=0;int[][] dirs={{1,0},{-1,0},{0,1},{0,-1},{1,1},{1,-1},{-1,1},{-1,-1}};
        while(!open.isEmpty()&&visited++<MAX_VISITED){
            Node node=open.poll();BlockPos pos=node.pos();long current=key(pos.getX(),pos.getZ());
            if(node.g()>cost.getOrDefault(current,Double.POSITIVE_INFINITY)+1e-6)continue;
            if(pos.getX()==goalX&&pos.getZ()==goalZ){reached=pos;break;}
            for(int[] dir:dirs){
                int x=pos.getX()+dir[0],z=pos.getZ()+dir[1];BlockPos next=surface(player,level,x,z);
                if(next==null||Math.abs(next.getY()-pos.getY())>1)continue;
                // Do not cut diagonally through two touching collision faces.
                if(dir[0]!=0&&dir[1]!=0){
                    BlockPos sideX=surface(player,level,pos.getX()+dir[0],pos.getZ());
                    BlockPos sideZ=surface(player,level,pos.getX(),pos.getZ()+dir[1]);
                    if(sideX==null||sideZ==null||Math.abs(sideX.getY()-pos.getY())>1||Math.abs(sideZ.getY()-pos.getY())>1)continue;
                }
                double ng=node.g()+(dir[0]!=0&&dir[1]!=0?1.41421356:1.0)+Math.abs(next.getY()-pos.getY())*0.35;
                long k=key(x,z);if(ng>=cost.getOrDefault(k,Double.POSITIVE_INFINITY))continue;
                cost.put(k,ng);came.put(k,pos);open.add(new Node(next,ng,ng+Math.hypot(goalX-x,goalZ-z)));
            }
        }
        if(reached==null)return List.of();
        List<BlockPos> path=new ArrayList<>();BlockPos cursor=reached;path.add(cursor);
        while(cursor.getX()!=sx||cursor.getZ()!=sz){cursor=came.get(key(cursor.getX(),cursor.getZ()));if(cursor==null)return List.of();path.add(cursor);}
        Collections.reverse(path);return List.copyOf(path);
    }
    private static BlockPos surface(ServerPlayer player,ServerLevel level,int x,int z){
        BlockPos sample=new BlockPos(x,level.getMinBuildHeight()+1,z);if(!isChunkLoaded(level, sample))return null;
        int y=level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,x,z);
        if(y<=level.getMinBuildHeight()+1||y>=level.getMaxBuildHeight()-2)return null;
        BlockPos feet=new BlockPos(x,y,z);AABB box=player.getBoundingBox().move(x+0.5-player.getX(),y-player.getY(),z+0.5-player.getZ());
        if(!level.noCollision(player,box)||level.getBlockState(feet.below()).getCollisionShape(level,feet.below()).isEmpty())return null;
        return feet;
    }
    private static long key(int x,int z){return ((long)x<<32)^(z&0xffffffffL);}
}
