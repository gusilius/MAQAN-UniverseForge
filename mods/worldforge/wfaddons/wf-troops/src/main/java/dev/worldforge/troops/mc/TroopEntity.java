package dev.worldforge.troops.mc;

import dev.worldforge.mod.WorldAiDifficulty;
import dev.worldforge.troops.TroopDefs;
import dev.worldforge.troops.TroopProgression;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.projectile.Arrow;
import net.minecraft.world.entity.projectile.AbstractArrow;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.EnumSet;
import java.util.UUID;

/** Солдат. Сам ничего не решает: отряд (TroopController) задаёт точку, режим боя и цель; здесь только исполнение. */
public class TroopEntity extends PathfinderMob {
    public static final EntityDataAccessor<String> UNIT = SynchedEntityData.defineId(TroopEntity.class, EntityDataSerializers.STRING);
    public static final EntityDataAccessor<String> OWNER = SynchedEntityData.defineId(TroopEntity.class, EntityDataSerializers.STRING);
    public static final EntityDataAccessor<Integer> MORALE = SynchedEntityData.defineId(TroopEntity.class, EntityDataSerializers.INT);
    private static final UUID MORALE_MOD = UUID.fromString("5b0a8e0e-6c3d-4a0e-9d0a-0d1f6f0c7a11");
    private static final UUID INJURY_SPEED_MOD = UUID.fromString("c0b9d7b1-2b34-4c61-9b8a-91c2b6c43d2e");
    private static final UUID SUPPLY_DAMAGE_MOD = UUID.fromString("32a112a3-6a87-46ca-9d62-0a2c4b3bcf31");
    private static final UUID SUPPLY_SPEED_MOD = UUID.fromString("6f8d16a1-3e13-480f-b24f-9280a1c0fdb9");
    public static final EntityDataAccessor<String> SQUAD = SynchedEntityData.defineId(TroopEntity.class, EntityDataSerializers.STRING);
    public static final EntityDataAccessor<String> CHARACTER = SynchedEntityData.defineId(TroopEntity.class, EntityDataSerializers.STRING);
    public static final EntityDataAccessor<Integer> COMBAT_XP = SynchedEntityData.defineId(TroopEntity.class, EntityDataSerializers.INT);

    /** Режим боя во время приказа. */
    public enum Engage { NONE, RANGE, NEAR, FULL, LINE }

    // серверное состояние приказа
    public boolean hasDest;
    public double destX, destZ;
    public double destYaw = Double.NaN;
    public Engage engage = Engage.NEAR;
    /** Moving attack-move line leash; destination remains the member's persistent return slot. */
    public boolean hasEngageAnchor;
    public double engageAnchorX, engageAnchorZ;
    public UUID forced;                    // цель приказа "атаковать"
    public String realm = "";
    public int fortId;                     // защитник крепости (0 - полевой солдат)
    public int armyId;                     // из какой армии wf-army призван (0 - нанят за золото)
    /** Stable foreign key into wf-people.CharacterRegistry; empty when wf-people is absent. */
    /** Canonical global wf-people Character UUID; entity UUID identifies only this physical body. */
    public String characterId = "";
    /** Recruitment sets this until all stock/payments commit; legacy saved troops still bind on load. */
    public boolean deferCharacterBinding;
    /** Stable transaction owner for a troop created by a recoverable strategic muster. */
    public String deploymentOperationId = "";
    /** Exact strategic roster type this physical body was converted from. */
    public String strategicUnitId = "";
    private int cooldown, seek;
    private int combatXp;
    private TroopDefs.Unit def;

    public TroopEntity(EntityType<? extends TroopEntity> type, Level level) {
        super(type, level);
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder attributes() {
        return Mob.createMobAttributes().add(Attributes.MAX_HEALTH, 20).add(Attributes.MOVEMENT_SPEED, 0.25).add(Attributes.ATTACK_DAMAGE, 3)
                .add(Attributes.FOLLOW_RANGE, 48).add(Attributes.ARMOR, 0).add(Attributes.KNOCKBACK_RESISTANCE, 0.1);
    }

    @Override
    protected void defineSynchedData() {
        super.defineSynchedData();
        entityData.define(UNIT, "");
        entityData.define(OWNER, "");
        entityData.define(SQUAD, "");
        entityData.define(MORALE, 100);
        entityData.define(CHARACTER, "");
        entityData.define(COMBAT_XP, 0);
    }

    public String unitId() { return entityData.get(UNIT); }
    public String ownerId() { return entityData.get(OWNER); }
    /** Changes campaign allegiance without replacing the physical entity or its Character UUID. */
    public void setCampaignAllegiance(String owner, String newRealm, int newFortId) {
        if (level().isClientSide) throw new IllegalStateException("campaign allegiance is server-authoritative");
        entityData.set(OWNER, owner == null ? "" : owner);
        realm = newRealm == null ? "" : newRealm;
        fortId = Math.max(0, newFortId);
        armyId = 0;
    }
    public int moralePct() { return entityData.get(MORALE); }
    public void setMorale(int pct) { if (entityData.get(MORALE) != pct) entityData.set(MORALE, pct); }
    public String syncedCharacterId() { return entityData.get(CHARACTER); }
    public void setCharacterId(String id) {
        characterId=id==null?"":id;
        if(!level().isClientSide&&!characterId.equals(entityData.get(CHARACTER)))entityData.set(CHARACTER,characterId);
    }
    public int syncedCombatXp() { return entityData.get(COMBAT_XP); }
    private void syncCombatXp() {
        if(!level().isClientSide&&entityData.get(COMBAT_XP)!=combatXp)entityData.set(COMBAT_XP,combatXp);
    }
    public double dmgMult = 1;
    private static final UUID CAMPAIGN_SUPPORT_DAMAGE_MOD =
            UUID.fromString("c0a4f7b2-6d9e-4e31-9c21-7b6f2d8a1045");
    private double supplyCombatMultiplier = 1.0;
    private double supplyMovementMultiplier = 1.0;
    private double appliedSupplyCombatMultiplier = Double.NaN;
    private double appliedSupplyMovementMultiplier = Double.NaN;
    private double appliedDamageMultiplier = Double.NaN;
    private double appliedInjurySpeedFactor = Double.NaN;
    private double appliedCampaignSupportMultiplier = Double.NaN;
    /** Cached from the canonical Character; combat ticks must not resolve or lease NPCs repeatedly. */
    private double canonicalInjuryCombatMultiplier = 1.0;
    /** Last Character morale synchronized; prevents a per-controller-cycle UUID lease when unchanged. */
    private int canonicalCharacterMorale = -1;

    public int canonicalCharacterMorale() { return canonicalCharacterMorale; }
    public void setCanonicalCharacterMorale(int value) {
        canonicalCharacterMorale = Math.max(0, Math.min(100, value));
    }
    public double canonicalInjuryCombatMultiplier() { return canonicalInjuryCombatMultiplier; }
    public void setCanonicalInjuryCombatMultiplier(double value) {
        if (!Double.isFinite(value)) throw new IllegalArgumentException("injury multiplier must be finite");
        canonicalInjuryCombatMultiplier = Math.max(0.70, Math.min(1.0, value));
    }

    /** Applies operational ration readiness without overwriting morale or injury modifiers. */
    public void setSupplyReadiness(double combatMultiplier, double movementMultiplier) {
        if (!Double.isFinite(combatMultiplier) || !Double.isFinite(movementMultiplier))
            throw new IllegalArgumentException("supply multipliers must be finite");
        supplyCombatMultiplier = Math.max(0.65, Math.min(1.0, combatMultiplier));
        supplyMovementMultiplier = Math.max(0.70, Math.min(1.0, movementMultiplier));
        if (Double.isNaN(appliedSupplyCombatMultiplier) || Math.abs(supplyCombatMultiplier - appliedSupplyCombatMultiplier) > 0.001) {
            var attack = getAttribute(Attributes.ATTACK_DAMAGE);
            if (attack != null) {
                attack.removeModifier(SUPPLY_DAMAGE_MOD);
                if (Math.abs(supplyCombatMultiplier - 1.0) > 0.001)
                    attack.addTransientModifier(new AttributeModifier(SUPPLY_DAMAGE_MOD,
                            "wf_field_supply_combat", supplyCombatMultiplier - 1.0,
                            AttributeModifier.Operation.MULTIPLY_TOTAL));
            }
            appliedSupplyCombatMultiplier = supplyCombatMultiplier;
        }
        if (Double.isNaN(appliedSupplyMovementMultiplier) || Math.abs(supplyMovementMultiplier - appliedSupplyMovementMultiplier) > 0.001) {
            var speed = getAttribute(Attributes.MOVEMENT_SPEED);
            if (speed != null) {
                speed.removeModifier(SUPPLY_SPEED_MOD);
                if (Math.abs(supplyMovementMultiplier - 1.0) > 0.001)
                    speed.addTransientModifier(new AttributeModifier(SUPPLY_SPEED_MOD,
                            "wf_field_supply_mobility", supplyMovementMultiplier - 1.0,
                            AttributeModifier.Operation.MULTIPLY_TOTAL));
            }
            appliedSupplyMovementMultiplier = supplyMovementMultiplier;
        }
    }

    public double supplyCombatMultiplier() { return supplyCombatMultiplier; }
    public double supplyMovementMultiplier() { return supplyMovementMultiplier; }


    /** Множитель урона от морали и ауры командира: добавочный модификатор, чтобы не трогать базу типа. */
    public void setDamageMult(double m) {
        double injury=TroopsMod.injuryCombatMultiplier(this);
        double effective=m*injury;
        if (Double.isNaN(appliedDamageMultiplier) || Math.abs(effective - appliedDamageMultiplier) > 0.01) {
            var ai = getAttribute(Attributes.ATTACK_DAMAGE);
            if (ai != null) {
                ai.removeModifier(MORALE_MOD);
                if (Math.abs(effective - 1) > 0.01)
                    ai.addTransientModifier(new AttributeModifier(MORALE_MOD, "wf_morale_and_injury",
                            effective - 1, AttributeModifier.Operation.MULTIPLY_TOTAL));
            }
            appliedDamageMultiplier = effective;
        }
        double speedFactor = Math.max(0.70, injury);
        if (Double.isNaN(appliedInjurySpeedFactor) || Math.abs(speedFactor - appliedInjurySpeedFactor) > 0.01) {
            var speed = getAttribute(Attributes.MOVEMENT_SPEED);
            if (speed != null) {
                speed.removeModifier(INJURY_SPEED_MOD);
                if (Math.abs(speedFactor - 1) > 0.01)
                    speed.addTransientModifier(new AttributeModifier(INJURY_SPEED_MOD,
                            "wf_injury_mobility", speedFactor - 1, AttributeModifier.Operation.MULTIPLY_TOTAL));
            }
            appliedInjurySpeedFactor = speedFactor;
        }
        dmgMult = effective;
    }

    /**
     * Applies the contribution of unmaterialized campaign reinforcements without
     * overwriting morale, injury or supply modifiers. Reasserted by the campaign
     * runtime while this troop belongs to an active mixed battle.
     */
    public void setCampaignSupportDamageMultiplier(double multiplier) {
        if (!Double.isFinite(multiplier) || multiplier < 1.0 || multiplier > 1.35)
            throw new IllegalArgumentException("campaign support multiplier must be in [1.0, 1.35]");
        if (Math.abs(multiplier - appliedCampaignSupportMultiplier) <= 0.001) return;
        var attack = getAttribute(Attributes.ATTACK_DAMAGE);
        if (attack == null) return;
        attack.removeModifier(CAMPAIGN_SUPPORT_DAMAGE_MOD);
        if (multiplier > 1.001)
            attack.addTransientModifier(new AttributeModifier(CAMPAIGN_SUPPORT_DAMAGE_MOD,
                    "wf_campaign_virtual_support", multiplier - 1.0,
                    AttributeModifier.Operation.MULTIPLY_TOTAL));
        appliedCampaignSupportMultiplier = multiplier;
    }

    /** Враги вокруг точки: {число, центрX, центрZ}; сохранено для прежних потребителей. */
    public double[] enemiesAround(double cx, double cz, double r) {
        AABB box = new AABB(cx - r, getY() - 8, cz - r, cx + r, getY() + 8, cz + r);
        double sx = 0, sz = 0;
        int n = 0;
        for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class, box, this::isEnemy)) {
            sx += e.getX(); sz += e.getZ(); n++;
        }
        return n == 0 ? new double[]{0, cx, cz} : new double[]{n, sx / n, sz / n};
    }

    /**
     * Tactical snapshot: {count, centroidX, centroidZ, flankCount, priorityX, priorityZ}.
     * Flank pressure is measured against the formation's forward axis, not each
     * soldier's current look direction. The nearest visible enemy is the immediate
     * target; the centroid remains the reference for force ratio and withdrawal.
     */
    public double[] tacticalEnemiesAround(double cx, double cz, double r, double formationYawDegrees) {
        AABB box = new AABB(cx - r, getY() - 8, cz - r, cx + r, getY() + 8, cz + r);
        double yaw = Math.toRadians(formationYawDegrees);
        double forwardX = -Math.sin(yaw), forwardZ = Math.cos(yaw);
        double rightX = Math.cos(yaw), rightZ = Math.sin(yaw);
        double sx = 0, sz = 0, nearestDistance = Double.POSITIVE_INFINITY;
        double nearestX = cx, nearestZ = cz;
        int count = 0, flankCount = 0;
        for (LivingEntity enemy : level().getEntitiesOfClass(LivingEntity.class, box, this::isEnemy)) {
            double dx = enemy.getX() - cx, dz = enemy.getZ() - cz;
            double forward = dx * forwardX + dz * forwardZ;
            double lateral = dx * rightX + dz * rightZ;
            double distance = dx * dx + dz * dz;
            sx += enemy.getX();
            sz += enemy.getZ();
            count++;
            if (forward < 0 || Math.abs(lateral) > Math.abs(forward) * 0.65) flankCount++;
            if (distance < nearestDistance) {
                nearestDistance = distance;
                nearestX = enemy.getX();
                nearestZ = enemy.getZ();
            }
        }
        if (count == 0) return new double[]{0, cx, cz, 0, cx, cz};
        return new double[]{count, sx / count, sz / count, flankCount, nearestX, nearestZ};
    }

    public String squadId() { return entityData.get(SQUAD); }
    public void setSquadId(String s) { entityData.set(SQUAD, s); }
    public TroopDefs.Unit def() { return def; }
    public int combatXp() { return combatXp; }
    public void setCombatXpFromCharacter(long xp) {
        combatXp=(int)Math.max(0,Math.min(TroopProgression.MAX_XP,xp));
        syncCombatXp();
    }
    public int veteranRank() { return TroopProgression.rank(combatXp); }
    public void awardCombatXp(int amount) {
        int before = veteranRank();
        combatXp = TroopProgression.addXp(combatXp, amount);
        syncCombatXp();
        TroopsMod.syncPerson(this);
        if (veteranRank() > before && def != null) {
            float oldHealth = getHealth();
            double oldMax = getMaxHealth();
            setup(def, ownerId());
            setHealth((float) Math.min(getMaxHealth(), oldHealth + Math.max(0, getMaxHealth() - oldMax)));
        }
    }

    /** Применяет тип: здоровье, урон, скорость, броня, снаряжение. */
    public void setup(TroopDefs.Unit u, String owner) {
        this.def = u;
        entityData.set(UNIT, u.id());
        entityData.set(OWNER, owner);
        int veteran = veteranRank();
        getAttribute(Attributes.MAX_HEALTH).setBaseValue(u.hp() * TroopProgression.healthMultiplier(veteran));
        getAttribute(Attributes.ATTACK_DAMAGE).setBaseValue(u.dmg() * TroopProgression.damageMultiplier(veteran));
        getAttribute(Attributes.MOVEMENT_SPEED).setBaseValue(0.25 * u.speed());
        getAttribute(Attributes.ARMOR).setBaseValue(u.armor() + TroopProgression.armorBonus(veteran));
        getAttribute(Attributes.FOLLOW_RANGE).setBaseValue(Math.max(32, u.sight() + 8));
        setHealth((float) (u.hp() * TroopProgression.healthMultiplier(veteran)));
        equip(EquipmentSlot.MAINHAND, u.weapon());
        equip(EquipmentSlot.OFFHAND, u.offhand());
        equip(EquipmentSlot.HEAD, u.head());
        equip(EquipmentSlot.CHEST, u.chest());
        equip(EquipmentSlot.LEGS, u.legs());
        equip(EquipmentSlot.FEET, u.feet());
        setCustomName(net.minecraft.network.chat.Component.literal(u.name()));
        setCustomNameVisible(false);
        for (EquipmentSlot s : EquipmentSlot.values()) setDropChance(s, 0f);
    }

    private void equip(EquipmentSlot slot, String id) {
        if (id == null || id.isEmpty()) return;
        Item it = ForgeRegistries.ITEMS.getValue(ResourceLocation.tryParse(id));
        if (it != null && it != net.minecraft.world.item.Items.AIR) setItemSlot(slot, new ItemStack(it));
    }

    @Override
    public void addAdditionalSaveData(CompoundTag t) {
        super.addAdditionalSaveData(t);
        t.putString("wf_unit", unitId());
        t.putString("wf_owner", ownerId());
        t.putString("wf_squad", squadId());
        t.putString("wf_realm", realm);
        t.putInt("wf_army", armyId);
        t.putInt("wf_fort", fortId);
        t.putInt("wf_combat_xp", combatXp);
        t.putString("wf_character", characterId == null ? "" : characterId);
        t.putString("wf_deployment_operation", deploymentOperationId == null ? "" : deploymentOperationId);
        t.putString("wf_strategic_unit", strategicUnitId == null ? "" : strategicUnitId);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag t) {
        super.readAdditionalSaveData(t);
        realm = t.getString("wf_realm");
        armyId = t.getInt("wf_army");
        fortId = t.getInt("wf_fort");
        combatXp = Math.max(0, Math.min(TroopProgression.MAX_XP, t.getInt("wf_combat_xp")));
        setCharacterId(t.getString("wf_character"));
        deploymentOperationId = t.getString("wf_deployment_operation");
        strategicUnitId = t.getString("wf_strategic_unit");
        syncCombatXp();
        TroopDefs.Unit u = TroopsMod.DEFS.units.get(t.getString("wf_unit"));
        if (u != null) {
            float hp = getHealth();
            setup(u, t.getString("wf_owner"));
            setHealth((float) Math.min(hp <= 0 ? getMaxHealth() : hp, getMaxHealth()));
        } else entityData.set(OWNER, t.getString("wf_owner"));
        entityData.set(SQUAD, t.getString("wf_squad"));
    }

    @Override
    protected void registerGoals() {
        if (getNavigation() instanceof GroundPathNavigation g) {
            g.setCanOpenDoors(true);
            g.setCanPassDoors(true);
            g.setCanFloat(true);
        }
        goalSelector.addGoal(0, new FloatGoal(this));
        goalSelector.addGoal(1, new OpenDoorGoal(this, true));
        goalSelector.addGoal(2, new Brain(this));
    }

    @Override
    public boolean removeWhenFarAway(double d) { return false; }

    @Override
    protected void actuallyHurt(DamageSource source,float amount) {
        super.actuallyHurt(source,amount);
        if(!level().isClientSide&&isAlive()&&amount>=1.5f){
            int severity=amount>=8.0f?3:amount>=4.0f?2:1;
            TroopsMod.recordInjury(this,severity,source.getMsgId());
        }
    }

    @Override
    public void die(DamageSource src) {
        if (!level().isClientSide && !TroopsMod.onDeath(this, src)) {
            // Keep the physical body until the canonical Character death and estate are durable.
            setHealth(1.0F);
            setInvulnerable(true);
            return;
        }
        super.die(src);
    }

    // ---- враги ----
    boolean isEnemy(LivingEntity e) {
        if (e == this || !e.isAlive()) return false;
        if (e instanceof TroopEntity t) return !t.ownerId().equals(ownerId()) && t.hostileTo(this);
        return e instanceof Enemy;
    }

    /** Чужие отряды враждебны, если по ним отдан прямой приказ, это защитники и враги крепости или их государства воюют (свойство «enemies» государства). */
    boolean hostileTo(TroopEntity o) {
        if (o == null) return false;
        // Temporary battle-test armies share a private encounter realm. This
        // makes every opposing member mutually targetable without editing world diplomacy.
        if (realm != null && realm.startsWith("wf_ai_test:")
                && realm.equals(o.realm) && !ownerId().equals(o.ownerId())) return true;
        return (o.forced != null && o.forced.equals(getUUID()))
                || (forced != null && forced.equals(o.getUUID()))
                || TroopsMod.fortHostile(this, o) || TroopsMod.atWar(realm, o.realm);
    }

    private LivingEntity findTarget(double radius) {
        AABB box = getBoundingBox().inflate(radius, 6, radius);
        LivingEntity best = null;
        double bd = Double.MAX_VALUE;
        for (LivingEntity e : level().getEntitiesOfClass(LivingEntity.class, box, this::isEnemy)) {
            double d = distanceToSqr(e);
            if (d < bd && d <= radius * radius) { bd = d; best = e; }
        }
        return best;
    }

    private LivingEntity forcedTarget() {
        if (forced == null || !(level() instanceof net.minecraft.server.level.ServerLevel sl)) return null;
        net.minecraft.world.entity.Entity e = sl.getEntity(forced);
        return e instanceof LivingEntity le && le.isAlive() ? le : null;
    }

    private void shoot(LivingEntity target) {
        Arrow a = new Arrow(level(), this);
        double dx = target.getX() - getX(), dy = target.getEyeY() - 0.2 - a.getY(), dz = target.getZ() - getZ(), h = Math.sqrt(dx * dx + dz * dz);
        a.setBaseDamage(Math.max(0.5, (def == null ? 1.5 : def.dmg() * TroopProgression.damageMultiplier(veteranRank()) / 3.0) * dmgMult));
        a.pickup = AbstractArrow.Pickup.DISALLOWED;
        a.shoot(dx, dy + h * 0.2, dz, 1.7f, 3.0f);
        level().addFreshEntity(a);
        awardCombatXp(1);
        playSound(net.minecraft.sounds.SoundEvents.SKELETON_SHOOT, 1f, 1f / (random.nextFloat() * 0.4f + 0.8f));
        swing(net.minecraft.world.InteractionHand.MAIN_HAND);
    }

    /** Один мозг: идти к точке отряда / драться по режиму боя. */
    public static NavigationStats navigationStats() { return Brain.navigationStats(); }

    static final class Brain extends Goal {
        private final TroopEntity m;
        private LivingEntity target;
        private int repath;
        private BlockPos lastNavigationTarget;
        private UUID lastNavigationEntity;
        private double lastNavigationSpeed = Double.NaN;
        private double lastDesiredX = Double.NaN;
        private double lastDesiredZ = Double.NaN;
        private UUID lastDesiredEntity;
        private boolean activeBrain;
        private static long navigationRequests;
        private static long navigationSkips;
        private static int activeBrains;

        Brain(TroopEntity m) { this.m = m; setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK)); }

        @Override public void start() {
            if (!m.level().isClientSide && !activeBrain) {
                activeBrain = true;
                activeBrains++;
            }
        }

        @Override public void stop() {
            if (activeBrain) {
                activeBrain = false;
                activeBrains = Math.max(0, activeBrains - 1);
            }
            lastNavigationTarget = null;
            lastNavigationEntity = null;
            lastNavigationSpeed = Double.NaN;
        }

        private void stopNavigation() {
            if (!m.getNavigation().isDone()) m.getNavigation().stop();
            lastNavigationTarget = null;
            lastNavigationEntity = null;
            lastNavigationSpeed = Double.NaN;
            lastDesiredX = Double.NaN;
            lastDesiredZ = Double.NaN;
            lastDesiredEntity = null;
        }

        private void requestNavigation(BlockPos destination, UUID entityId, double speed,
                                       double x, double z) {
            if (destination.equals(lastNavigationTarget)
                    && java.util.Objects.equals(entityId, lastNavigationEntity)
                    && Math.abs(speed - lastNavigationSpeed) < 0.001
                    && !m.getNavigation().isDone()) {
                navigationSkips++;
                return;
            }
            m.getNavigation().moveTo(x, destination.getY(), z, speed);
            lastNavigationTarget = destination.immutable();
            lastNavigationEntity = entityId;
            lastNavigationSpeed = speed;
            navigationRequests++;
        }

        static NavigationStats navigationStats() {
            return new NavigationStats(navigationRequests, navigationSkips, activeBrains);
        }

        @Override public boolean canUse() { return true; }
        @Override public boolean canContinueToUse() { return true; }

        @Override
        public void tick() {
            if (m.level().isClientSide) return;
            if (m.cooldown > 0) m.cooldown--;
            TroopDefs.Unit d = m.def;
            boolean ranged = d != null && d.range() >= 6 && (d.role().equals("ranged") || d.role().equals("cavalry") || d.role().equals("siege"));
            double reach = d == null ? 2.5 : d.range();
            LivingEntity forced = m.forcedTarget();
            if (forced != null) target = forced;
            else if (target == null || !target.isAlive() || m.distanceToSqr(target) > 60 * 60) target = null;

            // A newly assigned destination/attack target bypasses the ordinary
            // repath throttle. Small sub-block drift is ignored to prevent path churn.
            double desiredX = m.hasDest ? m.destX : Double.NaN;
            double desiredZ = m.hasDest ? m.destZ : Double.NaN;
            UUID desiredEntity = forced == null ? null : forced.getUUID();
            boolean destinationChanged = desiredEntity != null
                    ? !desiredEntity.equals(lastDesiredEntity)
                    : lastDesiredEntity != null;
            if (!destinationChanged && Double.isFinite(desiredX) && Double.isFinite(desiredZ)) {
                double dx = desiredX - lastDesiredX, dz = desiredZ - lastDesiredZ;
                destinationChanged = !Double.isFinite(lastDesiredX) || !Double.isFinite(lastDesiredZ)
                        || dx * dx + dz * dz >= 0.25D * 0.25D;
            } else if (!Double.isFinite(desiredX) || !Double.isFinite(desiredZ)) {
                destinationChanged |= Double.isFinite(lastDesiredX) || Double.isFinite(lastDesiredZ);
            }
            if (destinationChanged) {
                repath = 0;
                // Invalidate the old path signature as well: a new point may be
                // inside the same block, which must still receive the new order now.
                lastNavigationTarget = null;
                lastNavigationEntity = null;
                lastNavigationSpeed = Double.NaN;
                lastDesiredX = desiredX;
                lastDesiredZ = desiredZ;
                lastDesiredEntity = desiredEntity;
            }
            if (forced == null && m.engage != Engage.NONE && (target == null || --m.seek <= 0)) {
                m.seek = WorldAiDifficulty.reactionInterval(10);
                double r = switch (m.engage) {
                    case RANGE -> reach + 0.5;
                    case NEAR -> Math.min(14, d == null ? 14 : d.sight());
                    case LINE -> Math.min(8.0D, d == null ? 8.0D : Math.max(3.0D, d.sight() * 0.35D));
                    default -> d == null ? 24 : d.sight();
                };
                target = m.findTarget(r);
            }
            if (forced == null && m.engage == Engage.NONE) target = null;
            if (forced == null && m.engage == Engage.LINE && target != null && m.hasDest
                    && !dev.worldforge.troops.Formations.withinLeash(
                    m.hasEngageAnchor ? m.engageAnchorX : m.destX,
                    m.hasEngageAnchor ? m.engageAnchorZ : m.destZ,
                    target.getX(), target.getZ(), Math.max(4.0D, d == null ? 6.0D : d.sight() * 0.45D))) {
                target = null;
            }
            boolean mustMove = m.hasDest && (m.engage == Engage.NONE || target == null);
            if (target != null && !mustMove) {
                double dist = Math.sqrt(m.distanceToSqr(target));
                m.getLookControl().setLookAt(target, 30, 30);
                if (ranged) {
                    if (dist <= reach && m.hasLineOfSight(target)) {
                        stopNavigation();
                        if (m.cooldown <= 0) { m.cooldown = 28; m.shoot(target); }
                    } else if (m.engage != Engage.RANGE && --repath <= 0) {
                        repath = 8;
                        BlockPos destination = BlockPos.containing(target.getX(), target.getY(), target.getZ());
                        requestNavigation(destination, target.getUUID(), 1.0, target.getX(), target.getZ());
                    }
                } else {
                    if (dist <= reach + target.getBbWidth() / 2) {
                        stopNavigation();
                        if (m.cooldown <= 0) { m.cooldown = 20; m.swing(net.minecraft.world.InteractionHand.MAIN_HAND); if (m.doHurtTarget(target)) m.awardCombatXp(target.isAlive() ? 2 : 10); }
                    } else if (m.engage != Engage.RANGE && --repath <= 0) {
                        repath = 8;
                        BlockPos destination = BlockPos.containing(target.getX(), target.getY(), target.getZ());
                        requestNavigation(destination, target.getUUID(), 1.15, target.getX(), target.getZ());
                    }
                }
                return;
            }
            if (m.hasDest) {
                double dx = m.destX - m.getX(), dz = m.destZ - m.getZ();
                if (dx * dx + dz * dz > 1.0) {
                    if (--repath <= 0) {
                        repath = 10;
                        int y = m.level().getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (int) Math.floor(m.destX), (int) Math.floor(m.destZ));
                        BlockPos destination = BlockPos.containing(m.destX, y, m.destZ);
                        requestNavigation(destination, null, 1.0, m.destX, m.destZ);
                    }
                } else {
                    stopNavigation();
                    if (!Double.isNaN(m.destYaw)) {
                        float yaw = (float) m.destYaw;
                        m.setYRot(yaw); m.setYHeadRot(yaw); m.yBodyRot = yaw;
                    }
                }
            } else stopNavigation();
        }
    }

    public record NavigationStats(long requests, long skippedDuplicateRequests, int activeBrains) {
    }
}
