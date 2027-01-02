package dev.worldforge.people.mc;

import net.minecraft.resources.ResourceLocation;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraftforge.fml.ModList;

import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Soft integration for Iron's Spells 'n Spellbooks 1.20.1.
 * Reflection keeps wf-people loadable when the optional mod is absent and avoids a hard dependency.
 * The execution order mirrors Iron's AbstractSpellCastingMob: pre-cast, cast ticks, onCast, complete.
 */
final class IronSpellbooksAdapter implements ExternalAbilityBridge.Adapter {
    private static final String PREFIX = "io.redspace.ironsspellbooks.";
    private static final String PENDING_CAST_TAG = "wf_people_iss_pending_cast";
    private static final Map<UUID, ActiveCast> ACTIVE = new ConcurrentHashMap<>();
    private static final System.Logger LOGGER = System.getLogger(IronSpellbooksAdapter.class.getName());
    private static volatile boolean discoveryLogged;

    private record ActiveCast(Object spell, Object magicData, int level, String castType, int tick,
                              int reservedMana, boolean effectCommitted) {
        ActiveCast withTick(int next) {
            return new ActiveCast(spell, magicData, level, castType, next, reservedMana, effectCommitted);
        }
        ActiveCast withCommittedEffect(int next) {
            return new ActiveCast(spell, magicData, level, castType, next, reservedMana, true);
        }
    }

    /** Pure bounded refund calculation, also covered by unit tests. */
    static double refundedMana(double current, double maximum, int reserved) {
        if (!Double.isFinite(current) || !Double.isFinite(maximum)
                || current < 0.0D || maximum <= 0.0D) return 0.0D;
        double boundedCurrent = Math.min(maximum, current);
        double boundedRefund = Math.max(0, reserved);
        return Math.min(maximum, boundedCurrent + boundedRefund);
    }

    static boolean shouldRefundReservedMana(boolean effectCommitted) { return !effectCommitted; }

    private static void refundInterruptedCast(Mob mob, int reservedMana) {
        var data = mob.getPersistentData();
        double maximum = data.getDouble("wf_people_mana_max");
        double current = data.getDouble("wf_people_mana");
        data.putDouble("wf_people_mana", refundedMana(current, maximum, reservedMana));
    }

    @Override public String modId() { return "irons_spellbooks"; }
    @Override public boolean isAvailable() { return ModList.get().isLoaded(modId()); }

    @Override
    public TacticalAbilityPolicy.Kind tacticalKind(String abilityId) {
        String id = abilityId == null ? "" : abilityId.toLowerCase(Locale.ROOT);
        // Conservative metadata fallback for spell registries that expose no tactical category.
        // Explicit adapter metadata can replace this heuristic when a spell supplies richer tags.
        if (id.contains("heal") || id.contains("mend") || id.contains("cure") || id.contains("regeneration"))
            return TacticalAbilityPolicy.Kind.HEALING;
        if (id.contains("shield") || id.contains("ward") || id.contains("barrier") || id.contains("protect"))
            return TacticalAbilityPolicy.Kind.DEFENSIVE;
        if (id.contains("bless") || id.contains("buff") || id.contains("haste") || id.contains("support"))
            return TacticalAbilityPolicy.Kind.SUPPORT;
        if (id.contains("root") || id.contains("snare") || id.contains("stun") || id.contains("slow"))
            return TacticalAbilityPolicy.Kind.CONTROL;
        return TacticalAbilityPolicy.Kind.OFFENSIVE;
    }

    @Override
    public Collection<ExternalAbilityBridge.Ability> discover() {
        if (!isAvailable()) return List.of();
        List<ExternalAbilityBridge.Ability> result = new ArrayList<>();
        try {
            Object spells = callStatic(Class.forName(PREFIX + "api.registry.SpellRegistry"), "getEnabledSpells");
            if (spells instanceof Iterable<?> values) for (Object spell : values) {
                String id = String.valueOf(call(spell, "getSpellId"));
                String name = id;
                try { name = String.valueOf(call(spell, "getSpellName")); } catch (ReflectiveOperationException ignored) {}
                result.add(new ExternalAbilityBridge.Ability(id, name, "Заклинание Iron's Spells 'n Spellbooks", "MAGIC"));
            }
            discoveryLogged = true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            if (!discoveryLogged) LOGGER.log(System.Logger.Level.WARNING,
                    "Iron's Spells registry discovery unavailable; check the installed 1.20.1 API version: {0}", failure.toString());
            discoveryLogged = true;
        }
        return List.copyOf(result);
    }

    @Override
    public boolean tick(Mob mob, LivingEntity target, String abilityId) {
        ActiveCast active = ACTIVE.get(mob.getUUID());
        String tacticalOrder = mob.getPersistentData().getString("wf_troops_tactical_order");
        if (active != null) {
            if (!TacticalAbilityPolicy.mayUse(activeKind(active), tacticalOrder)) {
                cancelForTacticalOrder(mob, active);
                return true;
            }
            return advance(mob, active);
        }
        TacticalAbilityPolicy.Kind kind = tacticalKind(abilityId);
        if (!TacticalAbilityPolicy.mayUse(kind, tacticalOrder)) return false;
        if (kind == TacticalAbilityPolicy.Kind.OFFENSIVE || kind == TacticalAbilityPolicy.Kind.CONTROL) {
            if (target == null || !target.isAlive() || target.level() != mob.level()
                    || !mob.canAttack(target) || !mob.hasLineOfSight(target)) return false;
        } else if (target == null || !target.isAlive() || target.level() != mob.level()
                || (target != mob && !mob.isAlliedTo(target))) return false;

        long now = mob.level().getGameTime();
        var data = mob.getPersistentData();
        var cooldowns = data.getCompound("wf_external_ability_cooldowns");
        if (cooldowns.getLong(abilityId) > now) return false;

        try {
            Object spell = findSpell(abilityId);
            if (spell == null || Boolean.FALSE.equals(call(spell, "isEnabled"))) return false;
            int level = 1;
            int manaCost = ((Number) call(spell, "getManaCost", int.class, level)).intValue();
            double mana = data.contains("wf_people_mana") ? data.getDouble("wf_people_mana")
                    : data.getDouble("wf_people_mana_max");
            if (mana < manaCost) return false;

            Class<?> magicDataClass = Class.forName(PREFIX + "api.magic.MagicData");
            Object magicData = magicDataClass.getConstructor(boolean.class).newInstance(true);
            Object synced = Class.forName(PREFIX + "capabilities.magic.SyncedSpellData")
                    .getConstructor(LivingEntity.class).newInstance(mob);
            call(magicData, "setSyncedData", Class.forName(PREFIX + "capabilities.magic.SyncedSpellData"), synced);
            call(magicData, "setMana", float.class, (float) mana);
            if (!Boolean.TRUE.equals(call(spell, "checkPreCastConditions",
                    net.minecraft.world.level.Level.class, int.class, LivingEntity.class,
                    Class.forName(PREFIX + "api.magic.MagicData"), mob.level(), level, mob, magicData))) return false;

            Object castTypeValue = call(spell, "getCastType");
            String castType = String.valueOf(castTypeValue);
            int castTime = ((Number) call(spell, "getEffectiveCastTime",
                    int.class, LivingEntity.class, level, mob)).intValue();
            Class<?> castSourceClass = Class.forName(PREFIX + "api.spells.CastSource");
            @SuppressWarnings({"unchecked", "rawtypes"})
            Object mobSource = Enum.valueOf((Class<? extends Enum>) castSourceClass.asSubclass(Enum.class), "MOB");
            Object emptyCastData = call(spell, "getEmptyCastData");
            if (emptyCastData != null) callCompatible(magicData, "setAdditionalCastData", emptyCastData);
            call(magicData, "initiateCast",
                    Class.forName(PREFIX + "api.spells.AbstractSpell"), int.class, int.class,
                    castSourceClass, String.class, spell, level, castTime, mobSource, "mainhand");
            call(spell, "onServerPreCast", net.minecraft.world.level.Level.class, int.class,
                    LivingEntity.class, Class.forName(PREFIX + "api.magic.MagicData"),
                    mob.level(), level, mob, magicData);
            data.putDouble("wf_people_mana", Math.max(0.0D, mana - manaCost));
            mob.lookAt(target, 30.0F, 30.0F);
            ActiveCast started = new ActiveCast(spell, magicData, level, castType, 0, manaCost, false);
            ACTIVE.put(mob.getUUID(), started);
            savePendingCast(mob, started);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not start Iron's spell {0}: {1}",
                    abilityId, failure.toString());
            return false;
        }
    }

    /** Recover the actual category from the active spell definition; unknown spells fail closed as offensive. */
    private TacticalAbilityPolicy.Kind activeKind(ActiveCast active) {
        try {
            return tacticalKind(String.valueOf(call(active.spell(), "getSpellId")));
        } catch (ReflectiveOperationException | RuntimeException failure) {
            return TacticalAbilityPolicy.Kind.OFFENSIVE;
        }
    }

    /** Cancels a cast when the canonical RTS order no longer permits its category. */
    private void cancelForTacticalOrder(Mob mob, ActiveCast active) {
        ACTIVE.remove(mob.getUUID(), active);
        mob.getPersistentData().remove(PENDING_CAST_TAG);
        try { complete(mob, active.spell(), active.level(), active.magicData(), true); }
        catch (ReflectiveOperationException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not cancel spell after tactical order change for {0}: {1}",
                    mob.getUUID(), failure.toString());
        }
        if (shouldRefundReservedMana(active.effectCommitted()))
            refundInterruptedCast(mob, active.reservedMana());
    }

    private boolean advance(Mob mob, ActiveCast active) {
        boolean effectCommitted = active.effectCommitted();
        try {
            Object spell = active.spell();
            Object magicData = active.magicData();
            call(magicData, "handleCastDuration");
            if (Boolean.TRUE.equals(call(magicData, "isCasting")))
                call(spell, "onServerCastTick", net.minecraft.world.level.Level.class, int.class,
                        LivingEntity.class, Class.forName(PREFIX + "api.magic.MagicData"),
                        mob.level(), active.level(), mob, magicData);

            int remaining = ((Number) call(magicData, "getCastDurationRemaining")).intValue();
            int nextTick = active.tick() + 1;
            if (remaining <= 0) {
                if ("LONG".equals(active.castType()) || "INSTANT".equals(active.castType())) {
                    performCast(mob, spell, active.level(), magicData);
                    effectCommitted = true;
                }
                complete(mob, spell, active.level(), magicData, false);
                int cooldown = ((Number) call(spell, "getSpellCooldown")).intValue();
                var cooldowns = mob.getPersistentData().getCompound("wf_external_ability_cooldowns");
                cooldowns.putLong(String.valueOf(call(spell, "getSpellId")), mob.level().getGameTime() + Math.max(1, cooldown));
                mob.getPersistentData().put("wf_external_ability_cooldowns", cooldowns);
                ACTIVE.remove(mob.getUUID());
                mob.getPersistentData().remove(PENDING_CAST_TAG);
            } else {
                if ("CONTINUOUS".equals(active.castType()) && (remaining + 1) % 10 == 0) {
                    performCast(mob, spell, active.level(), magicData);
                    effectCommitted = true;
                    ActiveCast updated = active.withCommittedEffect(nextTick);
                    ACTIVE.put(mob.getUUID(), updated);
                    savePendingCast(mob, updated);
                } else {
                    ActiveCast updated = active.withTick(nextTick);
                    ACTIVE.put(mob.getUUID(), updated);
                    savePendingCast(mob, updated);
                }
            }
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            ACTIVE.remove(mob.getUUID());
            mob.getPersistentData().remove(PENDING_CAST_TAG);
            try { complete(mob, active.spell(), active.level(), active.magicData(), true); }
            catch (ReflectiveOperationException | RuntimeException ignored) {}
            if (shouldRefundReservedMana(effectCommitted))
                refundInterruptedCast(mob, active.reservedMana());
            LOGGER.log(System.Logger.Level.WARNING, "Iron's spell tick failed for mob {0}: {1}",
                    mob.getUUID(), failure.toString());
            return false;
        }
    }

    /**
     * Persist only scalar cast state plus the spell's own additional cast data.
     * MagicData itself is reconstructed through the 1.20.1 API instead of serializing a Java object.
     */
    private static boolean savePendingCast(Mob mob, ActiveCast active) {
        try {
            CompoundTag saved = new CompoundTag();
            saved.putString("spellId", String.valueOf(call(active.spell(), "getSpellId")));
            saved.putInt("level", active.level());
            saved.putString("castType", active.castType());
            int remaining = ((Number) call(active.magicData(), "getCastDurationRemaining")).intValue();
            // The adapter's own tick count plus remaining duration is stable across reloads
            // and avoids depending on a version-specific MagicData getter.
            saved.putInt("duration", Math.max(active.tick(), active.tick() + remaining));
            saved.putInt("remaining", remaining);
            saved.putInt("tick", active.tick());
            saved.putInt("reservedMana", active.reservedMana());
            saved.putBoolean("effectCommitted", active.effectCommitted());
            Object additional = call(active.magicData(), "getAdditionalCastData");
            if (additional != null) {
                Object serialized = call(additional, "serializeNBT");
                if (!(serialized instanceof CompoundTag compound))
                    throw new IllegalStateException("Spell cast data did not serialize to CompoundTag");
                saved.put("additional", compound.copy());
                saved.putBoolean("hasAdditional", true);
            }
            mob.getPersistentData().put(PENDING_CAST_TAG, saved);
            return true;
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not persist Iron's spell cast for {0}: {1}",
                    mob.getUUID(), failure.toString());
            mob.getPersistentData().remove(PENDING_CAST_TAG);
            return false;
        }
    }

    /** Rebuilds a cast after entity NBT load without replaying pre-cast hooks or charging mana again. */
    @SuppressWarnings({"unchecked", "rawtypes"})
    @Override
    public void onEntityLoad(Mob mob) {
        if (mob == null || !isAvailable() || ACTIVE.containsKey(mob.getUUID())) return;
        CompoundTag saved = mob.getPersistentData().getCompound(PENDING_CAST_TAG);
        if (saved.isEmpty()) return;
        int reserved = Math.max(0, saved.getInt("reservedMana"));
        boolean committed = saved.getBoolean("effectCommitted");
        try {
            String spellId = saved.getString("spellId");
            Object spell = findSpell(spellId);
            if (spell == null || Boolean.FALSE.equals(call(spell, "isEnabled")))
                throw new IllegalStateException("Saved spell is missing or disabled: " + spellId);
            int level = Math.max(1, saved.getInt("level"));
            int duration = Math.max(0, saved.getInt("duration"));
            int remaining = Math.max(0, Math.min(duration, saved.getInt("remaining")));
            String castType = String.valueOf(call(spell, "getCastType"));
            if (!castType.equals(saved.getString("castType")))
                throw new IllegalStateException("Saved cast type no longer matches spell definition");

            Class<?> magicDataClass = Class.forName(PREFIX + "api.magic.MagicData");
            Object magicData = magicDataClass.getConstructor(boolean.class).newInstance(true);
            Object synced = Class.forName(PREFIX + "capabilities.magic.SyncedSpellData")
                    .getConstructor(LivingEntity.class).newInstance(mob);
            call(magicData, "setSyncedData", Class.forName(PREFIX + "capabilities.magic.SyncedSpellData"), synced);
            Class<?> sourceClass = Class.forName(PREFIX + "api.spells.CastSource");
            Object mobSource = Enum.valueOf((Class<? extends Enum>) sourceClass.asSubclass(Enum.class), "MOB");
            call(magicData, "initiateCast", Class.forName(PREFIX + "api.spells.AbstractSpell"),
                    int.class, int.class, sourceClass, String.class, spell, level, duration, mobSource, "mainhand");

            Object additional = call(spell, "getEmptyCastData");
            if (saved.getBoolean("hasAdditional")) {
                if (additional == null) throw new IllegalStateException("Spell no longer supplies cast data");
                call(additional, "deserializeNBT", CompoundTag.class, saved.getCompound("additional").copy());
            }
            if (additional != null) callCompatible(magicData, "setAdditionalCastData", additional);
            for (int i = remaining; i < duration; i++) call(magicData, "handleCastDuration");

            ActiveCast restored = new ActiveCast(spell, magicData, level, castType,
                    Math.max(0, saved.getInt("tick")), reserved, committed);
            ACTIVE.put(mob.getUUID(), restored);
            mob.getPersistentData().remove(PENDING_CAST_TAG);
        } catch (ReflectiveOperationException | RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not restore Iron's spell cast for {0}: {1}",
                    mob.getUUID(), failure.toString());
            if (shouldRefundReservedMana(committed)) refundInterruptedCast(mob, reserved);
            mob.getPersistentData().remove(PENDING_CAST_TAG);
        }
    }

    private static void performCast(Mob mob, Object spell, int level, Object magicData)
            throws ReflectiveOperationException {
        Class<?> sourceClass = Class.forName(PREFIX + "api.spells.CastSource");
        @SuppressWarnings({"unchecked", "rawtypes"})
        Object mobSource = Enum.valueOf((Class<? extends Enum>) sourceClass.asSubclass(Enum.class), "MOB");
        call(spell, "onCast", net.minecraft.world.level.Level.class, int.class,
                LivingEntity.class, sourceClass, Class.forName(PREFIX + "api.magic.MagicData"),
                mob.level(), level, mob, mobSource, magicData);
    }

    private static void complete(Mob mob, Object spell, int level, Object magicData, boolean cancelled)
            throws ReflectiveOperationException {
        call(spell, "onServerCastComplete", net.minecraft.world.level.Level.class, int.class,
                LivingEntity.class, Class.forName(PREFIX + "api.magic.MagicData"), boolean.class,
                mob.level(), level, mob, magicData, cancelled);
    }

    private static Object findSpell(String id) throws ReflectiveOperationException {
        Class<?> registryClass = Class.forName(PREFIX + "api.registry.SpellRegistry");
        Object supplier = registryClass.getField("REGISTRY").get(null);
        Object registry = ((java.util.function.Supplier<?>) supplier).get();
        ResourceLocation key = ResourceLocation.tryParse(id);
        return key == null ? null : call(registry, "getValue", ResourceLocation.class, key);
    }

    private static Object callCompatible(Object receiver, String name, Object argument)
            throws ReflectiveOperationException {
        for (Method method : receiver.getClass().getMethods()) {
            if (method.getName().equals(name) && method.getParameterCount() == 1
                    && method.getParameterTypes()[0].isAssignableFrom(argument.getClass()))
                return method.invoke(receiver, argument);
        }
        throw new NoSuchMethodException(receiver.getClass().getName() + "." + name);
    }

    private static Object callStatic(Class<?> type, String name) throws ReflectiveOperationException {
        return type.getMethod(name).invoke(null);
    }

    private static Object call(Object receiver, String name) throws ReflectiveOperationException {
        return receiver.getClass().getMethod(name).invoke(receiver);
    }

    private static Object call(Object receiver, String name, Class<?> p0, Object a0) throws ReflectiveOperationException {
        return receiver.getClass().getMethod(name, p0).invoke(receiver, a0);
    }

    private static Object call(Object receiver, String name, Class<?> p0, Class<?> p1,
                               Object a0, Object a1) throws ReflectiveOperationException {
        return receiver.getClass().getMethod(name, p0, p1).invoke(receiver, a0, a1);
    }

    private static Object call(Object receiver, String name, Class<?> p0, Class<?> p1, Class<?> p2,
                               Object a0, Object a1, Object a2) throws ReflectiveOperationException {
        return receiver.getClass().getMethod(name, p0, p1, p2).invoke(receiver, a0, a1, a2);
    }

    private static Object call(Object receiver, String name, Class<?> p0, Class<?> p1, Class<?> p2, Class<?> p3,
                               Object a0, Object a1, Object a2, Object a3) throws ReflectiveOperationException {
        return receiver.getClass().getMethod(name, p0, p1, p2, p3).invoke(receiver, a0, a1, a2, a3);
    }

    private static Object call(Object receiver, String name, Class<?> p0, Class<?> p1, Class<?> p2, Class<?> p3, Class<?> p4,
                               Object a0, Object a1, Object a2, Object a3, Object a4) throws ReflectiveOperationException {
        return receiver.getClass().getMethod(name, p0, p1, p2, p3, p4).invoke(receiver, a0, a1, a2, a3, a4);
    }

    @Override
    public boolean isBusy(Mob mob) {
        return mob != null && ACTIVE.containsKey(mob.getUUID());
    }

    @Override
    public void onEntityUnload(Mob mob) {
        ActiveCast active = ACTIVE.remove(mob.getUUID());
        if (active == null) return;
        boolean persisted = savePendingCast(mob, active);
        try { complete(mob, active.spell(), active.level(), active.magicData(), true); }
        catch (ReflectiveOperationException | RuntimeException ignored) {}
        // If this spell's cast data cannot be serialized, cancel safely instead of losing
        // the reservation. A committed effect remains paid and is never refunded.
        if (!persisted && shouldRefundReservedMana(active.effectCommitted()))
            refundInterruptedCast(mob, active.reservedMana());
    }
}
