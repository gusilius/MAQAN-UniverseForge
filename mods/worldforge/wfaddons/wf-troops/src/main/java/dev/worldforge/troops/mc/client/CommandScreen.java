package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.settle.Defs;
import dev.worldforge.settle.Building;
import dev.worldforge.settle.Settlement;
import dev.worldforge.troops.BuildGhost;
import dev.worldforge.troops.CameraRig;
import dev.worldforge.troops.Formations;
import dev.worldforge.troops.Projection;
import dev.worldforge.troops.Squads;
import dev.worldforge.troops.UnitSelection;
import dev.worldforge.troops.mc.OrderPacket;
import dev.worldforge.troops.mc.TroopEntity;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemStack;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import org.lwjgl.glfw.GLFW;

import java.util.*;

/**
 * Экран командного режима: прозрачный, не ставит игру на паузу. Выбор мышкой (клик, рамка, Shift, двойной клик, группы 1-9),
 * приказы (ПКМ), камера (колесо - высота, средняя кнопка - вращение, Tab - вид, Space - к выбранным), меню стройки (B) с призраком здания.
 * Все клавиши забирает экран, поэтому «F» не меняет руки, а цифры не листают панель предметов.
 */
public final class CommandScreen extends Screen {
    public static final String BUILD_VIEW = "wf_troops:builds";
    private static final String[][] CATS = {{"housing", "Жильё"}, {"food", "Еда"}, {"industry", "Производство"}, {"storage", "Склад"}, {"military", "Армия"},
            {"trade", "Торговля"}, {"civic", "Общество"}, {"schem", "Схемы"}, {"other", "Прочее"}};
    private static final Map<String, String> RES = Map.of("wood", "дерево", "stone", "камень", "food", "еда", "iron", "железо", "gold", "золото", "planks", "доски", "bread", "хлеб", "tools", "инструменты");
    private static final int BTN_W = 70, BTN_H = 16, PANEL_W = 184, ROW = 12;

    private boolean dragging, midDrag, zoomDragging;
    private boolean heightEditing;
    private String heightInput = "";
    private boolean embeddedInMaqan;
    private String hoveredTooltipKey = "";
    private long hoveredTooltipSince;
    public void setEmbeddedInMaqan(boolean embedded) { embeddedInMaqan = embedded; }
    private double dragX, dragY, mx, my;
    // стройка
    private static volatile Settlement incomingSettlement;
    private Settlement settlement = incomingSettlement;
    private boolean settlementOpen = true;
    private boolean buildOpen;
    private boolean recruitOpen;
    private int recruitCount=1;
    private String selectedRecruitType="";
    private int recruitScroll;
    private record RecruitOption(String id,String name,String role,int cost,double upkeep,
                                 String building,Map<String,Integer> supply,String description) {}
    private final List<RecruitOption> recruitOptions=new ArrayList<>();
    private boolean workAreaDrag;
    private int workMode = -1;
    private int workOverlay = 2;
    private final List<BuildGhost.Def> defs = new ArrayList<>();
    private record ConstructionGhost(int x, int y, int z, String block) {}
    private final List<ConstructionGhost> constructionGhosts = new ArrayList<>();
    private final Map<String, Integer> stock = new HashMap<>();
    private final List<BuildGhost.Rect> taken = new ArrayList<>();
    private int colX, colZ, scroll, refreshIn;
    private String colName = "", buildError = "", cat = "";
    private BuildGhost.Def picked;
    private int[] ghostAt;
    private String ghostMsg = "";

    public CommandScreen() { super(Component.literal("Командный режим")); }

    @SuppressWarnings("unchecked")
    public static void setSettlementPayload(String payload) {
        try {
            Map<String, Object> m = (Map<String, Object>) Json.parse(payload);
            Defs defs = new Defs();
            if (m.get("defs") instanceof List<?> raw) for (Object o : raw) if (o instanceof String id) defs.add(id);
            incomingSettlement = Settlement.fromJson((String) m.get("s"), defs);
            CommandScreen screen = CommandMode.currentCommandView();
            if (screen != null) screen.setSettlement(incomingSettlement);
        } catch (RuntimeException ex) {
            org.slf4j.LoggerFactory.getLogger("wf_troops").error("Не удалось подключить модель поселения к общей RTS-панели", ex);
        }
    }
    public void setSettlement(Settlement model) { settlement = model; }

    @Override public boolean isPauseScreen() { return false; }
    @Override public boolean shouldCloseOnEsc() { return false; }
    @Override public void removed() { CommandMode.onCommandViewRemoved(this); }

    double mouseX() { return mx; }
    double mouseY() { return my; }

    /** Мышь занята делом (рамка, вращение, панель) - край экрана не двигает камеру. */
    boolean busyWithMouse() { return dragging || midDrag || overPanel(mx, my); }

    // ---------- данные стройки ----------
    @SuppressWarnings("unchecked")
    void setBuilds(String json) {
        defs.clear(); stock.clear(); taken.clear(); constructionGhosts.clear();
        buildError = "";
        try {
            Map<String, Object> m = (Map<String, Object>) Json.parse(json);
            if (m.get("error") != null) buildError = String.valueOf(m.get("error"));
            colName = String.valueOf(m.getOrDefault("colony", ""));
            colX = ((Number) m.getOrDefault("cx", 0)).intValue();
            colZ = ((Number) m.getOrDefault("cz", 0)).intValue();
            defs.addAll(BuildGhost.parseDefs(m.get("defs")));
            recruitOptions.clear();
            if(m.get("units") instanceof List<?> unitRows)for(Object rawUnit:unitRows){
                if(!(rawUnit instanceof Map<?,?> unit))continue;
                Map<String,Integer> supply=new TreeMap<>();
                if(unit.get("supply") instanceof Map<?,?> costs)
                    for(var entry:costs.entrySet())if(entry.getValue() instanceof Number amount)
                        supply.put(String.valueOf(entry.getKey()),amount.intValue());
                recruitOptions.add(new RecruitOption(String.valueOf(unit.get("id")),
                        String.valueOf(unit.get("name")),String.valueOf(unit.get("role")),
                        unit.get("cost") instanceof Number cost?cost.intValue():0,
                        unit.get("upkeep") instanceof Number upkeep?upkeep.doubleValue():0.0,
                        String.valueOf(unit.get("building")),Map.copyOf(supply),
                        unit.get("description")==null?"":String.valueOf(unit.get("description"))));
            }
            if(selectedRecruitType.isBlank()&&!recruitOptions.isEmpty())
                selectedRecruitType=recruitOptions.get(0).id();
            if (m.get("stock") instanceof Map<?, ?> s) for (var e : s.entrySet()) stock.put(String.valueOf(e.getKey()), ((Number) e.getValue()).intValue());
            if (m.get("taken") instanceof List<?> l) for (Object o : l) {
                Map<String, Object> t = (Map<String, Object>) o;
                taken.add(new BuildGhost.Rect(((Number) t.get("x")).doubleValue(), ((Number) t.get("z")).doubleValue(), ((Number) t.get("sx")).intValue(), ((Number) t.get("sz")).intValue()));
            }
            if (m.get("construction") instanceof List<?> blocks) for (Object o : blocks) {
                if (!(o instanceof Map<?, ?> t)) continue;
                constructionGhosts.add(new ConstructionGhost(
                        ((Number) t.get("x")).intValue(), ((Number) t.get("y")).intValue(),
                        ((Number) t.get("z")).intValue(), (t.get("block") instanceof String block ? block : "minecraft:stone")));
            }
        } catch (RuntimeException ex) {
            buildError = "Не удалось прочитать список зданий";
        }
    }

    private void requestBuilds() {
        CommandMode.send(new OrderPacket(OrderPacket.BUILD_LIST, List.of(), 0, CommandMode.RIG.fx, CommandMode.RIG.fz, "", false, 0));
        refreshIn = 40;
    }

    private void toggleBuild() {
        buildOpen = !buildOpen;
        picked = null;
        if (buildOpen) requestBuilds();
    }
    private static final String[] WORK_LABELS = {"целые деревья", "камень", "руда", "расчистка", "выравнивание", "урожай", "мёд", "лекарственные растения", "снести указанный блок"};
    private void cycleWorkMode() {
        workMode = (workMode + 1) % (WORK_LABELS.length + 1);
        if (workMode == WORK_LABELS.length) workMode = -1;
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                workMode < 0 ? "Режим выбора участков выключен" :
                        "Выделите участок для задачи: " + WORK_LABELS[workMode] + " · Y — сменить задачу · O — видимость"), true);
    }
    private List<String> selectedWorkerIds() {
        List<String> ids = new ArrayList<>();
        Set<String> selected = new HashSet<>(CommandMode.selected());
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof LivingEntity living && CommandMode.isWorkerEntity(living)
                    && selected.contains(entity.getUUID().toString())) ids.add(entity.getUUID().toString());
        return ids;
    }

    private void sendWorkArea(Vec3 a, Vec3 b, int radius) {
        List<String> workers = selectedWorkerIds();
        if (workers.isEmpty()) {
            minecraft.player.displayClientMessage(Component.literal("Для добычи и земляных работ выделите рабочих поселения"), true);
            return;
        }
        double x = (a.x + b.x) * 0.5, z = (a.z + b.z) * 0.5;
        int y = (int) Math.floor((a.y + b.y) * 0.5);
        int halfX = Math.min(64, (int) Math.ceil(Math.abs(b.x - a.x) * 0.5));
        int halfZ = Math.min(64, (int) Math.ceil(Math.abs(b.z - a.z) * 0.5));
        int extent = Math.max(halfX, halfZ);
        CommandMode.send(new OrderPacket(OrderPacket.WORK_AREA, workers, workMode,
                x, z, workOverlay + ":" + y + ":" + halfX + ":" + halfZ, false, extent));
        CommandMode.marker = new Vec3(x, y, z);
        CommandMode.markerUntil = System.currentTimeMillis() + 1800;
    }

    private int zoomSliderX() { return width / 2 - 100; }
    private int zoomSliderY() { return height - 25; }
    private static final int ZOOM_SLIDER_W = 200;
    private void setZoomFromMouse(double x) {
        double t = Math.max(0, Math.min(1, (x - zoomSliderX()) / ZOOM_SLIDER_W));
        CommandMode.RIG.setZoom(CameraRig.MIN_ZOOM + t * (CameraRig.MAX_ZOOM - CameraRig.MIN_ZOOM));
    }
    private int heightWidgetX() { return Math.max(4, width - 174); }
    private int heightWidgetY() { return height - 54; }
    private boolean overHeightWidget(double x, double y) {
        return x >= heightWidgetX() && x <= width - 4 && y >= heightWidgetY() && y <= heightWidgetY()+22;
    }
    private void drawHeightWidget(GuiGraphics g) {
        int x = heightWidgetX(), y = heightWidgetY();
        CameraRig rig = CommandMode.RIG;
        boolean locked = rig.heightLockedFor(rig.view);
        g.fill(x, y, width - 4, y + 22, 0xD9101721);
        g.renderOutline(x, y, width - x - 4, 22, locked ? 0xFFCEB56E : 0xFF526D83);
        g.fill(x + 4, y + 4, x + 21, y + 18, 0xFF263747);
        g.drawCenteredString(font, "−", x + 12, y + 7, 0xFFE8EDF5);
        g.fill(x + 24, y + 4, x + 105, y + 18, 0xFF111C28);
        String value = heightEditing ? heightInput + "_" : String.format(Locale.ROOT, "%.0f", rig.heightAbovePlayer);
        g.drawCenteredString(font, value + " бл.", x + 64, y + 7, 0xFFE8EDF5);
        g.fill(x + 108, y + 4, x + 125, y + 18, 0xFF263747);
        g.drawCenteredString(font, "+", x + 116, y + 7, 0xFFE8EDF5);
        g.fill(x + 128, y + 4, x + 166, y + 18, locked ? 0xFF66532B : 0xFF263747);
        g.drawCenteredString(font, locked ? "FIX" : "LOCK", x + 147, y + 7, locked ? 0xFFFFE1A0 : 0xFFB9C8D8);
    }
    private boolean clickHeightWidget(double x, double y) {
        if (!overHeightWidget(x, y)) return false;
        int local = (int) x - heightWidgetX();
        CameraRig rig = CommandMode.RIG;
        if (local < 23) { heightEditing = false; rig.adjustHeight(-CameraRig.HEIGHT_STEP); }
        else if (local >= 106 && local < 127) { heightEditing = false; rig.adjustHeight(CameraRig.HEIGHT_STEP); }
        else if (local >= 127) { heightEditing = false; rig.setHeightLocked(!rig.heightLockedFor(rig.view)); }
        else { heightEditing = true; heightInput = String.format(Locale.ROOT, "%.0f", rig.heightAbovePlayer); }
        return true;
    }
    private void applyHeightInput() {
        try {
            double value = Double.parseDouble(heightInput);
            if (value >= CameraRig.MIN_HEIGHT && value <= CameraRig.MAX_HEIGHT)
                CommandMode.RIG.setHeightFromUser(value);
        } catch (NumberFormatException ignored) { }
        heightEditing = false;
    }

    private boolean onZoomSlider(double x, double y) {
        return x >= zoomSliderX() - 8 && x <= zoomSliderX() + ZOOM_SLIDER_W + 8
                && y >= zoomSliderY() - 8 && y <= zoomSliderY() + 8;
    }
    private void drawZoomSlider(GuiGraphics g) {
        int x = zoomSliderX(), y = zoomSliderY();
        double t = (CommandMode.RIG.zoom - CameraRig.MIN_ZOOM) / (CameraRig.MAX_ZOOM - CameraRig.MIN_ZOOM);
        int knob = x + (int) Math.round(t * ZOOM_SLIDER_W);
        g.fill(x - 8, y - 10, x + ZOOM_SLIDER_W + 8, y + 11, 0xB910121A);
        g.drawString(font, "КАМЕРА", x - 7, y - 8, 0xFF9CCCFF, false);
        g.fill(x, y + 3, x + ZOOM_SLIDER_W, y + 6, 0xFF596273);
        g.fill(x, y + 3, knob, y + 6, 0xFF72C7FF);
        g.fill(knob - 4, y, knob + 5, y + 10, 0xFFFFFFFF);
        String value = String.format(java.util.Locale.ROOT, "%.0f бл.", CommandMode.RIG.zoom);
        g.drawString(font, value, x + ZOOM_SLIDER_W + 12, y - 8, 0xFFE6E8EE, false);
    }

    // ---------- раскладка ----------
    private record Btn(String label, int x, int y, int w, boolean on, Runnable run) {
        boolean hit(double px, double py) { return px >= x && px < x + w && py >= y && py < y + BTN_H; }
    }

    // wf-rts owns the shared icon glyphs. Resolve it softly so wf-troops still runs
    // when the optional RTS addon is not installed.
    private static volatile java.lang.reflect.Method rtsIconDraw;
    private static volatile boolean rtsIconLookupDone;

    private static boolean drawRtsIcon(GuiGraphics graphics, String icon, int x, int y, int size, int color) {
        if (!rtsIconLookupDone) {
            synchronized (CommandScreen.class) {
                if (!rtsIconLookupDone) {
                    try {
                        Class<?> icons = Class.forName("dev.worldforge.rts.mc.client.RtsIcons", false,
                                CommandScreen.class.getClassLoader());
                        rtsIconDraw = icons.getMethod("draw", GuiGraphics.class, String.class,
                                int.class, int.class, int.class, int.class);
                    } catch (ReflectiveOperationException | LinkageError unavailable) {
                        rtsIconDraw = null;
                    }
                    rtsIconLookupDone = true;
                }
            }
        }
        java.lang.reflect.Method draw = rtsIconDraw;
        if (draw == null) return false;
        try {
            return Boolean.TRUE.equals(draw.invoke(null, graphics, icon, x, y, size, color));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unavailable) {
            return false;
        }
    }

    private int commandButtonWidth() {
        // Eight controls must remain reachable even at the smallest supported GUI scale.
        return Math.max(18, Math.min(BTN_W, (width - 8 - 10) / 6));
    }

    private List<Btn> buttons() {
        List<Btn> l = new ArrayList<>();
        int buttonWidth = commandButtonWidth();
        boolean compact = buttonWidth < 52;
        int gap = 2;
        int x = width - 4 - buttonWidth;
        l.add(new Btn(compact ? "×" : "Выход (R)", x, 4, buttonWidth, false, () -> CommandMode.exit(minecraft)));
        x -= buttonWidth + gap;
        l.add(new Btn("RTS", x, 4, buttonWidth, CommandMode.RIG.view == CameraRig.View.SKY,
                () -> CommandMode.RIG.transitionTo(CameraRig.View.SKY)));
        x -= buttonWidth + gap;
        l.add(new Btn(compact ? "ISO" : "Изометрия", x, 4, buttonWidth, CommandMode.RIG.view == CameraRig.View.TACTICS,
                () -> CommandMode.RIG.transitionTo(CameraRig.View.TACTICS)));
        x -= buttonWidth + gap;
        l.add(new Btn(compact ? "F" : "Свободная", x, 4, buttonWidth, CommandMode.RIG.view == CameraRig.View.FREE,
                () -> CommandMode.RIG.transitionTo(CameraRig.View.FREE)));
        x -= buttonWidth + gap;
        l.add(new Btn(compact ? "TOP" : "Сверху", x, 4, buttonWidth, CommandMode.RIG.view == CameraRig.View.TOP_DOWN,
                () -> CommandMode.RIG.transitionTo(CameraRig.View.TOP_DOWN)));
        x -= buttonWidth + gap;
        l.add(new Btn(compact ? "POL" : "Политика", x, 4, buttonWidth, CommandMode.RIG.view == CameraRig.View.STRATEGIC,
                () -> CommandMode.RIG.transitionTo(CameraRig.View.STRATEGIC)));
        return l;
    }

    private List<Btn> dockButtons() {
        String[] labels = {"Рабочие", "Войска", "NPC", "Стоп", "Удержать", "Формация", "Стойка",
                "Участки", "Найм", "Стройка", "Жители +", "NPC +", "Тело", "1-е лицо"};
        int count = labels.length, gap = 3, buttonWidth = 26;
        int total = count * buttonWidth + (count - 1) * gap;
        int x = Math.max(4, (width - total) / 2), y = height - 23;
        List<Btn> out = new ArrayList<>(count);
        Runnable[] actions = {
                this::selectAllWorkers, this::selectAllTroops, this::selectAllNpcs,
                () -> sendSelectedOrder(Squads.Kind.STOP), () -> sendSelectedOrder(Squads.Kind.HOLD),
                this::cycleSelectedFormation, this::cycleSelectedStance,
                this::cycleWorkMode, this::toggleRecruit, this::toggleBuild,
                this::addWorkers, this::addNpcs, this::selectPlayerBody,
                () -> CommandMode.enterBodyCommand(minecraft)
        };
        for (int i = 0; i < count; i++) {
            boolean on = switch (i) {
                case 0 -> !CommandMode.selected().isEmpty()
                        && selectedWorkerIds().size() == CommandMode.selected().size();
                case 1 -> !CommandMode.selected().isEmpty()
                        && selectedTroopIds().size() == CommandMode.selected().size();
                case 2 -> !CommandMode.selected().isEmpty()
                        && selectedNpcIds().size() == CommandMode.selected().size();
                case 7 -> workMode >= 0;
                case 8 -> recruitOpen;
                case 9 -> buildOpen;
                default -> false;
            };
            out.add(new Btn(labels[i], x, y, buttonWidth, on, actions[i]));
            x += buttonWidth + gap;
        }
        return out;
    }

    private List<String> selectedTroopIds() {
        List<String> ids = new ArrayList<>();
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof TroopEntity troop && CommandMode.SEL.isSelected(troop.getUUID().toString()))
                ids.add(troop.getUUID().toString());
        return ids;
    }

    private List<String> selectedNpcIds() {
        List<String> ids = new ArrayList<>();
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof LivingEntity living && CommandMode.isOwnedNpcEntity(living)
                    && CommandMode.SEL.isSelected(entity.getUUID().toString()))
                ids.add(entity.getUUID().toString());
        return ids;
    }

    private void selectAllNpcs() {
        List<String> ids = new ArrayList<>();
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering())
            if (entity instanceof LivingEntity living && CommandMode.isOwnedNpcEntity(living)
                    && CommandMode.selectable(minecraft, living))
                ids.add(entity.getUUID().toString());
        CommandMode.SEL.set(ids);
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                ids.isEmpty() ? "В загруженной области нет доступных NPC" : "Выбрано NPC: " + ids.size()), true);
    }

    private void addNpcs() {
        if (minecraft.player == null) return;
        if (!minecraft.player.isCreative()) {
            minecraft.player.displayClientMessage(Component.literal(
                    "Создание тестовых NPC доступно в творческом режиме; обычное население создаётся поселениями."), true);
            return;
        }
        if (!net.minecraftforge.fml.ModList.get().isLoaded("wf_people")) {
            minecraft.player.displayClientMessage(Component.literal("Модуль wf_people не загружен."), true);
            return;
        }
        // Keep the request to one unquoted Brigadier token. The server defaults this
        // authoring command to four bodies; this also remains compatible with older
        // wf_people builds whose command accepted only a name.
        minecraft.player.connection.sendCommand("wfpeople spawn Поселенец");
        minecraft.player.displayClientMessage(Component.literal(
                "Запрошено создание NPC. После появления выберите их кнопкой «NPC»."), true);
    }
    private void selectPlayerBody(){
        if(minecraft.player==null)return;
        CommandMode.SEL.set(List.of(minecraft.player.getUUID().toString()));
        minecraft.player.displayClientMessage(Component.literal("Выбрано ваше тело. ПКМ — движение/атака, X — добыча, Ctrl+ПКМ — строительство."),true);
    }

    private void addWorkers(){
        if(minecraft.player==null)return;
        if(!minecraft.player.isCreative()){
            minecraft.player.displayClientMessage(Component.literal(
                    "В обычном режиме население растёт через жильё, еду и настроение. Ручное создание жителей — творческий инструмент."),true);
            return;
        }
        minecraft.player.connection.sendCommand("wfsettle workers add 4");
    }

    private void selectAllWorkers(){
        List<String> ids=new ArrayList<>();
        for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
            if(entity instanceof LivingEntity living&&CommandMode.isWorkerEntity(living)
                    &&CommandMode.selectable(minecraft,living))ids.add(entity.getUUID().toString());
        CommandMode.SEL.set(ids);
        if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                ids.isEmpty()?"В загруженной области нет доступных рабочих":"Выбрано рабочих: "+ids.size()),true);
    }

    private void selectAllTroops(){
        List<String> ids=new ArrayList<>();
        for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
            if(entity instanceof TroopEntity troop&&CommandMode.selectable(minecraft,troop))
                ids.add(troop.getUUID().toString());
        CommandMode.SEL.set(ids);
        if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal(
                ids.isEmpty()?"В загруженной области нет доступных войск":"Выбрано бойцов: "+ids.size()),true);
    }

    private void sendSelectedOrder(Squads.Kind order){
        List<String> ids=CommandMode.selected();
        if(ids.isEmpty()){
            if(minecraft.player!=null)minecraft.player.displayClientMessage(Component.literal("Сначала выделите рабочих или войска"),true);
            return;
        }
        CommandMode.send(new OrderPacket(OrderPacket.ORDER,ids,order.ordinal(),0,0,"",false,0));
    }

    private void cycleSelectedFormation(){
        if(CommandMode.selected().isEmpty())return;
        CommandMode.formation=(CommandMode.formation+1)%Formations.Type.values().length;
        CommandMode.send(new OrderPacket(OrderPacket.FORMATION,CommandMode.selected(),0,0,0,"",false,CommandMode.formation));
    }

    private void cycleSelectedStance(){
        if(CommandMode.selected().isEmpty())return;
        CommandMode.stance=(CommandMode.stance+1)%Squads.Stance.values().length;
        CommandMode.send(new OrderPacket(OrderPacket.STANCE,CommandMode.selected(),0,0,0,"",false,CommandMode.stance));
    }

    private void drawCommandDock(GuiGraphics g, int mouseX, int mouseY) {
        List<Btn> dock = dockButtons();
        if (dock.isEmpty()) return;
        int left = dock.get(0).x - 6, right = dock.get(dock.size() - 1).x + dock.get(dock.size() - 1).w + 6;
        int y = height - 28;
        g.fill(left, y, right, height - 2, 0xB9101721);
        g.fill(left, y, right, y + 1, 0xFF536D83);
        g.renderOutline(left, y, right - left, height - y - 2, 0x884B657A);
        for (Btn button : dock) drawDockButton(g, button, mouseX, mouseY);
    }

    private void drawDockButton(GuiGraphics g, Btn button, int mouseX, int mouseY) {
        boolean over = button.hit(mouseX, mouseY);
        g.fill(button.x, button.y, button.x + button.w, button.y + BTN_H,
                button.on ? 0xEE345B4C : over ? 0xEE35495B : 0xDD151D29);
        g.fill(button.x, button.y, button.x + button.w, button.y + 1,
                button.on ? 0xFF86D8B2 : over ? 0xFF82B9D2 : 0xFF536D83);
        String icon = switch (button.label) {
            case "Рабочие", "NPC", "Жители +", "NPC +" -> "people";
            case "Войска", "Найм" -> "sword";
            case "Стоп" -> "stop";
            case "Удержать" -> "shield";
            case "Формация" -> "flag";
            case "Стойка" -> "crown";
            case "Участки" -> "wood";
            case "Стройка" -> "build";
            case "Тело" -> "heart";
            case "1-е лицо" -> "move";
            default -> "";
        };
        int color = button.on ? 0xFFB7F3D4 : over ? 0xFFE8F4FF : 0xFFE6C875;
        if (!drawRtsIcon(g, icon, button.x + 5, button.y, 16, color))
            g.drawCenteredString(font, button.label.substring(0, 1), button.x + button.w / 2,
                    button.y + 4, color);
        if (over) {
            if (!button.label.equals(hoveredTooltipKey)) {
                hoveredTooltipKey = button.label;
                hoveredTooltipSince = System.currentTimeMillis();
            }
            if (System.currentTimeMillis() - hoveredTooltipSince >= 500) {
                String description = switch (button.label) {
                    case "Рабочие" -> "Выбрать доступных рабочих";
                    case "Войска" -> "Выбрать подконтрольные военные подразделения";
                    case "NPC" -> "Выбрать принадлежащих вам NPC и одиночных нейтральных жителей";
                    case "Стоп" -> "Остановить выделенные сущности";
                    case "Удержать" -> "Удерживать текущую позицию";
                    case "Формация" -> "Сменить боевую формацию";
                    case "Стойка" -> "Сменить боевую стойку";
                    case "Участки" -> "Назначить рабочие зоны";
                    case "Найм" -> "Открыть набор войск";
                    case "Стройка" -> "Открыть каталог строительства";
                    case "Жители +" -> "Добавить четырёх жителей поселения (творческий режим)";
                    case "NPC +" -> "Создать четыре тестовых NPC (творческий режим)";
                    case "Тело" -> "Выбрать собственное тело как единицу RTS";
                    case "1-е лицо" -> "Вернуться к непосредственному управлению";
                    default -> button.label;
                };
                g.renderTooltip(font, Component.literal(description), mouseX, mouseY);
            }
        } else if (hoveredTooltipKey.equals(button.label)) {
            hoveredTooltipKey = "";
            hoveredTooltipSince = 0;
        }
    }

    private void toggleRecruit(){
        recruitOpen=!recruitOpen;
        if(recruitOpen){
            buildOpen=false;
            if(recruitOptions.isEmpty())requestBuilds();
        }
        picked=null;
    }

    private int recruitPanelX(){return Math.max(4,width-panelW()-4);}
    private int recruitPanelY(){return 30;}
    private int recruitPanelH(){return Math.max(100,Math.min(height-72,300));}
    private boolean inRecruitPanel(double x,double y){
        return recruitOpen&&x>=recruitPanelX()&&x<recruitPanelX()+panelW()
                &&y>=recruitPanelY()&&y<recruitPanelY()+recruitPanelH();
    }
    private void drawRecruitPanel(GuiGraphics g,int mouseX,int mouseY){
        int x=recruitPanelX(),y=recruitPanelY(),w=panelW(),h=recruitPanelH();
        g.fill(x,y,x+w,y+h,0xE8101721);
        g.fill(x,y,x+w,y+2,0xFFD0A65B);
        g.renderOutline(x,y,w,h,0xFF536D83);
        g.drawString(font,"ВОЕННЫЙ НАБОР",x+8,y+7,0xFFFFD88B,false);
        g.drawString(font,"−",x+w-70,y+7,0xFFE6D7B8,false);
        g.drawString(font,String.valueOf(recruitCount),x+w-50,y+7,0xFFFFFFFF,false);
        g.drawString(font,"+",x+w-25,y+7,0xFFE6D7B8,false);
        g.drawString(font,minecraft.player!=null&&minecraft.player.isCreative()
                ?"Творческий режим · без зданий и ресурсов"
                :"Готовое здание + инструктор · склад + золото",x+8,y+22,0xFF9EAFC0,false);
        int rowY=y+39,shown=0;
        int visibleRows=Math.max(1,(h-39-34)/23);
        recruitScroll=Math.max(0,Math.min(recruitScroll,Math.max(0,recruitOptions.size()-visibleRows)));
        for(int optionIndex=recruitScroll;optionIndex<recruitOptions.size()&&shown<visibleRows;optionIndex++){
            RecruitOption option=recruitOptions.get(optionIndex);
            boolean active=option.id().equals(selectedRecruitType);
            boolean hover=mouseX>=x+5&&mouseX<x+w-5&&mouseY>=rowY&&mouseY<rowY+22;
            if(active||hover)g.fill(x+5,rowY,x+w-5,rowY+21,active?0x664C778D:0x443B5063);
            String title=font.plainSubstrByWidth(option.name(),w-86);
            g.drawString(font,title,x+10,rowY+3,active?0xFFFFE4A5:0xFFE3E8EF,false);
            String meta=option.building()+" · "+option.cost()+" зол.";
            g.drawString(font,font.plainSubstrByWidth(meta,w-86),x+10,rowY+12,0xFF93A6B8,false);
            if(active)g.drawString(font,"◆",x+w-19,rowY+6,0xFFFFD36A,false);
            rowY+=23;shown++;
        }
        if(recruitOptions.isEmpty())
            g.drawString(font,buildError.isBlank()?"Получение списка войск…":buildError,x+8,y+54,0xFFFFB77A,false);
        RecruitOption selected=recruitOptions.stream().filter(o->o.id().equals(selectedRecruitType)).findFirst().orElse(null);
        if(selected!=null){
            String supply=selected.supply().entrySet().stream().map(e->e.getKey()+" "+e.getValue()*recruitCount)
                    .collect(java.util.stream.Collectors.joining(" · "));
            g.drawString(font,font.plainSubstrByWidth("Снабжение: "+supply,w-16),x+8,y+h-31,0xFF9EC7B3,false);
            g.fill(x+8,y+h-20,x+w-8,y+h-5,0xFF315A46);
            g.drawCenteredString(font,"НАНЯТЬ "+recruitCount+" · "+selected.id(),x+w/2,y+h-17,0xFFE9F4E9);
        }
    }
    private void recruitPanelClick(double x,double y){
        int px=recruitPanelX(),py=recruitPanelY(),w=panelW(),h=recruitPanelH();
        if(y<py+19){
            if(x>=px+w-80&&x<px+w-54)recruitCount=Math.max(1,recruitCount-1);
            else if(x>=px+w-36&&x<px+w-8)recruitCount=Math.min(minecraft.player!=null&&minecraft.player.isCreative()?1000:Squads.MAX_SIZE,recruitCount+1);
            return;
        }
        if(y>=py+39&&y<py+h-34){
            int row=(int)((y-(py+39))/23);
            int visibleRows=Math.max(1,(h-39-34)/23);
            if(row>=0&&row<visibleRows){
                int index=recruitScroll+row;
                if(index>=0&&index<recruitOptions.size())selectedRecruitType=recruitOptions.get(index).id();
            }
            return;
        }
        if(y>=py+h-22){
            RecruitOption selected=recruitOptions.stream().filter(o->o.id().equals(selectedRecruitType)).findFirst().orElse(null);
            if(selected==null)return;
            if(minecraft.player!=null)minecraft.player.connection.sendCommand(
                    "wftroops raise "+selected.id()+" "+recruitCount);
            recruitOpen=false;
        }
    }

    private int panelW() { return Math.max(1, Math.min(PANEL_W, width - 8)); }
    private int panelX() { return Math.max(0, width - panelW() - 4); }
    private int panelY() { return 26; }
    private int panelH() {
        // Keep the build list above the shared RTS command dock.
        int bottomReserve = 56;
        return Math.max(3, height - panelY() - bottomReserve);
    }

    private boolean inBuildPanel(double px, double py) { return buildOpen && px >= panelX() && px < panelX() + panelW() && py >= panelY() && py < panelY() + panelH(); }

    private boolean inSelPanel(double px, double py) { return px < 192 && py > height - 90; }

    private int miniMapX() { return width - 146; }
    private int miniMapY() { return height - 104; }
    private boolean overMiniMap(double x, double y) {
        return embeddedInMaqan && x >= miniMapX() && x < miniMapX()+136 && y >= miniMapY() && y < miniMapY()+94;
    }

    boolean overPanel(double px, double py) {
        if (py >= 4 && py < 4 + BTN_H + 2
                && px >= width - 4 - 8 * commandButtonWidth() - 14) return true;
        if (overHeightWidget(px,py)) return true;
        if (py >= height-28 && py < height-2) return true;
        if (!embeddedInMaqan && onZoomSlider(px, py)) return true;
        if (settlement != null && px >= 4 && px < 254
                && py >= 34 && py < 34 + settlementSummaryHeight()) return true;
        if (!CommandMode.selected().isEmpty() && px >= INSPECT_X && px < INSPECT_X + INSPECT_W
                && py >= inspectY() && py < inspectY() + 96) return true;
        return inBuildPanel(px, py) || inRecruitPanel(px,py) || inSelPanel(px, py);
    }

    private List<String> categories() {
        List<String> out = new ArrayList<>();
        for (String[] c : CATS) for (BuildGhost.Def d : defs) if (d.category().equals(c[0])) { out.add(c[0]); break; }
        return out;
    }

    private static String catName(String id) { for (String[] c : CATS) if (c[0].equals(id)) return c[1]; return id; }

    private List<BuildGhost.Def> visibleDefs() {
        List<BuildGhost.Def> l = new ArrayList<>();
        for (BuildGhost.Def d : defs) if (cat.isEmpty() || d.category().equals(cat)) l.add(d);
        return l;
    }

    private int categoryRowCount() {
        int left = panelX() + 6, right = panelX() + panelW() - 4;
        int cursor = left, rows = 0;
        List<String> chips = new ArrayList<>();
        chips.add("");
        chips.addAll(categories());
        for (String category : chips) {
            String label = category.isEmpty() ? "Все" : catName(category);
            int chipWidth = font.width(label) + 8;
            if (cursor + chipWidth > right) { cursor = left; rows++; }
            cursor += chipWidth + 3;
        }
        return rows + 1;
    }

    private int buildListY() { return panelY() + 28 + categoryRowCount() * 12 + 4; }

    private int rowsFit() {
        return Math.max(0, (panelY() + panelH() - buildListY() - 20) / ROW);
    }

    // ---------- инспектор выбранных персонажей ----------
    private static final int INSPECT_X=4, INSPECT_W=250, INSPECT_ROW=19;
    private int settlementSummaryHeight() { return height < 250 ? 40 : 106; }
    private int inspectY() { return settlementOpen ? 34 + settlementSummaryHeight() + 8 : 34; }
    private int inspectorRowsFit() {
        return Math.max(1, Math.min(8, (height - inspectY() - 42) / INSPECT_ROW));
    }

    private boolean inspectAt(double x,double y) {
        List<String> ids=CommandMode.selected();
        if (ids.size() == 1) {
            if (x < INSPECT_X || x >= INSPECT_X + INSPECT_W
                    || y < inspectY() || y >= inspectY() + 96) return false;
            focusSelection();
            return true;
        }
        if(x<INSPECT_X||x>=INSPECT_X+INSPECT_W||y<inspectY()+22)return false;
        int row=(int)((y-(inspectY()+22))/INSPECT_ROW);
        if(row<0||row>=Math.min(inspectorRowsFit(),ids.size()))return false;
        String id=ids.get(row);
        for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering()){
            if(!entity.isAlive()||!entity.getUUID().toString().equals(id))continue;
            CommandMode.SEL.set(List.of(id));
            CommandMode.RIG.focusOn(entity.getX(),entity.getZ());
            return true;
        }
        return true;
    }

    private void drawSettlementPanel(GuiGraphics g) {
        if (settlement == null) return;
        int x = 4, y = 34, w = 250, h = settlementSummaryHeight();
        g.fill(x, y, x + w, y + h, 0xD910121A);
        g.fill(x, y, x + w, y + 1, 0xFF8A7040);
        g.drawString(font, "ПОСЕЛЕНИЕ · " + settlement.name, x + 6, y + 5, 0xFFE6C875, false);
        String pop = "Жители " + settlement.workers.size() + " / жильё " + settlement.housing()
                + " · настроение " + settlement.approval() + " · здания " + settlement.buildings.size();
        g.drawString(font, font.plainSubstrByWidth(pop, w - 12), x + 6, y + 17, 0xFFD7DCE8, false);
        if (h < 60) return;
        int rx = x + 6, ry = y + 31, col = 0;
        for (var entry : settlement.defs.resourceNames.entrySet()) {
            String text = entry.getValue() + " " + (int) settlement.amount(entry.getKey());
            int tw = font.width(text) + 12;
            if (rx + tw > x + w - 4) { rx = x + 6; ry += 14; col++; }
            if (ry > y + h - 12) break;
            g.drawString(font, text, rx, ry, 0xFFB8D8A0, false);
            rx += tw;
        }
        g.drawString(font, "Рабочие, армия, стройка и приказы — в этом командном пространстве", x + 6, y + h - 11, 0xFF9EA4B5, false);
    }

    /** One selected body gets a real renderer-backed portrait; every vanilla/modded LivingEntity uses its registered renderer. */
    private void drawSingleUnitPortrait(GuiGraphics g, LivingEntity entity, String entityUuid) {
        int x = INSPECT_X, y = inspectY(), h = 96;
        g.fill(x, y, x + INSPECT_W, y + h, 0xD910121A);
        g.fill(x, y, x + INSPECT_W, y + 1, 0xFF8A7040);
        boolean troop = entity instanceof TroopEntity;
        String role, identity = "", state = "";
        int morale = -1, xp = -1;
        if (entity instanceof TroopEntity t) {
            role = t.def() == null ? t.unitId() : t.def().role();
            morale = t.moralePct();
            identity = t.syncedCharacterId() == null ? "" : t.syncedCharacterId();
            xp = t.syncedCombatXp();
            state = t.squadId() == null || t.squadId().isBlank() ? "" : "Отряд " + t.squadId();
        } else if (CommandMode.isWorkerEntity(entity)) {
            role = CommandMode.workerString(entity, "professionId");
            if (role.isBlank()) role = "Рабочий";
            identity = CommandMode.workerString(entity, "characterId");
            state = CommandMode.workerString(entity, "statusLabel");
            int assigned = CommandMode.workerInt(entity, "assignedBuildingId");
            if (assigned > 0) state += " · здание #" + assigned;
        } else {
            role = entity.getType().builtInRegistryHolder().key().location().toString();
        }
        g.drawString(font, troop ? "КОМАНДИР ОТРЯДА" : "ВЫБРАННЫЙ ПЕРСОНАЖ",
                x + 6, y + 6, 0xFFE6C875, false);
        g.fill(x + 4, y + 20, x + 78, y + h - 4, 0xFF202733);
        g.renderOutline(x + 4, y + 20, 74, h - 24, 0xFF6A7482);
        g.enableScissor(x + 5, y + 21, x + 77, y + h - 5);
        try {
            InventoryScreen.renderEntityInInventoryFollowsMouse(g,
                    x + 41, y + h - 5, 34,
                    (float) (mx - (x + 41)), (float) (my - (y + 55)), entity);
        } catch (RuntimeException rendererFailure) {
            g.drawCenteredString(font, "MODEL", x + 41, y + 55, 0xFF9EA4B5);
        } finally {
            g.disableScissor();
        }
        int tx = x + 84;
        int health = entity.getMaxHealth() > 0
                ? Math.round(100 * entity.getHealth() / entity.getMaxHealth()) : 0;
        g.drawString(font, font.plainSubstrByWidth(entity.getDisplayName().getString(), INSPECT_W - 92),
                tx, y + 23, troop ? 0xFFE6C875 : 0xFFB8D8A0, false);
        g.drawString(font, font.plainSubstrByWidth(role, INSPECT_W - 92), tx, y + 35, 0xFFD7DCE8, false);
        g.drawString(font, "Здоровье " + health + "%"
                        + (morale >= 0 ? " · Мораль " + morale + "%" : "")
                        + (xp >= 0 ? " · XP " + xp : ""),
                tx, y + 47, 0xFFB5B7C2, false);
        if (!state.isBlank())
            g.drawString(font, font.plainSubstrByWidth(state, INSPECT_W - 92), tx, y + 59, 0xFF9EA4B5, false);
        String id = identity.isBlank() ? entityUuid : identity;
        g.drawString(font, id.length() > 22 ? id.substring(0, 22) + "…" : id,
                tx, y + 72, 0xFF777F91, false);
        g.drawString(font, "Клик по карточке — фокус камеры", tx, y + 83, 0xFF8F9AA9, false);
    }

    private void drawUnitInspector(GuiGraphics g) {
        List<String> ids=CommandMode.selected();
        if(ids.isEmpty())return;
        if (ids.size() == 1) {
            String selectedId = ids.get(0);
            for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
                if (!(entity instanceof LivingEntity living) || !entity.getUUID().toString().equals(selectedId)) continue;
                drawSingleUnitPortrait(g, living, selectedId);
                return;
            }
        }
        int rows=Math.min(inspectorRowsFit(),ids.size());
        int h=38+rows*INSPECT_ROW;
        g.fill(INSPECT_X,inspectY(),INSPECT_X+INSPECT_W,inspectY()+h,0xD910121A);
        g.fill(INSPECT_X,inspectY(),INSPECT_X+INSPECT_W,inspectY()+1,0xFF8A7040);
        g.drawString(font,"ИНСПЕКТОР · "+ids.size()+" ВЫБРАНО",INSPECT_X+6,inspectY()+6,0xFFE6C875,false);
        int row=0;
        for(String id:ids){
            if(row>=8)break;
            net.minecraft.world.entity.Entity entity=null;
            for(net.minecraft.world.entity.Entity candidate:minecraft.level.entitiesForRendering())
                if(candidate.getUUID().toString().equals(id)){entity=candidate;break;}
            int y=inspectY()+22+row*INSPECT_ROW;
            if(entity==null){g.drawString(font,"Недоступен · "+id.substring(0,Math.min(8,id.length())),INSPECT_X+6,y+4,0xFF888888,false);row++;continue;}
            boolean troop=entity instanceof TroopEntity;
            String name=entity.getDisplayName().getString();
            String role,identity="";
            int morale=-1,xp=-1;
            String state="";
            if(entity instanceof TroopEntity t){
                role=t.def()==null?t.unitId():t.def().role();
                morale=t.moralePct();
                identity=t.syncedCharacterId()==null?"":t.syncedCharacterId();
                xp=t.syncedCombatXp();
                state=t.squadId()==null||t.squadId().isBlank()?"":"Отряд "+t.squadId();
            }else if(entity instanceof LivingEntity worker&&CommandMode.isWorkerEntity(worker)){
                role=CommandMode.workerString(worker,"professionId");
                if(role.isBlank())role="Рабочий";
                identity=CommandMode.workerString(worker,"characterId");
                state=CommandMode.workerString(worker,"statusLabel");
                int assigned=CommandMode.workerInt(worker,"assignedBuildingId");
                if(assigned>0)state+=" · здание #"+assigned;
            }else role="Юнит";
            g.fill(INSPECT_X+3,y,INSPECT_X+INSPECT_W-3,y+INSPECT_ROW-1,
                    (row&1)==0?0x55333344:0x33222230);
            int health=entity instanceof LivingEntity living&&living.getMaxHealth()>0
                    ?Math.round(100*living.getHealth()/living.getMaxHealth()):0;
            String detail=role+" · HP "+health+"%"+(morale>=0?" · Мораль "+morale+"%":"")+(xp>=0?" · XP "+xp:"")+(state.isBlank()?"":" · "+state);
            int nameWidth=identity.isBlank()?INSPECT_W-14:INSPECT_W-88;
            g.drawString(font,font.plainSubstrByWidth(name,nameWidth),INSPECT_X+7,y+2,
                    troop?0xFFE6C875:0xFFB8D8A0,false);
            g.drawString(font,font.plainSubstrByWidth(detail,INSPECT_W-14),INSPECT_X+7,y+11,0xFFB5B7C2,false);
            if(!identity.isBlank()){
                String shortId=identity.length()>16?identity.substring(0,16)+"…":identity;
                g.drawString(font,shortId,INSPECT_X+INSPECT_W-7-font.width(shortId),y+2,0xFF777F91,false);
            }
            row++;
        }
        if(ids.size()>rows)g.drawString(font,"Ещё "+(ids.size()-rows)+" · прокрутите выбор",
                INSPECT_X+6,inspectY()+h-10,0xFF9EA4B5,false);
    }

    // ---------- ввод ----------
    @Override
    public boolean mouseClicked(double x, double y, int button) {
        mx = x; my = y;
        boolean shift = hasShiftDown(), ctrl = hasControlDown();
        if (clickHeightWidget(x, y)) return true;

        if(!embeddedInMaqan && button==0&&onZoomSlider(x,y)){zoomDragging=true;setZoomFromMouse(x);return true;}
        if(button==0&&inspectAt(x,y))return true;
        if (button == 0) {
            for(Btn b:dockButtons())if(b.hit(x,y)){b.run().run();return true;}
            for (Btn b : buttons()) if (b.hit(x, y)) { b.run().run(); return true; }
            if (recruitOpen && inRecruitPanel(x,y)) { recruitPanelClick(x,y); return true; }
            if (buildOpen && inBuildPanel(x, y)) { panelClick(x, y); return true; }
            if (inSelPanel(x, y)) return true;
            // Consume clicks on every remaining UI surface before issuing world orders.
            if (overPanel(x, y)) return true;
            if (picked != null) { place(shift); return true; }
            if (workMode >= 0) { workAreaDrag = true; dragging = true; dragX = x; dragY = y; return true; }
            dragging = true; dragX = x; dragY = y;
            return true;
        }
        if (button == 2) {
            if (overPanel(x, y)) return true;
            midDrag = true;
            return true;
        }
        if (button == 1) {
            if (picked != null) { picked = null; return true; }
            if (overPanel(x, y)) return true;
            if(ctrl&&minecraft.player!=null&&!CommandMode.SEL.selected().isEmpty()){
                net.minecraft.core.BlockPos target=CommandMode.blockAt(minecraft,x,y);
                if(target!=null){
                    String coordinates=target.getX()+","+target.getY()+","+target.getZ();
                    if(CommandMode.SEL.isSelected(minecraft.player.getUUID().toString()))
                        CommandMode.send(new OrderPacket(OrderPacket.PLAYER_BODY,List.of(minecraft.player.getUUID().toString()),
                                0,0,0,coordinates,false,OrderPacket.BODY_BUILD));
                    List<String> npcs=new ArrayList<>();
                    for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
                        if(entity instanceof LivingEntity living&&CommandMode.isOwnedNpcEntity(living)
                                &&CommandMode.selectable(minecraft,living)&&CommandMode.SEL.isSelected(entity.getUUID().toString()))
                            npcs.add(entity.getUUID().toString());
                    if(!npcs.isEmpty())CommandMode.send(new OrderPacket(OrderPacket.NPC_TASK,npcs,0,0,0,coordinates,false,2));
                    minecraft.player.displayClientMessage(Component.literal("Приказ: построить из имеющихся блоков"),true);
                    return true;
                }
            }
            LivingEntity resident = CommandMode.residentAt(minecraft, x, y);
            if (resident != null && minecraft.player != null) {
                minecraft.player.connection.sendCommand("wfresident open " + resident.getUUID());
                return true;
            }
            if (CommandMode.SEL.selected().isEmpty()) return true;
            LivingEntity foe = CommandMode.enemyAt(minecraft, x, y);
            Vec3 g = CommandMode.groundAt(minecraft, x, y);
            if (foe != null) {
                CommandMode.send(new OrderPacket(OrderPacket.ORDER, CommandMode.selected(), Squads.Kind.ATTACK.ordinal(), 0, 0, foe.getUUID().toString(), shift, 0));
            } else if (g != null) {
                // The single ORDER packet is routed by the server to workers and troops independently.
                Squads.Kind k = ctrl ? Squads.Kind.ATTACK_MOVE : Squads.Kind.MOVE;
                CommandMode.send(new OrderPacket(OrderPacket.ORDER, CommandMode.selected(), k.ordinal(), g.x, g.z, "", shift, 0));
                CommandMode.marker = g;
                CommandMode.markerUntil = System.currentTimeMillis() + 1500;
            }
            return true;
        }
        return true;
    }

    private void panelClick(double x, double y) {
        int px = panelX() + 6, cy = panelY() + 28;
        List<String> cats = categories();
        int cx = px;
        int row = 0;
        // чипы разделов: «Все» и найденные
        List<String> chips = new ArrayList<>();
        chips.add("");
        chips.addAll(cats);
        for (String c : chips) {
            String label = c.isEmpty() ? "Все" : catName(c);
            int w = font.width(label) + 8;
            if (cx + w > panelX() + panelW() - 4) { cx = px; row++; }
            int yy = cy + row * 12;
            if (x >= cx && x < cx + w && y >= yy && y < yy + 11) { cat = c; scroll = 0; picked = null; return; }
            cx += w + 3;
        }
        int listY = buildListY();
        List<BuildGhost.Def> vis = visibleDefs();
        int i = (int) ((y - listY) / ROW) + scroll;
        if (y >= listY && i >= 0 && i < vis.size() && (y - listY) / ROW < rowsFit()) picked = vis.get(i);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        mx = x; my = y;
        if (button == 2) midDrag = false;
        if (button == 0) zoomDragging = false;
        if (button == 0 && dragging) {
            dragging = false;
            if (workAreaDrag) {
                workAreaDrag = false;
                boolean areaSelection = UnitSelection.isBox(dragX, dragY, x, y);
                if (!areaSelection) {
                    net.minecraft.core.BlockPos block = CommandMode.blockAt(minecraft, x, y);
                    if (block != null) {
                        Vec3 exact = new Vec3(block.getX() + 0.5, block.getY() + 0.5, block.getZ() + 0.5);
                        sendWorkArea(exact, exact, 0);
                        return true;
                    }
                }
                Vec3 a = CommandMode.groundAt(minecraft, dragX, dragY);
                Vec3 b = CommandMode.groundAt(minecraft, x, y);
                if (a != null && b != null) {
                    int radius = areaSelection
                            ? Math.min(64, (int) Math.ceil(Math.hypot(b.x - a.x, b.z - a.z) * 0.5)) : 0;
                    sendWorkArea(a, b, radius);
                }
                return true;
            }
            List<UnitSelection.Screen> all = CommandMode.screenList(minecraft);
            boolean shift = hasShiftDown();
            if (UnitSelection.isBox(dragX, dragY, x, y)) CommandMode.SEL.box(all, dragX, dragY, x, y, shift);
            else CommandMode.SEL.click(all, x, y, shift, System.currentTimeMillis());
        }
        return true;
    }

    private void focusMiniMap(double x, double y) {
        if (settlement == null) return;
        MiniMapBounds bounds = miniMapBounds();
        double lx = bounds.centerX + (x - (miniMapX()+8) - 60) / bounds.scale;
        double lz = bounds.centerZ + (y - (miniMapY()+18) - 38) / bounds.scale;
        CommandMode.RIG.focusOn(colX + lx, colZ + lz);
    }

    private record MiniMapBounds(double centerX, double centerZ, double scale) {}
    private MiniMapBounds miniMapBounds() {
        double minX=-24,maxX=24,minZ=-24,maxZ=24;
        if (settlement != null) {
            for (Building building : settlement.buildings) {
                minX=Math.min(minX,building.x-building.def.sizeX/2.0-8); maxX=Math.max(maxX,building.x+building.def.sizeX/2.0+8);
                minZ=Math.min(minZ,building.z-building.def.sizeZ/2.0-8); maxZ=Math.max(maxZ,building.z+building.def.sizeZ/2.0+8);
            }
            for (var worker : settlement.workers) {
                minX=Math.min(minX,worker.x-8); maxX=Math.max(maxX,worker.x+8);
                minZ=Math.min(minZ,worker.z-8); maxZ=Math.max(maxZ,worker.z+8);
            }
        }
        double spanX=Math.max(32,maxX-minX),spanZ=Math.max(32,maxZ-minZ);
        return new MiniMapBounds((minX+maxX)*0.5,(minZ+maxZ)*0.5,Math.min(120/spanX,76/spanZ));
    }

    private static String minimapBuildingItem(String category) {
        if (category == null) return "minecraft:compass";
        return switch (category.toLowerCase(Locale.ROOT)) {
            case "housing" -> "minecraft:oak_door";
            case "food" -> "minecraft:wheat";
            case "industry" -> "minecraft:furnace";
            case "storage" -> "minecraft:chest";
            case "military" -> "minecraft:iron_sword";
            case "trade" -> "minecraft:emerald";
            case "civic" -> "minecraft:bell";
            default -> "minecraft:compass";
        };
    }

    private void drawMiniMap(GuiGraphics g) {
        int x=miniMapX(),y=miniMapY(),w=136,h=94;
        g.fill(x-3,y-3,x+w+3,y+h+3,0xD810151D);
        g.fill(x,y,x+w,y+h,0xFF101820);
        g.renderOutline(x,y,w,h,0xFF668091);
        g.drawString(font,"ПОСЕЛЕНИЕ",x+6,y+4,0xFF8FDDF0,false);
        if(settlement==null){g.drawCenteredString(font,"NO DATA",x+w/2,y+43,0xFF788A98);return;}
        MiniMapBounds bounds=miniMapBounds();
        int ox=x+8,oy=y+18;
        g.enableScissor(x+2,y+18,x+w-2,y+h-2);
        for(Building building:settlement.buildings) {
            int bx=ox+60+(int)Math.round((building.x-bounds.centerX)*bounds.scale);
            int bz=oy+38+(int)Math.round((building.z-bounds.centerZ)*bounds.scale);
            int bw=Math.max(2,(int)Math.round(building.def.sizeX*bounds.scale));
            int bh=Math.max(2,(int)Math.round(building.def.sizeZ*bounds.scale));
            g.fill(bx-bw/2-1,bz-bh/2-1,bx+bw/2+2,bz+bh/2+2,0xC8081018);
            String itemId = minimapBuildingItem(building.def.category);
            ResourceLocation item = ResourceLocation.tryParse(itemId);
            ItemStack stack = item == null ? ItemStack.EMPTY
                    : new ItemStack(BuiltInRegistries.ITEM.get(item));
            if (!stack.isEmpty()) {
                int iconSize = Math.max(6, Math.min(12, Math.max(bw, bh)));
                g.pose().pushPose();
                g.pose().translate(bx - iconSize / 2.0F, bz - iconSize / 2.0F, 0.0F);
                float scale = iconSize / 16.0F;
                g.pose().scale(scale, scale, 1.0F);
                g.renderItem(stack, 0, 0);
                g.pose().popPose();
            } else {
                g.fill(bx-bw/2,bz-bh/2,bx+bw/2+1,bz+bh/2+1,
                        building.state==Building.State.DONE?0xFFB9A36A:0xFF687987);
            }
            if (building.state != Building.State.DONE)
                g.renderOutline(bx-bw/2-1,bz-bh/2-1,Math.max(3,bw+2),Math.max(3,bh+2),0xFF79C9F2);
        }
        for(var worker:settlement.workers) {
            int wx=ox+60+(int)Math.round((worker.x-bounds.centerX)*bounds.scale);
            int wz=oy+38+(int)Math.round((worker.z-bounds.centerZ)*bounds.scale);
            g.fill(wx-1,wz-1,wx+2,wz+2,0xFF65D69A);
        }
        int cx=ox+60+(int)Math.round((CommandMode.RIG.fx-colX-bounds.centerX)*bounds.scale);
        int cz=oy+38+(int)Math.round((CommandMode.RIG.fz-colZ-bounds.centerZ)*bounds.scale);
        g.fill(cx-3,cz-1,cx+4,cz+2,0xFF66D9FF);
        g.fill(cx-1,cz-3,cx+2,cz+4,0xFF66D9FF);
        g.disableScissor();
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        mx = x; my = y;
        if (button == 2 && !midDrag) return false;
        if (button == 2 && midDrag) {
            if (hasShiftDown()) {
                // Shift + middle drag pans the tactical map in screen space;
                // plain middle drag remains the free-look orbit gesture.
                CommandMode.RIG.pan(-dy * 0.01, -dx * 0.01, 1.0 / 60.0, false);
                CommandMode.RIG.clamp(minecraft.player.getX(), minecraft.player.getZ());
            } else {
                CommandMode.RIG.rotate(dx * 0.35, dy * 0.25);
            }
        }
        if (button == 0 && zoomDragging) setZoomFromMouse(x);
        return true;
    }

    @Override
    public void mouseMoved(double x, double y) { mx = x; my = y; }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        if(recruitOpen&&inRecruitPanel(x,y)){
            int visibleRows=Math.max(1,(recruitPanelH()-39-34)/23);
            recruitScroll=Math.max(0,Math.min(Math.max(0,recruitOptions.size()-visibleRows),
                    recruitScroll+(delta<0?1:-1)));
            return true;
        }
        if (buildOpen && inBuildPanel(x, y)) {
            int max = Math.max(0, visibleDefs().size() - rowsFit());
            scroll = Math.max(0, Math.min(max, scroll + (delta < 0 ? 1 : -1)));
        } else if (overHeightWidget(x, y)) {
            return true;
        } else if (overPanel(x, y)) {
            return true; // UI surfaces consume the wheel; do not zoom the world behind them.
        } else if (hasControlDown()
                || GLFW.glfwGetMouseButton(Minecraft.getInstance().getWindow().getWindow(),
                        GLFW.GLFW_MOUSE_BUTTON_MIDDLE) == GLFW.GLFW_PRESS) {
            CommandMode.RIG.adjustHeight(Math.signum(delta) * CameraRig.HEIGHT_STEP);
        } else {
            CommandMode.zoomAtCursor(minecraft, x, y, delta);
        }
        return true;
    }

    @Override
    public boolean keyPressed(int key, int scan, int mods) {
        if (heightEditing) {
            if (key == GLFW.GLFW_KEY_ENTER || key == GLFW.GLFW_KEY_KP_ENTER) { applyHeightInput(); return true; }
            if (key == GLFW.GLFW_KEY_BACKSPACE) {
                if (!heightInput.isEmpty()) heightInput = heightInput.substring(0, heightInput.length() - 1);
                return true;
            }
            if (key >= GLFW.GLFW_KEY_0 && key <= GLFW.GLFW_KEY_9) {
                if (heightInput.length() < 3) heightInput += (char) ('0' + key - GLFW.GLFW_KEY_0);
                return true;
            }
            if (key == GLFW.GLFW_KEY_ESCAPE) { heightEditing = false; return true; }
            return true;
        }
        if (key == GLFW.GLFW_KEY_ESCAPE) {
            if (picked != null) picked = null;
            else if (buildOpen) buildOpen = false;
            else CommandMode.exit(minecraft);
            return true;
        }
        if (CommandMode.TOGGLE.matches(key, scan)) { CommandMode.exit(minecraft); return true; }
        boolean ctrl = hasControlDown();
        if (key == GLFW.GLFW_KEY_TAB) { CommandMode.RIG.cycle(); return true; }
        if (key == GLFW.GLFW_KEY_X && minecraft.player!=null
                &&!CommandMode.SEL.selected().isEmpty()) {
            net.minecraft.core.BlockPos target=CommandMode.blockAt(minecraft,mx,my);
            if(target!=null){
                String coordinates=target.getX()+","+target.getY()+","+target.getZ();
                if(CommandMode.SEL.isSelected(minecraft.player.getUUID().toString()))
                    CommandMode.send(new OrderPacket(OrderPacket.PLAYER_BODY,List.of(minecraft.player.getUUID().toString()),
                            0,0,0,coordinates,false,OrderPacket.BODY_CHOP));
                List<String> npcs=new ArrayList<>();
                for(net.minecraft.world.entity.Entity entity:minecraft.level.entitiesForRendering())
                    if(entity instanceof LivingEntity living&&CommandMode.isOwnedNpcEntity(living)
                            &&CommandMode.selectable(minecraft,living)&&CommandMode.SEL.isSelected(entity.getUUID().toString()))
                        npcs.add(entity.getUUID().toString());
                if(!npcs.isEmpty())CommandMode.send(new OrderPacket(OrderPacket.NPC_TASK,npcs,0,0,0,coordinates,false,1));
                minecraft.player.displayClientMessage(Component.literal("Приказ: рубить/добывать выбранным телам"),true);
            }
            return true;
        }
        if (key == GLFW.GLFW_KEY_B) { toggleBuild(); return true; }
        if (key == GLFW.GLFW_KEY_N) { toggleRecruit(); return true; }
        if (key == GLFW.GLFW_KEY_H) {
            settlementOpen = !settlementOpen;
            if (settlement == null && minecraft.player != null) minecraft.player.connection.sendCommand("wfsettle view hud");
            return true;
        }
        if (key == GLFW.GLFW_KEY_Y) { cycleWorkMode(); return true; }
        if (key == GLFW.GLFW_KEY_O) {
            workOverlay = (workOverlay + 1) % 3;
            if (!CommandMode.SEL.selected().isEmpty()) {
                CommandMode.send(new OrderPacket(OrderPacket.WORK_AREA, selectedWorkerIds(), 0,
                        0, 0, workOverlay + ":0", false, -1));
            }
            if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                    "Видимость рабочих зон: " + (workOverlay == 0 ? "выключена" : workOverlay == 1 ? "слабая" : "яркая")), true);
            return true;
        }
        if (key == GLFW.GLFW_KEY_HOME) { CommandMode.RIG.focusOn(minecraft.player.getX(), minecraft.player.getZ()); return true; }
        if (key == GLFW.GLFW_KEY_SPACE) { focusSelection(); return true; }
        if (ctrl && key == GLFW.GLFW_KEY_A) {
            selectForce(hasShiftDown());
            return true;
        }
        if (key >= GLFW.GLFW_KEY_1 && key <= GLFW.GLFW_KEY_9) {
            int n = key - GLFW.GLFW_KEY_0;
            if (ctrl) {
                CommandMode.SEL.saveGroup(n);
                minecraft.player.displayClientMessage(Component.literal("Группа " + n + ": " + CommandMode.SEL.selected().size()), true);
            } else {
                Set<String> alive = new HashSet<>();
                for (net.minecraft.world.entity.Entity en : minecraft.level.entitiesForRendering()) if (en.isAlive()) alive.add(en.getUUID().toString());
                if (CommandMode.SEL.recallGroup(n, alive)) focusSelection();
            }
            return true;
        }
        if (CommandMode.SEL.selected().isEmpty()) return true;
        List<String> sel = CommandMode.selected();
        switch (key) {
            case GLFW.GLFW_KEY_Z ->
                    CommandMode.send(new OrderPacket(OrderPacket.ORDER, sel, Squads.Kind.STOP.ordinal(), 0, 0, "", false, 0));
            case GLFW.GLFW_KEY_X ->
                    CommandMode.send(new OrderPacket(OrderPacket.ORDER, sel, Squads.Kind.HOLD.ordinal(), 0, 0, "", false, 0));
            case GLFW.GLFW_KEY_C -> {
                CommandMode.formation = (CommandMode.formation + 1) % Formations.Type.values().length;
                CommandMode.send(new OrderPacket(OrderPacket.FORMATION, sel, 0, 0, 0, "", false, CommandMode.formation));
            }
            case GLFW.GLFW_KEY_M -> {
                CommandMode.stance = (CommandMode.stance + 1) % Squads.Stance.values().length;
                CommandMode.send(new OrderPacket(OrderPacket.STANCE, sel, 0, 0, 0, "", false, CommandMode.stance));
            }
            case GLFW.GLFW_KEY_F -> CommandMode.send(new OrderPacket(OrderPacket.GROUP, sel, 0, 0, 0, "", false, 0));
            case GLFW.GLFW_KEY_V -> CommandMode.send(new OrderPacket(OrderPacket.APPOINT,sel,0,0,0,"",false,ctrl?-1:1));
            case GLFW.GLFW_KEY_P -> {
                if(!overPanel(mx,my)){
                    Vec3 patrol=CommandMode.groundAt(minecraft,mx,my);
                    if(patrol!=null){
                        CommandMode.send(new OrderPacket(OrderPacket.ORDER,sel,Squads.Kind.PATROL.ordinal(),
                                patrol.x,patrol.z,"",hasShiftDown(),0));
                        CommandMode.marker=patrol;
                        CommandMode.markerUntil=System.currentTimeMillis()+1500;
                    }
                }
            }
            case GLFW.GLFW_KEY_DELETE -> CommandMode.send(new OrderPacket(OrderPacket.RELEASE, sel, 0, 0, 0, "", false, 0));
            default -> {}
        }
        return true;
    }

    @Override public boolean keyReleased(int key, int scan, int mods) { return true; }
    @Override public boolean charTyped(char c, int mods) { return true; }

    /** Ctrl+A selects every controllable body; Ctrl+Shift+A selects the selected army or settlement population. */
    private void selectForce(boolean currentGroupOnly) {
        if (minecraft.level == null) return;
        net.minecraft.world.entity.Entity anchor = null;
        if (currentGroupOnly) {
            for (String selected : CommandMode.selected()) {
                for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
                    if (entity.getUUID().toString().equals(selected)) { anchor = entity; break; }
                }
                if (anchor != null) break;
            }
        }
        List<String> ids = new ArrayList<>();
        int armyId = anchor instanceof TroopEntity troop ? troop.armyId : 0;
        String squadId = anchor instanceof TroopEntity troop ? troop.squadId() : "";
        String colonyId = anchor instanceof LivingEntity living && CommandMode.isWorkerEntity(living)
                ? CommandMode.workerString(living, "syncedColonyId") : "";
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive() || !CommandMode.selectable(minecraft, living)) continue;
            if (currentGroupOnly && anchor instanceof TroopEntity) {
                if (!(living instanceof TroopEntity troop)) continue;
                if (armyId > 0 ? troop.armyId != armyId : !squadId.equals(troop.squadId())) continue;
            } else if (currentGroupOnly && anchor instanceof LivingEntity selectedWorker
                    && CommandMode.isWorkerEntity(selectedWorker)) {
                if (!CommandMode.isWorkerEntity(living)
                        || !colonyId.equals(CommandMode.workerString(living, "syncedColonyId"))) continue;
            }
            ids.add(entity.getUUID().toString());
            if (ids.size() >= 200) break;
        }
        CommandMode.SEL.set(ids);
        focusSelection();
        if (minecraft.player != null) minecraft.player.displayClientMessage(Component.literal(
                currentGroupOnly ? "Выделена армия/поселение: " + ids.size() : "Все подконтрольные: " + ids.size()), true);
    }

    private void focusSelection() {
        double sx = 0, sz = 0;
        int n = 0;
        for (net.minecraft.world.entity.Entity en : minecraft.level.entitiesForRendering()) {
            if (en instanceof LivingEntity le && CommandMode.SEL.isSelected(le.getUUID().toString())) { sx += le.getX(); sz += le.getZ(); n++; }
        }
        if (n > 0) CommandMode.RIG.focusOn(sx / n, sz / n);
    }

    private void place(boolean keep) {
        if (ghostAt == null) return;
        if (!ghostMsg.isEmpty()) { minecraft.player.displayClientMessage(Component.literal("Здесь нельзя: " + ghostMsg), true); return; }
        CommandMode.send(new OrderPacket(OrderPacket.BUILD, CommandMode.selected(), 0, ghostAt[0], ghostAt[1], picked.id(), false, 0));
        requestBuilds();
        if (!keep) picked = null;
    }

    @Override
    public void tick() {
        if (buildOpen && --refreshIn <= 0) requestBuilds();
    }

    // ---------- рисование ----------
    private static void line(GuiGraphics g, double x1, double y1, double x2, double y2, int c) {
        int n = (int) Math.min(2500, Math.max(Math.abs(x2 - x1), Math.abs(y2 - y1)));
        for (int i = 0; i <= n; i++) {
            double t = n == 0 ? 0 : (double) i / n;
            int x = (int) (x1 + (x2 - x1) * t), y = (int) (y1 + (y2 - y1) * t);
            g.fill(x, y, x + 2, y + 2, c);
        }
    }

    private void button(GuiGraphics g, Btn b, int mxx, int myy) {
        boolean over = b.hit(mxx, myy);
        g.fill(b.x, b.y, b.x + b.w, b.y + BTN_H, b.on ? 0xEE3A5A2A : over ? 0xEE3A3A52 : 0xDD15151F);
        g.fill(b.x, b.y, b.x + b.w, b.y + 1, b.on ? 0xFF8AD060 : 0xFF6A5A30);
        g.drawCenteredString(font, b.label, b.x + b.w / 2, b.y + 4, b.on ? 0xFFDDFFCC : 0xFFE6C875);
        if(over){
            String key=b.label;
            if(!key.equals(hoveredTooltipKey)){hoveredTooltipKey=key;hoveredTooltipSince=System.currentTimeMillis();}
            if(System.currentTimeMillis()-hoveredTooltipSince>=1500){
                String description=switch(key){
                    case "РАБ.","Рабочие"->"Выделить всех доступных рабочих поблизости";
                    case "ВОЙ.","Войска"->"Выделить все подконтрольные военные отряды";
                    case "СТОП","Стоп"->"Остановить выделенных и очистить очередь приказов";
                    case "ДЕРЖ.","Удержать"->"Удерживать текущую позицию";
                    case "ФОРМ.","Формация"->"Сменить боевую формацию выделенных отрядов";
                    case "СТОЙ.","Стойка"->"Сменить боевую стойку и правила вступления в бой";
                    case "ЗОНЫ","Участки"->"Назначить рабочим лес, камень, руду и другие рабочие зоны";
                    case "НАЙМ","Найм"->"Открыть набор войск; в творческом режиме здания и ресурсы не нужны";
                    case "СТРОЙ","Стройка"->"Открыть каталог поселения и разместить чертёж";
                    case "ЖИТ+","Жители +"->"Добавить четырёх жителей поселения в творческом режиме";
                    case "NPC+","NPC +"->"Создать четыре принадлежащих вам автономных NPC";
                    case "ТЕЛО","Тело"->"Выделить собственное тело как единицу RTS";
                    case "1P","1-е лицо"->"Вернуться к непосредственному управлению от первого лица";
                    default->key;
                };
                g.renderTooltip(font,Component.literal(description),mxx,myy);
            }
        }else if(hoveredTooltipKey.equals(b.label)){hoveredTooltipKey="";hoveredTooltipSince=0;}
    }

    @Override
    public void render(GuiGraphics g, int mxi, int myi, float pt) {
        mx = mxi; my = myi;
        Minecraft mc = minecraft;
        if (mc.level == null || mc.player == null) return;
        int w = width, h = height;
        if (CommandMode.vp != null) {
            for (net.minecraft.world.entity.Entity en : mc.level.entitiesForRendering()) {
                if (!(en instanceof LivingEntity le) || !le.isAlive() || !CommandMode.selectable(mc, le)) continue;
                double[] p = Projection.project(CommandMode.vp, le.getX() - CommandMode.cam.x, le.getY() - CommandMode.cam.y, le.getZ() - CommandMode.cam.z, w, h);
                if (p[2] <= 0) continue;
                int r = (int) Math.max(4, 40 / p[2]);
                boolean sel = CommandMode.SEL.isSelected(le.getUUID().toString());
                int col = sel ? 0xFF66FF66 : 0x6688AA88;
                int x = (int) p[0], y = (int) p[1];
                g.fill(x - r, y - 1, x + r, y + 1, col);
                g.fill(x - r, y + 1, x + r, y + 2, sel ? 0xFF225522 : 0x44224422);
                if (sel) {
                    double[] top = Projection.project(CommandMode.vp, le.getX() - CommandMode.cam.x, le.getY() + le.getBbHeight() + 0.2 - CommandMode.cam.y, le.getZ() - CommandMode.cam.z, w, h);
                    int bw = Math.max(8, r * 2), hp = (int) (bw * le.getHealth() / le.getMaxHealth());
                    g.fill((int) top[0] - bw / 2, (int) top[1] - 3, (int) top[0] + bw / 2, (int) top[1], 0xFF331111);
                    g.fill((int) top[0] - bw / 2, (int) top[1] - 3, (int) top[0] - bw / 2 + hp, (int) top[1], 0xFFCC3333);
                }
            }
            if (CommandMode.marker != null && System.currentTimeMillis() < CommandMode.markerUntil) {
                double[] p = Projection.project(CommandMode.vp, CommandMode.marker.x - CommandMode.cam.x, CommandMode.marker.y - CommandMode.cam.y, CommandMode.marker.z - CommandMode.cam.z, w, h);
                if (p[2] > 0) { int x = (int) p[0], y = (int) p[1]; g.fill(x - 6, y - 1, x + 6, y + 1, 0xFFFFFF55); g.fill(x - 1, y - 6, x + 1, y + 6, 0xFFFFFF55); }
            }
            drawGhost(g, mxi, myi, w, h);
            drawTaken(g, w, h);
            drawWorkAreas(g, w, h);
            drawConstructionGhosts(g, w, h, mxi, myi);
        }
        if (dragging) {
            int x1 = (int) Math.min(dragX, mx), x2 = (int) Math.max(dragX, mx), y1 = (int) Math.min(dragY, my), y2 = (int) Math.max(dragY, my);
            g.fill(x1, y1, x2, y2, 0x2266FF66);
            g.fill(x1, y1, x2, y1 + 1, 0xFF66FF66); g.fill(x1, y2 - 1, x2, y2, 0xFF66FF66);
            g.fill(x1, y1, x1 + 1, y2, 0xFF66FF66); g.fill(x2 - 1, y1, x2, y2, 0xFF66FF66);
        }
        for (Btn b : buttons()) button(g, b, mxi, myi);
        // The unit inspector is the detailed selection surface. Suppress the legacy
        // aggregate box while units are selected so the two panels cannot overlap.
        if (!embeddedInMaqan && CommandMode.selected().isEmpty()) drawSelection(g, h);
        if (settlementOpen) drawSettlementPanel(g);
        drawUnitInspector(g);
        if (!embeddedInMaqan) drawZoomSlider(g);
        drawHeightWidget(g);
        if (buildOpen) drawBuildPanel(g, mxi, myi);
        if (recruitOpen) drawRecruitPanel(g,mxi,myi);
        drawCommandDock(g,mxi,myi);
        String hint = workMode >= 0 ? "Участок: " + WORK_LABELS[workMode] + " · ЛКМ/рамка — назначить выделенным рабочим · O — видимость зоны · Y — сменить задачу" : picked != null ? "ЛКМ - поставить здание (Shift - ещё одно) · ПКМ/Esc - отмена"
                : "ЛКМ выбор/рамка · ПКМ приказ · WASD — камера · Ctrl/СКМ+колесо — высота · колесо — приближение · СКМ — вращать · P патруль · G/ТЕЛО — управление персонажем · R — выход";
        g.drawString(font, hint, 6, 6, 0xFFC8C8C8, true);
        g.drawString(font, "Вид: " + CommandMode.RIG.view.title + "   Строй: " + Formations.Type.values()[CommandMode.formation].title + "   Поза: " + Squads.Stance.values()[CommandMode.stance].title,
                6, 18, 0xFF9CCCFF, true);
    }

    /** Занятые места поселения на земле: тонкие рамки, видно, где уже стоят здания, пока открыто меню стройки. */
    private void drawTaken(GuiGraphics g, int w, int h) {
        if (!buildOpen || picked == null) return;
        for (BuildGhost.Rect r : taken) outline(g, (int) Math.floor(r.cx()), (int) Math.floor(r.cz()), r.sx(), r.sz(), groundYFor(r.cx(), r.cz()), 0x88BBBBBB, w, h);
    }

    private void drawConstructionGhosts(GuiGraphics g, int w, int h, int mouseX, int mouseY) {
        if (constructionGhosts.isEmpty() || CommandMode.vp == null || minecraft.level == null) return;
        int visible = 0;
        for (ConstructionGhost ghost : constructionGhosts) {
            double[] p = Projection.project(CommandMode.vp,
                    ghost.x() + 0.5 - CommandMode.cam.x,
                    ghost.y() + 0.5 - CommandMode.cam.y,
                    ghost.z() + 0.5 - CommandMode.cam.z, w, h);
            if (p[2] <= 0 || p[2] > 180) continue;
            int x = (int) p[0], y = (int) p[1];
            int size = Math.max(2, Math.min(6, (int) (18 / p[2])));
            g.fill(x - size, y - size, x + size + 1, y + size + 1, 0x6638CFFF);
            g.fill(x - 1, y - 1, x + 2, y + 2, 0xFF9BE8FF);
            if (Math.hypot(mouseX - x, mouseY - y) <= Math.max(8, size + 3)) {
                String label = ghost.block() + " · " + ghost.x() + " " + ghost.y() + " " + ghost.z();
                int tx = Math.min(w - font.width(label) - 8, mouseX + 12), ty = Math.max(28, mouseY + 10);
                g.fill(tx - 3, ty - 2, tx + font.width(label) + 4, ty + 11, 0xDD101820);
                g.drawString(font, label, tx, ty, 0xFF9BE8FF, false);
            }
            visible++;
        }
        if (visible > 0) {
            String label = "Чертёж · недостающих блоков: " + constructionGhosts.size() + " · в кадре: " + visible;
            g.fill(6, height - 34, 6 + font.width(label) + 12, height - 19, 0xCC101018);
            g.drawString(font, label, 12, height - 30, 0xFF9BE8FF, false);
        }
    }

    private void drawWorkAreas(GuiGraphics g, int w, int h) {
        if (CommandMode.vp == null || minecraft.level == null) return;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || !CommandMode.SEL.isSelected(entity.getUUID().toString())
                    || !CommandMode.isWorkerEntity(living)) continue;
            String data = CommandMode.workerString(living, "workAreaLabel");
            if (data.isBlank()) continue;
            String[] p = data.split("\\|");
            if (p.length < 6) continue;
            try {
                int x = Integer.parseInt(p[1]), z = Integer.parseInt(p[2]);
                int radius = Math.max(0, Math.min(64, Integer.parseInt(p[3])));
                int level = Integer.parseInt(p[4]), visibility = Integer.parseInt(p[5]);
                int halfX = p.length > 6 ? Math.max(0, Math.min(64, Integer.parseInt(p[6]))) : radius;
                int halfZ = p.length > 7 ? Math.max(0, Math.min(64, Integer.parseInt(p[7]))) : radius;
                if (visibility == 0) continue;
                double y = level > minecraft.level.getMinBuildHeight() && level < minecraft.level.getMaxBuildHeight()
                        ? level + 0.15 : groundYFor(x, z);
                int color = visibility == 1 ? 0x6688CCFF : 0xDD55DFFF;
                outline(g, x, z, Math.max(1, halfX * 2 + 1), Math.max(1, halfZ * 2 + 1), y, color, w, h);
                if (visibility == 2) {
                    double[] center = Projection.project(CommandMode.vp, x - CommandMode.cam.x, y - CommandMode.cam.y, z - CommandMode.cam.z, w, h);
                    if (center[2] > 0) g.drawString(font, p[0] + " · r" + radius, (int) center[0] + 4, (int) center[1] - 8, color, true);
                }
            } catch (NumberFormatException ignored) { }
        }
    }

    private double groundYFor(double x, double z) {
        return minecraft.level.getHeight(net.minecraft.world.level.levelgen.Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, (int) Math.floor(x), (int) Math.floor(z)) + 0.1;
    }

    private void outline(GuiGraphics g, int cx, int cz, int sx, int sz, double y, int color, int w, int h) {
        double[][] cs = BuildGhost.corners(cx, cz, sx, sz);
        double[][] pr = new double[4][];
        for (int i = 0; i < 4; i++) {
            pr[i] = Projection.project(CommandMode.vp, cs[i][0] - CommandMode.cam.x, y - CommandMode.cam.y, cs[i][1] - CommandMode.cam.z, w, h);
            if (pr[i][2] <= 0) return;
        }
        for (int i = 0; i < 4; i++) line(g, pr[i][0], pr[i][1], pr[(i + 1) % 4][0], pr[(i + 1) % 4][1], color);
    }

    private void drawGhost(GuiGraphics g, int mxi, int myi, int w, int h) {
        ghostAt = null;
        if (picked == null || overPanel(mxi, myi)) return;
        Vec3 gp = CommandMode.groundAt(minecraft, mxi, myi);
        if (gp == null) return;
        ghostAt = BuildGhost.snap(gp.x, gp.z);
        ghostMsg = BuildGhost.check(picked, ghostAt[0], ghostAt[1], colX, colZ, taken, stock);
        String miss = BuildGhost.missing(picked, stock);
        int col = !ghostMsg.isEmpty() ? 0xFFFF5555 : miss.isEmpty() ? 0xFF55FF55 : 0xFFFFDD55;
        double y = gp.y + 0.1;
        outline(g, ghostAt[0], ghostAt[1], picked.sx(), picked.sz(), y, col, w, h);
        double[][] cs = BuildGhost.corners(ghostAt[0], ghostAt[1], picked.sx(), picked.sz());
        double[] a = Projection.project(CommandMode.vp, cs[0][0] - CommandMode.cam.x, y - CommandMode.cam.y, cs[0][1] - CommandMode.cam.z, w, h);
        double[] b = Projection.project(CommandMode.vp, cs[2][0] - CommandMode.cam.x, y - CommandMode.cam.y, cs[2][1] - CommandMode.cam.z, w, h);
        if (a[2] > 0 && b[2] > 0) { line(g, a[0], a[1], b[0], b[1], col & 0x88FFFFFF); line(g, a[0], b[1], b[0], a[1], col & 0x88FFFFFF); }
        String label = picked.name() + " " + picked.sx() + "×" + picked.sz();
        String sub = !ghostMsg.isEmpty() ? ghostMsg : miss.isEmpty() ? "Можно строить" : "Не хватает: " + miss + " (стройка будет ждать)";
        int tx = mxi + 14, ty = myi + 10;
        g.fill(tx - 3, ty - 2, tx + Math.max(font.width(label), font.width(sub)) + 4, ty + 21, 0xCC101018);
        g.drawString(font, label, tx, ty, 0xFFFFFFFF, false);
        g.drawString(font, sub, tx, ty + 10, col, false);
    }

    private void drawSelection(GuiGraphics g, int h) {
        Minecraft mc = minecraft;
        Map<String, Integer> counts = new TreeMap<>();
        for (net.minecraft.world.entity.Entity en : mc.level.entitiesForRendering()) {
            if (en instanceof TroopEntity t && CommandMode.SEL.isSelected(t.getUUID().toString())) counts.merge(t.def() != null ? t.def().name() : t.unitId(), 1, Integer::sum);
            else if (en instanceof LivingEntity le && CommandMode.SEL.isSelected(le.getUUID().toString())) counts.merge("Рабочий", 1, Integer::sum);
        }
        int morSum = 0, morN = 0;
        for (net.minecraft.world.entity.Entity en : mc.level.entitiesForRendering()) if (en instanceof TroopEntity t && CommandMode.SEL.isSelected(t.getUUID().toString())) { morSum += t.moralePct(); morN++; }
        int rows = Math.min(5, Math.max(1, counts.size()));
        int top = h - 14 - rows * 11 - 10;
        g.fill(4, top, 190, h - 4, 0xAA101018);
        g.drawString(font, "Выбрано: " + CommandMode.SEL.selected().size(), 10, top + 4, 0xFFE6C875, false);
        if (morN > 0) {
            int mor = morSum / morN;
            String ms = "Мораль " + mor + "%" + (mor < 20 ? " - бегут!" : "");
            g.drawString(font, ms, 186 - font.width(ms), top + 4, mor < 20 ? 0xFFFF5555 : mor < 50 ? 0xFFFFDD55 : 0xFF88DD88, false);
        }
        int yy = top + 15;
        int shown = 0;
        for (var en : counts.entrySet()) { if (shown++ >= 5) break; g.drawString(font, en.getValue() + " × " + en.getKey(), 10, yy, 0xFFDDDDDD, false); yy += 11; }
    }

    private void drawBuildPanel(GuiGraphics g, int mxi, int myi) {
        int x = panelX(), y = panelY(), pw = panelW(), ph = panelH();
        g.fill(x, y, x + pw, y + ph, 0xDD101018);
        g.fill(x, y, x + pw, y + 1, 0xFF6A5A30);
        g.enableScissor(x + 1, y + 1, x + pw - 1, y + ph - 1);
        g.drawString(font, buildError.isEmpty() ? "Стройка: " + (colName.isEmpty() ? "…" : colName) : buildError, x + 6, y + 5, buildError.isEmpty() ? 0xFFE6C875 : 0xFFFF8888, false);
        if (!buildError.isEmpty()) { g.disableScissor(); return; }
        StringBuilder st = new StringBuilder();
        for (var e : new TreeMap<>(stock).entrySet()) if (e.getValue() > 0 && st.length() < 60) st.append(st.length() > 0 ? " " : "").append(RES.getOrDefault(e.getKey(), e.getKey())).append(' ').append(e.getValue());
        g.drawString(font, font.plainSubstrByWidth(st.length() == 0 ? "Склад пуст" : st.toString(), pw - 12), x + 6, y + 16, 0xFFAAAAAA, false);
        int px = x + 6, cy = y + 28, cx = px, row = 0;
        List<String> chips = new ArrayList<>();
        chips.add("");
        chips.addAll(categories());
        for (String c : chips) {
            String label = c.isEmpty() ? "Все" : catName(c);
            int cw = font.width(label) + 8;
            if (cx + cw > x + pw - 4) { cx = px; row++; }
            int yy = cy + row * 12;
            boolean on = c.equals(cat);
            g.fill(cx, yy, cx + cw, yy + 11, on ? 0xFF3A5A2A : 0xFF22222E);
            g.drawString(font, label, cx + 4, yy + 2, on ? 0xFFDDFFCC : 0xFFBBBBBB, false);
            cx += cw + 3;
        }
        int listY = buildListY();
        List<BuildGhost.Def> vis = visibleDefs();
        int fit = rowsFit();
        BuildGhost.Def hover = null;
        for (int i = 0; i < fit && i + scroll < vis.size(); i++) {
            BuildGhost.Def d = vis.get(i + scroll);
            int yy = listY + i * ROW;
            boolean over = mxi >= x && mxi < x + pw && myi >= yy && myi < yy + ROW;
            if (over) hover = d;
            boolean on = picked != null && picked.id().equals(d.id());
            if (on || over) g.fill(x + 3, yy, x + pw - 3, yy + ROW, on ? 0xFF3A5A2A : 0x66444466);
            boolean afford = BuildGhost.missing(d, stock).isEmpty();
            g.drawString(font, font.plainSubstrByWidth(d.name(), pw - 50), x + 6, yy + 2, afford ? 0xFFE8E8E8 : 0xFFB0A080, false);
            String sz = d.sx() + "×" + d.sz();
            g.drawString(font, sz, x + pw - 6 - font.width(sz), yy + 2, 0xFF888899, false);
        }
        BuildGhost.Def info = hover != null ? hover : picked;
        if (info != null) {
            StringBuilder c = new StringBuilder("Цена: ");
            for (var e : info.cost().entrySet()) c.append(RES.getOrDefault(e.getKey(), e.getKey())).append(' ').append(e.getValue()).append("  ");
            g.drawString(font, font.plainSubstrByWidth(c.toString(), pw - 12), x + 6, y + ph - 12, 0xFFE6C875, false);
        }
        g.disableScissor();
    }
}
