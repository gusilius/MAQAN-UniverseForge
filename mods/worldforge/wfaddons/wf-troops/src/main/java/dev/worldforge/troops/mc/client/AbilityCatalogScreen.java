package dev.worldforge.troops.mc.client;

import dev.worldforge.people.CharacterAbilityCatalog;
import dev.worldforge.people.mc.ExternalAbilityBridge;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.*;
import java.util.function.Consumer;

/**
 * Picker over the existing CharacterAbilityCatalog. It does not own or persist abilities:
 * selection is returned to EntityProductEditorScreen, which continues to save TroopDefs.
 */
public final class AbilityCatalogScreen extends Screen {
    private static final int PAGE_SIZE = 8;
    private final Screen parent;
    private final Consumer<String> onApply;
    private final LinkedHashSet<String> selected = new LinkedHashSet<>();
    private final List<CharacterAbilityCatalog.Definition> abilities;
    private final List<Button> rows = new ArrayList<>();
    private int page;

    public AbilityCatalogScreen(Screen parent, String currentValue, Consumer<String> onApply) {
        super(Component.literal("MAQAN · Каталог способностей"));
        this.parent = Objects.requireNonNull(parent);
        this.onApply = Objects.requireNonNull(onApply);
        if (currentValue != null) for (String token : currentValue.split("[,;\\s]+"))
            if (!token.isBlank()) selected.add(token.trim());
        this.abilities = CharacterAbilityCatalog.snapshot();
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        rows.clear();
        int left = width / 2 - 190;
        int top = Math.max(42, height / 7);
        for (int i = 0; i < PAGE_SIZE; i++) {
            final int slot = i;
            Button row = Button.builder(Component.empty(), button -> toggle(slot))
                    .bounds(left, top + i * 27, 380, 23).build();
            rows.add(row);
            addRenderableWidget(row);
        }
        addRenderableWidget(Button.builder(Component.literal("‹"), b -> {
            if (page > 0) { page--; refreshRows(); }
        }).bounds(left, top + PAGE_SIZE * 27 + 5, 35, 20).build());
        addRenderableWidget(Button.builder(Component.literal("›"), b -> {
            if ((page + 1) * PAGE_SIZE < abilities.size()) { page++; refreshRows(); }
        }).bounds(left + 40, top + PAGE_SIZE * 27 + 5, 35, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Добавить выбранные"), b -> {
            onApply.accept(String.join(", ", selected));
            minecraft.setScreen(parent);
        }).bounds(left + 190, top + PAGE_SIZE * 27 + 5, 190, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Отмена"), b -> minecraft.setScreen(parent))
                .bounds(left + 80, top + PAGE_SIZE * 27 + 5, 100, 20).build());
        refreshRows();
    }

    private void toggle(int slot) {
        int index = page * PAGE_SIZE + slot;
        if (index < 0 || index >= abilities.size()) return;
        String id = abilities.get(index).id();
        if (!selected.add(id)) selected.remove(id);
        refreshRows();
    }

    private void refreshRows() {
        for (int i = 0; i < rows.size(); i++) {
            int index = page * PAGE_SIZE + i;
            Button row = rows.get(i);
            if (index >= abilities.size()) {
                row.visible = false;
                row.active = false;
                continue;
            }
            CharacterAbilityCatalog.Definition ability = abilities.get(index);
            row.visible = true;
            row.active = true;
            boolean executable = ExternalAbilityBridge.canExecute(ability.id());
            String marker = selected.contains(ability.id()) ? "✓ " : "+ ";
            String state = executable ? "ГОТОВО" : "НЕТ ИСПОЛНИТЕЛЯ";
            String label = marker + ability.id() + " · " + ability.name() + " [" + ability.category()
                    + "] · " + state;
            row.setMessage(Component.literal(font.plainSubstrByWidth(label, 370)));
        }
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        graphics.drawCenteredString(font, "КАТАЛОГ УСТАНОВЛЕННЫХ И ВСТРОЕННЫХ СПОСОБНОСТЕЙ",
                width / 2, Math.max(24, height / 7 - 18), 0xE8C878);
        long executableCount = abilities.stream().filter(a -> ExternalAbilityBridge.canExecute(a.id())).count();
        graphics.drawCenteredString(font, "Выбрано: " + selected.size() + " · Исполняемых: " + executableCount
                        + "/" + abilities.size() + " · Страница " + (page + 1) + "/"
                        + Math.max(1, (abilities.size() + PAGE_SIZE - 1) / PAGE_SIZE),
                width / 2, Math.max(38, height / 7 - 3), 0xC8D8E8);
        if (abilities.isEmpty()) graphics.drawCenteredString(font,
                "Каталог пуст: проверьте загрузку wf-people и установленных модов.", width / 2, height / 2, 0xFF9999);
        super.render(graphics, mouseX, mouseY, partialTick);
    }
}
