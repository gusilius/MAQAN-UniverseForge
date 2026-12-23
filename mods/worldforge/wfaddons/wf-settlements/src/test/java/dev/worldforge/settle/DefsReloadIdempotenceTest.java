package dev.worldforge.settle;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DefsReloadIdempotenceTest {
    private static final String BASE = """
            {"resources":{"wood":"Дерево","food":"Еда"},"buildings":{
              "base_hut":{"name":"Хижина","blueprint":"minecraft:oak_planks","category":"housing"}
            }}
            """;
    private static final String SCHEMATIC = """
            {"buildings":{
              "schem_workshop":{"name":"Мастерская","blueprint":"schem:workshop","category":"schem"}
            }}
            """;
    private static final String CUSTOM = """
            {"buildings":{
              "my_watchtower":{"name":"Сторожевая башня","blueprint":"schem:watchtower","category":"military"}
            }}
            """;

    private static Defs rebuild() {
        Defs fresh = new Defs();
        for (String source : List.of(BASE, SCHEMATIC, CUSTOM)) fresh.add(source);
        return fresh;
    }

    @org.junit.jupiter.api.io.TempDir
    java.nio.file.Path temporaryDirectory;

    @Test
    void worldLocalFileRoundTripsAcrossRepeatedCatalogueRebuilds() throws Exception {
        java.nio.file.Path file = temporaryDirectory.resolve("worldforge/custom_buildings.json");
        String persisted = WorldBuildingStore.merge(file, "my_watchtower", java.util.Map.of(
                "name", "Сторожевая башня",
                "blueprint", "schem:watchtower",
                "category", "military"));
        WorldBuildingStore.writeAtomically(file, persisted);

        Defs live = rebuild();
        for (int pass = 0; pass < 3; pass++) {
            WorldBuildingStore.Snapshot loaded = WorldBuildingStore.load(List.of(BASE, SCHEMATIC), file);
            live.replaceWith(loaded.defs());
            assertEquals(3, live.buildings.size());
            assertEquals("Сторожевая башня", live.buildings.get("my_watchtower").name);
            assertEquals(3, loaded.raw().size());
        }
        assertFalse(java.nio.file.Files.exists(file.resolveSibling(file.getFileName() + ".tmp")));
    }

    @Test
    void malformedWorldFileCannotReplaceLiveDefinitionsOrBeOverwritten() throws Exception {
        java.nio.file.Path file = temporaryDirectory.resolve("worldforge/custom_buildings.json");
        java.nio.file.Files.createDirectories(file.getParent());
        String damaged = "{ broken json";
        java.nio.file.Files.writeString(file, damaged);
        Defs live = rebuild();

        assertThrows(RuntimeException.class, () -> WorldBuildingStore.load(List.of(BASE, SCHEMATIC), file));
        assertThrows(RuntimeException.class, () -> WorldBuildingStore.merge(file, "another_building",
                java.util.Map.of("name", "Another")));
        assertEquals(damaged, java.nio.file.Files.readString(file));
        assertTrue(live.buildings.containsKey("my_watchtower"));
        assertEquals(3, live.buildings.size());
    }

    @Test
    void reloadRejectsInvalidCustomDefinitionWithoutPublishingCandidate() throws Exception {
        java.nio.file.Path file = temporaryDirectory.resolve("worldforge/custom_buildings.json");
        String persisted = WorldBuildingStore.merge(file, "broken_house", java.util.Map.of(
                "name", "Broken house",
                "blueprint", "schem:missing",
                "category", "not_a_real_category"));
        WorldBuildingStore.writeAtomically(file, persisted);

        Defs live = rebuild();
        assertThrows(IllegalArgumentException.class,
                () -> WorldBuildingStore.load(List.of(BASE, SCHEMATIC), file));
        assertEquals(3, live.buildings.size());
        assertTrue(live.buildings.containsKey("my_watchtower"));
    }

    @Test
    void mergeRejectsInvalidIncomingIds() {
        assertThrows(IllegalArgumentException.class, () -> WorldBuildingStore.merge(
                temporaryDirectory.resolve("custom_buildings.json"), "../escape",
                java.util.Map.of("name", "Invalid")));
    }

    @Test
    void worldFileRejectsShadowingDatapackBuildingIds() throws Exception {
        java.nio.file.Path file = temporaryDirectory.resolve("worldforge/custom_buildings.json");
        String persisted = WorldBuildingStore.merge(file, "base_hut", java.util.Map.of(
                "name", "Shadow",
                "blueprint", "minecraft:stone",
                "category", "housing"));
        WorldBuildingStore.writeAtomically(file, persisted);

        assertThrows(IllegalArgumentException.class, () -> WorldBuildingStore.load(List.of(BASE), file));
    }

    @Test
    void repeatedReloadReplacesDerivedCatalogueWithoutDuplicates() {
        Defs live = rebuild();

        for (int pass = 0; pass < 3; pass++) {
            live.replaceWith(rebuild());
            assertEquals(3, live.buildings.size(), "catalogue size must remain stable after reload " + pass);
            assertTrue(live.buildings.containsKey("base_hut"));
            assertTrue(live.buildings.containsKey("schem_workshop"));
            assertTrue(live.buildings.containsKey("my_watchtower"));
            assertEquals("Сторожевая башня", live.buildings.get("my_watchtower").name);
        }
    }

    @Test
    void replacementRefreshesEveryDefinitionIndexAndDropsStaleEntries() {
        Defs live = new Defs();
        live.add("""
                {"resources":{"old_resource":"Old"},"prices":{"old_resource":2},
                 "comfort":{"old_resource":{"bonus":1,"rate":0.01}},
                 "food_kinds":["old_resource"],
                 "professions":{"old_job":{"name":"Old job"}},
                 "buildings":{"old_building":{"name":"Old","blueprint":"minecraft:stone","category":"other"}}}
                """);

        Defs fresh = new Defs();
        fresh.add("""
                {"resources":{"new_resource":"New"},"prices":{"new_resource":5},
                 "comfort":{"new_resource":{"bonus":4,"rate":0.02}},
                 "food_kinds":["new_resource"],
                 "professions":{"new_job":{"name":"New job"}},
                 "buildings":{"new_building":{"name":"New","blueprint":"minecraft:oak_planks","category":"housing"}}}
                """);

        live.replaceWith(fresh);

        assertFalse(live.buildings.containsKey("old_building"));
        assertTrue(live.buildings.containsKey("new_building"));
        assertFalse(live.resourceNames.containsKey("old_resource"));
        assertEquals("New", live.resourceNames.get("new_resource"));
        assertFalse(live.prices.containsKey("old_resource"));
        assertEquals(5.0, live.prices.get("new_resource"));
        assertFalse(live.comfort.containsKey("old_resource"));
        assertTrue(live.comfort.containsKey("new_resource"));
        assertFalse(live.foodKinds.contains("old_resource"));
        assertTrue(live.foodKinds.contains("new_resource"));
        assertFalse(live.professions.containsKey("old_job"));
        assertTrue(live.professions.containsKey("new_job"));
        assertTrue(live.professions.containsKey("laborer"));
        assertTrue(live.professions.containsKey("builder"));
    }

    @Test
    void removedCustomDefinitionDoesNotSurviveNextReload() {
        Defs live = rebuild();
        Defs fresh = new Defs();
        fresh.add(BASE);
        fresh.add(SCHEMATIC);

        live.replaceWith(fresh);

        assertEquals(2, live.buildings.size());
        assertFalse(live.buildings.containsKey("my_watchtower"));
        assertTrue(live.buildings.containsKey("schem_workshop"));
    }
}
