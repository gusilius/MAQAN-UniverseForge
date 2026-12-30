package dev.worldforge.troops.mc;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import java.util.Map;
import java.util.Set;

/**
 * Shared native-navigation setup and explicit movement-mode policy for the existing RTS controller.
 * A mode is accepted only when the mob's native locomotion supports it or a compatible adapter
 * actually applied it. This class never swaps navigation or MoveControl implementations.
 */
final class CommandMovementCapabilities {
    private static final String CONFIGURED = "wf_troops_command_navigation_configured";
    private static final String MODE = "wf_troops_movement_mode";
    private static final String MODE_APPLIED = "wf_troops_movement_mode_applied";
    private static final String FLIGHT_ALTITUDE = "wf_troops_flight_altitude";
    private CommandMovementCapabilities() {}

    static void applyProfile(Mob mob, Map<String,Object> extensions) {
        if (mob == null || mob.level().isClientSide) return;
        Map<?,?> rawConfig = extensions != null && extensions.get("capability_config") instanceof Map<?,?> map ? map : Map.of();
        Map<String,Object> config = new java.util.LinkedHashMap<>();
        rawConfig.forEach((key, value) -> { if (key instanceof String name) config.put(name, value); });
        String mode = extensions != null && extensions.get("movement_mode") instanceof String value ? value : "AUTO";
        if (!mode.equals("AUTO") && !mode.equals("FLIGHT_ONLY") && !mode.equals("GROUND_ONLY")) mode = "AUTO";
        CompoundTag data = mob.getPersistentData();
        String previous = data.getString(MODE);
        data.putString(MODE, mode);
        boolean adapterApplied = ExternalMobProfileAdapterRegistry.applyMovementMode(mob, mode, config);
        boolean applied = "AUTO".equals(mode) || adapterApplied;
        data.putBoolean(MODE_APPLIED, applied);
        if (!mode.equals("AUTO") && !applied) {
            Set<String> capabilities = ExternalMobProfileAdapterRegistry.detectCapabilities(mob, Map.of());
            PathNavigation navigation = mob.getNavigation();
            if (mode.equals("GROUND_ONLY")) applied = navigation instanceof GroundPathNavigation && !capabilities.contains("flying");
            else applied = capabilities.contains("flying") && !(navigation instanceof GroundPathNavigation);
            data.putBoolean(MODE_APPLIED, applied);
        }
        if (!previous.equals(mode) && !mode.equals("AUTO") && !data.getBoolean(MODE_APPLIED))
            data.putString("wf_troops_movement_mode_status", "UNSUPPORTED_" + mode);
        else data.remove("wf_troops_movement_mode_status");
        Object altitude = config.get("flight_altitude");
        if (altitude instanceof Number number && Double.isFinite(number.doubleValue()))
            data.putDouble(FLIGHT_ALTITUDE, Math.max(-64.0D, Math.min(512.0D, number.doubleValue())));
        else data.remove(FLIGHT_ALTITUDE);
    }

    static String movementMode(Mob mob) {
        if (mob == null) return "AUTO";
        String mode = mob.getPersistentData().getString(MODE);
        return mode.equals("FLIGHT_ONLY") || mode.equals("GROUND_ONLY") ? mode : "AUTO";
    }

    static boolean allowsCommandNavigation(Mob mob) {
        if (mob == null) return false;
        String mode = movementMode(mob);
        if (mode.equals("AUTO")) return true;
        return mob.getPersistentData().getBoolean(MODE_APPLIED);
    }

    static double commandAltitude(Mob mob, double fallback) {
        if (mob == null || !movementMode(mob).equals("FLIGHT_ONLY")) return fallback;
        CompoundTag data = mob.getPersistentData();
        return data.contains(FLIGHT_ALTITUDE) ? data.getDouble(FLIGHT_ALTITUDE) : fallback;
    }

    static TraversalProfile profile(Mob mob) { return TraversalProfile.forMob(mob); }

    static void prepare(Mob mob) {
        if (mob == null || mob.getPersistentData().getBoolean(CONFIGURED)) return;
        PathNavigation navigation = mob.getNavigation();
        if (navigation instanceof GroundPathNavigation ground) {
            ground.setCanOpenDoors(true);
            ground.setCanPassDoors(true);
            ground.setCanFloat(true);
        }
        mob.getPersistentData().putBoolean(CONFIGURED, true);
    }
}
