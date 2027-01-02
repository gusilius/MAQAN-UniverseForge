package dev.worldforge.people.mc.client;

import dev.worldforge.people.CharacterAbilityCatalog;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Searchable picker over the canonical ability catalog. Optional-mod abilities are surfaced
 * by CharacterAbilityCatalog discovery and retain their namespaced IDs when selected.
 */
final class NpcAbilityCatalogScreen extends Screen {
    private final Screen parent;
    private final Consumer<String> onSelect;
    private final List<CharacterAbilityCatalog.Definition> entries = new ArrayList<>();
    private EditBox search;
    private int scroll;

    NpcAbilityCatalogScreen(Screen parent, Consumer<String> onSelect) {
        super(Component.literal("Каталог способностей"));
        this.parent = parent;
        this.onSelect = onSelect;
        entries.addAll(CharacterAbilityCatalog.snapshot());
    }

    @Override
    protected void init() {
        int panelX = Math.max(12, (width - 430) / 2);
        int panelY = Math.max(12, (height - 300) / 2);
        search = new EditBox(font, panelX + 12, panelY + 30, 406, 20, Component.literal("Поиск"));
        search.setMaxLength(128);
        search.setHint(Component.literal("Название, ID, мод или категория"));
        search.setResponder(value -> scroll = 0);
        addRenderableWidget(search);
    }

    private List<CharacterAbilityCatalog.Definition> visible() {
        String query = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        return entries.stream().filter(definition -> query.isBlank()
                || definition.id().toLowerCase(Locale.ROOT).contains(query)
                || definition.name().toLowerCase(Locale.ROOT).contains(query)
                || definition.description().toLowerCase(Locale.ROOT).contains(query)
                || definition.category().name().toLowerCase(Locale.ROOT).contains(query)
                || source(definition.id()).contains(query)).toList();
    }

    private static String source(String id) {
        int separator = id.indexOf(':');
        return separator > 0 ? id.substring(0, separator) : "maqan";
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        int panelX = Math.max(12, (width - 430) / 2);
        int panelY = Math.max(12, (height - 300) / 2);
        int panelH = Math.min(300, height - panelY * 2);
        graphics.fill(panelX, panelY, panelX + 430, panelY + panelH, 0xEE101821);
        graphics.fill(panelX, panelY, panelX + 430, panelY + 2, 0xFFD4AD68);
        graphics.drawString(font, "СПОСОБНОСТИ · ВСТРОЕННЫЕ ИЗ МОДОВ",
                panelX + 12, panelY + 10, 0xFFF1D9A4);
        List<CharacterAbilityCatalog.Definition> visible = visible();
        int rowY = panelY + 58;
        int rowH = 27;
        int rows = Math.max(1, (panelH - 94) / rowH);
        int maxScroll = Math.max(0, visible.size() - rows);
        scroll = Math.max(0, Math.min(scroll, maxScroll));
        for (int i = 0; i < rows && i + scroll < visible.size(); i++) {
            CharacterAbilityCatalog.Definition definition = visible.get(i + scroll);
            int y = rowY + i * rowH;
            boolean hover = mouseX >= panelX + 10 && mouseX <= panelX + 420
                    && mouseY >= y && mouseY < y + rowH - 2;
            graphics.fill(panelX + 10, y, panelX + 420, y + rowH - 2,
                    hover ? 0xFF354354 : 0xFF202B38);
            String title = font.plainSubstrByWidth(definition.name(), 205);
            graphics.drawString(font, title, panelX + 16, y + 3, 0xFFE8D5AD);
            String origin = source(definition.id()) + " · " + definition.category().name();
            graphics.drawString(font, font.plainSubstrByWidth(origin, 180),
                    panelX + 226, y + 3, 0xFF9FC7E8);
            graphics.drawString(font, font.plainSubstrByWidth(definition.id(), 390),
                    panelX + 16, y + 14, 0xFF9AA8B8);
        }
        graphics.drawString(font, visible.size() + " способностей · колесо мыши для прокрутки",
                panelX + 12, panelY + panelH - 27, 0xFF8998A8);
        graphics.drawString(font, "Esc · назад", panelX + 350, panelY + panelH - 27, 0xFFB9C7D8);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button == 0) {
            int panelX = Math.max(12, (width - 430) / 2);
            int panelY = Math.max(12, (height - 300) / 2);
            int panelH = Math.min(300, height - panelY * 2);
            int rowY = panelY + 58;
            int rowH = 27;
            List<CharacterAbilityCatalog.Definition> visible = visible();
            int rows = Math.max(1, (panelH - 94) / rowH);
            int maxScroll = Math.max(0, visible.size() - rows);
            scroll = Math.max(0, Math.min(scroll, maxScroll));
            int index = (int) ((mouseY - rowY) / rowH) + scroll;
            if (mouseX >= panelX + 10 && mouseX <= panelX + 420
                    && mouseY >= rowY && index >= scroll && index < visible.size()
                    && index < scroll + rows) {
                onSelect.accept(visible.get(index).id());
                Minecraft.getInstance().setScreen(parent);
                return true;
            }
        }
        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int panelY = Math.max(12, (height - 300) / 2);
        int panelH = Math.min(300, height - panelY * 2);
        int rows = Math.max(1, (panelH - 94) / 27);
        scroll = Math.max(0, Math.min(Math.max(0, visible().size() - rows),
                scroll - (int) Math.signum(delta) * 2));
        return true;
    }

    @Override
    public void onClose() {
        Minecraft.getInstance().setScreen(parent);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
