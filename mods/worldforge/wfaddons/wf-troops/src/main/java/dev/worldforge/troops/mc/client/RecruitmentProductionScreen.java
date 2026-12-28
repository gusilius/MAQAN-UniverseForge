package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.client.ClientViews;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Server-authoritative production panel for one exact settlement building. */
public final class RecruitmentProductionScreen extends Screen {
    private record UnitRow(String id, String name, String role, String building, String cost) { }
    private record CandidateRow(String id, String name, String profession, int age, int skill) { }
    private record ProductRow(String id, String name, String entityType, String unitClass, String role, String preferredBuilding, String profileJson,
                              String staffProfession, List<String> eligibleProfessions, String cost,
                              int requiredTicks, String adapter, String behaviorProfile, boolean addToSquad,
                              boolean recommended, boolean staffAvailable, boolean attached) { }
    private record StaffRow(int id, String name, String profession, String role, int building) { }
    private record OrderRow(String id, String unit, String candidate, String name, String kind,
                             String entityType, String profile, String phase, int progress, int required) { }
    private record ReadyRow(String uuid, String profile, String name, String entityType, int x, int y, int z) { }

    private final String colonyId;
    private final int buildingUid;
    private final String buildingName;
    private final String era;
    private final List<UnitRow> units = new ArrayList<>();
    private final List<CandidateRow> candidates = new ArrayList<>();
    private final List<ProductRow> products = new ArrayList<>();
    private final List<OrderRow> orders = new ArrayList<>();
    private final List<StaffRow> staff = new ArrayList<>();
    private final List<ReadyRow> readyEntities = new ArrayList<>();
    private int selectedUnit;
    private int selectedProduct;
    private String message = "Выберите подразделение и жителя.";

    public RecruitmentProductionScreen(String payload) {
        super(Component.literal("MAQAN · Военное производство"));
        String colony = "";
        int building = 0;
        String name = "Военное здание";
        String eraValue = "any";
        try {
            Object parsed = Json.parse(payload == null ? "{}" : payload);
            if (parsed instanceof Map<?, ?> root) {
                colony = string(root.get("colony"));
                building = integer(root.get("buildingUid"));
                name = string(root.get("buildingName"));
                eraValue = string(root.get("era"));
                if (root.get("units") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) units.add(new UnitRow(string(row.get("id")),
                            string(row.get("name")), string(row.get("role")), string(row.get("building")),
                            string(row.get("cost"))));
                }
                if (root.get("candidates") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) candidates.add(new CandidateRow(string(row.get("id")),
                            string(row.get("name")), string(row.get("profession")), integer(row.get("age")),
                            integer(row.get("skill"))));
                }
                if (root.get("entityProducts") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) products.add(new ProductRow(string(row.get("id")),
                            string(row.get("name")), string(row.get("entityType")), string(row.get("unitClass")), string(row.get("role")),
                            string(row.get("preferredBuilding")), string(row.get("profileJson")), string(row.get("staffProfession")),
                            stringList(row.get("eligibleProfessions")), string(row.get("cost")), integer(row.get("requiredTicks")), string(row.get("adapter")),
                            string(row.get("behaviorProfile")), Boolean.TRUE.equals(row.get("addToSquad")),
                            Boolean.TRUE.equals(row.get("recommended")), Boolean.TRUE.equals(row.get("staffAvailable")),
                            Boolean.TRUE.equals(row.get("attached"))));
                }
                if (root.get("staff") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) staff.add(new StaffRow(integer(row.get("id")),
                            string(row.get("name")), string(row.get("profession")), string(row.get("role")),
                            integer(row.get("building"))));
                }
                if (root.get("readyEntities") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) readyEntities.add(new ReadyRow(string(row.get("uuid")),
                            string(row.get("profile")), string(row.get("name")), string(row.get("entityType")),
                            integer(row.get("x")), integer(row.get("y")), integer(row.get("z"))));
                }
                if (root.get("orders") instanceof List<?> rows) for (Object raw : rows) {
                    if (raw instanceof Map<?, ?> row) orders.add(new OrderRow(string(row.get("id")),
                            string(row.get("unit")), string(row.get("candidate")), string(row.get("name")),
                            string(row.get("kind")), string(row.get("entityType")), string(row.get("profile")), string(row.get("phase")),
                            integer(row.get("progress")), integer(row.get("required"))));
                }
            }
        } catch (RuntimeException ignored) { }
        colonyId = colony;
        buildingUid = building;
        buildingName = name;
        era = eraValue.isBlank() ? "any" : eraValue;
    }

    public static void open(String payload) {
        net.minecraft.client.Minecraft.getInstance().setScreen(new RecruitmentProductionScreen(payload));
    }

    private static String string(Object value) { return value instanceof String s ? s : ""; }
    private static int integer(Object value) { return value instanceof Number n ? n.intValue() : 0; }
    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> values)) return List.of();
        return values.stream().filter(String.class::isInstance).map(String.class::cast).toList();
    }
    private UnitRow selected() { return units.isEmpty() ? null : units.get(Math.floorMod(selectedUnit, units.size())); }
    private ProductRow selectedProduct() { return products.isEmpty() ? null : products.get(Math.floorMod(selectedProduct, products.size())); }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        clearWidgets();
        int cx = width / 2;
        int left = cx - 190;
        int top = Math.max(24, Math.min(48, height / 12));
        addRenderableWidget(Button.builder(Component.literal("◀ Подразделение"), b -> {
            if (!units.isEmpty()) selectedUnit = Math.floorMod(selectedUnit - 1, units.size());
            refresh();
        }).bounds(left, top + 55, 120, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Подразделение ▶"), b -> {
            if (!units.isEmpty()) selectedUnit = Math.floorMod(selectedUnit + 1, units.size());
            refresh();
        }).bounds(left + 240, top + 55, 120, 20).build());
        UnitRow unit = selected();
        ProductRow product = selectedProduct();
        if (unit != null) {
            int rowY = top + 105;
            for (CandidateRow candidate : candidates.subList(0, Math.min(3, candidates.size()))) {
                final String candidateId = candidate.id();
                addRenderableWidget(Button.builder(Component.literal("Нанять жителя: " + candidate.name()
                                + " · " + candidate.profession()),
                        b -> ClientViews.command("wftroops production reserve " + colonyId + " "
                                + buildingUid + " " + unit.id() + " " + candidateId + " " + era))
                        .bounds(left, rowY, 360, 20).build());
                rowY += 22;
            }
        }
        addRenderableWidget(Button.builder(Component.literal("◀ Моб"), b -> {
            if (!products.isEmpty()) selectedProduct = Math.floorMod(selectedProduct - 1, products.size());
            refresh();
        }).bounds(left, top + 190, 70, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Моб ▶"), b -> {
            if (!products.isEmpty()) selectedProduct = Math.floorMod(selectedProduct + 1, products.size());
            refresh();
        }).bounds(left + 290, top + 190, 70, 20).build());
        if (product != null && !product.attached()) {
            addRenderableWidget(Button.builder(Component.literal("Подключить профиль: " + product.name()),
                    b -> ClientViews.command("wftroops production attach " + colonyId + " "
                            + buildingUid + " " + product.id()))
                    .bounds(left, top + 215, 360, 20).build());
        } else if (product != null && product.staffAvailable()) {
            addRenderableWidget(Button.builder(Component.literal("Произвести: " + product.name()),
                    b -> ClientViews.command("wftroops production entity " + colonyId + " "
                            + buildingUid + " " + product.id()))
                    .bounds(left, top + 215, 360, 20).build());
        }
        if (product != null && product.attached() && !product.staffAvailable()) {
            int staffY = top + 238, shown = 0;
            for (StaffRow worker : staff) {
                if (shown >= 2) break;
                if (worker.building() != 0 && worker.building() != buildingUid) continue;
                if (!product.eligibleProfessions().contains(worker.profession())) continue;
                final int workerId = worker.id();
                addRenderableWidget(Button.builder(Component.literal("Назначить " + worker.name()
                                + " · " + worker.profession() + " → " + product.staffProfession()),
                        b -> ClientViews.command("wftroops production staffassign " + colonyId + " "
                                + buildingUid + " " + workerId + " " + product.id()))
                        .bounds(left, staffY, 360, 18).build());
                staffY += 19; shown++;
            }
        }
        int replacementY = top + 260, replacementsShown = 0;
        for (OrderRow order : orders) {
            if (!"BLOCKED_INSTRUCTOR".equals(order.phase()) || !"ENTITY_TYPE".equals(order.kind())) continue;
            ProductRow blockedProduct = products.stream().filter(p -> p.id().equals(order.profile())).findFirst().orElse(null);
            if (blockedProduct == null) continue;
            for (StaffRow worker : staff) {
                if (replacementsShown >= 2) break;
                if (!blockedProduct.eligibleProfessions().contains(worker.profession())
                        || (worker.building() != 0 && worker.building() != buildingUid)) continue;
                addRenderableWidget(Button.builder(Component.literal("Возобновить · " + worker.name()
                                + " → " + blockedProduct.staffProfession()),
                        b -> ClientViews.command("wftroops production instructor " + order.id() + " " + worker.id()))
                        .bounds(left, replacementY, 360, 18).build());
                replacementY += 19; replacementsShown++;
            }
            if (replacementsShown >= 2) break;
        }
        int orderY = top + 420;
        for (OrderRow order : orders) {
            if (!List.of("RESERVED", "TRAINING", "READY", "BLOCKED_INSTRUCTOR", "BLOCKED_CANDIDATE")
                    .contains(order.phase())) continue;
            String label = "Отменить · " + order.name() + " · " + order.phase();
            addRenderableWidget(Button.builder(Component.literal(label),
                    b -> ClientViews.command("wftroops production cancel " + order.id()))
                    .bounds(left, orderY, 360, 18).build());
            orderY += 19;
            if (orderY > height - 44) break;
        }
        if (product != null && product.attached()) {
            addRenderableWidget(Button.builder(Component.literal("Редактировать профиль"), b ->
                    net.minecraft.client.Minecraft.getInstance().setScreen(
                            new EntityProductEditorScreen(this,colonyId,buildingUid,product.profileJson())))
                    .bounds(left + 185, top + 265, 175, 20).build());
        }
        addRenderableWidget(Button.builder(Component.literal("＋ Создать профиль моба"), b ->
                net.minecraft.client.Minecraft.getInstance().setScreen(
                        new EntityProductEditorScreen(this,colonyId,buildingUid)))
                .bounds(left, top + 305, 360, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Обновить"), b -> refresh())
                .bounds(left, height - 34, 100, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), b -> onClose())
                .bounds(left + 260, height - 34, 100, 20).build());
    }

    private void refresh() {
        UnitRow unit = selected();
        String suffix = unit == null ? "" : " " + unit.id();
        ClientViews.command("wftroops production " + colonyId + " " + buildingUid + suffix);
    }

    @Override public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        int cx = width / 2, left = cx - 190, top = Math.max(24, Math.min(48, height / 12));
        g.drawCenteredString(font, "ПРОИЗВОДСТВО · " + buildingName, cx, top, 0xE8C878);
        g.drawCenteredString(font, "Здание: " + colonyId + " / " + buildingUid + " · " + buildingTypeLabel(), cx, top + 18, 0xB8C8D8);
        UnitRow unit = selected();
        ProductRow product = selectedProduct();
        g.drawString(font, "ОБУЧЕНИЕ ЖИТЕЛЕЙ · " + units.size(), left, top + 40, 0xE8C878);
        if (unit == null) g.drawString(font, "Нет обычных подразделений этого типа.", left, top + 80, 0xAAAAAA);
        else {
            g.drawString(font, unit.name() + " [" + unit.role() + "] · " + unit.cost(), left, top + 82, 0xFFFFFF);
            g.drawString(font, "Подходящие жители: " + candidates.size(), left, top + 94, 0xB8C8D8);
        }
        g.drawString(font, "ПРОИЗВОДСТВО МОБОВ · " + products.size(), left, top + 175, 0xE8C878);
        if (product == null) g.drawString(font, "Нет профилей мобов. Добавьте entity_products в TroopDefs.", left, top + 200, 0xAAAAAA);
        else {
            g.drawString(font, product.name() + " · " + product.entityType() + " · " + product.unitClass() + " / " + product.role(), left, top + 210, 0xFFFFFF);
            g.drawString(font, "Профиль: " + (product.attached() ? "подключён" : "не подключён")
                    + " · специалист: " + product.staffProfession() + (product.staffAvailable() ? " · назначен" : " · не назначен"),
                    left, top + 222, product.staffAvailable() ? 0x80D080 : 0xFF7777);
            g.drawString(font, "Специалисты: " + String.join(", ",product.eligibleProfessions()), left, top + 234, 0xB8C8D8);
            g.drawString(font, "Стоимость: " + product.cost() + " · время: " + product.requiredTicks()
                    + " · адаптер: " + product.adapter(), left, top + 246, 0xB8C8D8);
            g.drawString(font, product.recommended() ? "Базовая совместимость здания" : "Пользовательское подключение профиля",
                    left, top + 258, 0xB8C8D8);
        }
        boolean hasBlockedInstructor = orders.stream().anyMatch(order ->
                "BLOCKED_INSTRUCTOR".equals(order.phase()) && "ENTITY_TYPE".equals(order.kind()));
        if (!hasBlockedInstructor) {
            g.drawString(font, "НАЗНАЧЕННЫЕ СПЕЦИАЛИСТЫ · "
                    + staff.stream().filter(worker -> worker.building() == buildingUid).count(),
                    left, top + 270, 0xE8C878);
            int staffLine = top + 282, shownStaff = 0;
            for (StaffRow worker : staff) {
                if (worker.building() != buildingUid || shownStaff >= 2) continue;
                String line = worker.name() + " · " + worker.profession() + " / " + worker.role();
                g.drawString(font, font.plainSubstrByWidth(line, 360), left, staffLine, 0xB8C8D8);
                staffLine += 12;
                shownStaff++;
            }
            if (shownStaff == 0)
                g.drawString(font, "Специалисты ещё не назначены этому зданию.", left, staffLine, 0xFFB08080);
        }
        g.drawString(font, "ОЧЕРЕДЬ ЗДАНИЯ · " + orders.size(), left, top + 325, 0xE8C878);
        int y = top + 339;
        for (OrderRow order : orders.subList(0, Math.min(3, orders.size()))) {
            int pct = order.required() <= 0 ? 0 : Math.max(0, Math.min(100, order.progress() * 100 / order.required()));
            g.drawString(font, order.name() + " · " + order.phase() + " · " + pct + "%", left, y, 0xD0D0D0);
            y += 12;
        }
        g.drawString(font, "ГОТОВЫЕ МОБЫ · " + readyEntities.size(), left, top + 380, 0xE8C878);
        int readyY = top + 394;
        for (ReadyRow ready : readyEntities.subList(0, Math.min(2, readyEntities.size()))) {
            String line = ready.name() + " · " + ready.entityType() + " · " + ready.x() + ", " + ready.y() + ", " + ready.z();
            g.drawString(font, font.plainSubstrByWidth(line, 360), left, readyY, 0xB8D8B8);
            readyY += 12;
        }
        super.render(g, mx, my, partialTick);
    }

    private String buildingTypeLabel() { return buildingName; }
}
