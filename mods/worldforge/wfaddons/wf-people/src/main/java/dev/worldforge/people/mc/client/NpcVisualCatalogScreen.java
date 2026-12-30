package dev.worldforge.people.mc.client;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Browses data-driven GLB visual profiles from the active resource pack stack.
 * EntityType selection remains available in its own catalog and is not conflated with GLB assets.
 */
final class NpcVisualCatalogScreen extends Screen {
    private final NpcCreationScreen parent;
    private final List<String> all;
    private final List<String> namespaces;
    private final List<Button> rows = new ArrayList<>();
    private EditBox search;
    private String selectedNamespace = "all";
    private int page;

    NpcVisualCatalogScreen(NpcCreationScreen parent) {
        super(Component.literal("Каталог внешности"));
        this.parent = parent;
        java.util.Set<String> ids = new java.util.TreeSet<>(NpcModelCatalog.snapshot().keySet());
        GeckoLibModelProviderRegistry.visualProfiles().forEach(profile -> ids.add(profile.id().toString()));
        this.all = List.copyOf(ids);
        this.namespaces = all.stream().map(NpcVisualCatalogScreen::namespace).distinct().sorted().toList();
    }

    private static String namespace(String id) {
        ResourceLocation parsed = ResourceLocation.tryParse(id);
        return parsed == null ? "unknown" : parsed.getNamespace();
    }

    @Override
    protected void init() {
        int left = width / 2 - 190, top = height / 2 - 150;
        search = new EditBox(font, left + 12, top + 28, 240, 20, Component.literal("Поиск"));
        search.setMaxLength(96);
        search.setHint(Component.literal("ID профиля или namespace"));
        search.setResponder(value -> {
            page = 0;
            rebuildRows();
        });
        addRenderableWidget(search);
        addRenderableWidget(Button.builder(Component.literal("Мод: " + selectedNamespace),
                b -> {
                    int current = namespaces.indexOf(selectedNamespace);
                    selectedNamespace = selectedNamespace.equals("all")
                            ? (namespaces.isEmpty() ? "all" : namespaces.get(0))
                            : current >= namespaces.size() - 1 ? "all" : namespaces.get(current + 1);
                    page = 0;
                    b.setMessage(Component.literal("Мод: " + selectedNamespace));
                    rebuildRows();
                }).bounds(left + 258, top + 28, 108, 20).build());
        rebuildRows();
        addRenderableWidget(Button.builder(Component.literal("◀"),
                b -> { page = Math.max(0, page - 1); rebuildRows(); })
                .bounds(left + 12, top + 284, 42, 20).build());
        addRenderableWidget(Button.builder(Component.literal("▶"),
                b -> { page = Math.min(Math.max(0, (filtered().size() - 1) / 9), page + 1); rebuildRows(); })
                .bounds(left + 324, top + 284, 42, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Назад"),
                b -> Minecraft.getInstance().setScreen(parent))
                .bounds(left + 258, top + 284, 60, 20).build());
    }

    private List<String> filtered() {
        String query = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        return all.stream()
                .filter(id -> selectedNamespace.equals("all") || namespace(id).equals(selectedNamespace))
                .filter(id -> {
                    if (query.isBlank() || id.toLowerCase(Locale.ROOT).contains(query)) return true;
                    ResourceLocation resourceId = ResourceLocation.tryParse(id);
                    if (resourceId == null) return false;
                    NpcVisualAdapter adapter = NpcVisualAdapterRegistry.findFor(resourceId).orElse(null);
                    return adapter != null && (adapter.id().toString().contains(query)
                            || adapter.displayName().toLowerCase(Locale.ROOT).contains(query));
                })
                .toList();
    }

    private void rebuildRows() {
        for (Button row : rows) removeWidget(row);
        rows.clear();
        List<String> filtered = filtered();
        int pages = Math.max(1, (filtered.size() + 7) / 8);
        page = Math.max(0, Math.min(page, pages - 1));
        int left = width / 2 - 190, top = height / 2 - 150;
        int from = page * 8;
        for (int i = from; i < Math.min(filtered.size(), from + 8); i++) {
            String id = filtered.get(i);
            NpcModelCatalog.Definition definition = NpcModelCatalog.find(id).orElse(null);
            GeckoLibModelProvider.VisualProfile providerProfile = GeckoLibModelProviderRegistry.visualProfiles()
                    .stream().filter(profile -> profile.id().toString().equals(id)).findFirst().orElse(null);
            ResourceLocation resourceId = ResourceLocation.tryParse(id);
            NpcVisualAdapter adapter = resourceId == null ? null
                    : NpcVisualAdapterRegistry.findAnyFor(resourceId).orElse(null);
            String renderer = adapter == null ? "нет адаптера"
                    : adapter.isAvailable() ? adapter.displayName() : adapter.displayName() + " · недоступен";
            String detail = providerProfile != null
                    ? id + " · " + providerProfile.displayName() + " · " + renderer
                    : (definition == null ? id : id + " · " + definition.model()) + " · " + renderer;
            Button row = Button.builder(Component.literal(detail),
                    b -> {
                        parent.selectVisualProfile(id);
                        Minecraft.getInstance().setScreen(parent);
                    }).bounds(left + 12, top + 84 + (i - from) * 22, 354, 20).build();
            rows.add(row);
            addRenderableWidget(row);
        }
    }

    @Override
    public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        renderBackground(graphics);
        int left = width / 2 - 190, top = height / 2 - 150;
        graphics.fill(left, top, left + 378, top + 316, 0xEE101821);
        graphics.fill(left, top, left + 378, top + 2, 0xFFD4AD68);
        graphics.drawString(font, "ВНЕШНОСТЬ · ДОСТУПНЫЕ ВИЗУАЛЬНЫЕ АДАПТЕРЫ",
                left + 12, top + 10, 0xFFF1D9A4);
        int adapterLine = 42;
        for (NpcVisualAdapter adapter : NpcVisualAdapterRegistry.snapshot()) {
            String status = adapter.displayName() + ": " + adapter.integrationStatus();
            graphics.drawString(font, font.plainSubstrByWidth(status, 350),
                    left + 12, top + adapterLine, adapter.isAvailable() ? 0xFF9FC7E8 : 0xFFFFC477);
            adapterLine += 12;
        }
        List<String> filtered = filtered();
        int pages = Math.max(1, (filtered.size() + 7) / 8);
        graphics.drawString(font, "Найдено: " + filtered.size() + " · Страница " + (page + 1) + "/" + pages,
                left + 12, top + 270, 0xFFB9C7D8);
        if (filtered.isEmpty()) graphics.drawCenteredString(font,
                "Нет профилей. Мод может предоставить их через visual provider.",
                left + 189, top + 180, 0xFFFFC477);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }
}
