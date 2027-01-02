package dev.worldforge.troops.mc;

import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.Method;
import java.util.function.Supplier;

/**
 * Optional TaCZ (Timeless and Classics Zero) bridge.
 * Uses TaCZ's own IGun/IGunOperator server API so magazines, chamber state,
 * recoil/ballistics, attachments, fire modes and ammo consumption remain owned by TaCZ.
 */
final class TaCZCompatibility {
    enum ShootResult { NOT_INSTALLED, NOT_GUN, API_UNAVAILABLE, SUCCESS, REJECTED }

    private static final String GUN_API = "com.tacz.guns.api.item.IGun";
    private static final String OPERATOR_API = "com.tacz.guns.api.entity.IGunOperator";
    private static final String INITIALIZED = "wf_troops_tacz_initialized";
    private static final String GUN_KEY = "wf_troops_tacz_gun_key";
    private static final System.Logger LOGGER = System.getLogger(TaCZCompatibility.class.getName());

    private TaCZCompatibility() {}

    static boolean available() { return ModList.get().isLoaded("tacz"); }

    static boolean isGun(LivingEntity entity) {
        if (!available() || entity == null) return false;
        try {
            Class<?> gunType = Class.forName(GUN_API, false, TaCZCompatibility.class.getClassLoader());
            return gunType.isInstance(entity.getMainHandItem().getItem());
        } catch (ClassNotFoundException | LinkageError absent) {
            return false;
        }
    }

    static ShootResult shootAt(Mob shooter, LivingEntity target) {
        if (!available()) return ShootResult.NOT_INSTALLED;
        if (shooter == null || target == null || !shooter.isAlive() || !target.isAlive()
                || shooter.level() != target.level() || !shooter.hasLineOfSight(target))
            return ShootResult.REJECTED;
        if (!isGun(shooter)) return ShootResult.NOT_GUN;
        Object operator = operator(shooter);
        if (operator == null) return ShootResult.API_UNAVAILABLE;
        try {
            prepare(shooter, operator);
            double dx = target.getX() - shooter.getX();
            double dy = target.getEyeY() - shooter.getEyeY();
            double dz = target.getZ() - shooter.getZ();
            double horizontal = Math.sqrt(dx * dx + dz * dz);
            float yaw = (float) (Math.atan2(dz, dx) * (180.0D / Math.PI)) - 90.0F;
            float pitch = (float) (-Math.atan2(dy, horizontal) * (180.0D / Math.PI));
            Method shoot = operator.getClass().getMethod("shoot", Supplier.class, Supplier.class);
            Object result = shoot.invoke(operator, (Supplier<Float>) () -> pitch, (Supplier<Float>) () -> yaw);
            return result != null && "SUCCESS".equals(String.valueOf(result))
                    ? ShootResult.SUCCESS : ShootResult.REJECTED;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "TaCZ shoot API unavailable for {0}: {1}",
                    shooter.getUUID(), failure.toString());
            return ShootResult.API_UNAVAILABLE;
        }
    }

    static ShootResult shootAtPoint(Mob shooter, net.minecraft.world.phys.Vec3 point) {
        if (!available()) return ShootResult.NOT_INSTALLED;
        if (shooter == null || point == null || !shooter.isAlive()
                || shooter.level().isClientSide || !Double.isFinite(point.x) || !Double.isFinite(point.y) || !Double.isFinite(point.z)) return ShootResult.REJECTED;
        if (!isGun(shooter)) return ShootResult.NOT_GUN;
        Object operator = operator(shooter);
        if (operator == null) return ShootResult.API_UNAVAILABLE;
        try {
            prepare(shooter, operator);
            net.minecraft.world.phys.Vec3 origin = muzzlePosition(shooter);
            net.minecraft.world.phys.Vec3 delta = point.subtract(origin);
            if (delta.lengthSqr() < 0.01D) return ShootResult.REJECTED;
            double horizontal = Math.sqrt(delta.x * delta.x + delta.z * delta.z);
            float yaw = (float) (Math.atan2(delta.z, delta.x) * (180.0D / Math.PI)) - 90.0F;
            float pitch = (float) (-Math.atan2(delta.y, horizontal) * (180.0D / Math.PI));
            Method shoot = operator.getClass().getMethod("shoot", Supplier.class, Supplier.class);
            Object result = shoot.invoke(operator, (Supplier<Float>) () -> pitch, (Supplier<Float>) () -> yaw);
            return result != null && "SUCCESS".equals(String.valueOf(result))
                    ? ShootResult.SUCCESS : ShootResult.REJECTED;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "TaCZ point shot API unavailable: {0}", failure.toString());
            return ShootResult.API_UNAVAILABLE;
        }
    }

    static net.minecraft.world.phys.Vec3 muzzlePosition(Mob mob) {
        // Entity eye height is the stable vanilla fallback; optional weapon-specific muzzle
        // transforms are applied by TaCZ's own shooting implementation.
        return mob.getEyePosition();
    }

    static boolean reload(Mob mob) {
        Object operator = operator(mob);
        if (operator == null || !isGun(mob)) return false;
        try {
            prepare(mob, operator);
            operator.getClass().getMethod("reload").invoke(operator);
            return true; // TaCZ validates magazine state and available ammunition itself.
        } catch (ReflectiveOperationException | LinkageError | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "TaCZ reload API unavailable: {0}", failure.toString());
            return false;
        }
    }

    static boolean bolt(Mob mob) {
        Object operator = operator(mob);
        if (operator == null || !isGun(mob)) return false;
        try { prepare(mob, operator); operator.getClass().getMethod("bolt").invoke(operator); return true; }
        catch (ReflectiveOperationException | LinkageError | RuntimeException failure) { return false; }
    }

    static boolean selectFireMode(Mob mob) {
        Object operator = operator(mob);
        if (operator == null || !isGun(mob)) return false;
        try { prepare(mob, operator); operator.getClass().getMethod("fireSelect").invoke(operator); return true; }
        catch (ReflectiveOperationException | LinkageError | RuntimeException failure) { return false; }
    }

    static void aim(Mob mob, boolean aiming) {
        Object operator = operator(mob);
        if (operator == null || !isGun(mob)) return;
        try { prepare(mob, operator); operator.getClass().getMethod("aim", boolean.class).invoke(operator, aiming); }
        catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { }
    }

    static int ammo(Mob mob) { return gunNumber(mob, "getCurrentAmmoCount", -1); }
    static String gunId(Mob mob) { return gunString(mob, "getGunId"); }

    private static int gunNumber(Mob mob, String methodName, int fallback) {
        if (!isGun(mob)) return fallback;
        try {
            Object result = invokeGunMethod(mob, methodName);
            return result instanceof Number n ? Math.max(0, n.intValue()) : fallback;
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { return fallback; }
    }

    private static String gunString(Mob mob, String methodName) {
        if (!isGun(mob)) return "";
        try {
            Object result = invokeGunMethod(mob, methodName);
            return result == null ? "" : String.valueOf(result);
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ignored) { return ""; }
    }

    private static Object invokeGunMethod(Mob mob, String name) throws ReflectiveOperationException {
        Class<?> gunType = Class.forName(GUN_API, false, TaCZCompatibility.class.getClassLoader());
        Object gun = mob.getMainHandItem().getItem();
        for (Method method : gunType.getMethods()) {
            if (!method.getName().equals(name) || method.getParameterCount() != 1
                    || !method.getParameterTypes()[0].isInstance(mob.getMainHandItem())) continue;
            return method.invoke(gun, mob.getMainHandItem());
        }
        return null;
    }

    private static Object operator(Mob mob) {
        if (mob == null || !available()) return null;
        try {
            Class<?> type = Class.forName(OPERATOR_API, false, TaCZCompatibility.class.getClassLoader());
            return type.isInstance(mob) ? mob : null;
        } catch (ClassNotFoundException | LinkageError absent) { return null; }
    }

    private static void prepare(Mob mob, Object operator) throws ReflectiveOperationException {
        ItemStack stack = mob.getMainHandItem();
        String key = gunString(mob, "getGunId") + "|" + stack.getTag();
        var data = mob.getPersistentData();
        if (!data.getBoolean(INITIALIZED) || !key.equals(data.getString(GUN_KEY))) {
            operator.getClass().getMethod("initialData").invoke(operator);
            operator.getClass().getMethod("draw", Supplier.class)
                    .invoke(operator, (Supplier<ItemStack>) mob::getMainHandItem);
            data.putBoolean(INITIALIZED, true);
            data.putString(GUN_KEY, key);
        }
    }
}
