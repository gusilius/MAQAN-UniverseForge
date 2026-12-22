package dev.worldforge.settle;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DefsReloadIdempotenceTest {
    private static final String BASE = """
            {"resources":{"wood":"Дерево"},"buildings":{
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
