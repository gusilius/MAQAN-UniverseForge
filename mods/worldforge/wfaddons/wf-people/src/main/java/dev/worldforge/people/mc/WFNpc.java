package dev.worldforge.people.mc;

import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.mod.api.SimulationLod;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterInventory;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.LookAtPlayerGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.target.HurtByTargetGoal;
import net.minecraft.world.entity.ai.goal.RandomLookAroundGoal;
import net.minecraft.world.entity.ai.goal.RandomStrollGoal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;

import java.util.Map;
import java.util.EnumSet;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Тело персонажа: только изображение. Истина о человеке лежит в CharacterRegistry, здесь хранится лишь id. */
public class WFNpc extends PathfinderMob {
    private static final EntityDataAccessor<Integer> VARIANT = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<String> OWNER = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final EntityDataAccessor<String> CHARACTER = SynchedEntityData.defineId(WFNpc.class, EntityDataSerializers.STRING);
    private static final double LEASH = 12.0;

    private String charId = "";
    private int postX, postZ;
    private boolean hasPost;
    private String ownerId="";
    private BlockPos commandedBlock;
    private int commandedBlockMode; // 1 chop, 2 place from equipped BlockItem
    private boolean hasCommandedMove;
    private double commandedMoveX, commandedMoveZ;

    public WFNpc(EntityType<? extends WFNpc> type, Level level) {
        super(type, level);
        setInvulnerable(true);
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder attributes() {
        return PathfinderMob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 20.0)
                .add(Attributes.MOVEMENT_SPEED, 0.25);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        this.entityData.define(VARIANT, 0);
        this.entityData.define(OWNER, "");
        this.entityData.define(CHARACTER, "");
    }

    public int variant() { return this.entityData.get(VARIANT); }

    /** Map-local registry key retained for wf-people internal lookups and legacy compatibility. */
    public String characterId() { return charId; }
    /** Stable world-wide identity used by RTS, maps, UI and cross-module integrations. */
    public String globalCharacterId() { return this.entityData.get(CHARACTER); }
    /** Compatibility alias for integrations that consume synchronized Character identity. */
    public String syncedCharacterId() { return globalCharacterId(); }
    public String ownerId() { return this.entityData.get(OWNER); }
    public void setOwnerId(String owner) {
        ownerId=owner==null?"":owner;
        this.entityData.set(OWNER,ownerId);
    }

    public void setPost(int x, int z) {
        postX = x;
        postZ = z;
        hasPost = true;
    }

    /** Привязывает тело к персонажу: имя, облик. */
    public void bind(Character c) {
        // Keep the map-local key for this body's local registry lookups and old-save compatibility.
        // Every cross-module/client-facing reference must use the stable world-wide UUID.
        charId = c.id;
        String globalCharacterId = c.globalId == null ? "" : c.globalId;
        if (!level().isClientSide && !globalCharacterId.equals(this.entityData.get(CHARACTER)))
            this.entityData.set(CHARACTER, globalCharacterId);
        this.entityData.set(VARIANT, "f".equals(c.gender) ? 1 : 0);
        setCustomName(Component.literal(PeopleMod.label(c)));
        setCustomNameVisible(true);
        syncEquipment(c);
    }

    /** Server-side RTS order: use vanilla path navigation rather than teleporting the NPC. */
    public boolean commandMove(double x,double z){
        if(level().isClientSide||!Double.isFinite(x)||!Double.isFinite(z))return false;
        int bx=(int)Math.floor(x),bz=(int)Math.floor(z);
        BlockPos sample=new BlockPos(bx,level().getMinBuildHeight()+1,bz);
        if(!level().hasChunkAt(sample))return false;
        commandedBlock=null;commandedBlockMode=0;setTarget(null);
        commandedMoveX=x;commandedMoveZ=z;hasCommandedMove=true;
        getNavigation().stop();
        return true;
    }
    public boolean commandAttack(String entityUuid){
        if(level().isClientSide||entityUuid==null)return false;
        try{
            java.util.UUID id=java.util.UUID.fromString(entityUuid);
            net.minecraft.world.entity.Entity target=((ServerLevel)level()).getEntity(id);
            if(target instanceof net.minecraft.world.entity.LivingEntity living&&living.isAlive()&&living!=this){
                hasCommandedMove=false;commandedBlock=null;commandedBlockMode=0;
                setTarget(living);getNavigation().moveTo(living,1.0);
                return true;
            }
        }catch(RuntimeException ignored){}
        return false;
    }
    public void commandStop(){
        if(level().isClientSide)return;
        hasCommandedMove=false;commandedBlock=null;commandedBlockMode=0;
        setTarget(null);getNavigation().stop();
    }
    public boolean commandBlock(int x,int y,int z,int mode){
        if(level().isClientSide||mode<1||mode>2)return false;
        BlockPos target=new BlockPos(x,y,z);
        if(!level().hasChunkAt(target))return false;
        commandedBlock=target;commandedBlockMode=mode;setTarget(null);
        BlockPos approach=null;double best=Double.POSITIVE_INFINITY;
        for(int[] d:new int[][]{{1,0},{-1,0},{0,1},{0,-1}}){
            int ax=x+d[0],az=z+d[1];
            if(!level().hasChunkAt(new BlockPos(ax,level().getMinBuildHeight()+1,az)))continue;
            int ay=level().getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES,ax,az);
            BlockPos candidate=new BlockPos(ax,ay,az);
            double distance=distanceToSqr(ax+0.5,ay,az+0.5);
            if(distance<best){best=distance;approach=candidate;}
        }
        if(approach==null){commandStop();return false;}
        commandedMoveX=approach.getX()+0.5;commandedMoveZ=approach.getZ()+0.5;
        hasCommandedMove=true;getNavigation().stop();
        return true;
    }
    private void tickCommandedBlock(ServerLevel level){
        if(commandedBlock==null)return;
        if(!level.hasChunkAt(commandedBlock)){commandStop();return;}
        if(distanceToSqr(Vec3.atCenterOf(commandedBlock))>16.0)return;
        BlockPos target=commandedBlock;int mode=commandedBlockMode;
        commandedBlock=null;commandedBlockMode=0;hasCommandedMove=false;getNavigation().stop();
        if(mode==1)level.destroyBlock(target,true,this);
        else if(mode==2){
            BlockPos place=target.above();
            if(getMainHandItem().getItem() instanceof net.minecraft.world.item.BlockItem block
                    &&level.getBlockState(place).canBeReplaced()){
                var state=block.getBlock().defaultBlockState();
                if(state.canSurvive(level,place)&&level.setBlock(place,state,3)
                        &&!getMainHandItem().isEmpty())getMainHandItem().shrink(1);
            }
        }
    }

    /** The Character owns equipment; this entity only renders the saved slots. */
    private void syncEquipment(Character character) {
        Map<String, EquipmentSlot> slots = Map.of(
                "head", EquipmentSlot.HEAD, "chest", EquipmentSlot.CHEST,
                "legs", EquipmentSlot.LEGS, "feet", EquipmentSlot.FEET,
                "mainhand", EquipmentSlot.MAINHAND, "offhand", EquipmentSlot.OFFHAND);
        Map<String, CharacterInventory.Item> saved = CharacterInventory.equipment(character);
        for (Map.Entry<String, EquipmentSlot> entry : slots.entrySet()) {
            CharacterInventory.Item item = saved.get(entry.getKey());
            ItemStack stack = ItemStack.EMPTY;
            if (item != null) {
                try {
                    if (!item.data().isBlank()) {
                        CompoundTag tag = TagParser.parseTag(item.data());
                        stack = tag.contains("id") ? ItemStack.of(tag) : ItemStack.EMPTY;
                    }
                } catch (Exception ignored) { stack = ItemStack.EMPTY; }
                if (stack.isEmpty()) {
                    ResourceLocation id = ResourceLocation.tryParse(item.id());
                    if (id != null) {
                        net.minecraft.world.item.Item registered = BuiltInRegistries.ITEM.get(id);
                        if (registered != net.minecraft.world.item.Items.AIR)
                            stack = new ItemStack(registered, item.count());
                    }
                    if (!stack.isEmpty() && !item.data().isBlank()) try {
                        CompoundTag tag = TagParser.parseTag(item.data());
                        if (!tag.contains("id")) stack.setTag(tag);
                    } catch (Exception ignored) { /* malformed optional NBT does not erase the item */ }
                }
            }
            setItemSlot(entry.getValue(), stack);
        }
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(1, new MeleeAttackGoal(this,1.0,true));
        // Manual RTS destinations reserve MOVE so autonomous stroll cannot overwrite them.
        this.goalSelector.addGoal(2, new ManualMoveGoal(this));
        this.goalSelector.addGoal(3, new LookAtPlayerGoal(this, Player.class, 8.0F));
        this.goalSelector.addGoal(4, new PostStrollGoal(this));
        this.goalSelector.addGoal(5, new RandomLookAroundGoal(this));
        this.targetSelector.addGoal(1,new HurtByTargetGoal(this));
    }

    /** Holds a player-issued path above autonomous strolling until the order is reached. */
    private static final class ManualMoveGoal extends Goal {
        private final WFNpc npc;
        private int repath;
        private int failedPaths;

        ManualMoveGoal(WFNpc npc) {
            this.npc = npc;
            setFlags(EnumSet.of(Flag.MOVE));
        }

        @Override public boolean canUse() {
            return npc.hasCommandedMove && npc.getTarget() == null && npc.isAlive();
        }

        @Override public boolean canContinueToUse() { return canUse(); }

        @Override public void start() { repath = 0; failedPaths = 0; }

        @Override public void tick() {
            if (!(npc.level() instanceof ServerLevel level)) return;
            int x = net.minecraft.util.Mth.floor(npc.commandedMoveX);
            int z = net.minecraft.util.Mth.floor(npc.commandedMoveZ);
            BlockPos sample = new BlockPos(x, level.getMinBuildHeight() + 1, z);
            if (!level.hasChunkAt(sample)) {
                npc.hasCommandedMove = false;
                npc.getNavigation().stop();
                return;
            }
            double dx = npc.commandedMoveX - npc.getX();
            double dz = npc.commandedMoveZ - npc.getZ();
            if (dx * dx + dz * dz <= 2.25D) {
                npc.hasCommandedMove = false;
                npc.getNavigation().stop();
                return;
            }
            if (--repath <= 0 || npc.getNavigation().isDone()) {
                repath = 10;
                int y = level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                if (!npc.getNavigation().moveTo(npc.commandedMoveX, y, npc.commandedMoveZ, 1.0D)) {
                    if (++failedPaths >= 3) {
                        npc.hasCommandedMove = false;
                        npc.getNavigation().stop();
                    }
                } else failedPaths = 0;
            }
        }

        @Override public void stop() {
            if (npc.getTarget() != null) npc.getNavigation().stop();
        }
    }

    /** Гуляет недалеко от своего поста. */
    private static final class PostStrollGoal extends RandomStrollGoal {
        private final WFNpc npc;

        PostStrollGoal(WFNpc npc) {
            super(npc, 0.6, 120);
            this.npc = npc;
        }

        @Override
        protected Vec3 getPosition() {
            Vec3 v = DefaultRandomPos.getPos(this.mob, 6, 3);
            if (!npc.hasPost) return v;
            double dx = npc.getX() - npc.postX, dz = npc.getZ() - npc.postZ;
            if (dx * dx + dz * dz > LEASH * LEASH) return new Vec3(npc.postX + 0.5, npc.getY(), npc.postZ + 0.5);
            if (v == null) return null;
            double vx = v.x - npc.postX, vz = v.z - npc.postZ;
            return vx * vx + vz * vz > LEASH * LEASH ? null : v;
        }
    }

    @Override
    public boolean removeWhenFarAway(double distance) { return false; }

    @Override
    public InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (!this.level().isClientSide && player instanceof ServerPlayer sp) PeopleMod.interact(sp, this);
        return InteractionResult.sidedSuccess(this.level().isClientSide);
    }

    /** Раз в 5 секунд: тело исчезает, если рядом нет игроков или персонаж умер/неизвестен; иначе обновляет имя. */
    @Override
    protected void customServerAiStep() {
        super.customServerAiStep();
        if (!(this.level() instanceof ServerLevel sl)) return;
        tickCommandedBlock(sl);
        if (this.tickCount % 100 != 7) return;
        if (!SimulationLod.shouldRetainPeople(sl.dimension().location().toString(), getX(), getZ())) {
            discard();
            return;
        }
        CharacterRegistry reg = PeopleMod.peek(sl);
        if (reg == null) return;
        try (CharacterAccessService.Lease lease = reg.access().acquire(charId)) {
            if (lease == null || !lease.get().alive) {
                discard();
                return;
            }
            bind(lease.get());
        }
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putString("wf_char", charId); // legacy/map-local lookup key
        tag.putString("wf_global_char", globalCharacterId()); // canonical cross-system identity
        tag.putString("wf_owner",ownerId());
        tag.putBoolean("wf_has_post", hasPost);
        tag.putInt("wf_post_x", postX);
        tag.putInt("wf_post_z", postZ);
        tag.putInt("wf_variant", variant());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        charId = tag.getString("wf_char");
        // Older entity saves only have wf_char (the local ID). Do not publish that as a UUID;
        // the next authoritative registry bind will repopulate the canonical synchronized ID.
        String globalCharacterId = tag.getString("wf_global_char");
        this.entityData.set(CHARACTER, globalCharacterId);
        ownerId=tag.getString("wf_owner");
        this.entityData.set(OWNER,ownerId);
        hasPost = tag.getBoolean("wf_has_post");
        postX = tag.getInt("wf_post_x");
        postZ = tag.getInt("wf_post_z");
        this.entityData.set(VARIANT, tag.getInt("wf_variant"));
    }
}
