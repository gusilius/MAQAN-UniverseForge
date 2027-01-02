package dev.worldforge.people;

import net.minecraft.world.entity.Mob;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Extensible ability metadata and mob-effect bridge. CharacterDevelopment remains the sole
 * owner of learned ability IDs; this catalog only describes them and delegates optional mod effects.
 */
public final class CharacterAbilityCatalog {
    public enum Category { COMBAT, DEFENSE, MOBILITY, LEADERSHIP, UTILITY, MAGIC, MODDED }

    @FunctionalInterface
    public interface MobExecutor {
        /** Must be idempotent: enabled=true applies/reconciles the effect, false removes it. */
        void apply(Mob mob, boolean enabled);
    }

    public record Definition(String id, String name, String description, Category category,
                             int requiredLevel, Map<String, Integer> requiredAttributes,
                             Map<String, Integer> requiredSkills, String effectSummary,
                             MobExecutor executor) {
        public Definition {
            if (id == null || !id.matches("[A-Za-z0-9_./:-]{1,128}"))
                throw new IllegalArgumentException("invalid ability id");
            name = Objects.requireNonNullElse(name, id);
            description = Objects.requireNonNullElse(description, "");
            category = Objects.requireNonNullElse(category, Category.UTILITY);
            requiredLevel = Math.max(1, Math.min(1000, requiredLevel));
            requiredAttributes = Collections.unmodifiableMap(new LinkedHashMap<>(
                    requiredAttributes == null ? Map.of() : requiredAttributes));
            requiredSkills = Collections.unmodifiableMap(new LinkedHashMap<>(
                    requiredSkills == null ? Map.of() : requiredSkills));
            effectSummary = Objects.requireNonNullElse(effectSummary, "");
        }
    }

    private static final Map<String, Definition> DEFINITIONS = new ConcurrentHashMap<>();
    private static final System.Logger LOGGER = System.getLogger(CharacterAbilityCatalog.class.getName());
    private CharacterAbilityCatalog() {}

    static {
        registerBuiltin(new Definition("power_strike", "Сильный удар", "Усиливает физическую атаку.",
                Category.COMBAT, 1, Map.of("martial", 4), Map.of("swordsmanship", 2), "Атака +1.5", null));
        registerBuiltin(new Definition("martial_mastery", "Мастер боя", "Развитое владение боевыми приёмами.",
                Category.COMBAT, 5, Map.of("martial", 10), Map.of("swordsmanship", 6), "Атака +1.5", null));
        registerBuiltin(new Definition("iron_skin", "Железная кожа", "Повышает стойкость к урону.",
                Category.DEFENSE, 2, Map.of("martial", 5), Map.of(), "Броня +2", null));
        registerBuiltin(new Definition("shield_training", "Мастер щита", "Улучшает защиту в строю.",
                Category.DEFENSE, 2, Map.of("martial", 5), Map.of(), "Броня +2", null));
        registerBuiltin(new Definition("swift", "Проворство", "Повышает скорость передвижения.",
                Category.MOBILITY, 2, Map.of(), Map.of(), "Скорость +0.05", null));
        registerBuiltin(new Definition("fleet_footed", "Быстрый шаг", "Повышает скорость передвижения.",
                Category.MOBILITY, 2, Map.of(), Map.of(), "Скорость +0.05", null));
        registerBuiltin(new Definition("vitality", "Живучесть", "Повышает максимальное здоровье.",
                Category.DEFENSE, 2, Map.of(), Map.of(), "Здоровье +4", null));
        registerBuiltin(new Definition("toughness", "Крепкое телосложение", "Повышает максимальное здоровье.",
                Category.DEFENSE, 2, Map.of(), Map.of(), "Здоровье +4", null));
    }

    private static void registerBuiltin(Definition definition) { DEFINITIONS.put(definition.id(), definition); }

    /** Called by addon mods during common setup. Re-registering an ID replaces its metadata/executor. */
    public static void register(Definition definition) {
        Objects.requireNonNull(definition, "definition");
        DEFINITIONS.put(definition.id(), definition);
    }

    public static Optional<Definition> find(String id) {
        return id == null ? Optional.empty() : Optional.ofNullable(DEFINITIONS.get(id));
    }

    public static List<Definition> snapshot() {
        dev.worldforge.people.mc.ExternalAbilityBridge.discover();
        return DEFINITIONS.values().stream().sorted(Comparator
                .comparing((Definition d) -> d.category().ordinal()).thenComparing(Definition::name)
                .thenComparing(Definition::id)).toList();
    }

    public static boolean canLearn(Character character, Definition definition) {
        if (character == null || definition == null
                || CharacterDevelopment.level(character) < definition.requiredLevel()) return false;
        for (Map.Entry<String, Integer> requirement : definition.requiredAttributes().entrySet())
            if (CharacterStats.value(character, requirement.getKey()) < requirement.getValue()) return false;
        for (Map.Entry<String, Integer> requirement : definition.requiredSkills().entrySet())
            if (CharacterStats.skillRank(character, requirement.getKey()) < requirement.getValue()) return false;
        return true;
    }

    /** Reconcile every registered mod executor, including removal of effects no longer learned. */
    public static void applyExecutors(Mob mob, Collection<String> learned) {
        if (mob == null || mob.level().isClientSide) return;
        Set<String> active = learned == null ? Set.of() : new HashSet<>(learned);
        for (Definition definition : DEFINITIONS.values()) {
            if (definition.executor() == null) continue;
            try {
                definition.executor().apply(mob, active.contains(definition.id()));
            } catch (RuntimeException failure) {
                // One incompatible addon must not prevent other abilities or vanilla attributes.
                LOGGER.log(System.Logger.Level.WARNING, "WorldForge ability executor failed for {0}: {1}",
                        definition.id(), failure.getMessage());
            }
        }
    }
}
