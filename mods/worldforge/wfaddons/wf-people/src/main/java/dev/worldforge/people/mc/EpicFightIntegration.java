package dev.worldforge.people.mc;

import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.MobCategory;
import net.minecraftforge.registries.ForgeRegistries;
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
 * Optional Epic Fight 1.20.1 bridge. It is deliberately reflection-only so wf-people
 * does not acquire a hard dependency on Epic Fight. WFNpc receives Epic Fight's
 * generic GlobalMobPatch: hit/stun capability and Epic Fight lifecycle, while the
 * source entity renderer/model remains untouched.
 *
 * A humanoid animated combat patch is a separate capability and is not falsely
 * advertised here: Epic Fight's HumanoidMobPatch is abstract and its concrete
 * implementations impose faction/AI semantics that are not safe to borrow blindly.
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

    private static boolean globalStunEnabled(Object entity) {
        try {
            Class<?> rules = Class.forName("yesman.epicfight.world.gamerule.EpicFightGameRules");
            Object globalStun = rules.getField("GLOBAL_STUN").get(null);
            Method getRuleValue = globalStun.getClass().getMethod("getRuleValue",
                    net.minecraft.world.level.Level.class);
            return Boolean.TRUE.equals(getRuleValue.invoke(globalStun,
                    ((net.minecraft.world.entity.Entity) entity).level()));
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.DEBUG, "Epic Fight global stun rule unavailable: {0}",
                    failure.toString());
            return false;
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
            Function managedMobProvider = entity -> (Supplier) () -> {
                if (!(entity instanceof Mob mob)) return null;
                net.minecraft.nbt.CompoundTag armyMember = mob.getPersistentData().getCompound("wf_army_member");
                boolean adoptedExternalMob = !armyMember.getString("owner").isBlank()
                        && "WORLD_FORGE_CONTROLLED".equals(armyMember.getString("control_mode"));
                boolean maqanBody = ((net.minecraft.world.entity.Entity) entity).getType() == npcType
                        || !mob.getPersistentData().getString("wf_people_character").isBlank()
                        || adoptedExternalMob;
                if (!maqanBody && !globalStunEnabled(entity)) return null;
                try {
                    return constructor.newInstance();
                } catch (ReflectiveOperationException failure) {
                    throw new IllegalStateException("Epic Fight GlobalMobPatch construction failed", failure);
                }
            };
            entries.put(npcType, managedMobProvider);
            int fallbackCount = 0;
            for (Object value : ForgeRegistries.ENTITY_TYPES.getValues()) {
                if (!(value instanceof EntityType<?> type) || type.getCategory() == MobCategory.MISC
                        || entries.containsKey(type)) continue;
                entries.put(type, managedMobProvider);
                fallbackCount++;
            }
            LOGGER.log(System.Logger.Level.INFO,
                    "Registered WFNpc and {0} unpatched mob types with metadata-gated Epic Fight fallback",
                    fallbackCount);
        } catch (ReflectiveOperationException | LinkageError failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not register WFNpc Epic Fight patch: {0}",
                    failure.toString());
        }
    }
}
