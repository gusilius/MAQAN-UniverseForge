package dev.worldforge.settle.mc.client;

import dev.worldforge.mod.client.WFArt;
import dev.worldforge.mod.client.WFUi;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Settlement;
import dev.worldforge.settle.SettlementMap;
import dev.worldforge.settle.ResidentRow;
import dev.worldforge.settle.Worker;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.CycleButton;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.StringWidget;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Окно поселения (WFUi), вкладки: «Обзор» (настроение с разбором, тревоги, склад с приростом), «Здания» (таблица: штат, КПД, узкое
 * место, приоритет, пауза, снос), «Работники» (профессии и назначение), «Население» (канонический реестр жителей) и «Строить».
 * Все приказы уходят командами /wfsettle через {@code cmd}.
 */
public class SettleScreen extends Screen {
    private static final int W = 640, H = 400;
    private static final String[] TABS = {"Обзор", "Здания", "Работники", "Строить", "Торговля", "Бюджет", "Города", "Журнал", "Карта", "Население"};
    private Settlement s;
    private SettlementMap map = new SettlementMap();
    private final Consumer<String> cmd;
    private int tab, selWorker, selBuilding, scroll, cat;
    private List<ResidentRow> residents = new ArrayList<>();
    private List<String> npcTemplates = new ArrayList<>();
    private String selectedResidentId = "";
    private boolean constructionFree;
    private String selectedBuildDef = "";
    private List<String> schematicNames = new ArrayList<>();
    private List<String> raceNames = new ArrayList<>(), cultureNames = new ArrayList<>();
    private java.util.Map<Integer, String> constructionStatus = new java.util.LinkedHashMap<>();
    private java.util.Map<Integer, java.util.List<java.util.Map<String, Object>>> clearanceTasks = new java.util.LinkedHashMap<>();
    private List<java.util.Map<String, Object>> workerDeaths = new ArrayList<>();
    private double mapOriginX, mapOriginY, mapScale;
    private int mapAreaX, mapAreaY, mapAreaW, mapAreaH;
    private final List<Object[]> hits = new ArrayList<>();   // {x,y,w,h,Runnable,title,tipLines}

    public SettleScreen(Settlement s, Consumer<String> cmd) {
        super(Component.literal(s.name));
        this.s = s;
        this.cmd = cmd;
    }

    public void setModel(Settlement n) {
        if (s == null || !s.id.equals(n.id)) { mapZoom = 1.0; mapPanX = 0; mapPanY = 0; }
        this.s = n;
    }
    public void setMap(SettlementMap map) { this.map = map == null ? new SettlementMap() : map; }
    public void setConstructionMode(boolean free) { this.constructionFree = free; }
    public void setSchematics(List<String> names) { this.schematicNames = names == null ? new ArrayList<>() : new ArrayList<>(names); }
    public void setIdentityOptions(List<String> races, List<String> cultures) { this.raceNames = races == null ? new ArrayList<>() : new ArrayList<>(races); this.cultureNames = cultures == null ? new ArrayList<>() : new ArrayList<>(cultures); }
    public void setConstructionStatus(java.util.Map<Integer, String> status) {
        this.constructionStatus = status == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(status);
    }
    public void setClearanceTasks(java.util.Map<Integer, java.util.List<java.util.Map<String, Object>>> tasks) {
        this.clearanceTasks = tasks == null ? new java.util.LinkedHashMap<>() : new java.util.LinkedHashMap<>(tasks);
    }
    public void setWorkerDeaths(List<java.util.Map<String, Object>> deaths) {
        this.workerDeaths = deaths == null ? new ArrayList<>() : new ArrayList<>(deaths);
    }

    private java.util.List<dev.worldforge.settle.CityRow> cities = new ArrayList<>();
    private String citySort = "pop";
    private dev.worldforge.settle.TradeNetwork net = new dev.worldforge.settle.TradeNetwork();
    public void setCities(java.util.List<dev.worldforge.settle.CityRow> c, dev.worldforge.settle.TradeNetwork n) { this.cities = c; this.net = n; }
    public void setCities(java.util.List<dev.worldforge.settle.CityRow> c) { this.cities = c; }
    public void setNpcTemplates(List<String> ids) {
        this.npcTemplates = ids == null ? new ArrayList<>() : ids.stream().filter(id -> id != null && !id.isBlank()).distinct().sorted().collect(java.util.stream.Collectors.toCollection(ArrayList::new));
    }

    public void setResidents(List<ResidentRow> rows) {
        this.residents = rows == null ? new ArrayList<>() : new ArrayList<>(rows);
        if (residents.stream().noneMatch(r -> r.id.equals(selectedResidentId))) selectedResidentId = "";
    }

    private int refresh;
    private double mapZoom = 1.0, mapPanX, mapPanY;
    private boolean mapDragging;
    private int mapLastX, mapLastY;

    @Override
    public void tick() {
        // Match the physical-site reconciliation cadence so clearance completion and
        // the first placed blocks become visible together in the open building panel.
        if (++refresh % 10 == 0 && s != null && s.id != null && !s.id.isBlank())
            cmd.accept("wfsettle view panel " + s.id);
    }

    @Override
    public boolean isPauseScreen() { return false; }

    private void hit(int x, int y, int w, int h, Runnable r, String title, List<String> tip) { hits.add(new Object[]{x, y, w, h, r, title, tip}); }

    /** Uniformly fit authored panel geometry into the usable game viewport. */
    private int[] uiBounds() {
        float fit = WFUi.fitScale(width, height, W, H, 4);
        int[] fallback = {(int) Math.round(WFUi.fitOffsetX(width, W, fit)),
                (int) Math.round(WFUi.fitOffsetY(height, H, fit)),
                Math.max(1, Math.round(W * fit)), Math.max(1, Math.round(H * fit))};
        return WFUi.interfaceElementBounds("wf_settlements", "root", width, height, fallback);
    }
    private float uiScale() { int[] b = uiBounds(); return Math.max(0.001F, Math.min(b[2] / (float) W, b[3] / (float) H)); }
    private double uiOffsetX(float scale) { return uiBounds()[0]; }
    private double uiOffsetY(float scale) { return uiBounds()[1]; }
    private double toUiX(double x, float scale) { return (x - uiOffsetX(scale)) / scale; }
    private double toUiY(double y, float scale) { return (y - uiOffsetY(scale)) / scale; }



    private static int sev(int v) { return v >= 2 ? WFUi.BAD : v == 1 ? WFUi.GOLD : WFUi.MUTED; }

    private boolean embeddedInMaqan;

    public void setEmbeddedInMaqan(boolean embedded) { this.embeddedInMaqan = embedded; }

    private void publishWorkspaceSelection() {
        if (selectedResidentId != null && !selectedResidentId.isBlank()) {
            ResidentRow resident = residents.stream().filter(r -> selectedResidentId.equals(r.id)).findFirst().orElse(null);
            if (resident != null) {
                dev.worldforge.mod.client.PlatformWorkspaceBridge.publish("wf_people", resident.id,
                        "character", resident.name, "Age " + resident.age + " · " + resident.stage
                                + " · " + (resident.working ? "working" : "not assigned"));
                return;
            }
        }
        if (selBuilding != 0) {
            Building b = s.building(selBuilding);
            if (b != null) {
                dev.worldforge.mod.client.PlatformWorkspaceBridge.publish("wf_settlements",
                        "settlement:" + s.id + ":building:" + b.uid, "building", b.def.name,
                        "Settlement building · " + b.state + " · " + b.x + ", " + b.z);
                return;
            }
        }
        if (selWorker != 0) {
            Worker w = s.worker(selWorker);
            if (w != null) {
                String id = w.person == null || w.person.isBlank() ? "settlement:" + s.id + ":worker:" + w.id : w.person;
                dev.worldforge.mod.client.PlatformWorkspaceBridge.publish("wf_settlements", id,
                        w.person == null || w.person.isBlank() ? "worker" : "character",
                        w.name, "Profession: " + s.defs.professionName(w.profession)
                                + " · " + (w.status == null ? "" : w.status));
                return;
            }
        }
        dev.worldforge.mod.client.PlatformWorkspaceBridge.clear("wf_settlements");
    }

    @Override
    public void removed() {
        dev.worldforge.mod.client.PlatformWorkspaceBridge.clear("wf_settlements");
        dev.worldforge.mod.client.PlatformWorkspaceBridge.clear("wf_people");
        super.removed();
    }

    @Override
    public void onClose() {
        if (embeddedInMaqan && dev.worldforge.mod.client.PlatformWorkspaceBridge.closeEmbedded(this)) return;
        super.onClose();
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        publishWorkspaceSelection();
        WFUi.beginInterfaceFrame("wf_settlements",W,H);
        hits.clear();
        float scale = uiScale();
        mx = (int) Math.round(toUiX(mx, scale));
        my = (int) Math.round(toUiY(my, scale));
        g.pose().pushPose();
        g.pose().translate(uiOffsetX(scale), uiOffsetY(scale), 0.0D);
        g.pose().scale(scale, scale, 1.0F);
        int x = 0, y = 0;
        int ap = s.approval();
        WFUi.panel(g, font, x, y, W, H, s.name + "  ·  жителей " + s.population()
                + "  ·  работают " + s.workers.size() + "  ·  настроение " + ap, "root_panel");
        int tw = WFUi.tabs(g, font, x + 10, y + 24, 480, TABS, tab, mx, my);
        for (int i = 0; i < TABS.length; i++) { final int t = i; hit(x + 10 + i * (tw + 2), y + 24, tw, 15, () -> { tab = t; scroll = 0; }, null, null); }
        String au = s.auto ? "Автоназначение: вкл" : "Автоназначение: выкл";
        int aw = font.width(au) + 16, ax = x + W - 10 - aw;
        WFUi.button(g, font, ax, y + 24, aw, 15, au, true, s.auto, WFUi.over(mx, my, ax, y + 24, aw, 15));
        hit(ax, y + 24, aw, 15, () -> cmd.accept("wfsettle auto " + (s.auto ? "off" : "on")), "Автоназначение", List.of("Свободные рабочие сами идут в здания,", "а стройкам выделяются строители."));
        int top = y + 44, h = H - 54, cx = x + 10, cw = W - 20;
        switch (tab) {
            case 0 -> overview(g, cx, top, cw, h, mx, my);
            case 1 -> buildings(g, cx, top, cw, h, mx, my);
            case 2 -> people(g, cx, top, cw, h, mx, my);
            case 3 -> build(g, cx, top, cw, h, mx, my);
            case 4 -> trade(g, cx, top, cw, h, mx, my);
            case 5 -> budget(g, cx, top, cw, h, mx, my);
            case 6 -> cities(g, cx, top, cw, h, mx, my);
            case 7 -> journal(g, cx, top, cw, h);
            case 8 -> settlementMap(g, cx, top, cw, h, mx, my);
            case 9 -> population(g, cx, top, cw, h, mx, my);
        }
        for (int i = hits.size() - 1; i >= 0; i--) {
            Object[] hh = hits.get(i);
            @SuppressWarnings("unchecked") List<String> tip = (List<String>) hh[6];
            if (tip != null && WFUi.over(mx, my, (int) hh[0], (int) hh[1], (int) hh[2], (int) hh[3])) { WFUi.tooltip(g, font, mx, my, (int) Math.ceil(width / scale), (int) Math.ceil(height / scale), (String) hh[5], tip); break; }
        }
        super.render(g, mx, my, pt);
        WFUi.renderEditor(g,font,"wf_settlements",W,H);
        g.pose().popPose();

    }

    // ------------------------------------------------------------------ Обзор

    private void overview(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        int apv = s.approval(), tw = (cw - 24) / 4;
        int apc = apv < Settlement.APPROVAL_LEAVE_BELOW ? WFUi.BAD : apv < Settlement.APPROVAL_GROWTH_MIN ? WFUi.GOLD : WFUi.GOOD;
        double food = s.amount("food"), fnet = s.producedPerMin("food") - s.consumedPerMin("food");
        String fsub = fnet >= 0 ? "прирост +" + String.format("%.1f", fnet) + "/мин" : "хватит на " + (food <= 0 ? 0 : Math.round(food / -fnet)) + " мин";
        WFArt.tile(g, font, x, top, tw, 46, "НАСЕЛЕНИЕ", s.population() + "/" + s.housing(),
                s.workers.size() + " работают", s.population() < s.housing() ? WFUi.INFO : WFUi.GOLD);
        WFArt.tile(g, font, x + tw + 8, top, tw, 46, "НАСТРОЕНИЕ", String.valueOf(apv), apv >= Settlement.APPROVAL_GROWTH_MIN ? "рост идёт" : apv >= Settlement.APPROVAL_LEAVE_BELOW ? "рост стоит" : "уходят", apc);
        WFArt.tile(g, font, x + (tw + 8) * 2, top, tw, 46, "СЕРЕБРО", String.valueOf((int) s.amount("silver")), (s.silverPerMin() >= 0 ? "+" : "") + String.format("%.1f", s.silverPerMin()) + "/мин", WFUi.GOLD);
        WFArt.tile(g, font, x + (tw + 8) * 3, top, tw, 46, "ЕДА", String.valueOf((int) food), fsub, fnet >= 0 ? WFUi.GOOD : WFUi.BAD);
        top += 52; h -= 52;
        int lw = 250, rx = x + lw + 8, rw = cw - lw - 8;
        WFUi.bevel(g, x, top, lw, h, true);
        int cy = top + 6;
        g.drawString(font, "НАСТРОЕНИЕ", x + 7, cy, WFUi.GOLD_DIM);
        int ap = s.approval();
        String as = String.valueOf(ap);
        g.drawString(font, as, x + lw - 7 - font.width(as), cy, ap < Settlement.APPROVAL_LEAVE_BELOW ? WFUi.BAD : ap < Settlement.APPROVAL_GROWTH_MIN ? WFUi.GOLD : WFUi.GOOD);
        cy += 12;
        WFUi.bar(g, x + 7, cy, lw - 14, 6, ap / 100.0, ap < Settlement.APPROVAL_LEAVE_BELOW ? WFUi.BAD : ap < Settlement.APPROVAL_GROWTH_MIN ? WFUi.GOLD : WFUi.GOOD);
        cy += 12;
        for (var f : s.approvalBreakdown()) {
            g.drawString(font, font.plainSubstrByWidth(f.label, lw - 50), x + 7, cy, WFUi.MUTED);
            String v = (f.value > 0 ? "+" : "") + f.value;
            g.drawString(font, v, x + lw - 7 - font.width(v), cy, f.value > 0 ? WFUi.GOOD : f.value < 0 ? WFUi.BAD : WFUi.MUTED);
            cy += 11;
        }
        cy += 6;
        g.drawString(font, s.hasCanonicalPopulation() ? "ДЕМОГРАФИЯ · WORLD SIM" : "РОСТ ПОСЕЛЕНИЯ", x + 7, cy, WFUi.GOLD_DIM);
        cy += 12;
        String gr = s.hasCanonicalPopulation()
                ? "Реестр wf-people управляет жизненным циклом"
                : ap >= Settlement.APPROVAL_GROWTH_MIN ? (s.workers.size() < s.housing() ? "новые жители приходят" : "нет места в домах")
                : ap >= Settlement.APPROVAL_LEAVE_BELOW ? "рост остановлен" : "жители уходят";
        g.drawString(font, font.plainSubstrByWidth(gr, lw - 14), x + 7, cy,
                s.hasCanonicalPopulation() ? WFUi.INFO : ap >= Settlement.APPROVAL_GROWTH_MIN && s.workers.size() < s.housing() ? WFUi.GOOD : WFUi.BAD);
        cy += 16;
        g.drawString(font, "ВРЕМЯ ГОДА", x + 7, cy, WFUi.GOLD_DIM);
        String sn = s.seasonName() + ", год " + s.year();
        g.drawString(font, sn, x + lw - 7 - font.width(sn), cy, s.seasonIndex() == 3 ? WFUi.INFO : s.seasonIndex() == 2 ? WFUi.GOLD : WFUi.GOOD);
        cy += 12;
        WFUi.bar(g, x + 7, cy, lw - 14, 4, s.seasonProgress(), s.seasonIndex() == 3 ? WFUi.INFO : WFUi.GOLD);
        cy += 9;
        WFUi.kv(g, font, x + 7, cy, lw - 14, 90, "Фермы", "x" + Settlement.FARM_MULT[s.seasonIndex()], Settlement.FARM_MULT[s.seasonIndex()] < 1 ? WFUi.BAD : WFUi.GOOD);
        cy += 11;
        WFUi.kv(g, font, x + 7, cy, lw - 14, 90, "Оборона", Math.round(s.defense()) + (s.raidIncoming ? " против " + Math.round(s.raidStrength) : ""), s.raidIncoming && s.defense() < s.raidStrength ? WFUi.BAD : WFUi.TX);
        cy += 11;
        WFUi.kv(g, font, x + 7, cy, lw - 14, 90, "Набегов", s.raidsRepelled + " отбито, " + s.raidsLost + " потеряно", WFUi.MUTED);
        cy += 16;
        g.drawString(font, "ТРЕВОГИ", x + 7, cy, WFUi.GOLD_DIM);
        cy += 12;
        var al = s.alerts();
        if (al.isEmpty()) g.drawString(font, "Всё спокойно.", x + 7, cy, WFUi.GOOD);
        for (var a : al) {
            if (cy > top + h - 12) break;
            boolean hov = WFUi.over(mx, my, x + 4, cy - 1, lw - 8, 11) && a.building != 0;
            WFUi.dot(g, x + 6, cy + 2, 5, sev(a.severity));
            g.drawString(font, font.plainSubstrByWidth(a.text, lw - 26), x + 16, cy, hov ? WFUi.GOLD : WFUi.TX);
            if (a.building != 0) { final int b = a.building; hit(x + 4, cy - 1, lw - 8, 11, () -> { selBuilding = b; selWorker = 0; tab = 1; }, null, null); }
            cy += 11;
        }
        WFUi.bevel(g, rx, top, rw, h, true);
        int deathY = top + 6;
        if (!workerDeaths.isEmpty()) {
            g.drawString(font, "ПОГИБШИЕ РАБОЧИЕ · " + workerDeaths.size(), rx + 8, deathY, WFUi.BAD);
            deathY += 13;
            int shownDeaths = 0;
            for (java.util.Map<String, Object> death : workerDeaths) {
                if (shownDeaths++ >= 3) break;
                int workerId = death.get("worker_id") instanceof Number n ? n.intValue() : 0;
                int buildingId = death.get("building") instanceof Number n ? n.intValue() : 0;
                String name = death.get("name") instanceof String value ? value : "Рабочий #" + workerId;
                String label = "#" + workerId + " " + name + (buildingId > 0 ? " · площадка #" + buildingId : "");
                g.drawString(font, font.plainSubstrByWidth(label, Math.max(60, rw - 190)), rx + 8, deathY + 3, WFUi.BAD);
                Worker replacement = s.workers.stream().filter(candidate -> candidate.canPerform("builder")
                        && candidate.building == 0 && !candidate.manualOrder && !candidate.manualFollow
                        && !candidate.manualHauler && candidate.lifeAction.isBlank())
                        .findFirst().orElse(null);
                final int replacementId = replacement == null ? 0 : replacement.id;
                btn(g, rx + rw - 184, deathY, 96, "Назначить замену", replacementId > 0, mx, my,
                        () -> cmd.accept("wfsettle death replace " + workerId + " " + replacementId),
                        replacement == null ? "Нет свободного рабочего, подходящего для строительства."
                                : "Назначить " + replacement.name + " на сохранённую площадку погибшего строителя.");
                btn(g, rx + rw - 82, deathY, 74, "Очистить", true, mx, my,
                        () -> cmd.accept("wfsettle deaths clear " + workerId),
                        "Удалить только историческую запись. Новый житель не создаётся.");
                deathY += 15;
            }
            if (workerDeaths.size() > 3)
                g.drawString(font, "Ещё записей: " + (workerDeaths.size() - 3), rx + 8, deathY, WFUi.MUTED);
            deathY += 4;
        }
        String[] heads = {"РЕСУРС", "ЗАПАС", "ДОБЫЧА", "РАСХОД", "ИТОГО/МИН"};
        int[] col = {rx + 8, rx + 92, rx + 196, rx + 250, rx + 296};
        for (int i = 0; i < heads.length; i++) g.drawString(font, heads[i], col[i], deathY, WFUi.GOLD_DIM);
        int ry = deathY + 14, idx = 0;
        for (var e : s.defs.resourceNames.entrySet()) {
            if (ry > top + h - 14) break;
            String r = e.getKey();
            double a = s.amount(r), cap = s.capacity(r), p = s.producedPerMin(r), c = s.consumedPerMin(r), net = p - c;
            WFUi.rowBg(g, rx + 3, ry - 1, rw - 6, 13, idx++, false, WFUi.over(mx, my, rx + 3, ry - 1, rw - 6, 13));
            g.drawString(font, font.plainSubstrByWidth(e.getValue(), 106), col[0], ry + 2, WFUi.TX);
            WFUi.bar(g, col[1], ry + 4, 30, 4, cap <= 0 || cap > 1e6 ? 1 : a / cap, a < cap * 0.15 ? WFUi.BAD : a > cap * 0.9 ? WFUi.GOLD : WFUi.GOOD);
            g.drawString(font, cap > 1e6 ? String.valueOf((int) a) : (int) a + "/" + (int) cap, col[1] + 36, ry + 2, a < 1 ? WFUi.BAD : WFUi.TX);
            g.drawString(font, p > 0 ? String.format("+%.1f", p) : "-", col[2], ry + 2, p > 0 ? WFUi.GOOD : WFUi.OFF);
            g.drawString(font, c > 0 ? String.format("-%.1f", c) : "-", col[3], ry + 2, c > 0 ? WFUi.BAD : WFUi.OFF);
            g.drawString(font, (net > 0 ? "+" : "") + String.format("%.1f", net), col[4], ry + 2, net > 0.05 ? WFUi.GOOD : net < -0.05 ? WFUi.BAD : WFUi.MUTED);
            ry += 13;
        }
    }

    // ------------------------------------------------------------------ Здания

    private void buildings(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        int lw = 410, rx = x + lw + 8, rw = cw - lw - 8;
        WFUi.bevel(g, x, top, lw, h, true);
        String[] heads = {"ЗДАНИЕ", "СОСТОЯНИЕ", "ШТАТ", "КПД", "ПРИОР."};
        int[] col = {x + 8, x + 124, x + 214, x + 258, x + 306};
        for (int i = 0; i < heads.length; i++) g.drawString(font, heads[i], col[i], top + 6, WFUi.GOLD_DIM);
        int rows = (h - 22) / 14, ry = top + 19;
        scroll = Math.max(0, Math.min(Math.max(0, s.buildings.size() - rows), scroll));
        for (int k = scroll; k < s.buildings.size() && k < scroll + rows; k++) {
            Building b = s.buildings.get(k);
            var ch = s.chain(b);
            boolean sel = b.uid == selBuilding;
            WFUi.rowBg(g, x + 3, ry - 1, lw - 6, 14, k, sel, WFUi.over(mx, my, x + 3, ry - 1, lw - 6, 14));
            g.drawString(font, font.plainSubstrByWidth(b.def.name, 112), col[0], ry + 2, sel ? WFUi.GOLD : WFUi.TX);
            if (b.state == Building.State.BUILDING) WFUi.bar(g, col[1], ry + 4, 80, 5, b.progress / b.def.work, WFUi.GOLD);
            else g.drawString(font, font.plainSubstrByWidth(b.paused ? "пауза" : b.state == Building.State.PLANNED ? "ждёт" : b.status, 86), col[1], ry + 2, !ch.blocker.isEmpty() ? WFUi.BAD : WFUi.MUTED);
            if (ch.slots > 0) g.drawString(font, ch.staffed + "/" + ch.slots, col[2], ry + 2, ch.staffed < ch.slots ? WFUi.GOLD : WFUi.GOOD);
            if (b.state == Building.State.DONE && b.def.produces()) g.drawString(font, Math.round(ch.efficiency * 100) + "%", col[3], ry + 2, ch.efficiency > 0.7 ? WFUi.GOOD : ch.efficiency > 0 ? WFUi.GOLD : WFUi.BAD);
            g.drawString(font, String.valueOf(b.priority), col[4], ry + 2, WFUi.TX);
            final int rowBuildingId = b.uid;
            hit(x + 3, ry - 1, lw - 6, 14, () -> { selBuilding = rowBuildingId; selWorker = 0; selectedResidentId = ""; }, null, null);
            ry += 14;
        }
        if (s.buildings.isEmpty()) g.drawString(font, "Пока ничего нет: вкладка «Строить».", x + 8, top + 22, WFUi.MUTED);
        WFUi.scrollbar(g, x + lw - 5, top + 19, h - 22, s.buildings.size() * 14, scroll * 14);

        WFUi.bevel(g, rx, top, rw, h, true);
        Building b = s.building(selBuilding);
        if (b == null) { g.drawString(font, "Выберите здание.", rx + 8, top + 8, WFUi.MUTED); return; }
        var ch = s.chain(b);
        int ix = rx + 8, iw = rw - 16, cy = top + 7;
        g.drawString(font, b.def.name, ix, cy, WFUi.GOLD);
        cy += 13;
        if (!ch.bottleneck.isEmpty()) { g.drawString(font, font.plainSubstrByWidth(ch.bottleneck, iw), ix, cy, WFUi.BAD); cy += 12; }
        List<java.util.Map<String, Object>> tasks = clearanceTasks.getOrDefault(b.uid, List.of());
        if (!tasks.isEmpty()) {
            g.drawString(font, "РАСЧИСТКА ПЛОЩАДКИ", ix, cy, WFUi.GOLD_DIM); cy += 12;
            int shown = 0;
            for (java.util.Map<String, Object> task : tasks) {
                if (shown++ >= 3 || cy > top + h - 132) break;
                int workerId = task.get("worker_id") instanceof Number n ? n.intValue() : 0;
                int progress = task.get("progress") instanceof Number n ? Math.max(0, Math.min(100, n.intValue())) : 0;
                int priority = task.get("priority") instanceof Number n ? Math.max(1, Math.min(9, n.intValue())) : 5;
                String name = task.get("name") instanceof String value ? value : "Рабочий #" + workerId;
                String profession = task.get("profession") instanceof String value ? value : "специалист";
                String block = task.get("block") instanceof String value ? value : "препятствие";
                g.drawString(font, font.plainSubstrByWidth(name + " · " + profession + " · " + block, iw - 4), ix + 3, cy, WFUi.TX);
                cy += 10;
                WFUi.bar(g, ix + 3, cy, Math.max(30, iw - 6), 4, progress / 100.0, WFUi.GOLD); cy += 7;
                List<Integer> candidates = new ArrayList<>();
                if (task.get("replacement_candidates") instanceof List<?> rawCandidates)
                    for (Object candidate : rawCandidates) if (candidate instanceof Number n && n.intValue() > 0)
                        candidates.add(n.intValue());
                int controlW = Math.max(24, (iw - 12) / 4);
                final int siteId = b.uid, workerIdFinal = workerId;
                btn(g, ix + 3, cy, controlW, "Приор. −", priority > 1, mx, my,
                        () -> cmd.accept("wfsettle clearance priority " + siteId + " " + workerIdFinal + " " + (priority - 1)),
                        "Понизить приоритет расчистки");
                btn(g, ix + 5 + controlW, cy, controlW, "Приор. +", priority < 9, mx, my,
                        () -> cmd.accept("wfsettle clearance priority " + siteId + " " + workerIdFinal + " " + (priority + 1)),
                        "Повысить приоритет расчистки");
                btn(g, ix + 7 + controlW * 2, cy, controlW, "Передать", !candidates.isEmpty(), mx, my,
                        () -> cmd.accept("wfsettle clearance assign " + siteId + " " + workerIdFinal + " " + candidates.get(0)),
                        candidates.isEmpty() ? "Нет свободного подходящего специалиста" : "Передать задачу доступному специалисту");
                btn(g, ix + 9 + controlW * 3, cy, controlW, "Отмена", true, mx, my,
                        () -> cmd.accept("wfsettle clearance cancel " + siteId + " " + workerIdFinal),
                        "Отменить только это задание расчистки");
                cy += 17;
            }
        }
        String physical = constructionStatus.get(b.uid);
        if (physical != null) {
            String[] physicalLines = physical.split(" \\| ", -1);
            if (physicalLines.length > 0) {
                g.drawString(font, font.plainSubstrByWidth("ФИЗИЧЕСКАЯ СТРОЙКА: " + physicalLines[0], iw), ix, cy, WFUi.INFO);
                cy += 12;
            }
            for (int line = 1; line < physicalLines.length && cy < top + h - 104; line++) {
                String detail = physicalLines[line];
                int color = detail.startsWith("Расчистка:") ? WFUi.GOLD
                        : detail.startsWith("Строитель:") ? WFUi.MUTED : WFUi.INFO;
                g.drawString(font, font.plainSubstrByWidth(detail, iw), ix + 5, cy, color);
                cy += 11;
            }
        }
        for (var e : ch.in.entrySet()) { g.drawString(font, "- " + s.resourceName(e.getKey()) + String.format("  %.1f/мин", e.getValue()), ix, cy, WFUi.BAD); cy += 10; }
        for (var e : ch.out.entrySet()) { g.drawString(font, "+ " + s.resourceName(e.getKey()) + String.format("  %.1f/мин", e.getValue()), ix, cy, WFUi.GOOD); cy += 10; }
        cy += 3;
        g.drawString(font, "ПРОИЗВОДСТВО ВОЙСК", ix, cy, WFUi.GOLD_DIM);
        cy += 12;
        String selectedTemplate = b.unitTemplate().isBlank() ? "по умолчанию / выключено" : b.unitTemplate();
        g.drawString(font, font.plainSubstrByWidth("Шаблон: " + selectedTemplate, iw), ix, cy, WFUi.INFO);
        cy += 12;
        g.drawString(font, String.format("Цикл: %.1f сек. (0 = базовый)", b.unitCycleOverride), ix, cy, WFUi.MUTED);
        int bw = (iw - 6) / 3;
        int configY = cy + 5;
        final int selectedBuildingId = b.uid;
        btn(g, ix, configY, bw, "Шаблон ◀", !npcTemplates.isEmpty(), mx, my,
                () -> chooseNpcTemplate(selectedBuildingId, b.unitTemplate(), -1), "Предыдущий сохранённый шаблон NPC");
        btn(g, ix + bw + 3, configY, bw, "Шаблон ▶", !npcTemplates.isEmpty(), mx, my,
                () -> chooseNpcTemplate(selectedBuildingId, b.unitTemplate(), 1), "Следующий сохранённый шаблон NPC");
        btn(g, ix + (bw + 3) * 2, configY, bw, "Отключить", !b.unitTemplate().isBlank(), mx, my,
                () -> cmd.accept("wfsettle unittemplate " + selectedBuildingId + " none"), "Отключить пользовательский выпуск юнитов");
        int cycleY = configY + 18;
        btn(g, ix, cycleY, bw, "− 5 сек.", b.unitCycleOverride > 0.0D, mx, my,
                () -> cmd.accept("wfsettle unitcycle " + selectedBuildingId + " " + Math.max(0.0D, b.unitCycleOverride - 5.0D)), "Ускорить выпуск: уменьшить цикл на 5 секунд");
        btn(g, ix + bw + 3, cycleY, bw, "+ 5 сек.", b.cycle() < 86400.0D, mx, my,
                () -> cmd.accept("wfsettle unitcycle " + selectedBuildingId + " " + Math.min(86400.0D, (b.unitCycleOverride > 0.0D ? b.unitCycleOverride : b.cycle()) + 5.0D)), "Замедлить выпуск: увеличить цикл на 5 секунд");
        btn(g, ix + (bw + 3) * 2, cycleY, bw, "Сброс цикла", b.unitCycleOverride > 0.0D, mx, my,
                () -> cmd.accept("wfsettle unitcycle " + selectedBuildingId + " 0"), "Вернуть базовый цикл из определения здания");
        boolean productionBuildingReady = b.state == Building.State.DONE;
        btn(g, ix, cycleY + 19, iw, "Открыть военное производство",
                productionBuildingReady, mx, my,
                () -> cmd.accept("wftroops production " + s.id + " " + selectedBuildingId),
                "Каталог войск, кандидаты и очередь обучения этого здания.");
        int trainerY = cycleY + 38;
        java.util.Set<String> productionRoles = new java.util.TreeSet<>(b.def.jobs.keySet());
        productionRoles.addAll(b.productionStaffSlots.keySet());
        java.util.List<String> instructorRoles = productionRoles.stream().sorted().toList();
        g.drawString(font, "ПРОФИЛИ ПРОИЗВОДСТВА · " + b.productionProfiles.size(), ix, trainerY - 10, WFUi.GOLD_DIM);
        int trainerRows = 0;
        for (Worker candidate : s.workers) {
            if (candidate.building != 0 && candidate.building != selectedBuildingId) continue;
            if (trainerY > top + h - 82 || trainerRows >= 2) break;
            final int trainerWorkerId = candidate.id;
            for (String role : instructorRoles) {
                if (trainerY > top + h - 82) break;
                if (role.equals(candidate.workRole())) continue;
                String roleLabel = switch (role) {
                    case "stablehand" -> "конюх";
                    case "siege_engineer" -> "осадный инженер";
                    case "healer" -> "лекарь";
                    case "camel_handler" -> "погонщик верблюдов";
                    default -> role;
                };
                btn(g, ix, trainerY, iw, "Назначить " + roleLabel + ": #" + trainerWorkerId,
                        productionBuildingReady, mx, my,
                        () -> cmd.accept("wfsettle assign " + trainerWorkerId + " " + selectedBuildingId + " " + role),
                        "Назначить существующего жителя на профильную роль здания.");
                trainerY += 17;
            }
            trainerRows++;
        }
        int workerY = trainerY + 2;
        g.drawString(font, "РАБОЧАЯ БРИГАДА · " + s.assigned(selectedBuildingId).size(), ix, workerY, WFUi.GOLD_DIM);
        workerY += 12;
        for (Worker w : s.assigned(selectedBuildingId)) {
            if (workerY > top + h - 82) break;
            String liveStatus = w.status == null || w.status.isBlank() ? "ожидает" : w.status;
            String rowText = "#" + w.id + " " + w.name + " · " + s.defs.professionName(w.workRole());
            g.drawString(font, font.plainSubstrByWidth(rowText, Math.max(40, iw - 54)), ix, workerY, WFUi.TX);
            g.drawString(font, font.plainSubstrByWidth(liveStatus, 54), ix + iw - 54, workerY, WFUi.MUTED);
            final int workerId = w.id;
            btn(g, ix + iw - 48, workerY - 2, 46, "Снять", true, mx, my,
                    () -> cmd.accept("wfsettle unassign " + workerId),
                    "Снять именно этого работника с данного здания");
            workerY += 14;
        }
        int helpersShown = 0;
        for (Worker candidate : s.workers) {
            if (candidate.building == selectedBuildingId || !candidate.canPerform("builder")) continue;
            if (workerY > top + h - 82 || helpersShown >= 3) break;
            final int workerId = candidate.id;
            String label = "+ #" + workerId + " " + font.plainSubstrByWidth(candidate.name, Math.max(30, iw - 110));
            btn(g, ix, workerY - 2, iw, label + " → Строить",
                    true, mx, my, () -> cmd.accept("wfsettle queue-builder " + workerId + " " + selectedBuildingId),
                    "Добавить строителя на эту площадку или поставить её следующей в его очереди. Текущее здание и прогресс сохраняются.");
            workerY += 14;
            helpersShown++;
        }
        if (helpersShown == 0 && s.assigned(selectedBuildingId).isEmpty()) {
            g.drawString(font, "Нет свободных рабочих для назначения.", ix, workerY, WFUi.MUTED);
            workerY += 12;
        }
        int by = top + h - 40;

        btn(g, ix, by, bw, "Приоритет +", b.priority < 9, mx, my, () -> cmd.accept("wfsettle priority " + selectedBuildingId + " " + (b.priority + 1)), "Выше приоритет: раньше получает рабочих и материалы");
        btn(g, ix + bw + 3, by, bw, "Приоритет -", b.priority > 1, mx, my, () -> cmd.accept("wfsettle priority " + selectedBuildingId + " " + (b.priority - 1)), "Ниже приоритет");
        by += 18;
        boolean done = b.state == Building.State.DONE;
        btn(g, ix, by, bw, b.paused ? "Возобновить" : "Пауза", done, mx, my, () -> cmd.accept("wfsettle pause " + selectedBuildingId + " " + !b.paused), "Остановить или запустить производство");
        btn(g, ix + bw + 3, by, bw, "Снести", true, mx, my, () -> { cmd.accept("wfsettle cancel " + selectedBuildingId); selBuilding = 0; }, "Снести здание или отменить стройку");
    }

    private void chooseNpcTemplate(int buildingId, String current, int direction) {
        if (npcTemplates.isEmpty()) return;
        int currentIndex = npcTemplates.indexOf(current);
        int next = currentIndex < 0 ? (direction > 0 ? 0 : npcTemplates.size() - 1)
                : Math.floorMod(currentIndex + direction, npcTemplates.size());
        cmd.accept("wfsettle unittemplate " + buildingId + " " + npcTemplates.get(next));
    }

    private void btn(GuiGraphics g, int x, int y, int w, String label, boolean en, int mx, int my, Runnable r, String tip) {
        WFUi.button(g, font, x, y, w, 15, label, en, false, WFUi.over(mx, my, x, y, w, 15));
        hit(x, y, w, 15, en ? r : null, label, List.of(tip));
    }

    // ------------------------------------------------------------------ Люди

    private void people(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        int lw = 400, rx = x + lw + 8, rw = cw - lw - 8;
        WFUi.bevel(g, x, top, lw, h, true);
        String[] heads = {"ИМЯ", "ПРОФЕССИЯ", "РАБОТА", "СОСТОЯНИЕ"};
        int[] col = {x + 8, x + 110, x + 190, x + 300};
        for (int i = 0; i < heads.length; i++) g.drawString(font, heads[i], col[i], top + 6, WFUi.GOLD_DIM);
        int rows = (h - 22) / 14, ry = top + 19;
        scroll = Math.max(0, Math.min(Math.max(0, s.workers.size() - rows), scroll));
        for (int k = scroll; k < s.workers.size() && k < scroll + rows; k++) {
            Worker w = s.workers.get(k);
            boolean sel = w.id == selWorker;
            WFUi.rowBg(g, x + 3, ry - 1, lw - 6, 14, k, sel, WFUi.over(mx, my, x + 3, ry - 1, lw - 6, 14));
            g.drawString(font, font.plainSubstrByWidth(w.name, 98), col[0], ry + 2, sel ? WFUi.GOLD : WFUi.TX);
            g.drawString(font, font.plainSubstrByWidth(s.defs.professionName(w.profession), 76), col[1], ry + 2, WFUi.INFO);
            Building wb = s.building(w.building);
            g.drawString(font, font.plainSubstrByWidth(wb == null ? "свободен" : wb.def.name, 106), col[2], ry + 2, wb == null ? WFUi.OFF : WFUi.TX);
            g.drawString(font, font.plainSubstrByWidth(w.status, 96), col[3], ry + 2, WFUi.MUTED);
            final int id = w.id;
            hit(x + 3, ry - 1, lw - 6, 14, () -> { selWorker = id; selBuilding = 0; selectedResidentId = ""; }, null, null);
            ry += 14;
        }
        WFUi.scrollbar(g, x + lw - 5, top + 19, h - 22, s.workers.size() * 14, scroll * 14);

        WFUi.bevel(g, rx, top, rw, h, true);
        Worker w = s.worker(selWorker);
        if (w == null) { g.drawString(font, "Выберите жителя.", rx + 8, top + 8, WFUi.MUTED); return; }
        int ix = rx + 8, iw = rw - 16, cy = top + 7;
        g.drawString(font, w.name, ix, cy, WFUi.GOLD);
        cy += 16;
        if (!w.constructionQueue.isEmpty()) {
            g.drawString(font, "ОЧЕРЕДЬ СТРОИТЕЛЬСТВА", ix, cy, WFUi.GOLD_DIM);
            cy += 12;
            int shownQueue = 0;
            for (int queuedUid : w.constructionQueue) {
                if (shownQueue++ >= 3 || cy > top + h - 118) break;
                Building queued = s.building(queuedUid);
                String label = "#" + queuedUid + " " + (queued == null ? "площадка недоступна" : queued.def.name);
                g.drawString(font, font.plainSubstrByWidth(label, Math.max(30, iw - 94)), ix + 2, cy + 3, WFUi.TX);
                final int workerId = w.id, siteId = queuedUid;
                btn(g, ix + iw - 88, cy - 2, 48, "Срочно", true, mx, my,
                        () -> cmd.accept("wfsettle urgent-builder " + workerId + " " + siteId),
                        "Перейти на эту площадку сейчас, сохранив прерванную площадку в очереди");
                btn(g, ix + iw - 38, cy - 2, 38, "Убрать", true, mx, my,
                        () -> cmd.accept("wfsettle dequeue-builder " + workerId + " " + siteId),
                        "Удалить только эту будущую площадку из очереди");
                cy += 16;
            }
            if (w.constructionQueue.size() > 3) {
                g.drawString(font, "… ещё " + (w.constructionQueue.size() - 3), ix + 2, cy, WFUi.MUTED);
                cy += 12;
            }
        }
        g.drawString(font, "ПРОФЕССИЯ", ix, cy, WFUi.GOLD_DIM);
        cy += 12;
        for (Defs.Profession p : s.defs.professions.values()) {
            boolean on = p.id.equals(w.profession);
            WFUi.button(g, font, ix, cy, iw, 14, p.name, true, on, WFUi.over(mx, my, ix, cy, iw, 14));
            final String pid = p.id; final int id = w.id;
            hit(ix, cy, iw, 14, () -> cmd.accept("wfsettle profession " + id + " " + pid), null, null);
            cy += 16;
            if (cy > top + h - 92) break;
        }
        int assignY = top + h - 58;
        int activeBuilds = 0;
        for (Building building : s.buildings) {
            if (building.state != Building.State.BUILDING && building.state != Building.State.PLANNED) continue;
            if (assignY > top + h - 42) break;
            final int workerId = w.id, buildingId = building.uid;
            String label = "Строитель → #" + buildingId + " " + font.plainSubstrByWidth(building.def.name, Math.max(20, iw - 105));
            btn(g, ix, assignY, iw, label, true, mx, my,
                    () -> cmd.accept("wfsettle assign " + workerId + " " + buildingId + " builder"),
                    "Назначить этого NPC строителем. Дополнительные строители увеличивают физическую скорость, если могут добраться до следующего блока.");
            assignY += 17;
            activeBuilds++;
        }
        if (activeBuilds == 0 && w.building != 0) {
            final int id = w.id;
            btn(g, ix, top + h - 22, iw, "Освободить от работы", true, mx, my,
                    () -> cmd.accept("wfsettle unassign " + id), "Рабочий станет свободным");
        }
    }

    // ------------------------------------------------------------------ Строить

    private void build(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        int bw = Math.min(150, (cw - 12) / 3);
        btn(g, x, top, bw, constructionFree ? "Материалы: БЕСПЛАТНО" : "Материалы: нужны", true, mx, my,
                () -> cmd.accept("wfsettle construction " + (constructionFree ? "resources" : "free")),
                "Переключатель тестирования. Даже в бесплатном режиме NPC физически строят по чертежу.");
        btn(g, x + bw + 4, top, 104, "Обновить схемы", true, mx, my,
                () -> cmd.accept("wfsettle schem reload"), "Перечитать .litematic, .schem и .nbt из папок схем.");
        btn(g, x + bw + 112, top + 17, Math.max(80, cw - bw - 112), "＋ Создать своё здание",
                true, mx, my, () -> {
                    if (minecraft != null) minecraft.setScreen(new CustomBuildingScreen(this, cmd, schematicNames, raceNames, cultureNames));
                }, "Открыть редактор пользовательского здания. Сохранение выполняется в папку текущего мира.");
        btn(g, x + bw + 112, top, Math.max(80, cw - bw - 112), "Размещение: физический мир", false, mx, my,
                () -> {}, "Карта поселения служит обзором. Для свободного размещения используйте молоток на нижней панели: призрак перемещается по реальному рельефу Minecraft под лучом активной камеры.");
        int previewControlY = top + 34;
        int previewControlW = Math.max(72, (cw - 8) / 3);
        btn(g, x, previewControlY, previewControlW, "Призрак −/+",
                true, mx, my, () -> dev.worldforge.settle.mc.client.SettlePreviewRenderer.cycleGhostAlpha(),
                "Изменить и сохранить прозрачность модели призрака.");
        btn(g, x + previewControlW + 4, previewControlY, previewControlW, "Помехи −/+",
                true, mx, my, () -> dev.worldforge.settle.mc.client.SettlePreviewRenderer.cycleObstacleAlpha(),
                "Изменить и сохранить прозрачность красной подсветки препятствий.");
        btn(g, x + (previewControlW + 4) * 2, previewControlY, previewControlW, "Цветовая схема",
                true, mx, my, () -> dev.worldforge.settle.mc.client.SettlePreviewRenderer.cyclePalette(),
                "Переключить и сохранить палитру свободных блоков и препятствий.");
        g.drawString(font, dev.worldforge.settle.mc.client.SettlePreviewRenderer.settingsLabel(),
                x + 4, previewControlY + 16, WFUi.MUTED);
        if (!selectedBuildDef.isBlank()) {
            g.drawString(font, "Выбрано: " + font.plainSubstrByWidth(selectedBuildDef, Math.max(40, cw - 72)),
                    x + 4, top + h - 18, WFUi.GOLD);
            g.drawString(font, "Колесо: высота ±1 · Shift+ПКМ: поворот · молоток: размещение в мире.",
                    x + 4, top + h - 8, WFUi.MUTED);
        }

        int cx = x;
        List<String> cats = new ArrayList<>();
        cats.add("");
        for (String category : Defs.CATEGORIES)
            for (Defs.Building definition : s.defs.buildings.values())
                if (definition.category.equals(category) && !cats.contains(category)) cats.add(category);
        boolean hasSchematics = s.defs.buildings.values().stream().anyMatch(d -> d.blueprint != null && d.blueprint.startsWith("schem:"));
        if (hasSchematics && !cats.contains("schematic")) cats.add("schematic");
        cat = Math.min(cat, cats.size() - 1);
        for (int i = 0; i < cats.size(); i++) {
            String category = cats.get(i);
            String label = category.isEmpty() ? "Все" : category.equals("schematic") ? "Схемы" : Defs.categoryName(category);
            int width = font.width(label) + 14;
            WFUi.button(g, font, cx, top + 54, width, 14, label, true, i == cat, WFUi.over(mx, my, cx, top + 18, width, 14));
            final int selectedCategory = i;
            hit(cx, top + 54, width, 14, () -> { cat = selectedCategory; scroll = 0; }, null, null);
            cx += width + 3;
        }
        List<Defs.Building> list = new ArrayList<>();
        for (Defs.Building definition : s.defs.buildings.values()) {
            boolean schematic = definition.blueprint != null && definition.blueprint.startsWith("schem:");
            if (cats.get(cat).equals("schematic") ? schematic : cats.get(cat).isEmpty() || definition.category.equals(cats.get(cat)))
                list.add(definition);
        }
        int cardWidth = (cw - 8) / 2, cardHeight = 58, per = 2 * Math.max(1, (h - 98) / (cardHeight + 4));
        scroll = Math.max(0, Math.min(Math.max(0, (list.size() - 1) / 2 * 2), scroll));
        int rows = Math.max(1, (h - 98) / (cardHeight + 4));
        for (int i = scroll; i < list.size() && i < scroll + per; i++) {
            Defs.Building definition = list.get(i);
            int k = i - scroll, px = x + (k % 2) * (cardWidth + 8), py = top + 72 + (k / 2) * (cardHeight + 4);
            String error = null;
            for (String requirement : definition.requires) {
                Defs.Building required = s.defs.buildings.get(requirement);
                if (s.count(requirement, true) == 0) { error = "Нужно: " + (required == null ? requirement : required.name); break; }
            }
            if (error == null && definition.limit > 0 && s.count(definition.id, false) >= definition.limit) error = "Лимит: " + definition.limit;
            String lack = constructionFree ? null : s.missing(definition.cost);
            if (error == null && lack != null) error = "Не хватает: " + s.resourceName(lack).toLowerCase();
            boolean selected = definition.id.equals(selectedBuildDef);
            boolean hover = WFUi.over(mx, my, px, py, cardWidth, cardHeight);
            WFUi.bevel(g, px, py, cardWidth, cardHeight, !hover && !selected);
            if (selected) g.renderOutline(px, py, cardWidth, cardHeight, WFUi.GOLD);
            g.drawString(font, font.plainSubstrByWidth(definition.name, cardWidth - 50), px + 6, py + 5, selected ? WFUi.GOLD : WFUi.TX);
            g.drawString(font, definition.sizeX + "x" + definition.sizeZ, px + cardWidth - 6 - font.width(definition.sizeX + "x" + definition.sizeZ), py + 5, WFUi.OFF);
            int costX = px + 6, costY = py + 18;
            for (var cost : definition.cost.entrySet()) {
                String label = cost.getValue() + " " + s.resourceName(cost.getKey()).toLowerCase();
                g.drawString(font, label, costX, costY, constructionFree ? WFUi.MUTED
                        : s.amount(cost.getKey()) >= cost.getValue() ? WFUi.MUTED : WFUi.BAD);
                costX += font.width(label) + 7;
            }
            String detail = definition.blueprint != null && definition.blueprint.startsWith("schem:")
                    ? "Litematic: NPC укладывают блоки поэтапно" : "Работа: " + (int) definition.work + " · строители: " + definition.builders;
            g.drawString(font, font.plainSubstrByWidth(detail, cardWidth - 12), px + 6, py + 33, WFUi.INFO);
            g.drawString(font, error == null ? (selected ? "Выбрано · размещение через молоток в 3D-мире" : "Нажмите: выбрать") : error,
                    px + 6, py + 45, error == null ? (selected ? WFUi.GOLD : WFUi.GOOD) : WFUi.BAD);
            final String id = definition.id;
            final boolean canSelect = error == null;
            hit(px, py, cardWidth, cardHeight, () -> {
                if (canSelect) {
                    selectedBuildDef = id;
                    cmd.accept("wfsettle wand select " + id);
                }
            }, null, null);
        }
        if (list.isEmpty()) g.drawString(font, "Нет построек в этой категории. Для схем положите .litematic/.schem/.nbt в папку мира/worldforge/schematics.", x + 8, top + 48, WFUi.MUTED);
        if (!schematicNames.isEmpty()) {
            String names = String.join(", ", schematicNames);
            g.drawString(font, font.plainSubstrByWidth("Загруженные схемы: " + names, cw - 12), x + 4, top + h - 10, WFUi.MUTED);
        }
    }

    // ------------------------------------------------------------------ Торговля

    private String tradeRes = "";

    private void trade(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        WFUi.bevel(g, x, top, cw, h, true);
        boolean market = s.tradePerMin() > 0;
        g.drawString(font, "РЫНОК", x + 8, top + 6, WFUi.GOLD_DIM);
        String st = market ? "операций: " + (int) s.tradeLeft + " из " + (int) s.tradeCap() + "  (+" + Math.round(s.tradePerMin()) + "/мин)   серебро: " + (int) s.amount(Defs.SILVER) : "Нужен рынок с торговцами (вкладка «Строить»)";
        g.drawString(font, st, x + 60, top + 6, market ? WFUi.TX : WFUi.BAD);
        String[] heads = {"ТОВАР", "ЗАПАС", "ПОКУПКА", "ПРОДАЖА", "", "", "АВТО"};
        int[] col = {x + 8, x + 130, x + 190, x + 255, x + 320, x + 400, x + 480};
        for (int i = 0; i < heads.length; i++) g.drawString(font, heads[i], col[i], top + 22, WFUi.GOLD_DIM);
        int ry = top + 36, i = 0;
        for (var e : s.defs.resourceNames.entrySet()) {
            String r = e.getKey();
            if (r.equals(Defs.SILVER) || s.price(r) <= 0) continue;
            if (ry > top + h - 16) break;
            WFUi.rowBg(g, x + 3, ry - 1, cw - 6, 16, i++, false, WFUi.over(mx, my, x + 3, ry - 1, cw - 6, 16));
            g.drawString(font, e.getValue(), col[0], ry + 3, WFUi.TX);
            g.drawString(font, (int) s.amount(r) + "/" + (int) s.capacity(r), col[1], ry + 3, WFUi.TX);
            int tr = s.priceTrend(r);
            double fac = s.priceFactor(r);
            g.drawString(font, tr > 0 ? "\u2191" : tr < 0 ? "\u2193" : " ", col[2] - 8, ry + 3, tr > 0 ? WFUi.BAD : WFUi.GOOD);
            g.drawString(font, String.format("%.1f", s.buyPrice(r)), col[2], ry + 3, fac > 1.15 ? WFUi.BAD : WFUi.TX);
            g.drawString(font, String.format("%.1f", s.sellPrice(r)), col[3], ry + 3, WFUi.GOOD);
            final String res = r;
            boolean canBuy = market && s.tradeLeft >= 5 && s.amount(Defs.SILVER) >= s.buyPrice(r) * 5, canSell = market && s.tradeLeft >= 5 && s.amount(r) >= 5;
            btn(g, col[4], ry, 70, "Купить 5", canBuy, mx, my, () -> cmd.accept("wfsettle buy " + res + " 5"), "За " + Math.round(s.buyPrice(r) * 5) + " серебра");
            btn(g, col[5], ry, 70, "Продать 5", canSell, mx, my, () -> cmd.accept("wfsettle sell " + res + " 5"), "Выручка " + Math.round(s.sellPrice(r) * 5) + " серебра");
            String rule = s.autoSell.containsKey(r) ? "продавать > " + s.autoSell.get(r) : s.autoBuy.containsKey(r) ? "докупать до " + s.autoBuy.get(r) : "выкл";
            btn(g, col[6], ry, 130, rule, market, mx, my, () -> {
                if (s.autoSell.containsKey(res)) cmd.accept("wfsettle trade-auto " + res + " buy " + Math.max(20, (int) s.amount(res)));
                else if (s.autoBuy.containsKey(res)) cmd.accept("wfsettle trade-auto " + res + " off 0");
                else cmd.accept("wfsettle trade-auto " + res + " sell " + Math.max(50, (int) s.amount(res)));
            }, "Правило автоторговли: щелчок переключает продажу излишка, докупку и выключение");
            ry += 17;
        }
    }

    // ------------------------------------------------------------------ Бюджет

    private void budget(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        int lw = 300, rx = x + lw + 8, rw = cw - lw - 8;
        WFUi.bevel(g, x, top, lw, h, true);
        g.drawString(font, "КАЗНА", x + 8, top + 6, WFUi.GOLD_DIM);
        double net = s.taxPerMin() - s.upkeepPerMin();
        int cy = top + 20;
        WFUi.kv(g, font, x + 8, cy, lw - 16, 140, "Серебро", String.valueOf((int) s.amount(Defs.SILVER)), WFUi.TX); cy += 12;
        WFUi.kv(g, font, x + 8, cy, lw - 16, 140, "Налоги в минуту", String.format("+%.1f", s.taxPerMin()), WFUi.GOOD); cy += 12;
        WFUi.kv(g, font, x + 8, cy, lw - 16, 140, "Содержание зданий", String.format("-%.1f", s.upkeepPerMin()), WFUi.BAD); cy += 12;
        WFUi.kv(g, font, x + 8, cy, lw - 16, 140, "Итого (без торговли)", (net >= 0 ? "+" : "") + String.format("%.1f", net), net >= 0 ? WFUi.GOOD : WFUi.BAD); cy += 12;
        WFUi.kv(g, font, x + 8, cy, lw - 16, 140, "Фактически за минуту", (s.silverPerMin() >= 0 ? "+" : "") + String.format("%.1f", s.silverPerMin()), s.silverPerMin() >= 0 ? WFUi.GOOD : WFUi.BAD); cy += 20;
        g.drawString(font, "УРОВЕНЬ НАЛОГА", x + 8, cy, WFUi.GOLD_DIM); cy += 14;
        int bw = (lw - 16 - 9) / 4;
        for (int i = 0; i < 4; i++) {
            final int lv = i;
            int[] ap = {8, 3, 0, -10};
            WFUi.button(g, font, x + 8 + i * (bw + 3), cy, bw, 15, Settlement.TAX_NAMES[i], true, s.taxLevel == i, WFUi.over(mx, my, x + 8 + i * (bw + 3), cy, bw, 15));
            hit(x + 8 + i * (bw + 3), cy, bw, 15, () -> cmd.accept("wfsettle tax " + lv), Settlement.TAX_NAMES[i], List.of("Налоги x" + Settlement.TAX_MULT[i], "Настроение " + (ap[i] > 0 ? "+" : "") + ap[i]));
        }
        WFUi.bevel(g, rx, top, rw, h, true);
        g.drawString(font, "СОДЕРЖАНИЕ ПО ЗДАНИЯМ", rx + 8, top + 6, WFUi.GOLD_DIM);
        int ry = top + 20, i = 0;
        for (Building b : s.buildings) {
            if (b.def.upkeep <= 0 || ry > top + h - 14) continue;
            WFUi.rowBg(g, rx + 3, ry - 1, rw - 6, 13, i++, false, WFUi.over(mx, my, rx + 3, ry - 1, rw - 6, 13));
            g.drawString(font, font.plainSubstrByWidth(b.def.name, rw - 90), rx + 8, ry + 2, b.unpaid ? WFUi.BAD : WFUi.TX);
            String v = b.state == Building.State.DONE ? String.format("%.1f/мин", b.def.upkeep) : "ещё не построено";
            g.drawString(font, v, rx + rw - 8 - font.width(v), ry + 2, b.unpaid ? WFUi.BAD : WFUi.MUTED);
            ry += 13;
        }
        if (i == 0) g.drawString(font, "Зданий с содержанием пока нет.", rx + 8, top + 22, WFUi.MUTED);
    }

    // ------------------------------------------------------------------ Города

    private void cities(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        WFUi.bevel(g, x, top, cw, h, true);
        String[] keys = {"name", "pop", "approval", "silver", "silverNet", "foodNet", "defense", "wealth"};
        String[] heads = {"ГОРОД", "ЖИТЕЛИ", "НАСТР.", "СЕРЕБРО", "СЕРЕБРО/МИН", "ЕДА/МИН", "ОБОРОНА", "БОГАТСТВО"};
        int[] col = {x + 24, x + 170, x + 230, x + 290, x + 360, x + 440, x + 510, x + 570};
        for (int i = 0; i < heads.length; i++) {
            boolean on = citySort.equals(keys[i]);
            g.drawString(font, heads[i] + (on ? " \u25BC" : ""), col[i], top + 6, on ? WFUi.GOLD : WFUi.GOLD_DIM);
            final String k = keys[i];
            hit(col[i] - 2, top + 3, font.width(heads[i]) + 14, 12, () -> citySort = k, "Сортировать", List.of(heads[i]));
        }
        java.util.List<dev.worldforge.settle.CityRow> rows = new ArrayList<>(cities);
        rows.sort((a, b) -> switch (citySort) {
            case "name" -> a.name.compareToIgnoreCase(b.name);
            case "approval" -> Integer.compare(b.approval, a.approval);
            case "silver" -> Double.compare(b.silver, a.silver);
            case "silverNet" -> Double.compare(b.silverNet, a.silverNet);
            case "foodNet" -> Double.compare(b.foodNet, a.foodNet);
            case "defense" -> Double.compare(b.defense, a.defense);
            case "wealth" -> Double.compare(b.wealth, a.wealth);
            default -> Integer.compare(b.pop, a.pop);
        });
        int ry = top + 20, room = (h - 50 - 128) / 14;
        scroll = Math.max(0, Math.min(Math.max(0, rows.size() - room), scroll));
        for (int i = scroll; i < rows.size() && i < scroll + room; i++) {
            var r = rows.get(i);
            boolean cur = r.id.equals(s.id);
            WFUi.rowBg(g, x + 3, ry - 1, cw - 6, 14, i, cur, WFUi.over(mx, my, x + 3, ry - 1, cw - 6, 14));
            WFUi.dot(g, x + 8, ry + 3, 6, r.raid ? WFUi.BAD : r.approval < Settlement.APPROVAL_LEAVE_BELOW ? WFUi.BAD : r.approval < Settlement.APPROVAL_GROWTH_MIN ? WFUi.GOLD : WFUi.GOOD);
            g.drawString(font, font.plainSubstrByWidth(r.name, 140), col[0], ry + 2, cur ? WFUi.GOLD : WFUi.TX);
            g.drawString(font, r.pop + "/" + r.housing, col[1], ry + 2, r.pop >= r.housing ? WFUi.GOLD : WFUi.TX);
            g.drawString(font, String.valueOf(r.approval), col[2], ry + 2, r.approval < Settlement.APPROVAL_LEAVE_BELOW ? WFUi.BAD : r.approval < Settlement.APPROVAL_GROWTH_MIN ? WFUi.GOLD : WFUi.GOOD);
            g.drawString(font, String.valueOf((int) r.silver), col[3], ry + 2, r.silver < 5 ? WFUi.BAD : WFUi.TX);
            g.drawString(font, (r.silverNet >= 0 ? "+" : "") + String.format("%.1f", r.silverNet), col[4], ry + 2, r.silverNet >= 0 ? WFUi.GOOD : WFUi.BAD);
            g.drawString(font, (r.foodNet >= 0 ? "+" : "") + String.format("%.1f", r.foodNet), col[5], ry + 2, r.foodNet >= 0 ? WFUi.GOOD : WFUi.BAD);
            g.drawString(font, String.valueOf(Math.round(r.defense)) + (r.raid ? " !" : ""), col[6], ry + 2, r.raid ? WFUi.BAD : WFUi.TX);
            g.drawString(font, String.valueOf(Math.round(r.wealth)), col[7], ry + 2, WFUi.MUTED);
            final String id = r.id;
            hit(x + 3, ry - 1, cw - 6, 14, cur ? null : () -> cmd.accept("wfsettle view panel " + id),
                    r.name, List.of(r.season + ", зданий " + r.buildings, "Налог " + r.tax + ", набегов отбито " + r.repelled + ", потеряно " + r.lost, cur ? "Это окно открыто" : "Нажмите, чтобы открыть окно города"));
            ry += 14;
        }
        if (rows.isEmpty()) g.drawString(font, "Других поселений нет.", x + 8, top + 22, WFUi.MUTED);
        WFUi.scrollbar(g, x + cw - 5, top + 18, h - 56 - 128, rows.size() * 14, scroll * 14);
        double pop = 0, silver = 0, sn = 0;
        for (var r : rows) { pop += r.pop; silver += r.silver; sn += r.silverNet; }
        int fy = top + h - 22 - 128;
        g.fill(x + 6, fy - 4, x + cw - 6, fy - 3, WFUi.EDGE);
        g.drawString(font, "ВСЕГО  " + rows.size() + " " + (rows.size() == 1 ? "город" : "городов") + ", жителей " + (int) pop + ", серебра " + (int) silver + " (" + (sn >= 0 ? "+" : "") + String.format("%.1f", sn) + "/мин)", x + 8, fy + 2, WFUi.GOLD);

        // ---- торговые маршруты и подсказки
        int by = top + h - 124, bh = 118, half = cw / 2 - 6;
        java.util.Map<String, dev.worldforge.settle.CityRow> byId = new java.util.LinkedHashMap<>();
        for (var r : rows) byId.put(r.id, r);
        WFArt.ribbon(g, font, x + 4, by, half, "МАРШРУТЫ  (" + net.routes.size() + ")", WFUi.INFO);
        int my2 = by + 15, k = 0;
        for (var rt : net.routes.values()) {
            if (k++ >= 6) break;
            var a = byId.get(rt.from); var b = byId.get(rt.to);
            String res = s.defs.resourceNames.getOrDefault(rt.res, rt.res);
            g.drawString(font, font.plainSubstrByWidth((a == null ? rt.from : a.name) + " > " + (b == null ? rt.to : b.name) + ": " + res, half - 100), x + 8, my2, WFUi.TX);
            double inTransit = 0, routeProgress = 0, nextArrival = Double.POSITIVE_INFINITY;
            int routePoints = 0, activeShipments = 0;
            for (var shipment : net.shipments.values()) if (shipment.routeId == rt.id
                    && (shipment.status.equals("в пути") || shipment.status.equals("ожидает места")
                    || shipment.status.equals("ожидает расчёта"))) {
                inTransit += shipment.quantity;
                routeProgress = Math.max(routeProgress, shipment.progress());
                nextArrival = Math.min(nextArrival, shipment.remainingSeconds());
                routePoints = Math.max(routePoints, shipment.path().length);
                activeShipments++;
            }
            String eta = Double.isFinite(nextArrival) ? " · " + Math.max(1, (int)Math.ceil(nextArrival / 60)) + "м" : "";
            String st = inTransit > 0 ? "груз " + (int) inTransit + " · " + (int) (routeProgress * 100) + "%" + eta
                    : rt.status + ", " + (int) rt.carried + " ед.";
            g.drawString(font, font.plainSubstrByWidth(st, 90), x + half - 18 - Math.min(90, font.width(st)),
                    my2, inTransit > 0 ? WFUi.INFO : rt.status.equals("доставлен") ? WFUi.GOOD : WFUi.MUTED);
            final int rid = rt.id;
            WFUi.button(g, font, x + half - 12, my2 - 1, 11, 11, "x", true, false, WFUi.over(mx, my, x + half - 12, my2 - 1, 11, 11));
            List<String> routeDetails = new ArrayList<>();
            routeDetails.add("Прибыль: " + Math.round(rt.profit) + " серебра");
            routeDetails.add(inTransit > 0 ? "Отправлений: " + activeShipments + " · груз: " + (int) inTransit + " ед."
                    + " · макс. прогресс: " + (int) (routeProgress * 100) + "% · ближайшее прибытие: "
                    + (int) Math.ceil(nextArrival / 60) + " мин. · точек пути: " + routePoints
                    : "Доставлено всего: " + (int) rt.carried + " ед.");
            int shownShipments = 0;
            for (var shipment : net.shipments.values()) {
                if (shipment.routeId != rt.id || !(shipment.status.equals("в пути")
                        || shipment.status.equals("ожидает места") || shipment.status.equals("ожидает расчёта"))) continue;
                if (shownShipments++ >= 5) break;
                String cargoName = s.defs.resourceNames.getOrDefault(shipment.res, shipment.res);
                routeDetails.add("#" + shipment.id + " · " + (int) shipment.quantity + " " + cargoName
                        + " · " + (int) (shipment.progress() * 100) + "% · "
                        + Math.max(1, (int)Math.ceil(shipment.remainingSeconds() / 60)) + " мин."
                        + (shipment.physical() ? " · физический маршрут" : " · стратегическая доставка"));
            }
            if (activeShipments > 5) routeDetails.add("И ещё " + (activeShipments - 5) + " отправлений");
            hit(x + half - 12, my2 - 1, 11, 11, () -> cmd.accept("wfsettle route remove " + rid),
                    "Закрыть маршрут", routeDetails);
            my2 += 14;
        }
        if (net.routes.isEmpty()) g.drawString(font, "Маршрутов нет. Выберите справа выгодную пару.", x + 8, my2, WFUi.MUTED);
        int sx = x + half + 12, sw = cw - half - 18;
        WFArt.ribbon(g, font, sx - 4, by, sw + 4, "ВЫГОДНЫЕ ПАРЫ  (цена там выше, чем здесь)", WFUi.GOLD);
        java.util.List<Object[]> sug = new ArrayList<>();
        for (String[] candidate : dev.worldforge.settle.TradeNetwork.suggestions(rows, 24)) {
            boolean duplicate = false;
            for (var route : net.routes.values()) {
                if (route.from.equals(candidate[0]) && route.to.equals(candidate[1]) && route.res.equals(candidate[2])) {
                    duplicate = true;
                    break;
                }
            }
            if (duplicate) continue;
            var fromRow = byId.get(candidate[0]);
            var toRow = byId.get(candidate[1]);
            if (fromRow == null || toRow == null) continue;
            String resource = candidate[2];
            double ratio = toRow.prices.getOrDefault(resource, 0.0) / Math.max(0.0001, fromRow.prices.getOrDefault(resource, 0.0));
            sug.add(new Object[]{fromRow, toRow, resource, ratio});
        }
        int sy = by + 15;
        for (int i = 0; i < sug.size() && i < 6; i++) {
            var a = (dev.worldforge.settle.CityRow) sug.get(i)[0]; var b = (dev.worldforge.settle.CityRow) sug.get(i)[1];
            String res = (String) sug.get(i)[2]; double ratio = (double) sug.get(i)[3];
            WFUi.rowBg(g, sx, sy - 1, sw, 14, i, false, WFUi.over(mx, my, sx, sy - 1, sw, 14));
            g.drawString(font, font.plainSubstrByWidth(s.defs.resourceNames.getOrDefault(res, res) + ": " + a.name + " > " + b.name, sw - 54), sx + 4, sy + 2, WFUi.TX);
            String rs = "x" + String.format("%.1f", ratio);
            g.drawString(font, rs, sx + sw - 6 - font.width(rs), sy + 2, ratio > 1.6 ? WFUi.GOOD : WFUi.GOLD);
            final String fa = a.id, fb = b.id, fr = res;
            hit(sx, sy - 1, sw, 14, () -> cmd.accept("wfsettle route add " + fa + " " + fb + " " + fr + " 10"), "Открыть маршрут", List.of(a.prices.get(res) + " > " + b.prices.get(res) + " серебра", "10 единиц в минуту, нужны рынки в обоих городах"));
            sy += 14;
        }
        if (sug.isEmpty()) g.drawString(font, "Сейчас разницы в ценах нет.", sx + 4, sy + 2, WFUi.MUTED);
    }


    private static double visibleGridSpanX(double scale, int width) { return width / Math.max(0.0001, scale); }
    private static double visibleGridSpanZ(double scale, int height) { return height / Math.max(0.0001, scale); }

    // ------------------------------------------------------------------ Карта поселения
    // План строится только по авторитетным координатам зданий и жителей из Settlement.
    // Рельеф и дороги не рисуются искусственно: для них пока нет соответствующих данных карты.
    private void settlementMap(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        double minX = -24, maxX = 24, minZ = -24, maxZ = 24;
        for (Building b : s.buildings) {
            minX = Math.min(minX, b.x - b.def.sizeX / 2.0);
            maxX = Math.max(maxX, b.x + b.def.sizeX / 2.0);
            minZ = Math.min(minZ, b.z - b.def.sizeZ / 2.0);
            maxZ = Math.max(maxZ, b.z + b.def.sizeZ / 2.0);
        }
        for (Worker w : s.workers) {
            minX = Math.min(minX, w.x); maxX = Math.max(maxX, w.x);
            minZ = Math.min(minZ, w.z); maxZ = Math.max(maxZ, w.z);
        }
        for (SettlementMap.Cell cell : map.cells()) {
            minX = Math.min(minX, cell.x() - SettlementMap.CELL_SIZE / 2.0);
            maxX = Math.max(maxX, cell.x() + SettlementMap.CELL_SIZE / 2.0);
            minZ = Math.min(minZ, cell.z() - SettlementMap.CELL_SIZE / 2.0);
            maxZ = Math.max(maxZ, cell.z() + SettlementMap.CELL_SIZE / 2.0);
        }
        for (SettlementMap.Parcel parcel : map.parcels.values()) {
            minX = Math.min(minX, parcel.x); maxX = Math.max(maxX, parcel.x + parcel.width);
            minZ = Math.min(minZ, parcel.z); maxZ = Math.max(maxZ, parcel.z + parcel.depth);
        }
        for (SettlementMap.Warehouse warehouse : map.warehouses.values()) {
            minX = Math.min(minX, warehouse.x); maxX = Math.max(maxX, warehouse.x);
            minZ = Math.min(minZ, warehouse.z); maxZ = Math.max(maxZ, warehouse.z);
        }
        minX -= 10; maxX += 10; minZ -= 10; maxZ += 10;
        double spanX = Math.max(48, maxX - minX), spanZ = Math.max(48, maxZ - minZ);
        double baseScale = Math.min((cw - 24.0) / spanX, (h - 24.0) / spanZ);
        double scale = Math.max(0.02, baseScale * mapZoom);
        double worldCenterX = (minX + maxX) / 2.0, worldCenterZ = (minZ + maxZ) / 2.0;
        double centerScreenX = x + cw / 2.0, centerScreenY = top + h / 2.0;
        double originX = centerScreenX + mapPanX - worldCenterX * scale;
        double originY = centerScreenY + mapPanY - worldCenterZ * scale;
        mapOriginX = originX; mapOriginY = originY; mapScale = scale;
        mapAreaX = x; mapAreaY = top; mapAreaW = cw; mapAreaH = h;

        WFUi.bevel(g, x, top, cw, h, true);
        g.enableScissor(x + 2, top + 2, x + cw - 2, top + h - 2);
        g.fill(x + 2, top + 2, x + cw - 2, top + h - 2, 0xFF17231F);

        // Sampled world terrain, not a synthetic background. Elevation subtly shades the biome base.
        int minHeight = Integer.MAX_VALUE, maxHeight = Integer.MIN_VALUE;
        for (SettlementMap.Cell cell : map.cells()) { minHeight = Math.min(minHeight, cell.height); maxHeight = Math.max(maxHeight, cell.height); }
        double heightRange = Math.max(1, maxHeight - minHeight);
        for (SettlementMap.Cell cell : map.cells()) {
            int sx = (int) Math.round(originX + cell.x() * scale - SettlementMap.CELL_SIZE * scale / 2.0);
            int sy = (int) Math.round(originY + cell.z() * scale - SettlementMap.CELL_SIZE * scale / 2.0);
            int size = Math.max(1, (int) Math.ceil(SettlementMap.CELL_SIZE * scale));
            int color = cell.water ? 0xFF315F83 : cell.slope > 1.0 ? 0xFF6A5A45
                    : cell.fertility > 0.7 ? 0xFF456B48 : cell.fertility > 0.4 ? 0xFF53634A : 0xFF6C6549;
            if (!cell.water) {
                int shade = (int) Math.round((cell.height - minHeight) / heightRange * 36.0) - 18;
                int red = Math.max(0, Math.min(255, ((color >> 16) & 255) + shade));
                int green = Math.max(0, Math.min(255, ((color >> 8) & 255) + shade));
                int blue = Math.max(0, Math.min(255, (color & 255) + shade));
                color = 0xFF000000 | (red << 16) | (green << 8) | blue;
            }
            g.fill(sx, sy, sx + size, sy + size, color);
        }
        for (SettlementMap.Parcel parcel : map.parcels.values()) {
            int px = (int) Math.round(originX + parcel.x * scale);
            int pz = (int) Math.round(originY + parcel.z * scale);
            int pw = Math.max(1, (int) Math.round(parcel.width * scale));
            int ph = Math.max(1, (int) Math.round(parcel.depth * scale));
            int color = switch (parcel.zone) {
                case RESIDENTIAL -> 0x443E8BD0; case AGRICULTURE -> 0x4478B84C;
                case INDUSTRY -> 0x44B87942; case COMMERCE -> 0x44D6B64A;
                case CIVIC -> 0x448B75C4; case MILITARY -> 0x44C44B4B;
                case STORAGE -> 0x448B9299; case NONE -> 0x22000000;
            };
            g.fill(px, pz, px + pw, pz + ph, color);
            g.renderOutline(px, pz, pw, ph, 0x99D5D0B8);
        }
        // Spatial warehouses are separate from the settlement-wide inventory ledger.
        for (SettlementMap.Warehouse warehouse : map.warehouses.values()) {
            int wx = (int) Math.round(originX + warehouse.x * scale);
            int wz = (int) Math.round(originY + warehouse.z * scale);
            g.fill(wx - 4, wz - 4, wx + 5, wz + 5, 0xFFFFD36A);
            g.renderOutline(wx - 4, wz - 4, 9, 9, 0xFF4A3214);
            List<String> stock = new ArrayList<>();
            stock.add("Вместимость: " + Math.round(warehouse.capacity));
            for (var entry : warehouse.stock.entrySet()) stock.add(entry.getKey() + ": " + Math.round(entry.getValue()));
            hit(wx - 6, wz - 6, 12, 12, null, "Склад " + warehouse.id, stock);
        }

        for (SettlementMap.Road road : map.roads.values()) {
            for (int i = 1; i < road.path.size(); i++) {
                SettlementMap.Node a = road.path.get(i - 1), b = road.path.get(i);
                int ax = (int) Math.round(originX + (a.gx() * SettlementMap.CELL_SIZE + SettlementMap.CELL_SIZE / 2.0) * scale);
                int ay = (int) Math.round(originY + (a.gz() * SettlementMap.CELL_SIZE + SettlementMap.CELL_SIZE / 2.0) * scale);
                int bx = (int) Math.round(originX + (b.gx() * SettlementMap.CELL_SIZE + SettlementMap.CELL_SIZE / 2.0) * scale);
                int by = (int) Math.round(originY + (b.gz() * SettlementMap.CELL_SIZE + SettlementMap.CELL_SIZE / 2.0) * scale);
                int thickness = Math.max(2, (int) Math.ceil(scale * 2.2));
                g.fill(Math.min(ax,bx)-thickness/2, Math.min(ay,by)-thickness/2,
                        Math.max(ax,bx)+thickness/2+1, Math.max(ay,by)+thickness/2+1, 0xFFB49A70);
            }
        }

        // Масштабируемая координатная сетка помогает читать план и соотносить его с координатами мира.
        double rawStep = 48.0 / Math.max(0.0001, scale);
        double gridStep = Math.pow(2.0, Math.round(Math.log(rawStep) / Math.log(2.0)));
        gridStep = Math.max(4.0, Math.min(256.0, gridStep));
        while ((visibleGridSpanX(scale, cw) / gridStep) > 180 || (visibleGridSpanZ(scale, h) / gridStep) > 180) gridStep *= 2.0;
        double visibleMinX = (x + 2 - originX) / scale, visibleMaxX = (x + cw - 2 - originX) / scale;
        double visibleMinZ = (top + 2 - originY) / scale, visibleMaxZ = (top + h - 2 - originY) / scale;
        double firstGridX = Math.ceil(visibleMinX / gridStep) * gridStep;
        double firstGridZ = Math.ceil(visibleMinZ / gridStep) * gridStep;
        for (double wx = firstGridX; wx <= visibleMaxX; wx += gridStep) {
            int sx = (int) Math.round(originX + wx * scale);
            g.fill(sx, top + 2, sx + 1, top + h - 2, 0x332F5147);
        }
        for (double wz = firstGridZ; wz <= visibleMaxZ; wz += gridStep) {
            int sy = (int) Math.round(originY + wz * scale);
            g.fill(x + 2, sy, x + cw - 2, sy + 1, 0x332F5147);
        }

        // Центральные оси и отметка исходной точки поселения.
        int axisX = (int) Math.round(originX), axisY = (int) Math.round(originY);
        g.fill(axisX, top + 2, axisX + 1, top + h - 2, 0x665D8D78);
        g.fill(x + 2, axisY, x + cw - 2, axisY + 1, 0x665D8D78);

        // Settlement map is an overview only. Physical placement/ghost lives in the 3D Minecraft world
        // and is driven by the RTS camera ray; never draw or commit a building footprint on this 2D map.

        for (Building b : s.buildings) {
            int bw = Math.max(6, (int) Math.round(b.def.sizeX * scale));
            int bh = Math.max(6, (int) Math.round(b.def.sizeZ * scale));
            int bx = (int) Math.round(originX + b.x * scale - bw / 2.0);
            int by = (int) Math.round(originY + b.z * scale - bh / 2.0);
            boolean selected = b.uid == selBuilding;
            int fill = b.state == Building.State.DONE ? 0xFF496D58
                    : b.state == Building.State.BUILDING ? 0xFF9A713B : 0xFF625C4A;
            g.fill(bx, by, bx + bw, by + bh, fill);
            g.renderOutline(bx, by, bw, bh, selected ? WFUi.GOLD : 0xFFB7C5B7);
            if (bw >= 34 && bh >= 15) {
                String label = font.plainSubstrByWidth(b.def.name, Math.max(12, bw - 6));
                g.drawCenteredString(font, label, bx + bw / 2, by + (bh - 8) / 2, 0xFFF0F1E8);
            }
            final int uid = b.uid;
            hit(bx - 3, by - 3, bw + 6, bh + 6, () -> {
                selBuilding = uid;
                selWorker = 0;
                tab = 1;
                scroll = Math.max(0, s.buildings.indexOf(s.building(uid)));
            }, b.def.name, List.of("Координаты: " + b.x + ", " + b.z,
                    "Состояние: " + b.state, "Приоритет: " + b.priority,
                    "Нажмите, чтобы открыть здание"));
        }

        for (Worker w : s.workers) {
            int wx = (int) Math.round(originX + w.x * scale);
            int wy = (int) Math.round(originY + w.z * scale);
            boolean selected = w.id == selWorker;
            int color = selected ? WFUi.GOLD : w.moving ? 0xFF7ED7C1 : 0xFFE4D8B4;
            g.fill(wx - 3, wy - 3, wx + 4, wy + 4, 0xFF0A100E);
            g.fill(wx - 2, wy - 2, wx + 3, wy + 3, color);
            final int workerId = w.id;
            hit(wx - 5, wy - 5, 10, 10, () -> {
                selWorker = workerId;
                selBuilding = 0;
                tab = 2;
                scroll = Math.max(0, s.workers.indexOf(s.worker(workerId)));
            }, w.name, List.of("Профессия: " + s.defs.professionName(w.profession),
                    "Статус: " + (w.status.isBlank() ? "работает" : w.status),
                    "Координаты: " + Math.round(w.x) + ", " + Math.round(w.z),
                    "Нажмите, чтобы открыть жителя"));
        }
        g.disableScissor();

        String heading = "ПЛАН ПОСЕЛЕНИЯ";
        g.drawString(font, heading, x + 8, top + 7, WFUi.GOLD);
        String stats = s.buildings.size() + " зданий  ·  " + s.population() + " жителей  ·  "
                + s.workers.size() + " работников  ·  " + map.roads.size() + " дорог  ·  "
                + map.parcels.size() + " участков  ·  " + map.warehouses.size() + " складов";
        g.drawString(font, stats, x + cw - 8 - font.width(stats), top + 7, WFUi.MUTED);
        String hint = "Рельеф  ·  участки  ·  дороги  ·  ЛКМ + перетаскивание — перемещение  ·  выбор здания/жителя";
        g.drawString(font, font.plainSubstrByWidth(hint, cw - 16), x + 8, top + h - 12, WFUi.MUTED);
        String zoomLabel = Math.round(mapZoom * 100) + "%";
        g.drawString(font, zoomLabel, x + cw - 8 - font.width(zoomLabel), top + h - 12, WFUi.GOLD_DIM);
    }

    // ------------------------------------------------------------------ Каноническое население

    private void population(GuiGraphics g, int x, int top, int cw, int h, int mx, int my) {
        int lw = 400, rx = x + lw + 8, rw = cw - lw - 8;
        WFUi.bevel(g, x, top, lw, h, true);
        String[] heads = {"ИМЯ", "ВОЗРАСТ", "СТАДИЯ", "ПРОФЕССИЯ", "СТАТУС"};
        int[] col = {x + 8, x + 112, x + 164, x + 244, x + 326};
        for (int i = 0; i < heads.length; i++) g.drawString(font, heads[i], col[i], top + 6, WFUi.GOLD_DIM);
        int rows = (h - 22) / 14, ry = top + 19;
        residents.sort(java.util.Comparator.comparingInt((ResidentRow r) -> r.age).thenComparing(r -> r.name, String.CASE_INSENSITIVE_ORDER));
        scroll = Math.max(0, Math.min(Math.max(0, residents.size() - rows), scroll));
        for (int k = scroll; k < residents.size() && k < scroll + rows; k++) {
            ResidentRow resident = residents.get(k);
            boolean selected = resident.id.equals(selectedResidentId);
            WFUi.rowBg(g, x + 3, ry - 1, lw - 6, 14, k, selected, WFUi.over(mx, my, x + 3, ry - 1, lw - 6, 14));
            g.drawString(font, font.plainSubstrByWidth(resident.name, 100), col[0], ry + 2, selected ? WFUi.GOLD : WFUi.TX);
            g.drawString(font, String.valueOf(resident.age), col[1], ry + 2, WFUi.MUTED);
            String stage = switch (resident.stage) {
                case "INFANT" -> "младенец";
                case "CHILD" -> "ребёнок";
                case "ADOLESCENT" -> "подросток";
                case "ADULT" -> "взрослый";
                case "ELDER" -> "пожилой";
                default -> "—";
            };
            g.drawString(font, font.plainSubstrByWidth(stage, 76), col[2], ry + 2, resident.age < 18 ? WFUi.INFO : WFUi.TX);
            g.drawString(font, font.plainSubstrByWidth(resident.profession.isBlank() ? "—" : resident.profession, 78), col[3], ry + 2, WFUi.MUTED);
            String status = resident.working ? "работает" : "не занят";
            g.drawString(font, status, col[4], ry + 2, resident.working ? WFUi.GOOD : WFUi.OFF);
            hit(x + 3, ry - 1, lw - 6, 14, () -> {
                selectedResidentId = resident.id;
                selWorker = 0;
                selBuilding = 0;
            }, resident.name, List.of("Возраст: " + resident.age, "Стадия жизни: " + stage,
                    "Профессия: " + (resident.profession.isBlank() ? "не назначена" : resident.profession),
                    resident.working ? "Занят в рабочей силе поселения" : "Не является активным работником"));
            ry += 14;
        }
        WFUi.scrollbar(g, x + lw - 5, top + 19, h - 22, residents.size() * 14, scroll * 14);
        if (residents.isEmpty()) {
            String message = s.hasCanonicalPopulation()
                    ? "Канонический список жителей пока не передан клиенту."
                    : "Для этого поселения ещё не создан канонический реестр жителей.";
            g.drawString(font, font.plainSubstrByWidth(message, lw - 16), x + 8, top + 24, WFUi.MUTED);
        }
        long children = residents.stream().filter(r -> r.age < 18).count();
        long adults = residents.stream().filter(r -> r.age >= 18 && r.age < 60).count();
        long elders = residents.stream().filter(r -> r.age >= 60).count();
        long employed = residents.stream().filter(r -> r.working).count();
        WFUi.bevel(g, rx, top, rw, h, true);
        int ix = rx + 8, cy = top + 8;
        g.drawString(font, "СОСТАВ НАСЕЛЕНИЯ", ix, cy, WFUi.GOLD);
        cy += 20;
        WFUi.kv(g, font, ix, cy, rw - 16, 100, "Всего жителей", String.valueOf(s.population()), WFUi.INFO); cy += 15;
        WFUi.kv(g, font, ix, cy, rw - 16, 100, "В реестре", String.valueOf(residents.size()), WFUi.TX); cy += 15;
        WFUi.kv(g, font, ix, cy, rw - 16, 100, "Дети и подростки", String.valueOf(children), WFUi.INFO); cy += 15;
        WFUi.kv(g, font, ix, cy, rw - 16, 100, "Взрослые", String.valueOf(adults), WFUi.TX); cy += 15;
        WFUi.kv(g, font, ix, cy, rw - 16, 100, "Пожилые", String.valueOf(elders), WFUi.MUTED); cy += 15;
        WFUi.kv(g, font, ix, cy, rw - 16, 100, "Работают", String.valueOf(s.workers.size()), WFUi.GOOD); cy += 15;
        WFUi.kv(g, font, ix, cy, rw - 16, 100, "Не работают", String.valueOf(Math.max(0, s.population() - s.workers.size())), WFUi.OFF);
        cy += 26;
        g.drawString(font, "ЕДИНАЯ ИДЕНТИЧНОСТЬ", ix, cy, WFUi.GOLD_DIM);
        cy += 13;
        g.drawString(font, "Житель остаётся одним Character", ix, cy, WFUi.MUTED);
        cy += 11;
        g.drawString(font, "при смене профессии, службы и места.", ix, cy, WFUi.MUTED);
        if (employed != s.workers.size()) {
            cy += 18;
            g.drawString(font, "Синхронизация списка работников ожидается.", ix, cy, WFUi.GOLD);
        }
    }

    // ------------------------------------------------------------------ Журнал

    private void journal(GuiGraphics g, int x, int top, int cw, int h) {
        WFUi.bevel(g, x, top, cw, h, true);
        List<String> lines = new ArrayList<>(s.log);
        java.util.Collections.reverse(lines);
        int room = (h - 12) / 11;
        scroll = Math.max(0, Math.min(Math.max(0, lines.size() - room), scroll));
        int y = top + 7;
        for (int i = scroll; i < lines.size() && i < scroll + room; i++) { g.drawString(font, font.plainSubstrByWidth(lines.get(i), cw - 24), x + 8, y, WFUi.MUTED); y += 11; }
        if (lines.isEmpty()) g.drawString(font, "Журнал пуст.", x + 8, top + 8, WFUi.MUTED);
        WFUi.scrollbar(g, x + cw - 5, top + 4, h - 8, lines.size() * 11, scroll * 11);
    }

    /** In-game authoring form for one world-local building definition. */
    private static final class CustomBuildingScreen extends Screen {
        private static CustomBuildingScreen active;
        private final SettleScreen parent;
        private final Consumer<String> command;
        private final List<String> availableSchematics, raceOptions, cultureOptions;
        private final List<EditBox> fields = new ArrayList<>();
        private String selectedCategory = "other", selectedSchematic = "", selectedStructureClass = "custom";
        private String selectedRace = "", selectedCulture = "", status = "";
        private String pendingRequest = "";

        private CustomBuildingScreen(SettleScreen parent, Consumer<String> command, List<String> schematics,
                                     List<String> races, List<String> cultures) {
            super(Component.literal("Редактор пользовательского здания"));
            this.parent = parent; this.command = command;
            this.availableSchematics = schematics == null ? List.of() : schematics.stream()
                    .filter(v -> v != null && !v.isBlank()).distinct().sorted().toList();
            this.raceOptions = options(races); this.cultureOptions = options(cultures);
            if (!availableSchematics.isEmpty()) selectedSchematic = availableSchematics.get(0);
            active = this;
        }

        private static List<String> options(List<String> source) {
            List<String> values = new ArrayList<>(); values.add("");
            if (source != null) source.stream().filter(v -> v != null && !v.isBlank()).distinct().sorted().forEach(values::add);
            return List.copyOf(values);
        }

        static void result(String request, boolean success, String message) {
            CustomBuildingScreen editor = active;
            if (editor == null || !editor.pendingRequest.equals(request)) return;
            editor.pendingRequest = "";
            editor.status = (success ? "Успешно: " : "Ошибка сервера: ") + message;
        }

        @Override protected void init() {
            fields.clear();
            int left = Math.max(12, (width - 360) / 2), y = 38;
            String[][] defaults = {{"ID", "custom_building"}, {"Название", "Моё здание"},
                    {"Эпоха (ID; пусто — любая)", ""},
                    {"Профили производства (ID через запятую)", ""}};
            for (String[] entry : defaults) {
                addRenderableWidget(new StringWidget(left, y - 10, 360, 9, Component.literal(entry[0]), font));
                EditBox box = new EditBox(font, left, y, 360, 16, Component.literal(entry[0]));
                box.setMaxLength(entry[0].equals("Название") ? 80 : 128); box.setValue(entry[1]);
                addRenderableWidget(box); fields.add(box); y += 27;
            }
            addRenderableWidget(CycleButton.<String>builder(v -> Component.literal(v.isBlank() ? "Любая раса" : v))
                    .withValues(raceOptions).withInitialValue(selectedRace)
                    .create(left, y, 360, 19, Component.literal("Совместимая раса"), (button, value) -> selectedRace = value));
            y += 23;
            addRenderableWidget(CycleButton.<String>builder(v -> Component.literal(v.isBlank() ? "Любая культура" : v))
                    .withValues(cultureOptions).withInitialValue(selectedCulture)
                    .create(left, y, 360, 19, Component.literal("Совместимая культура"), (button, value) -> selectedCulture = value));
            y += 23;
            addRenderableWidget(CycleButton.<String>builder(v -> Component.literal(Defs.categoryName(v)))
                    .withValues(Defs.CATEGORIES).withInitialValue(selectedCategory)
                    .create(left, y, 360, 19, Component.literal("Категория"), (button, value) -> selectedCategory = value));
            y += 23;
            if (availableSchematics.isEmpty()) {
                addRenderableWidget(Button.builder(Component.literal("Схемы не найдены — перечитайте библиотеку"), button -> {})
                        .bounds(left, y, 360, 19).build());
            } else {
                addRenderableWidget(CycleButton.<String>builder(Component::literal)
                        .withValues(availableSchematics).withInitialValue(selectedSchematic)
                        .create(left, y, 360, 19, Component.literal("Схема"), (button, value) -> selectedSchematic = value));
            }
            y += 23;
            List<String> classes = parent.s.defs.buildings.values().stream().map(d -> d.structureClass)
                    .filter(v -> v != null && !v.isBlank()).distinct().sorted()
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
            if (!classes.contains("custom")) classes.add(0, "custom");
            if (!classes.contains(selectedStructureClass)) selectedStructureClass = classes.get(0);
            addRenderableWidget(CycleButton.<String>builder(Component::literal)
                    .withValues(classes).withInitialValue(selectedStructureClass)
                    .create(left, y, 360, 19, Component.literal("Тип сооружения"), (button, value) -> selectedStructureClass = value));
            y += 25;
            addRenderableWidget(Button.builder(Component.literal("Сохранить в мир и добавить в каталог"),
                    button -> save()).bounds(left, y, 360, 20).build());
            addRenderableWidget(Button.builder(Component.literal("Назад"),
                    button -> minecraft.setScreen(parent)).bounds(left, y + 24, 360, 18).build());
            setInitialFocus(fields.get(0));
        }

        private void save() {
            if (!pendingRequest.isBlank()) { status = "Дождитесь ответа сервера по предыдущему запросу."; return; }
            String id = fields.get(0).getValue().trim(), name = fields.get(1).getValue().trim(), era = fields.get(2).getValue().trim();
            if (!id.matches("[a-z0-9][a-z0-9_.-]{1,63}")) { status = "Ошибка: неверный ID (2–64 символа a-z, 0-9, _, . или -)."; return; }
            if (name.isBlank() || name.length() > 80) { status = "Ошибка: название должно содержать 1–80 символов."; return; }
            if (availableSchematics.isEmpty() || selectedSchematic.isBlank()) { status = "Ошибка: библиотека схем пуста."; return; }
            Map<String, Object> definition = new java.util.LinkedHashMap<>();
            definition.put("name", name); definition.put("category", selectedCategory);
            definition.put("structure_class", selectedStructureClass); definition.put("blueprint", "schem:" + selectedSchematic);
            if (!selectedRace.isBlank()) definition.put("race_compatibility", List.of(selectedRace));
            if (!selectedCulture.isBlank()) definition.put("culture_compatibility", List.of(selectedCulture));
            if (!era.isBlank()) definition.put("era_compatibility", List.of(era));
            List<String> productionProfiles = java.util.Arrays.stream(fields.get(3).getValue().split("[,;\\s]+"))
                    .map(String::trim).filter(value -> !value.isBlank()).distinct().toList();
            if (!productionProfiles.isEmpty()) definition.put("production_profiles", productionProfiles);
            String payload = dev.worldforge.mod.Json.write(Map.of("buildings", Map.of(id, definition)));
            pendingRequest = java.util.UUID.randomUUID().toString().replace("-", "");
            command.accept("wfsettle custombuilding_json " + pendingRequest + " " + payload);
            status = "Отправлено на серверную проверку…";
        }

        @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            renderBackground(graphics); super.render(graphics, mouseX, mouseY, partialTick);
            graphics.drawCenteredString(font, title, width / 2, 18, 0xFFFFFF);
            if (!status.isBlank()) graphics.drawCenteredString(font, Component.literal(status), width / 2, height - 36,
                    status.startsWith("Ошибка") ? 0xFF5555 : 0xA0D8A0);
            graphics.drawCenteredString(font, Component.literal("Пустое значение совместимости означает «любая»."),
                    width / 2, height - 20, 0xA0A0A0);
        }

        @Override public void onClose() { if (active == this) active = null; super.onClose(); }
        @Override public boolean isPauseScreen() { return false; }
    }

    public static void applyCustomBuildingResult(String request, boolean success, String message) {
        CustomBuildingScreen.result(request, success, message);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        float scale = uiScale();
        mx = toUiX(mx, scale);
        my = toUiY(my, scale);
        if (WFUi.editorMouseClicked("wf_settlements",mx,my,button)) return true;
        if (button == 0) {
            for (int i = hits.size() - 1; i >= 0; i--) {
                Object[] h = hits.get(i);
                int[] hb=WFUi.adjustHitBounds("wf_settlements",(int)h[0],(int)h[1],(int)h[2],(int)h[3]);
                if (WFUi.over((int) mx, (int) my, hb[0], hb[1], hb[2], hb[3]) && h[4] != null) {
                    ((Runnable) h[4]).run();
                    mapDragging = false;
                    return true;
                }
            }
        }
        if (tab == 8 && button == 0) {
            // Map clicks pan/select the overview only; they are never world placement coordinates.
            int x = 10, top = 44, cw = W - 20, h = H - 54;
            if (WFUi.over((int) mx, (int) my, x, top, cw, h)) {
                mapDragging = true;
                mapLastX = (int) mx;
                mapLastY = (int) my;
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseDragged(double mx, double my, int button, double dx, double dy) {
        float scale = uiScale();
        mx = toUiX(mx, scale);
        my = toUiY(my, scale);
        if (WFUi.editorMouseDragged("wf_settlements",mx,my)) return true;
        if (mapDragging && tab == 8 && button == 0) {
            mapPanX += mx - mapLastX;
            mapPanY += my - mapLastY;
            mapLastX = (int) mx;
            mapLastY = (int) my;
            return true;
        }
        return super.mouseDragged(mx, my, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        float scale = uiScale();
        mx = toUiX(mx, scale);
        my = toUiY(my, scale);
        if (WFUi.editorMouseReleased("wf_settlements")) return true;
        if (button == 0) mapDragging = false;
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean keyPressed(int key,int scan,int mods) {
        if(WFUi.editorKeyPressed("wf_settlements",key,mods))return true;
        return super.keyPressed(key,scan,mods);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double d) {
        float scale = uiScale();
        mx = toUiX(mx, scale);
        my = toUiY(my, scale);
        if (tab == 8) {
            int x = 10, top = 44, cw = W - 20, h = H - 54;
            if (WFUi.over((int) mx, (int) my, x, top, cw, h)) {
                double next = Math.max(0.5, Math.min(4.0, mapZoom * Math.exp(d * 0.18)));
                double ratio = next / mapZoom;
                double cx = x + cw / 2.0, cy = top + h / 2.0;
                mapPanX = (mx - cx) - (mx - cx - mapPanX) * ratio;
                mapPanY = (my - cy) - (my - cy - mapPanY) * ratio;
                mapZoom = next;
                return true;
            }
        }
        scroll = Math.max(0, scroll - (int) Math.signum(d) * (tab == 3 ? 2 : 1));
        return true;
    }
}
