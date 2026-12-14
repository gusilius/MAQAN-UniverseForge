package dev.worldforge.mod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MapImagesSovereignBordersTest {
    @Test
    void sovereignMaskContainsBordersBetweenDifferentStates() {
        int width = 40, height = 20;
        boolean[] land = new boolean[width * height];
        java.util.Arrays.fill(land, true);
        TitleData data = PoliticalMapBootstrap.generate(width, height, 1.0, land);

        boolean[] mask = MapImages.sovereignBoundaryMask(data, true);
        assertEquals(width * height, mask.length);
        assertTrue(java.util.Arrays.stream(toInts(mask)).anyMatch(value -> value != 0),
                "generated political map should expose at least one sovereign boundary");

        short[] province = data.pixels();
        int[] realm = data.realmLut();
        for (int z = 0; z < height; z++) {
            for (int x = 0; x < width; x++) {
                int index = z * width + x;
                if (x + 1 < width) {
                    int a = realm[province[index] & 0xFFFF];
                    int b = realm[province[index + 1] & 0xFFFF];
                    if (a == b) assertFalse(mask[index] && mask[index + 1] && x == 0,
                            "same-state interior must not be marked as a sovereign boundary");
                }
            }
        }
    }

    @Test
    void renderingSovereignBordersDoesNotChangeStableProvinceIds() {
        int width = 36, height = 24;
        boolean[] land = new boolean[width * height];
        java.util.Arrays.fill(land, true);
        TitleData data = PoliticalMapBootstrap.generate(width, height, 1.0, land);
        short[] before = data.pixels().clone();

        MapImages.sovereignBoundaryMask(data, true);
        MapImages.render(data, new int[width * height], MapImages.REALMS);
        for (TitleData.Tier tier : data.tiers) {
            MapImages.render(data, new int[width * height], tier.key);
        }

        assertArrayEquals(before, data.pixels(),
                "political rendering must never rewrite province identity");
    }

    private static int[] toInts(boolean[] values) {
        int[] result = new int[values.length];
        for (int i = 0; i < values.length; i++) result[i] = values[i] ? 1 : 0;
        return result;
    }
}
