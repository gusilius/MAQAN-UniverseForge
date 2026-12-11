package dev.worldforge.mod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MapImagesTerrainReliefTest {
    @Test
    void terrainReliefPreservesBiomeAndRiverColorIdentity() {
        int width = 20;
        int height = 12;
        boolean[] land = new boolean[width * height];
        java.util.Arrays.fill(land, true);
        TitleData titles = PoliticalMapBootstrap.generate(width, height, 1.0, land);
        int[] terrain = new int[width * height];
        java.util.Arrays.fill(terrain, 0xFF397348); // forest green
        for (int z = 0; z < height; z++) terrain[z * width + 10] = 0xFF246EB8; // river blue

        int[] rendered = MapImages.render(titles, terrain, MapImages.TERRAIN);
        int forest = rendered[5 * width + 4];
        int river = rendered[5 * width + 10];
        assertTrue(((forest >> 8) & 255) > ((forest >> 16) & 255),
                "forest green must remain green after relief shading");
        assertTrue((river & 255) > ((river >> 8) & 255),
                "river blue must remain blue after relief shading");
    }

    @Test
    void terrainModeUsesCartographicReliefWithoutChangingWaterOrRasterSize() {
        int width = 24;
        int height = 18;
        boolean[] land = new boolean[width * height];
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) land[z * width + x] = x < 10 || x > 13;
        }
        TitleData titles = PoliticalMapBootstrap.generate(width, height, 1.0, land);
        int[] terrain = new int[width * height];
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int value = Math.min(255, x * 9 + z * 3);
                terrain[z * width + x] = 0xFF000000 | (value << 16) | (value << 8) | value;
            }
        }

        int[] rendered = MapImages.render(titles, terrain, MapImages.TERRAIN);
        assertEquals(width * height, rendered.length);
        assertNotEquals(terrain[5 * width + 5], rendered[5 * width + 5],
                "land should receive the parchment relief treatment");
        assertEquals(terrain[5 * width + 11], rendered[5 * width + 11],
                "water must remain the original terrain pixel");
    }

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
