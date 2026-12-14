package dev.worldforge.mod.client;

import dev.worldforge.mod.MapImages;
import dev.worldforge.mod.TitleData;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.client.gui.overlay.IGuiOverlay;

/** Миникарта в углу экрана и баннер «Вы вошли в…» при смене королевства (как в Paradox). */
public final class MiniMap implements IGuiOverlay {
    private static final int SIZE = 96, SRC = 48;
    private int lastKingdom = -1;
    private String banner = "";
    private long bannerUntil;

    @Override
    public void render(ForgeGui gui, GuiGraphics g, float pt, int sw, int sh) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.options.hideGui || mc.screen != null || ClientState.state == null) return;
        MapTextures.ensure(ClientState.mode);
        if (!MapTextures.ready()) return;
        TitleData d = MapTextures.titles;
        int px = (int) Math.floor((mc.player.getX() - (ClientState.localWorldSnapshot ? ClientState.localWorldOriginX : 0.0)) / d.bpp + d.w / 2.0),
                pz = (int) Math.floor((mc.player.getZ() - (ClientState.localWorldSnapshot ? ClientState.localWorldOriginZ : 0.0)) / d.bpp + d.h / 2.0);
        trackBanner(g, d, px, pz, sw);
        if (!ClientState.minimap) return;
        drawMap(g,sw- SIZE - 8,8,px,pz,d);
    }

    /** Called by the shared MAQAN shell while the RTS workspace is active. Coordinates are screen-root coordinates. */
    public static void renderWorkspace(GuiGraphics g,int sw,int sh){
        Minecraft mc=Minecraft.getInstance();
        if(mc.player==null||mc.options.hideGui||ClientState.state==null||!ClientState.minimap)return;
        MapTextures.ensure(ClientState.mode);
        if(!MapTextures.ready())return;
        TitleData d=MapTextures.titles;
        int px=(int)Math.floor((mc.player.getX()-(ClientState.localWorldSnapshot?ClientState.localWorldOriginX:0.0))/d.bpp+d.w/2.0);
        int pz=(int)Math.floor((mc.player.getZ()-(ClientState.localWorldSnapshot?ClientState.localWorldOriginZ:0.0))/d.bpp+d.h/2.0);

        // The map viewport is measured inside the supplied 292x226 minimap
        // plate: 160x160 at +43,+34 in the 1368x760 human/faction composition.
        // Resolve the plate from the manifest, then apply the exact same transform
        // used by the frame; do not stretch the map to fill the decorative texture.
        float scale = Math.min(sw / 1368.0f, sh / 760.0f);
        float offsetX = (sw - 1368.0f * scale) * 0.5f;
        float offsetY = (sh - 760.0f * scale) * 0.5f;
        int[] frame = new int[]{Math.round(offsetX), Math.round(offsetY + 534 * scale),
                Math.round(292 * scale), Math.round(226 * scale)};
        try {
            Class<?> themes = Class.forName("dev.maqan.platform.client.ThemeManager");
            Object value = themes.getMethod("elementBounds",int.class,int.class,String.class)
                    .invoke(null,sw,sh,"mm");
            if(value instanceof int[] rect && rect.length==4 && rect[2]>0 && rect[3]>0) frame=rect;
        } catch (ReflectiveOperationException | LinkageError ignored) { }
        int mapSize = Math.max(1, Math.round(160 * scale));
        int x = frame[0] + Math.round(43 * scale);
        int y = frame[1] + Math.round(34 * scale);
        g.enableScissor(x, y, x + mapSize, y + mapSize);
        drawMap(g,x,y,mapSize,px,pz,d);
        g.disableScissor();
    }

    private static void drawMap(GuiGraphics g,int x,int y,int px,int pz,TitleData d){
        drawMap(g,x,y,SIZE,px,pz,d);
    }

    private static void drawMap(GuiGraphics g,int x,int y,int size,int px,int pz,TitleData d){
        // Keep the player exactly at the viewport center. At atlas edges, render
        // only the known intersection and leave the rest under fog instead of
        // pinning the source rectangle and letting the marker drift.
        g.fill(x,y,x+size,y+size,0xFF111B27);
        int sourceX=px-SRC/2, sourceZ=pz-SRC/2;
        int sx0=Math.max(0,sourceX), sz0=Math.max(0,sourceZ);
        int sx1=Math.min(d.w,sourceX+SRC), sz1=Math.min(d.h,sourceZ+SRC);
        if(sx1>sx0&&sz1>sz0){
            int dx=x+(sx0-sourceX)*size/SRC;
            int dy=y+(sz0-sourceZ)*size/SRC;
            int dw=Math.max(1,(sx1-sx0)*size/SRC);
            int dh=Math.max(1,(sz1-sz0)*size/SRC);
            g.blit(MapTextures.id,dx,dy,dw,dh,(float)sx0,(float)sz0,
                    sx1-sx0,sz1-sz0,MapTextures.w,MapTextures.h);
        }
        int cx=x+size/2,cy=y+size/2;
        g.fill(cx-3,cy-3,cx+4,cy+4,0xFFFFFFFF);
        g.fill(cx-1,cy-1,cx+2,cy+2,0xFFFF3B3B);
        TitleData.Title province=d.provinceAtPixelPublic(px,pz);
        if(province!=null)g.drawString(Minecraft.getInstance().font,province.name,
                x+size-Minecraft.getInstance().font.width(province.name),y+size+5,0xFFE8E2D0);
    }

    /** Political minimap for the RTS command console; the player stays centered. */
    public static void renderInto(GuiGraphics g,int x,int y,int w,int h){
        Minecraft mc=Minecraft.getInstance();
        if(mc.player==null||mc.level==null||ClientState.state==null||!ClientState.minimap)return;
        MapTextures.ensure(ClientState.mode);
        if(!MapTextures.ready())return;
        TitleData d=MapTextures.titles;
        int px=(int)Math.floor((mc.player.getX()-(ClientState.localWorldSnapshot?ClientState.localWorldOriginX:0.0))/d.bpp+d.w/2.0);
        int pz=(int)Math.floor((mc.player.getZ()-(ClientState.localWorldSnapshot?ClientState.localWorldOriginZ:0.0))/d.bpp+d.h/2.0);
        int side=Math.max(1,Math.min(w,h));
        int left=x+(w-side)/2,top=y+(h-side)/2;
        g.enableScissor(x,y,x+w,y+h);
        drawMap(g,left,top,side,px,pz,d);
        g.disableScissor();
        g.renderOutline(left,top,side,side,0xFF8A9AA7);
    }

    private void trackBanner(GuiGraphics g, TitleData d, int px, int pz, int sw) {
        Minecraft mc = Minecraft.getInstance();
        TitleData.Title p = d.provinceAtPixelPublic(px, pz);
        int kt = d.tiers.size() >= 4 ? 3 : d.tiers.size() - 1;
        TitleData.Title k = p == null ? null : d.ancestor(p, kt);
        int id = k == null ? 0 : k.id;
        if (id != lastKingdom) {
            if (lastKingdom != -1 && k != null) {
                banner = k.name;
                TitleData.Realm r = d.realmOf(p);
                if (r != null && !r.name.equals(k.name)) banner += "  ·  " + r.name;
                bannerUntil = System.currentTimeMillis() + 3500;
            }
            lastKingdom = id;
        }
        long left = bannerUntil - System.currentTimeMillis();
        if (left > 0 && !banner.isEmpty()) {
            int alpha = (int) Math.min(255, left * 255 / 700);
            if (alpha > 8) {
                int w = mc.font.width(banner) * 2;
                g.pose().pushPose();
                g.pose().translate(sw / 2f, 40f, 0f);
                g.pose().scale(2f, 2f, 1f);
                g.drawCenteredString(mc.font, banner, 0, 0, (alpha << 24) | 0xF4ECD2);
                g.pose().popPose();
            }
        }
    }
}
