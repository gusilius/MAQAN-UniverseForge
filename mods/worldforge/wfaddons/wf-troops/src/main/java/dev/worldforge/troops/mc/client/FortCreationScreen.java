package dev.worldforge.troops.mc.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import dev.worldforge.troops.mc.OrderPacket;

import java.util.List;
import java.util.UUID;

/** Operator-facing fort creation dialog; ownership is assigned from the server-side province. */
final class FortCreationScreen extends Screen {
    private final CampaignManagementScreen parent;
    private EditBox name;
    private int radius = 24;
    private int towers = 2;
    private String status = "Крепость будет принадлежать государству этой провинции";
    private boolean pending;

    FortCreationScreen(CampaignManagementScreen parent) {
        super(Component.literal("MAQAN · Создание крепости"));
        this.parent = parent;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        int cx = width / 2, top = height / 2 - 82;
        name = new EditBox(font, cx - 145, top + 34, 290, 20, Component.literal("Название крепости"));
        name.setMaxLength(48);
        name.setValue("Новая крепость");
        addRenderableWidget(name);
        addRenderableWidget(Button.builder(Component.literal("−"), b -> { radius = Math.max(6, radius - 2); rebuildWidgets(); })
                .bounds(cx - 145, top + 76, 32, 22).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> { radius = Math.min(64, radius + 2); rebuildWidgets(); })
                .bounds(cx - 108, top + 76, 32, 22).build());
        addRenderableWidget(Button.builder(Component.literal("−"), b -> { towers = Math.max(0, towers - 1); rebuildWidgets(); })
                .bounds(cx + 76, top + 76, 32, 22).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> { towers = Math.min(8, towers + 1); rebuildWidgets(); })
                .bounds(cx + 113, top + 76, 32, 22).build());
        addRenderableWidget(Button.builder(Component.literal(pending ? "ОЖИДАНИЕ…" : "СОЗДАТЬ КРЕПОСТЬ"), b -> submit())
                .bounds(cx - 120, top + 112, 240, 24).build()).active = !pending;
        addRenderableWidget(Button.builder(Component.literal("Назад"), b -> minecraft.setScreen(parent))
                .bounds(cx - 45, top + 145, 90, 20).build());
    }

    private void submit() {
        if (pending || name == null || name.getValue().isBlank()) {
            status = "Введите название крепости";
            return;
        }
        pending = true;
        status = "Отправляем запрос серверу…";
        rebuildWidgets();
        CommandMode.send(new OrderPacket(OrderPacket.CAMPAIGN_FORT_CREATE, List.of(), towers,
                0, 0, name.getValue().trim(), false, radius, UUID.randomUUID().toString()));
    }

    static void acceptActionResult(boolean accepted, String message) {
        var mc = net.minecraft.client.Minecraft.getInstance();
        if (mc.screen instanceof FortCreationScreen screen) {
            screen.pending = false;
            screen.status = message == null || message.isBlank()
                    ? (accepted ? "Крепость создана" : "Создание отклонено") : message;
            if (accepted) {
                screen.parent.refresh();
                mc.setScreen(screen.parent);
            } else screen.rebuildWidgets();
        } else if (mc.player != null && message != null && !message.isBlank()) {
            mc.player.displayClientMessage(Component.literal(message), true);
        }
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        int cx = width / 2, top = height / 2 - 82;
        g.fill(cx - 170, top, cx + 170, top + 184, 0xF0101722);
        g.fill(cx - 170, top, cx + 170, top + 2, 0xFFD4AD62);
        g.drawCenteredString(font, "СОЗДАНИЕ КРЕПОСТИ", cx, top + 12, 0xFFF1D89A);
        g.drawString(font, "Название", cx - 145, top + 23, 0xFFB9C5D7, false);
        g.drawString(font, "Радиус: " + radius, cx - 65, top + 82, 0xFFFFFFFF, false);
        g.drawString(font, "Башни: " + towers + "/8", cx + 8, top + 82, 0xFFFFFFFF, false);
        g.drawCenteredString(font, status, cx, top + 169, 0xFFB9C5D7);
        super.render(g, mouseX, mouseY, partialTick);
    }
}
