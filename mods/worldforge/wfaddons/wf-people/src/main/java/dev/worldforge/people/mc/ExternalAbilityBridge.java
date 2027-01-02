package dev.worldforge.people.mc;

import dev.worldforge.people.CharacterAbilityCatalog;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.server.level.ServerLevel;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional-mod ability SPI. Integrations own their API-specific discovery and execution;
 * wf-people owns target safety, NPC assignment persistence and the common server tick hook.
 */
public final class ExternalAbilityBridge {
    public record Ability(String id, String name, String description, String category) {
        public Ability {
            if (id == null || !id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                throw new IllegalArgumentException("External ability id must be namespaced");
            name = Objects.requireNonNullElse(name, id);
            description = Objects.requireNonNullElse(description, "");
            category = Objects.requireNonNullElse(category, "MAGIC");
        }
    }

    public interface Adapter {
        String modId();
        default boolean isAvailable() { return net.minecraftforge.fml.ModList.get().isLoaded(modId()); }
        Collection<Ability> discover();
        /** Returns true when an ability started or advanced a cast and the caller must not try another. */
        boolean tick(Mob caster, LivingEntity target, String abilityId);
        default boolean isBusy(Mob mob) { return false; }
        /** Metadata supplied by an adapter; unknown categories are conservatively offensive. */
        default TacticalAbilityPolicy.Kind tacticalKind(String abilityId) {
            return discover().stream().filter(a -> a.id().equals(abilityId)).findFirst()
                    .map(a -> {
                        String category = a.category().toUpperCase(Locale.ROOT);
                        if (category.contains("HEAL")) return TacticalAbilityPolicy.Kind.HEALING;
                        if (category.contains("DEFEN")) return TacticalAbilityPolicy.Kind.DEFENSIVE;
                        if (category.contains("CONTROL")) return TacticalAbilityPolicy.Kind.CONTROL;
                        if (category.contains("SUPPORT") || category.contains("BUFF"))
                            return TacticalAbilityPolicy.Kind.SUPPORT;
                        return TacticalAbilityPolicy.Kind.OFFENSIVE;
                    }).orElse(TacticalAbilityPolicy.Kind.OFFENSIVE);
        }
        default double effectiveRange(String abilityId) { return 32.0D; }
        /** True only when the adapter knows this ability has an area-of-effect hit volume. */
        default boolean isAreaAbility(String abilityId) { return false; }
        default void onEntityLoad(Mob mob) {}
        default void onEntityUnload(Mob mob) {}
    }

    private static final Map<String, Adapter> ADAPTERS = new ConcurrentHashMap<>();
    private static final Set<UUID> ACTIVE_CASTS = ConcurrentHashMap.newKeySet();
    private static volatile boolean builtinsInstalled;
    private static final System.Logger LOGGER = System.getLogger(ExternalAbilityBridge.class.getName());

    private ExternalAbilityBridge() {}

    /** Optional integrations register once during common setup; replacing the same mod adapter is deterministic. */
    public static void register(Adapter adapter) {
        Objects.requireNonNull(adapter, "adapter");
        if (adapter.modId() == null || !adapter.modId().matches("[a-z0-9_.-]+"))
            throw new IllegalArgumentException("Invalid adapter mod id");
        ADAPTERS.put(adapter.modId(), adapter);
        publish(adapter);
    }

    private static void installBuiltins() {
        if (builtinsInstalled) return;
        synchronized (ExternalAbilityBridge.class) {
            if (builtinsInstalled) return;
            register(new IronSpellbooksAdapter());
            builtinsInstalled = true;
        }
    }

    private static void publish(Adapter adapter) {
        if (!adapter.isAvailable()) return;
        try {
            for (Ability ability : adapter.discover()) {
                CharacterAbilityCatalog.register(new CharacterAbilityCatalog.Definition(
                        ability.id(), ability.name(), ability.description(),
                        CharacterAbilityCatalog.Category.MAGIC, 1, Map.of(), Map.of(),
                        "Источник: " + adapter.modId(), null));
            }
        } catch (RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Could not discover abilities from {0}: {1}",
                    adapter.modId(), failure.toString());
        }
    }

    /**
     * Reports whether an assigned ability has a live execution route.
     * Namespaced IDs are executable only when their owning optional-mod adapter is present;
     * MAQAN abilities require a registered CharacterAbilityCatalog executor.
     */
    public static boolean canExecute(String abilityId) {
        if (abilityId == null || abilityId.isBlank()) return false;
        int separator = abilityId.indexOf(':');
        if (separator > 0) {
            installBuiltins();
            Adapter adapter = ADAPTERS.get(abilityId.substring(0, separator));
            if (adapter == null || !adapter.isAvailable()) return false;
            try {
                return adapter.discover().stream().anyMatch(ability -> ability.id().equals(abilityId));
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Could not validate ability {0}: {1}",
                        abilityId, failure.toString());
                return false;
            }
        }
        return CharacterAbilityCatalog.find(abilityId)
                .map(definition -> definition.executor() != null
                        || MobCharacterAttributes.supportsBuiltinAbility(definition.id()))
                .orElse(false);
    }


    /** Execute one assigned hotbar slot through the already registered optional-mod ability adapter. */
    public static boolean castAssigned(Mob caster, LivingEntity target, int slot) {
        if (caster == null || target == null || caster.level().isClientSide
                || target.level() != caster.level() || !caster.isAlive() || !target.isAlive()
                || slot < 0 || slot >= 4) return false;
        installBuiltins();
        String primary = caster.getPersistentData().getString("wf_people_external_abilities");
        String fallback = caster.getPersistentData().getString("wf_people_character_abilities");
        List<String> assigned = assignedIds(primary, fallback);
        if (slot >= assigned.size()) return false;
        String id = assigned.get(slot);
        long now = caster.level().getGameTime();
        String cooldownKey = "wf_people_direct_ability_" + slot + "_ready";
        if (now < caster.getPersistentData().getLong(cooldownKey)) return false;
        boolean magical = id.indexOf(':') > 0 || CharacterAbilityCatalog.find(id)
                .map(definition -> definition.category() == CharacterAbilityCatalog.Category.MAGIC)
                .orElse(false);
        double manaCost = magical ? 20.0D : 0.0D;
        double mana = caster.getPersistentData().contains("wf_people_mana")
                ? caster.getPersistentData().getDouble("wf_people_mana") : 0.0D;
        if (magical && (!caster.getPersistentData().contains("wf_people_mana_max") || mana < manaCost))
            return false;
        // Built-in MAQAN abilities use the same learned Character ability IDs and
        // attributes as passive progression; direct control adds their active action.
        switch (id) {
            case "power_strike", "martial_mastery" -> {
                if (target == caster || !caster.canAttack(target) || caster.isAlliedTo(target)
                        || !caster.hasLineOfSight(target)
                        || caster.distanceToSqr(target) > 16.0D) return false;
                if (!caster.doHurtTarget(target)) return false;
                consumeAbilityMana(caster, manaCost, mana);
                caster.getPersistentData().putLong(cooldownKey, now + 40L);
                return true;
            }
            case "iron_skin", "shield_training" -> {
                caster.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.DAMAGE_RESISTANCE, 100, 0));
                consumeAbilityMana(caster, manaCost, mana);
                caster.getPersistentData().putLong(cooldownKey, now + 200L);
                return true;
            }
            case "swift", "fleet_footed" -> {
                caster.addEffect(new net.minecraft.world.effect.MobEffectInstance(
                        net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED, 120, 0));
                consumeAbilityMana(caster, manaCost, mana);
                caster.getPersistentData().putLong(cooldownKey, now + 240L);
                return true;
            }
            case "vitality", "toughness" -> {
                if (caster.getHealth() >= caster.getMaxHealth()) return false;
                caster.heal(Math.max(1.0F, caster.getMaxHealth() * 0.25F));
                consumeAbilityMana(caster, manaCost, mana);
                caster.getPersistentData().putLong(cooldownKey, now + 400L);
                return true;
            }
            default -> { }
        }
        int separator = id.indexOf(':');
        if (separator <= 0) return false;
        Adapter adapter = ADAPTERS.get(id.substring(0, separator));
        if (adapter == null || !adapter.isAvailable()) return false;
        try {
            if (adapter.isBusy(caster)) return false;
            boolean started = adapter.tick(caster, target, id);
            if (started) consumeAbilityMana(caster, manaCost, mana);
            if (started && adapter.isBusy(caster)) ACTIVE_CASTS.add(caster.getUUID());
            return started;
        } catch (RuntimeException failure) {
            LOGGER.log(System.Logger.Level.WARNING, "Direct ability {0} failed for {1}: {2}",
                    id, caster.getUUID(), failure.toString());
            return false;
        }
    }

    private static void consumeAbilityMana(Mob caster, double cost, double current) {
        if (caster == null || cost <= 0.0D) return;
        caster.getPersistentData().putDouble("wf_people_mana", Math.max(0.0D, current - cost));
    }

    public static List<Ability> discover() {
        installBuiltins();
        List<Ability> result = new ArrayList<>();
        for (Adapter adapter : ADAPTERS.values()) {
            if (!adapter.isAvailable()) continue;
            try { result.addAll(adapter.discover()); }
            catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Ability discovery failed for {0}: {1}",
                        adapter.modId(), failure.toString());
            }
        }
        result.sort(Comparator.comparing(Ability::category).thenComparing(Ability::name).thenComparing(Ability::id));
        return List.copyOf(result);
    }

    /** True when a mob has a persisted ability projection worth inspecting. */
    public static boolean hasAssignments(Mob mob) {
        if (mob == null) return false;
        if (!mob.getPersistentData().getString("wf_people_external_abilities").isBlank()
                || !mob.getPersistentData().getString("wf_people_character_abilities").isBlank()) return true;
        // A cast is an owned runtime task even if its assignment projection changes mid-cast.
        installBuiltins();
        for (Adapter adapter : ADAPTERS.values()) {
            if (!adapter.isAvailable()) continue;
            try { if (adapter.isBusy(mob)) return true; }
            catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Ability busy-state check failed for {0}: {1}",
                        adapter.modId(), failure.toString());
            }
        }
        return false;
    }

    static List<String> assignedIds(String primary, String canonicalFallback) {
        String raw = primary == null || primary.isBlank() ? canonicalFallback : primary;
        if (raw == null || raw.isBlank()) return List.of();
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String token : raw.split(",")) {
            String id = token.trim();
            if (id.matches("[a-z0-9_.-]+:[a-z0-9_./-]+")) ids.add(id);
            if (ids.size() >= 64) break;
        }
        return List.copyOf(ids);
    }


    private static final String ARMY_MEMBER_TAG = "wf_army_member";
    private static final String HEAL_CLAIM_TAG = "wf_people_heal_claim";
    private static final String HEAL_CLAIM_UNTIL_TAG = "wf_people_heal_claim_until";

    /**
     * Prefer an actively rotated wounded squadmate, but reserve each patient for one
     * healer at a time. Claims are short-lived so unloads/deaths cannot strand patients.
     */
    private static final String HEALER_ASSIGNED_PATIENT = "wf_people_assigned_heal_patient";

    /**
     * Player/AI command hook. A manual assignment is sticky until the patient recovers,
     * dies, leaves the squad, or the healer is explicitly reassigned.
     */
    private static final String HEAL_PATIENT_QUEUE = "wf_people_heal_patient_queue";
    private static final int MAX_QUEUED_PATIENTS = 8;
    private static final long UNLOADED_PATIENT_GRACE_TICKS = 1200L;
    private static final String HEAL_QUEUE_TIMESTAMPS = "wf_people_heal_queue_timestamps";
    private static final String HEAL_ACTIVE_SINCE = "wf_people_heal_active_since";
    private static final String HEAL_UNREACHABLE_PATIENT = "wf_people_heal_unreachable_patient";
    private static final String HEAL_UNREACHABLE_UNTIL = "wf_people_heal_unreachable_until";
    private static final String HEAL_APPROACH_LAST_DISTANCE = "wf_people_heal_last_distance";
    private static final String HEAL_APPROACH_STALL_CHECK = "wf_people_heal_stall_check";
    private static final String HEAL_APPROACH_STALL_COUNT = "wf_people_heal_stall_count";
    private static final int HEAL_APPROACH_STALL_LIMIT = 3;
    private static final long HEAL_UNREACHABLE_COOLDOWN = 200L;

    /**
     * Manual orders are queued, not overwritten. The active patient remains first;
     * additional right-click orders are processed in order, with UUID de-duplication.
     */
    public static boolean assignHealingPatient(Mob healer, LivingEntity patient) {
        if (healer == null || patient == null || healer.level().isClientSide
                || patient.level() != healer.level() || !patient.isAlive()
                || !healer.isAlliedTo(patient) || !sameArmySquad(healer, patient)
                || patient.getHealth() >= patient.getMaxHealth() * 0.80D) return false;
        var data = healer.getPersistentData();
        long now = healer.level().getGameTime();
        // A manual order may not steal a patient already being treated by another
        // living healer. Stale claims are reclaimed by availableHealingClaim().
        if (!availableHealingClaim(healer, patient, now)) return false;
        String patientId = patient.getUUID().toString();
        String active = data.getString(HEALER_ASSIGNED_PATIENT);
        if (patientId.equals(active)) return true;
        net.minecraft.nbt.ListTag queue = data.getList(HEAL_PATIENT_QUEUE, net.minecraft.nbt.Tag.TAG_STRING);
        for (int i = 0; i < queue.size(); i++) if (patientId.equals(queue.getString(i))) return true;
        if (queue.size() >= MAX_QUEUED_PATIENTS) return false;
        // Reserve the patient immediately, not only when this healer reaches the
        // head of its queue. Otherwise another healer can claim the queued patient.
        if (!claimHealingTarget(healer, patient, now)) return false;
        queue.add(net.minecraft.nbt.StringTag.valueOf(patientId));
        data.put(HEAL_PATIENT_QUEUE, queue);
        data.getCompound(HEAL_QUEUE_TIMESTAMPS).putLong(patientId, now);
        data.remove(HEAL_FOLLOW_TARGET);
        data.remove(HEAL_FOLLOW_REPATH);
        if (patientId.equals(data.getString(HEAL_UNREACHABLE_PATIENT))) {
            data.remove(HEAL_UNREACHABLE_PATIENT);
            data.remove(HEAL_UNREACHABLE_UNTIL);
        }
        return true;
    }

    public static void clearHealingPatientAssignment(Mob healer) {
        if (healer == null) return;
        var data = healer.getPersistentData();
        releaseOwnedHealingClaim(healer, data.getString(HEALER_ASSIGNED_PATIENT));
        net.minecraft.nbt.ListTag queue = data.getList(HEAL_PATIENT_QUEUE, net.minecraft.nbt.Tag.TAG_STRING);
        for (int i = 0; i < queue.size(); i++) releaseOwnedHealingClaim(healer, queue.getString(i));
        data.remove(HEALER_ASSIGNED_PATIENT);
        data.remove(HEAL_PATIENT_QUEUE);
        data.remove(HEAL_QUEUE_TIMESTAMPS);
        data.remove(HEAL_ACTIVE_SINCE);
    }

    private static void releaseOwnedHealingClaim(Mob healer, String patientId) {
        if (patientId == null || patientId.isBlank()
                || !(healer.level() instanceof net.minecraft.server.level.ServerLevel level)) return;
        try {
            var entity = level.getEntity(UUID.fromString(patientId));
            if (entity instanceof LivingEntity patient
                    && healer.getUUID().toString().equals(patient.getPersistentData().getString(HEAL_CLAIM_TAG))) {
                patient.getPersistentData().remove(HEAL_CLAIM_TAG);
                patient.getPersistentData().remove(HEAL_CLAIM_UNTIL_TAG);
            }
        } catch (IllegalArgumentException ignored) {
            // Invalid/stale UUIDs are discarded with the healer's queue.
        }
    }

    private static LivingEntity assignedHealingTarget(Mob healer, long now) {
        var data = healer.getPersistentData();
        String raw = data.getString(HEALER_ASSIGNED_PATIENT);
        net.minecraft.nbt.ListTag queue = data.getList(HEAL_PATIENT_QUEUE, net.minecraft.nbt.Tag.TAG_STRING);
        // Keep queued reservations alive while this healer is busy with an earlier
        // patient. Remove recovered, dead, unloaded or concurrently-owned entries.
        if (healer.level() instanceof net.minecraft.server.level.ServerLevel level) {
            for (int i = queue.size() - 1; i >= 0; i--) {
                String queuedId = queue.getString(i);
                LivingEntity queuedPatient = null;
                try {
                    var entity = level.getEntity(UUID.fromString(queuedId));
                    if (entity instanceof LivingEntity living) queuedPatient = living;
                } catch (IllegalArgumentException ignored) { }
                if (queuedPatient == null) {
                    // Entity lookup cannot distinguish an unloaded patient from a
                    // removed one. Keep the durable UUID briefly so chunk reload can
                    // restore the assignment; expire it only after a bounded grace.
                    long queuedSince = data.getCompound(HEAL_QUEUE_TIMESTAMPS).getLong(queuedId);
                    if (queuedSince <= 0L) {
                        data.getCompound(HEAL_QUEUE_TIMESTAMPS).putLong(queuedId, now);
                    } else if (now - queuedSince > UNLOADED_PATIENT_GRACE_TICKS) {
                        data.getCompound(HEAL_QUEUE_TIMESTAMPS).remove(queuedId);
                        queue.remove(i);
                    }
                    continue;
                }
                if (!queuedPatient.isAlive() || !sameArmySquad(healer, queuedPatient)
                        || queuedPatient.getHealth() >= queuedPatient.getMaxHealth() * 0.80D) {
                    releaseOwnedHealingClaim(healer, queuedId);
                    data.getCompound(HEAL_QUEUE_TIMESTAMPS).remove(queuedId);
                    queue.remove(i);
                } else {
                    // A different active healer temporarily owns the claim. Do not
                    // discard this queued order; retry after its lease expires.
                    claimHealingTarget(healer, queuedPatient, now);
                }
            }
            data.put(HEAL_PATIENT_QUEUE, queue);
        }
        while (raw.isBlank() && !queue.isEmpty()) {
            raw = queue.getString(0);
            queue.remove(0);
            data.put(HEAL_PATIENT_QUEUE, queue);
            long since = data.getCompound(HEAL_QUEUE_TIMESTAMPS).getLong(raw);
            data.putLong(HEAL_ACTIVE_SINCE, since > 0L ? since : now);
            data.getCompound(HEAL_QUEUE_TIMESTAMPS).remove(raw);
            data.putString(HEALER_ASSIGNED_PATIENT, raw);
        }
        if (raw.isBlank()) return null;
        try {
            var entity = healer.level() instanceof net.minecraft.server.level.ServerLevel level
                    ? level.getEntity(UUID.fromString(raw)) : null;
            if (entity == null) {
                long since = data.getLong(HEAL_ACTIVE_SINCE);
                if (since <= 0L) {
                    data.putLong(HEAL_ACTIVE_SINCE, now);
                    return null;
                }
                if (now - since <= UNLOADED_PATIENT_GRACE_TICKS) return null;
                data.remove(HEALER_ASSIGNED_PATIENT);
                data.remove(HEAL_ACTIVE_SINCE);
                data.put(HEAL_PATIENT_QUEUE, queue);
                return null;
            }
            if (!(entity instanceof LivingEntity patient) || !patient.isAlive()
                    || !sameArmySquad(healer, patient)) {
                releaseOwnedHealingClaim(healer, raw);
                data.remove(HEALER_ASSIGNED_PATIENT);
                data.remove(HEAL_ACTIVE_SINCE);
                data.put(HEAL_PATIENT_QUEUE, queue);
                return null;
            }
            if (patient.getHealth() >= patient.getMaxHealth() * 0.80D) {
                releaseOwnedHealingClaim(healer, raw);
                data.remove(HEALER_ASSIGNED_PATIENT);
                data.remove(HEAL_ACTIVE_SINCE);
                data.put(HEAL_PATIENT_QUEUE, queue);
                if (queue.isEmpty()) retainPatientAsFollowTarget(healer, patient);
                return null;
            }
            return claimHealingTarget(healer, patient, now) ? patient : null;
        } catch (IllegalArgumentException invalid) {
            clearHealingPatientAssignment(healer);
            return null;
        }
    }

    private static LivingEntity selectHealingTarget(Mob healer, double range) {
        String healerSquad = healer.getPersistentData().getCompound(ARMY_MEMBER_TAG).getString("squad");
        long now = healer.level().getGameTime();
        LivingEntity assigned = assignedHealingTarget(healer, now);
        if (assigned != null) return assigned;
        return healer.level().getEntitiesOfClass(LivingEntity.class,
                        healer.getBoundingBox().inflate(range), entity -> entity != healer && entity.isAlive() && healer.isAlliedTo(entity)
                                && entity.getHealth() < entity.getMaxHealth() * 0.80D)
                .stream()
                .filter(patient -> availableHealingClaim(healer, patient, now))
                .filter(patient -> healer.distanceTo(patient) <= range
                        || healingRouteSafe(healer, patient))
                .filter(patient -> !patient.getUUID().toString().equals(
                        healer.getPersistentData().getString(HEAL_UNREACHABLE_PATIENT))
                        || now >= healer.getPersistentData().getLong(HEAL_UNREACHABLE_UNTIL))
                .min(Comparator
                        .comparing((LivingEntity patient) -> {
                            var army = patient.getPersistentData().getCompound(ARMY_MEMBER_TAG);
                            boolean sameSquad = !healerSquad.isBlank()
                                    && healerSquad.equals(army.getString("squad"));
                            return !TacticalAbilityPolicy.prioritizeRotatedPatient(
                                    army.getBoolean("wounded_retreat_active"), sameSquad);
                        })
                        .thenComparingDouble(patient -> patient.getHealth()
                                / Math.max(1.0D, patient.getMaxHealth()))
                        .thenComparingDouble(healer::distanceToSqr))
                .map(patient -> claimHealingTarget(healer, patient, now) ? patient : null)
                .filter(Objects::nonNull)
                .orElse(null);
    }

    private static boolean healerStillOwnsPatient(Mob claimant, String patientId) {
        if (!claimant.isAlive()) return false;
        var data = claimant.getPersistentData();
        if (patientId.equals(data.getString(HEALER_ASSIGNED_PATIENT))) return true;
        net.minecraft.nbt.ListTag queue = data.getList(HEAL_PATIENT_QUEUE, net.minecraft.nbt.Tag.TAG_STRING);
        for (int i = 0; i < queue.size(); i++) {
            if (patientId.equals(queue.getString(i))) return true;
        }
        return false;
    }

    private static boolean availableHealingClaim(Mob healer, LivingEntity patient, long now) {
        var data = patient.getPersistentData();
        long until = data.getLong(HEAL_CLAIM_UNTIL_TAG);
        String raw = data.getString(HEAL_CLAIM_TAG);
        if (raw.isBlank() || until <= now || raw.equals(healer.getUUID().toString())) return true;
        try {
            if (!(patient.level() instanceof ServerLevel serverLevel)) return true;
            var claimant = serverLevel.getEntity(UUID.fromString(raw));
            // Unloaded claimant: keep its lease until expiry to avoid two healers
            // taking the same patient during a chunk boundary transition.
            if (claimant == null) return until <= now;
            // Dead or no-longer-assigned claimant: allow immediate handoff.
            return !(claimant instanceof Mob mob) || !healerStillOwnsPatient(mob, patient.getUUID().toString());
        } catch (IllegalArgumentException invalid) {
            return true;
        }
    }

    private static boolean claimHealingTarget(Mob healer, LivingEntity patient, long now) {
        if (!availableHealingClaim(healer, patient, now)) return false;
        var data = patient.getPersistentData();
        data.putString(HEAL_CLAIM_TAG, healer.getUUID().toString());
        data.putLong(HEAL_CLAIM_UNTIL_TAG, now + 40L);
        return true;
    }


    private static final String HEAL_APPROACH_PATIENT = "wf_people_healing_patient";
    private static final String HEAL_APPROACH_UNTIL = "wf_people_healing_until";
    private static final String HEAL_APPROACH_REPATH = "wf_people_healing_repath";
    private static final String HEAL_DEFENSIVE_REPOSITION = "wf_people_heal_defensive_reposition";
    private static final String HEAL_FOLLOW_TARGET = "wf_people_healing_follow_target";
    private static final String HEAL_FOLLOW_REPATH = "wf_people_healing_follow_repath";

    private static void retainPatientAsFollowTarget(Mob healer, LivingEntity patient) {
        var army = healer.getPersistentData().getCompound(ARMY_MEMBER_TAG);
        // A healer with a squad or a persisted direct order must resume that order.
        // Only an otherwise unassigned healer becomes the recovered patient's escort.
        if (!army.getString("squad").isBlank()
                || army.contains("direct_order", net.minecraft.nbt.Tag.TAG_COMPOUND)) return;
        healer.getPersistentData().putString(HEAL_FOLLOW_TARGET, patient.getUUID().toString());
        healer.getPersistentData().putLong(HEAL_FOLLOW_REPATH, 0L);
    }

    private static void tickPatientEscort(Mob healer) {
        var data = healer.getPersistentData();
        String raw = data.getString(HEAL_FOLLOW_TARGET);
        if (raw.isBlank()) return;
        if (!data.getCompound(ARMY_MEMBER_TAG).getString("squad").isBlank()
                || data.getCompound(ARMY_MEMBER_TAG).contains("direct_order", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            data.remove(HEAL_FOLLOW_TARGET);
            data.remove(HEAL_FOLLOW_REPATH);
            return;
        }
        try {
            var entity = healer.level() instanceof net.minecraft.server.level.ServerLevel level
                    ? level.getEntity(UUID.fromString(raw)) : null;
            if (!(entity instanceof LivingEntity patient) || !patient.isAlive()) {
                data.remove(HEAL_FOLLOW_TARGET);
                data.remove(HEAL_FOLLOW_REPATH);
                healer.getNavigation().stop();
                return;
            }
            long now = healer.level().getGameTime();
            if (now >= data.getLong(HEAL_FOLLOW_REPATH) || healer.getNavigation().isDone()) {
                data.putLong(HEAL_FOLLOW_REPATH, now + 10L);
                if (healer.distanceToSqr(patient) > 9.0D) healer.getNavigation().moveTo(patient, 0.9D);
                else healer.getNavigation().stop();
            }
        } catch (IllegalArgumentException invalid) {
            data.remove(HEAL_FOLLOW_TARGET);
            data.remove(HEAL_FOLLOW_REPATH);
        }
    }

    private static boolean sameArmySquad(Mob healer, LivingEntity patient) {
        var healerArmy = healer.getPersistentData().getCompound(ARMY_MEMBER_TAG);
        var patientArmy = patient.getPersistentData().getCompound(ARMY_MEMBER_TAG);
        String healerSquad = healerArmy.getString("squad");
        String patientSquad = patientArmy.getString("squad");
        if (!healerSquad.isBlank() && healerSquad.equals(patientSquad)) return true;
        // Manual medical orders may cross squad boundaries inside the same player's army.
        String healerOwner = healerArmy.getString("owner");
        String patientOwner = patientArmy.getString("owner");
        return !healerOwner.isBlank() && healerOwner.equals(patientOwner);
    }

    /**
     * A healer may approach only through a locally clear corridor. This is a bounded
     * segment query around the healer/patient, not a world-wide entity scan.
     */
    private static boolean healingRouteSafe(Mob healer, LivingEntity patient) {
        LivingEntity hostile = healer.getTarget();
        boolean engaged = hostile != null && hostile.isAlive() && healer.canAttack(hostile)
                && healer.distanceToSqr(hostile) <= 100.0D;
        if (engaged || !sameArmySquad(healer, patient)) return false;
        if (!hostileInHealingCorridor(healer, patient)) return true;
        // Let vanilla navigation find a path around the threat. A direct-line threat
        // is not a reason to abandon treatment when a reachable path exists.
        net.minecraft.world.level.pathfinder.Path path = healer.getNavigation().createPath(patient, 1);
        return TacticalAbilityPolicy.shouldUseHealingDetour(path != null && path.canReach(), engaged,
                sameArmySquad(healer, patient));
    }

    private static boolean hostileInHealingCorridor(Mob healer, LivingEntity patient) {
        double sx = healer.getX(), sz = healer.getZ();
        double dx = patient.getX() - sx, dz = patient.getZ() - sz;
        double lengthSq = dx * dx + dz * dz;
        if (!Double.isFinite(lengthSq) || lengthSq < 1.0E-6D) return false;
        net.minecraft.world.phys.AABB bounds = new net.minecraft.world.phys.AABB(
                Math.min(sx, patient.getX()), Math.min(healer.getY(), patient.getY()) - 2.0D,
                Math.min(sz, patient.getZ()), Math.max(sx, patient.getX()), 
                Math.max(healer.getY(), patient.getY()) + 3.0D, Math.max(sz, patient.getZ())).inflate(3.0D);
        return healer.level().getEntitiesOfClass(LivingEntity.class, bounds,
                entity -> entity != healer && entity != patient && entity.isAlive() && healer.canAttack(entity))
                .stream().anyMatch(enemy -> {
                    double t = ((enemy.getX() - sx) * dx + (enemy.getZ() - sz) * dz) / lengthSq;
                    if (t < 0.0D || t > 1.0D) return false;
                    double px = sx + t * dx, pz = sz + t * dz;
                    double ex = enemy.getX() - px, ez = enemy.getZ() - pz;
                    return ex * ex + ez * ez <= 9.0D;
                });
    }

    /** Pause the existing command movement only for a short, same-squad healing approach. */
    private static boolean approachHealingPatient(Mob healer, LivingEntity patient, double range) {
        if (!(healer.level() instanceof net.minecraft.server.level.ServerLevel)) return false;
        double distance = healer.distanceTo(patient);
        LivingEntity hostile = healer.getTarget();
        boolean threatened = hostile != null && hostile.isAlive() && healer.canAttack(hostile)
                && healer.distanceToSqr(hostile) <= 100.0D;
        boolean routeBlocked = hostileInHealingCorridor(healer, patient);
        boolean sameSquad = sameArmySquad(healer, patient);
        if (TacticalAbilityPolicy.shouldPauseHealingApproach(distance, range, sameSquad, threatened)) {
            // Keep the patient reservation and task, but stop exposing the healer.
            // The same assignment is reconsidered automatically when the threat clears.
            var data = healer.getPersistentData();
            data.putString(HEAL_APPROACH_PATIENT, patient.getUUID().toString());
            data.putLong(HEAL_APPROACH_UNTIL, healer.level().getGameTime() + 40L);
            claimHealingTarget(healer, patient, healer.level().getGameTime());
            if (!TacticalAbilityPolicy.shouldDisplaceHealer(
                    healer.distanceTo(hostile), sameSquad, hostile.isAlive(), healer.getNavigation() != null)) {
                healer.getNavigation().stop();
                return true;
            }
            repositionHealerAwayFromThreat(healer, hostile, data);
            return true;
        }
        net.minecraft.world.level.pathfinder.Path healingPath = null;
        if (routeBlocked && !threatened && sameSquad) {
            healingPath = healer.getNavigation().createPath(patient, 1);
        }
        boolean detourAvailable = healingPath != null && healingPath.canReach();
        if (!TacticalAbilityPolicy.shouldApproachHealingPatient(
                distance, range, sameSquad, threatened, routeBlocked && !detourAvailable)) return false;
        long now = healer.level().getGameTime();
        var data = healer.getPersistentData();
        String patientId = patient.getUUID().toString();
        boolean newPatient = !patientId.equals(data.getString(HEAL_APPROACH_PATIENT));
        if (newPatient) {
            data.putDouble(HEAL_APPROACH_LAST_DISTANCE, distance);
            data.putLong(HEAL_APPROACH_STALL_CHECK, now + 40L);
            data.putInt(HEAL_APPROACH_STALL_COUNT, 0);
        } else if (now >= data.getLong(HEAL_APPROACH_STALL_CHECK)) {
            double previousDistance = data.getDouble(HEAL_APPROACH_LAST_DISTANCE);
            int stalled = distance < previousDistance - 0.75D
                    ? 0 : data.getInt(HEAL_APPROACH_STALL_COUNT) + 1;
            data.putDouble(HEAL_APPROACH_LAST_DISTANCE, distance);
            data.putInt(HEAL_APPROACH_STALL_COUNT, stalled);
            data.putLong(HEAL_APPROACH_STALL_CHECK, now + 40L);
            if (stalled >= HEAL_APPROACH_STALL_LIMIT) {
                // Release this task so another healer can claim it. The current
                // healer temporarily avoids reselecting the same unreachable patient.
                releaseOwnedHealingClaim(healer, patientId);
                if (patientId.equals(data.getString(HEALER_ASSIGNED_PATIENT))) {
                    data.remove(HEALER_ASSIGNED_PATIENT);
                    data.remove(HEAL_ACTIVE_SINCE);
                }
                net.minecraft.nbt.ListTag queued = data.getList(HEAL_PATIENT_QUEUE, net.minecraft.nbt.Tag.TAG_STRING);
                for (int i = queued.size() - 1; i >= 0; i--) {
                    if (patientId.equals(queued.getString(i))) {
                        queued.remove(i);
                        data.getCompound(HEAL_QUEUE_TIMESTAMPS).remove(patientId);
                    }
                }
                data.put(HEAL_PATIENT_QUEUE, queued);
                data.putString(HEAL_UNREACHABLE_PATIENT, patientId);
                data.putLong(HEAL_UNREACHABLE_UNTIL, now + HEAL_UNREACHABLE_COOLDOWN);
                releaseHealingApproach(healer);
                return false;
            }
        }
        if (newPatient || now >= data.getLong(HEAL_APPROACH_REPATH)
                || healer.getNavigation().isDone()) {
            if (routeBlocked && detourAvailable) healer.getNavigation().moveTo(healingPath, 0.9D);
            else healer.getNavigation().moveTo(patient, 0.9D);
            data.putString(HEAL_APPROACH_PATIENT, patientId);
            data.putLong(HEAL_APPROACH_REPATH, now + 10L);
        }
        data.putLong(HEAL_APPROACH_UNTIL, now + 40L);
        claimHealingTarget(healer, patient, now);
        return true;
    }

    /**
     * Short emergency displacement from a nearby attacker. The medical claim is retained;
     * this is a local safety move, not a squad-wide retreat order.
     */
    private static void repositionHealerAwayFromThreat(Mob healer, LivingEntity hostile,
                                                        net.minecraft.nbt.CompoundTag data) {
        long now = healer.level().getGameTime();
        if (now < data.getLong(HEAL_DEFENSIVE_REPOSITION) && !healer.getNavigation().isDone()) return;
        double dx = healer.getX() - hostile.getX();
        double dz = healer.getZ() - hostile.getZ();
        double length = Math.sqrt(dx * dx + dz * dz);
        if (!Double.isFinite(length) || length < 1.0E-4D) {
            healer.getNavigation().stop();
            data.putLong(HEAL_DEFENSIVE_REPOSITION, now + 20L);
            return;
        }
        double retreatX = healer.getX() + dx / length * 3.5D;
        double retreatZ = healer.getZ() + dz / length * 3.5D;
        net.minecraft.world.level.pathfinder.Path escape =
                healer.getNavigation().createPath(retreatX, healer.getY(), retreatZ, 0);
        if (escape != null && escape.canReach()) healer.getNavigation().moveTo(escape, 1.05D);
        else healer.getNavigation().stop();
        data.putLong(HEAL_DEFENSIVE_REPOSITION, now + 20L);
    }

    private static void releaseHealingApproach(Mob healer) {
        var data = healer.getPersistentData();
        if (data.getString(HEAL_APPROACH_PATIENT).isBlank()) return;
        data.remove(HEAL_APPROACH_PATIENT);
        data.remove(HEAL_APPROACH_UNTIL);
        data.remove(HEAL_APPROACH_REPATH);
        data.remove(HEAL_DEFENSIVE_REPOSITION);
        data.remove(HEAL_APPROACH_LAST_DISTANCE);
        data.remove(HEAL_APPROACH_STALL_CHECK);
        data.remove(HEAL_APPROACH_STALL_COUNT);
        // Return only squad-assigned healers. The army controller resolves the
        // current canonical slot, so a formation change during treatment is safe.
        var army = data.getCompound(ARMY_MEMBER_TAG);
        if (!army.getString("squad").isBlank()) {
            data.putBoolean("healing_return_pending", true);
        }
        healer.getNavigation().stop();
    }

    private static void expireHealingApproach(Mob healer) {
        var data = healer.getPersistentData();
        String raw = data.getString(HEAL_APPROACH_PATIENT);
        if (raw.isBlank()) return;
        boolean expired = healer.level().getGameTime() >= data.getLong(HEAL_APPROACH_UNTIL);
        boolean unavailable = false;
        try {
            var entity = healer.level() instanceof net.minecraft.server.level.ServerLevel level
                    ? level.getEntity(UUID.fromString(raw)) : null;
            unavailable = !(entity instanceof LivingEntity patient) || !patient.isAlive()
                    || patient.getHealth() >= patient.getMaxHealth() * 0.80D;
        } catch (IllegalArgumentException invalid) { unavailable = true; }
        if (expired || unavailable) releaseHealingApproach(healer);
    }

    /** Call from the server-side living tick event. No work is done for ordinary mobs. */
    public static void tick(Mob mob) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive()) return;
        installBuiltins();
        expireHealingApproach(mob);
        tickPatientEscort(mob);
        String raw = mob.getPersistentData().getString("wf_people_external_abilities");
        // Canonical Character abilities are the durable source of truth. Older and newly
        // authored NPCs may only have this projection; accept it without requiring a
        // second, independently maintained assignment list.
        if (raw.isBlank()) raw = mob.getPersistentData().getString("wf_people_character_abilities");
        LivingEntity hostileTarget = mob.getTarget();
        // A restored cast may not have an ACTIVE_CASTS entry: adapter-owned state is authoritative.
        // Advance it before target/assignment checks so a cast can finish after its target dies,
        // moves out of range, or the NPC's assignment list changes during chunk reload.
        boolean activeCast = ACTIVE_CASTS.contains(mob.getUUID());
        for (Adapter adapter : ADAPTERS.values()) {
            if (!adapter.isAvailable() || !adapter.isBusy(mob)) continue;
            activeCast = true;
            try {
                if (adapter.tick(mob, hostileTarget, "")) {
                    if (adapter.isBusy(mob)) ACTIVE_CASTS.add(mob.getUUID());
                    else ACTIVE_CASTS.remove(mob.getUUID());
                    return;
                }
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Active external cast failed for {0}: {1}",
                        mob.getUUID(), failure.toString());
            }
            ACTIVE_CASTS.remove(mob.getUUID());
            return;
        }
        if (activeCast) ACTIVE_CASTS.remove(mob.getUUID());
        if (raw.isBlank()) return;

        String tacticalOrder = mob.getPersistentData().getString("wf_troops_tactical_order");
        for (String id : assignedIds(raw, null)) {
            String namespace = id.substring(0, id.indexOf(':'));
            Adapter adapter = ADAPTERS.get(namespace);
            if (adapter == null || !adapter.isAvailable()) continue;
            try {
                TacticalAbilityPolicy.Kind kind = adapter.tacticalKind(id);
                double range = Math.max(0.0D, adapter.effectiveRange(id));
                int nearbyEnemies = 0;
                int nearbyAllies = 0;
                for (LivingEntity nearby : mob.level().getEntitiesOfClass(LivingEntity.class,
                        mob.getBoundingBox().inflate(Math.max(12.0D, range)), entity -> entity != mob && entity.isAlive())) {
                    if (mob.isAlliedTo(nearby)) nearbyAllies++;
                    else if (mob.canAttack(nearby)) nearbyEnemies++;
                }

                LivingEntity actionTarget = switch (kind) {
                    case OFFENSIVE, CONTROL -> hostileTarget != null && hostileTarget.isAlive()
                            && hostileTarget.level() == mob.level() && mob.canAttack(hostileTarget)
                            && mob.hasLineOfSight(hostileTarget) ? hostileTarget : null;
                    case HEALING -> selectHealingTarget(mob, Math.min(40.0D, range + 6.0D));
                    case DEFENSIVE, SUPPORT -> mob;
                };
                double actionDistance = actionTarget == null ? Double.MAX_VALUE : mob.distanceTo(actionTarget);
                if (kind == TacticalAbilityPolicy.Kind.HEALING && actionTarget != null
                        && actionDistance > range && approachHealingPatient(mob, actionTarget, range)) return;
                if (kind == TacticalAbilityPolicy.Kind.HEALING
                        && (actionTarget == null || actionDistance <= range)) releaseHealingApproach(mob);
                boolean areaWouldHitAlly = adapter.isAreaAbility(id)
                        && mob.level().getEntitiesOfClass(LivingEntity.class,
                        mob.getBoundingBox().inflate(range), entity -> entity != mob && entity.isAlive()
                                && mob.isAlliedTo(entity)).size() > 0;
                TacticalAbilityPolicy.Context context = new TacticalAbilityPolicy.Context(
                        mob.getHealth() / Math.max(1.0D, mob.getMaxHealth()),
                        actionTarget == null ? 1.0D
                                : actionTarget.getHealth() / Math.max(1.0D, actionTarget.getMaxHealth()),
                        nearbyEnemies, nearbyAllies, actionDistance, range,
                        actionTarget != null, areaWouldHitAlly);
                // The MAQAN-authored doctrine is authoritative even when every optional
                // animation/spell provider is absent. Adapters only execute the chosen capability.
                if (!TacticalAbilityPolicy.shouldUse(kind, CombatDoctrine.role(mob),
                        context, tacticalOrder)) continue;
                if (adapter.tick(mob, actionTarget, id)) {
                    if (adapter.isBusy(mob)) ACTIVE_CASTS.add(mob.getUUID());
                    break;
                }
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "External ability {0} failed for mob {1}: {2}",
                        id, mob.getUUID(), failure.toString());
            }
        }
    }

    /** Restore adapter-owned cast state after the entity's persistent NBT has been loaded. */
    public static void onEntityLoad(Mob mob) {
        if (mob == null || mob.level().isClientSide) return;
        installBuiltins();
        for (Adapter adapter : ADAPTERS.values()) {
            if (!adapter.isAvailable()) continue;
            try {
                adapter.onEntityLoad(mob);
                if (adapter.isBusy(mob)) ACTIVE_CASTS.add(mob.getUUID());
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Ability adapter restore failed for {0}: {1}",
                        adapter.modId(), failure.toString());
            }
        }
    }

    public static void onEntityUnload(Mob mob) {
        if (mob == null) return;
        ACTIVE_CASTS.remove(mob.getUUID());
        for (Adapter adapter : ADAPTERS.values()) {
            try { adapter.onEntityUnload(mob); }
            catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Ability adapter cleanup failed for {0}: {1}",
                        adapter.modId(), failure.toString());
            }
        }
    }
}
