package dev.worldforge.people.mc;

import net.minecraft.world.entity.EntityType;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Optional Epic Fight 1.20.1 bridge. It is deliberately reflection-only so wf-people
 * does not acquire a hard dependency on Epic Fight. WFNpc receives Epic Fight's
 * generic GlobalMobPatch only for the MAQAN-owned WFNpc type. It does not register
 * blanket fallback patches for vanilla/third-party entity types: source mods retain
 * their own AI, renderer, model and any Epic Fight patch they already provide.
 *
 * Humanoid animated combat requires a concrete HumanoidMobPatch plus compatible
 * armature/renderer registration. This bridge deliberately does not fabricate one.
 */
public final class EpicFightIntegration {
    private static final String EVENT = "yesman.epicfight.api.forgeevent.EntityPatchRegistryEvent";
    private static final String PATCH = "yesman.epicfight.world.capabilities.entitypatch.GlobalMobPatch";
    private static final AtomicBoolean INSTALLED = new AtomicBoolean();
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
            LOGGER.log(System.Logger.Level.INFO, "Epic Fight optional EntityPatchRegistryEvent listener installed");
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
            Class<?> patchClass = Class.forName(PATCH, true, EpicFightIntegration.class.getClassLoader());
            Constructor<?> constructor = patchClass.getConstructor();
            // Only the MAQAN-owned entity receives this conservative generic patch.
            // External mobs are inspected at runtime and use Epic Fight only when their
            // source mod (or another compatibility addon) already registered a patch.
            java.util.function.Function managedMobProvider = entity -> (Supplier) () -> {
                try {
                    return constructor.newInstance();
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("Epic Fight GlobalMobPatch construction failed", failure);
                }
            };
            entries.put(npcType, managedMobProvider);
            LOGGER.log(System.Logger.Level.INFO,
                    "Registered WFNpc with Epic Fight GlobalMobPatch; third-party entity patch registrations are preserved");
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not register WFNpc Epic Fight patch: {0}",
                    failure.toString());
        }
    }
}
