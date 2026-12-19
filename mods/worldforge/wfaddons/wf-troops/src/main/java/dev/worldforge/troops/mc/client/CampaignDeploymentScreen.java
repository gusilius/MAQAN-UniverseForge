package dev.worldforge.troops.mc.client;

import dev.worldforge.troops.Formations;
import dev.worldforge.troops.mc.OrderPacket;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.List;
import java.util.UUID;

/** Pre-battle formation selection. The server remains authoritative for the immutable deployment plan. */
public final class CampaignDeploymentScreen extends Screen {
    private final String encounterId;
    private final Screen parent;
    private Formations.Type formation = Formations.Type.BLOCK;
    private String status = "Выберите построение перед началом боя";
    private boolean submitting;
    private static CampaignDeploymentScreen current;

    public CampaignDeploymentScreen(String encounterId, Screen parent) {
        super(Component.literal("MAQAN · Развёртывание армии"));
        this.encounterId = encounterId;
        this.parent = parent;
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        current = this;
        int panel = Math.min(440, width - 24);
        int left = (width - panel) / 2;
        int top = Math.max(24, (height - 220) / 2);
        int buttonWidth = Math.max(84, (panel - 36) / 2);
        Formations.Type[] choices = {
                Formations.Type.LINE, Formations.Type.BLOCK,
                Formations.Type.COLUMN, Formations.Type.WEDGE,
                Formations.Type.LOOSE, Formations.Type.CIRCLE
        };
        for (int i = 0; i < choices.length; i++) {
            Formations.Type choice = choices[i];
            int x = left + 12 + (i % 2) * (buttonWidth + 8);
            int y = top + 52 + (i / 2) * 28;
            addRenderableWidget(Button.builder(Component.literal(
                    (formation == choice ? "✓ " : "") + choice.title), b -> {
                formation = choice;
                status = "Выбрано построение: " + choice.title;
                rebuildWidgets();
            }).bounds(x, y, buttonWidth, 22).build());
        }
        addRenderableWidget(Button.builder(Component.literal("Назад"), b -> minecraft.setScreen(parent))
                .bounds(left + 12, top + 174, 100, 24).build());
        addRenderableWidget(Button.builder(Component.literal(submitting ? "Ожидание сервера…" : "Начать сражение"), b -> begin())
                .bounds(left + panel - 154, top + 174, 142, 24).build());
    }

    private void begin() {
        if (minecraft == null || minecraft.player == null || submitting) return;
        submitting = true;
        status = "Формация отправлена. Ожидаем подтверждение сервера…";
        CommandMode.send(new OrderPacket(OrderPacket.CAMPAIGN_BATTLE_CHOOSE, List.of(), 0,
                0, 0, encounterId, false, formation.ordinal(), UUID.randomUUID().toString()));
        rebuildWidgets();
    }

    /** The deployment window remains open until the authoritative server receipt arrives. */
    public static void acceptActionResult(boolean accepted, String message) {
        CampaignDeploymentScreen screen = current;
        if (screen == null) return;
        screen.submitting = false;
        screen.status = message == null || message.isBlank()
                ? (accepted ? "Сражение подготовлено" : "Сервер отклонил развёртывание") : message;
        if (accepted && screen.minecraft != null) screen.minecraft.setScreen(screen.parent);
        else screen.rebuildWidgets();
    }

    @Override public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        int panel = Math.min(440, width - 24);
        int left = (width - panel) / 2;
        int top = Math.max(24, (height - 220) / 2);
        g.fill(left, top, left + panel, top + 220, 0xF0101722);
        g.fill(left, top, left + panel, top + 2, 0xFFD4AD62);
        g.drawString(font, "ПРЕДБОЕВОЕ РАЗВЁРТЫВАНИЕ", left + 14, top + 14, 0xFFF1D89A, false);
        g.drawString(font, "Выберите форму линии, колонны или клина.", left + 14, top + 30, 0xFFB9C5D7, false);
        g.drawString(font, "Слоты подразделений будут назначены сервером.", left + 14, top + 42, 0xFFB9C5D7, false);
        g.drawString(font, status, left + 14, top + 150, 0xFFB8C4D4, false);
        super.render(g, mouseX, mouseY, partialTick);
    }

    @Override public void onClose() {
        if (current == this) current = null;
        if (minecraft != null) minecraft.setScreen(parent);
    }
}