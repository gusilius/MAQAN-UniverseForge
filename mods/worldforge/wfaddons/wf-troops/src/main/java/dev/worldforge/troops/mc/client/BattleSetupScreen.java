package dev.worldforge.troops.mc.client;

import dev.worldforge.troops.mc.TroopsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;

/** Configurable in-game battle laboratory. The server remains authoritative for validation and spawning. */
public final class BattleSetupScreen extends Screen {
    private static final int MAX_SIDE = 40;
    private final List<String> unitIds = new ArrayList<>();
    private int attackerType, defenderType;
    private int attackerCount = 12, defenderCount = 12;
    private int battleMode; // 0 field, 1 siege
    private int botDoctrine; // 0 aggressive, 1 defensive, 2 cautious
    private int page;
    private String status = "Настройте обе стороны и выберите сценарий";

    public BattleSetupScreen() {
        super(Component.literal("MAQAN · Лаборатория сражений"));
        unitIds.addAll(TroopsMod.DEFS.units.keySet().stream().sorted().toList());
        if (unitIds.isEmpty()) status = "Нет доступных типов войск: проверьте datapack wf-troops";
    }

    @Override public boolean isPauseScreen() { return false; }

    private String unitName(int index) {
        if (unitIds.isEmpty()) return "Нет войск";
        String id = unitIds.get(Math.floorMod(index, unitIds.size()));
        TroopsMod.DEFS.units.values().stream().filter(unit -> unit.id().equals(id)).findFirst()
                .ifPresent(unit -> { });
        return id;
    }

    private void cycleType(boolean attacker, int direction) {
        if (unitIds.isEmpty()) return;
        if (attacker) attackerType = Math.floorMod(attackerType + direction, unitIds.size());
        else defenderType = Math.floorMod(defenderType + direction, unitIds.size());
        rebuild();
    }

    private void changeCount(boolean attacker, int delta) {
        if (attacker) attackerCount = Math.max(1, Math.min(MAX_SIDE, attackerCount + delta));
        else defenderCount = Math.max(1, Math.min(MAX_SIDE, defenderCount + delta));
        rebuild();
    }

    private void rebuild() {
        clearWidgets();
        int cx = width / 2;
        int left = cx - 150;
        int y = height / 2 - 94;
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> cycleType(true, -1)).bounds(left, y, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> cycleType(true, 1)).bounds(left + 272, y, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("−"), b -> changeCount(true, -1)).bounds(left + 10, y + 31, 34, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> changeCount(true, 1)).bounds(left + 256, y + 31, 34, 20).build());
        y += 78;
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> cycleType(false, -1)).bounds(left, y, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> cycleType(false, 1)).bounds(left + 272, y, 28, 20).build());
        addRenderableWidget(Button.builder(Component.literal("−"), b -> changeCount(false, -1)).bounds(left + 10, y + 31, 34, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> changeCount(false, 1)).bounds(left + 256, y + 31, 34, 20).build());
        y += 78;
        addRenderableWidget(Button.builder(Component.literal("Тип боя: " + (battleMode == 0 ? "Полевой" : "Осада")),
                b -> { battleMode = (battleMode + 1) % 2; rebuild(); }).bounds(left + 12, y, 136, 22).build());
        addRenderableWidget(Button.builder(Component.literal("Тактика ИИ: " + doctrineName()),
                b -> { botDoctrine = (botDoctrine + 1) % 3; rebuild(); }).bounds(left + 152, y, 136, 22).build());
        y += 34;
        addRenderableWidget(Button.builder(Component.literal("НАЧАТЬ СРАЖЕНИЕ"),
                b -> startBattle()).bounds(left + 42, y, 216, 26).build());
        addRenderableWidget(Button.builder(Component.literal("Закрыть"),
                b -> onClose()).bounds(left + 105, y + 32, 90, 20).build());
    }

    private String doctrineName() {
        return switch (botDoctrine) { case 1 -> "Оборона"; case 2 -> "Осторожная"; default -> "Агрессивная"; };
    }

    @Override protected void init() { rebuild(); }

    private void startBattle() {
        if (unitIds.isEmpty() || minecraft == null || minecraft.player == null) return;
        String command = "wftroops testbattle setup " + unitIds.get(attackerType) + " " + attackerCount
                + " " + unitIds.get(defenderType) + " " + defenderCount
                + " " + (battleMode == 0 ? "field" : "siege")
                + " " + switch (botDoctrine) { case 1 -> "defensive"; case 2 -> "cautious"; default -> "aggressive"; };
        minecraft.player.connection.sendCommand(command);
        status = "Команда отправлена серверу: " + command;
        minecraft.setScreen(null);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        int cx = width / 2, left = cx - 150, y = height / 2 - 116;
        graphics.fill(left - 8, y - 12, left + 308, y + 266, 0xE9101723);
        graphics.fill(left - 8, y - 12, left + 308, y - 10, 0xFFD5AD68);
        graphics.drawCenteredString(font, "ЛАБОРАТОРИЯ СРАЖЕНИЙ", cx, y, 0xFFF1D9A4);
        graphics.drawString(font, "АТАКУЮЩАЯ СТОРОНА · ИГРОК", left + 12, y + 27, 0xFF9CCBFF);
        graphics.drawCenteredString(font, unitName(attackerType), cx, y + 48, 0xFFFFFFFF);
        graphics.drawCenteredString(font, "Численность: " + attackerCount, cx, y + 70, 0xFFDCE5EF);
        graphics.drawString(font, "ОБОРОНЯЮЩАЯСЯ СТОРОНА · ИИ", left + 12, y + 105, 0xFFFFB58F);
        graphics.drawCenteredString(font, unitName(defenderType), cx, y + 126, 0xFFFFFFFF);
        graphics.drawCenteredString(font, "Численность: " + defenderCount, cx, y + 148, 0xFFDCE5EF);
        graphics.drawCenteredString(font, "Сценарий: " + (battleMode == 0 ? "Полевое сражение" : "Осада крепости"), cx, y + 183, 0xFFE5D2A9);
        graphics.drawCenteredString(font, "Поведение противника: " + doctrineName(), cx, y + 199, 0xFFE5D2A9);
        graphics.drawCenteredString(font, "Сложность ИИ берётся из настроек мира", cx, y + 220, 0xFF9DAABD);
        super.render(graphics, mouseX, mouseY, partialTick);
    }
}
