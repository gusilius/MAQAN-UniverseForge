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
        Defs.Building stableBuilding = live.buildings.get("base_hut");

        for (int pass = 0; pass < 3; pass++) {
            live.replaceWith(rebuild());
            assertEquals(3, live.buildings.size(), "catalogue size must remain stable after reload " + pass);
            assertTrue(live.buildings.containsKey("base_hut"));
            assertTrue(live.buildings.containsKey("schem_workshop"));
            assertTrue(live.buildings.containsKey("my_watchtower"));
            assertEquals("Сторожевая башня", live.buildings.get("my_watchtower").name);
            assertSame(stableBuilding, live.buildings.get("base_hut"),
                    "the catalogue is replaced in place; consumers holding the Defs object remain valid");
        }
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
