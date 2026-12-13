package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.client.ClientViews;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Staff view for the canonical strategic army -> corps -> division -> squad hierarchy. */
public final class ArmyStaffScreen extends Screen {
    private record SquadRow(String id, String name, int count, String formation, String stance, String order, String leader, double morale, boolean routed, double x, double z) {}
    private static final class DivisionRow {
        String id, name, commander;
        final List<SquadRow> squads = new ArrayList<>();
    }
    private static final class CorpsRow {
        String id, name, commander;
        final List<SquadRow> squads = new ArrayList<>();
        final List<DivisionRow> divisions = new ArrayList<>();
    }
    private static final class ArmyRow {
        int id;
        String name, realm, commander;
        final List<CorpsRow> corps = new ArrayList<>();
    }

    private final List<ArmyRow> armies = new ArrayList<>();
    private int armyIndex, corpsIndex, divisionIndex;
    private int selectedLevel = 3; // 0 army, 1 corps, 2 division, 3 squad
    private String selectedSquad = "";
    private EditBox nameBox, characterBox, xBox, zBox;
    private String nameValue = "", characterValue = "", xValue = "0", zValue = "0";
    private String message = "Выберите подразделение в дереве штаба.";
    private int scroll;

    public ArmyStaffScreen(String payload) {
        super(Component.literal("MAQAN · Штаб армии"));
        try {
            Object parsed = Json.parse(payload == null ? "{}" : payload);
            if (parsed instanceof Map<?, ?> root && root.get("armies") instanceof List<?> rows) {
                for (Object item : rows) if (item instanceof Map<?, ?> map) {
                    ArmyRow army = new ArmyRow();
                    army.id = integer(map.get("armyId"));
                    army.name = string(map.get("name"));
                    army.realm = string(map.get("realm"));
                    army.commander = string(map.get("commander"));
                    if (map.get("corps") instanceof List<?> corpsRows) for (Object c : corpsRows) {
                        if (!(c instanceof Map<?, ?> cm)) continue;
                        CorpsRow corps = new CorpsRow();
                        corps.id = string(cm.get("id")); corps.name = string(cm.get("name"));
                        corps.commander = string(cm.get("commander"));
                        readSquads(cm.get("squads"), corps.squads);
                        if (cm.get("divisions") instanceof List<?> divRows) for (Object d : divRows) {
                            if (!(d instanceof Map<?, ?> dm)) continue;
                            DivisionRow division = new DivisionRow();
                            division.id = string(dm.get("id")); division.name = string(dm.get("name"));
                            division.commander = string(dm.get("commander"));
                            readSquads(dm.get("squads"), division.squads);
                            corps.divisions.add(division);
                        }
                        army.corps.add(corps);
                    }
                    armies.add(army);
                }
            }
        } catch (RuntimeException malformed) {
            message = "Не удалось прочитать структуру штаба.";
        }
    }

    public static void open(String payload) {
        net.minecraft.client.Minecraft.getInstance().setScreen(new ArmyStaffScreen(payload));
    }

    private static void readSquads(Object raw, List<SquadRow> out) {
        if (raw instanceof List<?> rows) for (Object row : rows) {
            if (row instanceof String id) out.add(new SquadRow(id, id, 0, "", "", "Нет данных", "", 0, false, 0, 0));
            else if (row instanceof Map<?, ?> m) out.add(new SquadRow(string(m.get("id")), string(m.get("name")),
                    integer(m.get("n")), string(m.get("formation")), string(m.get("stance")),
                    string(m.get("order")), string(m.get("leader")),
                    m.get("morale") instanceof Number n ? n.doubleValue() : 0,
                    Boolean.TRUE.equals(m.get("routed")),
                    m.get("x") instanceof Number n ? n.doubleValue() : 0,
                    m.get("z") instanceof Number n ? n.doubleValue() : 0));
        }
    }
    private static String string(Object value) { return value instanceof String s ? s : ""; }
    private static int integer(Object value) { return value instanceof Number n ? n.intValue() : 0; }
    private ArmyRow army() { return armies.isEmpty() ? null : armies.get(Math.floorMod(armyIndex, armies.size())); }
    private CorpsRow corps() { ArmyRow a = army(); return a == null || a.corps.isEmpty() ? null : a.corps.get(Math.floorMod(corpsIndex, a.corps.size())); }
    private DivisionRow division() { CorpsRow c = corps(); return c == null || c.divisions.isEmpty() ? null : c.divisions.get(Math.floorMod(divisionIndex, c.divisions.size())); }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() { rebuild(); }

    private void rebuild() {
        clearWidgets();
        int panelX = Math.max(8, width / 2 - 310), panelY = Math.max(8, height / 2 - 205);
        int right = panelX + 405;
        int rowY = panelY + 32;
        nameBox = new EditBox(font, right + 8, rowY + 19, 190, 20, Component.literal("Название"));
        nameBox.setMaxLength(64); nameBox.setValue(nameValue);
        nameBox.setResponder(v -> nameValue = v); addRenderableWidget(nameBox);
        characterBox = new EditBox(font, right + 8, rowY + 66, 190, 20, Component.literal("Character globalId"));
        characterBox.setMaxLength(128); characterBox.setValue(characterValue);
        characterBox.setResponder(v -> characterValue = v); addRenderableWidget(characterBox);
        addRenderableWidget(Button.builder(Component.literal("Создать корпус"), b -> create("corps"))
                .bounds(right + 8, rowY + 104, 190, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Создать дивизию"), b -> create("division"))
                .bounds(right + 8, rowY + 128, 190, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Назначить командира"), b -> appoint())
                .bounds(right + 8, rowY + 152, 190, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Включить отряд в дивизию"), b -> assignSquad())
                .bounds(right + 8, rowY + 176, 190, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Обновить штаб"), b -> refresh())
                .bounds(right + 8, rowY + 202, 190, 20).build());
        xBox = new EditBox(font, right + 8, rowY + 252, 90, 20, Component.literal("X"));
        xBox.setMaxLength(16); xBox.setValue(xValue); xBox.setResponder(v -> xValue = v); addRenderableWidget(xBox);
        zBox = new EditBox(font, right + 108, rowY + 252, 90, 20, Component.literal("Z"));
        zBox.setMaxLength(16); zBox.setValue(zValue); zBox.setResponder(v -> zValue = v); addRenderableWidget(zBox);
        addRenderableWidget(Button.builder(Component.literal("Марш"), b -> issueOrder("MOVE"))
                .bounds(right + 8, rowY + 276, 90, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Удерживать"), b -> issueOrder("HOLD"))
                .bounds(right + 108, rowY + 276, 90, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Атака по пути"), b -> issueOrder("ATTACK_MOVE"))
                .bounds(right + 8, rowY + 300, 90, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Отступить"), b -> issueOrder("RETREAT"))
                .bounds(right + 108, rowY + 300, 90, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), b -> onClose())
                .bounds(right + 8, rowY + 326, 190, 20).build());
    }

    private void refresh() { ClientViews.command("wftroops staff"); }

    private void issueOrder(String kind) {
        try {
            double x = Double.parseDouble(xValue.trim());
            double z = Double.parseDouble(zValue.trim());
            if (!Double.isFinite(x) || !Double.isFinite(z)) throw new NumberFormatException();
            String level, id;
            if (selectedLevel == 0 && army() != null) { level = "army"; id = Integer.toString(army().id); }
            else if (selectedLevel == 1 && corps() != null) { level = "corps"; id = corps().id; }
            else if (selectedLevel == 2 && division() != null) { level = "division"; id = division().id; }
            else { message = "Выберите армию, корпус или дивизию для приказа."; return; }
            ClientViews.command("wftroops stafforder " + level + " " + id + " " + kind + " "
                    + x + " " + z + " false");
            message = "Приказ " + kind + " передан серверу для уровня " + level + ".";
        } catch (NumberFormatException invalid) {
            message = "Координаты X/Z должны быть числами.";
        }
    }

    private SquadRow selectedSquadRow() {
        if (selectedSquad.isBlank()) return null;
        for (SquadRow row : corps() == null ? List.<SquadRow>of() : corps().squads)
            if (row.id.equals(selectedSquad)) return row;
        for (DivisionRow row : corps() == null ? List.<DivisionRow>of() : corps().divisions)
            for (SquadRow squad : row.squads) if (squad.id.equals(selectedSquad)) return squad;
        return null;
    }

    private void create(String level) {
        String name = nameValue.trim();
        if (name.isBlank()) { message = "Введите название подразделения."; return; }
        if ("corps".equals(level)) {
            ArmyRow a = army();
            if (a == null) { message = "Сначала выберите армию."; return; }
            ClientViews.command("wftroops corps create " + a.id + " " + quote(name));
        } else {
            CorpsRow c = corps();
            if (c == null) { message = "Сначала выберите корпус."; return; }
            ClientViews.command("wftroops division create " + c.id + " " + quote(name));
        }
        message = "Команда отправлена серверу. Обновите штаб после подтверждения.";
    }
    private void assignSquad() {
        DivisionRow d = division();
        if (d == null || selectedSquad.isBlank()) {
            message = "Выберите отряд и целевую дивизию.";
            return;
        }
        ClientViews.command("wftroops division assign " + d.id + " " + selectedSquad);
        message = "Перевод отряда отправлен серверу; права и принадлежность проверяются сервером.";
    }
    private void appoint() {
        String id = characterValue.trim();
        if (id.isBlank()) { message = "Введите globalId канонического персонажа."; return; }
        if (selectedLevel == 2) {
            DivisionRow d = division();
            if (d == null) { message = "Выберите дивизию."; return; }
            ClientViews.command("wftroops division commander " + d.id + " " + id);
        } else if (selectedLevel == 1) {
            CorpsRow c = corps();
            if (c == null) { message = "Выберите корпус."; return; }
            ClientViews.command("wftroops commander corps " + c.id + " " + id);
        } else if (selectedLevel == 0) {
            ArmyRow a = army();
            if (a == null) { message = "Выберите армию."; return; }
            ClientViews.command("wftroops commander army " + a.id + " " + id);
        } else {
            message = "Командир отряда назначается через карточку отряда.";
            return;
        }
        message = "Назначение отправлено серверу; личность и государство проверяются сервером.";
    }
    private static String quote(String value) { return value; }

    @Override public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        int x = Math.max(8, width / 2 - 310), y = Math.max(8, height / 2 - 205);
        int w = Math.min(620, width - 16), h = Math.min(410, height - 16), rx = x + 405;
        g.fill(x, y, x + w, y + h, 0xF0111925);
        g.fill(x, y, x + w, y + 2, 0xFFD4AE6C);
        g.drawString(font, "ШТАБ · АРМИЯ / КОРПУС / ДИВИЗИЯ / ОТРЯД", x + 10, y + 10, 0xFFF0D8A2);
        g.fill(x + 395, y + 25, x + 396, y + h - 10, 0xFF566274);
        int py = y + 32;
        if (armies.isEmpty()) g.drawString(font, "У вас пока нет стратегических армий.", x + 12, py, 0xFFB8C2D0);
        for (int ai = 0; ai < armies.size(); ai++) {
            ArmyRow a = armies.get(ai);
            boolean chosen = ai == armyIndex;
            row(g, x + 10, py, 375, "▣ " + a.name + "  [" + a.realm + "]", chosen, mx, my);
            final int ix = ai;
            addHitlessHint();
            py += 15;
            if (!chosen) continue;
            for (int ci = 0; ci < a.corps.size(); ci++) {
                CorpsRow c = a.corps.get(ci);
                int corpsCount = c.squads.stream().mapToInt(SquadRow::count).sum();
                row(g, x + 22, py, 360, "▸ " + c.name + " · " + c.squads.size() + " отр. / " + corpsCount + " чел.",
                        ci == corpsIndex && selectedLevel == 1, mx, my);
                py += 14;
                if (ci != corpsIndex) continue;
                for (int di = 0; di < c.divisions.size(); di++) {
                    DivisionRow d = c.divisions.get(di);
                    int divisionCount = d.squads.stream().mapToInt(SquadRow::count).sum();
                    row(g, x + 38, py, 342, "▪ " + d.name + " · " + d.squads.size() + " отр. / " + divisionCount + " чел.",
                            di == divisionIndex && selectedLevel == 2, mx, my);
                    py += 13;
                    if (di != divisionIndex) continue;
                    for (SquadRow squad : d.squads) {
                        String readiness = squad.routed ? " · МАРШРУТ" : " · " + Math.round(squad.morale * 100) + "%";
                        row(g, x + 55, py, 325, "• " + squad.name + " · " + squad.count + readiness,
                                selectedSquad.equals(squad.id), mx, my);
                        py += 12;
                    }
                }
                for (SquadRow squad : c.squads) {
                    if (c.divisions.stream().anyMatch(d -> d.squads.stream().anyMatch(s -> s.id.equals(squad.id)))) continue;
                    row(g, x + 38, py, 342, "• " + squad.name + " · " + squad.count + " (резерв корпуса)",
                            selectedSquad.equals(squad.id), mx, my);
                    py += 12;
                }
            }
            break;
        }
        ArmyRow a = army(); CorpsRow c = corps(); DivisionRow d = division();
        int sy = y + 34;
        g.drawString(font, "ВЫБРАННЫЙ УРОВЕНЬ", rx + 10, sy, 0xFFD4AE6C); sy += 16;
        g.drawString(font, selectedLevel == 0 && a != null ? "Армия: " + a.name :
                selectedLevel == 1 && c != null ? "Корпус: " + c.name :
                selectedLevel == 2 && d != null ? "Дивизия: " + d.name : "Отряд / подразделение", rx + 10, sy, 0xFFFFFFFF);
        sy += 18;
        if (a != null) { g.drawString(font, "Командующий: " + shortId(a.commander), rx + 10, sy, 0xFFB8C2D0); sy += 14; }
        if (c != null) { g.drawString(font, "Командир корпуса: " + shortId(c.commander), rx + 10, sy, 0xFFB8C2D0); sy += 14; }
        if (d != null) { g.drawString(font, "Командир дивизии: " + shortId(d.commander), rx + 10, sy, 0xFFB8C2D0); sy += 14; }
        SquadRow selected = selectedSquadRow();
        if (selected != null) {
            sy += 5;
            g.drawString(font, "ОТРЯД · " + selected.name, rx + 10, sy, 0xFFD4AE6C); sy += 14;
            g.drawString(font, "Состав: " + selected.count + " · строй: " + selected.formation, rx + 10, sy, 0xFFB8C2D0); sy += 13;
            g.drawString(font, "Стойка: " + selected.stance + " · приказ: " + selected.order, rx + 10, sy, 0xFFB8C2D0); sy += 13;
            g.drawString(font, "Мораль: " + Math.round(selected.morale * 100) + "% · " + (selected.routed ? "БЕЖИТ" : "в строю"), rx + 10, sy, selected.routed ? 0xFFFF7777 : 0xFFB8C2D0); sy += 13;
            g.drawString(font, "Командир: " + shortId(selected.leader), rx + 10, sy, 0xFFB8C2D0); sy += 13;
            g.drawString(font, "Позиция: " + Math.round(selected.x) + ", " + Math.round(selected.z), rx + 10, sy, 0xFFB8C2D0);
        }
        g.drawString(font, message, rx + 10, y + h - 35, 0xFFE4C98F);
        super.render(g, mx, my, partialTick);
    }

    private void row(GuiGraphics g, int x, int y, int w, String label, boolean selected, int mx, int my) {
        boolean hover = mx >= x && mx < x + w && my >= y - 2 && my < y + 12;
        if (selected || hover) g.fill(x, y - 2, x + w, y + 12, selected ? 0xFF55462E : 0xFF26384B);
        g.drawString(font, font.plainSubstrByWidth(label, w - 6), x + 4, y, selected ? 0xFFFFD58B : 0xFFE0E6ED);
    }
    private static String shortId(String id) { return id == null || id.isBlank() ? "не назначен" : id.length() > 22 ? id.substring(0, 19) + "..." : id; }
    private void addHitlessHint() { /* Selection is handled by mouseClicked using the same row geometry. */ }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        if (button == 0) {
            int x = Math.max(8, width / 2 - 310), y = Math.max(8, height / 2 - 205);
            int py = y + 32;
            for (int ai = 0; ai < armies.size(); ai++) {
                ArmyRow a = armies.get(ai);
                if (inside(mx, my, x + 10, py, 375, 15)) { armyIndex = ai; corpsIndex = 0; divisionIndex = 0; selectedLevel = 0; rebuild(); return true; }
                py += 15;
                if (ai != armyIndex) continue;
                for (int ci = 0; ci < a.corps.size(); ci++) {
                    CorpsRow c = a.corps.get(ci);
                    if (inside(mx, my, x + 22, py, 360, 14)) { corpsIndex = ci; divisionIndex = 0; selectedLevel = 1; rebuild(); return true; }
                    py += 14;
                    if (ci != corpsIndex) continue;
                    for (int di = 0; di < c.divisions.size(); di++) {
                        DivisionRow d = c.divisions.get(di);
                        if (inside(mx, my, x + 38, py, 342, 13)) { divisionIndex = di; selectedLevel = 2; rebuild(); return true; }
                        py += 13;
                        if (di != divisionIndex) continue;
                        for (SquadRow squad : d.squads) {
                            if (inside(mx, my, x + 55, py, 325, 12)) { selectedSquad = squad.id; selectedLevel = 3; rebuild(); return true; }
                            py += 12;
                        }
                    }
                    for (SquadRow squad : c.squads) {
                        if (c.divisions.stream().anyMatch(d -> d.squads.stream().anyMatch(s -> s.id.equals(squad.id)))) continue;
                        if (inside(mx, my, x + 38, py, 342, 12)) { selectedSquad = squad.id; selectedLevel = 3; rebuild(); return true; }
                        py += 12;
                    }
                }
                break;
            }
        }
        return super.mouseClicked(mx, my, button);
    }
    private static boolean inside(double mx, double my, int x, int y, int w, int h) { return mx >= x && mx < x + w && my >= y - 2 && my < y + h - 2; }
}
