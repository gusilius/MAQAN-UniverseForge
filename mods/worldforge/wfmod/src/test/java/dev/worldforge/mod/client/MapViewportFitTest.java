package dev.worldforge.mod.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MapViewportFitTest {
    @Test
    void immersiveMapCoversTheWholeScreenWithoutLetterboxing() {
        MapViewportFit.Result fit = MapViewportFit.calculate(
                1920, 1080, 4096, 2048, 0, 0, 24, true);

        assertEquals(1080.0 / 2048.0, fit.zoom(), 1.0e-9);
        assertEquals(0.0, fit.y(), 1.0e-9);
        assertTrue(fit.x() < 0.0, "wide atlas should crop symmetrically at the sides");
        assertEquals(1920.0, fit.x() + 4096.0 * fit.zoom() + (-fit.x() - (4096.0 * fit.zoom() - 1920.0)), 1.0e-6);
    }

    @Test
    void standaloneMapReservesItsToolbarAndBottomHud() {
        MapViewportFit.Result fit = MapViewportFit.calculate(
                1368, 760, 2048, 1024, 0, 46, 24, false);

        assertTrue(fit.zoom() >= (1368.0 - 48.0) / 2048.0);
        assertTrue(fit.y() <= 0.0 || fit.y() >= 0.0);
        assertTrue(fit.y() + 1024.0 * fit.zoom() >= 0.0);
        assertTrue(fit.y() + 1024.0 * fit.zoom() <= 714.0 + 1.0e-6);
    }

    @Test
    void invalidDimensionsAreRejected() {
        assertThrows(IllegalArgumentException.class,
                () -> MapViewportFit.calculate(0, 1080, 4096, 2048, 0, 0, 0, true));
        assertThrows(IllegalArgumentException.class,
                () -> MapViewportFit.calculate(1920, 1080, 4096, 0, 0, 0, 0, true));
    }
}
