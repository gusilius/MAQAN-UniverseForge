package dev.worldforge.mod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MarkersIdentityTest {
    @Test
    void markerIdentityCoordinatesAndVisualProfileSurviveSaveReload() {
        Markers original = new Markers();
        Markers.Marker marker = original.add("Northwatch", "castle", 1240, -860, 0xAABBCC);
        assertTrue(original.setVisualProfile(marker.id, "worldforge:castle"));

        Markers restored = Markers.fromJson(original.toJson());
        Markers.Marker loaded = restored.find(marker.id);

        assertNotNull(loaded);
        assertEquals(marker.id, loaded.id, "persisted identity must not be regenerated");
        assertEquals("Northwatch", loaded.name);
        assertEquals("castle", loaded.type);
        assertEquals(1240, loaded.x);
        assertEquals(-860, loaded.z);
        assertEquals("worldforge:castle", loaded.visualProfile);
    }

    @Test
    void providerSnapshotCannotReplaceAnAuthoredMarkerWithTheSameIdentity() {
        Markers markers = new Markers();
        Markers.Marker authored = markers.add("Capital", "capital", 10, 20, 0xFFFFFF);
        Markers.Marker provider = new Markers.Marker();
        provider.id = authored.id;
        provider.name = "Provider duplicate";
        provider.type = "capital";
        provider.x = 900;
        provider.z = 900;

        markers.addSnapshot(provider);

        assertEquals(1, markers.list().size());
        assertSame(authored, markers.find(authored.id));
        assertEquals(10, markers.find(authored.id).x);
        assertEquals(20, markers.find(authored.id).z);
    }

    @Test
    void duplicateNamesReceiveDistinctStableIds() {
        Markers markers = new Markers();
        Markers.Marker first = markers.add("Watchtower", "castle", 0, 0, 0xFFFFFF);
        Markers.Marker second = markers.add("Watchtower", "castle", 32, 48, 0xFFFFFF);

        assertNotEquals(first.id, second.id);
        Markers restored = Markers.fromJson(markers.toJson());
        assertNotNull(restored.find(first.id));
        assertNotNull(restored.find(second.id));
    }
}
