package dev.worldforge.mod.client;

import com.mojang.blaze3d.platform.NativeImage;
import dev.worldforge.mod.MapImages;
import dev.worldforge.mod.MapSync;
import dev.worldforge.mod.TitleData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Текстура текущего режима карты: строится в фоне по копии данных, общая для экрана карты и миникарты. */
public final class MapTextures {
    public static final class Label {
        public final String text;
        public final double px, py, areaPx;

        Label(String text, double px, double py, double areaPx) { this.text = text; this.px = px; this.py = py; this.areaPx = areaPx; }
    }

    private static final class Result {
        int[] img;
        int w, h;
        TitleData titles;
        int[] lut;
        List<Label> labels;
    }

    public static ResourceLocation id;
    public static int w, h;
    public static TitleData titles;       // копия, согласованная с текстурой
    public static int[] lut;
    public static List<Label> labels = List.of();
    public static String mode = "";
    private static DynamicTexture tex;
    private static int builtRev = -1;
    private static volatile boolean building;
    private static volatile String requestedMode = "";
    private static int buildToken;
    private static int counter;

    private MapTextures() {}

    public static boolean ready() {
        return id != null && titles != null;
    }

    /** Запускает перестройку, если режим или данные изменились. */
    public static void ensure(String wantMode) {
        MapSync.State st = ClientState.state;
        if (st == null) {
            release();
            return;
        }
        requestedMode = wantMode;
        if (building || (builtRev == ClientState.revision && wantMode.equals(mode) && id != null)) return;
        building = true;
        final int token = ++buildToken;
        final int rev = ClientState.revision;
        final TitleData copy = st.titles.copy();
        final int tw = st.w, th = st.h;
        final long pixelCount = (long) tw * th;
        // The raster pipeline temporarily holds several int[] buffers (base, labels, output).
        // Cap the source image before allocation to avoid multi-hundred-megabyte spikes.
        final long maxPixels = 16L * 1024L * 1024L;
        if (tw <= 0 || th <= 0 || pixelCount > maxPixels) {
            building = false;
            return;
        }
        final int[] terrainSnapshot;
        int[] sourceTerrain = ClientState.terrain;
        if (sourceTerrain != null && sourceTerrain.length == (int) pixelCount) {
            terrainSnapshot = sourceTerrain.clone();
        } else {
            terrainSnapshot = new int[(int) pixelCount];
            java.util.Arrays.fill(terrainSnapshot, 0xFF1E2A3A);
        }
        CompletableFuture.supplyAsync(() -> {
            Result r = new Result();
            int[] base = terrainSnapshot;
            r.img = MapImages.render(copy, base, wantMode);
            r.w = tw;
            r.h = th;
            r.titles = copy;
            r.lut = MapImages.lutFor(copy, wantMode);
            r.labels = makeLabels(copy, wantMode);
            return r;
        }).whenComplete((r, err) -> Minecraft.getInstance().execute(() -> {
            if (token != buildToken) return;
            building = false;
            // A newer world snapshot, requested layer, or screen lifecycle may supersede this raster pass.
            if (err != null || r == null || ClientState.state == null
                    || rev != ClientState.revision || !wantMode.equals(requestedMode)) return;
            upload(r, rev, wantMode);
        }));
    }

    private static List<Label> makeLabels(TitleData d, String m) {
        List<Label> out = new ArrayList<>();
        if (MapImages.REALMS.equals(m) || MapImages.isDip(m)) {
            for (TitleData.Realm r : d.realmList()) {
                TitleData.Title top = null;
                for (String k : r.titleKeys) {
                    TitleData.Title t = d.byKey(k);
                    if (t != null && (top == null || t.tier > top.tier)) top = t;
                }
                if (top != null) out.add(new Label(r.name, top.capNx * d.w, top.capNy * d.h, r.areaBlocks / (d.bpp * d.bpp) * (r.overlord == null ? 3 : 1)));
            }
        } else if (MapImages.isProp(m)) {
            MapImages.PropInfo pi = MapImages.propInfo(d, m.substring(2));
            int valueCount = pi.vals.size() + 1;
            double[] sx = new double[valueCount], sy = new double[valueCount];
            int[] count = new int[valueCount];
            for (TitleData.Title title : d.allTitles()) {
                if (title.tier != 0 || title.id >= pi.lut.length) continue;
                int value = pi.lut[title.id];
                if (value <= 0 || value >= valueCount) continue;
                sx[value] += title.capNx * d.w;
                sy[value] += title.capNy * d.h;
                count[value]++;
            }

            // Find the nearest real barony to each property's centroid in one additional
            // pass. The previous value-by-value scan was O(values * titles), which became
            // expensive on large atlases with many distinct culture/faith/resource values.
            double[] centerX = new double[valueCount], centerY = new double[valueCount];
            double[] bestDistance = new double[valueCount];
            double[] bestX = new double[valueCount], bestY = new double[valueCount];
            java.util.Arrays.fill(bestDistance, Double.POSITIVE_INFINITY);
            for (int value = 1; value < valueCount; value++) {
                if (count[value] == 0) continue;
                centerX[value] = sx[value] / count[value];
                centerY[value] = sy[value] / count[value];
            }
            for (TitleData.Title title : d.allTitles()) {
                if (title.tier != 0 || title.id >= pi.lut.length) continue;
                int value = pi.lut[title.id];
                if (value <= 0 || value >= valueCount || count[value] == 0) continue;
                double px = title.capNx * d.w, py = title.capNy * d.h;
                double dx = px - centerX[value], dy = py - centerY[value];
                double distance = dx * dx + dy * dy;
                if (distance < bestDistance[value]) {
                    bestDistance[value] = distance;
                    bestX[value] = px;
                    bestY[value] = py;
                }
            }
            for (int value = 1; value < valueCount; value++) {
                if (count[value] == 0) continue;
                out.add(new Label(pi.vals.get(value - 1), bestX[value], bestY[value],
                        pi.area[value - 1] / (d.bpp * d.bpp) * 0.5));
            }
        } else {
            int ti = -1;
            for (TitleData.Tier t : d.tiers) if (t.key.equals(m)) ti = t.index;
            if (ti >= 1) {
                for (TitleData.Title t : d.allTitles()) {
                    if (t.tier == ti) out.add(new Label(t.name.replaceFirst("^(Баронство|Графство|Герцогство|Королевство|Империя) ", ""), t.capNx * d.w, t.capNy * d.h, t.areaBlocks / (d.bpp * d.bpp)));
                }
            }
        }
        out.sort(Comparator.comparingDouble((Label l) -> -l.areaPx));
        return out;
    }

    private static void upload(Result r, int rev, String m) {
        if (r == null || r.w <= 0 || r.h <= 0
                || (long) r.w * r.h > 16L * 1024L * 1024L
                || r.img == null || r.img.length != r.w * r.h
                || r.titles == null || !m.equals(requestedMode)
                || ClientState.state == null || rev != ClientState.revision) return;
        Minecraft mc = Minecraft.getInstance();
        NativeImage ni = new NativeImage(r.w, r.h, false);
        for (int z = 0; z < r.h; z++) {
            for (int x = 0; x < r.w; x++) {
                int a = r.img[z * r.w + x];
                ni.setPixelRGBA(x, z, (a & 0xFF00FF00) | ((a & 0xFF) << 16) | ((a >> 16) & 0xFF));
            }
        }
        DynamicTexture nt = new DynamicTexture(ni);
        ResourceLocation nid = ResourceLocation.fromNamespaceAndPath("worldforge", "map/" + (counter++));
        mc.getTextureManager().register(nid, nt);
        ResourceLocation old = id;
        id = nid;
        tex = nt;
        w = r.w;
        h = r.h;
        titles = r.titles;
        lut = r.lut;
        labels = r.labels;
        mode = m;
        builtRev = rev;
        if (old != null) mc.getTextureManager().release(old);
    }

    public static void release() {
        buildToken++;
        building = false;
        requestedMode = "";
        if (id != null) Minecraft.getInstance().getTextureManager().release(id);
        id = null;
        tex = null;
        titles = null;
        lut = null;
        labels = List.of();
        w = 0;
        h = 0;
        builtRev = -1;
        mode = "";
    }
}
