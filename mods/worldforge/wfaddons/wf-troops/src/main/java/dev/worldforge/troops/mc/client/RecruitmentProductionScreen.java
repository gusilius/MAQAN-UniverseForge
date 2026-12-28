package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.client.ClientViews;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Server-authoritative production panel for one exact settlement building. */
public final class RecruitmentProductionScreen extends Screen {
    private record UnitRow(String id, String name, String role, String building, String cost) { }
    private record CandidateRow(String id, String name, String profession, int age, int skill) { }
    private record OrderRow(String id, String unit, String candidate, String phase, int progress, int required) { }

    private final String colonyId;
    private final int buildingUid;
    private final String buildingName;
    private final String era;
    private final List<UnitRow> units = new ArrayList<>();
    private final List<CandidateRow> candidates = new ArrayList<>();
    private final List<OrderRow> orders = new ArrayList<>();
    private int selectedUnit;
    private String message = "Выберите подразделение и жителя.";

    public RecruitmentProductionScreen(String payload) {
        super(Component.literal("MAQAN · Военное производство"));
        String colony = "";
        int building = 0;
        String name = "Военное здание";
        String eraValue = "any";
        try {
            Object parsed = Json.parse(payload == null ? "{}" : payload);
            if (parsed instanceof Map<?, ?> root) {
                colony = string(root.get("colony"));
                building = integer(root.get("buildingUid"));
                name = string(root.get("buildingName"));
                eraValue = string(root.get("era"));
                if (root.get("units") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) units.add(new UnitRow(string(row.get("id")),
                            string(row.get("name")), string(row.get("role")), string(row.get("building")),
                            string(row.get("cost"))));
                }
                if (root.get("candidates") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) candidates.add(new CandidateRow(string(row.get("id")),
                            string(row.get("name")), string(row.get("profession")), integer(row.get("age")),
                            integer(row.get("skill"))));
                }
                if (root.get("orders") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) orders.add(new OrderRow(string(row.get("id")),
                            string(row.get("unit")), string(row.get("candidate")), string(row.get("phase")),
                            integer(row.get("progress")), integer(row.get("required"))));
                }
            }
        } catch (RuntimeException ignored) { }
        colonyId = colony;
        buildingUid = building;
        buildingName = name;
        era = eraValue.isBlank() ? "any" : eraValue;
    }

    public static void open(String payload) {
        net.minecraft.client.Minecraft.getInstance().setScreen(new RecruitmentProductionScreen(payload));
    }

    private static String string(Object value) { return value instanceof String s ? s : ""; }
    private static int integer(Object value) { return value instanceof Number n ? n.intValue() : 0; }
    private UnitRow selected() { return units.isEmpty() ? null : units.get(Math.floorMod(selectedUnit, units.size())); }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        clearWidgets();
        int cx = width / 2;
        int left = cx - 190;
        int top = Math.max(42, height / 2 - 105);
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> {
            if (!units.isEmpty()) selectedUnit = Math.floorMod(selectedUnit - 1, units.size());
            refresh();
        }).bounds(left, top + 48, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> {
            if (!units.isEmpty()) selectedUnit = Math.floorMod(selectedUnit + 1, units.size());
            refresh();
        }).bounds(left + 330, top + 48, 28, 20).build());
        UnitRow unit = selected();
        if (unit != null) {
            int rowY = top + 104;
            for (CandidateRow candidate : candidates.subList(0, Math.min(5, candidates.size()))) {
                final String candidateId = candidate.id();
                addRenderableWidget(Button.builder(Component.literal("Обучать: " + candidate.name()
                                + " · " + candidate.profession() + " · " + candidate.age()),
                        b -> ClientViews.command("wftroops production reserve " + colonyId + " "
                                + buildingUid + " " + unit.id() + " " + candidateId + " " + era))
                        .bounds(left, rowY, 360, 20).build());
                rowY += 23;
            }
            if (candidates.isEmpty()) {
                addRenderableWidget(Button.builder(Component.literal("Нет подходящих жителей — обновить"),
                        b -> refresh()).bounds(left, rowY, 360, 20).build());
            }
        }
        int orderY = top + 230;
        for (OrderRow order : orders.subList(0, Math.min(4, orders.size()))) {
            if (order.phase().equals("SPAWNING") || order.phase().equals("COMMITTED")) continue;
            String label = "Отмена · " + order.unit() + " · " + order.phase();
            addRenderableWidget(Button.builder(Component.literal(label),
                    b -> ClientViews.command("wftroops production cancel " + order.id()))
                    .bounds(left, orderY, 360, 20).build());
            orderY += 23;
        }
        addRenderableWidget(Button.builder(Component.literal("Обновить"), b -> refresh())
                .bounds(left, height - 34, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), b -> onClose())
                .bounds(left + 260, height - 34, 100, 20).build());
    }

    private void refresh() {
        UnitRow unit = selected();
        String suffix = unit == null ? "" : " " + unit.id();
        ClientViews.command("wftroops production " + colonyId + " " + buildingUid + suffix);
    }

    @Override public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        int cx = width / 2, left = cx - 190, top = Math.max(42, height / 2 - 105);
        g.drawCenteredString(font, "ВОЕННОЕ ПРОИЗВОДСТВО · " + buildingName, cx, top, 0xE8C878);
        UnitRow unit = selected();
        if (unit == null) g.drawString(font, "Для этого здания нет доступных типов подразделений.", left, top + 25, 0xFF7777);
        else {
            g.drawCenteredString(font, unit.name() + " [" + unit.role() + "]", cx, top + 52, 0xFFFFFF);
            g.drawCenteredString(font, "Здание: " + unit.building() + " · стоимость: " + unit.cost(), cx, top + 72, 0xB8C8D8);
            g.drawString(font, "КАНДИДАТЫ · " + candidates.size(), left, top + 92, 0xE8C878);
            g.drawString(font, "ОЧЕРЕДЬ · " + orders.size(), left, top + 218, 0xE8C878);
            int y = top + 242;
            for (OrderRow order : orders.subList(0, Math.min(4, orders.size()))) {
                g.drawString(font, order.unit() + " · " + order.phase() + " · "
                        + order.progress() + "/" + order.required(), left, y, 0xD0D0D0);
                y += 12;
            }
        }
        g.drawString(font, message, left, height - 48, 0xB8C8D8);
        super.render(g, mx, my, partialTick);
    }
}
