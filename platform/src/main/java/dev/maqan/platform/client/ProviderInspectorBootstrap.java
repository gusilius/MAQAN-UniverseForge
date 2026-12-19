package dev.maqan.platform.client;

import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Supplies the shared MAQAN inspector with live, client-visible facts for
 * provider-owned selections without taking ownership of provider simulation data.
 * Domain state remains authoritative in WorldForge; this class reads only
 * synchronized entity accessors and the selection snapshot.
 */
public final class ProviderInspectorBootstrap {
    private static boolean registered;
    private static long cachedGameTime = Long.MIN_VALUE;
    private static long cachedSelectionRevision = Long.MIN_VALUE;
    private static List<WorkspaceRuntime.InspectorField> cachedFields = List.of();

    private ProviderInspectorBootstrap() { }

    public static synchronized void ensureRegistered() {
        if (registered) return;
        WorkspaceRuntime.registerInspector("wf_people", ProviderInspectorBootstrap::inspect);
        WorkspaceRuntime.registerInspector("wf_settle", ProviderInspectorBootstrap::inspect);
        WorkspaceRuntime.registerInspector("wf_settlements", ProviderInspectorBootstrap::inspect);
        WorkspaceRuntime.registerInspector("wf_troops", ProviderInspectorBootstrap::inspect);
        WorkspaceRuntime.registerInspector("wf_realms", ProviderInspectorBootstrap::inspect);
        // Army and Atlas publish provider-owned aggregate IDs; WorldForge registers
        // its richer province inspector from the map module itself.
        WorkspaceRuntime.registerInspector("wf_army", ProviderInspectorBootstrap::inspect);
        WorkspaceRuntime.registerInspector("maqan_galactic_navigator", ProviderInspectorBootstrap::inspect);
        registered = true;
    }

    private static List<WorkspaceRuntime.InspectorField> inspect(
            PlatformSelectionContext.Selection selection) {
        Minecraft minecraft = Minecraft.getInstance();
        long gameTime = minecraft.level == null ? Long.MIN_VALUE : minecraft.level.getGameTime();
        synchronized (ProviderInspectorBootstrap.class) {
            if (cachedSelectionRevision == selection.revision() && cachedGameTime == gameTime)
                return cachedFields;
            cachedFields = inspectUncached(selection);
            cachedSelectionRevision = selection.revision();
            cachedGameTime = gameTime;
            return cachedFields;
        }
    }

    private static List<WorkspaceRuntime.InspectorField> inspectUncached(
            PlatformSelectionContext.Selection selection) {
        List<WorkspaceRuntime.InspectorField> fields = new ArrayList<>();
        add(fields, "IDENTITY", "Provider", selection.providerId());
        add(fields, "IDENTITY", "Entity type", selection.entityType());
        add(fields, "IDENTITY", "Canonical ID", selection.entityId());
        add(fields, "CONTEXT", "World / dimension", selection.worldId());

        Entity entity = findSelectedEntity(selection);
        if (entity == null) {
            add(fields, "CONTEXT", "Details", selection.summary());
            return List.copyOf(fields);
        }

        add(fields, "IN-GAME BODY", "Physical UUID", entity.getUUID().toString());
        add(fields, "IN-GAME BODY", "Entity", entity.getType().toString());
        add(fields, "IN-GAME BODY", "Position", String.format(Locale.ROOT, "%.1f, %.1f, %.1f",
                entity.getX(), entity.getY(), entity.getZ()));
        if (entity instanceof LivingEntity living) {
            add(fields, "IN-GAME BODY", "Health", String.format(Locale.ROOT, "%.1f / %.1f",
                    living.getHealth(), living.getMaxHealth()));
        }

        addCanonicalCharacter(fields, entity);
        addAccessor(fields, entity, "Profession", "professionId");
        addAccessor(fields, entity, "Owner", "ownerId");
        addAccessor(fields, entity, "Colony", "syncedColonyId");
        addAccessor(fields, entity, "Work status", "statusLabel");
        addAccessor(fields, entity, "Work area", "workAreaLabel");
        addAccessor(fields, entity, "Unit", "unitId");
        addAccessor(fields, entity, "Squad", "syncedSquadId");
        addAccessor(fields, entity, "Morale", "moralePct");
        addAccessor(fields, entity, "Character morale", "canonicalCharacterMorale");
        add(fields, "SELECTION", "Context", selection.summary());
        return List.copyOf(fields);
    }

    private static Entity findSelectedEntity(PlatformSelectionContext.Selection selection) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.level == null) return null;
        String dimension = minecraft.level.dimension().location().toString();
        if (!selection.worldId().isBlank() && !selection.worldId().equals(dimension)) return null;

        // Character UUIDs intentionally differ from physical body UUIDs. Resolve both
        // physical and canonical identities from the client entity snapshot.
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (selection.entityId().equals(entity.getUUID().toString())
                    || selection.entityId().equals(readString(entity, "characterId"))
                    || selection.entityId().equals(readString(entity, "syncedCharacterId"))) {
                return entity;
            }
        }
        return null;
    }

    private static String readString(Entity entity, String methodName) {
        Object value = invoke(entity, methodName);
        return value instanceof String text ? text : "";
    }

    private static void addAccessor(List<WorkspaceRuntime.InspectorField> fields,
                                    Entity entity, String label, String methodName) {
        Object value = invoke(entity, methodName);
        if (value == null) return;
        String text = String.valueOf(value);
        if (!text.isBlank() && !"0".equals(text)) add(fields, "PROVIDER DATA", label, text);
    }

    private static void addCanonicalCharacter(List<WorkspaceRuntime.InspectorField> fields, Entity entity) {
        // Different providers expose the same global identity through their established public API.
        Object value = invoke(entity, "globalCharacterId");
        if (value == null) value = invoke(entity, "syncedCharacterId");
        if (value == null) value = invoke(entity, "characterId");
        if (value instanceof String id && !id.isBlank())
            add(fields, "IDENTITY", "Canonical Character", id);
    }

    private static Object invoke(Entity entity, String methodName) {
        try {
            Method method = entity.getClass().getMethod(methodName);
            return method.invoke(entity);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    private static void add(List<WorkspaceRuntime.InspectorField> fields,
                            String section, String label, String value) {
        if (value == null || value.isBlank()) return;
        fields.add(new WorkspaceRuntime.InspectorField(section, label, value));
    }
}
