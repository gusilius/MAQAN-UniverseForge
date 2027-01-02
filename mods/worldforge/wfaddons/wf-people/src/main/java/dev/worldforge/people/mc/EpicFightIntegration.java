package dev.worldforge.people.mc;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Optional Epic Fight 1.20.1 bridge. Reflection keeps Epic Fight optional at runtime.
 * The MAQAN WFNpc gets its own HumanoidMobPatch; third-party EntityType registrations
 * are never replaced. The patch deliberately leaves MAQAN's GoalSelector authoritative.
 */
public final class EpicFightIntegration {
    private static final String EVENT = "yesman.epicfight.api.forgeevent.EntityPatchRegistryEvent";
    private static final String NPC_PATCH = "dev.worldforge.people.mc.epicfight.WFNpcEpicFightPatch";
    private static final AtomicBoolean INSTALLED = new AtomicBoolean();
    private static final AtomicBoolean CLIENT_INSTALLED = new AtomicBoolean();
    private static final System.Logger LOGGER = System.getLogger(EpicFightIntegration.class.getName());

    private EpicFightIntegration() {}

    public static void install(IEventBus modBus, Supplier<EntityType<?>> npcType) {
        if (modBus == null || npcType == null || !INSTALLED.compareAndSet(false, true)) return;
        try {
            Class<?> eventClass = Class.forName(EVENT, false, EpicFightIntegration.class.getClassLoader());
            Method addListener = IEventBus.class.getMethod("addListener",
                    EventPriority.class, boolean.class, Class.class, Consumer.class);
            Consumer<Object> listener = event -> registerNpcPatch(event, npcType.get());
            addListener.invoke(modBus, EventPriority.NORMAL, false, eventClass, listener);
            LOGGER.log(System.Logger.Level.INFO, "Epic Fight optional HumanoidMobPatch listener installed");
        } catch (ClassNotFoundException absent) {
            INSTALLED.set(false);
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight not installed; optional bridge inactive");
        } catch (ReflectiveOperationException | LinkageError failure) {
            INSTALLED.set(false);
            LOGGER.log(System.Logger.Level.WARNING, "Could not install Epic Fight compatibility listener: {0}",
                    failure.toString());
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void registerNpcPatch(Object event, EntityType<?> npcType) {
        if (event == null || npcType == null) return;
        try {
            Object raw = event.getClass().getMethod("getTypeEntry").invoke(event);
            if (!(raw instanceof Map entries)) return;
            Class<?> patchClass = Class.forName(NPC_PATCH, true, EpicFightIntegration.class.getClassLoader());
            Constructor<?> constructor = patchClass.getConstructor();
            Function provider = entity -> (Supplier) () -> {
                try {
                    return constructor.newInstance();
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("MAQAN Epic Fight HumanoidMobPatch construction failed", failure);
                }
            };
            entries.put(npcType, provider);
            LOGGER.log(System.Logger.Level.INFO,
                    "Registered MAQAN WFNpc HumanoidMobPatch; source-mod entity patch registrations remain untouched");
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not register MAQAN WFNpc HumanoidMobPatch: {0}",
                    failure.toString());
        }
    }

    /**
     * Executes the Epic Fight weapon behavior only when the entity has MAQAN's
     * concrete humanoid patch. A GlobalMobPatch or an unknown source-mod patch
     * returns false so WFNpc keeps its vanilla attack path.
     */
    /** True only when this WFNpc owns MAQAN's concrete Epic Fight humanoid patch. */
    public static boolean hasMaqanPatch(Mob mob) {
        if (mob == null || mob.level().isClientSide) return false;
        try {
            ClassLoader loader = EpicFightIntegration.class.getClassLoader();
            Class<?> capabilities = Class.forName(
                    "yesman.epicfight.world.capabilities.EpicFightCapabilities", false, loader);
            Class<?> humanoidPatch = Class.forName(
                    "yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch", false, loader);
            Object patch = capabilities.getMethod("getEntityPatch",
                    net.minecraft.world.entity.Entity.class, Class.class).invoke(null, mob, humanoidPatch);
            return patch != null && patch.getClass().getName().equals(NPC_PATCH);
        } catch (ClassNotFoundException absent) {
            return false;
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight patch ownership query unavailable: {0}",
                    failure.toString());
            return false;
        }
    }

    public static boolean isMaqanCombatActive(Mob mob) {
        if (mob == null || mob.level().isClientSide) return false;
        try {
            ClassLoader loader = EpicFightIntegration.class.getClassLoader();
            Class<?> capabilities = Class.forName(
                    "yesman.epicfight.world.capabilities.EpicFightCapabilities", false, loader);
            Class<?> humanoidPatch = Class.forName(
                    "yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch", false, loader);
            Object patch = capabilities.getMethod("getEntityPatch",
                    net.minecraft.world.entity.Entity.class, Class.class).invoke(null, mob, humanoidPatch);
            if (patch == null || !patch.getClass().getName().equals(NPC_PATCH)) return false;
            return Boolean.TRUE.equals(patch.getClass().getMethod("isMaqanCombatActive").invoke(patch));
        } catch (ClassNotFoundException absent) {
            return false;
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Epic Fight active-state query failed: {0}", failure.toString());
            return false;
        }
    }

    /** Interrupts the current MAQAN weapon series after real incoming damage. */
    public static void interruptMaqanCombat(Mob mob) {
        if (mob == null || mob.level().isClientSide) return;
        try {
            ClassLoader loader = EpicFightIntegration.class.getClassLoader();
            Class<?> capabilities = Class.forName(
                    "yesman.epicfight.world.capabilities.EpicFightCapabilities", false, loader);
            Class<?> humanoidPatch = Class.forName(
                    "yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch", false, loader);
            Object patch = capabilities.getMethod("getEntityPatch",
                    net.minecraft.world.entity.Entity.class, Class.class).invoke(null, mob, humanoidPatch);
            if (patch == null || !patch.getClass().getName().equals(NPC_PATCH)) return;
            patch.getClass().getMethod("interruptMaqanCombo").invoke(patch);
        } catch (ClassNotFoundException absent) {
            // Epic Fight is optional.
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight combo interruption unavailable: {0}",
                    failure.toString());
        }
    }

    public static boolean tickMaqanCombat(Mob mob) {
        if (mob == null || mob.level().isClientSide) return false;
        try {
            ClassLoader loader = EpicFightIntegration.class.getClassLoader();
            Class<?> capabilities = Class.forName(
                    "yesman.epicfight.world.capabilities.EpicFightCapabilities", false, loader);
            Class<?> humanoidPatch = Class.forName(
                    "yesman.epicfight.world.capabilities.entitypatch.HumanoidMobPatch", false, loader);
            Object patch = capabilities.getMethod("getEntityPatch",
                    net.minecraft.world.entity.Entity.class, Class.class).invoke(null, mob, humanoidPatch);
            if (patch == null || !patch.getClass().getName().equals(NPC_PATCH)) return false;
            Object result = patch.getClass().getMethod("tickMaqanCombat").invoke(patch);
            return Boolean.TRUE.equals(result);
        } catch (ClassNotFoundException absent) {
            return false;
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Epic Fight combat execution unavailable for WFNpc: {0}",
                    failure.toString());
            return false;
        }
    }

    /** Register the BIPED armature on common setup, before any patched WFNpc is instantiated. */
    public static void registerNpcArmature(EntityType<?> npcType) {
        if (npcType == null) return;
        try {
            ClassLoader loader = EpicFightIntegration.class.getClassLoader();
            Class<?> armatures = Class.forName("yesman.epicfight.gameasset.Armatures", false, loader);
            Class<?> accessorType = Class.forName("yesman.epicfight.api.asset.AssetAccessor", false, loader);
            Object biped = armatures.getField("BIPED").get(null);
            armatures.getMethod("registerEntityTypeArmature", EntityType.class, accessorType)
                    .invoke(null, npcType, biped);
            LOGGER.log(System.Logger.Level.INFO, "Registered Epic Fight BIPED armature for MAQAN WFNpc");
        } catch (ClassNotFoundException absent) {
            // Epic Fight is optional.
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not register Epic Fight WFNpc armature: {0}",
                    failure.toString());
        }
    }

    /**
     * Client-only listener. It wraps the existing vanilla NpcRenderer with Epic Fight's
     * humanoid renderer and BIPED mesh; no server class loads client renderer types.
     */
    public static void installClientRenderers(IEventBus modBus, Supplier<EntityType<?>> npcType) {
        if (modBus == null || npcType == null || !CLIENT_INSTALLED.compareAndSet(false, true)) return;
        try {
            ClassLoader loader = EpicFightIntegration.class.getClassLoader();
            Class<?> eventClass = Class.forName(
                    "yesman.epicfight.api.client.forgeevent.PatchedRenderersEvent$Add", false, loader);
            Method addListener = IEventBus.class.getMethod("addListener",
                    EventPriority.class, boolean.class, Class.class, Consumer.class);
            Consumer<Object> listener = event -> registerNpcPatchedRenderer(event, npcType.get(), loader);
            addListener.invoke(modBus, EventPriority.NORMAL, false, eventClass, listener);
            LOGGER.log(System.Logger.Level.INFO, "Epic Fight WFNpc patched-renderer listener installed");
        } catch (ClassNotFoundException absent) {
            CLIENT_INSTALLED.set(false);
        } catch (ReflectiveOperationException | LinkageError failure) {
            CLIENT_INSTALLED.set(false);
            LOGGER.log(System.Logger.Level.WARNING, "Could not install Epic Fight client renderer listener: {0}",
                    failure.toString());
        }
    }

    @SuppressWarnings({"rawtypes", "unchecked"})
    private static void registerNpcPatchedRenderer(Object event, EntityType<?> npcType, ClassLoader loader) {
        if (event == null || npcType == null) return;
        try {
            Object context = event.getClass().getMethod("getContext").invoke(event);
            Class<?> meshes = Class.forName("yesman.epicfight.api.client.model.Meshes", false, loader);
            Object bipedMesh = meshes.getField("BIPED").get(null);
            Class<?> rendererClass = Class.forName(
                    "yesman.epicfight.client.renderer.patched.entity.PHumanoidRenderer", false, loader);
            Constructor<?> rendererConstructor = null;
            for (Constructor<?> candidate : rendererClass.getConstructors()) {
                Class<?>[] parameters = candidate.getParameterTypes();
                if (parameters.length == 3 && parameters[1].isInstance(context)
                        && parameters[2] == EntityType.class) {
                    rendererConstructor = candidate;
                    break;
                }
            }
            if (rendererConstructor == null) throw new NoSuchMethodException("PHumanoidRenderer(Context, EntityType)");
            Constructor<?> selected = rendererConstructor;
            Function provider = ignored -> {
                try {
                    return selected.newInstance(bipedMesh, context, npcType);
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("Could not create MAQAN Epic Fight renderer", failure);
                }
            };
            event.getClass().getMethod("addPatchedEntityRenderer", EntityType.class, Function.class)
                    .invoke(event, npcType, provider);
            LOGGER.log(System.Logger.Level.INFO,
                    "Registered Epic Fight BIPED renderer for WFNpc; vanilla renderer remains the fallback");
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not register Epic Fight WFNpc renderer: {0}",
                    failure.toString());
        }
    }
}
