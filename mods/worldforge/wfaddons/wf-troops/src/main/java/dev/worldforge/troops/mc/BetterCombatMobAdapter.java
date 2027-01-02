package dev.worldforge.troops.mc;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.registries.ForgeRegistries;

import java.lang.reflect.Method;
import java.util.UUID;

/**
 * Optional Better Combat weapon-data adapter for MAQAN-controlled mobs.
 *
 * Better Combat's public attack executor is PlayerEntity-oriented. This bridge
 * deliberately consumes its registered WeaponAttributes/Attack sequence for NPCs
 * while leaving navigation, target selection and authoritative damage in MAQAN.
 * If the mod or a weapon profile is absent, callers retain their existing attack path.
 */
final class BetterCombatMobAdapter {
    record AttackResult(boolean handled, boolean hit, int cooldownTicks,
                         int comboIndex, int comboLength, String animation) {
        static AttackResult unsupported() { return new AttackResult(false, false, 0, 0, 0, ""); }
    }

    private static final String REGISTRY = "net.bettercombat.logic.WeaponRegistry";
    private static final String COMBO_INDEX = "wf_troops_bettercombat_combo";
    private static final String COMBO_WEAPON = "wf_troops_bettercombat_weapon";
    private static final UUID DAMAGE_MODIFIER = UUID.fromString("a9dfcfb1-32d0-4c0b-8b8f-64d2c4e7c121");

    private BetterCombatMobAdapter() {}

    static boolean available() { return ModList.get().isLoaded("bettercombat"); }

    static double attackRange(Mob mob) {
        Object attributes = attributes(mob == null ? ItemStack.EMPTY : mob.getMainHandItem());
        double range = number(call(attributes, "attackRange"), 0.0D);
        return range > 0.0D ? Math.max(1.0D, Math.min(8.0D, range)) : 0.0D;
    }

    static AttackResult attack(Mob attacker, LivingEntity target) {
        if (attacker == null || target == null || !attacker.isAlive() || !target.isAlive()
                || attacker.level().isClientSide || !available()) return AttackResult.unsupported();
        Object attributes = attributes(attacker.getMainHandItem());
        Object attacksValue = call(attributes, "attacks");
        if (!(attacksValue instanceof Object[] attacks) || attacks.length == 0)
            return AttackResult.unsupported();

        String weaponKey = weaponKey(attacker.getMainHandItem());
        var data = attacker.getPersistentData();
        if (!weaponKey.equals(data.getString(COMBO_WEAPON))) {
            data.putString(COMBO_WEAPON, weaponKey);
            data.putInt(COMBO_INDEX, 0);
        }
        int start = Math.floorMod(data.getInt(COMBO_INDEX), attacks.length);
        Object selected = null;
        int selectedIndex = start;
        for (int offset = 0; offset < attacks.length; offset++) {
            int index = (start + offset) % attacks.length;
            if (conditionsPass(call(attacks[index], "conditions"), attacker)) {
                selected = attacks[index];
                selectedIndex = index;
                break;
            }
        }
        if (selected == null) return new AttackResult(true, false, 4, start, attacks.length, "");

        double range = number(call(attributes, "attackRange"), 3.0D);
        range = Math.max(1.0D, Math.min(8.0D, range > 0.0D ? range : 3.0D));
        if (attacker.distanceToSqr(target) > Math.pow(range + target.getBbWidth() * 0.5D, 2.0D)
                || !attacker.hasLineOfSight(target))
            return new AttackResult(true, false, 3, selectedIndex, attacks.length, "");

        double angle = number(call(selected, "angle"), 0.0D);
        if (angle > 0.0D && !insideArc(attacker, target, Math.min(360.0D, angle)))
            return new AttackResult(true, false, 3, selectedIndex, attacks.length, "");

        double multiplier = number(call(selected, "damageMultiplier"), 1.0D);
        multiplier = Math.max(0.1D, Math.min(4.0D, multiplier));
        AttributeInstance damage = attacker.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.ATTACK_DAMAGE);
        if (damage == null) return new AttackResult(true, false, 4, selectedIndex, attacks.length, "");

        boolean hit;
        AttributeModifier modifier = new AttributeModifier(DAMAGE_MODIFIER,
                "maqan_bettercombat_combo_multiplier", multiplier - 1.0D,
                AttributeModifier.Operation.MULTIPLY_TOTAL);
        try {
            damage.removeModifier(DAMAGE_MODIFIER);
            if (Math.abs(multiplier - 1.0D) > 0.0001D) damage.addTransientModifier(modifier);
            attacker.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            hit = attacker.doHurtTarget(target);
        } finally {
            damage.removeModifier(DAMAGE_MODIFIER);
        }
        if (hit) {
            data.putInt(COMBO_INDEX, (selectedIndex + 1) % attacks.length);
            Object animation = call(selected, "animation");
            String animationId = animation instanceof String value ? value : "";
            Object upswingValue = call(selected, "upswing");
            int cooldown = (int) Math.round(20.0D * (1.0D + Math.max(0.0D, Math.min(1.0D,
                    number(upswingValue, 0.0D)))));
            playSwingSound(attacker, call(selected, "swingSound"));
            return new AttackResult(true, true, Math.max(8, Math.min(40, cooldown)),
                    selectedIndex, attacks.length, animationId);
        }
        return new AttackResult(true, false, 4, selectedIndex, attacks.length, "");
    }

    private static Object attributes(ItemStack stack) {
        if (stack == null || stack.isEmpty() || !available()) return null;
        try {
            Class<?> registry = Class.forName(REGISTRY, false, BetterCombatMobAdapter.class.getClassLoader());
            for (Method method : registry.getMethods()) {
                if (!method.getName().equals("getAttributes") || method.getParameterCount() != 1
                        || !method.getParameterTypes()[0].isInstance(stack)) continue;
                return method.invoke(null, stack);
            }
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) {
            // Better Combat remains optional; callers use MAQAN's existing combat path.
        }
        return null;
    }

    private static Object call(Object target, String methodName) {
        if (target == null) return null;
        try { return target.getClass().getMethod(methodName).invoke(target); }
        catch (ReflectiveOperationException | RuntimeException ignored) { return null; }
    }

    private static double number(Object value, double fallback) {
        return value instanceof Number number && Double.isFinite(number.doubleValue())
                ? number.doubleValue() : fallback;
    }

    private static boolean conditionsPass(Object value, Mob mob) {
        if (value == null) return true;
        if (!(value instanceof Object[] conditions)) return false;
        ItemStack offhand = mob.getOffhandItem();
        for (Object condition : conditions) {
            String name = String.valueOf(condition);
            boolean pass = switch (name) {
                case "NOT_DUAL_WIELDING" -> offhand.isEmpty()
                        || offhand.getItem() instanceof net.minecraft.world.item.ShieldItem;
                case "NO_OFFHAND_ITEM" -> offhand.isEmpty();
                case "DUAL_WIELDING_ANY" -> !offhand.isEmpty()
                        && !(offhand.getItem() instanceof net.minecraft.world.item.ShieldItem);
                case "DUAL_WIELDING_SAME" -> !offhand.isEmpty()
                        && ItemStack.isSameItem(mob.getMainHandItem(), offhand);
                case "OFF_HAND_SHIELD" -> offhand.getItem() instanceof net.minecraft.world.item.ShieldItem;
                case "MAIN_HAND_ONLY" -> true;
                case "OFF_HAND_ONLY", "DUAL_WIELDING_SAME_CATEGORY" -> false;
                case "MOUNTED" -> mob.getVehicle() != null;
                case "NOT_MOUNTED" -> mob.getVehicle() == null;
                default -> false;
            };
            if (!pass) return false;
        }
        return true;
    }

    private static boolean insideArc(Mob attacker, LivingEntity target, double angle) {
        if (angle >= 360.0D) return true;
        var look = attacker.getLookAngle().normalize();
        var toTarget = target.position().add(0.0D, target.getBbHeight() * 0.5D, 0.0D)
                .subtract(attacker.getEyePosition()).normalize();
        return look.dot(toTarget) >= Math.cos(Math.toRadians(angle * 0.5D));
    }

    private static String weaponKey(ItemStack stack) {
        var id = ForgeRegistries.ITEMS.getKey(stack.getItem());
        return (id == null ? "unknown" : id.toString()) + "|" + stack.getTag();
    }

    private static void playSwingSound(Mob mob, Object sound) {
        if (sound == null) return;
        Object idValue = call(sound, "id");
        if (!(idValue instanceof String id)) return;
        try {
            var key = net.minecraft.resources.ResourceLocation.tryParse(id);
            if (key == null) return;
            var event = ForgeRegistries.SOUND_EVENTS.getValue(key);
            if (event == null) return;
            float volume = (float) number(call(sound, "volume"), 1.0D);
            float pitch = (float) number(call(sound, "pitch"), 1.0D);
            mob.level().playSound(null, mob.blockPosition(), event,
                    net.minecraft.sounds.SoundSource.PLAYERS, volume, pitch);
        } catch (RuntimeException ignored) {
            // Sound is cosmetic; never block the authoritative attack.
        }
    }
}
