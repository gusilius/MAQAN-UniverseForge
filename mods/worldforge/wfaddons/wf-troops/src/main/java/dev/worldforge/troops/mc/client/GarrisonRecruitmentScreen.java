package dev.worldforge.troops.mc.client;

import dev.worldforge.troops.mc.OrderPacket;
import dev.worldforge.troops.mc.TroopsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.UUID;

/** Small recruitment dialog opened from the fort card; the server validates ownership and unit definitions. */
final class GarrisonRecruitmentScreen extends Screen {
    private final Screen parent;
    private final String fortId;
    private final List<String> units;
    private int selected;
    private int count = 10;
    private boolean pending;
    private String status = "Пополнение доступно только владельцу крепости";

    GarrisonRecruitmentScreen(Screen parent, String fortId) {
        super(Component.literal("MAQAN · Пополнение гарнизона"));
        this.parent = parent;
        this.fortId = fortId;
        this.units = TroopsMod.DEFS.units.keySet().stream().sorted().toList();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        int cx = width / 2, top = height / 2 - 76;
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> { selected = Math.floorMod(selected - 1, Math.max(1, units.size())); rebuildWidgets(); })
                .bounds(cx - 148, top + 32, 30, 22).build());
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> { selected = Math.floorMod(selected + 1, Math.max(1, units.size())); rebuildWidgets(); })
                .bounds(cx + 118, top + 32, 30, 22).build());
        addRenderableWidget(Button.builder(Component.literal("−"), b -> { count = Math.max(1, count - 1); rebuildWidgets(); })
                .bounds(cx - 100, top + 66, 34, 22).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> { count = Math.min(40, count + 1); rebuildWidgets(); })
                .bounds(cx + 66, top + 66, 34, 22).build());
        addRenderableWidget(Button.builder(Component.literal(pending ? "ОЖИДАНИЕ СЕРВЕРА…" : "НАНЯТЬ И РАЗМЕСТИТЬ"), b -> recruit())
                .bounds(cx - 120, top + 100, 240, 24).build()).active = !units.isEmpty() && !pending;
        addRenderableWidget(Button.builder(Component.literal("Назад"), b -> minecraft.setScreen(parent))
                .bounds(cx - 45, top + 132, 90, 20).build());
    }

    static void acceptActionResult(boolean accepted, String message) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.screen instanceof GarrisonRecruitmentScreen screen) {
            screen.pending = false;
            screen.status = message == null || message.isBlank()
                    ? (accepted ? "Гарнизон пополнен" : "Пополнение отклонено") : message;
            screen.rebuildWidgets();
            if (accepted && screen.parent instanceof CampaignManagementScreen campaign)
                campaign.refresh();
        } else if (mc.player != null && message != null && !message.isBlank()) {
            mc.player.displayClientMessage(Component.literal(message), true);
        }
    }

    private void recruit() {
        if (units.isEmpty() || pending) return;
        String type = units.get(Math.floorMod(selected, units.size()));
        pending = true;
        status = "Приказ на пополнение отправлен серверу…";
        rebuildWidgets();
        CommandMode.send(new OrderPacket(OrderPacket.CAMPAIGN_FORT_GARRISON, List.of(), 0,
                0, 0, fortId + ":" + type, false, count, UUID.randomUUID().toString()));
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        int cx = width / 2, top = height / 2 - 76;
        g.fill(cx - 160, top, cx + 160, top + 168, 0xF0101722);
        g.fill(cx - 160, top, cx + 160, top + 2, 0xFFD4AD62);
        g.drawCenteredString(font, "ПОПОЛНЕНИЕ ГАРНИЗОНА #" + fortId, cx, top + 12, 0xFFF1D89A);
        g.drawCenteredString(font, units.isEmpty() ? "Нет доступных типов войск"
                : units.get(Math.floorMod(selected, units.size())), cx, top + 40, 0xFFFFFFFF);
        g.drawCenteredString(font, "Количество: " + count + " · максимум " + 40, cx, top + 74, 0xFFB9C5D7);
        g.drawCenteredString(font, status, cx, top + 154, 0xFFB9C5D7);
        super.render(g, mouseX, mouseY, partialTick);
    }
}
