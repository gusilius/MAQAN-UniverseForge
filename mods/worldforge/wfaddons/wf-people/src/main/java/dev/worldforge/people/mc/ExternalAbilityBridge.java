package dev.worldforge.people.mc;

import dev.worldforge.people.CharacterAbilityCatalog;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;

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

    /** Call from the server-side living tick event. No work is done for ordinary mobs. */
    public static void tick(Mob mob) {
        if (mob == null || mob.level().isClientSide || !mob.isAlive()) return;
        installBuiltins();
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
                    case HEALING -> mob.level().getEntitiesOfClass(LivingEntity.class,
                                    mob.getBoundingBox().inflate(range), entity -> entity.isAlive()
                                            && (entity == mob || mob.isAlliedTo(entity))
                                            && entity.getHealth() < entity.getMaxHealth() * 0.80D)
                            .stream().min(Comparator.comparingDouble(entity ->
                                    entity.getHealth() / Math.max(1.0D, entity.getMaxHealth())))
                            .orElse(null);
                    case DEFENSIVE, SUPPORT -> mob;
                };
                double actionDistance = actionTarget == null ? Double.MAX_VALUE : mob.distanceTo(actionTarget);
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
