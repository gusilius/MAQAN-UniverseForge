package dev.worldforge.people.mc.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Searchable view over the real Forge EntityType registry, including installed mod namespaces. */
final class NpcEntityCatalogScreen extends Screen {
    private final NpcCreationScreen parent;
    private final List<ResourceLocation> all = ForgeRegistries.ENTITY_TYPES.getValues().stream()
            .filter(type -> ForgeRegistries.ENTITY_TYPES.getKey(type) != null)
            .filter(type -> net.minecraft.world.entity.Mob.class.isAssignableFrom(type.getBaseClass()))
            .map(ForgeRegistries.ENTITY_TYPES::getKey).sorted().toList();
    private final List<String> namespaces = all.stream().map(ResourceLocation::getNamespace)
            .distinct().sorted().toList();
    private final List<Button> rows = new ArrayList<>();
    private EditBox search;
    private String namespace = "all";
    private String searchText = "";
    private int page;

    NpcEntityCatalogScreen(NpcCreationScreen parent) {
        super(Component.literal("Каталог сущностей"));
        this.parent = parent;
    }

    @Override protected void init() {
        int left = width / 2 - 190, top = height / 2 - 150;
        search = new EditBox(font, left + 12, top + 28, 240, 20, Component.literal("Поиск"));
        search.setMaxLength(96);
        search.setHint(Component.literal("ID сущности или название мода"));
        search.setValue(searchText);
        search.setResponder(value -> {
            searchText = value;
            page = 0;
            rebuildWidgets();
        });
        addRenderableWidget(search);
        addRenderableWidget(Button.builder(Component.literal("Мод: " + namespace),
                b -> { cycleNamespace(); rebuildWidgets(); })
                .bounds(left + 258, top + 28, 108, 20).build());
        List<ResourceLocation> filtered = filtered();
        int pages = Math.max(1, (filtered.size() + 9) / 10);
        page = Math.max(0, Math.min(page, pages - 1));
        int from = page * 10;
        for (int i = from; i < Math.min(filtered.size(), from + 10); i++) {
            ResourceLocation id = filtered.get(i);
            Button row = Button.builder(Component.literal(id.getNamespace() + "  /  " + id.getPath()),
                    b -> { parent.selectEntityType(id); Minecraft.getInstance().setScreen(parent); })
                    .bounds(left + 12, top + 58 + (i - from) * 22, 354, 20).build();
            rows.add(row);
            addRenderableWidget(row);
        }
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> { page = Math.max(0, page - 1); rebuildWidgets(); })
                .bounds(left + 12, top + 284, 42, 20).build());
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> { page = Math.min(pages - 1, page + 1); rebuildWidgets(); })
                .bounds(left + 324, top + 284, 42, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Назад"), b -> Minecraft.getInstance().setScreen(parent))
                .bounds(left + 258, top + 284, 60, 20).build());
    }

    private List<ResourceLocation> filtered() {
        String query = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        return all.stream().filter(id -> namespace.equals("all") || id.getNamespace().equals(namespace))
                .filter(id -> query.isBlank() || id.toString().toLowerCase(Locale.ROOT).contains(query))
                .toList();
    }

    private void cycleNamespace() {
        int current = namespaces.indexOf(namespace);
        namespace = namespace.equals("all") ? (namespaces.isEmpty() ? "all" : namespaces.get(0))
                : current >= namespaces.size() - 1 ? "all" : namespaces.get(current + 1);
        page = 0;
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        int left = width / 2 - 190, top = height / 2 - 150;
        graphics.fill(left, top, left + 378, top + 316, 0xEE101821);
        graphics.fill(left, top, left + 378, top + 2, 0xFFD4AD68);
        graphics.drawString(font, "КАТАЛОГ МОДОВ · УПРАВЛЯЕМЫЕ MOB EntityType", left + 12, top + 10, 0xFFF1D9A4);
        List<ResourceLocation> filtered = filtered();
        int pages = Math.max(1, (filtered.size() + 9) / 10);
        graphics.drawString(font, "Найдено: " + filtered.size() + " · Страница " + (page + 1) + "/" + pages,
                left + 12, top + 270, 0xFFB9C7D8);
        if (filtered.isEmpty()) graphics.drawCenteredString(font, "Нет Mob-сущностей по заданным фильтрам",
                left + 189, top + 150, 0xFFFF8888);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public boolean isPauseScreen() { return false; }
}
