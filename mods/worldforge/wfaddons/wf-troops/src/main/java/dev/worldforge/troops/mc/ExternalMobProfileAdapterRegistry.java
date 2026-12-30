package dev.worldforge.troops.mc;

import dev.worldforge.troops.TroopDefs;
import net.minecraft.world.entity.Mob;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Optional addon SPI for applying mod-owned data to an existing physical Mob.
 *
 * MAQAN keeps ownership of the canonical profile, UUID, roster and orders. An addon
 * adapter may interpret mod_attributes/ai_profile/visual_profile/adapter_config using
 * its own public API. It must not replace the entity or silently discard native state.
 */
public final class ExternalMobProfileAdapterRegistry {
    public interface Adapter {
        /** Stable namespaced ID, e.g. "example:dragon". */
        String id();
        /** True only for entity classes this adapter can safely handle. */
        boolean supports(Mob mob);
        /** Apply only fields understood by this addon; leave unknown/native fields untouched. */
        void apply(Mob mob, TroopDefs.EntityProduct product, Map<String, Object> extensionData);
        /** Short diagnostics for the editor's confirmation message. */
        default String describe(Mob mob) { return "профиль адаптера применён"; }
    }

    private static final Map<String, Adapter> ADAPTERS = new ConcurrentHashMap<>();
    private static final System.Logger LOGGER =
            System.getLogger(ExternalMobProfileAdapterRegistry.class.getName());

    private ExternalMobProfileAdapterRegistry() {}

    public static void register(Adapter adapter) {
        Objects.requireNonNull(adapter, "adapter");
        if (adapter.id() == null || !adapter.id().matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
            throw new IllegalArgumentException("Mob profile adapter ID must be namespaced");
        ADAPTERS.put(adapter.id(), adapter);
    }

    public static void unregister(String id) {
        if (id != null && !id.isBlank()) ADAPTERS.remove(id);
    }

    public static List<String> availableAdapters(Mob mob) {
        if (mob == null) return List.of();
        List<String> ids = new ArrayList<>();
        for (Adapter adapter : ADAPTERS.values()) {
            try {
                if (adapter.supports(mob)) ids.add(adapter.id());
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.WARNING, "Mob adapter support check failed for {0}: {1}",
                        adapter.id(), failure.toString());
            }
        }
        ids.sort(Comparator.naturalOrder());
        return List.copyOf(ids);
    }

    /**
     * "external_mob" means automatic compatible adapters; a namespaced adapter ID
     * selects exactly one provider. Missing optional mods never break vanilla behavior.
     */
    public static String apply(Mob mob, TroopDefs.EntityProduct product, Map<String, Object> extensionData) {
        if (mob == null || product == null || mob.level().isClientSide) return "адаптер не запускался";
        String selected = product.adapter();
        if (selected == null || selected.isBlank() || selected.equals("none"))
            return "модовый адаптер не выбран; исходный AI сохранён";
        List<Adapter> candidates = new ArrayList<>();
        if (selected.equals("external_mob")) {
            for (Adapter adapter : ADAPTERS.values()) candidates.add(adapter);
        } else {
            Adapter adapter = ADAPTERS.get(selected);
            if (adapter == null) return "адаптер " + selected + " не установлен; настройки сохранены";
            candidates.add(adapter);
        }
        candidates.sort(Comparator.comparing(Adapter::id));
        int applied = 0;
        for (Adapter adapter : candidates) {
            try {
                if (!adapter.supports(mob)) continue;
                adapter.apply(mob, product, extensionData == null ? Map.of() : extensionData);
                applied++;
            } catch (RuntimeException failure) {
                LOGGER.log(System.Logger.Level.ERROR, "Mob profile adapter {0} failed for {1}: {2}",
                        adapter.id(), mob.getType(), failure.toString());
            }
        }
        if (applied == 0 && !selected.equals("external_mob"))
            return "адаптер " + selected + " не поддерживает этот тип; исходный AI сохранён";
        return applied == 0 ? "совместимый модовый адаптер не найден; исходный AI сохранён"
                : "модовых адаптеров применено: " + applied;
    }

    public static String status(Mob mob, String selected) {
        if (selected == null || selected.isBlank() || selected.equals("none"))
            return "модовый адаптер не выбран";
        if (!selected.equals("external_mob")) {
            Adapter adapter = ADAPTERS.get(selected);
            if (adapter == null) return "адаптер " + selected + " отсутствует; данные профиля сохранены";
            try {
                return adapter.supports(mob) ? "адаптер " + selected + " доступен"
                        : "адаптер " + selected + " не поддерживает этот тип";
            } catch (RuntimeException failure) {
                return "адаптер " + selected + " сообщил об ошибке проверки";
            }
        }
        List<String> compatible = availableAdapters(mob);
        return compatible.isEmpty() ? "дополнительные модовые адаптеры не установлены"
                : "совместимые адаптеры: " + String.join(", ", compatible);
    }
}
