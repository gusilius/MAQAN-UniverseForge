package dev.worldforge.mod.client;

import dev.worldforge.mod.Markers;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.registries.ForgeRegistries;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/** Operator workbench for placing and validating political-map world objects. */
public final class WorldObjectAdminScreen extends Screen {
    private static final int LEFT_W = 176;
    private int typeIndex;
    private int selectedIndex;
    private int scroll;
    private List<WorldObjectVisualCatalog.Entry> choices = List.of();
    private String status = "Выберите тип и визуальный профиль.";

    public WorldObjectAdminScreen() {
        super(Component.literal("WorldForge · мастерская объектов"));
        refresh();
    }

    public static void open() {
        Minecraft.getInstance().setScreen(new WorldObjectAdminScreen());
    }

    @Override public boolean isPauseScreen() { return false; }

    private String type() {
        return Markers.TYPES.get(Math.floorMod(typeIndex, Markers.TYPES.size()));
    }

    private void refresh() {
        choices = WorldObjectVisualCatalog.choicesFor(type());
        selectedIndex = Math.max(0, Math.min(selectedIndex, choices.size() - 1));
        scroll = 0;
        status = choices.isEmpty() ? "Для этого типа пока нет совместимых профилей." : "Профили загружены.";
    }

    private WorldObjectVisualCatalog.Entry selected() {
        return choices.isEmpty() ? null : choices.get(Math.floorMod(selectedIndex, choices.size()));
    }

    private String assetState(WorldObjectVisualCatalog.Entry entry) {
        if (entry == null) return "НЕТ ПРОФИЛЯ";
        String model = entry.profile().rtsModel();
        boolean missingModelReference = !model.isBlank();
        if (!model.isBlank()) {
            ResourceLocation id = ResourceLocation.tryParse(model);
            if (id != null && minecraft != null
                    && minecraft.getResourceManager().getResource(id).isPresent())
                return "ФАЙЛ МОДЕЛИ НАЙДЕН · ЗАГРУЗЧИК ПРОВЕРЯЕТСЯ";
        }
        String item = entry.profile().mapItem();
        ResourceLocation itemId = ResourceLocation.tryParse(item);
        if (itemId != null) {
            var value = ForgeRegistries.ITEMS.getValue(itemId);
            if (value != null && value != net.minecraft.world.item.Items.AIR)
                return missingModelReference
                        ? "GLB НЕ НАЙДЕН · ИКОНКА ПРЕДМЕТА"
                        : "ИКОНКА ПРЕДМЕТА · FALLBACK";
        }
        return missingModelReference
                ? "GLB НЕ НАЙДЕН · ВЕКТОРНЫЙ FALLBACK"
                : "НЕТ 3D-АССЕТА · ВЕКТОРНЫЙ FALLBACK";
    }

    private void place() {
        WorldObjectVisualCatalog.Entry entry = selected();
        if (entry == null || minecraft == null || minecraft.player == null) return;
        if (!minecraft.player.hasPermissions(2)) {
            status = "Нужны права оператора (уровень 2).";
            return;
        }
        if (ClientState.state == null) {
            status = "Политическая карта ещё не загружена.";
            return;
        }
        MapScreen.beginAdminPlacement(type(), entry.id());
        minecraft.setScreen(new MapScreen());
    }

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float partialTick) {
        renderBackground(g);
        int panelW = Math.min(820, width - 24);
        int panelH = Math.min(540, height - 24);
        int left = (width - panelW) / 2, top = (height - panelH) / 2;
        int right = left + panelW, bottom = top + panelH;
        g.fill(left, top, right, bottom, 0xF0091019);
        g.renderOutline(left, top, panelW, panelH, 0xFFD5AD68);
        g.renderOutline(left + 3, top + 3, panelW - 6, panelH - 6, 0xFF34495B);
        g.fill(left + 1, top + 1, right - 1, top + 4, 0xFFD5AD68);
        g.drawString(font, "МАСТЕРСКАЯ ОБЪЕКТОВ МИРА", left + 16, top + 13, 0xFFF1D9A4, false);
        g.drawString(font, "F7 · Администрирование · F8 · Размещение стратегической армии",
                left + 16, top + 29, 0xFF8999AB, false);

        int contentTop = top + 54;
        int contentBottom = bottom - 58;
        int listX = left + 10;
        g.fill(listX, contentTop, listX + LEFT_W, contentBottom, 0xFF101923);
        g.renderOutline(listX, contentTop, LEFT_W, contentBottom - contentTop, 0xFF34495B);
        g.drawString(font, "ТИП ОБЪЕКТА", listX + 10, contentTop + 9, 0xFFD5AD68, false);
        int typeY = contentTop + 27;
        int typeRow = 22;
        int typeVisible = Math.max(1, (contentBottom - typeY - 8) / typeRow);
        int typeScroll = Math.max(0, Math.min(typeIndex - typeVisible + 1,
                Math.max(0, Markers.TYPES.size() - typeVisible)));
        for (int i = typeScroll; i < Math.min(Markers.TYPES.size(), typeScroll + typeVisible); i++) {
            int y = typeY + (i - typeScroll) * typeRow;
            boolean active = i == typeIndex;
            boolean hover = mouseX >= listX + 5 && mouseX < listX + LEFT_W - 5
                    && mouseY >= y && mouseY < y + typeRow - 2;
            g.fill(listX + 5, y, listX + LEFT_W - 5, y + typeRow - 2,
                    active ? 0xFF344354 : hover ? 0xFF202F3D : 0xFF17222D);
            if (active) g.fill(listX + 5, y, listX + 8, y + typeRow - 2, 0xFFE6C068);
            g.drawString(font, typeLabel(Markers.TYPES.get(i)), listX + 14, y + 6,
                    active ? 0xFFFFD987 : 0xFFCAD3DE, false);
        }

        int detailX = listX + LEFT_W + 12;
        int detailW = right - detailX - 10;
        g.drawString(font, "СОВМЕСТИМЫЕ ВИЗУАЛЬНЫЕ ПРОФИЛИ · " + type().toUpperCase(java.util.Locale.ROOT),
                detailX + 5, contentTop + 9, 0xFFD5AD68, false);
        int gridTop = contentTop + 28;
        int cols = detailW >= 430 ? 2 : 1;
        int gap = 7, rowH = 64;
        int cardW = Math.max(1, (detailW - 10 - (cols - 1) * gap) / cols);
        int rows = (choices.size() + cols - 1) / cols;
        int visibleRows = Math.max(1, (contentBottom - gridTop - 8) / (rowH + gap));
        scroll = Math.max(0, Math.min(scroll, Math.max(0, rows - visibleRows)));
        g.enableScissor(detailX, gridTop, right - 8, contentBottom - 5);
        for (int i = 0; i < choices.size(); i++) {
            int row = i / cols, col = i % cols;
            if (row < scroll || row >= scroll + visibleRows) continue;
            int x = detailX + 5 + col * (cardW + gap);
            int y = gridTop + (row - scroll) * (rowH + gap);
            WorldObjectVisualCatalog.Entry entry = choices.get(i);
            boolean active = i == selectedIndex;
            boolean hover = mouseX >= x && mouseX < x + cardW && mouseY >= y && mouseY < y + rowH;
            g.fill(x, y, x + cardW, y + rowH, active ? 0xFF2B3B4B : hover ? 0xFF202E3A : 0xFF121C26);
            g.renderOutline(x, y, cardW, rowH, active ? 0xFFE6C068 : 0xFF34495B);
            drawModelPreview(g, entry, x + 8, y + 12);
            int tx = x + 48;
            g.drawString(font, font.plainSubstrByWidth(entry.displayName(), cardW - 56),
                    tx, y + 7, active ? 0xFFFFD987 : 0xFFE1E7EF, false);
            g.drawString(font, font.plainSubstrByWidth(entry.id(), cardW - 56),
                    tx, y + 21, 0xFF8C9CAF, false);
            String modelStatus = assetState(entry);
            g.drawString(font, font.plainSubstrByWidth(modelStatus, cardW - 56),
                    tx, y + 37, modelStatus.startsWith("НЕТ") || modelStatus.startsWith("GLB НЕ НАЙДЕН")
                            ? 0xFFFF9A80
                            : modelStatus.startsWith("ФАЙЛ МОДЕЛИ НАЙДЕН") ? 0xFFE6C068 : 0xFF91C7A4, false);
        }
        g.disableScissor();

        int footerY = bottom - 49;
        WorldObjectVisualCatalog.Entry entry = selected();
        g.fill(left + 10, footerY, right - 10, bottom - 10, 0xFF111A24);
        g.drawString(font, entry == null ? status : entry.description().isBlank()
                ? "Выбрано: " + entry.displayName() + " · " + assetState(entry)
                : font.plainSubstrByWidth(entry.description(), panelW - 300),
                left + 18, footerY + 8, 0xFFB8C4D2, false);
        g.drawString(font, status, left + 18, footerY + 25, 0xFF8192A5, false);
        int buttonW = 218, buttonH = 30, bx = right - buttonW - 20, by = footerY + 8;
        boolean buttonHover = mouseX >= bx && mouseX < bx + buttonW && mouseY >= by && mouseY < by + buttonH;
        g.fill(bx, by, bx + buttonW, by + buttonH, buttonHover ? 0xFF5A4930 : 0xFF3C3428);
        g.renderOutline(bx, by, buttonW, buttonH, 0xFFE6C068);
        g.drawCenteredString(font, "ВЫБРАТЬ ТОЧКУ НА КАРТЕ", bx + buttonW / 2, by + 11, 0xFFFFE7B3);
        super.render(g, mouseX, mouseY, partialTick);
    }

    private void drawModelPreview(GuiGraphics g, WorldObjectVisualCatalog.Entry entry, int x, int y) {
        g.fill(x - 3, y - 3, x + 34, y + 37, 0xFF080D14);
        g.renderOutline(x - 3, y - 3, 37, 40, 0xFF3B4B5B);
        String modelId = entry.profile().rtsModel().isBlank()
                ? entry.profile().dioramaModel() : entry.profile().rtsModel();
        if (WorldObjectModelPreview.render(g, modelId, x - 1, y - 1, 32, 32, 0.0F)) {
            g.drawCenteredString(font, "3D", x + 14, y + 27, 0xFFE6C068);
            return;
        }
        String textureId = entry.previewTexture().isBlank()
                ? entry.profile().mapTexture() : entry.previewTexture();
        ResourceLocation texture = ResourceLocation.tryParse(textureId);
        if (texture != null && minecraft != null
                && minecraft.getResourceManager().getResource(texture).isPresent()) {
            g.blit(texture, x + 3, y + 3, 0, 0, 28, 28, 28, 28);
            return;
        }
        ResourceLocation itemId = ResourceLocation.tryParse(entry.profile().mapItem());
        if (itemId != null) {
            var item = ForgeRegistries.ITEMS.getValue(itemId);
            if (item != null && item != net.minecraft.world.item.Items.AIR) {
                g.renderItem(item.getDefaultInstance(), x + 7, y + 7);
                g.drawCenteredString(font, "ICON", x + 14, y + 27, 0xFFE6C068);
                return;
            }
        }
        g.drawCenteredString(font, entry.profile().icon().substring(0, 1).toUpperCase(),
                x + 14, y + 11, 0xFFE6C068);
    }

    private static String typeLabel(String type) {
        return switch (type) {
            case "capital" -> "Столица";
            case "city" -> "Город";
            case "settlement" -> "Поселение";
            case "village" -> "Деревня";
            case "castle" -> "Замок";
            case "fort" -> "Форт / крепость";
            case "port" -> "Порт";
            case "ruin" -> "Руины";
            case "camp" -> "Лагерь";
            case "temple" -> "Храм";
            case "mine" -> "Шахта";
            case "army" -> "Армия / дозор / отряд";
            case "corps" -> "Корпус";
            case "unit" -> "Подразделение";
            case "commander" -> "Командир";
            case "caravan" -> "Караван";
            default -> "Другой объект";
        };
    }

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        if (button != 0) return super.mouseClicked(mouseX, mouseY, button);
        int panelW = Math.min(820, width - 24), panelH = Math.min(540, height - 24);
        int left = (width - panelW) / 2, top = (height - panelH) / 2;
        int contentTop = top + 54, contentBottom = top + panelH - 58;
        int listX = left + 10, typeY = contentTop + 27, typeRow = 22;
        int typeVisible = Math.max(1, (contentBottom - typeY - 8) / typeRow);
        int typeScroll = Math.max(0, Math.min(typeIndex - typeVisible + 1,
                Math.max(0, Markers.TYPES.size() - typeVisible)));
        if (mouseX >= listX + 5 && mouseX < listX + LEFT_W - 5
                && mouseY >= typeY && mouseY < contentBottom) {
            int row = (int) ((mouseY - typeY) / typeRow) + typeScroll;
            if (row >= 0 && row < Markers.TYPES.size()) {
                typeIndex = row;
                selectedIndex = 0;
                refresh();
                return true;
            }
        }
        int detailX = listX + LEFT_W + 12, detailW = left + panelW - detailX - 10;
        int gridTop = contentTop + 28, cols = detailW >= 430 ? 2 : 1;
        int gap = 7, rowH = 64, cardW = Math.max(1, (detailW - 10 - (cols - 1) * gap) / cols);
        int col = (int) ((mouseX - (detailX + 5)) / (cardW + gap));
        int row = (int) ((mouseY - gridTop) / (rowH + gap)) + scroll;
        int index = row * cols + col;
        if (col >= 0 && col < cols && row >= 0 && index >= 0 && index < choices.size()) {
            int x = detailX + 5 + col * (cardW + gap);
            int y = gridTop + (row - scroll) * (rowH + gap);
            if (mouseX >= x && mouseX < x + cardW && mouseY >= y && mouseY < y + rowH) {
                selectedIndex = index;
                status = "Выбран профиль " + choices.get(index).id();
                return true;
            }
        }
        int bx = left + panelW - 238, by = top + panelH - 41;
        if (mouseX >= bx && mouseX < bx + 218 && mouseY >= by && mouseY < by + 30) {
            place();
            return true;
        }
        return true;
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double delta) {
        int panelW = Math.min(820, width - 24), panelH = Math.min(540, height - 24);
        int left = (width - panelW) / 2, top = (height - panelH) / 2;
        int contentTop = top + 54, contentBottom = top + panelH - 58;
        int detailX = left + 10 + LEFT_W + 12, detailW = left + panelW - detailX - 10;
        if (mouseX < detailX || mouseX >= detailX + detailW || mouseY < contentTop + 28 || mouseY >= contentBottom)
            return super.mouseScrolled(mouseX, mouseY, delta);
        int cols = detailW >= 430 ? 2 : 1, rowH = 64, gap = 7;
        int rows = (choices.size() + cols - 1) / cols;
        int visibleRows = Math.max(1, (contentBottom - (contentTop + 28) - 8) / (rowH + gap));
        scroll = Math.max(0, Math.min(scroll + (delta < 0 ? 1 : -1), Math.max(0, rows - visibleRows)));
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_ESCAPE) { onClose(); return true; }
        if (key == GLFW.GLFW_KEY_F8 && minecraft != null && minecraft.player != null
                && minecraft.player.hasPermissions(2)) {
            minecraft.player.connection.sendCommand("wfarmy admin screen");
            return true;
        }
        if (key == GLFW.GLFW_KEY_UP) { typeIndex = Math.floorMod(typeIndex - 1, Markers.TYPES.size()); refresh(); return true; }
        if (key == GLFW.GLFW_KEY_DOWN) { typeIndex = Math.floorMod(typeIndex + 1, Markers.TYPES.size()); refresh(); return true; }
        if (key == GLFW.GLFW_KEY_LEFT) { selectedIndex = Math.max(0, selectedIndex - 1); return true; }
        if (key == GLFW.GLFW_KEY_RIGHT) { selectedIndex = Math.min(Math.max(0, choices.size() - 1), selectedIndex + 1); return true; }
        if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { place(); return true; }
        return super.keyPressed(key, scanCode, modifiers);
    }
}
