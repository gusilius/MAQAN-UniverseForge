package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TroopDefsExtensionProfileTest {
    private static Map<String, Object> profile() {
        Map<String, Object> profile = new LinkedHashMap<>();
        profile.put("id", "test_dragon");
        profile.put("name", "Test Dragon");
        profile.put("entity_type", "example:dragon");
        profile.put("role", "support");
        profile.put("staff_profession", "guard");
        profile.put("eligible_professions", List.of("guard"));
        profile.put("adapter", "example:dragon");
        profile.put("capabilities", List.of("flying", "rideable"));
        profile.put("capability_config", Map.of("flight_altitude", 64));
        profile.put("movement_mode", "FLIGHT_ONLY");
        profile.put("mod_attributes", Map.of("example:flight_speed", 1.75D));
        profile.put("ai_profile", Map.of("example:flight", Map.of("hover", true, "altitude", 48)));
        profile.put("visual_profile", Map.of("example:animation", "fly"));
        profile.put("adapter_config", Map.of("example:mode", "native"));
        return profile;
    }

    @Test
    void preservesNamespacedAddonFieldsAndNestedValues() {
        TroopDefs defs = new TroopDefs();
        defs.addEntityProduct(profile());

        Map<String, Object> extensions = defs.entityProductExtensions("test_dragon");
        Object flightSpeed = ((Map<?, ?>) extensions.get("mod_attributes")).get("example:flight_speed");
        assertInstanceOf(Number.class, flightSpeed);
        assertEquals(1.75D, ((Number) flightSpeed).doubleValue(), 0.0001D);
        assertTrue(extensions.get("ai_profile") instanceof Map<?, ?>);
        assertEquals("fly", ((Map<?, ?>) extensions.get("visual_profile")).get("example:animation"));
        assertEquals("native", ((Map<?, ?>) extensions.get("adapter_config")).get("example:mode"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) extensions.get("capabilities")).get("flying"));
        assertEquals(Boolean.TRUE, ((Map<?, ?>) extensions.get("capabilities")).get("rideable"));
        assertEquals(64, ((Map<?, ?>) extensions.get("capability_config")).get("flight_altitude"));
        assertEquals("FLIGHT_ONLY", extensions.get("movement_mode"));
    }

    @Test
    void acceptsNamespacedAttributeIdsWithRegistryPaths() {
        Map<String, Object> profile = profile();
        profile.put("mod_attributes", Map.of("example:dragon/flight-speed", 1.75D));
        TroopDefs defs = new TroopDefs();
        defs.addEntityProduct(profile);
        assertEquals(1.75D, ((Number) ((Map<?, ?>) defs.entityProductExtensions("test_dragon")
                .get("mod_attributes")).get("example:dragon/flight-speed")).doubleValue(), 0.0001D);
    }

    @Test
    void defaultsLegacyProfilesToAutomaticMovement() {
        Map<String, Object> profile = profile();
        profile.remove("movement_mode");
        TroopDefs defs = new TroopDefs();
        defs.addEntityProduct(profile);
        assertEquals("AUTO", defs.entityProductExtensions("test_dragon").get("movement_mode"));
    }

    @Test
    void rejectsUnknownMovementModes() {
        Map<String, Object> profile = profile();
        profile.put("movement_mode", "HOVER_WHENEVER");
        assertThrows(IllegalArgumentException.class, () -> new TroopDefs().addEntityProduct(profile));
    }

    @Test
    void rejectsUnknownCapabilityNames() {
        Map<String, Object> profile = profile();
        profile.put("capabilities", List.of("dragon_magic_unregistered"));
        assertThrows(IllegalArgumentException.class, () -> new TroopDefs().addEntityProduct(profile));
    }

    @Test
    void rejectsUnsupportedObjectValuesInsteadOfPersistingRuntimeObjects() {
        Map<String, Object> profile = profile();
        profile.put("adapter_config", Map.of("example:invalid", new Object()));
        assertThrows(IllegalArgumentException.class, () -> new TroopDefs().addEntityProduct(profile));
    }

    @Test
    void rejectsOverlyDeepAdapterPayloads() {
        Map<String, Object> nested = new LinkedHashMap<>();
        Map<String, Object> cursor = nested;
        for (int i = 0; i < 10; i++) {
            Map<String, Object> next = new LinkedHashMap<>();
            cursor.put("level", next);
            cursor = next;
        }
        Map<String, Object> profile = profile();
        profile.put("ai_profile", nested);
        assertThrows(IllegalArgumentException.class, () -> new TroopDefs().addEntityProduct(profile));
    }

    @Test
    void exposesEmptyExtensionsForLegacyProfiles() {
        Map<String, Object> profile = profile();
        profile.remove("mod_attributes");
        profile.remove("ai_profile");
        profile.remove("visual_profile");
        profile.remove("adapter_config");
        profile.remove("capabilities");
        profile.remove("capability_config");
        profile.remove("movement_mode");
        TroopDefs defs = new TroopDefs();
        defs.addEntityProduct(profile);
        Map<String, Object> extensions = defs.entityProductExtensions("test_dragon");
        assertEquals(Map.of(), extensions.get("mod_attributes"));
        assertEquals(Map.of(), extensions.get("ai_profile"));
        assertEquals(Map.of(), extensions.get("visual_profile"));
        assertEquals(Map.of(), extensions.get("adapter_config"));
        assertEquals(Map.of("auto", true), extensions.get("capabilities"));
        assertEquals(Map.of(), extensions.get("capability_config"));
        assertEquals("AUTO", extensions.get("movement_mode"));
    }
}
