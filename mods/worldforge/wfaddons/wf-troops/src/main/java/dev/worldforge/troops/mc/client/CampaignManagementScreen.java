package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.troops.mc.OrderPacket;
import dev.worldforge.troops.Formations;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Player-facing campaign command centre. All state and mutations are supplied by the
 * authoritative server; this screen is only a view/controller and never simulates outcomes.
 */
public final class CampaignManagementScreen extends Screen {
    private enum Tab { BATTLES, PRISONERS, FORTS }
    private static CampaignManagementScreen current;
    private Tab tab = Tab.BATTLES;
    private List<Map<?, ?>> rows = List.of();
    private String status = "Загрузка данных кампании…";
    private int scroll;
    private long requestSequence;

    public CampaignManagementScreen() {
        super(Component.literal("MAQAN · Военная кампания"));
        current = this;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        super.init();
        rebuild();
        refresh();
    }

    private void rebuild() {
        clearWidgets();
        int panelWidth = Math.min(620, width - 24);
        int left = (width - panelWidth) / 2;
        int top = Math.max(12, (height - 350) / 2);
        addRenderableWidget(Button.builder(Component.literal("Столкновения"), b -> {
            tab = Tab.BATTLES; scroll = 0; rebuild(); refresh();
        }).bounds(left + 12, top + 36, 142, 22).build());
        addRenderableWidget(Button.builder(Component.literal("Пленные"), b -> {
            tab = Tab.PRISONERS; scroll = 0; rebuild(); refresh();
        }).bounds(left + 160, top + 36, 110, 22).build());
        addRenderableWidget(Button.builder(Component.literal("Крепости и осады"), b -> {
            tab = Tab.FORTS; scroll = 0; rebuild(); refresh();
        }).bounds(left + 274, top + 36, 132, 22).build());
        if (minecraft != null && minecraft.player != null && minecraft.player.hasPermissions(2))
            addRenderableWidget(Button.builder(Component.literal("Создать"), b -> openFortCreation())
                    .bounds(left + panelWidth - 210, top + 36, 96, 22).build());
        addRenderableWidget(Button.builder(Component.literal("Обновить"), b -> refresh())
                .bounds(left + panelWidth - 102, top + 36, 90, 22).build());
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), b -> onClose())
                .bounds(left + panelWidth - 92, top + 314, 80, 20).build());
        buildRows(left, top, panelWidth);
    }

    private void buildRows(int left, int top, int panelWidth) {
        int rowTop = top + 72;
        int visible = Math.max(1, Math.min(7, (height - rowTop - 52) / 34));
        for (int i = scroll; i < Math.min(rows.size(), scroll + visible); i++) {
            Map<?, ?> row = rows.get(i);
            int y = rowTop + (i - scroll) * 34;
            if (tab == Tab.BATTLES) {
                String id = string(row, "id");
                boolean canChoose = Boolean.TRUE.equals(row.get("canChoose"));
                boolean canResumeAttack = Boolean.TRUE.equals(row.get("canResumeAttack"));
                int x = left + panelWidth - 244;
                addRenderableWidget(Button.builder(Component.literal(canResumeAttack ? "Продолжить" : "Атака"),
                                b -> openDeployment(id))
                        .bounds(x, y + 2, 72, 22).build()).active = canChoose || canResumeAttack;
                addRenderableWidget(Button.builder(Component.literal("Авторасчёт"), b -> choose(id, 1))
                        .bounds(x + 76, y + 2, 92, 22).build()).active = canChoose;
                addRenderableWidget(Button.builder(Component.literal("Отступить"), b -> choose(id, 2))
                        .bounds(x + 172, y + 2, 72, 22).build()).active = canChoose;
            } else if (tab == Tab.PRISONERS && Boolean.TRUE.equals(row.get("canRelease"))) {
                String entity = string(row, "entity");
                addRenderableWidget(Button.builder(Component.literal("Освободить"), b -> release(entity))
                        .bounds(left + panelWidth - 112, y + 2, 100, 22).build());
            } else if (tab == Tab.FORTS) {
                String id = string(row, "id");
                if (Boolean.TRUE.equals(row.get("canManageNearbyBattleSupport"))) {
                    boolean enabled = Boolean.TRUE.equals(row.get("nearbyBattleSupport"));
                    addRenderableWidget(Button.builder(Component.literal(enabled ? "Помощь рядом: ВКЛ" : "Помощь рядом: ВЫКЛ"),
                                    b -> toggleNearbySupport(id, !enabled))
                            .bounds(left + panelWidth - 238, y + 2, 122, 22).build());
                }
                if (Boolean.TRUE.equals(row.get("canRecruit")))
                    addRenderableWidget(Button.builder(Component.literal("Пополнить"), b -> openRecruitment(id))
                            .bounds(left + panelWidth - 112, y + 2, 100, 22).build());
            }
        }
        if (scroll > 0)
            addRenderableWidget(Button.builder(Component.literal("↑"), b -> { scroll = Math.max(0, scroll - 1); rebuild(); })
                    .bounds(left + panelWidth - 30, rowTop - 2, 20, 20).build());
        if (scroll + visible < rows.size())
            addRenderableWidget(Button.builder(Component.literal("↓"), b -> { scroll++; rebuild(); })
                    .bounds(left + panelWidth - 30, rowTop + visible * 34 - 2, 20, 20).build());
    }

    void refresh() {
        if (minecraft == null || minecraft.player == null) return;
        rows = List.of();
        status = "Запрос к серверу…";
        int action = switch (tab) {
            case BATTLES -> OrderPacket.CAMPAIGN_BATTLE_LIST;
            case PRISONERS -> OrderPacket.CAMPAIGN_PRISONER_LIST;
            case FORTS -> OrderPacket.CAMPAIGN_FORT_LIST;
        };
        CommandMode.send(new OrderPacket(action, List.of(), 0, 0, 0, "", false, 0,
                java.util.UUID.randomUUID().toString()));
        requestSequence++;
    }

    private void openFortCreation() {
        if (minecraft == null || minecraft.player == null || !minecraft.player.hasPermissions(2)) return;
        minecraft.setScreen(new FortCreationScreen(this));
    }

    private void openRecruitment(String fortId) {
        if (minecraft == null) return;
        minecraft.setScreen(new GarrisonRecruitmentScreen(this, fortId));
    }

    private void openDeployment(String encounter) {
        if (minecraft == null) return;
        minecraft.setScreen(new CampaignDeploymentScreen(encounter, this));
    }

    private void choose(String encounter, int choice) {
        CommandMode.send(new OrderPacket(OrderPacket.CAMPAIGN_BATTLE_CHOOSE, List.of(), choice,
                0, 0, encounter, false, 0, java.util.UUID.randomUUID().toString()));
        status = "Решение отправлено серверу…";
    }

    private void toggleNearbySupport(String fortId, boolean enabled) {
        CommandMode.send(new OrderPacket(OrderPacket.CAMPAIGN_FORT_NEARBY_SUPPORT, List.of(),
                enabled ? 1 : 0, 0, 0, fortId, false, 0, java.util.UUID.randomUUID().toString()));
        status = enabled ? "Запрос на разрешение участия в соседних боях отправлен…"
                : "Запрос на отключение участия в соседних боях отправлен…";
    }

    private void release(String entity) {
        CommandMode.send(new OrderPacket(OrderPacket.CAMPAIGN_PRISONER_RELEASE, List.of(), 0,
                0, 0, entity, false, 0, java.util.UUID.randomUUID().toString()));
        status = "Запрос на освобождение отправлен…";
    }

    public static void acceptPayload(int action, String payload, String message) {
        CampaignManagementScreen screen = current;
        if (screen == null) return;
        int expected = switch (screen.tab) {
            case BATTLES -> OrderPacket.CAMPAIGN_BATTLE_LIST;
            case PRISONERS -> OrderPacket.CAMPAIGN_PRISONER_LIST;
            case FORTS -> OrderPacket.CAMPAIGN_FORT_LIST;
        };
        if (action != expected) return;
        try {
            Object parsed = Json.parse(payload);
            if (!(parsed instanceof Map<?, ?> root) || !(root.get("rows") instanceof List<?> source))
                throw new IllegalArgumentException("invalid campaign payload");
            List<Map<?, ?>> next = new ArrayList<>();
            for (Object item : source) if (item instanceof Map<?, ?> row) next.add(row);
            screen.rows = List.copyOf(next);
            screen.status = message == null || message.isBlank() ? "Данные обновлены" : message;
            screen.scroll = 0;
            screen.rebuild();
        } catch (RuntimeException failure) {
            screen.rows = List.of();
            screen.status = "Не удалось прочитать ответ сервера";
        }
    }

    public static void acceptActionResult(boolean accepted, String message) {
        CampaignManagementScreen screen = current;
        if (screen == null) return;
        screen.status = message == null || message.isBlank()
                ? (accepted ? "Операция выполнена" : "Операция отклонена") : message;
        screen.refresh();
    }

    private static String string(Map<?, ?> row, String key) {
        Object value = row.get(key);
        return value == null ? "" : String.valueOf(value);
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        int panelWidth = Math.min(620, width - 24);
        int left = (width - panelWidth) / 2;
        int top = Math.max(12, (height - 350) / 2);
        g.fill(left, top, left + panelWidth, top + 350, 0xF0101722);
        g.fill(left, top, left + panelWidth, top + 2, 0xFFD4AD62);
        g.drawString(font, "ВОЕННАЯ КАМПАНИЯ", left + 14, top + 12, 0xFFF1D89A, false);
        g.drawString(font, tab == Tab.BATTLES
                ? "Решения по столкновениям — бой запускается только по выбору игрока"
                : tab == Tab.PRISONERS
                ? "Пленные захваченных армий · состояние ранений и освобождение"
                : "Крепости, стены, башни и численность гарнизонов",
                left + 14, top + 25, 0xFFB9C5D7, false);
        int rowTop = top + 72;
        int visible = Math.max(1, Math.min(7, (height - rowTop - 52) / 34));
        for (int i = scroll; i < Math.min(rows.size(), scroll + visible); i++) {
            Map<?, ?> row = rows.get(i);
            int y = rowTop + (i - scroll) * 34;
            g.fill(left + 10, y, left + panelWidth - 10, y + 29, 0xAA202B3A);
            if (tab == Tab.BATTLES) {
                String label = string(row, "attacker") + "  ⚔  " + string(row, "defender")
                        + " · провинция #" + string(row, "location");
                String state = string(row, "choice");
                g.drawString(font, trim(label, panelWidth - 270), left + 18, y + 4, 0xFFE7EAF0, false);
                g.drawString(font, state.isBlank() ? "Ожидает решения" : "Решение: " + state,
                        left + 18, y + 16, 0xFFB8C4D4, false);
            } else if (tab == Tab.PRISONERS) {
                String label = string(row, "unit") + " · " + string(row, "sourceRealm")
                        + " → " + string(row, "captorRealm");
                String wound = Boolean.TRUE.equals(row.get("wounded"))
                        ? "Ранен · тяжесть " + string(row, "severity") : "Без ранений";
                g.drawString(font, trim(label, panelWidth - 150), left + 18, y + 4, 0xFFE7EAF0, false);
                g.drawString(font, wound, left + 18, y + 16, 0xFFB8C4D4, false);
            } else {
                String label = "#" + string(row, "id") + " · " + string(row, "name")
                        + " · " + string(row, "locationName") + " · " + string(row, "realm")
                        + " · гарнизон " + string(row, "garrison");
                String walls = "Стена " + string(row, "wall") + "/" + string(row, "wallMax")
                        + " · башни " + string(row, "towers")
                        + " · " + (Boolean.TRUE.equals(row.get("breached")) ? "ПРОБИТА" : "стена цела")
                        + " · соседние бои: " + (Boolean.TRUE.equals(row.get("nearbyBattleSupport")) ? "разрешены" : "только защита своего места");
                g.drawString(font, trim(label, panelWidth - 140), left + 18, y + 4, 0xFFE7EAF0, false);
                g.drawString(font, walls, left + 18, y + 16, 0xFFB8C4D4, false);
            }
        }
        if (rows.isEmpty())
            g.drawCenteredString(font, status, left + panelWidth / 2, rowTop + 24, 0xFFB8C4D4);
        else
            g.drawString(font, status, left + 14, top + 294, 0xFFB8C4D4, false);
        super.render(g, mouseX, mouseY, partialTick);
    }

    private String trim(String value, int maxWidth) {
        if (font.width(value) <= maxWidth) return value;
        String result = value;
        while (!result.isEmpty() && font.width(result + "…") > maxWidth)
            result = result.substring(0, result.length() - 1);
        return result + "…";
    }

    @Override public void onClose() {
        if (current == this) current = null;
        super.onClose();
    }
}
