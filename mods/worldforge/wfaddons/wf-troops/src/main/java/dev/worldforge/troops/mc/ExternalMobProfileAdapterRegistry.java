package dev.worldforge.troops.mc;

import dev.worldforge.troops.TroopDefs;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.ServiceLoader;
import java.util.ServiceConfigurationError;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional addon SPI for existing modded mobs. The registry never swaps an entity,
 * renderer, navigation implementation or native AI. Addons opt into each operation.
 */
public final class ExternalMobProfileAdapterRegistry {
    public interface Adapter {
        String id();
        boolean supports(Mob mob);
        void apply(Mob mob, TroopDefs.EntityProduct product, Map<String, Object> extensionData);
        default String describe(Mob mob) { return "профиль адаптера применён"; }
        /** Extra capability tags contributed by this mod's public API. */
        default Set<String> capabilities(Mob mob) { return Set.of(); }
        /** Explicit opt-in before this adapter may suspend any part of native AI. */
        default boolean supportsControl(Mob mob) { return false; }
        /** Explicit support for a commanded locomotion mode requiring mod-native navigation. */
        default boolean supportsMovementMode(Mob mob, String mode) { return false; }
        /** Apply a supported mode to the mod's own movement/MoveControl implementation. */
        default boolean applyMovementMode(Mob mob, String mode, Map<String, Object> config) { return false; }
        /** True when this adapter exposes the mob's native combat loop to command arbitration. */
        default boolean supportsNativeCombat(Mob mob) { return false; }
        /** Receive strategic orders without suspending or replacing the mob's native AI. */
        default void onCommand(Mob mob, String order, String target, double x, double y, double z,
                               Map<String, Object> context) {}
        /** Capture and suspend only the native state this adapter owns; true creates a lease. */
        default boolean beginControl(Mob mob) { return false; }
        /** Restore the exact state captured by beginControl. */
        default void endControl(Mob mob) {}
        /** Return true only if this adapter accepted and issued the 3D navigation request. */
        default boolean navigate(Mob mob, double x, double y, double z, double speed, net.minecraft.world.entity.Entity target) { return false; }
        /** Return true only when the requested native/modded ability was actually triggered. */
        default boolean activateAbility(Mob mob, String abilityId, LivingEntity target, Map<String, Object> context) { return false; }
    }

    private static final Map<String, Adapter> ADAPTERS = new ConcurrentHashMap<>();
    private static final Map<UUID, ControlLease> CONTROL_LEASES = new ConcurrentHashMap<>();
    private static volatile boolean discoveryComplete;
    private static final System.Logger LOGGER = System.getLogger(ExternalMobProfileAdapterRegistry.class.getName());
    private record ControlLease(Mob mob, List<Adapter> adapters) {}

    private ExternalMobProfileAdapterRegistry() {}

    public static void register(Adapter adapter) {
        Objects.requireNonNull(adapter, "adapter");
        if (adapter.id() == null || !adapter.id().matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
            throw new IllegalArgumentException("Mob profile adapter ID must be namespaced");
        Adapter existing = ADAPTERS.putIfAbsent(adapter.id(), adapter);
        if (existing != null && existing != adapter)
            throw new IllegalStateException("Duplicate mob profile adapter ID: " + adapter.id());
    }

    /**
     * Discovers optional adapter providers from META-INF/services. Third-party integrations
     * compile against this SPI and remain optional; no mod is referenced by wf-troops itself.
     * Safe to call repeatedly during setup.
     */
    public static synchronized int discoverAdapters() {
        if (discoveryComplete) return 0;
        int discovered = 0;
        ServiceLoader<Adapter> loader = ServiceLoader.load(Adapter.class, Adapter.class.getClassLoader());
        var providers = loader.iterator();
        while (true) {
            final Adapter adapter;
            try {
                if (!providers.hasNext()) break;
                adapter = providers.next();
            } catch (ServiceConfigurationError | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Optional mob adapter provider could not be loaded: {0}", failure.toString());
                break;
            }
            try {
                register(adapter);
                discovered++;
                LOGGER.log(System.Logger.Level.INFO, "Discovered optional mob adapter {0}", adapter.id());
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Optional mob adapter registration failed: {0}", failure.toString());
            }
        }
        discoveryComplete = true;
        return discovered;
    }

    /** Stable diagnostic list for the editor and compatibility reports. */
    public static List<String> registeredAdapterIds() {
        return ADAPTERS.keySet().stream().sorted().toList();
    }

    public static void unregister(String id) {
        if (id == null || id.isBlank()) return;
        for (Map.Entry<UUID, ControlLease> entry : CONTROL_LEASES.entrySet()) {
            ControlLease lease = entry.getValue();
            List<Adapter> retained = new ArrayList<>(lease.adapters());
            for (Adapter adapter : lease.adapters()) {
                if (!id.equals(adapter.id())) continue;
                try { adapter.endControl(lease.mob()); retained.remove(adapter); }
                catch (RuntimeException | LinkageError failure) {
                    LOGGER.log(System.Logger.Level.ERROR, "Failed to restore adapter {0} while unregistering: {1}", id, failure.toString());
                }
            }
            if (retained.isEmpty()) CONTROL_LEASES.remove(entry.getKey(), lease);
            else CONTROL_LEASES.replace(entry.getKey(), lease, new ControlLease(lease.mob(), List.copyOf(retained)));
        }
        ADAPTERS.remove(id);
    }

    public static List<String> availableAdapters(Mob mob) {
        if (mob == null) return List.of();
        List<String> ids = new ArrayList<>();
        for (Adapter adapter : ADAPTERS.values()) {
            try { if (adapter.supports(mob)) ids.add(adapter.id()); }
            catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Adapter support check failed for {0}: {1}", adapter.id(), failure.toString());
            }
        }
        ids.sort(Comparator.naturalOrder());
        return List.copyOf(ids);
    }

    /** "external_mob" dispatches to every compatible adapter; explicit IDs select one. */
    public static String apply(Mob mob, TroopDefs.EntityProduct product, Map<String, Object> extensionData) {
        if (mob == null || product == null || mob.level().isClientSide) return "адаптер не запускался";
        String selected = product.adapter();
        if (selected == null || selected.isBlank() || selected.equals("none"))
            return "модовый адаптер не выбран; исходные AI и модель сохранены";
        List<Adapter> candidates = candidates(selected);
        int applied = 0;
        for (Adapter adapter : candidates) {
            try {
                if (!adapter.supports(mob)) continue;
                adapter.apply(mob, product, extensionData == null ? Map.of() : extensionData);
                applied++;
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Mob profile adapter {0} failed for {1}: {2}",
                        adapter.id(), mob.getType(), failure.toString());
            }
        }
        if (applied == 0 && !selected.equals("external_mob"))
            return "адаптер " + selected + " не поддерживает этот тип; исходные AI и модель сохранены";
        return applied == 0 ? "совместимый модовый адаптер не найден; исходные AI и модель сохранены"
                : "модовых адаптеров применено: " + applied;
    }

    private static List<Adapter> candidates(String selected) {
        List<Adapter> result = new ArrayList<>();
        if ("external_mob".equals(selected)) result.addAll(ADAPTERS.values());
        else {
            Adapter adapter = ADAPTERS.get(selected);
            if (adapter != null) result.add(adapter);
        }
        result.sort(Comparator.comparing(Adapter::id));
        return result;
    }

    /** Acquire reversible addon control leases when MAQAN attaches its existing command goals. */
    public static void acquireControl(Mob mob) {
        if (mob == null || mob.level().isClientSide || CONTROL_LEASES.containsKey(mob.getUUID())) return;
        List<Adapter> acquired = new ArrayList<>();
        for (Adapter adapter : ADAPTERS.values()) {
            try {
                if (adapter.supports(mob) && adapter.supportsControl(mob) && adapter.beginControl(mob))
                    acquired.add(adapter);
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Adapter {0} could not acquire control of {1}: {2}",
                        adapter.id(), mob.getType(), failure.toString());
            }
        }
        if (!acquired.isEmpty()) CONTROL_LEASES.put(mob.getUUID(), new ControlLease(mob, List.copyOf(acquired)));
    }

    /** Failed restores remain leased and are retried by the existing controller lifecycle. */
    public static void releaseControl(Mob mob) {
        if (mob == null) return;
        ControlLease lease = CONTROL_LEASES.get(mob.getUUID());
        if (lease == null) return;
        List<Adapter> failed = new ArrayList<>();
        for (Adapter adapter : lease.adapters()) {
            try { adapter.endControl(mob); }
            catch (RuntimeException | LinkageError failure) {
                failed.add(adapter);
                LOGGER.log(System.Logger.Level.ERROR, "Adapter {0} could not restore native AI for {1}: {2}",
                        adapter.id(), mob.getType(), failure.toString());
            }
        }
        if (failed.isEmpty()) CONTROL_LEASES.remove(mob.getUUID(), lease);
        else CONTROL_LEASES.replace(mob.getUUID(), lease, new ControlLease(mob, List.copyOf(failed)));
    }

    /** Whether any installed adapter exposes a native combat loop for this mob. */
    /**
     * Dispatch a tactical order to compatible mod APIs. This hook never acquires an AI
     * suspension lease; adapters must translate the order into their own command interface.
     */
    public static int notifyCommand(Mob mob, String order, String target, double x, double y, double z,
                                    Map<String, Object> context) {
        if (mob == null || order == null || mob.level().isClientSide) return 0;
        int delivered = 0;
        List<Adapter> candidates = new ArrayList<>(ADAPTERS.values());
        candidates.sort(Comparator.comparing(Adapter::id));
        for (Adapter adapter : candidates) {
            try {
                if (!adapter.supports(mob)) continue;
                adapter.onCommand(mob, order, target == null ? "" : target, x, y, z,
                        context == null ? Map.of() : Map.copyOf(context));
                delivered++;
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Adapter {0} rejected {1} command for {2}: {3}",
                        adapter.id(), order, mob.getType(), failure.toString());
            }
        }
        return delivered;
    }

    public static boolean supportsNativeCombat(Mob mob) {
        if (mob == null) return false;
        for (Adapter adapter : ADAPTERS.values()) {
            try {
                if (adapter.supports(mob) && adapter.supportsNativeCombat(mob)) return true;
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Adapter native-combat check failed for {0}: {1}", adapter.id(), failure.toString());
            }
        }
        return false;
    }

    /** Apply a locomotion mode through the compatible mod API; never fake a different navigator. */
    public static boolean applyMovementMode(Mob mob, String mode, Map<String, Object> config) {
        if (mob == null || mode == null) return false;
        List<Adapter> candidates = new ArrayList<>(ADAPTERS.values());
        candidates.sort(Comparator.comparing(Adapter::id));
        boolean applied = false;
        for (Adapter adapter : candidates) {
            try {
                if (!adapter.supports(mob)) continue;
                if (!"AUTO".equals(mode) && !adapter.supportsMovementMode(mob, mode)) continue;
                applied |= adapter.applyMovementMode(mob, mode, config == null ? Map.of() : config);
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Adapter movement-mode apply failed for {0}: {1}", adapter.id(), failure.toString());
            }
        }
        return applied;
    }

    /** True when a compatible adapter can execute the requested locomotion mode. */
    public static boolean supportsMovementMode(Mob mob, String mode) {
        if (mob == null || mode == null) return false;
        for (Adapter adapter : ADAPTERS.values()) {
            try { if (adapter.supports(mob) && adapter.supportsMovementMode(mob, mode)) return true; }
            catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Adapter movement mode check failed for {0}: {1}", adapter.id(), failure.toString());
            }
        }
        return false;
    }

    /** Mod-native navigation gets first refusal without requiring a native-AI suspension lease. */
    public static boolean navigate(Mob mob, double x, double y, double z, double speed,
                                   net.minecraft.world.entity.Entity target) {
        if (mob == null) return false;
        List<Adapter> candidates = new ArrayList<>(ADAPTERS.values());
        candidates.sort(Comparator.comparing(Adapter::id));
        for (Adapter adapter : candidates) {
            try {
                if (adapter.supports(mob) && adapter.navigate(mob, x, y, z, speed, target)) return true;
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Adapter {0} navigation failed for {1}: {2}",
                        adapter.id(), mob.getType(), failure.toString());
            }
        }
        return false;
    }

    /** Gives optional mods a chance to execute a real ability before MAQAN's normal combat fallback. */
    public static boolean activateAbility(Mob mob, String abilityId, LivingEntity target,
                                          Map<String, Object> context) {
        if (mob == null) return false;
        List<Adapter> candidates = new ArrayList<>(ADAPTERS.values());
        candidates.sort(Comparator.comparing(Adapter::id));
        for (Adapter adapter : candidates) {
            try {
                if (adapter.supports(mob) && adapter.activateAbility(mob, abilityId, target, context == null ? Map.of() : context))
                    return true;
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Adapter {0} ability {1} failed for {2}: {3}",
                        adapter.id(), abilityId, mob.getType(), failure.toString());
            }
        }
        return false;
    }

    /**
     * Every Minecraft Mob has the native goal/target/navigation contracts consumed by
     * ExternalMobController. This is the adapter-free baseline for third-party mobs.
     * It does not claim that every special locomotion or ability is available.
     */
    public static boolean supportsUniversalCommands(Mob mob) {
        return mob != null && mob.getNavigation() != null;
    }

    /** Detects broad movement/body capabilities without guessing a mod-specific API. */
    public static Set<String> detectCapabilities(Mob mob, Map<String, Object> extensionData) {
        if (mob == null) return Set.of();
        Map<String, Object> configured = extensionData == null ? Map.of() : extensionData;
        Object rawFlags = configured.get("capabilities");
        Map<?, ?> flags = rawFlags instanceof Map<?, ?> map ? map : Map.of();
        boolean auto = flags.isEmpty() || Boolean.TRUE.equals(flags.get("auto"));
        Set<String> result = new LinkedHashSet<>();
        // This capability is independent of optional adapters: the existing controller
        // can issue baseline RTS orders to any Mob using its native navigation contract.
        if (supportsUniversalCommands(mob)) result.add("rts_commandable");
        if (mob.getNavigation() != null) result.add("native_navigation");
        result.add("native_targeting");
        if (auto) {
            String nav = mob.getNavigation() == null ? "" : mob.getNavigation().getClass().getName().toLowerCase(java.util.Locale.ROOT);
            String type = hierarchyNames(mob.getClass()).toLowerCase(java.util.Locale.ROOT);
            if (mob.getNavigation() instanceof GroundPathNavigation) result.add("ground");
            if (nav.contains("flying") || type.contains("flyinganimal") || type.contains("flyingmob"))
                result.add("flying");
            if (nav.contains("waterbound") || type.contains("wateranimal") || type.contains("aquatic")
                    || type.contains("fish") || type.contains("dolphin") || type.contains("axolotl")) result.add("aquatic");
            if (hasMethod(mob.getClass(), "isSaddled") || type.contains("saddleable")
                    || type.contains("horse") || type.contains("camel") || type.contains("strider")) result.add("rideable");
            if (type.matches(".*(humanoid|human|villager|zombie|skeleton|illager|pillager|bandit|knight|warrior).*"))
                result.add("humanoid");
            if (mob instanceof net.minecraft.world.entity.monster.RangedAttackMob
                    || hierarchyNames(mob.getClass()).contains("RangedAttackMob")) result.add("ranged");
            if (mob instanceof net.minecraft.world.entity.monster.RangedAttackMob
                    || supportsNativeCombat(mob)) result.add("combat");
            result.add("native_ai");
        } else {
            result.add("native_ai");
        }
        for (var entry : flags.entrySet()) {
            if (entry.getKey() instanceof String key && Boolean.TRUE.equals(entry.getValue())
                    && Set.of("ground", "flying", "aquatic", "rideable", "humanoid", "ranged", "combat", "special").contains(key))
                result.add(key);
        }
        for (Adapter adapter : ADAPTERS.values()) {
            try {
                if (adapter.supports(mob)) result.addAll(adapter.capabilities(mob));
            } catch (RuntimeException | LinkageError failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Adapter capability query failed for {0}: {1}", adapter.id(), failure.toString());
            }
        }
        return Set.copyOf(result);
    }

    private static boolean hasMethod(Class<?> type, String name) {
        for (Class<?> current = type; current != null; current = current.getSuperclass())
            for (Method method : current.getDeclaredMethods()) if (method.getName().equals(name)) return true;
        return false;
    }

    private static String hierarchyNames(Class<?> type) {
        StringBuilder names = new StringBuilder();
        Set<Class<?>> visited = new LinkedHashSet<>();
        appendTypeNames(type, names, visited);
        return names.toString();
    }

    /** Include inherited interfaces and their parent interfaces, not only direct declarations. */
    private static void appendTypeNames(Class<?> type, StringBuilder names, Set<Class<?>> visited) {
        if (type == null || !visited.add(type)) return;
        names.append(type.getName()).append(' ');
        for (Class<?> iface : type.getInterfaces()) appendTypeNames(iface, names, visited);
        appendTypeNames(type.getSuperclass(), names, visited);
    }

    public static String capabilitySummary(Mob mob, Map<String, Object> extensionData) {
        Set<String> capabilities = detectCapabilities(mob, extensionData);
        return capabilities.isEmpty() ? "возможности не определены" : String.join(", ", capabilities.stream().sorted().toList());
    }

    public static String status(Mob mob, String selected) {
        return status(mob, selected, Map.of());
    }

    public static String status(Mob mob, String selected, Map<String, Object> extensionData) {
        String adapterStatus;
        if (selected == null || selected.isBlank() || selected.equals("none"))
            adapterStatus = "модовый адаптер не выбран";
        else if (!selected.equals("external_mob")) {
            Adapter adapter = ADAPTERS.get(selected);
            if (adapter == null) adapterStatus = "адаптер " + selected + " отсутствует; данные профиля сохранены";
            else {
                try { adapterStatus = adapter.supports(mob) ? "адаптер " + selected + " доступен"
                        : "адаптер " + selected + " не поддерживает этот тип"; }
                catch (RuntimeException | LinkageError failure) { adapterStatus = "ошибка проверки адаптера " + selected; }
            }
        } else {
            List<String> compatible = availableAdapters(mob);
            adapterStatus = compatible.isEmpty() ? "дополнительные модовые адаптеры не установлены"
                    : "совместимые адаптеры: " + String.join(", ", compatible);
        }
        return adapterStatus + " · возможности: " + capabilitySummary(mob, extensionData);
    }
}
