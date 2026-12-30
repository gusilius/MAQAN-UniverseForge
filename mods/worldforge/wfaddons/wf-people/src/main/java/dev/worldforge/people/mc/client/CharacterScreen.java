package dev.worldforge.people.mc.client;

import dev.worldforge.mod.TitleData;
import dev.worldforge.mod.client.WFUi;
import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterActions;
import dev.worldforge.people.CharacterInventory;
import dev.worldforge.people.CharacterDevelopment;
import dev.worldforge.people.CharacterRegistry;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.CharacterStats;
import dev.worldforge.people.PopulationSimulation;
import dev.worldforge.people.Role;
import dev.worldforge.people.RoleDefs;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Окно персонажа в духе карточки правителя CK3 / EU4, в общем оформлении WFUi. Только рисование по чистым данным
 * ({@link CharacterRegistry}, {@link RoleDefs}, {@link TitleData}): шапка (имя, дом, титулы, должности, возраст, статус),
 * слева семейное древо (клик по карточке переносит фокус), в центре характеристики, черты, отношение, должности и совет,
 * справа действия с причиной отказа при наведении. Команды уходят строками через {@code cmd}.
 * Репутация подключается необязательно через {@link Opinion}, поэтому wf-people не зависит от wf-reputation.
 */
public class CharacterScreen extends Screen {
    /** Отношение игрока к персонажу, -100..100. Реализуется снаружи поверх ReputationStore; null - нет данных. */
    public interface Opinion { int of(String characterId); }

    private static final int W0 = 760, H0 = 450, CARD_H = 22;
    private static final int[] TIER_COLORS = {0xFF8A8D96, 0xFF6FA86F, 0xFF4AA8FF, 0xFFB06FE0, 0xFFF0C85A, 0xFFE08A3A, 0xFFE04A4A};

    private final CharacterRegistry reg;
    private final RoleDefs defs;
    private final TitleData td;
    private final String actorId;
    private final int year;
    private final Opinion opinion;
    private final Consumer<String> cmd;
    private String focus;
    private boolean embeddedInMaqan;
    private final List<String> history = new ArrayList<>();
    private boolean appointOpen;
    private int famScroll;
    private int famContentH;
    private int famViewH;
    private int famX;
    private int rosterOffset;
    private int rosterCacheOffset = Integer.MIN_VALUE;
    private int rosterCacheFilter = -1;
    private int rosterCachePageSize = -1;
    private long rosterCacheRevision = Long.MIN_VALUE;
    private List<String> rosterCache = List.of();
    /** Character references are valid only while their frame/input lease remains open. */
    private final Map<String, CharacterAccessService.Lease> accessLeases = new HashMap<>();
    private int inventoryScroll;
    private boolean inventoryOpen;
    private String inventoryCacheId = "";
    private List<CharacterInventory.Item> inventoryCache = List.of();
    private java.util.Map<String, CharacterInventory.Item> equipmentCache = java.util.Map.of();
    private int inventoryRefreshTicks;
    /** 0 roster, 1 dossier, 2 actions/inventory when the viewport is too narrow for three columns. */
    private LivingEntity modelPreview;
    private String modelPreviewType = "";
    private int compactTab;
    private int rosterFilter; // 0 all, 1 living, 2 deceased

    private static final class Hit {
        final int x, y, w, h;
        final String kind, a, b;

        Hit(int x, int y, int w, int h, String kind, String a, String b) { this.x = x; this.y = y; this.w = w; this.h = h; this.kind = kind; this.a = a; this.b = b; }
    }

    private final List<Hit> hits = new ArrayList<>();

    public CharacterScreen(CharacterRegistry reg, RoleDefs defs, TitleData td, String actorId, String focusId, int year, Opinion opinion, Consumer<String> cmd) {
        super(Component.literal("Персонаж"));
        this.reg = reg;
        this.defs = defs;
        this.td = td;
        this.actorId = actorId == null ? "" : actorId;
        this.focus = focusId;
        this.year = year;
        this.opinion = opinion;
        this.cmd = cmd;
    }

    @Override
    public boolean isPauseScreen() { return false; }

    // ------------------------------------------------------------------ данные

    private String placeName(String place) {
        try {
            if (place.startsWith("realm:") && td != null && td.realms.get(place.substring(6)) != null) return td.realms.get(place.substring(6)).name;
            if (place.startsWith("title:") && td != null) { TitleData.Title t = td.get(Integer.parseInt(place.substring(6))); if (t != null) return t.name; }
        } catch (RuntimeException ignored) { }
        return place.substring(place.indexOf(':') + 1);
    }

    private String tierName(int tier) { return td != null && tier >= 0 && tier < td.tiers.size() ? td.tiers.get(tier).name : "Титул"; }

    private static int houseRgb(String house) {
        if (house == null || house.isEmpty()) return 0x5A5C66;
        int h = 0x811C9DC5;
        for (char c : house.toCharArray()) h = (h ^ c) * 16777619;
        h ^= h >>> 15; h *= 0x2C1B3C6D; h ^= h >>> 12;
        int r = 70 + (h & 0x7F), g = 70 + ((h >>> 8) & 0x7F), b = 70 + ((h >>> 16) & 0x7F);
        int hi = Math.max(r, Math.max(g, b)), lo = Math.min(r, Math.min(g, b));
        if (hi - lo < 50) { if (hi == r) r = Math.min(230, r + 60); else if (hi == g) g = Math.min(230, g + 60); else b = Math.min(230, b + 60); }
        return (r << 16) | (g << 8) | b;
    }

    private static String initials(String name) {
        StringBuilder sb = new StringBuilder();
        for (String p : name.split("\\s+")) if (!p.isEmpty() && sb.length() < 2) sb.append(java.lang.Character.toUpperCase(p.charAt(0)));
        return sb.toString();
    }

    private static String sub(String s, int n) { return s.length() <= n ? s : s.substring(0, Math.max(0, n - 1)) + "."; }

    private static String standing(int v) {
        return v >= 75 ? "Преданный" : v >= 40 ? "Друг" : v >= 10 ? "Дружелюбный" : v > -10 ? "Нейтральный" : v > -40 ? "Недоволен" : v > -75 ? "Враг" : "Заклятый враг";
    }

    private Character ch(String id) {
        if (id == null || id.isEmpty()) return null;
        CharacterAccessService.Lease existing = accessLeases.get(id);
        if (existing != null) return existing.get();
        CharacterAccessService.Lease lease = reg.acquire(id);
        if (lease == null) return null;
        accessLeases.put(id, lease);
        return lease.get();
    }

    private void closeAccessLeases() {
        for (CharacterAccessService.Lease lease : accessLeases.values()) lease.close();
        accessLeases.clear();
    }

    private List<Character> siblings(Character c) {
        // Use the canonical indexed kinship projection; never scan/materialize the whole population while rendering a dossier.
        List<Character> out = new ArrayList<>();
        for (Character candidate : reg.kinCandidates(c)) {
            if (candidate == null || candidate == c) continue;
            boolean sameF = !c.father.isEmpty() && c.father.equals(candidate.father);
            boolean sameM = !c.mother.isEmpty() && c.mother.equals(candidate.mother);
            if (sameF || sameM) out.add(candidate);
        }
        out.sort(java.util.Comparator.comparingInt((Character o) -> o.birthYear).thenComparing(o -> o.id));
        return out;
    }

    private List<Character> kids(Character c) {
        List<Character> out = new ArrayList<>();
        for (String k : c.children) { Character o = ch(k); if (o != null) out.add(o); }
        out.sort(java.util.Comparator.comparingInt((Character o) -> o.birthYear));
        return out;
    }

    private void addIf(List<Character> l, Character c) { if (c != null && !l.contains(c)) l.add(c); }

    // ------------------------------------------------------------------ рисование

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        closeAccessLeases();
        try {
            renderFrame(g, mx, my, pt);
        } finally {
            closeAccessLeases();
        }
    }

    /** All Character references used by this frame are pinned until drawing completes. */
    private void renderFrame(GuiGraphics g, int mx, int my, float pt) {
        WFUi.beginInterfaceFrame("wf_people",W0,H0);
        hits.clear();
        Character c = ch(focus);
        if (c != null && c.globalId != null && !c.globalId.isBlank())
            ClientProfileCache.requestGlobal(c.globalId);
        publishWorkspaceSelection(c);
        int W = Math.max(1,Math.min(W0,width-8)), H = Math.max(1,Math.min(H0,height-8));
        int x = Math.max(0,(width-W)/2), y = Math.max(0,(height-H)/2);
        int[] root = WFUi.interfaceElementBounds("wf_people", "root", width, height,
                new int[]{x, y, W, H});
        float scale = Math.max(0.001F, Math.min(root[2] / (float) W, root[3] / (float) H));
        double offsetX = root[0] - x * (double) scale, offsetY = root[1] - y * (double) scale;
        mx = (int) Math.round((mx - offsetX) / scale);
        my = (int) Math.round((my - offsetY) / scale);
        g.pose().pushPose();
        g.pose().translate(offsetX, offsetY, 0.0D);
        g.pose().scale(scale, scale, 1.0F);
        boolean compact = W < 690 || H < 330;
        WFUi.panel(g, font, x, y, W, H, c == null ? "Персонаж" : "Персонаж  ·  " + c.name, "root_panel");
        // кнопки окна
        int bx = x + W - 22;
        boolean hc = WFUi.over(mx, my, bx, y + 4, 14, 12);
        WFUi.button(g, font, bx, y + 4, 14, 12, "x", true, false, hc);
        hits.add(new Hit(bx, y + 4, 14, 12, "close", null, null));
        if (!history.isEmpty()) {
            boolean hb = WFUi.over(mx, my, bx - 52, y + 4, 48, 12);
            WFUi.button(g, font, bx - 52, y + 4, 48, 12, "< назад", true, false, hb);
            hits.add(new Hit(bx - 52, y + 4, 48, 12, "back", null, null));
        }
        int invX=bx-126;
        boolean hi=WFUi.over(mx,my,invX,y+4,68,12);
        WFUi.button(g,font,invX,y+4,68,12,inventoryOpen?"ДАННЫЕ":"ИНВЕНТАРЬ",true,false,hi);
        hits.add(new Hit(invX,y+4,68,12,"inventory-toggle",null,null));
        // The dossier remains read-only/informational; configuration is a separate workflow.
        boolean canOpenEditor = c != null && c.globalId != null && !c.globalId.isBlank()
                && Minecraft.getInstance().player != null
                && Minecraft.getInstance().player.hasPermissions(2);
        if (canOpenEditor) {
            int editorX = bx - 200;
            boolean editorHover = WFUi.over(mx, my, editorX, y + 4, 68, 12);
            WFUi.button(g, font, editorX, y + 4, 68, 12, "РЕДАКТОР", true, false, editorHover);
            hits.add(new Hit(editorX, y + 4, 68, 12, "open-profile-editor", null, null));
        }
        if (c == null) {
            g.drawString(font, "Нет такого персонажа: " + focus, x + 12, y + 30, WFUi.BAD);
            WFUi.renderEditor(g,font,"wf_people",W0,H0);
            g.pose().popPose();
            return;
        }

        List<String> tip = new ArrayList<>();
        int bodyX=x+6, bodyW=W-12;
        if(compact){
            int tabY=y+22, tabW=Math.max(1,(bodyW-6)/3);
            String[] tabs={"ПЕРСОНАЖИ","ДОСЬЕ",inventoryOpen?"ВЕЩИ":"ДЕЙСТВИЯ"};
            for(int i=0;i<3;i++){
                int tx=bodyX+i*(tabW+3);boolean active=compactTab==i;
                WFUi.button(g,font,tx,tabY,tabW,14,tabs[i],true,active,WFUi.over(mx,my,tx,tabY,tabW,14));
                hits.add(new Hit(tx,tabY,tabW,14,"compact-tab",Integer.toString(i),null));
            }
            int contentY=tabY+17, contentH=Math.max(1,y+H-7-contentY);
            if(compactTab==0)roster(g,c,bodyX,contentY,bodyW,contentH,mx,my);
            else if(compactTab==1)centre(g,c,bodyX,contentY,bodyW,contentH,mx,my,tip);
            else if(inventoryOpen)inventory(g,c,bodyX,contentY,bodyW,contentH,mx,my);
            else actions(g,c,bodyX,contentY,bodyW,contentH,mx,my,tip);
        } else {
            int y0=y+22;
            header(g,c,bodyX,y0,bodyW,mx,my);
            int ct=y0+80,colH=Math.max(1,y+H-8-ct);
            int lw=Math.max(170,Math.min(212,(int)(bodyW*.29)));
            int rw=Math.max(158,Math.min(190,(int)(bodyW*.25)));
            int cw=Math.max(1,bodyW-lw-rw-8);
            int lx=bodyX,cx=lx+lw+4,rx=cx+cw+4;
            roster(g,c,lx,ct,lw,colH,mx,my);
            centre(g,c,cx,ct,cw,colH,mx,my,tip);
            if(inventoryOpen)inventory(g,c,rx,ct,rw,colH,mx,my);else actions(g,c,rx,ct,rw,colH,mx,my,tip);
        }
        if (!tip.isEmpty()) WFUi.tooltip(g, font, width, height, mx, my, tip);
        WFUi.renderEditor(g,font,"wf_people",W0,H0);
        g.pose().popPose();

    }

    private void header(GuiGraphics g, Character c, int x, int y, int w, int mx, int my) {
        WFUi.bevel(g, x, y, w, 76, true);
        int rgb = houseRgb(c.house);
        Object profileValue = c.props.get("visual.model_profile");
        String modelProfile = profileValue instanceof String value ? value.trim() : "";
        boolean modelPortrait = !modelProfile.isBlank()
                && dev.worldforge.mod.client.WorldObjectModelPreview.renderProfile(
                g, modelProfile, x + 6, y + 6, 42, 52, "BUST", 0.0F, 1.0F, 0.0F);
        Object professionValue = c.props.get("profession");
        if (!modelPortrait && professionValue instanceof String profession && !profession.isBlank())
            modelPortrait = dev.worldforge.mod.client.WorldObjectModelPreview.renderByTag(
                    g, "profession", profession, x + 6, y + 6, 42, 52, "BUST", 0.0F);
        String entityType = c.props.get("npc.entity_type") instanceof String value ? value.trim()
                : c.props.get("visual.entity_type") instanceof String visualValue ? visualValue.trim() : "";
        boolean entityPortrait = false;
        if (!modelPortrait && !entityType.isBlank() && Minecraft.getInstance().level != null) {
            if (!entityType.equals(modelPreviewType)) {
                if (modelPreview != null) modelPreview.discard();
                modelPreview = null;
                modelPreviewType = entityType;
                try {
                    ResourceLocation key = ResourceLocation.tryParse(entityType);
                    var type = key == null ? null : ForgeRegistries.ENTITY_TYPES.getValue(key);
                    if (type != null) {
                        net.minecraft.world.entity.Entity created = type.create(Minecraft.getInstance().level);
                        if (created instanceof LivingEntity living) modelPreview = living;
                        else if (created != null) created.discard();
                    }
                } catch (RuntimeException ignored) { modelPreview = null; }
            }
            if (modelPreview != null) {
                try {
                    InventoryScreen.renderEntityInInventoryFollowsMouse(g, x + 27, y + 58, 23,
                            (float)(mx - (x + 27)), (float)(my - (y + 34)), modelPreview);
                    entityPortrait = true;
                } catch (RuntimeException ignored) { entityPortrait = false; }
            }
        }
        if (!modelPortrait && !entityPortrait)
            WFUi.portrait(g, font, x + 6, y + 6, 42, 52,
                    c.alive ? rgb : 0x4A4A50, initials(c.name));
        if (!entityType.isBlank()) {
            String modelLabel = font.plainSubstrByWidth(entityType, 150);
            g.drawString(font, modelLabel, x + 56, y + 59, 0xFF9FC7E8);
        }
        if (Minecraft.getInstance().player != null && Minecraft.getInstance().player.hasPermissions(2)) {
            int modelCount = dev.worldforge.people.mc.client.NpcModelCatalog.snapshot().size();
            if (modelCount > 0) {
                WFUi.button(g, font, x + w - 38, y + 56, 14, 12, "<", true, false,
                        WFUi.over(mx, my, x + w - 38, y + 56, 14, 12));
                WFUi.button(g, font, x + w - 22, y + 56, 14, 12, ">", true, false,
                        WFUi.over(mx, my, x + w - 22, y + 56, 14, 12));
                hits.add(new Hit(x + w - 38, y + 56, 14, 12, "visual-profile", "previous", null));
                hits.add(new Hit(x + w - 22, y + 56, 14, 12, "visual-profile", "next", null));
            }
        }
        if (!c.alive) g.drawString(font, "+", x + 24, y + 44, WFUi.TX);
        int tx = x + 56, right = x + w - 8;
        g.drawString(font, c.name, tx, y + 6, c.alive ? WFUi.GOLD : WFUi.OFF);
        // статус и возраст справа
        int age = CharacterStats.age(c, year);
        String ageS = age + " л.  " + (c.gender.equals("m") ? "муж." : "жен.");
        int sw = font.width(c.alive ? "ЖИВ" : "МЁРТВ") + 8;
        WFUi.badge(g, font, right - sw, y + 5, c.alive ? "ЖИВ" : "МЁРТВ", c.alive ? WFUi.GOOD : WFUi.BAD);
        g.drawString(font, ageS, right - sw - 8 - font.width(ageS), y + 6, WFUi.TX);
        // дом, культура
        int iy = y + 19;
        if (!c.house.isEmpty()) { WFUi.swatch(g, tx, iy, rgb); g.drawString(font, "Дом " + c.house, tx + 13, iy + 1, WFUi.TX); }
        else g.drawString(font, "Без дома", tx, iy + 1, WFUi.MUTED);
        String cul = c.culture.isEmpty() ? "" : "культура: " + c.culture;
        g.drawString(font, cul, tx + 13 + font.width("Дом " + c.house) + 14, iy + 1, WFUi.MUTED);
        g.drawString(font, "родился в " + c.birthYear, right - font.width("родился в " + c.birthYear), iy + 1, WFUi.MUTED);
        // роли
        int by = y + 32, bxx = tx;
        g.drawString(font, "Роли", bxx, by + 2, WFUi.MUTED);
        bxx += 30;
        if (c.posts.isEmpty()) g.drawString(font, "нет", bxx, by + 2, WFUi.OFF);
        for (Character.Post p : c.posts) {
            Role r = defs.get(p.role);
            String n = r == null ? p.role : r.name;
            int bw = font.width(n) + 8;
            if (bxx + bw > right) break;
            WFUi.badge(g, font, bxx, by, n, r != null && r.ruler ? WFUi.GOLD : r != null && r.noble ? WFUi.INFO : 0xFF8A8D96);
            bxx += bw + 3;
        }
        // титулы
        int ty = y + 47;
        g.drawString(font, "Титулы", tx, ty + 2, WFUi.MUTED);
        int px = tx + 46, startX = px, lines = 0, skipped = 0;
        for (String[] t : heldTitles(c)) {
            int tier = Integer.parseInt(t[0]);
            String tn = tierName(tier);
            int bw = font.width(tn) + 8, need = bw + 3 + font.width(t[1]) + 10;
            if (px + need > right) { if (++lines >= 2) { skipped++; continue; } px = startX; ty += 13; }
            if (lines >= 2) { skipped++; continue; }
            WFUi.badge(g, font, px, ty, tn, TIER_COLORS[Math.max(0, Math.min(TIER_COLORS.length - 1, tier))]);
            g.drawString(font, t[1], px + bw + 3, ty + 2, WFUi.TX);
            px += need;
        }
        if (skipped > 0) g.drawString(font, "+" + skipped, Math.min(px, right - 14), ty + 2, WFUi.MUTED);
        if (heldTitles(c).isEmpty()) g.drawString(font, "нет", px, ty + 2, WFUi.OFF);
    }

    /** {tier, name}: титулы государства (для правителя) и титулы, на которых стоит должность. Старшие первыми. */
    private List<String[]> heldTitles(Character c) {
        List<String[]> out = new ArrayList<>();
        for (Character.Post p : c.posts) {
            Role r = defs.get(p.role);
            try {
                if (p.place.startsWith("realm:") && r != null && r.ruler && td != null) {
                    TitleData.Realm realm = td.realms.get(p.place.substring(6));
                    if (realm != null) {
                        List<TitleData.Title> ts = new ArrayList<>();
                        for (String k : realm.titleKeys) { TitleData.Title t = td.byKey(k); if (t != null) ts.add(t); }
                        ts.sort(java.util.Comparator.comparingInt((TitleData.Title t) -> -t.tier).thenComparing(t -> t.name));
                        for (TitleData.Title t : ts) out.add(new String[]{String.valueOf(t.tier), t.name});
                    }
                } else if (p.place.startsWith("title:") && td != null) {
                    TitleData.Title t = td.get(Integer.parseInt(p.place.substring(6)));
                    if (t != null) out.add(new String[]{String.valueOf(t.tier), t.name});
                }
            } catch (RuntimeException ignored) { }
        }
        out.sort(java.util.Comparator.comparingInt((String[] a) -> -Integer.parseInt(a[0])));
        return out;
    }

    // ---- семья

    /** Virtualized world-population browser: only the visible ID page is hydrated. */
    private void roster(GuiGraphics g,Character selected,int x,int y,int w,int h,int mx,int my) {
        int total=reg.size(), pageSize=Math.max(1,(h-38)/25);
        int maxOffset=Math.max(0,total-pageSize);
        rosterOffset=Math.max(0,Math.min(maxOffset,rosterOffset));
        WFUi.panel(g,font,x,y,w,h,"Все персонажи · "+total);
        int filterX=x+w-66;String[] filters={"ВСЕ","ЖИВЫЕ","УМЕРШИЕ"};String filterLabel=filters[Math.max(0,Math.min(2,rosterFilter))];
        g.drawString(font,filterLabel,filterX,y+7,WFUi.INFO);
        hits.add(new Hit(filterX,y+3,60,13,"roster-filter",null,null));
        int vx=x+6,vy=y+22,vw=w-12;
        famViewH=Math.max(1,h-39);
        g.enableScissor(vx,vy,vx+vw,vy+famViewH);
        // Resolve at most eight compact ID pages only when the requested view changes.
        // Rendering subsequent frames reuses this bounded page and never rehydrates the population.
        if(rosterCacheOffset!=rosterOffset||rosterCacheFilter!=rosterFilter
                ||rosterCachePageSize!=pageSize||rosterCacheRevision!=reg.revision()){
            List<String> nextPage=new ArrayList<>(pageSize);
            int cursor=Math.max(0,total-1-rosterOffset), pages=0;
            while(cursor>=0 && nextPage.size()<pageSize && pages<8){
                int pageStart=Math.max(0,cursor-63);
                List<String> ids=reg.idPage(pageStart,cursor-pageStart+1);
                pages++;
                for(int i=ids.size()-1;i>=0 && nextPage.size()<pageSize;i--){
                    String personId=ids.get(i);
                    Character person=ch(personId);
                    if(person==null)continue;
                    if(rosterFilter==1&&!person.alive||rosterFilter==2&&person.alive)continue;
                    nextPage.add(personId);
                }
                cursor=pageStart-1;
            }
            rosterCache=List.copyOf(nextPage);
            rosterCacheOffset=rosterOffset;
            rosterCacheFilter=rosterFilter;
            rosterCachePageSize=pageSize;
            rosterCacheRevision=reg.revision();
        }
        int row=0;
        for(String personId:rosterCache){
            Character person=ch(personId);
            if(person==null)continue;
            int ry=vy+row++*25;
            boolean active=person.id.equals(focus),hover=WFUi.over(mx,my,vx,ry,vw,23);
            WFUi.bevel(g,vx,ry,vw,23,active);
            if(hover&&!active)g.fill(vx+2,ry+2,vx+vw-2,ry+21,WFUi.HOVER);
            int tint=person.alive?houseRgb(person.house):0x55555B;
            g.fill(vx+3,ry+4,vx+6,ry+19,0xFF000000|tint);
            String name=font.plainSubstrByWidth(person.name,vw-48);
            g.drawString(font,name,vx+10,ry+3,active?WFUi.GOLD:person.alive?WFUi.TX:WFUi.OFF);
            String role=person.posts.isEmpty()?"Без должности":person.posts.get(0).role;
            String meta=CharacterStats.age(person,year)+" л. · "+role;
            g.drawString(font,font.plainSubstrByWidth(meta,vw-18),vx+10,ry+13,WFUi.MUTED);
            if(!active)hits.add(new Hit(vx,ry,vw,23,"focus",person.id,null));
        }
        if(row==0)g.drawString(font,"Нет персонажей в этой категории",vx+3,vy+4,WFUi.OFF);
        g.disableScissor();
        WFUi.scrollbar(g,x+w-5,vy,famViewH,Math.max(famViewH,total*25),rosterOffset*25);
        g.drawString(font,"Колесо мыши · список",vx,y+h-10,WFUi.OFF);
    }

    private void refreshInventoryCache(Character c) {
        String id=c==null?"":c.globalId;
        if(id.equals(inventoryCacheId)&&inventoryRefreshTicks++<20)return;
        inventoryCacheId=id;inventoryRefreshTicks=0;
        inventoryCache=c==null?List.of():CharacterInventory.items(c);
        equipmentCache=c==null?java.util.Map.of():CharacterInventory.equipment(c);
        int total=equipmentCache.size()+inventoryCache.size();
        inventoryScroll=Math.max(0,Math.min(inventoryScroll,Math.max(0,total-8)));
    }

    /** Character-owned inventory and equipment; rendering is limited to the visible rows. */
    private void inventory(GuiGraphics g,Character c,int x,int y,int w,int h,int mx,int my) {
        refreshInventoryCache(c);
        WFUi.panel(g,font,x,y,w,h,"Экипировка и вещи");
        int ix=x+7,iy=y+23,iw=w-14,view=Math.max(0,h-29);
        int contentHeight=13+6*12+5+13+Math.max(12,inventoryCache.size()*18);
        inventoryScroll=Math.max(0,Math.min(inventoryScroll,Math.max(0,contentHeight-view)));
        g.enableScissor(ix,iy,ix+iw,iy+view);
        int cy=iy-inventoryScroll;
        g.drawString(font,"ЭКИПИРОВКА",ix,cy,WFUi.GOLD_DIM);cy+=13;
        String[] slots={"mainhand","offhand","head","chest","legs","feet"};
        String[] labels={"Правая рука","Левая рука","Голова","Корпус","Ноги","Ступни"};
        for(int i=0;i<slots.length;i++){
            CharacterInventory.Item item=equipmentCache.get(slots[i]);
            String value=item==null?"—":shortItem(item.id());
            if(item!=null)drawItemIcon(g,item.id(),ix,cy-3);
            g.drawString(font,labels[i],ix,cy,WFUi.MUTED);
            g.drawString(font,font.plainSubstrByWidth(value,iw-70),ix+70,cy,item==null?WFUi.OFF:WFUi.TX);
            cy+=12;
        }
        cy+=5;g.drawString(font,"ЛИЧНЫЙ ИНВЕНТАРЬ · "+inventoryCache.size(),ix,cy,WFUi.GOLD_DIM);cy+=13;
        if(inventoryCache.isEmpty()){g.drawString(font,"Нет предметов",ix,cy,WFUi.OFF);cy+=12;}
        for(CharacterInventory.Item item:inventoryCache){
            g.fill(ix,cy+1,ix+iw,cy+17,0x33202020);
            drawItemIcon(g,item.id(),ix+1,cy);
            g.drawString(font,font.plainSubstrByWidth(shortItem(item.id()),iw-48),ix+21,cy+5,WFUi.TX);
            String count="×"+item.count();
            g.drawString(font,count,ix+iw-font.width(count)-3,cy+5,WFUi.GOLD);
            cy+=18;
        }
        g.disableScissor();
        WFUi.scrollbar(g,x+w-5,iy,view,Math.max(view,contentHeight),inventoryScroll);
    }

    private void drawItemIcon(GuiGraphics g,String id,int x,int y) {
        ResourceLocation key=ResourceLocation.tryParse(id);
        if(key==null)return;
        Item item=ForgeRegistries.ITEMS.getValue(key);
        if(item==null||item==net.minecraft.world.item.Items.AIR)return;
        g.renderItem(new ItemStack(item),x,y);
    }

    private static String shortItem(String id) {
        int split=id.indexOf(':');
        return split<0?id:id.substring(split+1).replace('_',' ');
    }

    private void card(GuiGraphics g, Character o, Character focusC, int x, int y, int w, int mx, int my, int clipTop, int clipBot) {
        if (y + CARD_H < clipTop || y > clipBot) return;
        boolean isF = o == focusC, hov = WFUi.over(mx, my, x, y, w, CARD_H) && my >= clipTop && my < clipBot;
        WFUi.bevel(g, x, y, w, CARD_H, isF);
        int rgb = houseRgb(o.house);
        g.fill(x + 3, y + 3, x + 7, y + CARD_H - 3, 0xFF000000 | (o.alive ? rgb : 0x45454B));
        if (isF) g.fill(x + 2, y + 2, x + w - 2, y + CARD_H - 2, 0x30F0C85A);
        if (hov && !isF) g.fill(x + 2, y + 2, x + w - 2, y + CARD_H - 2, WFUi.HOVER);
        int col = !o.alive ? WFUi.OFF : isF ? WFUi.GOLD : WFUi.TX;
        g.drawString(font, font.plainSubstrByWidth(o.name, w - 14), x + 10, y + 3, col);
        String kin = CharacterActions.kinship(reg, focusC, o);
        String line = (o.alive ? "" : "+ ") + (isF ? "фокус" : kin.isEmpty() ? "" : kin) + "  " + CharacterStats.age(o, year) + "л";
        g.drawString(font, font.plainSubstrByWidth(line, w - 14), x + 10, y + 12, o.alive ? WFUi.MUTED : WFUi.OFF);
        if (!isF) hits.add(new Hit(x, Math.max(y, clipTop), w, Math.min(y + CARD_H, clipBot) - Math.max(y, clipTop), "focus", o.id, null));
    }

    // ---- центр

    private void centre(GuiGraphics g, Character c, int x, int y, int w, int h, int mx, int my, List<String> tip) {
        WFUi.panel(g, font, x, y, w, h, "Сведения");
        int ix = x + 8, iw = w - 16, cy = y + 24, bottom = y + h - 4;
        g.enableScissor(x + 2, y + 21, x + w - 2, bottom);

        // характеристики
        cy += WFUi.section(g, font, ix, cy, "Характеристики");
        String[] shortN = {"Дипл.", "Война", "Интр.", "Упр.", "Знан."};
        int colW = (iw - 12) / 2;
        for (int i = 0; i < CharacterStats.ATTRS.length; i++) {
            String a = CharacterStats.ATTRS[i];
            int v = CharacterStats.value(c, a), bon = CharacterStats.bonus(c, a);
            int sx = ix + (i % 2) * (colW + 12), sy = cy + (i / 2) * 12;
            boolean canEditProfile = Minecraft.getInstance().player != null
                    && Minecraft.getInstance().player.hasPermissions(2);
            WFUi.stat(g, font, sx, sy, canEditProfile ? colW - 22 : colW,
                    shortN[i], v, v >= 14 ? WFUi.GOOD : v <= 6 ? WFUi.BAD : WFUi.INFO);
            if (canEditProfile) {
                int controlX = sx + colW - 20;
                WFUi.button(g, font, controlX, sy - 2, 9, 10, "-", true, false,
                        WFUi.over(mx, my, controlX, sy - 2, 9, 10));
                WFUi.button(g, font, controlX + 10, sy - 2, 9, 10, "+", true, false,
                        WFUi.over(mx, my, controlX + 10, sy - 2, 9, 10));
                hits.add(new Hit(controlX, sy - 2, 9, 10, "stat-adjust", a, "-"));
                hits.add(new Hit(controlX + 10, sy - 2, 9, 10, "stat-adjust", a, "+"));
            }
            if (WFUi.over(mx, my, sx, sy - 1, colW, 10)) {
                tip.add(CharacterStats.ATTR_NAMES[i] + ": " + v + "/20");
                tip.add("Базовое " + CharacterStats.base(c, a) + (bon == 0 ? "" : ", черты " + (bon > 0 ? "+" : "") + bon));
                if (canEditProfile) tip.add("Кнопки − / + изменяют базовое значение");
            }
        }
        cy += 3 * 12 + 4;

        // профессия и прикладные навыки персонажа
        cy += WFUi.section(g,font,ix,cy,"Профессия и навыки");
        String professionName=CharacterDevelopment.characterClass(c);
        kvLine(g,ix,cy,iw,"Класс",professionName,professionName.equals("unassigned")?WFUi.OFF:WFUi.INFO);
        cy+=12;
        String[] skillIds={"construction","logistics","command","leadership","swordsmanship","archery"};
        String[] skillNames={"Строительство","Логистика","Командование","Лидерство","Фехтование","Стрельба"};
        int skillW=(iw-8)/2;
        boolean canEditSkills = Minecraft.getInstance().player != null
                && Minecraft.getInstance().player.hasPermissions(2);
        for(int i=0;i<skillIds.length;i++){
            int rank=CharacterStats.skillRank(c,skillIds[i]);
            int sx=ix+(i%2)*(skillW+8),sy=cy+(i/2)*13;
            g.drawString(font,skillNames[i],sx,sy,WFUi.MUTED);
            String level=""+rank;
            int valueX = sx + skillW - (canEditSkills ? 28 : font.width(level));
            g.drawString(font,level,valueX,sy,rank>=8?WFUi.GOOD:WFUi.TX);
            if (canEditSkills && c.globalId != null && !c.globalId.isBlank()) {
                int minusX=sx+skillW-20, plusX=sx+skillW-9;
                WFUi.button(g,font,minusX,sy-2,9,10,"-",true,false,WFUi.over(mx,my,minusX,sy-2,9,10));
                WFUi.button(g,font,plusX,sy-2,9,10,"+",true,false,WFUi.over(mx,my,plusX,sy-2,9,10));
                hits.add(new Hit(minusX,sy-2,9,10,"skill-adjust",skillIds[i],"-"));
                hits.add(new Hit(plusX,sy-2,9,10,"skill-adjust",skillIds[i],"+"));
            }
        }
        cy+=3*13+4;
        List<String> abilities = CharacterDevelopment.abilities(c);
        cy += WFUi.section(g,font,ix,cy,"Способности");
        if (abilities.isEmpty()) {
            g.drawString(font,"Не назначены",ix,cy,WFUi.OFF);
            cy += 12;
        } else {
            int shown = 0, ax = ix, ay = cy;
            for (String ability : abilities) {
                String label = font.plainSubstrByWidth(ability, Math.max(36, iw - 12));
                int badgeWidth = Math.min(iw, font.width(label) + 10);
                if (ax + badgeWidth > ix + iw) { ax = ix; ay += 13; }
                WFUi.badge(g,font,ax,ay,label,WFUi.INFO);
                ax += badgeWidth + 4;
                if (Minecraft.getInstance().player != null && Minecraft.getInstance().player.hasPermissions(2)) {
                    int removeX = Math.min(ix + iw - 9, ax - 2);
                    WFUi.button(g, font, removeX, ay, 9, 10, "x", true, false,
                            WFUi.over(mx, my, removeX, ay, 9, 10));
                    hits.add(new Hit(removeX, ay, 9, 10, "ability-remove", ability, null));
                }
                if (++shown >= 12) break;
            }
            cy = ay + 14;
            if (abilities.size() > shown) {
                g.drawString(font,"+"+(abilities.size()-shown)+" ещё",ix,cy,WFUi.MUTED);
                cy += 11;
            }
        }
        // Live physical combat values come from the same canonical UUID profile snapshot.
        Map<String, Object> liveProfile = ClientProfileCache.getGlobal(c.globalId);
        Object rawCombatStats = liveProfile.get("combatStats");
        if (rawCombatStats instanceof Map<?, ?> combat) {
            cy += WFUi.section(g, font, ix, cy, "Боевые параметры · тело в мире");
            double hp = number(combat, "current_health", -1.0D);
            double hpMax = number(combat, "max_health_live", number(combat, "max_health", -1.0D));
            double attack = number(combat, "attack_damage_live", number(combat, "attack_damage", -1.0D));
            double armor = number(combat, "armor_live", number(combat, "armor", -1.0D));
            double toughness = number(combat, "armor_toughness_live", number(combat, "armor_toughness", -1.0D));
            double knockback = number(combat, "knockback_resistance_live", number(combat, "knockback_resistance", -1.0D));
            double speed = number(combat, "movement_speed_live", number(combat, "movement_speed", -1.0D));
            double attackSpeed = number(combat, "attack_speed_live", number(combat, "attack_speed", -1.0D));
            double followRange = number(combat, "follow_range_live", number(combat, "follow_range", -1.0D));
            double mana = number(combat, "mana_current", -1.0D);
            double manaMax = number(combat, "mana_max_live", number(combat, "mana_max", -1.0D));
            double stamina = number(combat, "stamina_current", -1.0D);
            double staminaMax = number(combat, "stamina_max_live", number(combat, "stamina_max", -1.0D));
            double manaRegen = number(combat, "mana_regen_live", number(combat, "mana_regen", -1.0D));
            double staminaRegen = number(combat, "stamina_regen_live", number(combat, "stamina_regen", -1.0D));
            if (hpMax >= 0.0D) {
                String value = hp >= 0.0D ? formatCombat(hp) + " / " + formatCombat(hpMax) : formatCombat(hpMax);
                kvLine(g, ix, cy, iw, "Здоровье", value, hp >= 0.0D && hp / Math.max(1.0D, hpMax) < 0.3D ? WFUi.BAD : WFUi.GOOD);
                cy += 11;
            }
            if (attack >= 0.0D) { kvLine(g, ix, cy, iw, "Урон", formatCombat(attack), WFUi.INFO); cy += 11; }
            if (armor >= 0.0D) { kvLine(g, ix, cy, iw, "Броня", formatCombat(armor), WFUi.INFO); cy += 11; }
            if (toughness >= 0.0D) { kvLine(g, ix, cy, iw, "Прочность брони", formatCombat(toughness), WFUi.INFO); cy += 11; }
            if (knockback >= 0.0D) { kvLine(g, ix, cy, iw, "Сопротивление отбрасыванию", formatCombat(knockback), WFUi.INFO); cy += 11; }
            if (speed >= 0.0D) { kvLine(g, ix, cy, iw, "Скорость", formatCombat(speed), WFUi.INFO); cy += 11; }
            if (attackSpeed >= 0.0D) { kvLine(g, ix, cy, iw, "Скорость атаки", formatCombat(attackSpeed) + "/с", WFUi.INFO); cy += 11; }
            if (followRange >= 0.0D) { kvLine(g, ix, cy, iw, "Дальность обнаружения", formatCombat(followRange), WFUi.INFO); cy += 11; }
            if (manaMax >= 0.0D) { kvLine(g, ix, cy, iw, "Мана", (mana >= 0.0D ? formatCombat(mana) + " / " : "") + formatCombat(manaMax), WFUi.INFO); cy += 11; }
            if (staminaMax >= 0.0D) { kvLine(g, ix, cy, iw, "Выносливость", (stamina >= 0.0D ? formatCombat(stamina) + " / " : "") + formatCombat(staminaMax), WFUi.INFO); cy += 11; }
            if (manaRegen >= 0.0D) { kvLine(g, ix, cy, iw, "Регенерация маны", formatCombat(manaRegen) + "/с", WFUi.MUTED); cy += 11; }
            if (staminaRegen >= 0.0D) { kvLine(g, ix, cy, iw, "Регенерация выносливости", formatCombat(staminaRegen) + "/с", WFUi.MUTED); cy += 11; }
        }
        boolean canEditAbilities = Minecraft.getInstance().player != null
                && Minecraft.getInstance().player.hasPermissions(2);
        if (canEditAbilities) {
            cy += WFUi.section(g,font,ix,cy,"Доступные способности");
            int listed = 0;
            for (dev.worldforge.people.CharacterAbilityCatalog.Definition definition
                    : dev.worldforge.people.CharacterAbilityCatalog.snapshot()) {
                if (abilities.contains(definition.id())
                        || !dev.worldforge.people.CharacterAbilityCatalog.canLearn(c, definition)) continue;
                int rowY = cy + listed * 13;
                String abilityLabel = font.plainSubstrByWidth(definition.name(), Math.max(40, iw - 66));
                g.drawString(font, abilityLabel, ix, rowY + 2, WFUi.TX);
                String requirements = "Ур. " + definition.requiredLevel();
                g.drawString(font, requirements, ix + iw - font.width(requirements) - 30, rowY + 2, WFUi.MUTED);
                WFUi.button(g, font, ix + iw - 25, rowY, 24, 11, "+", true, false,
                        WFUi.over(mx, my, ix + iw - 25, rowY, 24, 11));
                hits.add(new Hit(ix + iw - 25, rowY, 24, 11, "ability-add", definition.id(), null));
                if (++listed >= 4) break;
            }
            if (listed == 0) {
                g.drawString(font,"Нет доступных по требованиям способностей",ix,cy + 2,WFUi.OFF);
                cy += 12;
            } else cy += listed * 13;
        }
        Object lifeStage=c.props.get("population.life_stage");
        if(lifeStage instanceof String stage&&!stage.isBlank()){
            kvLine(g,ix,cy,iw,"Этап жизни",stage,WFUi.MUTED);cy+=11;
        }

        // черты
        cy += WFUi.section(g, font, ix, cy, "Черты");
        int px = ix, py = cy;
        CharacterStats.Trait hover = null;
        for (String id : CharacterStats.traits(c)) {
            CharacterStats.Trait t = CharacterStats.trait(id);
            String n = t == null ? id : t.name;
            int bw = font.width(n) + 8;
            if (px + bw > ix + iw) { px = ix; py += 14; }
            WFUi.badge(g, font, px, py, n, t == null ? 0xFF8A8D96 : t.color);
            if (t != null && WFUi.over(mx, my, px, py, bw, 11)) hover = t;
            px += bw + 4;
        }
        cy = py + 15;
        WFUi.bevel(g, ix, cy, iw, 24, true);
        if (hover != null) {
            g.drawString(font, font.plainSubstrByWidth(hover.desc, iw - 8), ix + 4, cy + 3, WFUi.TX);
            StringBuilder mods = new StringBuilder();
            int mxp = ix + 4;
            for (var e : hover.mods.entrySet()) {
                int idx = java.util.Arrays.asList(CharacterStats.ATTRS).indexOf(e.getKey());
                String s = (e.getValue() > 0 ? "+" : "") + e.getValue() + " " + (idx >= 0 ? shortN[idx] : e.getKey());
                g.drawString(font, s, mxp, cy + 13, e.getValue() > 0 ? WFUi.GOOD : WFUi.BAD);
                mxp += font.width(s) + 10;
            }
        } else g.drawString(font, "Наведите на черту, чтобы увидеть описание", ix + 4, cy + 8, WFUi.OFF);
        cy += 30;

        // отношения
        cy += WFUi.section(g, font, ix, cy, "Отношения");
        Character actor = ch(actorId);
        if (c.id.equals(actorId)) g.drawString(font, "Это вы", ix, cy, WFUi.GOLD);
        else {
            Integer op = opinion == null ? null : opinion.of(c.id);
            g.drawString(font, "К вам", ix, cy + 1, WFUi.MUTED);
            if (op == null) g.drawString(font, "нет данных об отношении", ix + 40, cy + 1, WFUi.OFF);
            else {
                int v = Math.max(-100, Math.min(100, op)), bwid = iw - 40 - 96;
                WFUi.balance(g, ix + 40, cy + 2, bwid, 7, v / 100.0, WFUi.BAD, WFUi.GOOD);
                g.drawString(font, (v > 0 ? "+" : "") + v, ix + 44 + bwid, cy + 1, v >= 10 ? WFUi.GOOD : v <= -10 ? WFUi.BAD : WFUi.TX);
                g.drawString(font, standing(v), ix + 44 + bwid + 26, cy + 1, v >= 10 ? WFUi.GOOD : v <= -10 ? WFUi.BAD : WFUi.MUTED);
            }
            cy += 13;
            String kin = CharacterActions.kinship(reg, actor, c);
            kvLine(g, ix, cy, iw, "Родство", kin.isEmpty() ? "нет" : kin, kin.isEmpty() ? WFUi.OFF : WFUi.TX);
            cy += 11;
            boolean sameHouse = actor != null && !c.house.isEmpty() && c.house.equals(actor.house);
            kvLine(g, ix, cy, iw, "Дом", sameHouse ? "ваш дом" : c.house.isEmpty() ? "-" : "чужой дом", sameHouse ? WFUi.GOOD : WFUi.MUTED);
        }
        cy += 11;
        Character sp = ch(c.spouse);
        g.drawString(font, "Брак", ix, cy, WFUi.MUTED);
        if (sp == null) g.drawString(font, "не женат / не замужем", ix + 56, cy, WFUi.OFF);
        else {
            boolean hv = WFUi.over(mx, my, ix + 56, cy - 1, iw - 56, 10);
            g.drawString(font, sp.name + (sp.alive ? "" : " (+)"), ix + 56, cy, hv ? WFUi.GOLD : sp.alive ? WFUi.TX : WFUi.OFF);
            hits.add(new Hit(ix + 56, cy - 1, iw - 56, 10, "focus", sp.id, null));
        }
        cy += 15;

        // должности
        cy += WFUi.section(g, font, ix, cy, "Придворные должности");
        if (c.posts.isEmpty()) { g.drawString(font, "Не занимает должностей", ix, cy, WFUi.OFF); cy += 11; }
        int n = 0;
        for (Character.Post p : c.posts) {
            if (n++ >= 4) break;
            Role r = defs.get(p.role);
            g.drawString(font, r == null ? p.role : r.name, ix, cy, r != null && r.ruler ? WFUi.GOLD : WFUi.TX);
            g.drawString(font, font.plainSubstrByWidth(placeName(p.place), 110), ix + 80, cy, WFUi.MUTED);
            if (r != null && !r.unlocks.isEmpty()) { String u = String.join(",", r.unlocks); g.drawString(font, font.plainSubstrByWidth(u, iw - 196), ix + 196, cy, WFUi.INFO); }
            cy += 11;
        }
        cy += 4;

        // совет: главное место персонажа
        String place = null;
        for (Character.Post p : c.posts) { place = p.place; if (p.place.startsWith("realm:")) break; }
        if (place != null) {
            cy += WFUi.section(g, font, ix, cy, "Совет: " + placeName(place));
            String perKey = null;
            if (place.startsWith("title:") && td != null) { try { TitleData.Title t = td.get(Integer.parseInt(place.substring(6))); if (t != null) perKey = td.tiers.get(t.tier).key; } catch (RuntimeException ignored) { } }
            else perKey = "realm";
            for (Role r : defs.all()) {
                if (!r.per.equals(perKey) || cy + 10 > bottom) continue;
                List<String> holderIds = reg.holderIds(r.id, place);
                g.drawString(font, r.name, ix, cy, WFUi.MUTED);
                if (holderIds.isEmpty()) g.drawString(font, "вакантно", ix + 80, cy, WFUi.BAD);
                int hx = ix + 80;
                int shown = 0;
                for (String holderId : holderIds) {
                    if (shown >= 2) break;
                    Character hc = ch(holderId);
                    if (hc == null) continue;
                    shown++;
                    String nm = font.plainSubstrByWidth(hc.name + (hc.house.isEmpty() ? "" : " " + hc.house), (iw - 80) / Math.min(2, holderIds.size()) - 6);
                    int nw = font.width(nm);
                    boolean me = hc == c, hv = WFUi.over(mx, my, hx, cy - 1, nw, 10);
                    if (me) g.fill(hx - 2, cy - 1, hx + nw + 2, cy + 9, 0x40F0C85A);
                    g.drawString(font, nm, hx, cy, me || hv ? WFUi.GOLD : WFUi.TX);
                    if (!me) hits.add(new Hit(hx, cy - 1, nw, 10, "focus", hc.id, null));
                    hx += nw + 8;
                }
                cy += 11;
            }
        }
        g.disableScissor();
    }

    private static double number(Map<?, ?> values, String key, double fallback) {
        Object raw = values.get(key);
        return raw instanceof Number value && Double.isFinite(value.doubleValue()) ? value.doubleValue() : fallback;
    }

    private static String formatCombat(double value) {
        return String.format(java.util.Locale.ROOT, "%.1f", value);
    }

    private void kvLine(GuiGraphics g, int x, int y, int w, String k, String v, int col) { WFUi.kv(g, font, x, y, w, 56, k, v, col); }

    // ---- действия

    private static String icon(String id) {
        return switch (id) { case "talk" -> "scroll"; case "appoint" -> "shield"; case "dismiss" -> "flag"; case "marry" -> "heart"; default -> "crown"; };
    }

    private void actions(GuiGraphics g, Character c, int x, int y, int w, int h, int mx, int my, List<String> tip) {
        WFUi.panel(g, font, x, y, w, h, "Действия");
        Character actor = ch(actorId);
        int ix = x + 8, iw = w - 16, cy = y + 24;
        List<CharacterActions.Action> acts = actor == null ? List.of() : CharacterActions.available(reg, defs, actor, c, year);
        String hint = null;
        boolean hintBad = false;
        if (actor == null) {
            g.drawString(font, "Нет вашего персонажа:", ix, cy, WFUi.BAD);
            g.drawString(font, "действия недоступны", ix, cy + 10, WFUi.BAD);
            cy += 26;
        }
        for (CharacterActions.Action a : acts) {
            boolean hov = WFUi.over(mx, my, ix, cy, iw, 20), open = a.id.equals("appoint") && appointOpen;
            WFUi.bevel(g, ix, cy, iw, 20, open);
            if (hov && a.enabled) g.fill(ix + 2, cy + 2, ix + iw - 2, cy + 18, WFUi.HOVER);
            int col = !a.enabled ? WFUi.OFF : open ? WFUi.GOLD : WFUi.TX;
            WFUi.icon(g, ix + 5, cy + 6, icon(a.id), col, 1);
            g.drawString(font, font.plainSubstrByWidth(a.label, iw - 24), ix + 18, cy + 6, col);
            hits.add(new Hit(ix, cy, iw, 20, "action", a.id, null));
            if (hov) {
                tip.add(a.label);
                if (a.enabled) tip.add(a.id.equals("talk") ? "Открыть диалог" : "Доступно");
                else tip.add("!" + a.reason);
                hint = a.enabled ? null : a.reason;
                hintBad = true;
            }
            cy += 23;
            if (open && a.id.equals("appoint")) {
                cy += 1;
                for (CharacterActions.Slot s : CharacterActions.slots(reg, defs, actor, c)) {
                    boolean sh = WFUi.over(mx, my, ix + 6, cy, iw - 6, 14);
                    WFUi.rowBg(g, ix + 6, cy, iw - 6, 14, 0, false, sh && s.enabled);
                    g.drawString(font, font.plainSubstrByWidth(s.roleName, iw - 14), ix + 10, cy + 3, s.enabled ? WFUi.TX : WFUi.OFF);
                    hits.add(new Hit(ix + 6, cy, iw - 6, 14, "slot", s.role, s.place));
                    if (sh && !s.enabled) { tip.add(s.roleName + " - " + placeName(s.place)); tip.add("!" + s.reason); hint = s.reason; hintBad = true; }
                    cy += 15;
                }
                cy += 3;
            }
        }
        // причина отказа
        int hy = y + h - 74;
        if (cy < hy) {
            WFUi.bevel(g, ix, hy, iw, 34, true);
            if (hint != null) {
                int ly = hy + 4;
                for (var seq : font.split(Component.literal("Нельзя: " + hint), iw - 8)) { if (ly > hy + 24) break; g.drawString(font, seq, ix + 4, ly, WFUi.BAD); ly += 10; }
            } else g.drawString(font, font.plainSubstrByWidth("Наведите на серое действие: причина", iw - 8), ix + 4, hy + 13, WFUi.OFF);
        }
        // вы
        int ay = y + h - 34;
        WFUi.section(g, font, ix, ay - 12 + 2, "Вы");
        if (actor != null) {
            WFUi.swatch(g, ix, ay + 2, houseRgb(actor.house));
            g.drawString(font, font.plainSubstrByWidth(actor.name, iw - 14), ix + 13, ay + 3, WFUi.TX);
            if (!actor.id.equals(focus)) {
                boolean hv = WFUi.over(mx, my, ix, ay + 14, iw, 14);
                WFUi.button(g, font, ix, ay + 14, iw, 14, "К себе", true, false, hv);
                hits.add(new Hit(ix, ay + 14, iw, 14, "focus", actor.id, null));
            }
        } else g.drawString(font, "-", ix, ay + 3, WFUi.OFF);
    }

    // ------------------------------------------------------------------ ввод

    private void goTo(String id) {
        if (id == null || id.equals(focus) || ch(id) == null) return;
        history.add(focus);
        if (history.size() > 30) history.remove(0);
        focus = id;
        famScroll = 0;
        appointOpen = false;
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return super.mouseClicked(mx, my, button);
        int logicalW = Math.max(1,Math.min(W0,width-8)), logicalH = Math.max(1,Math.min(H0,height-8));
        int logicalX = Math.max(0,(width-logicalW)/2), logicalY = Math.max(0,(height-logicalH)/2);
        int[] root = WFUi.interfaceElementBounds("wf_people", "root", width, height,
                new int[]{logicalX, logicalY, logicalW, logicalH});
        float scale = Math.max(0.001F, Math.min(root[2] / (float) logicalW, root[3] / (float) logicalH));
        double ox = root[0] - logicalX * (double) scale, oy = root[1] - logicalY * (double) scale;
        mx = (mx - ox) / scale; my = (my - oy) / scale;
        if (WFUi.editorMouseClicked("wf_people",mx,my,button)) return true;
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit h = hits.get(i);
            int[] hb=WFUi.adjustHitBounds("wf_people",h.x,h.y,h.w,h.h);
            if (!WFUi.over((int) mx, (int) my, hb[0], hb[1], hb[2], hb[3])) continue;
            Character c = ch(focus), actor = ch(actorId);
            switch (h.kind) {
                case "close" -> onClose();
                case "open-profile-editor" -> {
                    if (c == null || c.globalId == null || Minecraft.getInstance().player == null
                            || !Minecraft.getInstance().player.hasPermissions(2)) return true;
                    try {
                        dev.worldforge.people.mc.client.NpcCreationScreen.openEditor(
                                java.util.UUID.fromString(c.globalId));
                    } catch (IllegalArgumentException invalidUuid) {
                        cmd.accept("say Не удалось открыть редактор: у персонажа некорректный UUID профиля.");
                    }
                }
                case "inventory-toggle" -> { inventoryOpen=!inventoryOpen; inventoryScroll=0; compactTab=2; }
                case "compact-tab" -> compactTab=Integer.parseInt(h.a);
                case "roster-filter" -> rosterFilter=(rosterFilter+1)%3;
                case "back" -> { if (!history.isEmpty()) { focus = history.remove(history.size() - 1); famScroll = 0; appointOpen = false; } }
                case "focus" -> goTo(h.a);
                case "ability-remove" -> {
                    if (c != null && c.globalId != null && !c.globalId.isBlank()
                            && Minecraft.getInstance().player != null && Minecraft.getInstance().player.hasPermissions(2))
                        cmd.accept("wfpeople ability remove " + c.globalId + " " + h.a);
                }
                case "ability-add" -> {
                    if (c != null && c.globalId != null && !c.globalId.isBlank()
                            && Minecraft.getInstance().player != null && Minecraft.getInstance().player.hasPermissions(2))
                        cmd.accept("wfpeople ability add " + c.globalId + " " + h.a);
                }
                case "visual-profile" -> {
                    if (c == null || c.globalId == null || c.globalId.isBlank()
                            || Minecraft.getInstance().player == null || !Minecraft.getInstance().player.hasPermissions(2)) return true;
                    List<String> profiles = new ArrayList<>(NpcModelCatalog.snapshot().keySet());
                    profiles.sort(String::compareTo);
                    if (!profiles.isEmpty()) {
                        String current = c.props.get("visual.model_profile") instanceof String value ? value : "";
                        int index = profiles.indexOf(current);
                        int nextIndex = "next".equals(h.a)
                                ? (index + 1) % profiles.size()
                                : (index <= 0 ? profiles.size() - 1 : index - 1);
                        cmd.accept("wfpeople visualprofile " + c.globalId + " " + profiles.get(nextIndex));
                    }
                }
                case "stat-adjust" -> {
                    if (c == null || Minecraft.getInstance().player == null
                            || !Minecraft.getInstance().player.hasPermissions(2)) return true;
                    int current = CharacterStats.base(c, h.a);
                    int nextValue = Math.max(0, Math.min(20, current + ("+".equals(h.b) ? 1 : -1)));
                    if (nextValue != current && c.globalId != null && !c.globalId.isBlank())
                        cmd.accept("wfpeople setstat " + c.globalId + " " + h.a + " " + nextValue);
                }
                case "skill-adjust" -> {
                    if (c == null || Minecraft.getInstance().player == null
                            || !Minecraft.getInstance().player.hasPermissions(2)
                            || c.globalId == null || c.globalId.isBlank()) return true;
                    int current = CharacterStats.skillRank(c, h.a);
                    int nextRank = Math.max(0, Math.min(PopulationSimulation.MAX_SKILL_RANK,
                            current + ("+".equals(h.b) ? 1 : -1)));
                    if (nextRank != current)
                        cmd.accept("wfpeople setskill " + c.globalId + " " + h.a + " " + nextRank);
                }
                case "slot" -> {
                    if (c == null || actor == null) return true;
                    for (CharacterActions.Slot s : CharacterActions.slots(reg, defs, actor, c))
                        if (s.role.equals(h.a) && s.place.equals(h.b) && s.enabled) { cmd.accept("wfpeople appoint " + c.id + " " + s.role + " " + s.place); appointOpen = false; }
                }
                case "action" -> {
                    if (c == null || actor == null) return true;
                    for (CharacterActions.Action a : CharacterActions.available(reg, defs, actor, c, year)) {
                        if (!a.id.equals(h.a) || !a.enabled) continue;
                        switch (a.id) {
                            case "talk" -> cmd.accept("wfpeople talk " + c.id);
                            case "appoint" -> appointOpen = !appointOpen;
                            case "dismiss" -> { Character.Post p = CharacterActions.dismissable(reg, defs, actor, c); if (p != null) cmd.accept("wfpeople dismiss " + c.id + " " + p.role + " " + p.place); }
                            case "marry" -> cmd.accept("wfpeople marry " + c.id);
                            default -> cmd.accept("wfpeople grant " + c.id);
                        }
                    }
                }
                default -> { }
            }
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double d) {
        int W=Math.max(1,Math.min(W0,width-8)),H=Math.max(1,Math.min(H0,height-8)),x=Math.max(0,(width-W)/2),y=Math.max(0,(height-H)/2);
        int[] root = WFUi.interfaceElementBounds("wf_people", "root", width, height,new int[]{x,y,W,H});
        float scale = Math.max(0.001F, Math.min(root[2] / (float) W, root[3] / (float) H));
        mx = (mx - (root[0] - x * (double) scale)) / scale;
        my = (my - (root[1] - y * (double) scale)) / scale;
        boolean compact=W<690||height<330;
        if(compact&&compactTab==0){
            rosterOffset=Math.max(0,Math.min(Math.max(0,reg.size()-1),rosterOffset-(int)Math.signum(d)*3));
            return true;
        }
        if(!compact&&mx<x+6+Math.max(170,Math.min(212,(int)((W-12)*.29)))){
            rosterOffset=Math.max(0,Math.min(Math.max(0,reg.size()-1),rosterOffset-(int)Math.signum(d)*3));
            return true;
        }
        if(inventoryOpen&&(compact?compactTab==2:mx>x+W-205)) {
            inventoryScroll=Math.max(0,inventoryScroll-(int)Math.signum(d)*36);
            return true;
        }
        return super.mouseScrolled(mx, my, d);
    }

    /** Called reflectively by MAQAN Platform; keeps standalone behavior when absent. */
    public void setEmbeddedInMaqan(boolean embedded) { this.embeddedInMaqan = embedded; }

    @Override
    public void onClose() {
        if (embeddedInMaqan) {
            try {
                Class<?> shell = Class.forName("dev.maqan.platform.client.PlatformShellScreen");
                Object closed = shell.getMethod("closeEmbeddedProviderView", Screen.class).invoke(null, this);
                if (Boolean.TRUE.equals(closed)) return;
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // Fall back to ordinary Minecraft screen closing if the host disappeared.
            }
        }
        super.onClose();
    }

    /**
     * Optional bridge to MAQAN Platform. Reflection keeps wf-people independently
     * installable; the global inspector receives only a stable Character ID and
     * display metadata, never ownership of the Character object.
     */
    private void publishWorkspaceSelection(Character character) {
        try {
            Class<?> context = Class.forName("dev.maqan.platform.client.PlatformSelectionContext");
            if (character == null) {
                context.getMethod("clear", String.class).invoke(null, "wf_people");
                return;
            }
            Minecraft mc = Minecraft.getInstance();
            String world = mc.level == null ? "" : mc.level.dimension().location().toString();
            String summary = (character.alive ? "Alive" : "Deceased")
                    + " · age " + CharacterStats.age(character, year)
                    + (character.house.isBlank() ? "" : " · house " + character.house)
                    + (character.culture.isBlank() ? "" : " · culture " + character.culture);
            context.getMethod("publish", String.class, String.class, String.class,
                    String.class, String.class, String.class)
                    .invoke(null, "wf_people", character.id, "character",
                            character.name, world, summary);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            // Platform is optional; the standalone character screen remains fully functional.
        }
    }

    @Override
    public void removed() {
        if (modelPreview != null) { modelPreview.discard(); modelPreview = null; }
        modelPreviewType = "";
        closeAccessLeases();
        publishWorkspaceSelection(null);
        super.removed();
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        if (button == 0) {
            int logicalW = Math.max(1,Math.min(W0,width-8)), logicalH = Math.max(1,Math.min(H0,height-8));
            int logicalX = Math.max(0,(width-logicalW)/2), logicalY = Math.max(0,(height-logicalH)/2);
            int[] root = WFUi.interfaceElementBounds("wf_people", "root", width, height,
                    new int[]{logicalX, logicalY, logicalW, logicalH});
            float scale = Math.max(0.001F, Math.min(root[2] / (float) logicalW, root[3] / (float) logicalH));
            double ox = root[0] - logicalX * (double) scale, oy = root[1] - logicalY * (double) scale;
            if (WFUi.editorMouseDragged("wf_people",(mx-ox)/scale,(my-oy)/scale)) return true;
        }
        return super.mouseDragged(mx,my,button,dx,dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (WFUi.editorMouseReleased("wf_people")) return true;
        return super.mouseReleased(mx,my,button);
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (WFUi.editorKeyPressed("wf_people",key,mods)) return true;
        if (key == 259 && !history.isEmpty()) { focus = history.remove(history.size() - 1); famScroll = 0; appointOpen = false; return true; }   // Backspace
        return super.keyPressed(key, scan, mods);
    }
}
