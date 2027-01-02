package dev.worldforge.troops.mc;

import dev.worldforge.troops.Squads;
import dev.worldforge.troops.Formations;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.network.chat.Component;
import dev.worldforge.mod.api.ActionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.goal.Goal;
import java.util.EnumSet;
import java.util.Map;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import java.util.UUID;

/**
 * Adapter for existing vanilla and third-party Mob instances.
 *
 * It never replaces an entity with TroopEntity: the original EntityType, renderer,
 * attributes, equipment, AI goals, capabilities and UUID remain owned by its mod.
 * Only entities explicitly adopted into a WorldForge roster are commanded here.
 */
public final class ExternalMobController {
    private static final String ROOT = "wf_army_member";
    private static final String OWNER = "owner";
    private static final String SQUAD = "squad";
    private static final String ROLE = "role";
    private static final String LAST_ORDER = "last_order";
    private static final String PROFILE = "behavior_profile";
    private static final String CONTROL_MODE = "control_mode";
    private static final String CONTROL_VANILLA = "VANILLA";
    private static final String CONTROLLED = "WORLD_FORGE_CONTROLLED";
    private static final String CONTROL_UNSUPPORTED = "UNSUPPORTED";
    private static final String DIRECT_ORDER = "direct_order";
    private static final String QUEUED_ORDERS = "queued_orders";
    private static final String FORMATION_TARGET = "formation_target";
    private static final String MOVEMENT_FEEDBACK = "movement_feedback";
    private static final String FAILED_WAYPOINTS = "failed_waypoints";
    private static final String LAST_WAYPOINT = "last_waypoint";
    private static final String PATROL_ORIGIN_X = "patrol_origin_x";
    private static final String PATROL_ORIGIN_Z = "patrol_origin_z";
    private static final String PATROL_DESTINATION_X = "patrol_destination_x";
    private static final String PATROL_DESTINATION_Z = "patrol_destination_z";
    private static final String PATROL_RETURNING = "patrol_returning";
    private static final String PARRY_STUN_UNTIL = "parry_stunned_until";
    private record CommandLease(CommandGoal movement, CommandTargetGoal targeting) {}
    private static final Map<UUID, CommandLease> COMMAND_GOALS = new ConcurrentHashMap<>();
    private static final Map<UUID, AutonomousCombatGoal> AUTONOMOUS_GOALS = new ConcurrentHashMap<>();
    private static int activeCommandMovementGoals;
    private static int activeCommandTargetGoals;
    private record DirectInput(UUID unitId, double x, double z, float yaw, long lastTick, UUID attackTarget, int flags) {}
    private static final Map<UUID, DirectInput> DIRECT_INPUTS = new ConcurrentHashMap<>();
    private static final String DIRECT_CONTROL = "wf_troops_direct_control";

    /** Server-authoritative takeover lease. It never edits the squad order or roster. */
    static ActionResult directControl(ServerPlayer player, OrderPacket packet) {
        if (player == null || packet == null || packet.action() != OrderPacket.DIRECT_CONTROL
                || packet.ids().size() != 1) return ActionResult.fail("Неверный субъект прямого управления");
        UUID unitId;
        try { unitId = UUID.fromString(packet.ids().get(0)); }
        catch (RuntimeException invalid) { return ActionResult.fail("Юнит не найден"); }
        if (packet.kind() == OrderPacket.DIRECT_RELEASE) {
            DirectInput current = DIRECT_INPUTS.get(player.getUUID());
            if (current != null && current.unitId().equals(unitId)) {
                DIRECT_INPUTS.remove(player.getUUID());
                Entity entity = player.serverLevel().getEntity(unitId);
                if (entity instanceof Mob mob) {
                    mob.getPersistentData().remove(DIRECT_CONTROL);
                    restore(mob);
                }
            }
            return ActionResult.ok("Прямое управление завершено; приказы отряда восстановлены");
        }
        Entity raw = player.serverLevel().getEntity(unitId);
        if (!(raw instanceof Mob mob) || !mob.isAlive() || mob.level() != player.serverLevel())
            return ActionResult.fail("Юнит не загружен в текущем измерении");
        boolean authorized = mob instanceof TroopEntity troop
                ? player.getUUID().toString().equals(troop.ownerId())
                : memberRef(player, mob) != null;
        if (!authorized) return ActionResult.fail("Нет прав прямого управления этим юнитом");
        if (mob.distanceToSqr(player) > 128.0D * 128.0D)
            return ActionResult.fail("Юнит слишком далеко для передачи управления");
        if (packet.kind() == OrderPacket.DIRECT_MOVE) {
            DirectInput previous = DIRECT_INPUTS.get(player.getUUID());
            long inputTick = player.serverLevel().getGameTime();
            if (previous != null && previous.unitId().equals(unitId)
                    && inputTick - previous.lastTick() < 1L) return ActionResult.ok("Ввод уже принят");
            if (previous != null && !previous.unitId().equals(unitId)) {
                Entity old = player.serverLevel().getEntity(previous.unitId());
                if (old instanceof Mob oldMob) {
                    oldMob.getPersistentData().remove(DIRECT_CONTROL);
                    restore(oldMob);
                }
            }
            mob.getPersistentData().putUUID(DIRECT_CONTROL + "_owner", player.getUUID());
            mob.getPersistentData().putBoolean(DIRECT_CONTROL, true);
            UUID retainedTarget = previous != null && previous.unitId().equals(unitId)
                    && Math.hypot(packet.x(), packet.z()) < 0.05D ? previous.attackTarget() : null;
            DIRECT_INPUTS.put(player.getUUID(), new DirectInput(unitId, packet.x(), packet.z(),
                    (float) packet.y(), player.serverLevel().getGameTime(), retainedTarget, packet.arg()));
            return ActionResult.ok("Прямое управление юнитом активно");
        }
        if (packet.kind() == OrderPacket.DIRECT_ATTACK) {
            Entity targetRaw;
            try { targetRaw = player.serverLevel().getEntity(UUID.fromString(packet.target())); }
            catch (RuntimeException invalid) { targetRaw = null; }
            if (!(targetRaw instanceof LivingEntity target) || !target.isAlive() || target == mob
                    || !mob.canAttack(target) || mob.isAlliedTo(target)
                    || mob.distanceToSqr(target) > 64.0D * 64.0D || !mob.hasLineOfSight(target))
                return ActionResult.fail("Цель атаки недоступна");
            long attackNow = player.serverLevel().getGameTime();
            if (attackNow < mob.getPersistentData().getLong("wf_troops_direct_attack_ready"))
                return ActionResult.fail("Атака ещё восстанавливается");
            mob.setTarget(target);
            double aimDx = target.getX() - mob.getX(), aimDz = target.getZ() - mob.getZ();
            float aimYaw = (float) (Math.atan2(aimDz, aimDx) * (180.0D / Math.PI)) - 90.0F;
            mob.setYRot(aimYaw); mob.setYHeadRot(aimYaw); mob.yBodyRot = aimYaw;
            mob.getLookControl().setLookAt(target, 30.0F, 30.0F);
            if (TaCZCompatibility.isGun(mob)) {
                TaCZCompatibility.ShootResult firearm = TaCZCompatibility.shootAt(mob, target);
                if (firearm != TaCZCompatibility.ShootResult.SUCCESS)
                    return ActionResult.fail("TaCZ не выстрелил: проверьте боезапас, затвор и перезарядку");
                mob.getPersistentData().putLong("wf_troops_direct_attack_ready", attackNow + 4L);
            }
            BetterCombatMobAdapter.AttackResult combo = BetterCombatMobAdapter.attack(mob, target);
            if (combo.handled()) {
                mob.getPersistentData().putLong("wf_troops_direct_attack_ready",
                        player.serverLevel().getGameTime() + combo.cooldownTicks());
                if (combo.hit() && !combo.animation().isBlank())
                    playOptionalCombatAnimation(mob, combo.animation());
            }
            DirectInput current = DIRECT_INPUTS.get(player.getUUID());
            if (current != null && current.unitId().equals(unitId))
                DIRECT_INPUTS.put(player.getUUID(), new DirectInput(unitId, current.x(), current.z(),
                        current.yaw(), player.serverLevel().getGameTime(), target.getUUID(), current.flags()));
            if (mob instanceof TroopEntity troop) {
                troop.forced = target.getUUID();
                troop.engage = TroopEntity.Engage.FULL;
                troop.hasDest = false;
            }
            return ActionResult.ok("Цель атаки назначена");
        }
        if (packet.kind() == OrderPacket.DIRECT_PARRY) {
            long now = player.serverLevel().getGameTime();
            long until = mob.getPersistentData().getLong("wf_troops_direct_parry_until");
            if (now <= until) {
                mob.getPersistentData().putLong("wf_troops_direct_counter_until", now + 30L);
                mob.getPersistentData().putBoolean("wf_troops_direct_counter_ready", true);
                return ActionResult.ok("Парирование: окно контратаки открыто");
            }
            return ActionResult.fail("Сейчас нет удара для парирования");
        }
        if (packet.kind() == OrderPacket.DIRECT_HEAVY) {
            long now = player.serverLevel().getGameTime();
            double stamina = dataValue(mob, "wf_people_stamina",
                    mob.getPersistentData().contains("wf_troops_direct_stamina")
                            ? mob.getPersistentData().getFloat("wf_troops_direct_stamina") : 100.0D);
            boolean counter = mob.getPersistentData().getBoolean("wf_troops_direct_counter_ready")
                    && now <= mob.getPersistentData().getLong("wf_troops_direct_counter_until");
            if (stamina < (counter ? 15.0D : 35.0D)
                    || (!counter && now < mob.getPersistentData().getLong("wf_troops_direct_stamina_ready")))
                return ActionResult.fail("Недостаточно выносливости для тяжёлой атаки");
            if (mob.getMainHandItem().isEmpty()) return ActionResult.fail("Для тяжёлой атаки нужно оружие");
            Entity targetRaw;
            try { targetRaw = player.serverLevel().getEntity(UUID.fromString(packet.target())); }
            catch (RuntimeException invalid) { targetRaw = null; }
            if (!(targetRaw instanceof LivingEntity target) || !target.isAlive() || target == mob
                    || !mob.canAttack(target) || mob.isAlliedTo(target)
                    || mob.distanceToSqr(target) > 25.0D || !mob.hasLineOfSight(target))
                return ActionResult.fail("Цель тяжёлой атаки недоступна");
            mob.getPersistentData().putFloat("wf_troops_direct_stamina", (float) (stamina - (counter ? 15.0D : 35.0D)));
            mob.getPersistentData().putDouble("wf_people_stamina", stamina - (counter ? 15.0D : 35.0D));
            mob.getPersistentData().putBoolean("wf_troops_direct_counter_ready", false);
            mob.getPersistentData().putLong("wf_troops_direct_stamina_ready", now + 100L);
            mob.getPersistentData().putLong("wf_troops_direct_heavy_until", now + 8L);
            float damage = (float) (mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE)
                    * (counter ? 2.0D : 1.65D));
            target.hurt(player.serverLevel().damageSources().mobAttack(mob), damage);
            target.knockback(0.75D, mob.getX() - target.getX(), mob.getZ() - target.getZ());
            return ActionResult.ok("Тяжёлая атака выполнена");
        }
        if (packet.kind() == OrderPacket.DIRECT_FIRE_POINT) {
            if (!TaCZCompatibility.isGun(mob))
                return ActionResult.fail("Для точечного прицеливания требуется огнестрел TaCZ");
            net.minecraft.world.phys.Vec3 point = new net.minecraft.world.phys.Vec3(
                    packet.x(), packet.y(), packet.z());
            net.minecraft.world.phys.Vec3 origin = TaCZCompatibility.muzzlePosition(mob);
            net.minecraft.world.phys.Vec3 delta = point.subtract(origin);
            double distance = delta.length();
            if (!Double.isFinite(distance) || distance < 0.5D || distance > 96.0D)
                return ActionResult.fail("Точка прицеливания вне допустимой дальности");
            long now = player.serverLevel().getGameTime();
            if (now < mob.getPersistentData().getLong("wf_troops_direct_attack_ready"))
                return ActionResult.fail("Оружие ещё восстанавливается");

            // Server independently traces the same shot corridor. A nearer block
            // becomes the impact point; a living entity becomes a validated target.
            net.minecraft.world.phys.Vec3 direction = delta.normalize();
            net.minecraft.world.phys.Vec3 end = origin.add(direction.scale(distance));
            net.minecraft.world.phys.HitResult obstruction = player.serverLevel().clip(
                    new net.minecraft.world.level.ClipContext(origin, end,
                            net.minecraft.world.level.ClipContext.Block.COLLIDER,
                            net.minecraft.world.level.ClipContext.Fluid.NONE, mob));
            net.minecraft.world.phys.Vec3 impact = obstruction.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK
                    ? obstruction.getLocation() : end;
            net.minecraft.world.phys.AABB corridor = new net.minecraft.world.phys.AABB(origin, impact).inflate(0.65D);
            LivingEntity selected = null;
            if (packet.arg() == 1) {
                selected = player.serverLevel().getEntitiesOfClass(LivingEntity.class, corridor,
                        candidate -> candidate != mob && candidate.isAlive() && candidate.isPickable()
                                && mob.canAttack(candidate) && !mob.isAlliedTo(candidate))
                        .stream().filter(candidate -> candidate.getBoundingBox().inflate(0.15D)
                                .clip(origin, impact).isPresent())
                        .min(java.util.Comparator.comparingDouble(candidate -> candidate.distanceToSqr(origin)))
                        .orElse(null);
            }
            if (selected != null) {
                if (!mob.hasLineOfSight(selected))
                    return ActionResult.fail("Цель закрыта препятствием");
                double dx = selected.getX() - mob.getX(), dz = selected.getZ() - mob.getZ();
                float yaw = (float) (Math.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
                mob.setYRot(yaw); mob.setYHeadRot(yaw); mob.yBodyRot = yaw;
                TaCZCompatibility.ShootResult result = TaCZCompatibility.shootAt(mob, selected);
                if (result != TaCZCompatibility.ShootResult.SUCCESS)
                    return ActionResult.fail("TaCZ не выполнил выстрел по цели");
            } else {
                double dx = impact.x - mob.getX(), dz = impact.z - mob.getZ();
                float yaw = (float) (Math.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
                mob.setYRot(yaw); mob.setYHeadRot(yaw); mob.yBodyRot = yaw;
                TaCZCompatibility.ShootResult result = TaCZCompatibility.shootAtPoint(mob, impact);
                if (result != TaCZCompatibility.ShootResult.SUCCESS)
                    return ActionResult.fail("TaCZ не выполнил выстрел в точку");
            }
            mob.getPersistentData().putLong("wf_troops_direct_attack_ready", now + 4L);
            return ActionResult.ok(selected == null
                    ? (packet.arg() == 1 ? "Цель не найдена: выстрел в точку" : "Выстрел в точку выполнен")
                    : "Цель под прицелом подтверждена сервером");
        }
        if (packet.kind() == OrderPacket.DIRECT_RANGED) {
            Entity targetRaw;
            try { targetRaw = player.serverLevel().getEntity(UUID.fromString(packet.target())); }
            catch (RuntimeException invalid) { targetRaw = null; }
            if (!(targetRaw instanceof LivingEntity target) || !target.isAlive() || target == mob
                    || !mob.canAttack(target) || mob.isAlliedTo(target)
                    || mob.distanceToSqr(target) > 64.0D * 64.0D || !mob.hasLineOfSight(target))
                return ActionResult.fail("Цель дальнего выстрела недоступна");
            if (mob.getMainHandItem().isEmpty())
                return ActionResult.fail("Для дальнего выстрела требуется оружие в основной руке");
            long now = player.serverLevel().getGameTime();
            if (now < mob.getPersistentData().getLong("wf_troops_direct_attack_ready"))
                return ActionResult.fail("Оружие ещё восстанавливается");
            if (TaCZCompatibility.isGun(mob)) {
                TaCZCompatibility.ShootResult result = TaCZCompatibility.shootAt(mob, target);
                if (result != TaCZCompatibility.ShootResult.SUCCESS)
                    return ActionResult.fail("TaCZ не выстрелил: проверьте боезапас, затвор и перезарядку");
                mob.getPersistentData().putLong("wf_troops_direct_attack_ready", now + 4L);
                return ActionResult.ok("Выстрел TaCZ выполнен");
            }
            if (mob instanceof net.minecraft.world.entity.monster.RangedAttackMob ranged) {
                ranged.performRangedAttack(target, 1.0F);
                mob.getPersistentData().putLong("wf_troops_direct_attack_ready", now + 20L);
                return ActionResult.ok("Дальний выстрел выполнен");
            }
            return ActionResult.fail("Это существо не имеет совместимого дальнобойного исполнителя");
        }
        if (packet.kind() == OrderPacket.DIRECT_FIRE_SELECT) {
            return TaCZCompatibility.selectFireMode(mob)
                    ? ActionResult.ok("Режим огня TaCZ переключён")
                    : ActionResult.fail("TaCZ не смог переключить режим огня");
        }
        if (packet.kind() == OrderPacket.DIRECT_RELOAD) {
            if (!TaCZCompatibility.isGun(mob))
                return ActionResult.fail("В основной руке нет оружия TaCZ");
            return TaCZCompatibility.reload(mob)
                    ? ActionResult.ok("Команда перезарядки TaCZ передана")
                    : ActionResult.fail("TaCZ не начал перезарядку: проверьте тип оружия и боеприпасы");
        }
        if (packet.kind() == OrderPacket.DIRECT_INTERACT) {
            String[] parts = packet.target().split(",", -1);
            try {
                BlockPos pos = new BlockPos(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]), Integer.parseInt(parts[2]));
                if (!mob.blockPosition().closerThan(pos, 5.0D))
                    return ActionResult.fail("Объект слишком далеко");
                if (player.serverLevel().isEmptyBlock(pos))
                    return ActionResult.fail("Здесь нет объекта");
                InteractionHand hand = player.getMainHandItem().isEmpty()
                        ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                net.minecraft.world.phys.BlockHitResult hit = new net.minecraft.world.phys.BlockHitResult(
                        net.minecraft.world.phys.Vec3.atCenterOf(pos), net.minecraft.core.Direction.UP, pos, false);
                // Forge's block interaction contract requires a Player. The controlled
                // Mob supplies the authoritative reach/position check; the owning player
                // receives container screens and normal server-side interaction handling.
                net.minecraft.world.InteractionResult result = player.serverLevel().getBlockState(pos)
                        .use(player.serverLevel(), player, hand, hit);
                return result.consumesAction() ? ActionResult.ok("Взаимодействие выполнено")
                        : ActionResult.fail("Объект не поддерживает это взаимодействие");
            } catch (RuntimeException invalid) {
                return ActionResult.fail("Некорректная цель взаимодействия");
            }
        }
        if (packet.kind() == OrderPacket.DIRECT_ABILITY) {
            if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_people"))
                return ActionResult.fail("Система способностей недоступна");
            Entity targetRaw = packet.target().isBlank() ? mob : null;
            if (!packet.target().isBlank()) {
                try { targetRaw = player.serverLevel().getEntity(UUID.fromString(packet.target())); }
                catch (RuntimeException invalid) { targetRaw = null; }
            }
            if (!(targetRaw instanceof LivingEntity target) || !target.isAlive() || target.level() != mob.level())
                return ActionResult.fail("Цель способности недоступна");
            try {
                Class<?> bridge = Class.forName("dev.worldforge.people.mc.ExternalAbilityBridge");
                boolean cast = Boolean.TRUE.equals(bridge.getMethod("castAssigned", Mob.class,
                        LivingEntity.class, int.class).invoke(null, mob, target, packet.arg()));
                return cast ? ActionResult.ok("Способность применена")
                        : ActionResult.fail("В этом слоте нет доступной назначенной способности");
            } catch (ReflectiveOperationException | LinkageError failure) {
                return ActionResult.fail("Исполнитель способности недоступен");
            }
        }
        return ActionResult.fail("Неизвестное действие прямого управления");
    }

    private static void playOptionalCombatAnimation(Mob mob, String animationId) {
        if (mob == null || animationId == null || animationId.isBlank()
                || !net.minecraftforge.fml.ModList.get().isLoaded("epicfight")
                || !net.minecraftforge.fml.ModList.get().isLoaded("wf_people")) return;
        try {
            Class<?> compatibility = Class.forName("dev.worldforge.people.mc.EpicFightCompatibility");
            compatibility.getMethod("playHumanoidAnimation", Mob.class, String.class)
                    .invoke(null, mob, animationId);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Animation is optional; MAQAN's server-authoritative damage has already resolved.
        }
    }

    /** Apply the latest short-lived input after strategic orders have been advanced. */
    static void stepDirectControl(MinecraftServer server) {
        if (server == null) return;
        for (Map.Entry<UUID, DirectInput> entry : DIRECT_INPUTS.entrySet()) {
            ServerPlayer player = server.getPlayerList().getPlayer(entry.getKey());
            DirectInput input = entry.getValue();
            long now = player == null ? input.lastTick() + 9L : player.serverLevel().getGameTime();
            if (player == null || !player.isAlive() || now - input.lastTick() > 8L) {
                DIRECT_INPUTS.remove(entry.getKey(), input);
                for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                    Entity stale = level.getEntity(input.unitId());
                    if (stale instanceof Mob mob) {
                        mob.getPersistentData().remove(DIRECT_CONTROL);
                        mob.getPersistentData().remove(DIRECT_CONTROL + "_owner");
                        restore(mob);
                        break;
                    }
                }
                continue;
            }
            Entity raw = player.serverLevel().getEntity(input.unitId());
            if (!(raw instanceof Mob mob) || !mob.isAlive()
                    || !player.getUUID().equals(mob.getPersistentData().getUUID(DIRECT_CONTROL + "_owner"))) {
                DIRECT_INPUTS.remove(entry.getKey(), input);
                if (raw instanceof Mob staleMob && staleMob.isAlive()) {
                    staleMob.getPersistentData().remove(DIRECT_CONTROL);
                    staleMob.getPersistentData().remove(DIRECT_CONTROL + "_owner");
                    staleMob.setShiftKeyDown(false);
                    restore(staleMob);
                }
                continue;
            }
            mob.setYRot(input.yaw());
            mob.setYHeadRot(input.yaw());
            mob.yBodyRot = input.yaw();
            if (now % 5L == 0L) sendDirectCombatState(player, mob, now);
            if (mob instanceof TroopEntity troop && input.attackTarget() != null) {
                Entity target = player.serverLevel().getEntity(input.attackTarget());
                if (target instanceof LivingEntity living && living.isAlive() && mob.canAttack(living)
                        && !mob.isAlliedTo(living)) {
                    troop.forced = living.getUUID();
                    troop.hasDest = false;
                    troop.engage = TroopEntity.Engage.FULL;
                    troop.hasEngageAnchor = false;
                    mob.setTarget(living);
                } else {
                    troop.forced = null;
                    troop.engage = TroopEntity.Engage.NONE;
                }
                continue;
            }
            int flags = input.flags();
            long nowTick = player.serverLevel().getGameTime();
            double staminaMax = dataValue(mob, "wf_people_stamina_max", 100.0D);
            double staminaRegen = dataValue(mob, "wf_people_stamina_regen", 1.0D);
            double stamina = dataValue(mob, "wf_people_stamina",
                    mob.getPersistentData().contains("wf_troops_direct_stamina")
                            ? mob.getPersistentData().getFloat("wf_troops_direct_stamina") : staminaMax);
            if ((flags & OrderPacket.DIRECT_SPRINT) != 0 && Math.hypot(input.x(), input.z()) > 0.05D)
                stamina = Math.max(0.0D, stamina - 0.35D);
            else if ((flags & OrderPacket.DIRECT_BLOCK) == 0)
                stamina = Math.min(staminaMax, stamina + staminaRegen / 20.0D);
            mob.getPersistentData().putDouble("wf_people_stamina", stamina);
            mob.getPersistentData().putDouble("wf_people_stamina_max", staminaMax);
            mob.getPersistentData().putFloat("wf_troops_direct_stamina", (float) stamina);
            double manaMax = dataValue(mob, "wf_people_mana_max", 0.0D);
            if (manaMax > 0.0D) {
                double mana = dataValue(mob, "wf_people_mana", manaMax);
                double manaRegen = dataValue(mob, "wf_people_mana_regen", 1.0D);
                mob.getPersistentData().putDouble("wf_people_mana", Math.min(manaMax, mana + manaRegen / 20.0D));
            }
            boolean wantsAim = (flags & OrderPacket.DIRECT_BLOCK) != 0 && TaCZCompatibility.isGun(mob);
            TaCZCompatibility.aim(mob, wantsAim);
            boolean wantsBlock = (flags & OrderPacket.DIRECT_BLOCK) != 0 && !wantsAim
                    && mob.getOffhandItem().canPerformAction(net.minecraftforge.common.ToolActions.SHIELD_BLOCK);
            boolean wasBlocking = mob.getPersistentData().getBoolean("wf_troops_direct_blocking");
            mob.getPersistentData().putBoolean("wf_troops_direct_blocking", wantsBlock);
            if (wantsBlock && !wasBlocking) {
                // A short parry window only on the press edge; holding the shield
                // reduces damage but cannot produce an endless stream of perfect parries.
                mob.getPersistentData().putLong("wf_troops_direct_parry_until", nowTick + 5L);
            }
            if ((flags & OrderPacket.DIRECT_JUMP) != 0 && mob.onGround()) {
                mob.setDeltaMovement(mob.getDeltaMovement().x, Math.max(mob.getDeltaMovement().y, 0.42D), mob.getDeltaMovement().z);
                mob.hurtMarked = true;
            }
            double length = Math.hypot(input.x(), input.z());
            if (length < 0.05D) {
                if (mob.getNavigation() != null) mob.getNavigation().stop();
                if (mob instanceof TroopEntity troop) {
                    troop.hasDest = false;
                    troop.forced = null;
                    troop.engage = TroopEntity.Engage.NONE;
                    troop.hasEngageAnchor = false;
                }
                mob.setDeltaMovement(mob.getDeltaMovement().multiply(0.35D, 1.0D, 0.35D));
                if ((flags & OrderPacket.DIRECT_CROUCH) != 0) mob.setShiftKeyDown(true);
                else mob.setShiftKeyDown(false);
                continue;
            }
            double dx = input.x() / length, dz = input.z() / length;
            double speedFactor = (flags & OrderPacket.DIRECT_SPRINT) != 0 ? 1.65D : 1.0D;
            if ((flags & OrderPacket.DIRECT_CROUCH) != 0) speedFactor *= 0.45D;
            if ((flags & OrderPacket.DIRECT_DODGE) != 0) {
                long ready = mob.getPersistentData().getLong("wf_troops_direct_dodge_ready");
                double dodgeStamina = dataValue(mob, "wf_people_stamina",
                        mob.getPersistentData().contains("wf_troops_direct_stamina")
                                ? mob.getPersistentData().getFloat("wf_troops_direct_stamina") : 100.0D);
                if (nowTick >= ready && dodgeStamina >= 25.0D) {
                    double dodgeX = dx * 1.15D, dodgeZ = dz * 1.15D;
                    mob.setDeltaMovement(dodgeX, Math.max(0.08D, mob.getDeltaMovement().y), dodgeZ);
                    mob.hurtMarked = true;
                    mob.getPersistentData().putLong("wf_troops_direct_dodge_ready", nowTick + 24L);
                    mob.getPersistentData().putFloat("wf_troops_direct_stamina", (float) (dodgeStamina - 25.0D));
                    mob.getPersistentData().putDouble("wf_people_stamina", dodgeStamina - 25.0D);
                }
                speedFactor = 1.0D;
            }
            mob.setShiftKeyDown((flags & OrderPacket.DIRECT_CROUCH) != 0);
            if (mob instanceof TroopEntity troop) {
                troop.hasDest = true;
                troop.destX = troop.getX() + dx * 3.0D * speedFactor;
                troop.destZ = troop.getZ() + dz * 3.0D * speedFactor;
                troop.destYaw = input.yaw();
                troop.forced = null;
                troop.engage = TroopEntity.Engage.NONE;
                troop.hasEngageAnchor = false;
            } else {
                double speed = Math.max(0.2D, mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED));
                if (mob.getNavigation() != null) {
                    double tx = mob.getX() + dx * 3.0D * speedFactor, tz = mob.getZ() + dz * 3.0D * speedFactor;
                    mob.getNavigation().moveTo(tx, mob.getY(), tz, Math.max(0.8D, speed * 2.2D * speedFactor));
                }
            }
        }
    }

    private static double dataValue(Mob mob, String key, double fallback) {
        if (mob == null || !mob.getPersistentData().contains(key)) return fallback;
        double value = mob.getPersistentData().getDouble(key);
        return Double.isFinite(value) && value >= 0.0D ? value : fallback;
    }

    /** Publish the existing mob/Character resource projection to the direct-control HUD. */
    private static void sendDirectCombatState(ServerPlayer player, Mob mob, long now) {
        if (player == null || mob == null || !mob.isAlive()) return;
        var data = mob.getPersistentData();
        double manaMax = data.contains("wf_people_mana_max") ? data.getDouble("wf_people_mana_max") : 0.0D;
        double mana = data.contains("wf_people_mana") ? data.getDouble("wf_people_mana") : 0.0D;
        double staminaMax = data.contains("wf_people_stamina_max") ? data.getDouble("wf_people_stamina_max") : 100.0D;
        double stamina = data.contains("wf_people_stamina") ? data.getDouble("wf_people_stamina")
                : data.contains("wf_troops_direct_stamina") ? data.getFloat("wf_troops_direct_stamina") : staminaMax;
        staminaMax = Math.max(1.0D, staminaMax);
        stamina = Math.max(0.0D, Math.min(staminaMax, stamina));
        manaMax = Math.max(0.0D, manaMax);
        mana = Math.max(0.0D, Math.min(manaMax, mana));
        List<Integer> cooldowns = new java.util.ArrayList<>(4);
        List<String> abilities = new java.util.ArrayList<>(4);
        String assigned = data.getString("wf_people_external_abilities");
        if (assigned.isBlank()) assigned = data.getString("wf_people_character_abilities");
        String[] ids = assigned.isBlank() ? new String[0] : assigned.split("[,;|]");
        for (int slot = 0; slot < 4; slot++) {
            long ready = data.getLong("wf_people_direct_ability_" + slot + "_ready");
            cooldowns.add((int) Math.max(0L, Math.min(12000L, ready - now)));
            String id = slot < ids.length ? ids[slot].trim() : "";
            abilities.add(id.isBlank() ? "—" : id);
        }
        List<String> effects = new java.util.ArrayList<>(8);
        for (var effect : mob.getActiveEffects()) {
            effects.add(effect.getEffect().getDescriptionId() + " " + (effect.getAmplifier() + 1));
            if (effects.size() >= 8) break;
        }
        String itemId = net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(mob.getMainHandItem().getItem()) == null
                ? "" : net.minecraftforge.registries.ForgeRegistries.ITEMS.getKey(mob.getMainHandItem().getItem()).getPath();
        String weapon;
        if (TaCZCompatibility.isGun(mob)) {
            String gunId = TaCZCompatibility.gunId(mob);
            int ammo = TaCZCompatibility.ammo(mob);
            weapon = "TaCZ " + (gunId.isBlank() ? "огнестрел" : gunId.substring(gunId.indexOf(':') + 1))
                    + (ammo >= 0 ? " · " + ammo : "");
            if (weapon.length() > 92) weapon = weapon.substring(0, 92);
        } else if (itemId.contains("bow") || itemId.contains("crossbow") || itemId.contains("gun")
                || itemId.contains("musket") || itemId.contains("rifle") || itemId.contains("pistol")) weapon = "Дальний бой";
        else if (itemId.contains("staff") || itemId.contains("wand") || itemId.contains("tome")) weapon = "Маг";
        else if (mob instanceof net.minecraft.world.entity.monster.RangedAttackMob) weapon = "Стрелок";
        else if (mob.getVehicle() != null) weapon = "Верхом";
        else if (mob.getOffhandItem().canPerformAction(net.minecraftforge.common.ToolActions.SHIELD_BLOCK)) weapon = "Щит и оружие";
        else weapon = "Ближний бой";
        String control = mob.getVehicle() != null ? "Кавалерия"
                : weapon.equals("Маг") ? "Маг"
                : weapon.equals("Дальний бой") || weapon.equals("Стрелок") ? "Стрелок"
                : "Пехота";
        TroopsMod.NET.send(net.minecraftforge.network.PacketDistributor.PLAYER.with(() -> player),
                new DirectCombatStatePacket(mob.getUUID().toString(), mob.getHealth(), mob.getMaxHealth(),
                        stamina, staminaMax, mana, manaMax, cooldowns, abilities, effects, weapon, control));
    }

    static void clearDirectControl(ServerPlayer player) {
        if (player == null) return;
        DirectInput input = DIRECT_INPUTS.remove(player.getUUID());
        if (input == null) return;
        Entity raw = player.serverLevel().getEntity(input.unitId());
        if (raw instanceof Mob mob) {
            mob.getPersistentData().remove(DIRECT_CONTROL);
            restore(mob);
        }
    }


    static CommandGoalMetrics commandGoalMetrics() {
        return new CommandGoalMetrics(COMMAND_GOALS.size(), activeCommandMovementGoals, activeCommandTargetGoals);
    }

    record CommandGoalMetrics(int attachedLeases, int activeMovementGoals, int activeTargetGoals) {}

    /**
     * Extension point for mod-specific attacks which are not exposed through
     * RangedAttackMob/doHurtTarget. Adapters are invoked only on the logical server.
     */
    public interface CombatAdapter {
        String id();
        boolean supports(Mob mob);
        default String displayName() { return id(); }
        default String capabilities() { return "custom attack"; }
        /** Explicit capability flags used by the server-authoritative mob catalogue. */
        default boolean supportsMelee(Mob mob) { return false; }
        default boolean supportsRanged(Mob mob) { return false; }
        /** True when this adapter can leave its own native combat loop active during RTS orders. */
        default boolean supportsNativeCombat(Mob mob) { return false; }
        default boolean supportsSpecial(Mob mob) { return true; }
        /** Optional mod-specific hostility classification for autonomous NPC defense. */
        default boolean isHostile(Mob observer, LivingEntity candidate) { return false; }
        /** True only when this adapter can safely suspend a mod's non-GoalSelector AI. */
        default boolean supportsCustomAi(Mob mob) { return false; }
        /** Called once when WorldForge takes control; true means native custom AI was suspended. */
        default boolean beginControl(Mob mob) { return false; }
        /** Must restore exactly the state captured by beginControl. */
        default void endControl(Mob mob) {}
        /** Return true when the adapter handled this attack request. */
        boolean attack(Mob attacker, LivingEntity target, float distanceFactor);
    }
    private static final CopyOnWriteArrayList<CombatAdapter> COMBAT_ADAPTERS = new CopyOnWriteArrayList<>();
    private record CustomAiLease(Mob mob, java.util.List<CombatAdapter> adapters) {}
    private static final Map<UUID, CustomAiLease> CUSTOM_AI_LEASES = new ConcurrentHashMap<>();

    public static synchronized void registerCombatAdapter(CombatAdapter adapter) {
        if (adapter == null || adapter.id() == null || adapter.id().isBlank())
            throw new IllegalArgumentException("Combat adapter must have a stable id");
        // Replacing an adapter with the same id must first release leases acquired
        // by the old instance; otherwise its suspended native AI can remain disabled.
        unregisterCombatAdapter(adapter.id());
        COMBAT_ADAPTERS.add(adapter);
    }

    /**
     * Unregister on the logical server thread. Active leases are restored immediately;
     * a failed endControl remains in the lease so server shutdown can retry cleanup.
     */
    public static synchronized void unregisterCombatAdapter(String id) {
        if (id == null || id.isBlank()) return;
        for (Map.Entry<UUID, CustomAiLease> entry : CUSTOM_AI_LEASES.entrySet()) {
            CustomAiLease lease = entry.getValue();
            java.util.List<CombatAdapter> remaining = new java.util.ArrayList<>(lease.adapters());
            boolean changed = false;
            for (CombatAdapter active : lease.adapters()) {
                if (!id.equals(active.id())) continue;
                try {
                    active.endControl(lease.mob());
                    remaining.remove(active);
                    changed = true;
                } catch (RuntimeException failure) {
                    TroopsMod.LOGGER.error("wf_troops: adapter {} failed to restore {} during unregister",
                            active.id(), lease.mob().getType(), failure);
                }
            }
            if (!changed) continue;
            if (remaining.isEmpty()) CUSTOM_AI_LEASES.remove(entry.getKey(), lease);
            else CUSTOM_AI_LEASES.replace(entry.getKey(), lease,
                    new CustomAiLease(lease.mob(), java.util.List.copyOf(remaining)));
        }
        COMBAT_ADAPTERS.removeIf(adapter -> id.equals(adapter.id()));
    }

    /** Resolve an adopted third-party Mob to the same typed participant identity used by mixed squads. */
    static Squads.MemberRef memberRef(ServerPlayer player, Entity entity) {
        if (!(entity instanceof Mob mob) || mob.level() != player.serverLevel() || !mob.isAlive()) return null;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        if (!player.getUUID().toString().equals(data.getString(OWNER)) || !CONTROLLED.equals(data.getString(CONTROL_MODE))) return null;
        return new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString());
    }

    static Squads.MemberRef memberRefForRoster(Entity entity) {
        if (!(entity instanceof Mob mob) || !mob.isAlive()) return null;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        if (!CONTROLLED.equals(data.getString(CONTROL_MODE)) || data.getString(OWNER).isBlank()) return null;
        return new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString());
    }

    /**
     * A player may claim an unowned third-party Mob through an explicit RTS command.
     * Existing ownership is never transferred; unsupported or squad-linked records
     * are not silently overwritten. The range check is applied only to first adoption.
     */
    static boolean mayAdoptForDirectCommand(String currentOwner, String controlMode,
                                            String squadId, String requestingOwner) {
        if (requestingOwner == null || requestingOwner.isBlank()) return false;
        if (currentOwner != null && !currentOwner.isBlank()
                && !currentOwner.equals(requestingOwner)) return false;
        if (controlMode != null && !controlMode.isBlank()
                && !CONTROLLED.equals(controlMode)) return false;
        return currentOwner != null && !currentOwner.isBlank()
                || squadId == null || squadId.isBlank();
    }

    /** Direct orders for individually selected mobs; first explicit command adopts any unowned Mob. */
    static ActionResult command(ServerPlayer player, OrderPacket packet) {
        int accepted = 0, rejected = 0, candidates = 0;
        List<String> diagnostics = new java.util.ArrayList<>();
        for (String raw : packet.ids()) {
            Entity entity;
            try { entity = player.serverLevel().getEntity(UUID.fromString(raw)); } catch (RuntimeException invalid) { entity = null; }
            if (!(entity instanceof Mob mob)) continue;
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            if (packet.kind() < 0 || packet.kind() >= Squads.Kind.values().length) {
                rejected++;
                continue;
            }
            Squads.Kind kind = Squads.Kind.values()[packet.kind()];
            String requestingOwner = player.getUUID().toString();
            String currentOwner = data.getString(OWNER);
            String controlMode = data.getString(CONTROL_MODE);
            boolean alreadyOwned = requestingOwner.equals(currentOwner) && CONTROLLED.equals(controlMode);
            boolean eligibleForAdoption = !alreadyOwned && kind != Squads.Kind.STOP
                    && ExternalMobProfileAdapterRegistry.supportsUniversalCommands(mob)
                    && mayAdoptForDirectCommand(currentOwner, controlMode, data.getString(SQUAD), requestingOwner)
                    && mob.distanceToSqr(player) <= 128.0D * 128.0D;
            if (!alreadyOwned && !eligibleForAdoption) continue;
            candidates++;
            String target = packet.target() == null ? "" : packet.target();
            if (kind == Squads.Kind.ATTACK || ((kind == Squads.Kind.FOLLOW || kind == Squads.Kind.GUARD) && !target.isBlank())) {
                try {
                    Entity targetEntity = player.serverLevel().getEntity(UUID.fromString(target));
                    if (targetEntity == null || !targetEntity.isAlive() || targetEntity == mob || (kind != Squads.Kind.ATTACK && !mayFollow(player, targetEntity))) {
                        rejected++; if (diagnostics.size() < 4) diagnostics.add(raw + ": цель приказа недоступна"); continue;
                    }
                } catch (RuntimeException invalid) { rejected++; if (diagnostics.size() < 4) diagnostics.add(raw + ": неверный UUID цели"); continue; }
            } else if (kind == Squads.Kind.FOLLOW && target.isBlank()) target = player.getUUID().toString();

            if (!ExternalOrderQueuePolicy.validCoordinates(packet.x(), packet.z())) {
                rejected++;
                if (diagnostics.size() < 4) diagnostics.add(raw + ": координаты приказа некорректны");
                continue;
            }
            if (packet.queue() && !ExternalOrderQueuePolicy.canAppend(data.contains(DIRECT_ORDER),
                    data.getList(QUEUED_ORDERS, net.minecraft.nbt.Tag.TAG_COMPOUND).size())) {
                rejected++;
                if (diagnostics.size() < 4) diagnostics.add(raw + ": очередь приказов заполнена (32)");
                continue;
            }
            if (!alreadyOwned) {
                // Claim only after the command, target and coordinates have passed validation.
                // This avoids adopting a mob as a side effect of a malformed command.
                if (!adopt(mob, requestingOwner, "general")) {
                    rejected++;
                    continue;
                }
            }
            setDirectOrder(mob, new Squads.Order(kind, packet.x(), packet.y(), packet.z(), target), packet.queue());
            accepted++;
        }
        if (candidates == 0) return null;
        String message = "Модовые NPC: принято " + accepted + ", отклонено " + rejected + (diagnostics.isEmpty() ? "" : " · " + String.join("; ", diagnostics));
        player.displayClientMessage(Component.literal(message), true);
        return accepted > 0 ? ActionResult.ok(message) : ActionResult.fail(message);
    }

    private static boolean mayFollow(ServerPlayer player, Entity target) {
        if (target == player) return true;
        if (!(target instanceof LivingEntity living) || !living.isAlive() || target.level() != player.serverLevel()) return false;
        if (target instanceof Mob mob) {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            return player.getUUID().toString().equals(data.getString(OWNER)) || (target instanceof TroopEntity troop && player.getUUID().toString().equals(troop.ownerId()));
        }
        return false;
    }

    /** Apply the same stable formation slots to selected adopted external mobs. */
    static ActionResult formation(ServerPlayer player, OrderPacket packet, FormationOrders.Context context) {
        if (context == null) return null;
        int accepted = 0, rejected = 0, candidates = 0;
        for (FormationOrders.Participant participant : context.participants) {
            if (!(participant.entity() instanceof Mob mob) || memberRef(player, mob) == null) continue;
            candidates++;
            List<double[]> positions = context.positions(participant.squad());
            int slot = context.slot(participant);
            double[] point = dev.worldforge.troops.FormationSlotAvailability.assignedSlot(slot, positions);
            if (point == null) { rejected++; continue; }
            if (participant.squad() == null) setDirectOrder(mob, new Squads.Order(Squads.Kind.REFORM, point[0], point[1], ""), false);
            else {
                CompoundTag data = mob.getPersistentData().getCompound(ROOT);
                CompoundTag target = new CompoundTag(); target.putDouble("x", point[0]); target.putDouble("z", point[1]);
                data.put(FORMATION_TARGET, target); mob.getPersistentData().put(ROOT, data);
                attach(mob, participant.squad(), new Squads.Order(Squads.Kind.REFORM, point[0], point[1], ""));
            }
            accepted++;
        }
        if (candidates == 0) return null;
        String message = "Строй модовых мобов: принято " + accepted + ", отклонено " + rejected;
        player.displayClientMessage(Component.literal(message), true);
        return accepted > 0 ? ActionResult.ok(message) : ActionResult.fail(message);
    }

    private static final String CONSTRUCTION_COLONY = "construction_colony";
    private static final String CONSTRUCTION_SITE = "construction_site";
    private static final String CONSTRUCTION_CLEAR_POS = "construction_clear_pos";
    private static final String CONSTRUCTION_CLEAR_MODE = "construction_clear_mode";
    private static final String CONSTRUCTION_CLEAR_TICKS = "construction_clear_ticks";
    private static final String CONSTRUCTION_PREVIOUS_ORDER = "construction_previous_order";
    private static final String CONSTRUCTION_PREVIOUS_QUEUE = "construction_previous_queue";
    private static final String CONSTRUCTION_HAD_ORDER = "construction_had_order";

    private static void beginConstructionLease(Mob mob, CompoundTag data) {
        if (data.contains(CONSTRUCTION_COLONY)) return;
        if (data.contains(DIRECT_ORDER, net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            data.put(CONSTRUCTION_PREVIOUS_ORDER, data.getCompound(DIRECT_ORDER).copy());
            data.putBoolean(CONSTRUCTION_HAD_ORDER, true);
        } else data.putBoolean(CONSTRUCTION_HAD_ORDER, false);
        if (data.contains(QUEUED_ORDERS, net.minecraft.nbt.Tag.TAG_LIST))
            data.put(CONSTRUCTION_PREVIOUS_QUEUE, data.getList(QUEUED_ORDERS, net.minecraft.nbt.Tag.TAG_COMPOUND).copy());
        data.remove(DIRECT_ORDER);
        data.remove(QUEUED_ORDERS);
        mob.getPersistentData().put(ROOT, data);
    }

    private static void restoreConstructionOrder(Mob mob, CompoundTag data) {
        boolean hadOrder = data.getBoolean(CONSTRUCTION_HAD_ORDER);
        CompoundTag previous = data.getCompound(CONSTRUCTION_PREVIOUS_ORDER).copy();
        ListTag queue = data.getList(CONSTRUCTION_PREVIOUS_QUEUE, net.minecraft.nbt.Tag.TAG_COMPOUND).copy();
        data.remove(DIRECT_ORDER);
        data.remove(QUEUED_ORDERS);
        if (hadOrder && decodeOrder(previous) != null) {
            data.put(DIRECT_ORDER, previous);
            if (!queue.isEmpty()) data.put(QUEUED_ORDERS, queue);
        }
        data.remove(CONSTRUCTION_PREVIOUS_ORDER);
        data.remove(CONSTRUCTION_PREVIOUS_QUEUE);
        data.remove(CONSTRUCTION_HAD_ORDER);
        mob.getPersistentData().put(ROOT, data);
        if (hadOrder && decodeOrder(previous) != null) attachStandalone(mob, decodeOrder(previous), data.getString(OWNER));
        else {
            detachCommandGoals(mob);
            restoreCustomAi(mob);
        }
    }

    private static boolean canClear(Mob mob, String mode) {
        if (mob == null || mode == null || !canConstruct(mob)) return false;
        String role = mob.getPersistentData().getCompound(ROOT).getString(ROLE).toLowerCase(java.util.Locale.ROOT);
        boolean universal = role.equals("general") || role.equals("worker")
                || role.equals("builder") || role.equals("universal") || role.equals("universal_worker");
        return switch (mode) {
            case "wood" -> universal || role.equals("lumberjack");
            case "ore" -> universal || role.equals("miner");
            case "stone" -> universal || role.equals("stonemason") || role.equals("miner");
            case "clear" -> universal;
            default -> false;
        };
    }

    /** Assign one natural obstruction to an adopted mob; returns assigned/already/none. */
    public static String assignConstructionClearance(net.minecraft.server.level.ServerLevel level,
            String owner, String colonyId, int siteUid, BlockPos target, String mode) {
        if (level == null || owner == null || colonyId == null || target == null || siteUid <= 0
                || !java.util.Set.of("wood", "ore", "stone", "clear").contains(mode)) return "none";
        net.minecraft.world.phys.AABB scan = new net.minecraft.world.phys.AABB(
                target.getX() - 48.0D, target.getY() - 24.0D, target.getZ() - 48.0D,
                target.getX() + 49.0D, target.getY() + 25.0D, target.getZ() + 49.0D);
        Mob selected = null;
        double best = Double.MAX_VALUE;
        for (Mob mob : level.getEntitiesOfClass(Mob.class, scan, candidate -> candidate.isAlive())) {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            if (!CONTROLLED.equals(data.getString(CONTROL_MODE))
                    || !owner.equals(data.getString(OWNER)) || !canClear(mob, mode)) continue;
            if (colonyId.equals(data.getString(CONSTRUCTION_COLONY))
                    && data.getInt(CONSTRUCTION_SITE) == siteUid
                    && data.contains(CONSTRUCTION_CLEAR_POS, net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                CompoundTag current = data.getCompound(CONSTRUCTION_CLEAR_POS);
                if (current.getInt("x") == target.getX() && current.getInt("y") == target.getY()
                        && current.getInt("z") == target.getZ()) return "already";
                continue;
            }
            if (data.contains(CONSTRUCTION_CLEAR_POS, net.minecraft.nbt.Tag.TAG_COMPOUND)) continue;
            String activeColony = data.getString(CONSTRUCTION_COLONY);
            if (!activeColony.isBlank() && (!activeColony.equals(colonyId)
                    || data.getInt(CONSTRUCTION_SITE) != siteUid)) continue;
            double distance = mob.distanceToSqr(target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D);
            if (distance < best) { best = distance; selected = mob; }
        }
        if (selected == null) return "none";
        CompoundTag data = selected.getPersistentData().getCompound(ROOT);
        beginConstructionLease(selected, data);
        data.putString(CONSTRUCTION_COLONY, colonyId);
        data.putInt(CONSTRUCTION_SITE, siteUid);
        CompoundTag point = new CompoundTag();
        point.putInt("x", target.getX()); point.putInt("y", target.getY()); point.putInt("z", target.getZ());
        data.put(CONSTRUCTION_CLEAR_POS, point);
        data.putString(CONSTRUCTION_CLEAR_MODE, mode);
        data.putInt(CONSTRUCTION_CLEAR_TICKS, 0);
        selected.getPersistentData().put(ROOT, data);
        setDirectOrder(selected, new Squads.Order(Squads.Kind.MOVE,
                target.getX() + 0.5D, target.getZ() + 0.5D, ""), false);
        return "assigned";
    }

    private static void tickConstructionClearance(net.minecraft.server.level.ServerLevel level,
            Mob mob, CompoundTag data, String owner, String colonyId, int siteUid) {
        if (!data.contains(CONSTRUCTION_CLEAR_POS, net.minecraft.nbt.Tag.TAG_COMPOUND)) return;
        CompoundTag point = data.getCompound(CONSTRUCTION_CLEAR_POS);
        BlockPos target = new BlockPos(point.getInt("x"), point.getInt("y"), point.getInt("z"));
        String mode = data.getString(CONSTRUCTION_CLEAR_MODE);
        if (!canClear(mob, mode) || !owner.equals(data.getString(OWNER))
                || !colonyId.equals(data.getString(CONSTRUCTION_COLONY))
                || data.getInt(CONSTRUCTION_SITE) != siteUid || !level.hasChunkAt(target)) {
            data.remove(CONSTRUCTION_CLEAR_POS);
            data.remove(CONSTRUCTION_CLEAR_MODE);
            data.remove(CONSTRUCTION_CLEAR_TICKS);
            mob.getPersistentData().put(ROOT, data);
            return;
        }
        net.minecraft.world.level.block.state.BlockState state = level.getBlockState(target);
        if (state.isAir() || state.canBeReplaced()) {
            data.remove(CONSTRUCTION_CLEAR_POS);
            data.remove(CONSTRUCTION_CLEAR_MODE);
            data.remove(CONSTRUCTION_CLEAR_TICKS);
            mob.getPersistentData().put(ROOT, data);
            return;
        }
        if (level.getBlockEntity(target) != null || state.getDestroySpeed(level, target) < 0.0F) return;
        double distance = mob.distanceToSqr(target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D);
        if (distance > 9.0D) {
            setDirectOrder(mob, new Squads.Order(Squads.Kind.MOVE,
                    target.getX() + 0.5D, target.getZ() + 0.5D, ""), false);
            return;
        }
        mob.getLookControl().setLookAt(target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D);
        int requiredTicks = Math.max(5, Math.min(1200, (int) Math.ceil(state.getDestroySpeed(level, target) * 30.0D)));
        int worked = data.getInt(CONSTRUCTION_CLEAR_TICKS) + 1;
        data.putInt(CONSTRUCTION_CLEAR_TICKS, worked);
        mob.getPersistentData().put(ROOT, data);
        if (worked < requiredTicks) return;
        if (level.destroyBlock(target, true, mob)) {
            data.remove(CONSTRUCTION_CLEAR_POS);
            data.remove(CONSTRUCTION_CLEAR_MODE);
            data.remove(CONSTRUCTION_CLEAR_TICKS);
            mob.getPersistentData().put(ROOT, data);
        } else {
            data.putInt(CONSTRUCTION_CLEAR_TICKS, 0);
            mob.getPersistentData().put(ROOT, data);
        }
    }

    /** Only adopted generalists/universal workers and explicitly registered builder roles may build. */
    public static boolean canConstruct(Mob mob) {
        if (mob == null || !mob.isAlive() || !isControlled(mob)) return false;
        String role = mob.getPersistentData().getCompound(ROOT).getString(ROLE).toLowerCase(java.util.Locale.ROOT);
        return role.equals("general") || role.equals("worker") || role.equals("builder")
                || role.equals("universal") || role.equals("universal_worker")
                || role.equals("lumberjack") || role.equals("miner") || role.equals("stonemason");
    }

    private static boolean canBuild(Mob mob) {
        if (mob == null || !canConstruct(mob)) return false;
        String role = mob.getPersistentData().getCompound(ROOT).getString(ROLE).toLowerCase(java.util.Locale.ROOT);
        return role.equals("general") || role.equals("worker") || role.equals("builder")
                || role.equals("universal") || role.equals("universal_worker");
    }

    /** Assign an already-adopted external Mob to the existing physical site pipeline. */
    public static boolean assignConstruction(Mob mob, String owner, String colonyId, int siteUid,
                                             double x, double y, double z) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive()
                || owner == null || owner.isBlank() || colonyId == null || colonyId.isBlank()
                || siteUid <= 0 || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || !canConstruct(mob) || !owner.equals(mob.getPersistentData().getCompound(ROOT).getString(OWNER)))
            return false;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        beginConstructionLease(mob, data);
        data.putString(CONSTRUCTION_COLONY, colonyId);
        data.putInt(CONSTRUCTION_SITE, siteUid);
        mob.getPersistentData().put(ROOT, data);
        setDirectOrder(mob, new Squads.Order(Squads.Kind.MOVE, x, z, ""), false);
        return true;
    }

    /** Called by wf-settlements through reflection to include external builders in real block placement. */
    public static double constructionCapacity(net.minecraft.server.level.ServerLevel level, String owner,
                                              String colonyId, int siteUid, BlockPos target) {
        if (level == null || owner == null || colonyId == null || target == null) return 0.0D;
        net.minecraft.world.phys.AABB scan = new net.minecraft.world.phys.AABB(
                target.getX() - 64.0D, level.getMinBuildHeight(), target.getZ() - 64.0D,
                target.getX() + 65.0D, level.getMaxBuildHeight(), target.getZ() + 65.0D);
        double capacity = 0.0D;
        for (Mob mob : level.getEntitiesOfClass(Mob.class, scan, candidate -> candidate.isAlive())) {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            if (!CONTROLLED.equals(data.getString(CONTROL_MODE))
                    || !owner.equals(data.getString(OWNER))
                    || !colonyId.equals(data.getString(CONSTRUCTION_COLONY))
                    || data.getInt(CONSTRUCTION_SITE) != siteUid) continue;
            tickConstructionClearance(level, mob, data, owner, colonyId, siteUid);
            if (!canBuild(mob) || data.contains(CONSTRUCTION_CLEAR_POS, net.minecraft.nbt.Tag.TAG_COMPOUND)) continue;
            double distance = mob.distanceToSqr(target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D);
            if (distance > 36.0D) {
                // Reuse the external-mob command controller and native navigation; no second AI system.
                setDirectOrder(mob, new Squads.Order(Squads.Kind.MOVE,
                        target.getX() + 0.5D, target.getZ() + 0.5D, ""), false);
            } else {
                capacity += 0.75D;
            }
        }
        return capacity;
    }

    public static int constructionWorkersNear(net.minecraft.server.level.ServerLevel level, String owner,
                                               String colonyId, int siteUid, BlockPos target) {
        if (level == null || owner == null || colonyId == null || target == null) return 0;
        net.minecraft.world.phys.AABB scan = new net.minecraft.world.phys.AABB(
                target.getX() - 6.0D, target.getY() - 6.0D, target.getZ() - 6.0D,
                target.getX() + 7.0D, target.getY() + 7.0D, target.getZ() + 7.0D);
        int count = 0;
        for (Mob mob : level.getEntitiesOfClass(Mob.class, scan, candidate -> candidate.isAlive())) {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            if (CONTROLLED.equals(data.getString(CONTROL_MODE))
                    && owner.equals(data.getString(OWNER))
                    && colonyId.equals(data.getString(CONSTRUCTION_COLONY))
                    && data.getInt(CONSTRUCTION_SITE) == siteUid
                    && !data.contains(CONSTRUCTION_CLEAR_POS, net.minecraft.nbt.Tag.TAG_COMPOUND)
                    && canBuild(mob)
                    && mob.distanceToSqr(target.getX() + 0.5D, target.getY() + 0.5D, target.getZ() + 0.5D) <= 36.0D)
                count++;
        }
        return count;
    }

    /** Release only the construction lease; preserve adopted ownership, squad and native mob identity. */
    public static void releaseConstruction(Mob mob, String colonyId, int siteUid) {
        if (mob == null || colonyId == null) return;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        if (!colonyId.equals(data.getString(CONSTRUCTION_COLONY)) || data.getInt(CONSTRUCTION_SITE) != siteUid) return;
        data.remove(CONSTRUCTION_COLONY);
        data.remove(CONSTRUCTION_SITE);
        data.remove(CONSTRUCTION_CLEAR_POS);
        data.remove(CONSTRUCTION_CLEAR_MODE);
        data.remove(CONSTRUCTION_CLEAR_TICKS);
        restoreConstructionOrder(mob, data);
    }

    public static void releaseConstructionSite(net.minecraft.server.level.ServerLevel level, String owner,
                                                String colonyId, int siteUid, net.minecraft.core.BlockPos min,
                                                int sx, int sy, int sz) {
        if (level == null || owner == null || colonyId == null || min == null) return;
        // Clearance workers can be as far as 48 blocks from the footprint while
        // travelling to an obstruction. Include that dispatch radius or their leases
        // would survive a cancelled/completed site until another command replaces them.
        net.minecraft.world.phys.AABB bounds = new net.minecraft.world.phys.AABB(
                min.getX() - 49.0D, min.getY() - 25.0D, min.getZ() - 49.0D,
                min.getX() + Math.max(1, sx) + 49.0D,
                min.getY() + Math.max(1, sy) + 25.0D,
                min.getZ() + Math.max(1, sz) + 49.0D);
        for (Mob mob : level.getEntitiesOfClass(Mob.class, bounds, candidate -> true)) {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            if (owner.equals(data.getString(OWNER)) && colonyId.equals(data.getString(CONSTRUCTION_COLONY))
                    && data.getInt(CONSTRUCTION_SITE) == siteUid)
                releaseConstruction(mob, colonyId, siteUid);
        }
    }



    /** Apply a bounded stun to an adopted mob without discarding its current order or target. */
    public static boolean applyParryStun(Mob mob, int durationTicks) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive() || !isControlled(mob)) return false;
        CompoundTag root = mob.getPersistentData().getCompound(ROOT);
        long now = mob.level().getGameTime();
        long until = parryStunUntil(now, root.getLong(PARRY_STUN_UNTIL), durationTicks);
        if (until <= now) return false;
        root.putLong(PARRY_STUN_UNTIL, until);
        mob.getPersistentData().put(ROOT, root);
        mob.getNavigation().stop();
        return true;
    }

    private static boolean isParryStunned(Mob mob) {
        CompoundTag root = mob.getPersistentData().getCompound(ROOT);
        long until = root.getLong(PARRY_STUN_UNTIL);
        if (until <= mob.level().getGameTime()) {
            if (root.contains(PARRY_STUN_UNTIL)) {
                root.remove(PARRY_STUN_UNTIL);
                mob.getPersistentData().put(ROOT, root);
            }
            return false;
        }
        return true;
    }

    static long parryStunUntil(long now, long existingUntil, int durationTicks) {
        int bounded = Math.max(0, Math.min(40, durationTicks));
        return Math.max(existingUntil, now + bounded);
    }

    /** Explicit tactical override. AUTO restores distance/ammunition-based switching. */
    public static void setCombatMode(Mob mob, String mode) {
        if (mob == null || mob.level().isClientSide) return;
        dev.worldforge.troops.FormationFrontlinePolicy.CombatMode parsed =
                dev.worldforge.troops.FormationFrontlinePolicy.combatMode(mode);
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        data.putString("combat_mode", parsed.name());
        mob.getPersistentData().put(ROOT, data);
    }

    /** Adapter hook for entities with a real finite ammunition inventory. */
    public static void setRangedAmmoRemaining(Mob mob, int remaining) {
        if (mob == null || mob.level().isClientSide) return;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        data.putInt("ranged_ammo_remaining", Math.max(0, remaining));
        data.putBoolean("ranged_ammo_tracked", true);
        mob.getPersistentData().put(ROOT, data);
    }


    /** Player-facing per-mob toggle; AUTO is the default, OFF disables auto-retreat, MANUAL waits for an explicit request. */
    public static void setWoundedRetreatMode(Mob mob, String mode) {
        if (mob == null || mob.level().isClientSide) return;
        var parsed = dev.worldforge.troops.FormationFrontlinePolicy.woundedRetreatMode(mode);
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        data.putString("wounded_retreat_mode", parsed.name());
        if (parsed != dev.worldforge.troops.FormationFrontlinePolicy.WoundedRetreatMode.MANUAL)
            data.putBoolean("wounded_retreat_manual_request", false);
        mob.getPersistentData().put(ROOT, data);
    }

    /** Manual retreat request for the selected participant; false cancels a pending request. */
    public static void requestWoundedRetreat(Mob mob, boolean retreat) {
        if (mob == null || mob.level().isClientSide) return;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        data.putString("wounded_retreat_mode", "MANUAL");
        data.putBoolean("wounded_retreat_manual_request", retreat);
        mob.getPersistentData().put(ROOT, data);
    }

    private static final String COMBAT_ANCHOR = "combat_anchor";
    private static final String COMBAT_ANCHOR_GENERATION = "combat_anchor_generation";

    /** Freeze the member's assigned formation post for the lifetime of this attack order. */
    private static void updateCombatAnchor(Mob mob, Squads.Order order, long generation) {
        CompoundTag root = mob.getPersistentData().getCompound(ROOT);
        if (order == null || order.kind() != Squads.Kind.ATTACK) {
            root.remove(COMBAT_ANCHOR);
            root.remove(COMBAT_ANCHOR_GENERATION);
            mob.getPersistentData().put(ROOT, root);
            return;
        }
        if (root.contains(COMBAT_ANCHOR)
                && root.getLong(COMBAT_ANCHOR_GENERATION) == generation) return;
        CompoundTag anchor = new CompoundTag();
        if (root.contains(FORMATION_TARGET)) {
            CompoundTag slot = root.getCompound(FORMATION_TARGET);
            anchor.putDouble("x", slot.getDouble("x"));
            anchor.putDouble("z", slot.getDouble("z"));
        } else {
            anchor.putDouble("x", mob.getX());
            anchor.putDouble("z", mob.getZ());
        }
        root.put(COMBAT_ANCHOR, anchor);
        root.putLong(COMBAT_ANCHOR_GENERATION, generation);
        mob.getPersistentData().put(ROOT, root);
    }

    private static void setDirectOrder(Mob mob, Squads.Order order, boolean queued) {
        mob.getPersistentData().putString("wf_troops_tactical_order",
                order == null ? "" : order.kind().name());
        mob.getPersistentData().putLong("wf_troops_tactical_order_generation",
                mob.getPersistentData().getLong("wf_troops_tactical_order_generation") + 1L);
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        CompoundTag encoded = encodeOrder(order);
        if (order.kind() == Squads.Kind.PATROL && !queued) {
            data.putDouble(PATROL_ORIGIN_X, mob.getX());
            data.putDouble(PATROL_ORIGIN_Z, mob.getZ());
            data.putDouble(PATROL_DESTINATION_X, order.x());
            data.putDouble(PATROL_DESTINATION_Z, order.z());
            data.putBoolean(PATROL_RETURNING, false);
        }
        if (order.kind() == Squads.Kind.STOP) {
            data.remove(PATROL_ORIGIN_X);
            data.remove(PATROL_ORIGIN_Z);
            data.remove(PATROL_DESTINATION_X);
            data.remove(PATROL_DESTINATION_Z);
            data.remove(PATROL_RETURNING);
            mob.getPersistentData().putString("wf_troops_tactical_order", "STOP");
            data.remove(DIRECT_ORDER);
            data.remove(QUEUED_ORDERS);
            mob.getPersistentData().put(ROOT, data);
            detachCommandGoals(mob);
            restoreCustomAi(mob);
            return;
        }
        if (queued && data.contains(DIRECT_ORDER)) {
            ListTag queue = data.getList(QUEUED_ORDERS, net.minecraft.nbt.Tag.TAG_COMPOUND);
            CompoundTag tail = queue.isEmpty() ? data.getCompound(DIRECT_ORDER) : queue.getCompound(queue.size() - 1);
            if (tail.equals(encoded)) return;
            if (queue.size() < ExternalOrderQueuePolicy.MAX_QUEUED_ORDERS) queue.add(encoded);
            data.put(QUEUED_ORDERS, queue);
        } else {
            if (data.getCompound(DIRECT_ORDER).equals(encoded) && !data.contains(QUEUED_ORDERS)) return;
            data.put(DIRECT_ORDER, encoded);
            if (!queued) data.remove(QUEUED_ORDERS);
        }
        mob.getPersistentData().put(ROOT, data);
        attachStandalone(mob, order, data.getString(OWNER));
    }

    private static CompoundTag encodeOrder(Squads.Order order) {
        CompoundTag tag = new CompoundTag(); tag.putInt("kind", order.kind().ordinal()); tag.putDouble("x", order.x());
        if (order.hasAltitude()) tag.putDouble("y", order.y());
        tag.putDouble("z", order.z()); tag.putString("target", order.target() == null ? "" : order.target()); return tag;
    }

    private static Squads.Order decodeOrder(CompoundTag tag) {
        int kind = tag.getInt("kind");
        double x = tag.getDouble("x"), z = tag.getDouble("z");
        double y = tag.contains("y") ? tag.getDouble("y") : Double.NaN;
        if (!Double.isNaN(y) && (!Double.isFinite(y) || y < -2048.0D || y > 4096.0D)) return null;
        if (!ExternalOrderQueuePolicy.validPersistedOrder(kind, Squads.Kind.values().length,
                Squads.Kind.STOP.ordinal(), x, z)) return null;
        return new Squads.Order(Squads.Kind.values()[kind], x, y, z, tag.getString("target"));
    }

    private static void advanceDirectQueue(Mob mob) {
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        ListTag queue = data.getList(QUEUED_ORDERS, net.minecraft.nbt.Tag.TAG_COMPOUND);
        Squads.Order nextOrder = null;
        CompoundTag nextEncoded = null;

        // Old/corrupt saves may contain malformed entries. Never leave the completed
        // command installed when the next queue item cannot be decoded.
        while (!queue.isEmpty()) {
            CompoundTag candidate = queue.getCompound(0).copy();
            queue.remove(0);
            Squads.Order decoded = decodeOrder(candidate);
            if (decoded != null && decoded.kind() != Squads.Kind.STOP) {
                nextEncoded = candidate;
                nextOrder = decoded;
                break;
            }
        }

        if (nextOrder == null) {
            data.remove(DIRECT_ORDER);
            data.remove(QUEUED_ORDERS);
            mob.getPersistentData().put(ROOT, data);
            detachCommandGoals(mob);
            restoreCustomAi(mob);
            return;
        }

        data.put(DIRECT_ORDER, nextEncoded);
        if (queue.isEmpty()) data.remove(QUEUED_ORDERS);
        else data.put(QUEUED_ORDERS, queue);
        mob.getPersistentData().put(ROOT, data);

        CommandLease lease = COMMAND_GOALS.get(mob.getUUID());
        if (lease != null) {
            lease.movement().update(nextOrder, data.getString(ROLE), data.getString(OWNER));
            lease.targeting().update(nextOrder);
        }
    }
    /** Read-only capability inventory used by the existing mob catalog. */
    public static java.util.List<String> adapterCapabilitiesFor(Mob mob) {
        if (mob == null) return java.util.List.of();
        java.util.List<String> capabilities = new java.util.ArrayList<>();
        for (CombatAdapter adapter : COMBAT_ADAPTERS) {
            try {
                if (adapter.supports(mob)) {
                    String label = adapter.displayName();
                    String details = adapter.capabilities();
                    capabilities.add((label == null || label.isBlank() ? adapter.id() : label)
                            + ": " + (details == null || details.isBlank() ? "custom attack" : details));
                }
            } catch (RuntimeException failure) {
                capabilities.add(adapter.id() + ": adapter check failed (see server log)");
            }
        }
        return java.util.List.copyOf(capabilities);
    }

    private static double attributeValue(Mob mob,
            net.minecraft.world.entity.ai.attributes.Attribute attribute) {
        if (mob == null || attribute == null || mob.getAttribute(attribute) == null) return Double.NaN;
        double value = mob.getAttributeValue(attribute);
        return Double.isFinite(value) && value >= 0.0D ? value : Double.NaN;
    }

    /** Build a bounded capability description on the logical server for the selected entity type. */
    static MobCompatibilityPacket compatibilitySnapshot(Mob mob) {
        if (mob == null) return new MobCompatibilityPacket("", "нет", "нет", "нет", "нет", "нет", java.util.List.of());
        boolean navigation = mob.getNavigation() != null;
        boolean movementAttribute = mob.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED) != null;
        boolean ranged = mob instanceof net.minecraft.world.entity.monster.RangedAttackMob;
        java.util.List<String> adapters = adapterCapabilitiesFor(mob);
        boolean adapterMelee = false, adapterRanged = false, adapterSpecial = false, customAi = false;
        for (CombatAdapter adapter : COMBAT_ADAPTERS) {
            try {
                if (!adapter.supports(mob)) continue;
                adapterMelee |= adapter.supportsMelee(mob);
                adapterRanged |= adapter.supportsRanged(mob);
                adapterSpecial |= adapter.supportsSpecial(mob);
                customAi |= adapter.supportsCustomAi(mob);
            } catch (RuntimeException failure) {
                TroopsMod.LOGGER.warn("wf_troops: compatibility probe failed for adapter {}", adapter.id(), failure);
            }
        }
        String melee = adapterMelee ? "адаптерная оригинальная атака"
                : "доступен doHurtTarget; особые удары требуют адаптера";
        String rangedStatus = ranged || adapterRanged ? "поддерживается штатным интерфейсом/адаптером"
                : "не обнаружен RangedAttackMob или адаптер дальнего боя";
        String special = adapterSpecial ? "зарегистрирован специальный адаптер"
                : "специальная атака не обнаружена";
        String targetControl = mob.targetSelector == null ? "нет стандартного TargetSelector"
                : customAi ? "GoalSelector + адаптер нестандартного AI"
                : "стандартный GoalSelector; нестандартный AI требует отдельного адаптера";
        double maxHealth = attributeValue(mob, net.minecraft.world.entity.ai.attributes.Attributes.MAX_HEALTH);
        double attackDamage = attributeValue(mob, net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
        double armor = attributeValue(mob, net.minecraft.world.entity.ai.attributes.Attributes.ARMOR);
        double movementSpeed = attributeValue(mob, net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        double attackSpeed = attributeValue(mob, net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED);
        return new MobCompatibilityPacket(
                net.minecraftforge.registries.ForgeRegistries.ENTITY_TYPES.getKey(mob.getType()).toString(),
                navigation && movementAttribute ? "поддерживается (навигация + скорость)" : "ограничено (нет навигации или атрибута скорости)",
                melee, rangedStatus, special, targetControl, adapters,
                maxHealth, attackDamage, armor, movementSpeed, attackSpeed);
    }

    /** Converts the live ATTACK_SPEED attribute into a real server-side attack interval. */
    private static int attackIntervalTicks(Mob mob, boolean aggressive) {
        double speed = mob == null ? 1.0D : mob.getAttributeValue(
                net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_SPEED);
        if (!Double.isFinite(speed) || speed <= 0.0D) speed = 1.0D;
        int interval = (int)Math.ceil(20.0D / Math.max(0.25D, Math.min(10.0D, speed)));
        if (aggressive) interval = (int)Math.ceil(interval * 0.8D);
        return Math.max(2, Math.min(80, interval));
    }

    private static boolean executeAdaptedAttack(Mob attacker, LivingEntity target, float distanceFactor) {
        if (ExternalMobProfileAdapterRegistry.activateAbility(attacker, "primary_attack", target,
                Map.of("distance_factor", distanceFactor, "target_uuid", target.getUUID().toString()))) return true;
        for (CombatAdapter adapter : COMBAT_ADAPTERS) {
            try {
                if (adapter.supports(attacker) && adapter.attack(attacker, target, distanceFactor))
                    return true;
            } catch (RuntimeException failure) {
                // A broken optional adapter must not crash the server tick or suppress fallback combat.
                TroopsMod.LOGGER.error("wf_troops: combat adapter {} failed for {}",
                        adapter.id(), attacker.getType(), failure);
            }
        }
        return false;
    }

    private ExternalMobController() {}

    /** Adopt an existing modded mob without changing its physical identity or type. */
    static boolean adopt(Mob mob, String owner, String role) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive()
                || owner == null || owner.isBlank()) return false;
        var data = mob.getPersistentData().getCompound(ROOT);
        String previousOwner = data.getString(OWNER);
        if (!previousOwner.isBlank() && !previousOwner.equals(owner)) return false;
        data.putString(OWNER, owner);
        data.putString(ROLE, normalizeRole(role));
        String characterGlobalId = mob.getPersistentData().getString("wf_people_character");
        if (!characterGlobalId.isBlank()) data.putString("character_global_id", characterGlobalId);
        data.putString(CONTROL_MODE, CONTROLLED);
        mob.getPersistentData().put(ROOT, data);
        mob.setPersistenceRequired();
        attachAutonomousCombat(mob);
        return true;
    }

    /** Attach an adopted entity UUID to a permanent mixed squad roster. */
    static boolean enlist(Mob mob, String owner, String squadId, String role) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive()
                || owner == null || owner.isBlank() || squadId == null || squadId.isBlank()) return false;
        Squads.Squad squad = TroopsMod.SQUADS.get(squadId);
        if (squad == null || !owner.equals(squad.owner) || squad.transientSelection) return false;
        var data = mob.getPersistentData().getCompound(ROOT);
        String previousOwner = data.getString(OWNER);
        String currentSquad = data.getString(SQUAD);
        if ((!previousOwner.isBlank() && !previousOwner.equals(owner))
                || (!currentSquad.isBlank() && !currentSquad.equals(squadId))) return false;
        Squads.MemberRef ref = new Squads.MemberRef(
                Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString());
        if (!TroopsMod.SQUADS.rosterOf(squadId).contains(ref) && !TroopsMod.SQUADS.addMember(squadId, ref)) return false;
        data.putString(OWNER, owner);
        data.putString(SQUAD, squadId);
        data.putString(ROLE, normalizeRole(role));
        data.putString(CONTROL_MODE, CONTROLLED);
        // Keep the canonical wf-people identity alongside the physical UUID roster ref.
        // The mob remains the original entity; this is a cross-system identity pointer,
        // not a second participant record.
        String characterGlobalId = mob.getPersistentData().getString("wf_people_character");
        if (!characterGlobalId.isBlank()) data.putString("character_global_id", characterGlobalId);
        mob.getPersistentData().put(ROOT, data);
        mob.setPersistenceRequired();
        attachAutonomousCombat(mob);
        return true;
    }

    /** Rebind a physical external Mob after a canonical mixed-roster split/merge. */
    static boolean rebindSquad(Mob mob, String owner, String squadId) {
        if (mob == null || mob.level().isClientSide || owner == null || squadId == null) return false;
        Squads.Squad squad = TroopsMod.SQUADS.get(squadId);
        if (squad == null || !owner.equals(squad.owner)) return false;
        Squads.MemberRef ref = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString());
        if (!squad.roster.contains(ref)) return false;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        if (!owner.equals(data.getString(OWNER))) return false;
        data.putString(SQUAD, squadId);
        mob.getPersistentData().put(ROOT, data);
        restore(mob);
        return true;
    }
    /** Release command ownership without killing, replacing, or changing the mob UUID. */
    static boolean release(Mob mob) {
        if (mob == null || mob.level().isClientSide) return false;
        var data = mob.getPersistentData().getCompound(ROOT);
        String squadId = data.getString(SQUAD);
        if (data.getString(OWNER).isBlank()) return false;
        if (squadId.isBlank()) {
            detachCommandGoals(mob);
            restoreCustomAi(mob);
            data.remove(OWNER); data.remove(ROLE); data.remove(PROFILE); data.remove(CONTROL_MODE);
            data.remove(DIRECT_ORDER); data.remove(QUEUED_ORDERS); data.remove(FORMATION_TARGET);
            mob.getPersistentData().put(ROOT, data);
            return true;
        }
        Squads.MemberRef ref = new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString());
        if (!TroopsMod.SQUADS.removeMember(squadId, ref)) return false;
        detachCommandGoals(mob);
        restoreCustomAi(mob);
        data.remove(OWNER);
        data.remove(SQUAD);
        data.remove(ROLE);
        data.remove(PROFILE);
        data.remove(CONTROL_MODE);
        mob.getPersistentData().put(ROOT, data);
        return true;
    }

    static String profile(Mob mob) {
        if (mob == null) return "balanced";
        String value = mob.getPersistentData().getCompound(ROOT).getString(PROFILE);
        return java.util.Set.of("balanced", "aggressive", "defensive", "passive").contains(value)
                ? value : "balanced";
    }

    static boolean setProfile(Mob mob, String profile) {
        if (mob == null || mob.level().isClientSide || profile == null) return false;
        String normalized = profile.trim().toLowerCase(java.util.Locale.ROOT);
        if (!java.util.Set.of("balanced", "aggressive", "defensive", "passive").contains(normalized))
            return false;
        var data = mob.getPersistentData().getCompound(ROOT);
        // Standalone adopted NPCs have no permanent squad; their profile is still durable.
        if (data.getString(OWNER).isBlank()) return false;
        data.putString(PROFILE, normalized);
        mob.getPersistentData().put(ROOT, data);
        return true;
    }

    /** Reattach command goals as soon as a persisted external mob joins a loaded level. */
    static void restore(Mob mob) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive()) return;
        var data = mob.getPersistentData().getCompound(ROOT);
        // Direct-control leases are transient: after unload/reload the canonical
        // strategic order resumes, while the player's selection remains client-side.
        mob.getPersistentData().remove(DIRECT_CONTROL);
        mob.getPersistentData().remove(DIRECT_CONTROL + "_owner");
        mob.setShiftKeyDown(false);
        String squadId = data.getString(SQUAD);
        String owner = data.getString(OWNER);
        Squads.Squad squad = TroopsMod.SQUADS.get(squadId);
        String controlMode = data.getString(CONTROL_MODE);
        if (CONTROL_UNSUPPORTED.equals(controlMode)) return;
        attachAutonomousCombat(mob);
        if (squadId.isBlank()) {
            Squads.Order direct = data.contains(DIRECT_ORDER) ? decodeOrder(data.getCompound(DIRECT_ORDER)) : null;
            if (direct == null || direct.kind() == Squads.Kind.STOP) {
                if (data.contains(DIRECT_ORDER) || data.contains(QUEUED_ORDERS)) {
                    data.remove(DIRECT_ORDER);
                    data.remove(QUEUED_ORDERS);
                    mob.getPersistentData().put(ROOT, data);
                }
                return;
            }
            if (!owner.isBlank()) {
                ensureDefensiveAnchor(mob, direct);
                attachStandalone(mob, direct, owner);
            }
            return;
        }
        if (squad == null || owner.isBlank() || !owner.equals(squad.owner)
                || !TroopsMod.SQUADS.rosterOf(squadId).contains(
                        new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString())))
            return;
        Squads.Order restoredOrder = squad.current();
        ensureDefensiveAnchor(mob, restoredOrder);
        attach(mob, squad, restoredOrder);
    }

    private static void ensureDefensiveAnchor(Mob mob, Squads.Order order) {
        if (mob == null || order == null || order.kind() != Squads.Kind.HOLD) return;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        CompoundTag anchor = data.getCompound("defensive_order_anchor");
        double x = anchor.getDouble("x");
        double z = anchor.getDouble("z");
        if (data.contains("defensive_order_anchor")
                && Double.isFinite(x) && Double.isFinite(z)) return;
        CompoundTag restored = new CompoundTag();
        restored.putDouble("x", mob.getX());
        restored.putDouble("z", mob.getZ());
        data.put("defensive_order_anchor", restored);
        mob.getPersistentData().put(ROOT, data);
    }


    /** Install one low-priority autonomous combat goal for canonical Characters only. */
    private static void attachAutonomousCombat(Mob mob) {
        if (mob == null || mob.level().isClientSide
                || mob.getPersistentData().getString("wf_people_character").isBlank()
                || AUTONOMOUS_GOALS.containsKey(mob.getUUID())) return;
        AutonomousCombatGoal goal = new AutonomousCombatGoal(mob);
        AUTONOMOUS_GOALS.put(mob.getUUID(), goal);
        mob.goalSelector.addGoal(4, goal);
    }

    private static boolean hasExplicitOrders(Mob mob) {
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        if (data.contains(DIRECT_ORDER)) return true;
        String squadId = data.getString(SQUAD);
        if (squadId.isBlank()) return false;
        Squads.Squad squad = TroopsMod.SQUADS.get(squadId);
        return squad != null && squad.current() != null;
    }

    private static boolean threatensCharacterGroup(Mob mob, LivingEntity candidate) {
        if (!(candidate instanceof Mob attacker)) return false;
        LivingEntity victim = attacker.getTarget();
        if (victim == null || !victim.isAlive()) return false;
        if (victim == mob) return true;
        if (!(victim instanceof Mob ally)) return false;
        CompoundTag own = mob.getPersistentData().getCompound(ROOT);
        CompoundTag allyData = ally.getPersistentData().getCompound(ROOT);
        String owner = own.getString(OWNER);
        String allyOwner = allyData.getString(OWNER);
        if (!owner.isBlank() && owner.equals(allyOwner)) return true;
        String squad = own.getString(SQUAD);
        return !squad.isBlank() && squad.equals(allyData.getString(SQUAD));
    }

    private static boolean hostileToCharacter(Mob mob, LivingEntity candidate) {
        if (candidate == null || candidate == mob || !candidate.isAlive() || candidate.level() != mob.level())
            return false;
        if (candidate instanceof Mob other) {
            CompoundTag own = mob.getPersistentData().getCompound(ROOT);
            CompoundTag theirs = other.getPersistentData().getCompound(ROOT);
            String owner = own.getString(OWNER);
            String otherOwner = theirs.getString(OWNER);
            if (!owner.isBlank() && owner.equals(otherOwner)) return false;
            String squad = own.getString(SQUAD);
            if (!squad.isBlank() && squad.equals(theirs.getString(SQUAD))) return false;
            if (other.getTarget() == mob) return true;
        }
        if (candidate instanceof net.minecraft.world.entity.monster.Enemy) return true;
        for (CombatAdapter adapter : COMBAT_ADAPTERS) {
            try {
                if (adapter.supports(mob) && adapter.isHostile(mob, candidate)) return true;
            } catch (RuntimeException failure) {
                TroopsMod.LOGGER.error("wf_troops: hostility adapter {} failed for {}",
                        adapter.id(), mob.getType(), failure);
            }
        }
        return false;
    }

    /**
     * Autonomous defense is deliberately lower priority than player orders. It does not
     * seize vanilla/modded AI leases: native behavior remains active and can still attack.
     */
    private static final class AutonomousCombatGoal extends Goal {
        private final Mob mob;
        private LivingEntity target;
        private int cooldown;
        private int scanDelay;
        private BlockPos lastTargetBlock;

        private AutonomousCombatGoal(Mob mob) {
            this.mob = mob;
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
        }

        @Override public boolean canUse() {
            if (!mob.isAlive() || mob.getPersistentData().getBoolean(DIRECT_CONTROL) || hasExplicitOrders(mob)
                    || "passive".equals(profile(mob))) return false;
            boolean defensive = "defensive".equals(profile(mob));
            LivingEntity current = mob.getTarget();
            if (current != null && hostileToCharacter(mob, current)
                    && (!defensive || threatensCharacterGroup(mob, current))) {
                target = current;
                return true;
            }
            // Defensive NPCs protect themselves and their owner/squad, but do not
            // initiate fights against unrelated hostiles passing nearby.
            if (defensive || --scanDelay > 0) return false;
            scanDelay = 10;
            double range = mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE);
            if (!Double.isFinite(range) || range < 4.0D) range = 16.0D;
            range = Math.min("aggressive".equals(profile(mob)) ? 48.0D : 32.0D, range);
            var box = mob.getBoundingBox().inflate(range, 6.0D, range);
            target = mob.level().getEntitiesOfClass(LivingEntity.class, box,
                            candidate -> hostileToCharacter(mob, candidate)).stream()
                    .min(java.util.Comparator.comparingDouble(mob::distanceToSqr)).orElse(null);
            return target != null;
        }

        @Override public boolean canContinueToUse() {
            return target != null && target.isAlive() && !hasExplicitOrders(mob)
                    && hostileToCharacter(mob, target) && mob.distanceToSqr(target) <= 48.0D * 48.0D;
        }

        @Override public void stop() {
            if (mob.getTarget() == target) mob.setTarget(null);
            if (!mob.getNavigation().isDone()) mob.getNavigation().stop();
            target = null;
            lastTargetBlock = null;
        }

        @Override public void tick() {
            if (isParryStunned(mob)) {
                if (!mob.getNavigation().isDone()) mob.getNavigation().stop();
                return;
            }
            if (target == null || !target.isAlive() || hasExplicitOrders(mob)) return;
            mob.setTarget(target);
            mob.getLookControl().setLookAt(target, 30.0F, 30.0F);
            double distance = mob.distanceToSqr(target);
            boolean ranged = mob instanceof net.minecraft.world.entity.monster.RangedAttackMob;
            double reach = mob.getBbWidth() + target.getBbWidth() + 1.0D;
            double range = ranged ? Math.min(18.0D, Math.max(8.0D, mob.getAttributeValue(
                    net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE) * 0.65D)) : reach;
            if (distance > range * range) {
                BlockPos block = target.blockPosition();
                if (!block.equals(lastTargetBlock) || mob.getNavigation().isDone()) {
                    mob.getNavigation().moveTo(target, 1.0D);
                    lastTargetBlock = block.immutable();
                }
                return;
            }
            if (!mob.getNavigation().isDone()) mob.getNavigation().stop();
            if (cooldown > 0) { cooldown--; return; }
            mob.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            if (!executeAdaptedAttack(mob, target, 1.0F)) {
                if (ranged && distance > reach * reach) {
                    ((net.minecraft.world.entity.monster.RangedAttackMob) mob).performRangedAttack(target, 1.0F);
                } else {
                    mob.doHurtTarget(target);
                }
            }
            cooldown = attackIntervalTicks(mob, "aggressive".equals(profile(mob)));
        }
    }

    private static void notifyCommandAdapters(Mob mob, Squads.Order order, long generation, String owner) {
        if (mob == null || order == null) return;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        String target = order.target() == null ? "" : order.target();
        String signature = generation + "|" + order.kind().name() + "|" + target + "|"
                + Double.doubleToLongBits(order.x()) + "|" + Double.doubleToLongBits(order.y()) + "|"
                + Double.doubleToLongBits(order.z());
        if (signature.equals(data.getString("adapter_command_signature"))) return;
        data.putString("adapter_command_signature", signature);
        mob.getPersistentData().put(ROOT, data);
        ExternalMobProfileAdapterRegistry.notifyCommand(mob, order.kind().name(), target,
                order.x(), order.y(), order.z(),
                Map.of("generation", generation, "owner", owner == null ? "" : owner,
                        "movement_mode", CommandMovementCapabilities.movementMode(mob)));
    }

    private static void attachStandalone(Mob mob, Squads.Order order, String owner) {
        CommandMovementCapabilities.prepare(mob);
        CommandLease lease = COMMAND_GOALS.computeIfAbsent(mob.getUUID(), ignored -> {
            CommandGoal movement = new CommandGoal(mob);
            CommandTargetGoal targeting = new CommandTargetGoal(mob);
            mob.goalSelector.addGoal(0, movement);
            mob.targetSelector.addGoal(0, targeting);
            return new CommandLease(movement, targeting);
        });
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        updateCombatAnchor(mob, order,
                mob.getPersistentData().getLong("wf_troops_tactical_order_generation"));
        data = mob.getPersistentData().getCompound(ROOT);
        lease.movement().update(order, data.getString(ROLE), owner);
        lease.targeting().update(order);
        notifyCommandAdapters(mob, order,
                mob.getPersistentData().getLong("wf_troops_tactical_order_generation"), owner);
    }
    private static void attach(Mob mob, Squads.Squad squad, Squads.Order order) {
        mob.getPersistentData().putString("wf_troops_tactical_order",
                order == null ? "" : order.kind().name());
        mob.getPersistentData().putLong("wf_troops_tactical_order_generation",
                squad == null ? 0L : Math.max(0L, squad.orderGeneration()));
        if (squad != null) {
            CompoundTag formationContext = mob.getPersistentData().getCompound(ROOT);
            formationContext.putDouble("formation_center_x", squad.cx);
            formationContext.putDouble("formation_center_z", squad.cz);
            formationContext.putDouble("formation_front_yaw", squad.yaw);
            mob.getPersistentData().put(ROOT, formationContext);
        }
        CommandMovementCapabilities.prepare(mob);
        CommandLease lease = COMMAND_GOALS.computeIfAbsent(mob.getUUID(), ignored -> {
            CommandGoal movement = new CommandGoal(mob);
            CommandTargetGoal targeting = new CommandTargetGoal(mob);
            mob.goalSelector.addGoal(0, movement);
            mob.targetSelector.addGoal(0, targeting);
            return new CommandLease(movement, targeting);
        });
        var data = mob.getPersistentData().getCompound(ROOT);
        updateCombatAnchor(mob, order, squad.orderGeneration());
        data = mob.getPersistentData().getCompound(ROOT);
        lease.movement().update(order, data.getString(ROLE), squad.owner);
        lease.targeting().update(order);
        notifyCommandAdapters(mob, order, squad.orderGeneration(), squad.owner);
    }

    private static void acquireCustomAi(Mob mob) {
        ExternalMobProfileAdapterRegistry.acquireControl(mob);
        java.util.List<CombatAdapter> acquired = new java.util.ArrayList<>();
        for (CombatAdapter adapter : COMBAT_ADAPTERS) {
            try {
                if (adapter.supports(mob) && adapter.supportsCustomAi(mob) && adapter.beginControl(mob))
                    acquired.add(adapter);
            } catch (RuntimeException failure) {
                TroopsMod.LOGGER.error("wf_troops: custom AI adapter {} could not acquire {}", adapter.id(), mob.getType(), failure);
            }
        }
        if (!acquired.isEmpty()) CUSTOM_AI_LEASES.put(mob.getUUID(), new CustomAiLease(mob, java.util.List.copyOf(acquired)));
    }

    private static void restoreCustomAi(Mob mob) {
        if (mob == null) return;
        UUID id = mob.getUUID();
        CustomAiLease lease = CUSTOM_AI_LEASES.get(id);
        if (lease == null) {
            ExternalMobProfileAdapterRegistry.releaseControl(mob);
            return;
        }

        java.util.List<CombatAdapter> failed = new java.util.ArrayList<>();
        for (CombatAdapter adapter : lease.adapters()) {
            try {
                adapter.endControl(mob);
            } catch (RuntimeException failure) {
                failed.add(adapter);
                TroopsMod.LOGGER.error("wf_troops: custom AI adapter {} failed to restore {}; lease retained for retry",
                        adapter.id(), mob.getType(), failure);
            }
        }

        if (failed.isEmpty()) {
            CUSTOM_AI_LEASES.remove(id, lease);
        } else {
            CUSTOM_AI_LEASES.replace(id, lease,
                    new CustomAiLease(mob, java.util.List.copyOf(failed)));
        }
        ExternalMobProfileAdapterRegistry.releaseControl(mob);
    }

    private static void detachCommandGoals(Mob mob) {
        CommandLease lease = COMMAND_GOALS.remove(mob.getUUID());
        if (lease == null) return;
        CompoundTag data = mob.getPersistentData().getCompound(ROOT);
        ExternalMobProfileAdapterRegistry.notifyCommand(mob, "STOP", "", mob.getX(), mob.getY(), mob.getZ(),
                Map.of("generation", mob.getPersistentData().getLong("wf_troops_tactical_order_generation"),
                        "movement_mode", CommandMovementCapabilities.movementMode(mob)));
        data.remove("adapter_command_signature");
        mob.getPersistentData().put(ROOT, data);
        mob.goalSelector.removeGoal(lease.movement());
        mob.targetSelector.removeGoal(lease.targeting());
        lease.movement().stop();
        lease.targeting().stop();
    }

    /** Drop cached controller references when an entity unloads; UUID is stable across reloads. */
    static void forget(Entity entity) {
        if (!(entity instanceof Mob mob)) return;
        // EntityLeaveLevelEvent also fires during dimension transfers. Remove the
        // old goal instances and restore adapter-owned AI before a fresh lease is attached.
        CommandLease commandLease = COMMAND_GOALS.get(mob.getUUID());
        if (commandLease != null) commandLease.movement().persistRecoveryState();
        detachCommandGoals(mob);
        AutonomousCombatGoal autonomous = AUTONOMOUS_GOALS.remove(mob.getUUID());
        if (autonomous != null) mob.goalSelector.removeGoal(autonomous);
        restoreCustomAi(mob);
    }

    static void clear() {
        // Integrated-server restarts can reuse the client process. Remove the
        // actual Goal instances from their selectors before dropping our UUID maps;
        // stopping a Goal alone leaves it registered on the still-referenced Mob.
        for (Map.Entry<UUID, CommandLease> entry : COMMAND_GOALS.entrySet()) {
            CommandLease lease = entry.getValue();
            Mob mob = lease.movement().mob;
            if (mob != null) {
                mob.goalSelector.removeGoal(lease.movement());
                mob.targetSelector.removeGoal(lease.targeting());
                restoreCustomAi(mob);
            }
            lease.movement().stop();
            lease.targeting().stop();
        }
        COMMAND_GOALS.clear();
        for (Map.Entry<UUID, AutonomousCombatGoal> entry : AUTONOMOUS_GOALS.entrySet()) {
            // Entity references are held by the Goal itself; remove it before dropping the lease.
            // The goal stores its Mob as a private field, so resolve the live UUID through the server.
            Mob mob = entry.getValue().mob;
            mob.goalSelector.removeGoal(entry.getValue());
            entry.getValue().stop();
        }
        AUTONOMOUS_GOALS.clear();

        // Also restore adapter leases acquired before a command goal was installed.
        for (CustomAiLease lease : CUSTOM_AI_LEASES.values()) {
            for (CombatAdapter adapter : lease.adapters()) {
                try { adapter.endControl(lease.mob()); }
                catch (RuntimeException failure) {
                    TroopsMod.LOGGER.error("wf_troops: failed to restore custom AI adapter {}", adapter.id(), failure);
                }
            }
        }
        CUSTOM_AI_LEASES.clear();
    }

    static void step(MinecraftServer server, Squads.Squad squad) {
        if (server == null || squad == null) return;
        long generation = squad.orderGeneration();
        Squads.Order order = squad.current();
        for (Squads.MemberRef member : TroopsMod.SQUADS.controlledRosterMembers(squad)) {
            if (member.kind() != Squads.MemberKind.EXTERNAL_MOB) continue;
            UUID id;
            try { id = UUID.fromString(member.id()); }
            catch (IllegalArgumentException invalid) { continue; }
            Entity entity = TroopsMod.find(id);
            if (!(entity instanceof Mob mob) || !mob.isAlive()) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("WAITING", "Моб не загружен или UUID недоступен", false,
                                false, false, -1.0D));
                continue;
            }
            var data = mob.getPersistentData().getCompound(ROOT);
            if (!squad.owner.equals(data.getString(OWNER))) {
                TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                        new Squads.ParticipantFeedback("REJECTED", "Владелец моба не совпадает с владельцем группы",
                                true, false, true, -1.0D));
                continue;
            }
            if (squad.transientSelection) {
                if (TroopsMod.SQUADS.transientSquadFor(member) != squad) continue;
                // Keep the canonical squad link untouched. The temporary overlay is the
                // exclusive command lease; its expiry lets the canonical controller resume.
            } else if (!squad.id.equals(data.getString(SQUAD))) continue;
            Squads.Order memberOrder = order;
            if (order != null && order.kind() == Squads.Kind.REFORM) {
                if (data.getBoolean("formation_completed")) memberOrder = null;
                else if (data.contains(FORMATION_TARGET)) {
                    CompoundTag formation = data.getCompound(FORMATION_TARGET);
                    double baseX = formation.getDouble("x"), baseZ = formation.getDouble("z");
                    double[] destination = FormationRecovery.destination(mob, squad, member, baseX, baseZ,
                            squad.yaw, FormationRecovery.occupiedSlots(mob, squad));
                    CompoundTag active = data.getCompound("formation_active_target");
                    if (active.isEmpty() || Math.abs(active.getDouble("x") - destination[0]) > 0.05D
                            || Math.abs(active.getDouble("z") - destination[1]) > 0.05D) {
                        CompoundTag nextActive = new CompoundTag();
                        nextActive.putDouble("x", destination[0]);
                        nextActive.putDouble("z", destination[1]);
                        data.put("formation_active_target", nextActive);
                        mob.getPersistentData().put(ROOT, data);
                    }
                    memberOrder = new Squads.Order(Squads.Kind.REFORM, destination[0], destination[1], "");
                }
            } else {
                data.remove(FORMATION_TARGET);
                data.remove("formation_active_target");
                mob.getPersistentData().remove("wf_troops_formation_recovery");
                data.remove("formation_completed");
                mob.getPersistentData().put(ROOT, data);
            }
            if (memberOrder == null) { detachCommandGoals(mob); restoreCustomAi(mob); }
            else attach(mob, squad, memberOrder);
            // Adapter feedback is authoritative for permanent and temporary groups.
            // A completed path is not enough: verify the requested destination/target.
            net.minecraft.world.entity.ai.navigation.PathNavigation navigation = mob.getNavigation();
            String recoveryState = data.getString(MOVEMENT_FEEDBACK);
            boolean blocked = memberOrder != null && (navigation == null
                    || (!navigation.isDone() && navigation.isStuck())
                    || "STUCK".equals(recoveryState));
            boolean moving = memberOrder != null && !blocked && navigation != null && !navigation.isDone();
            // Persistent orders are never "completed" merely because a member is close
            // to its anchor. STOP/HOLD complete only after commanded navigation has ceased.
            boolean completed = memberOrder == null || (memberOrder.kind() == Squads.Kind.STOP
                    || memberOrder.kind() == Squads.Kind.HOLD) && !moving;
            double distance = -1.0D;
            String reason = "";
            if (memberOrder != null) {
                switch (memberOrder.kind()) {
                    case MOVE, REFORM, RETREAT, PATROL -> {
                        distance = Math.sqrt(mob.distanceToSqr(memberOrder.x(), mob.getY(), memberOrder.z()));
                        completed |= distance <= 1.5D && !moving;
                    }
                    case ATTACK_MOVE, ATTACK_POINT -> {
                        distance = Math.sqrt(mob.distanceToSqr(memberOrder.x(), mob.getY(), memberOrder.z()));
                        // Persistent engagement orders do not complete when their anchor is reached.
                        completed = false;
                    }
                    case FOLLOW, GUARD -> {
                        UUID followId = parseUuid(memberOrder.target().isBlank() ? squad.owner : memberOrder.target());
                        Entity followed = findInMobLevel(mob, followId);
                        if (followed == null) {
                            reason = "Ожидается загрузка цели следования";
                            moving = false;
                        } else if (!(followed instanceof LivingEntity living) || !living.isAlive() || followed == mob) {
                            blocked = true;
                            reason = "Цель следования недействительна";
                        } else {
                            distance = Math.sqrt(mob.distanceToSqr(followed));
                            // FOLLOW/GUARD remain active while in range; this is a wait,
                            // not completion, so the next target movement is still tracked.
                            if (distance <= 4.0D) moving = false;
                            completed = false;
                        }
                    }
                    case ATTACK -> {
                        Entity target = findInMobLevel(mob, parseUuid(memberOrder.target()));
                        if (target instanceof LivingEntity living && !living.isAlive()) {
                            completed = true;
                            moving = false;
                        } else if (target == null) {
                            // A target absent from this loaded dimension may simply be
                            // unloaded. Do not report STUCK or falsely complete the attack.
                            reason = "Ожидается загрузка цели атаки";
                            moving = false;
                        } else if (!(target instanceof LivingEntity) || target == mob) {
                            blocked = true;
                            reason = "Цель атаки не является допустимой живой сущностью";
                        } else {
                            LivingEntity livingTarget = (LivingEntity) target;
                            distance = Math.sqrt(mob.distanceToSqr(livingTarget));
                            // In melee/ranged reach the navigation path is intentionally
                            // stopped while CommandGoal performs repeated attacks. Report
                            // that as active execution rather than an idle WAITING state.
                            moving = moving || mob.getTarget() == livingTarget;
                            if (mob.getTarget() == livingTarget && reason.isBlank())
                                reason = "Моб выполняет атаку назначенной цели";
                        }
                    }
                    default -> { }
                }
            }
            String state = blocked ? "STUCK" : completed ? "COMPLETED"
                    : "REPATH".equals(recoveryState) ? "REPATH"
                    : moving ? "EXECUTING" : "WAITING";
            if ("STUCK".equals(recoveryState)) reason = "Застревание: исчерпаны альтернативные маршруты";
            else if ("REPATH".equals(recoveryState)) reason = "Застревание обнаружено: строится альтернативный маршрут";
            else if (blocked && reason.isBlank()) reason = "Навигация моба сообщает о застревании";
            else if (!blocked && !completed && !moving && reason.isBlank()) reason = "Навигация ожидает следующего шага";
            TroopsMod.SQUADS.setParticipantFeedback(squad.id, member, generation,
                    new Squads.ParticipantFeedback(state, reason, true, moving, blocked, distance));
        }
    }

    /**
     * Priority-zero movement lease. While a WorldForge order is active this goal owns
     * MOVE/LOOK, so ordinary wander/follow/avoidance goals cannot pull the mob away.
     * When the order ends, the goal stops and the original mod AI resumes unchanged.
     */
    static final class CommandGoal extends Goal {
        private final Mob mob;
        private Squads.Order order;
        private int attackCooldown;
        private String role = "general";
        private String owner = "";
        private UUID attackTarget;
        private int repathDelay;
        private BlockPos lastNavigationTarget;
        private UUID lastNavigationEntity;
        private double lastNavigationSpeed = Double.NaN;
        private boolean activeGoal;
        private double progressX = Double.NaN, progressY = Double.NaN, progressZ = Double.NaN;
        private int noProgressTicks;
        private int recoveryCooldown;
        private int recoveryAttempts;
        private final java.util.LinkedHashSet<BlockPos> failedWaypoints = new java.util.LinkedHashSet<>();
        private BlockPos lastPlannedWaypoint;

        private CommandGoal(Mob mob) {
            this.mob = mob;
            loadRecoveryState();
            // Hold every ordinary movement/looking action while the mob is enlisted.
            // TargetSelector is arbitrated separately by CommandTargetGoal below.
            setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
        }


        /**
         * Retreat one critically wounded frontline member behind its own line.
         * The strategic ATTACK order and target remain intact; this is a local movement
         * lease, not a squad-wide RETREAT command.
         */
        private boolean tickWoundedFrontlineRetreat() {
            CompoundTag state = mob.getPersistentData().getCompound(ROOT);
            var mode = dev.worldforge.troops.FormationFrontlinePolicy.woundedRetreatMode(
                    state.getString("wounded_retreat_mode"));
            boolean active = state.getBoolean("wounded_retreat_active");
            if (mode == dev.worldforge.troops.FormationFrontlinePolicy.WoundedRetreatMode.OFF) {
                if (active) {
                    state.putBoolean("wounded_retreat_active", false);
                    state.putBoolean("wounded_retreat_manual_request", false);
                    mob.getPersistentData().put(ROOT, state);
                    stopCommandNavigation();
                }
                return false;
            }
            double health = mob.getMaxHealth() > 0.0F ? mob.getHealth() / mob.getMaxHealth() : 1.0D;
            if (active && health >= 0.65D) {
                state.putBoolean("wounded_retreat_active", false);
                state.putBoolean("wounded_retreat_manual_request", false);
                mob.getPersistentData().put(ROOT, state);
                active = false;
            }
            if (active) {
                // The pairwise slot swap has already reserved a real rear slot for this
                // member. Move to that canonical slot instead of a guessed point behind
                // the squad center.
                state.putBoolean("rotation_move_pending", true);
                mob.getPersistentData().put(ROOT, state);
                return true;
            }
            if (mode == dev.worldforge.troops.FormationFrontlinePolicy.WoundedRetreatMode.OFF
                    || dev.worldforge.troops.FormationFrontlinePolicy.isRearSupportRole(role)) return false;
            boolean manual = mode == dev.worldforge.troops.FormationFrontlinePolicy.WoundedRetreatMode.MANUAL
                    && state.getBoolean("wounded_retreat_manual_request");
            if (!manual && mode != dev.worldforge.troops.FormationFrontlinePolicy.WoundedRetreatMode.AUTO)
                return false;
            boolean anotherRotating = false;
            String squadId = state.getString(SQUAD);
            Squads.Squad squad = squadId.isBlank() ? null : TroopsMod.SQUADS.get(squadId);
            if (squad == null || squad.transientSelection
                    || !(mob.level() instanceof net.minecraft.server.level.ServerLevel level)) return false;

            Squads.MemberRef woundedMember = null;
            for (Map.Entry<Squads.MemberRef, String> entry : squad.recipientEntities.entrySet())
                if (mob.getUUID().toString().equals(entry.getValue())) { woundedMember = entry.getKey(); break; }
            if (woundedMember == null || TroopsMod.SQUADS.formationSlot(squad.id, woundedMember) < 0) return false;

            Mob reserve = null;
            Squads.MemberRef reserveMember = null;
            double nearest = Double.POSITIVE_INFINITY;
            double yaw = squad.yaw;
            double radians = Math.toRadians(yaw);
            for (Map.Entry<Squads.MemberRef, String> entry : squad.recipientEntities.entrySet()) {
                if (entry.getKey().equals(woundedMember)) continue;
                UUID id = parseUuid(entry.getValue());
                if (id.equals(mob.getUUID())) continue;
                Entity entity = level.getEntity(id);
                if (!(entity instanceof Mob ally) || !ally.isAlive()) continue;
                CompoundTag allyState = ally.getPersistentData().getCompound(ROOT);
                if (allyState.getBoolean("wounded_retreat_active")
                        || allyState.getBoolean("rotation_move_pending")) {
                    anotherRotating = true;
                    continue;
                }
                String allyRole = allyState.getString(ROLE);
                if (dev.worldforge.troops.FormationFrontlinePolicy.isRearSupportRole(allyRole)) continue;
                double allyHealth = ally.getMaxHealth() > 0.0F
                        ? ally.getHealth() / ally.getMaxHealth() : 0.0D;
                if (allyHealth < 0.55D) continue;
                double dx = ally.getX() - mob.getX(), dz = ally.getZ() - mob.getZ();
                double forward = dx * -Math.sin(radians) + dz * Math.cos(radians);
                if (forward >= -0.75D) continue;
                double distance = dx * dx + dz * dz;
                if (distance < nearest) {
                    nearest = distance;
                    reserve = ally;
                    reserveMember = entry.getKey();
                }
            }
            boolean reserveAvailable = reserve != null;
            boolean auto = mode == dev.worldforge.troops.FormationFrontlinePolicy.WoundedRetreatMode.AUTO
                    && dev.worldforge.troops.FormationFrontlinePolicy.shouldAutoRotate(
                            health, 0.25D, true, reserveAvailable, anotherRotating);
            if ((!manual && !auto) || !reserveAvailable || anotherRotating) return false;

            // Exchange the two stable canonical slots before either unit moves. Both
            // controllers then navigate to their own newly assigned slots; all other
            // roster members and the strategic squad order remain untouched.
            if (!TroopsMod.SQUADS.swapFormationSlots(squad.id, woundedMember, reserveMember)) return false;
            CompoundTag reserveState = reserve.getPersistentData().getCompound(ROOT);
            reserveState.putBoolean("rotation_move_pending", true);
            reserveState.putBoolean("rotation_is_replacement", true);
            reserve.getPersistentData().put(ROOT, reserveState);
            state.putBoolean("wounded_retreat_active", true);
            state.putBoolean("wounded_retreat_manual_request", false);
            state.putBoolean("rotation_move_pending", true);
            mob.getPersistentData().put(ROOT, state);
            stopCommandNavigation();
            return true;
        }


        /** Move a participant to the slot currently assigned to its stable roster identity. */
        private boolean tickRotationMovement() {
            CompoundTag state = mob.getPersistentData().getCompound(ROOT);
            boolean pending = state.getBoolean("rotation_move_pending");
            boolean woundedHolding = state.getBoolean("wounded_retreat_active");
            boolean healerReturning = state.getBoolean("healing_return_pending");
            if (!pending && !woundedHolding && !healerReturning) return false;
            // A healed reserve must rejoin the active squad order; do not keep it
            // parked forever merely because its rear slot is now occupied.
            if (woundedHolding && mob.getHealth() / Math.max(1.0F, mob.getMaxHealth()) >= 0.65D) {
                state.putBoolean("wounded_retreat_active", false);
                state.putBoolean("rotation_move_pending", false);
                mob.getPersistentData().put(ROOT, state);
                stopCommandNavigation();
                return false;
            }
            String squadId = state.getString(SQUAD);
            Squads.Squad squad = squadId.isBlank() ? null : TroopsMod.SQUADS.get(squadId);
            if (squad == null || squad.transientSelection
                    || !(mob.level() instanceof net.minecraft.server.level.ServerLevel)) {
                state.putBoolean("rotation_move_pending", false);
                state.putBoolean("wounded_retreat_active", false);
                state.putBoolean("healing_return_pending", false);
                mob.getPersistentData().put(ROOT, state);
                return false;
            }
            Squads.MemberRef member = null;
            for (Map.Entry<Squads.MemberRef, String> entry : squad.recipientEntities.entrySet())
                if (mob.getUUID().toString().equals(entry.getValue())) { member = entry.getKey(); break; }
            int slot = member == null ? -1 : TroopsMod.SQUADS.formationSlot(squad.id, member);
            if (slot < 0) {
                state.putBoolean("rotation_move_pending", false);
                state.putBoolean("wounded_retreat_active", false);
                state.putBoolean("healing_return_pending", false);
                mob.getPersistentData().put(ROOT, state);
                return false;
            }
            List<Formations.Slot> local = Formations.slots(
                    squad.formation, squad.roster.size(), squad.formationSpacing, squad.formationColumns);
            if (slot >= local.size()) return true;
            List<double[]> world = Formations.place(local, squad.cx, squad.cz, squad.yaw);
            double[] destination = world.get(slot);
            double distance = mob.distanceToSqr(destination[0], mob.getY(), destination[1]);
            if (distance <= 2.25D) {
                state.putBoolean("rotation_move_pending", false);
                state.putBoolean("healing_return_pending", false);
                mob.getPersistentData().put(ROOT, state);
                stopCommandNavigation();
                return woundedHolding && mob.getHealth() / Math.max(1.0F, mob.getMaxHealth()) < 0.65D;
            }
            if (repathDelay > 0) repathDelay--;
            if (repathDelay == 0) {
                repathDelay = 8;
                requestNavigation(destination[0], mob.getY(), destination[1],
                        Math.max(0.75D, movementSpeed() * 0.9D), null);
            }
            mob.getLookControl().setLookAt(destination[0], mob.getY(), destination[1]);
            return true;
        }

        private void update(Squads.Order next, String assignedRole, String assignedOwner) {
            String normalizedRole = normalizeRole(assignedRole);
            String normalizedOwner = assignedOwner == null ? "" : assignedOwner;
            if (java.util.Objects.equals(this.order, next)
                    && this.role.equals(normalizedRole) && this.owner.equals(normalizedOwner)) return;
            boolean resumingPersistedOrder = false;
            if (this.order == null && next != null) {
                CompoundTag persisted = mob.getPersistentData().getCompound(ROOT);
                resumingPersistedOrder = persisted.getString(SQUAD).isBlank()
                        ? persisted.getCompound(DIRECT_ORDER).equals(encodeOrder(next))
                        : !persisted.getString(SQUAD).isBlank();
            }
            this.order = next;
            this.role = normalizedRole;
            this.owner = normalizedOwner;
            CompoundTag defensiveState = mob.getPersistentData().getCompound(ROOT);
            if (next == null || !isDefensiveOrder(next.kind())) {
                defensiveState.remove("defensive_order_anchor");
            } else if (next.kind() == Squads.Kind.HOLD && !resumingPersistedOrder) {
                CompoundTag anchor = new CompoundTag();
                anchor.putDouble("x", mob.getX());
                anchor.putDouble("z", mob.getZ());
                defensiveState.put("defensive_order_anchor", anchor);
            }
            mob.getPersistentData().put(ROOT, defensiveState);
            if (next != null && next.kind() == Squads.Kind.ATTACK)
                this.attackTarget = parseUuid(next.target());
            else this.attackTarget = null;
            // A genuinely new command must be acted on immediately, not after the
            // previous command's repath throttle expires.
            this.repathDelay = 0;
            this.noProgressTicks = 0;
            this.recoveryCooldown = 0;
            if (!resumingPersistedOrder) {
                this.recoveryAttempts = 0;
                this.failedWaypoints.clear();
                this.lastPlannedWaypoint = null;
                clearRecoveryState();
            }
            this.progressX = mob.getX(); this.progressY = mob.getY(); this.progressZ = mob.getZ();
            this.lastNavigationTarget = null;
            this.lastNavigationEntity = null;
            this.lastNavigationSpeed = Double.NaN;
        }

        private void loadRecoveryState() {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            ListTag saved = data.getList(FAILED_WAYPOINTS, net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < saved.size() && failedWaypoints.size() < 12; i++) {
                CompoundTag point = saved.getCompound(i);
                failedWaypoints.add(new BlockPos(point.getInt("x"), point.getInt("y"), point.getInt("z")));
            }
            if (data.contains(LAST_WAYPOINT, net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                CompoundTag point = data.getCompound(LAST_WAYPOINT);
                lastPlannedWaypoint = new BlockPos(point.getInt("x"), point.getInt("y"), point.getInt("z")).immutable();
            }
        }

        private void persistRecoveryState() {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            ListTag saved = new ListTag();
            for (BlockPos point : failedWaypoints) {
                CompoundTag encoded = new CompoundTag();
                encoded.putInt("x", point.getX()); encoded.putInt("y", point.getY()); encoded.putInt("z", point.getZ());
                saved.add(encoded);
            }
            data.put(FAILED_WAYPOINTS, saved);
            if (lastPlannedWaypoint != null) {
                CompoundTag point = new CompoundTag();
                point.putInt("x", lastPlannedWaypoint.getX());
                point.putInt("y", lastPlannedWaypoint.getY());
                point.putInt("z", lastPlannedWaypoint.getZ());
                data.put(LAST_WAYPOINT, point);
            } else data.remove(LAST_WAYPOINT);
            mob.getPersistentData().put(ROOT, data);
        }

        private void clearRecoveryState() {
            CompoundTag data = mob.getPersistentData().getCompound(ROOT);
            data.remove(FAILED_WAYPOINTS);
            data.remove(LAST_WAYPOINT);
            data.remove(MOVEMENT_FEEDBACK);
            mob.getPersistentData().put(ROOT, data);
        }

        // MAQAN owns strategic movement. In native combat reach its command goal releases
        // MOVE/LOOK/JUMP so the mob's own combat goals can execute their authored attacks.
        /**
         * Yield the command movement flags only when the mob can genuinely execute its
         * own combat. ATTACK uses the exact commanded target; HOLD/GUARD/FOLLOW may defend
         * against a native target, but only while it is already inside weapon reach.
         * This prevents a native melee goal from turning a hold/guard order into pursuit.
         */
        private void sanitizeNativeDefensiveTarget(Squads.Order active) {
            if (active == null || !isDefensiveOrder(active.kind())) return;
            LivingEntity current = mob.getTarget();
            if (current == null) return;
            boolean allied = current.isAlliedTo(mob);
            boolean hostile = hostileToCharacter(mob, current);
            if (shouldClearNativeDefensiveTarget(allied, hostile)) mob.setTarget(null);
        }

        static boolean isDefensiveOrder(Squads.Kind kind) {
            return kind == Squads.Kind.HOLD || kind == Squads.Kind.GUARD || kind == Squads.Kind.FOLLOW;
        }

        static boolean shouldClearNativeDefensiveTarget(boolean allied, boolean hostile) {
            return allied || !hostile;
        }

        private void acquireAttackMoveTarget(Squads.Order active) {
            if ("passive".equals(mob.getPersistentData().getCompound(ROOT).getString(PROFILE))) return;
            LivingEntity current = mob.getTarget();
            double radius = active.kind() == Squads.Kind.ATTACK_POINT
                    ? dev.worldforge.troops.FormationCombatBounds.engagementRadius(role) : 16.0D;
            if (current != null && current.isAlive() && hostileToCharacter(mob, current)
                    && mob.distanceToSqr(current) <= radius * radius
                    && (active.kind() != Squads.Kind.ATTACK_POINT
                        || current.distanceToSqr(active.x(), current.getY(), active.z()) <= radius * radius)) return;
            if (current != null && (!hostileToCharacter(mob, current)
                    || active.kind() == Squads.Kind.ATTACK_POINT
                    && current.distanceToSqr(active.x(), current.getY(), active.z()) > radius * radius)) mob.setTarget(null);
            CompoundTag state = mob.getPersistentData().getCompound(ROOT);
            long now = mob.level().getGameTime();
            if (now < state.getLong("attack_move_next_scan")) return;
            state.putLong("attack_move_next_scan", now + 8L);
            mob.getPersistentData().put(ROOT, state);
            double followRange = mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE);
            if (!Double.isFinite(followRange) || followRange < 4.0D) followRange = 16.0D;
            double range = Math.min(radius, Math.min(16.0D, followRange));
            var box = active.kind() == Squads.Kind.ATTACK_POINT
                    ? new net.minecraft.world.phys.AABB(active.x() - radius, mob.getY() - 6.0D,
                        active.z() - radius, active.x() + radius, mob.getY() + 6.0D, active.z() + radius)
                    : mob.getBoundingBox().inflate(range, 6.0D, range);
            LivingEntity target = mob.level().getEntitiesOfClass(LivingEntity.class, box,
                            candidate -> hostileToCharacter(mob, candidate)
                                    && (active.kind() != Squads.Kind.ATTACK_POINT
                                        || candidate.distanceToSqr(active.x(), candidate.getY(), active.z()) <= radius * radius))
                    .stream().min(java.util.Comparator.comparingDouble(mob::distanceToSqr)).orElse(null);
            if (target != null) mob.setTarget(target);
        }

        private boolean hasAttackPointTargetInArea(Squads.Order active) {
            if (active == null || active.kind() != Squads.Kind.ATTACK_POINT) return false;
            double radius = dev.worldforge.troops.FormationCombatBounds.engagementRadius(role);
            var area = new net.minecraft.world.phys.AABB(active.x() - radius, mob.getY() - 8.0D,
                    active.z() - radius, active.x() + radius, mob.getY() + 8.0D, active.z() + radius);
            return !mob.level().getEntitiesOfClass(LivingEntity.class, area,
                    candidate -> hostileToCharacter(mob, candidate)
                            && candidate.distanceToSqr(active.x(), candidate.getY(), active.z()) <= radius * radius)
                    .isEmpty();
        }

        private boolean nativeCombatInReach() {
            if (order == null || "passive".equals(mob.getPersistentData().getCompound(ROOT).getString(PROFILE))
                    || !hasNativeCombatGoal(mob)) return false;
            LivingEntity target = null;
            if (order.kind() == Squads.Kind.ATTACK) {
                Entity entity = findInMobLevel(mob, parseUuid(order.target()));
                if (entity instanceof LivingEntity living) target = living;
            } else if (order.kind() == Squads.Kind.HOLD || order.kind() == Squads.Kind.GUARD
                    || order.kind() == Squads.Kind.FOLLOW || order.kind() == Squads.Kind.ATTACK_MOVE
                    || order.kind() == Squads.Kind.ATTACK_POINT) {
                target = mob.getTarget();
            } else {
                return false;
            }
            if (target == null || !target.isAlive() || target == mob || target.level() != mob.level()) return false;
            if (!nativeTargetWithinCommandBounds(target)) return false;
            double reach = nativeCombatReach(target);
            return mob.distanceToSqr(target) <= reach * reach;
        }

        /**
         * Native combat may borrow movement only inside the tactical engagement area.
         * In particular, a close target outside an ATTACK formation anchor must not
         * cause a native melee goal to bypass MAQAN's chase boundary.
         */
        private boolean nativeTargetWithinCommandBounds(LivingEntity target) {
            if (order == null) return true;
            CompoundTag state = mob.getPersistentData().getCompound(ROOT);
            if (order.kind() == Squads.Kind.ATTACK_POINT) {
                double radius = dev.worldforge.troops.FormationCombatBounds.engagementRadius(role);
                return dev.worldforge.troops.FormationCombatBounds.withinEngagementArea(
                        order.x(), order.z(), target.getX(), target.getZ(), radius);
            }
            if (order.kind() == Squads.Kind.ATTACK) {
                if (!state.contains(COMBAT_ANCHOR)) return true;
                CompoundTag anchor = state.getCompound(COMBAT_ANCHOR);
                double radius = dev.worldforge.troops.FormationCombatBounds.engagementRadius(role);
                return isCombatEngagementWithinAnchor(anchor.getDouble("x"), anchor.getDouble("z"), radius,
                        mob.getX(), mob.getZ(), target.getX(), target.getZ());
            }
            if (!isDefensiveOrder(order.kind())) return false;

            double anchorX;
            double anchorZ;
            if (order.kind() == Squads.Kind.HOLD) {
                if (!state.contains("defensive_order_anchor")) {
                    ensureDefensiveAnchor(mob, order);
                    state = mob.getPersistentData().getCompound(ROOT);
                }
                CompoundTag anchor = state.getCompound("defensive_order_anchor");
                anchorX = anchor.getDouble("x");
                anchorZ = anchor.getDouble("z");
                if (!Double.isFinite(anchorX) || !Double.isFinite(anchorZ)) return false;
            } else {
                UUID protectedId = parseUuid(order.target().isBlank() ? owner : order.target());
                Entity protectedEntity = findInMobLevel(mob, protectedId);
                if (!(protectedEntity instanceof LivingEntity living) || !living.isAlive() || living == mob)
                    return false;
                anchorX = living.getX();
                anchorZ = living.getZ();
            }
            double radius = defensiveEngagementRadius(role);
            return isCombatEngagementWithinAnchor(anchorX, anchorZ, radius,
                    mob.getX(), mob.getZ(), target.getX(), target.getZ());
        }

        static double defensiveEngagementRadius(String role) {
            return Math.max(6.0D, Math.min(12.0D,
                    dev.worldforge.troops.FormationCombatBounds.engagementRadius(role)));
        }

        static boolean outsideDefensiveLeash(double anchorX, double anchorZ,
                                             double memberX, double memberZ, double radius) {
            double dx = memberX - anchorX;
            double dz = memberZ - anchorZ;
            return dx * dx + dz * dz > radius * radius;
        }

        /**
         * If a native goal has already moved a defensive unit outside its protected
         * radius, reclaim movement and return it to the command anchor. Combat yielding
         * remains available once the unit is back inside the engagement area.
         */
        private boolean enforceDefensiveLeash(Squads.Order active) {
            if (active == null || !isDefensiveOrder(active.kind())) return false;
            CompoundTag state = mob.getPersistentData().getCompound(ROOT);
            double anchorX;
            double anchorZ;
            Entity protectedEntity = null;
            if (active.kind() == Squads.Kind.HOLD) {
                if (!state.contains("defensive_order_anchor")) return false;
                CompoundTag anchor = state.getCompound("defensive_order_anchor");
                anchorX = anchor.getDouble("x");
                anchorZ = anchor.getDouble("z");
            } else {
                UUID protectedId = parseUuid(active.target().isBlank() ? owner : active.target());
                protectedEntity = findInMobLevel(mob, protectedId);
                if (protectedEntity == null || protectedEntity == mob || !protectedEntity.isAlive()) {
                    stopCommandNavigation();
                    mob.getPersistentData().putString("wf_troops_defensive_status",
                            "WAITING_FOR_PROTECTED_ENTITY_IN_CURRENT_DIMENSION");
                    return true;
                }
                mob.getPersistentData().remove("wf_troops_defensive_status");
                anchorX = protectedEntity.getX();
                anchorZ = protectedEntity.getZ();
            }
            double radius = defensiveEngagementRadius(role);
            if (!outsideDefensiveLeash(anchorX, anchorZ, mob.getX(), mob.getZ(), radius)) return false;

            // Cancel the out-of-bounds native path before issuing the return path.
            stopCommandNavigation();
            if (protectedEntity == null) {
                if (repathDelay > 0) repathDelay--;
                if (repathDelay == 0) {
                    repathDelay = 8;
                    requestNavigation(anchorX, mob.getY(), anchorZ, movementSpeed(), null);
                }
                mob.getLookControl().setLookAt(anchorX, mob.getY(), anchorZ);
            } else {
                if (repathDelay > 0) repathDelay--;
                if (repathDelay == 0) {
                    repathDelay = 8;
                    requestNavigation(anchorX, protectedEntity.getY(), anchorZ, movementSpeed(), protectedEntity);
                }
                mob.getLookControl().setLookAt(protectedEntity, 30.0F, 30.0F);
            }
            return true;
        }

        static boolean isCombatEngagementWithinAnchor(double anchorX, double anchorZ, double radius,
                                                       double memberX, double memberZ,
                                                       double targetX, double targetZ) {
            return dev.worldforge.troops.FormationCombatBounds.withinEngagementArea(
                    anchorX, anchorZ, memberX, memberZ, radius)
                    && dev.worldforge.troops.FormationCombatBounds.withinEngagementArea(
                    anchorX, anchorZ, targetX, targetZ, radius);
        }

        private double nativeCombatReach(LivingEntity target) {
            double followRange = mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE);
            if (!Double.isFinite(followRange) || followRange < 4.0D) followRange = 16.0D;
            if (mob instanceof net.minecraft.world.entity.monster.RangedAttackMob)
                return Math.min(16.0D, Math.max(6.0D, followRange * 0.65D));
            return Math.max(1.5D, mob.getBbWidth() + target.getBbWidth() + 1.0D);
        }

        private void refreshGoalFlags() {
            setFlags(nativeCombatInReach() ? EnumSet.noneOf(Flag.class)
                    : EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
        }

        @Override public boolean canUse() {
            refreshGoalFlags();
            return isControlled(mob) && (mob.getPersistentData().getBoolean(DIRECT_CONTROL) || order != null);
        }

        @Override public boolean canContinueToUse() {
            refreshGoalFlags();
            return isControlled(mob) && (mob.getPersistentData().getBoolean(DIRECT_CONTROL) || order != null);
        }

        @Override public void start() {
            repathDelay = 0;
            if (!activeGoal) {
                activeGoal = true;
                activeCommandMovementGoals++;
            }
        }

        @Override public void stop() {
            if (activeGoal) {
                activeGoal = false;
                activeCommandMovementGoals = Math.max(0, activeCommandMovementGoals - 1);
            }
            // Do not cancel a navigation path created by a native controller after the
            // WorldForge lease ends. The current commanded path is replaced by native AI.
            order = null;
            lastNavigationTarget = null;
            lastNavigationEntity = null;
            lastNavigationSpeed = Double.NaN;
            noProgressTicks = 0;
            recoveryCooldown = 0;
            recoveryAttempts = 0;
            failedWaypoints.clear();
            lastPlannedWaypoint = null;
        }

        private void requestNavigation(double x, double y, double z, double speed, Entity target) {
            if (!CommandMovementCapabilities.allowsCommandNavigation(mob)) {
                stopCommandNavigation();
                mob.getPersistentData().putString("wf_troops_movement_mode_status",
                        "UNSUPPORTED_" + CommandMovementCapabilities.movementMode(mob));
                return;
            }
            mob.getPersistentData().remove("wf_troops_movement_mode_status");
            BlockPos destination = BlockPos.containing(x, y, z);
            UUID targetId = target == null ? null : target.getUUID();
            PathNavigation navigation = mob.getNavigation();
            if (navigation == null) {
                // Some third-party Mob implementations intentionally omit vanilla
                // navigation. Give an installed capability adapter the first chance;
                // otherwise fail closed instead of crashing the server tick.
                if (ExternalMobProfileAdapterRegistry.navigate(mob, x, y, z, speed, target)) {
                    lastNavigationTarget = destination.immutable();
                    lastNavigationEntity = targetId;
                    lastNavigationSpeed = speed;
                    mob.getPersistentData().putString("wf_troops_movement_mode_status",
                            "ADAPTER_NAVIGATION");
                } else {
                    stopCommandNavigation();
                    mob.getPersistentData().putString("wf_troops_movement_mode_status",
                            "UNSUPPORTED_NO_NATIVE_NAVIGATION");
                }
                return;
            }
            if (destination.equals(lastNavigationTarget)
                    && java.util.Objects.equals(targetId, lastNavigationEntity)
                    && Math.abs(speed - lastNavigationSpeed) < 0.001
                    && !navigation.isDone()) return;

            if (ExternalMobProfileAdapterRegistry.navigate(mob, x, y, z, speed, target)) {
                lastNavigationTarget = destination.immutable();
                lastNavigationEntity = targetId;
                lastNavigationSpeed = speed;
                return;
            }

            // Ground participants use the shared 3D planner to choose a safe next
            // waypoint, while their native PathNavigation/MoveControl still performs
            // collision handling, jumping and species-specific motion. Moving targets,
            // aquatic mobs and flyers remain on their native navigation implementation.
            if (target == null && mob.getNavigation() instanceof net.minecraft.world.entity.ai.navigation.GroundPathNavigation) {
                TraversalProfile traversal = CommandMovementCapabilities.profile(mob);
                if (traversal.walk()) {
                    MinecraftTraversalEnvironment environment = new MinecraftTraversalEnvironment(mob, traversal);
                    for (BlockPos failed : failedWaypoints) environment.exclude(failed);
                    TraversalPlanner.Result route = environment.findPath(x, z, 640, 12);
                    if (route.complete() && route.path().size() > 1) {
                        TraversalPlanner.Node waypoint = route.path().get(1);
                        lastPlannedWaypoint = new BlockPos(waypoint.x(), waypoint.y(), waypoint.z()).immutable();
                        failedWaypoints.remove(lastPlannedWaypoint);
                        persistRecoveryState();
                        x = waypoint.x() + 0.5D;
                        y = waypoint.y();
                        z = waypoint.z() + 0.5D;
                    }
                    // If the bounded planner cannot produce a route, preserve the
                    // existing native navigation fallback instead of freezing a mob.
                }
            }
            if (target == null) mob.getNavigation().moveTo(x, y, z, speed);
            else mob.getNavigation().moveTo(target, speed);
            lastNavigationTarget = destination.immutable();
            lastNavigationEntity = targetId;
            lastNavigationSpeed = speed;
        }

        private void stopCommandNavigation() {
            PathNavigation navigation = mob.getNavigation();
            if (navigation != null && !navigation.isDone()) navigation.stop();
            lastNavigationTarget = null;
            lastNavigationEntity = null;
            lastNavigationSpeed = Double.NaN;
        }

        @Override public void tick() {
            // The direct-input lease owns movement/look until it expires or is released.
            // Native navigation still advances; only the competing strategic goal pauses.
            if (mob.getPersistentData().getBoolean(DIRECT_CONTROL)) return;
            Squads.Order active = order;
            sanitizeNativeDefensiveTarget(active);
            PathNavigation navigation = mob.getNavigation();
            if (isParryStunned(mob)) {
                stopCommandNavigation();
                return;
            }
            if (enforceDefensiveLeash(active)) return;
            String profile = mob.getPersistentData().getCompound(ROOT).getString(PROFILE);
            if (profile.isBlank()) profile = "balanced";
            if (active == null) {
                if (mob.getPersistentData().getBoolean(DIRECT_CONTROL)) return;
                stopCommandNavigation();
                return;
            }
            CompoundTag movementState = mob.getPersistentData();
            String healingPatient = movementState.getString("wf_people_healing_patient");
            if (!healingPatient.isBlank()
                    && mob.level().getGameTime() < movementState.getLong("wf_people_healing_until"))
                return;
            if (!healingPatient.isBlank()) {
                movementState.remove("wf_people_healing_patient");
                movementState.remove("wf_people_healing_until");
                movementState.remove("wf_people_healing_repath");
            }
            if (tickRotationMovement()) return;
            if (recoveryCooldown > 0) recoveryCooldown--;
            if (active.kind() == Squads.Kind.MOVE || active.kind() == Squads.Kind.REFORM
                    || active.kind() == Squads.Kind.RETREAT || active.kind() == Squads.Kind.PATROL
                    || active.kind() == Squads.Kind.ATTACK_MOVE) {
                double moved = Double.isFinite(progressX)
                        ? mob.distanceToSqr(progressX, progressY, progressZ) : Double.MAX_VALUE;
                if (moved >= 0.04D) {
                    noProgressTicks = 0;
                    progressX = mob.getX(); progressY = mob.getY(); progressZ = mob.getZ();
                    CompoundTag feedback = mob.getPersistentData().getCompound(ROOT);
                    feedback.remove(MOVEMENT_FEEDBACK);
                    mob.getPersistentData().put(ROOT, feedback);
                } else if (navigation != null && !navigation.isDone()) {
                    noProgressTicks++;
                }
                if (noProgressTicks >= 30 && recoveryCooldown == 0) {
                    BlockPos failed = lastPlannedWaypoint;
                    if (failed != null && failedWaypoints.size() < 12) failedWaypoints.add(failed.immutable());
                    persistRecoveryState();
                    stopCommandNavigation();
                    noProgressTicks = 0;
                    recoveryAttempts++;
                    recoveryCooldown = Math.min(40, 8 + recoveryAttempts * 8);
                    repathDelay = 0;
                    progressX = mob.getX(); progressY = mob.getY(); progressZ = mob.getZ();
                    if (recoveryAttempts >= 4 && failedWaypoints.size() >= 4) {
                        CompoundTag feedback = mob.getPersistentData().getCompound(ROOT);
                        feedback.putString(MOVEMENT_FEEDBACK, "STUCK");
                        mob.getPersistentData().put(ROOT, feedback);
                    } else {
                        CompoundTag feedback = mob.getPersistentData().getCompound(ROOT);
                        feedback.putString(MOVEMENT_FEEDBACK, "REPATH");
                        mob.getPersistentData().put(ROOT, feedback);
                    }
                }
            } else {
                noProgressTicks = 0;
                progressX = mob.getX(); progressY = mob.getY(); progressZ = mob.getZ();
            }
            switch (active.kind()) {
                case MOVE, REFORM, RETREAT, PATROL -> {
                    if (repathDelay > 0) repathDelay--;
                    if (repathDelay == 0) {
                        double x = active.x(), z = active.z();
                        repathDelay = 10;
                        requestNavigation(x, active.hasAltitude() ? active.y()
                                : CommandMovementCapabilities.commandAltitude(mob, mob.getY()), z, movementSpeed(), null);
                    }
                    mob.getLookControl().setLookAt(active.x(), active.hasAltitude() ? active.y() : mob.getY(), active.z());
                }
                case ATTACK_MOVE, ATTACK_POINT -> {
                    acquireAttackMoveTarget(active);
                    LivingEntity engagementTarget = mob.getTarget();
                    if (nativeCombatInReach()) {
                        stopCommandNavigation();
                        if (engagementTarget != null) mob.getLookControl().setLookAt(engagementTarget, 30.0F, 30.0F);
                    } else {
                        if (repathDelay > 0) repathDelay--;
                        if (repathDelay == 0) {
                            repathDelay = 8;
                            // Attack-point units may close distance to a valid target,
                            // but the native combat bounds keep that chase inside the
                            // assigned engagement area. With no target they move to the anchor.
                            if (active.kind() == Squads.Kind.ATTACK_POINT && engagementTarget != null
                                    && nativeTargetWithinCommandBounds(engagementTarget)) {
                                requestNavigation(engagementTarget.getX(), engagementTarget.getY(),
                                        engagementTarget.getZ(), movementSpeed(), engagementTarget);
                            } else {
                                requestNavigation(active.x(), active.hasAltitude() ? active.y()
                                        : CommandMovementCapabilities.commandAltitude(mob, mob.getY()), active.z(),
                                        movementSpeed(), null);
                            }
                        }
                        if (engagementTarget != null) mob.getLookControl().setLookAt(engagementTarget, 30.0F, 30.0F);
                        else mob.getLookControl().setLookAt(active.x(),
                                active.hasAltitude() ? active.y() : mob.getY(), active.z());
                    }
                }
                case ATTACK -> {
                    if ("passive".equals(profile)) {
                        stopCommandNavigation();
                        return;
                    }
                    Entity target = findInMobLevel(mob, parseUuid(active.target()));
                    if (!(target instanceof LivingEntity living) || !living.isAlive() || living == mob) {
                        stopCommandNavigation();
                        return;
                    }
                    mob.setTarget(living);
                    if (nativeCombatInReach()) {
                        stopCommandNavigation();
                        mob.getLookControl().setLookAt(living, 30.0F, 30.0F);
                        break;
                    }

                    if (tickWoundedFrontlineRetreat()) break;
                    // An ATTACK order is a local engagement around the member's
                    // frozen formation post. The squad owns strategic movement; this goal
                    // only permits a short tactical excursion and then reforms the member.
                    CompoundTag commandState = mob.getPersistentData().getCompound(ROOT);
                    if (commandState.contains(COMBAT_ANCHOR)) {
                        CompoundTag anchor = commandState.getCompound(COMBAT_ANCHOR);
                        double anchorX = anchor.getDouble("x");
                        double anchorZ = anchor.getDouble("z");
                        double radius = dev.worldforge.troops.FormationCombatBounds.engagementRadius(
                                commandState.getString(ROLE));
                        boolean targetInBounds = dev.worldforge.troops.FormationCombatBounds.withinEngagementArea(
                                anchorX, anchorZ, living.getX(), living.getZ(), radius);
                        boolean memberInBounds = dev.worldforge.troops.FormationCombatBounds.withinEngagementArea(
                                anchorX, anchorZ, mob.getX(), mob.getZ(), radius);
                        if (!targetInBounds || !memberInBounds) {
                            if (!memberInBounds) {
                                if (repathDelay > 0) repathDelay--;
                                if (repathDelay == 0) {
                                    repathDelay = 8;
                                    requestNavigation(anchorX, active.hasAltitude() ? active.y()
                                        : CommandMovementCapabilities.commandAltitude(mob, mob.getY()), anchorZ, movementSpeed(), null);
                                }
                                mob.getLookControl().setLookAt(anchorX, mob.getY(), anchorZ);
                            } else {
                                stopCommandNavigation();
                                mob.getLookControl().setLookAt(living, 30.0F, 30.0F);
                            }
                            break;
                        }
                    }
                    boolean ranged = mob instanceof net.minecraft.world.entity.monster.RangedAttackMob;
                    double meleeReach = mob.getBbWidth() + living.getBbWidth() + 1.0;
                    CompoundTag combatState = mob.getPersistentData().getCompound(ROOT);
                    var combatMode = dev.worldforge.troops.FormationFrontlinePolicy.combatMode(
                            combatState.getString("combat_mode"));
                    boolean meleeFallback = dev.worldforge.troops.FormationFrontlinePolicy.shouldUseMelee(
                            combatMode, ranged, mob.distanceToSqr(living), meleeReach,
                            combatState.getBoolean("ranged_ammo_tracked"),
                            combatState.getInt("ranged_ammo_remaining"));
                    double followRange = mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.FOLLOW_RANGE);
                    if (!Double.isFinite(followRange) || followRange < 4.0) followRange = 16.0;
                    double attackRange = ranged && !meleeFallback ? Math.min(24.0, followRange) : meleeReach;
                    boolean defensive = "defensive".equals(profile);
                    if (defensive) attackRange = Math.min(8.0, attackRange);
                    double distanceSq = mob.distanceToSqr(living);
                    if (distanceSq > attackRange * attackRange) {
                        if (defensive) {
                            // Defensive profile holds its ground instead of chasing beyond its guard radius.
                            stopCommandNavigation();
                        } else {
                            CompoundTag formationContext = mob.getPersistentData().getCompound(ROOT);
                            boolean rearLineHeld = dev.worldforge.troops.FormationFrontlinePolicy.isRearSupportRole(role)
                                    && !dev.worldforge.troops.FormationFrontlinePolicy.mayAdvanceToTarget(
                                            role,
                                            formationContext.getDouble("formation_center_x"),
                                            formationContext.getDouble("formation_center_z"),
                                            formationContext.getDouble("formation_front_yaw"),
                                            mob.getX(), mob.getZ(), living.getX(), living.getZ(), 0.75D)
                                    && hasFriendlyInAdvanceCorridor(mob, living);
                            if (rearLineHeld) {
                                // Rear-line units keep their firing/casting position; they do not
                                // path through the frontline to reach a target.
                                stopCommandNavigation();
                            } else {
                                if (repathDelay > 0) repathDelay--;
                                if (repathDelay == 0) {
                                    repathDelay = 5;
                                    requestNavigation(living.getX(), living.getY(), living.getZ(), movementSpeed(), living);
                                }
                            }
                        }
                    } else {
                        stopCommandNavigation();
                        if (attackCooldown-- <= 0) {
                            mob.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                            if (!executeAdaptedAttack(mob, living, 1.0F)) {
                                if (ranged && !meleeFallback && distanceSq > meleeReach * meleeReach) {
                                    ((net.minecraft.world.entity.monster.RangedAttackMob) mob)
                                            .performRangedAttack(living, 1.0F);
                                } else {
                                    mob.doHurtTarget(living);
                                }
                            }
                            attackCooldown = attackIntervalTicks(mob, "aggressive".equals(profile));
                        }
                    }
                    mob.getLookControl().setLookAt(living, 30.0F, 30.0F);
                }
                case FOLLOW, GUARD -> {
                    UUID followId = parseUuid(active.target().isBlank() ? owner : active.target());
                    Entity followed = findInMobLevel(mob, followId);
                    // When the native AI has a valid close combat target, it temporarily
                    // owns navigation. Do not overwrite its attack path with the follow path.
                    if (!nativeCombatInReach()) {
                        if (followed != null && followed != mob && mob.distanceToSqr(followed) > 16.0D) {
                            if (repathDelay > 0) repathDelay--;
                            if (repathDelay == 0) {
                                repathDelay = 10;
                                requestNavigation(followed.getX(), followed.getY(), followed.getZ(), movementSpeed(), followed);
                            }
                        } else if (followed == null || followed == mob) stopCommandNavigation();
                        if (followed != null) mob.getLookControl().setLookAt(followed, 30.0F, 30.0F);
                    } else {
                        LivingEntity enemy = mob.getTarget();
                        if (enemy != null) mob.getLookControl().setLookAt(enemy, 30.0F, 30.0F);
                    }
                }
                case HOLD, STOP -> {
                    // A nearby native combat goal may use the same PathNavigation instance.
                    // Keep it untouched while it attacks; otherwise enforce the stationary order.
                    if (!nativeCombatInReach()) stopCommandNavigation();
                }
                default -> { }
            }
            boolean reached = switch (active.kind()) {
                case MOVE, RETREAT, REFORM, PATROL -> mob.distanceToSqr(active.x(), active.hasAltitude() ? active.y() : mob.getY(), active.z()) <= 2.25D;
                case ATTACK_MOVE -> false;
                case ATTACK_POINT -> mob.distanceToSqr(active.x(),
                        active.hasAltitude() ? active.y() : mob.getY(), active.z()) <= 2.25D
                        && !hasAttackPointTargetInArea(active);
                case ATTACK -> { Entity target = findInMobLevel(mob, parseUuid(active.target())); yield !(target instanceof LivingEntity living) || !living.isAlive(); }
                default -> false;
            };
            if (reached && active.kind() == Squads.Kind.REFORM) {
                CompoundTag state = mob.getPersistentData().getCompound(ROOT);
                state.remove(FORMATION_TARGET);
                if (!state.getString(SQUAD).isBlank()) state.putBoolean("formation_completed", true);
                mob.getPersistentData().put(ROOT, state);
                if (!state.getString(SQUAD).isBlank()) { detachCommandGoals(mob); restoreCustomAi(mob); }
            }
            if (reached && mob.getPersistentData().getCompound(ROOT).getString(SQUAD).isBlank()) {
                CompoundTag directState = mob.getPersistentData().getCompound(ROOT);
                if (active.kind() == Squads.Kind.PATROL) {
                    ListTag pending = directState.getList(QUEUED_ORDERS, net.minecraft.nbt.Tag.TAG_COMPOUND);
                    if (!pending.isEmpty()) {
                        advanceDirectQueue(mob);
                    } else {
                        // A direct patrol is persistent: travel to the selected point,
                        // return to the adoption/issue position, and repeat after reload.
                        boolean returning = !directState.getBoolean(PATROL_RETURNING);
                        double nextX = returning ? directState.getDouble(PATROL_ORIGIN_X)
                                : directState.getDouble(PATROL_DESTINATION_X);
                        double nextZ = returning ? directState.getDouble(PATROL_ORIGIN_Z)
                                : directState.getDouble(PATROL_DESTINATION_Z);
                        directState.putBoolean(PATROL_RETURNING, returning);
                        Squads.Order nextPatrol = new Squads.Order(Squads.Kind.PATROL, nextX, nextZ, "");
                        directState.put(DIRECT_ORDER, encodeOrder(nextPatrol));
                        mob.getPersistentData().put(ROOT, directState);
                        order = nextPatrol;
                        repathDelay = 0;
                        stopCommandNavigation();
                    }
                } else {
                    advanceDirectQueue(mob);
                }
            }
        }

        private double movementSpeed() {
            double base = mob.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
            if (!Double.isFinite(base) || base <= 0.0) base = 0.25;
            // Roles influence marching pace without replacing species-specific movement.
            // PathNavigation.moveTo expects a relative speed modifier, not blocks/tick
            // or the raw MOVEMENT_SPEED attribute. Keep species speed as the base.
            return switch (role) {
                case "scout", "cavalry" -> 1.10;
                case "heavy_infantry", "siege" -> 0.90;
                default -> 1.0;
            };
        }
    }

    /**
     * Highest-priority target lease. It prevents vanilla and mod target selectors from
     * replacing a WorldForge attack/follow target while the entity is enlisted.
     */
    private static final class CommandTargetGoal extends Goal {
        private final Mob mob;
        private Squads.Order order;
        private UUID lastCommandedTarget;
        private boolean activeGoal;
        private CommandTargetGoal(Mob mob) {
            this.mob = mob;
            setFlags(EnumSet.of(Flag.TARGET));
        }
        @Override public void start() {
            if (!activeGoal) {
                activeGoal = true;
                activeCommandTargetGoals++;
            }
        }
        private void update(Squads.Order next) {
            order = next;
            UUID requested = next != null && next.kind() == Squads.Kind.ATTACK
                    ? parseUuid(next.target()) : null;
            if (!java.util.Objects.equals(lastCommandedTarget, requested)) {
                clearOnlyCommandedTarget();
                lastCommandedTarget = requested;
            }
        }
        @Override public boolean canUse() {
            return isControlled(mob) && !mob.getPersistentData().getBoolean(DIRECT_CONTROL) && order != null && order.kind() == Squads.Kind.ATTACK;
        }
        @Override public boolean canContinueToUse() {
            return isControlled(mob) && !mob.getPersistentData().getBoolean(DIRECT_CONTROL) && order != null && order.kind() == Squads.Kind.ATTACK;
        }
        private void clearOnlyCommandedTarget() {
            if (lastCommandedTarget != null && mob.getTarget() != null
                    && lastCommandedTarget.equals(mob.getTarget().getUUID())) mob.setTarget(null);
        }
        @Override public void stop() {
            if (activeGoal) {
                activeGoal = false;
                activeCommandTargetGoals = Math.max(0, activeCommandTargetGoals - 1);
            }
            clearOnlyCommandedTarget();
            lastCommandedTarget = null;
            order = null;
        }
        @Override public void tick() {
            Squads.Order active = order;
            // Non-attack orders do not seize target selection: a mod's native target
            // remains available while its own behavior is not in conflict with a command.
            if (active == null || active.kind() != Squads.Kind.ATTACK) return;
            Entity target = findInMobLevel(mob, parseUuid(active.target()));
            LivingEntity authorized = target instanceof LivingEntity living && living.isAlive() && living != mob
                    ? living : null;
            if (authorized == null) clearOnlyCommandedTarget();
            else if (mob.getTarget() != authorized) mob.setTarget(authorized);
        }
    }


    /** Resolve only the current squad's already-bound, loaded participants; never scan a level. */
    private static boolean hasFriendlyInAdvanceCorridor(Mob member, LivingEntity target) {
        if (member == null || target == null || !(member.level() instanceof net.minecraft.server.level.ServerLevel level))
            return false;
        CompoundTag state = member.getPersistentData().getCompound(ROOT);
        String squadId = state.getString(SQUAD);
        if (squadId.isBlank()) return false;
        Squads.Squad squad = TroopsMod.SQUADS.get(squadId);
        if (squad == null || squad.transientSelection) return false;
        for (String rawId : squad.recipientEntities.values()) {
            UUID id = parseUuid(rawId);
            if (id.equals(member.getUUID()) || id.equals(target.getUUID())) continue;
            Entity candidate = level.getEntity(id);
            if (!(candidate instanceof LivingEntity ally) || !ally.isAlive() || ally.level() != level) continue;
            double halfWidth = Math.max(0.55D, (member.getBbWidth() + ally.getBbWidth()) * 0.5D + 0.12D);
            if (dev.worldforge.troops.FormationFrontlinePolicy.allyBlocksAdvance(
                    member.getX(), member.getZ(), target.getX(), target.getZ(),
                    ally.getX(), ally.getZ(), halfWidth, 0.65D)) return true;
        }
        return false;
    }

    private static boolean hasNativeCombatGoal(Mob mob) {
        if (mob == null) return false;
        if (mob instanceof net.minecraft.world.entity.monster.RangedAttackMob
                || ExternalMobProfileAdapterRegistry.supportsNativeCombat(mob)) return true;
        // Avoid treating target-scanning, avoidance and animation goals as combat
        // execution merely because their class name contains "attack".
        for (var wrapped : mob.goalSelector.getAvailableGoals()) {
            Goal goal = wrapped.getGoal();
            if (goal == null || goal.getFlags().isEmpty()) continue;
            if (!goal.getFlags().contains(Goal.Flag.MOVE) && !goal.getFlags().contains(Goal.Flag.LOOK)) continue;
            for (Class<?> type = goal.getClass(); type != null; type = type.getSuperclass()) {
                if (isRecognizedNativeCombatGoalName(type.getSimpleName())) return true;
            }
        }
        for (CombatAdapter adapter : COMBAT_ADAPTERS) {
            try {
                if (adapter.supports(mob) && (adapter.supportsMelee(mob) || adapter.supportsRanged(mob)
                        || adapter.supportsNativeCombat(mob)))
                    return true;
            } catch (RuntimeException failure) {
                TroopsMod.LOGGER.warn("wf_troops: combat capability check failed for {}", mob.getType(), failure);
            }
        }
        return false;
    }

    /** Narrow fallback for vanilla and common mod combat execution goal names. */
    static boolean isRecognizedNativeCombatGoalName(String simpleName) {
        if (simpleName == null || simpleName.isBlank()) return false;
        return switch (simpleName.toLowerCase(java.util.Locale.ROOT)) {
            case "meleeattackgoal", "rangedbowattackgoal", "crossbowattackgoal", "rangedattackgoal",
                    "spellattackgoal", "spellcastinggoal", "magicattackgoal", "breathattackgoal",
                    "dragonattackgoal", "biteattackgoal", "strikeattackgoal", "shootgoal" -> true;
            default -> false;
        };
    }

    private static boolean isControlled(Mob mob) {
        var data = mob.getPersistentData().getCompound(ROOT);
        String owner = data.getString(OWNER);
        String squadId = data.getString(SQUAD);
        Squads.Squad squad = TroopsMod.SQUADS.get(squadId);
        String controlMode = data.getString(CONTROL_MODE);
        if (!(controlMode.isBlank() || CONTROLLED.equals(controlMode)) || owner.isBlank()) return false;
        if (squadId.isBlank()) return true;
        return squad != null && !squad.transientSelection && owner.equals(squad.owner)
                && TroopsMod.SQUADS.rosterOf(squadId).contains(
                        new Squads.MemberRef(Squads.MemberKind.EXTERNAL_MOB, mob.getUUID().toString()));
    }

    /**
     * Command targets must be in the mob's current level to be attackable/followable.
     * Avoid TroopsMod.find(UUID), which scans every server dimension on every Goal tick.
     */
    private static Entity findInMobLevel(Mob mob, UUID id) {
        if (mob == null || id == null || (id.getMostSignificantBits() == 0L
                && id.getLeastSignificantBits() == 0L)) return null;
        if (!(mob.level() instanceof net.minecraft.server.level.ServerLevel serverLevel)) return null;
        return serverLevel.getEntity(id);
    }

    private static UUID parseUuid(String value) {
        try { return UUID.fromString(value); }
        catch (RuntimeException ignored) { return new UUID(0L, 0L); }
    }

    private static String normalizeRole(String role) {
        if (role == null || role.isBlank()) return "general";
        String normalized = role.trim().toLowerCase(java.util.Locale.ROOT);
        return normalized.matches("[a-z0-9_.-]{1,32}") ? normalized : "general";
    }
}
