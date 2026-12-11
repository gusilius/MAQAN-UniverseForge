package dev.worldforge.mod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MapImagesTerrainReliefTest {
    @Test
    void terrainModeAddsReliefOnLandAndPreservesWaterPixels() {
        int width = 16;
        int height = 12;
        boolean[] land = new boolean[width * height];
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) land[z * width + x] = x < 6 || x > 9;
        }
        TitleData titles = PoliticalMapBootstrap.generate(width, height, 1.0, land);
        int[] terrain = new int[width * height];
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int value = x * 16;
                terrain[z * width + x] = 0xFF000000 | (value << 16) | (value << 8) | value;
            }
        }

        int[] rendered = MapImages.render(titles, terrain, MapImages.TERRAIN);
        assertEquals(terrain.length, rendered.length);
        assertNotEquals(terrain[2 * width + 2], rendered[2 * width + 2],
                "directional hillshade should add relief to a land gradient");
        assertEquals(terrain[2 * width + 7], rendered[2 * width + 7],
                "water pixels must retain their source color");
    }
}
