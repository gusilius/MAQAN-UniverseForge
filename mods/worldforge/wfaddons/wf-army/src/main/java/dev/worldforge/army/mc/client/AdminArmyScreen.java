package dev.worldforge.army.mc.client;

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

/** Административная постановка стратегической армии в выбранное баронство. */
public final class AdminArmyScreen extends Screen {
    private record Place(int id, String name) {}
    private record Realm(String id, String name, List<Place> baronies) {}

    private final List<Realm> realms = new ArrayList<>();
    private final List<String[]> units = new ArrayList<>();
    private int realmIndex, placeIndex, unitIndex, count = 100;
    private EditBox armyName;
    private String nameValue = "Армия сценария";
    private String error = "";

    public AdminArmyScreen(String payload) {
        super(Component.literal("MAQAN · Размещение армии"));
        try {
            Map<?, ?> root = (Map<?, ?>) Json.parse(payload);
            if (root.get("realms") instanceof List<?> rows) for (Object raw : rows) {
                if (!(raw instanceof Map<?, ?> row)) continue;
                String id = string(row.get("id")), name = string(row.get("name"));
                List<Place> places = new ArrayList<>();
                if (row.get("baronies") instanceof List<?> bs) for (Object value : bs) {
                    if (value instanceof Map<?, ?> b && b.get("id") instanceof Number n)
                        places.add(new Place(n.intValue(), string(b.get("name"))));
                }
                if (!id.isBlank() && !places.isEmpty()) realms.add(new Realm(id, name, List.copyOf(places)));
            }
            if (root.get("units") instanceof List<?> rows) for (Object raw : rows) {
                if (raw instanceof Map<?, ?> row) {
                    String id = string(row.get("id")), name = string(row.get("name"));
                    if (!id.isBlank()) units.add(new String[]{id, name});
                }
            }
        } catch (RuntimeException malformed) {
            error = "Не удалось прочитать список государств и войск";
        }
    }

    /** Opens the admin army placement screen from the shared client view router. */
    public static void open(String payload) {
        net.minecraft.client.Minecraft.getInstance().setScreen(new AdminArmyScreen(payload == null ? "{}" : payload));
    }

    private static String string(Object value) { return value instanceof String s ? s : ""; }
    @Override public boolean isPauseScreen() { return false; }

    private Realm realm() { return realms.isEmpty() ? null : realms.get(Math.floorMod(realmIndex, realms.size())); }
    private Place place() {
        Realm r = realm();
        return r == null || r.baronies().isEmpty() ? null : r.baronies().get(Math.floorMod(placeIndex, r.baronies().size()));
    }
    private String[] unit() { return units.isEmpty() ? null : units.get(Math.floorMod(unitIndex, units.size())); }

    private void cycleRealm(int delta) {
        if (realms.isEmpty()) return;
        realmIndex = Math.floorMod(realmIndex + delta, realms.size());
        placeIndex = 0;
        rebuild();
    }
    private void cyclePlace(int delta) {
        Realm r = realm();
        if (r == null) return;
        placeIndex = Math.floorMod(placeIndex + delta, r.baronies().size());
        rebuild();
    }
    private void cycleUnit(int delta) {
        if (units.isEmpty()) return;
        unitIndex = Math.floorMod(unitIndex + delta, units.size());
        rebuild();
    }
    private void rebuild() {
        clearWidgets();
        int left = width / 2 - 155, top = Math.max(8, height / 2 - 118);
        int row = top + 37;
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> cycleRealm(-1)).bounds(left, row, 24, 20).build()).active = !realms.isEmpty();
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> cycleRealm(1)).bounds(left + 286, row, 24, 20).build()).active = !realms.isEmpty();
        row += 37;
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> cyclePlace(-1)).bounds(left, row, 24, 20).build()).active = place() != null;
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> cyclePlace(1)).bounds(left + 286, row, 24, 20).build()).active = place() != null;
        row += 37;
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> cycleUnit(-1)).bounds(left, row, 24, 20).build()).active = !units.isEmpty();
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> cycleUnit(1)).bounds(left + 286, row, 24, 20).build()).active = !units.isEmpty();
        row += 34;
        addRenderableWidget(Button.builder(Component.literal("−"), b -> { count = Math.max(1, count - 10); rebuild(); }).bounds(left + 68, row, 36, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> { count = Math.min(100000, count + 10); rebuild(); }).bounds(left + 206, row, 36, 20).build());
        row += 31;
        armyName = new EditBox(font, left + 20, row, 270, 20, Component.literal("Название армии"));
        armyName.setMaxLength(64);
        armyName.setValue(nameValue);
        armyName.setResponder(value -> nameValue = value);
        addRenderableWidget(armyName);
        row += 28;
        boolean ready = realm() != null && place() != null && unit() != null;
        addRenderableWidget(Button.builder(Component.literal("СОЗДАТЬ НА КАРТЕ"), b -> create())
                .bounds(left + 45, row, 220, 24).build()).active = ready;
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), b -> onClose())
                .bounds(left + 112, row + 29, 86, 20).build());
    }

    @Override protected void init() { rebuild(); }

    private void create() {
        Realm r = realm(); Place p = place(); String[] u = unit();
        if (r == null || p == null || u == null || minecraft == null || minecraft.player == null) return;
        String name = armyName == null ? nameValue.trim() : armyName.getValue().trim();
        if (name.isBlank()) name = "Армия сценария";
        ClientViews.command("wfarmy admin create " + r.id() + " " + p.id() + " " + u[0] + " " + count + " " + name);
        onClose();
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        int left = width / 2 - 155, top = Math.max(8, height / 2 - 118);
        g.fill(left - 8, top - 7, left + 318, top + 247, 0xE9101723);
        g.fill(left - 8, top - 7, left + 318, top - 5, 0xFFD5AD68);
        g.drawCenteredString(font, "АДМИНИСТРАТИВНОЕ РАЗМЕЩЕНИЕ АРМИИ", width / 2, top + 3, 0xFFF1D9A4);
        Realm r = realm(); Place p = place(); String[] u = unit();
        g.drawString(font, "ГОСУДАРСТВО", left + 30, top + 25, 0xFFD5AD68);
        g.drawCenteredString(font, r == null ? "Нет доступных государств с землями" : r.name + " [" + r.id + "]", width / 2, top + 43, 0xFFFFFFFF);
        g.drawString(font, "ТОЧКА РАЗМЕЩЕНИЯ · БАРОНСТВО", left + 30, top + 62, 0xFFD5AD68);
        g.drawCenteredString(font, p == null ? "Нет доступных баронств" : p.name + "  (#" + p.id + ")", width / 2, top + 80, 0xFFFFFFFF);
        g.drawString(font, "ТИП ВОЙСК", left + 30, top + 99, 0xFFD5AD68);
        g.drawCenteredString(font, u == null ? "Нет типов войск" : u[1] + "  [" + u[0] + "]", width / 2, top + 117, 0xFFFFFFFF);
        g.drawCenteredString(font, "Численность: " + count, width / 2, top + 151, 0xFFDCE5EF);
        if (!error.isBlank()) g.drawCenteredString(font, error, width / 2, top + 178, 0xFFFF7777);
        super.render(g, mouseX, mouseY, partialTick);
    }
}
