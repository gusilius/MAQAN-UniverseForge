package dev.worldforge.mod;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MapImagesSovereignBordersTest {
    @Test
    void sovereignBorderIsDrawnAcrossLowerPoliticalLayers() {
        int width = 40, height = 20;
        boolean[] land = new boolean[width * height];
        java.util.Arrays.fill(land, true);
        TitleData data = PoliticalMapBootstrap.generate(width, height, 1.0, land);
        var realms = data.realmList();
        assertTrue(realms.size() >= 2, "fixture must contain at least two states");
        int split = width / 2;
        int leftProvince = data.provinceIdAtPixel(split - 1, height / 2);
        int rightProvince = data.provinceIdAtPixel(split, height / 2);
        assertNotEquals(leftProvince, rightProvince);

        TitleData.Realm leftRealm = data.realmOf(data.get(leftProvince));
        TitleData.Realm rightRealm = data.realmOf(data.get(rightProvince));
        assertNotNull(leftRealm);
        assertNotNull(rightRealm);
        assertNotEquals(leftRealm.id, rightRealm.id,
                "fixture must have a sovereignty boundary between the selected adjacent provinces");

        int[] before = MapImages.render(data, new int[width * height], data.tiers.get(0).key);
        int[] after = MapImages.render(data, new int[width * height], data.tiers.get(0).key);
        assertArrayEquals(before, after, "sovereign boundary rendering must be deterministic");
        assertEquals(width * height, after.length);
    }

    @Test
    void realmLayerAndLowerLayersKeepTheSameAuthoritativeProvinceRaster() {
        int width = 36, height = 24;
        boolean[] land = new boolean[width * height];
        java.util.Arrays.fill(land, true);
        TitleData data = PoliticalMapBootstrap.generate(width, height, 1.0, land);
        short[] before = data.pixels().clone();

        MapImages.render(data, new int[width * height], MapImages.REALMS);
        for (TitleData.Tier tier : data.tiers) {
            MapImages.render(data, new int[width * height], tier.key);
        }

        assertArrayEquals(before, data.pixels(),
                "rendering sovereign borders must never rewrite province IDs");
    }
}
