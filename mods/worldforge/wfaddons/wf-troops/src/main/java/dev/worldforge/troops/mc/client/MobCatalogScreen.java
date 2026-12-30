package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.client.ClientViews;
import dev.worldforge.troops.mc.MobCompatibilityPacket;
import dev.worldforge.troops.mc.MobCompatibilityRequestPacket;
import dev.worldforge.troops.mc.MobEditorRequestPacket;
import dev.worldforge.troops.mc.TroopsMod;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import java.util.Map;
import java.util.HashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Live browser of entity types contributed by every installed Forge mod.
 * It renders the original client EntityType renderer; it does not substitute a proxy model.
 */
public final class MobCatalogScreen extends Screen {
    private record Entry(ResourceLocation id, String modId, String name) {}
    private final List<Entry> all = new ArrayList<>();
    private final List<Entry> filtered = new ArrayList<>();
    private final List<String> mods = new ArrayList<>();
    private int selectedMod = 0;
    private int selected = 0;
    private int scroll = 0;
    private int roleIndex = 0;
    private int profileIndex = 0;
    /** 0=all, 1=Mob, 2=other LivingEntity, 3=non-living Entity. */
    private int entityFilter = 0;
    private final Map<String,Integer> entityKinds = new HashMap<>();
    private EditBox search;
    private EditBox squad;
    private String message = "Выберите мод, существо и постоянный отряд.";
    private LivingEntity preview;
    private String compatibility = "Выберите существо для проверки совместимости.";
    private List<String> combatCapabilities = List.of();
    private List<String> capabilityLines = List.of();
    private static final Map<String, MobCompatibilityPacket> SERVER_COMPATIBILITY = new ConcurrentHashMap<>();
    private String requestedCompatibility = "";
    private final Consumer<String> productionTypeConsumer;
    private final Screen returnScreen;

    public MobCatalogScreen() { this(null,null); }
    private MobCatalogScreen(Consumer<String> consumer, Screen returnScreen) {
        super(Component.literal("Каталог существ установленных модов"));
        this.productionTypeConsumer=consumer;
        this.returnScreen=returnScreen;
        initializeRegistry();
    }

    public static void acceptCompatibility(MobCompatibilityPacket packet) {
        if (packet == null || packet.entityType().isBlank()) return;
        SERVER_COMPATIBILITY.put(packet.entityType(), packet);
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.screen instanceof MobCatalogScreen screen
                && screen.filtered.size() > screen.selected
                && screen.filtered.get(screen.selected).id().toString().equals(packet.entityType())) {
            screen.applyCompatibility(packet);
        }
    }
    private void applyCompatibility(MobCompatibilityPacket packet) {
        compatibility = "Серверная проверка завершена";
        capabilityLines = List.of("Движение: " + packet.movement(), "Ближний бой: " + packet.melee(),
                "Дальний бой: " + packet.ranged(),
                "Особые/цели: " + packet.special() + " · " + packet.targetControl());
        combatCapabilities = packet.adapters();
        requestedCompatibility = packet.entityType();
    }
    private static final String[] PROFILES = { "balanced", "aggressive", "defensive", "passive" };
    private static final String[] ROLES = {
            "general", "infantry", "archer", "heavy_infantry", "cavalry", "scout", "support", "siege"
    };

    private void initializeRegistry() {
        for (var type : ForgeRegistries.ENTITY_TYPES.getValues()) {
            ResourceLocation id = ForgeRegistries.ENTITY_TYPES.getKey(type);
            if (id == null || id.getPath().equals("player")) continue;
            // Registry metadata is safe to enumerate before a world exists. Do not
            // instantiate every mod entity here: constructors may require a live level
            // or perform mod-specific initialization with side effects.
            all.add(new Entry(id, id.getNamespace(), id.toString()));
        }
        all.sort(Comparator.comparing(Entry::modId).thenComparing(Entry::name));
        mods.add("Все моды");
        TreeSet<String> namespaces = new TreeSet<>();
        for (Entry entry : all) namespaces.add(entry.modId());
        mods.addAll(namespaces);
        rebuild();
    }

    public static void openForProduction(Screen parent, Consumer<String> consumer) {
        Minecraft.getInstance().setScreen(new MobCatalogScreen(consumer,parent));
    }

    public static void open(String payload) {
        Minecraft.getInstance().setScreen(new MobCatalogScreen());
    }

    private void rebuild() {
        String query = search == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        String mod = mods.isEmpty() ? "Все моды" : mods.get(Math.min(selectedMod, mods.size() - 1));
        filtered.clear();
        for (Entry entry : all) {
            if (!mod.equals("Все моды") && !entry.modId().equals(mod)) continue;
            if (!query.isEmpty() && !entry.name().toLowerCase(Locale.ROOT).contains(query)
                    && !entry.modId().toLowerCase(Locale.ROOT).contains(query)) continue;
            if (entityFilter != 0 && classifyEntity(entry) != entityFilter) continue;
            filtered.add(entry);
        }
        selected = filtered.isEmpty() ? 0 : Math.min(selected, filtered.size() - 1);
        refreshPreview();
    }

    private int classifyEntity(Entry entry) {
        String key=entry.id().toString();
        Integer cached=entityKinds.get(key);
        if(cached!=null) return cached;
        var level=Minecraft.getInstance().level;
        if(level==null) return -1;
        var type=ForgeRegistries.ENTITY_TYPES.getValue(entry.id());
        if(type==null) { entityKinds.put(key,-1); return -1; }
        int kind=-1;
        Entity probe=null;
        try {
            probe=type.create(level);
            if(probe instanceof Mob) kind=1;
            else if(probe instanceof LivingEntity) kind=2;
            else if(probe!=null) kind=3;
        } catch(RuntimeException ignored) {
            kind=-1;
        } finally {
            if(probe!=null) probe.discard();
        }
        entityKinds.put(key,kind);
        return kind;
    }

    private String entityFilterLabel() {
        return switch(entityFilter) {
            case 1 -> "Тип: Mob";
            case 2 -> "Тип: Living";
            case 3 -> "Тип: прочие";
            default -> "Тип: все";
        };
    }

    private void refreshPreview() {
        if (preview != null) preview.discard();
        preview = null;
        combatCapabilities = List.of();
        capabilityLines = List.of();
        requestedCompatibility = "";
        if (filtered.isEmpty()) { compatibility = "Нет выбранного существа."; return; }
        if (Minecraft.getInstance().level == null) {
            compatibility = "Предпросмотр доступен после входа в мир; реестр найден.";
            return;
        }
        var type = ForgeRegistries.ENTITY_TYPES.getValue(filtered.get(selected).id());
        if (type == null) return;
        try {
            Entity entity = type.create(Minecraft.getInstance().level);
            if (entity instanceof Mob mob) {
                preview = mob;
                // Combat adapters are registered on the logical server. The client-side
                // catalogue must not inspect its own static registry and report a false
                // "unsupported" result when an adapter exists only on the server.
                combatCapabilities = List.of();
                MobCompatibilityPacket cached = SERVER_COMPATIBILITY.get(filtered.get(selected).id().toString());
                if (cached != null) applyCompatibility(cached);
                else {
                    compatibility = "Mob обнаружен. Запрашиваем серверную совместимость…";
                    capabilityLines = List.of("Сервер определяет навигацию и атаки…");
                    requestCompatibility(filtered.get(selected).id().toString());
                }
            } else if (entity instanceof LivingEntity living) {
                compatibility = "Не поддерживается: LivingEntity без Mob-навигации и GoalSelector.";
                living.discard();
            } else if (entity != null) {
                compatibility = "Не поддерживается: сущность не является живым Mob.";
                entity.discard();
            } else {
                compatibility = "Не удалось создать предпросмотр EntityType.";
            }
        } catch (RuntimeException previewFailure) {
            // A broken optional renderer/entity constructor must not close the catalog.
            preview = null;
            compatibility = "Предпросмотр/совместимость не определены: "
                    + previewFailure.getClass().getSimpleName();
        }
    }

    private void requestCompatibility(String entityType) {
        if (entityType == null || entityType.isBlank() || entityType.equals(requestedCompatibility)) return;
        requestedCompatibility = entityType;
        TroopsMod.NET.sendToServer(new MobCompatibilityRequestPacket(entityType));
    }

    @Override protected void init() {
        int x = width / 2 - 220, y = height / 2 - 128;
        search = new EditBox(font, x + 10, y + 30, 196, 18, Component.literal("Поиск"));
        search.setHint(Component.literal("Название или mod id"));
        search.setResponder(value -> { selected = 0; scroll = 0; rebuild(); });
        addRenderableWidget(search);
        squad = new EditBox(font, x + 236, y + 176, 118, 18, Component.literal("ID отряда"));
        squad.setMaxLength(48);
        squad.setHint(Component.literal("ID отряда"));
        addRenderableWidget(squad);
        addRenderableWidget(Button.builder(Component.literal("Мод ◀"), b -> {
            selectedMod = Math.floorMod(selectedMod - 1, mods.size()); selected = 0; scroll = 0; rebuild();
        }).bounds(x + 10, y + 54, 94, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Мод ▶"), b -> {
            selectedMod = Math.floorMod(selectedMod + 1, mods.size()); selected = 0; scroll = 0; rebuild();
        }).bounds(x + 112, y + 54, 94, 18).build());
        addRenderableWidget(Button.builder(Component.literal(entityFilterLabel()), b -> {
            entityFilter = (entityFilter + 1) % 4;
            selected = 0; scroll = 0; rebuild();
            b.setMessage(Component.literal(entityFilterLabel()));
        }).bounds(x + 214, y + 54, 216, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Профиль: " + PROFILES[profileIndex]), b -> {
            profileIndex = (profileIndex + 1) % PROFILES.length;
            b.setMessage(Component.literal("Профиль: " + PROFILES[profileIndex]));
        }).bounds(x + 236, y + 122, 118, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Роль: " + ROLES[roleIndex]), b -> {
            roleIndex = (roleIndex + 1) % ROLES.length; b.setMessage(Component.literal("Роль: " + ROLES[roleIndex]));
        }).bounds(x + 236, y + 148, 118, 20).build());
        if(productionTypeConsumer==null){
            addRenderableWidget(Button.builder(Component.literal("ПРОФИЛЬ ТИПА"),
                    b->openSelectedInEditor()).bounds(x+10,y+244,138,24).build());
            addRenderableWidget(Button.builder(Component.literal("МОБ ПОД ПРИЦЕЛОМ"),
                    b->editLookedAtMob()).bounds(x+154,y+244,138,24).build());
            addRenderableWidget(Button.builder(Component.literal("СОЗДАТЬ"),
                    b->create()).bounds(x+298,y+244,132,24).build());
        }else{
            addRenderableWidget(Button.builder(Component.literal("ВЫБРАТЬ ЭТОТ MOB"),
                    b -> selectForProduction()).bounds(x + 236, y + 244, 118, 24).build());
        }
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), b -> onClose())
                .bounds(x + 10, y + 278, 344, 18).build());
    }

    private void openSelectedInEditor() {
        if (filtered.isEmpty() || !(preview instanceof Mob)) {
            message = "Выберите Mob из любого установленного мода.";
            return;
        }
        String entityType = filtered.get(selected).id().toString();
        if (preview != null) preview.discard();
        preview = null;
        EntityProductEditorScreen.openForMobType(this, entityType);
    }

    private void editLookedAtMob(){
        Minecraft minecraft=Minecraft.getInstance();
        if(!(minecraft.hitResult instanceof EntityHitResult hit) || !(hit.getEntity() instanceof Mob mob)){
            message="Наведитесь на живого моба в мире, затем нажмите ещё раз.";return;
        }
        if(minecraft.player==null || minecraft.player.distanceToSqr(mob)>144.0D){
            message="Моб должен находиться в пределах 12 блоков.";return;
        }
        if(preview!=null)preview.discard();
        preview=null;
        TroopsMod.NET.sendToServer(new MobEditorRequestPacket(mob.getUUID().toString()));
        message="Запрошена серверная карточка моба "+mob.getUUID().toString().substring(0,8);
    }

    private void selectForProduction() {
        if (productionTypeConsumer == null || filtered.isEmpty() || !(preview instanceof Mob)) {
            message = "Выберите поддерживаемый Mob из реестра Forge.";
            return;
        }
        String id=filtered.get(selected).id().toString();
        Screen back=returnScreen;
        Consumer<String> callback=productionTypeConsumer;
        if (preview != null) preview.discard();
        preview=null;
        Minecraft.getInstance().setScreen(back);
        callback.accept(id);
    }

    private void create() {
        if (filtered.isEmpty()) { message = "В выбранном моде нет доступных Mob-сущностей."; return; }
        if (!(preview instanceof Mob)) {
            message = compatibility + " Создание отключено для несовместимой сущности.";
            return;
        }
        String squadId = squad.getValue().trim();
        Entry entry = filtered.get(selected);
        String rawName = entry.id().getPath().replace('_', ' ');
        String safeName = "\"" + rawName.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        // Both authoring screens must enter through the same canonical Character factory.
        ClientViews.command("wfpeople createentity " + safeName + " none m none none 25 creative_spawn "
                + entry.id() + " " + (squadId.isBlank() ? "none" : squadId) + " "
                + ROLES[roleIndex] + " " + PROFILES[profileIndex] + " 5,5,5,5,5 none");
        message = "Создание через каноническую фабрику Character: " + entry.id()
                + (squadId.isBlank() ? " · одиночный участник" : " · отряд " + squadId);
    }

    @Override public void tick() { super.tick(); if (preview != null && !preview.isAlive()) refreshPreview(); }
    @Override public boolean isPauseScreen() { return false; }

    @Override public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        int x = width / 2 - 220, y = height / 2 - 128;
        g.fill(x, y, x + 440, y + 300, 0xEE101821);
        g.fill(x, y, x + 440, y + 2, 0xFFD4AD68);
        g.drawString(font, "КАТАЛОГ МОБОВ · ВСЕ УСТАНОВЛЕННЫЕ МОДЫ", x + 10, y + 10, 0xFFF1D9A4);
        String mod = mods.isEmpty() ? "Нет модов" : mods.get(Math.min(selectedMod, mods.size() - 1));
        g.drawString(font, mod + " · " + filtered.size() + " типов · " + entityFilterLabel(), x + 10, y + 78, 0xFFB9C7D8);
        int listY = y + 98;
        for (int i = scroll; i < Math.min(filtered.size(), scroll + 8); i++) {
            Entry entry = filtered.get(i);
            int rowY = listY + (i - scroll) * 16;
            if (i == selected) g.fill(x + 8, rowY - 2, x + 210, rowY + 13, 0xFF35485A);
            g.drawString(font, entry.name(), x + 12, rowY, i == selected ? 0xFFFFE2A6 : 0xFFD0D8E0);
        }
        g.fill(x + 220, y + 28, x + 430, y + 140, 0xFF080D14);
        g.renderOutline(x + 220, y + 28, 210, 112, 0xFF5A6B7C);
        if (preview != null) {
            InventoryScreen.renderEntityInInventoryFollowsMouse(g, x + 325, y + 136, 54,
                    (float)(mx - (x + 325)), (float)(my - (y + 86)), preview);
        } else g.drawCenteredString(font, "Нет предпросмотра", x + 325, y + 80, 0xFF8998A8);
        if (!filtered.isEmpty()) {
            Entry entry = filtered.get(selected);
            g.drawString(font, entry.id().toString(), x + 220, y + 144, 0xFFE4D6B8);
            g.drawString(font, compatibility, x + 220, y + 160, 0xFFB9C7D8);
            for (int i = 0; i < Math.min(4, capabilityLines.size()); i++)
                g.drawString(font, font.plainSubstrByWidth(capabilityLines.get(i), 208),
                        x + 220, y + 172 + i * 10, 0xFF8998A8);
            MobCompatibilityPacket stats = SERVER_COMPATIBILITY.get(entry.id().toString());
            if (stats != null) {
                String combat = "HP " + stat(stats.maxHealth()) + " · урон " + stat(stats.attackDamage())
                        + " · броня " + stat(stats.armor());
                String mobility = "Скорость " + stat(stats.movementSpeed())
                        + " · атака " + stat(stats.attackSpeed());
                g.drawString(font, font.plainSubstrByWidth(combat, 208), x + 220, y + 214, 0xFFFFD58B);
                g.drawString(font, font.plainSubstrByWidth(mobility, 208), x + 220, y + 225, 0xFFB9C7D8);
            }
            for (int i = 0; i < Math.min(1, combatCapabilities.size()); i++)
                g.drawString(font, font.plainSubstrByWidth("Адаптер: " + combatCapabilities.get(i), 200),
                        x + 10, y + 236 + i * 10, 0xFF9ED7B0);
        }
        g.drawString(font, message, x + 10, y + 218, 0xFFE4D6B8);
        super.render(g, mx, my, partialTick);
    }

    private static String stat(double value) {
        return Double.isFinite(value) ? String.format(Locale.ROOT, "%.2f", value) : "—";
    }

    @Override public boolean mouseClicked(double mx, double my, int button) {
        int x = width / 2 - 220, y = height / 2 - 128;
        if (button == 0 && mx >= x + 8 && mx <= x + 212 && my >= y + 96 && my < y + 224) {
            int row = (int)((my - (y + 96)) / 16);
            int index = scroll + row;
            if (index >= 0 && index < filtered.size()) { selected = index; refreshPreview(); return true; }
        }
        if (button == 0 && mx >= x + 8 && mx <= x + 212 && my >= y + 224) {
            scroll = Math.min(Math.max(0, filtered.size() - 8), scroll + 1); return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override public boolean mouseScrolled(double x, double y, double delta) {
        scroll = Math.max(0, Math.min(Math.max(0, filtered.size() - 8), scroll + (delta < 0 ? 1 : -1)));
        return true;
    }

    @Override public void onClose() {
        if (preview != null) preview.discard();
        super.onClose();
        if (returnScreen != null) Minecraft.getInstance().setScreen(returnScreen);
    }
}
