package dev.worldforge.troops.mc.client;

import dev.worldforge.troops.mc.TroopsMod;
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
    private int battleMode;
    private int botDoctrine;

    public BattleSetupScreen() {
        super(Component.literal("MAQAN · Лаборатория сражений"));
        unitIds.addAll(TroopsMod.DEFS.units.keySet().stream().sorted().toList());
    }

    @Override public boolean isPauseScreen() { return false; }

    private String unitName(int index) {
        if (unitIds.isEmpty()) return "Нет доступных войск";
        return unitIds.get(Math.floorMod(index, unitIds.size()));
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

    private int panelTop() {
        return Math.max(4, (height - 228) / 2);
    }

    private void rebuild() {
        clearWidgets();
        int left = width / 2 - 150;
        int y = panelTop();
        boolean hasUnits = !unitIds.isEmpty();
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> cycleType(true, -1))
                .bounds(left, y + 34, 28, 20).build()).active = hasUnits;
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> cycleType(true, 1))
                .bounds(left + 272, y + 34, 28, 20).build()).active = hasUnits;
        addRenderableWidget(Button.builder(Component.literal("−"), b -> changeCount(true, -1))
                .bounds(left + 10, y + 53, 34, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> changeCount(true, 1))
                .bounds(left + 256, y + 53, 34, 20).build());
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> cycleType(false, -1))
                .bounds(left, y + 93, 28, 20).build()).active = hasUnits;
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> cycleType(false, 1))
                .bounds(left + 272, y + 93, 28, 20).build()).active = hasUnits;
        addRenderableWidget(Button.builder(Component.literal("−"), b -> changeCount(false, -1))
                .bounds(left + 10, y + 112, 34, 20).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> changeCount(false, 1))
                .bounds(left + 256, y + 112, 34, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Тип боя: " + (battleMode == 0 ? "Полевой" : "Осада")),
                b -> { battleMode = (battleMode + 1) % 2; rebuild(); })
                .bounds(left + 12, y + 137, 136, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Тактика ИИ: " + doctrineName()),
                b -> { botDoctrine = (botDoctrine + 1) % 3; rebuild(); })
                .bounds(left + 152, y + 137, 136, 20).build());
        addRenderableWidget(Button.builder(Component.literal("НАЧАТЬ СРАЖЕНИЕ"),
                b -> startBattle()).bounds(left + 42, y + 166, 216, 24).build()).active = hasUnits;
        addRenderableWidget(Button.builder(Component.literal("Закрыть"),
                b -> onClose()).bounds(left + 105, y + 195, 90, 20).build());
    }

    private String doctrineName() {
        return switch (botDoctrine) {
            case 1 -> "Оборона";
            case 2 -> "Осторожная";
            default -> "Агрессивная";
        };
    }

    @Override protected void init() { rebuild(); }

    private void startBattle() {
        if (unitIds.isEmpty() || minecraft == null || minecraft.player == null) return;
        String command = "wftroops testbattle setup " + unitIds.get(attackerType) + " " + attackerCount
                + " " + unitIds.get(defenderType) + " " + defenderCount
                + " " + (battleMode == 0 ? "field" : "siege")
                + " " + switch (botDoctrine) {
                    case 1 -> "defensive";
                    case 2 -> "cautious";
                    default -> "aggressive";
                };
        minecraft.player.connection.sendCommand(command);
        minecraft.setScreen(null);
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        int cx = width / 2, left = cx - 150, y = panelTop();
        graphics.fill(left - 8, y - 6, left + 308, y + 222, 0xE9101723);
        graphics.fill(left - 8, y - 6, left + 308, y - 4, 0xFFD5AD68);
        graphics.drawCenteredString(font, "ЛАБОРАТОРИЯ СРАЖЕНИЙ", cx, y + 2, 0xFFF1D9A4);
        graphics.drawString(font, "АТАКУЮЩАЯ СТОРОНА · ИГРОК", left + 12, y + 22, 0xFF9CCBFF);
        graphics.drawCenteredString(font, unitName(attackerType), cx, y + 40, 0xFFFFFFFF);
        graphics.drawCenteredString(font, "Численность: " + attackerCount, cx, y + 59, 0xFFDCE5EF);
        graphics.drawString(font, "ОБОРОНЯЮЩАЯСЯ СТОРОНА · ИИ", left + 12, y + 81, 0xFFFFB58F);
        graphics.drawCenteredString(font, unitName(defenderType), cx, y + 99, 0xFFFFFFFF);
        graphics.drawCenteredString(font, "Численность: " + defenderCount, cx, y + 118, 0xFFDCE5EF);
        graphics.drawCenteredString(font, "Сложность ИИ: настройки текущего мира", cx, y + 132, 0xFF9DAABD);
        super.render(graphics, mouseX, mouseY, partialTick);
    }
}
