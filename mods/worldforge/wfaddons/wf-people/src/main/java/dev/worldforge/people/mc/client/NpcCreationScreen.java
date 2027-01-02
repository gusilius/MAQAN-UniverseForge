package dev.worldforge.people.mc.client;

import dev.worldforge.mod.client.ClientViews;
import dev.worldforge.people.mc.PeopleMod;
import dev.worldforge.people.mc.CharacterProfileNet;
import dev.worldforge.people.mc.client.NpcTemplateClientCache;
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
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.List;

/** Canonical NPC authoring screen with a full-body, mouse-orbit GLB preview. */
public final class NpcCreationScreen extends Screen {
    private final java.util.UUID editingEntityUuid;
    private boolean editingProfileLoaded;
    private final List<String> profiles = new ArrayList<>();
    private final List<String> professions = new ArrayList<>();
    private final List<ResourceLocation> installedMobTypes = new ArrayList<>();
    private int mobTypeIndex = -1;
    private LivingEntity mobPreview;
    /** Exact registered source type; retained even when its mod/renderer is unavailable locally. */
    private String selectedEntityTypeId = "";
    /** True when the selected/edited NPC must keep its original EntityType renderer. */
    private boolean nativeModelSelected;
    private int profileIndex, professionIndex;
    private EditBox name;
    private EditBox squadId;
    private EditBox attributes;
    private EditBox abilities;
    private EditBox skills;
    private EditBox equipment;
    private EditBox combatStats;
    private EditBox animationMapping;
    private EditBox culture;
    private EditBox traits;
    private EditBox age;
    private EditBox templateId;
    private EditBox entitySearch;
    private String entityNamespace = "all";
    private int selectedTemplateIndex = -1;
    private String pendingTemplateId = "";
    private String appliedTemplateId = "";
    private int roleIndex, behaviorProfileIndex;
    private static final String[] NPC_ROLES = {"general", "infantry", "archer", "heavy_infantry", "cavalry", "scout", "support", "siege"};
    private static final String[] BEHAVIOR_PROFILES = {"balanced", "aggressive", "defensive", "passive"};
    private float yaw = 0.0F, zoom = 1.0F;
    private boolean dragging;
    private float previewSeconds;
    private double lastMouseX;
    private String message = "Выберите модель и настройте внешний вид.";
    private final java.util.Set<String> hiddenBodyNodes = new java.util.LinkedHashSet<>();
    private int bodyPartCursor;
    private float[] previewMorphWeights = new float[0];
    private int morphTargetCursor;

    public NpcCreationScreen() { this(null); }

    private NpcCreationScreen(java.util.UUID editingEntityUuid) {
        super(Component.literal(editingEntityUuid == null ? "Конструктор NPC" : "Настройка профиля NPC"));
        this.editingEntityUuid = editingEntityUuid;
        profiles.addAll(NpcModelCatalog.decodedSnapshot().keySet().stream().sorted().toList());
        GeckoLibModelProviderRegistry.visualProfiles().stream()
                .map(profile -> profile.id().toString())
                .filter(id -> !profiles.contains(id))
                .forEach(profiles::add);
        professions.add("none");
        PeopleMod.PROFESSIONS.all().stream().map(p -> p.id).sorted().forEach(professions::add);
        ForgeRegistries.ENTITY_TYPES.getValues().stream()
                .filter(type -> ForgeRegistries.ENTITY_TYPES.getKey(type) != null)
                .filter(type -> net.minecraft.world.entity.Mob.class.isAssignableFrom(type.getBaseClass()))
                .map(type -> ForgeRegistries.ENTITY_TYPES.getKey(type))
                .sorted().forEach(installedMobTypes::add);
    }

    public static void open(String payload) {
        Minecraft.getInstance().setScreen(new NpcCreationScreen());
    }

    public static void openEditor(java.util.UUID entityUuid) {
        Minecraft.getInstance().setScreen(new NpcCreationScreen(entityUuid));
    }

    private String profile() {
        if (nativeModelSelected || mobTypeIndex >= 0 || !selectedEntityTypeId.isBlank()) return "";
        return profiles.isEmpty() ? "" : profiles.get(Math.floorMod(profileIndex, profiles.size()));
    }

    void selectVisualProfile(String id) {
        if (id == null) return;
        int index = profiles.indexOf(id);
        if (index < 0) {
            message = "Визуальная модель больше не зарегистрирована: " + id;
            return;
        }
        profileIndex = index;
        nativeModelSelected = false;
        mobTypeIndex = -1;
        selectedEntityTypeId = "";
        clearMobPreview();
        applyProviderAnimationDefaults(id);
        resetMorphPreview(id);
        hiddenBodyNodes.clear(); bodyPartCursor = 0;
        message = "Выбран визуальный профиль " + id + ".";
    }

    private void applyProviderAnimationDefaults(String rawId) {
        if (animationMapping == null || !animationMapping.getValue().isBlank()) return;
        ResourceLocation id = ResourceLocation.tryParse(rawId);
        if (id == null) return;
        for (GeckoLibModelProvider provider : GeckoLibModelProviderRegistry.matching(id)) {
            try {
                var defaults = provider.defaultAnimationMappings(id);
                if (defaults != null && !defaults.isEmpty()) {
                    animationMapping.setValue(NpcAnimationMapping.serialize(defaults));
                    return;
                }
            } catch (RuntimeException | LinkageError failure) {
                message = "Не удалось получить стандартные анимации provider: " + provider.id();
            }
        }
    }

    void selectEntityType(ResourceLocation id) {
        if (id == null || !installedMobTypes.contains(id)) return;
        mobTypeIndex = installedMobTypes.indexOf(id);
        selectedEntityTypeId = id.toString();
        nativeModelSelected = true;
        if (createMobPreview(id)) message = "Выбрана сущность " + id + " · штатная модель и renderer мода.";
    }

    /** Creates only a detached preview; it never inserts a test entity into the live world. */
    private boolean createMobPreview(ResourceLocation id) {
        clearMobPreview();
        if (id == null) return false;
        var level = Minecraft.getInstance().level;
        if (level == null) {
            message = "Модель " + id + " выбрана; предпросмотр появится после входа в мир.";
            return false;
        }
        var type = ForgeRegistries.ENTITY_TYPES.getValue(id);
        if (type == null || !Mob.class.isAssignableFrom(type.getBaseClass())) {
            message = "Сущность " + id + " больше не зарегистрирована как управляемый Mob.";
            return false;
        }
        try {
            Entity created = type.create(level);
            if (created instanceof Mob mob) {
                mobPreview = mob;
                return true;
            }
            if (created != null) created.discard();
            message = "Мод не создал Mob для предпросмотра: " + id;
        } catch (RuntimeException | LinkageError failure) {
            message = "Renderer/конструктор сущности недоступен для предпросмотра: " + id
                    + " (" + failure.getClass().getSimpleName() + ")";
        }
        return false;
    }

    private void clearMobPreview() {
        if (mobPreview != null) mobPreview.discard();
        mobPreview = null;
    }

    private String profession() {
        return professions.isEmpty() ? "none" : professions.get(Math.floorMod(professionIndex, professions.size()));
    }

    @Override
    protected void init() {
        CharacterProfileNet.requestNpcTemplates();
        if (editingEntityUuid != null) CharacterProfileNet.request(editingEntityUuid);
        int left = width / 2 - 178;
        int top = Math.max(8, height / 2 - 220);
        name = new EditBox(font, left + 12, top + 34, 190, 20, Component.literal("Имя"));
        name.setMaxLength(64);
        name.setValue(editingEntityUuid == null ? "Новый персонаж" : "Загрузка профиля...");
        addRenderableWidget(name);
        squadId = new EditBox(font, left + 12, top + 150, 190, 18, Component.literal("Отряд"));
        squadId.setMaxLength(48);
        squadId.setHint(Component.literal("ID отряда (необязательно)"));
        addRenderableWidget(squadId);
        addRenderableWidget(Button.builder(Component.literal("◀"), b -> {
            if (!profiles.isEmpty()) { nativeModelSelected = false; mobTypeIndex = -1; selectedEntityTypeId = ""; clearMobPreview(); profileIndex = Math.floorMod(profileIndex - 1, profiles.size()); }
        }).bounds(left + 12, top + 66, 24, 20).build());
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> {
            if (!profiles.isEmpty()) { nativeModelSelected = false; mobTypeIndex = -1; selectedEntityTypeId = ""; clearMobPreview(); profileIndex = Math.floorMod(profileIndex + 1, profiles.size()); }
        }).bounds(left + 178, top + 66, 24, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Профессия ◀"), b -> {
            professionIndex = Math.floorMod(professionIndex - 1, professions.size());
        }).bounds(left + 12, top + 96, 92, 20).build());
        addRenderableWidget(Button.builder(Component.literal("▶"), b -> {
            professionIndex = Math.floorMod(professionIndex + 1, professions.size());
        }).bounds(left + 108, top + 96, 24, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Мобы модов ◀"), b -> {
            cycleMob(-1);
        }).bounds(left + 12, top + 122, 92, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Мобы модов ▶"), b -> {
            cycleMob(1);
        }).bounds(left + 108, top + 122, 94, 20).build());
        addRenderableWidget(Button.builder(Component.literal("КАТАЛОГ"), b ->
                Minecraft.getInstance().setScreen(new NpcEntityCatalogScreen(this)))
                .bounds(left + 208, top + 122, 136, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Сброс модели"), b -> {
            cycleMob(0);
        }).bounds(left + 138, top + 66, 94, 20).build());
        addRenderableWidget(Button.builder(Component.literal("ВНЕШНОСТЬ · КАТАЛОГ"), b ->
                Minecraft.getInstance().setScreen(new NpcVisualCatalogScreen(this)))
                .bounds(left + 208, top + 66, 136, 20).build());
        addRenderableWidget(Button.builder(Component.literal("Пол: мужской"), b -> {
            message = message.startsWith("Пол: мужской") ? "Пол: женский" : "Пол: мужской";
            rebuildWidgets();
        }).bounds(left + 138, top + 96, 94, 20).build());
        addRenderableWidget(Button.builder(Component.literal("−"), b -> zoom = Math.max(0.45F, zoom - 0.15F))
                .bounds(left + 250, top + 182, 24, 18).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> zoom = Math.min(3.0F, zoom + 0.15F))
                .bounds(left + 278, top + 182, 24, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Роль: " + NPC_ROLES[roleIndex]), b -> {
            roleIndex = (roleIndex + 1) % NPC_ROLES.length;
            b.setMessage(Component.literal("Роль: " + NPC_ROLES[roleIndex]));
        }).bounds(left + 224, top + 144, 120, 18).build());
        addRenderableWidget(Button.builder(Component.literal("AI: " + BEHAVIOR_PROFILES[behaviorProfileIndex]), b -> {
            behaviorProfileIndex = (behaviorProfileIndex + 1) % BEHAVIOR_PROFILES.length;
            b.setMessage(Component.literal("AI: " + BEHAVIOR_PROFILES[behaviorProfileIndex]));
        }).bounds(left + 224, top + 166, 120, 18).build());
        entitySearch = new EditBox(font, left + 12, top + 194, 190, 18, Component.literal("Поиск мобов"));
        entitySearch.setMaxLength(96);
        entitySearch.setHint(Component.literal("Поиск ID / namespace / mob"));
        addRenderableWidget(entitySearch);
        addRenderableWidget(Button.builder(Component.literal("Мод: " + entityNamespace), b -> {
            List<String> namespaces = installedMobTypes.stream().map(ResourceLocation::getNamespace).distinct().sorted().toList();
            int current = namespaces.indexOf(entityNamespace);
            entityNamespace = entityNamespace.equals("all") ? (namespaces.isEmpty() ? "all" : namespaces.get(0))
                    : current >= namespaces.size() - 1 ? "all" : namespaces.get(current + 1);
            mobTypeIndex = -1;
            nativeModelSelected = false;
            selectedEntityTypeId = "";
            clearMobPreview();
            b.setMessage(Component.literal("Мод: " + entityNamespace));
        }).bounds(left + 208, top + 194, 136, 18).build());
        culture = new EditBox(font, left + 12, top + 216, 88, 18, Component.literal("Культура"));
        culture.setMaxLength(48); culture.setValue("none"); culture.setHint(Component.literal("culture_id")); addRenderableWidget(culture);
        traits = new EditBox(font, left + 106, top + 216, 142, 18, Component.literal("Черты"));
        traits.setMaxLength(2048); traits.setValue("none"); traits.setHint(Component.literal("trait1,trait2")); addRenderableWidget(traits);
        age = new EditBox(font, left + 254, top + 216, 50, 18, Component.literal("Возраст"));
        age.setMaxLength(3); age.setValue("25"); age.setHint(Component.literal("лет")); addRenderableWidget(age);
        attributes = new EditBox(font, left + 12, top + 250, 190, 18, Component.literal("Характеристики"));
        attributes.setMaxLength(32);
        attributes.setValue("5,5,5,5,5");
        attributes.setHint(Component.literal("Дипл., воен., интр., упр., знания"));
        addRenderableWidget(attributes);
        abilities = new EditBox(font, left + 12, top + 274, 190, 18, Component.literal("Способности"));
        abilities.setMaxLength(256);
        abilities.setHint(Component.literal("ID способностей через запятую"));
        addRenderableWidget(abilities);
        addRenderableWidget(Button.builder(Component.literal("Каталог способностей…"), b ->
                Minecraft.getInstance().setScreen(new NpcAbilityCatalogScreen(this, this::addCatalogAbility)))
                .bounds(left + 208, top + 274, 136, 18).build());
        skills = new EditBox(font, left + 12, top + 298, 250, 18, Component.literal("Навыки"));
        skills.setMaxLength(1024);
        skills.setHint(Component.literal("swordsmanship:10,archery:5"));
        addRenderableWidget(skills);
        addRenderableWidget(Button.builder(Component.literal("+ Навык"), b -> addCatalogSkill())
                .bounds(left + 266, top + 322, 78, 18).build());
        equipment = new EditBox(font, left + 12, top + 322, 250, 18, Component.literal("Экипировка"));
        equipment.setMaxLength(1024);
        equipment.setHint(Component.literal("head=minecraft:iron_helmet,mainhand=minecraft:iron_sword"));
        addRenderableWidget(equipment);
        addRenderableWidget(Button.builder(Component.literal("+ Предмет"), b -> addCatalogEquipment())
                .bounds(left + 266, top + 298, 78, 18).build());
        combatStats = new EditBox(font, left + 12, top + 340, 250, 18, Component.literal("Боевые характеристики"));
        combatStats.setMaxLength(512);
        combatStats.setHint(Component.literal("max_health:40,attack_damage:8,armor:6,attack_speed:1.2,mana_max:50"));
        addRenderableWidget(combatStats);
        animationMapping = new EditBox(font, left + 12, top + 364, 332, 18, Component.literal("Привязка анимаций"));
        animationMapping.setMaxLength(512);
        animationMapping.setHint(Component.literal("idle=Idle@0.85@loop,attack=Slash@1.2@once"));
        addRenderableWidget(animationMapping);
        templateId = new EditBox(font, left + 12, top + 386, 150, 18, Component.literal("ID шаблона"));
        templateId.setMaxLength(64);
        templateId.setHint(Component.literal("my_guard"));
        addRenderableWidget(templateId);
        addRenderableWidget(Button.builder(Component.literal(editingEntityUuid == null ? "СОЗДАТЬ NPC" : "СОХРАНИТЬ ИЗМЕНЕНИЯ"),
                        b -> { if (editingEntityUuid == null) create(); else saveExistingNpc(); })
                .bounds(left + 224, top + 250, 120, 22).build());
        addRenderableWidget(Button.builder(Component.literal("ШАБЛОН: " + (templateId.getValue().isBlank() ? "выбрать" : templateId.getValue())),
                b -> cycleSavedTemplate())
                .bounds(left + 170, top + 386, 174, 18).build());
        addRenderableWidget(Button.builder(Component.literal("ЧАСТИ ТЕЛА · СЛЕДУЮЩАЯ"), b -> cycleBodyPart())
                .bounds(left + 12, top + 386, 150, 18).build());
        addRenderableWidget(Button.builder(Component.literal("СОХРАНИТЬ ШАБЛОН"), b -> saveTemplate())
                .bounds(left + 12, top + 408, 150, 18).build());
        addRenderableWidget(Button.builder(Component.literal("МОРФ ◀"), b -> cycleMorphTarget(-1))
                .bounds(left + 170, top + 408, 54, 18).build());
        addRenderableWidget(Button.builder(Component.literal("МОРФ ▶"), b -> cycleMorphTarget(1))
                .bounds(left + 226, top + 408, 54, 18).build());
        addRenderableWidget(Button.builder(Component.literal("−"), b -> adjustMorph(-0.1F))
                .bounds(left + 282, top + 408, 26, 18).build());
        addRenderableWidget(Button.builder(Component.literal("+"), b -> adjustMorph(0.1F))
                .bounds(left + 310, top + 408, 26, 18).build());
        addRenderableWidget(Button.builder(Component.literal("Закрыть"), b -> onClose())
                .bounds(left + 224, top + 408, 120, 18).build());
    }


    private void resetMorphPreview(String id) {
        GlbModelLoader.Model model = NpcModelCatalog.decoded(id).orElse(null);
        int count = 0;
        if (model != null) for (GlbModelLoader.Mesh mesh : model.meshes())
            count = Math.max(count, mesh.weights().length);
        previewMorphWeights = new float[count];
        if (model != null && count > 0 && !model.meshes().isEmpty()) {
            float[] defaults = model.meshes().get(0).weights();
            System.arraycopy(defaults, 0, previewMorphWeights, 0, Math.min(defaults.length, count));
        }
        morphTargetCursor = 0;
    }

    private void cycleMorphTarget(int direction) {
        if (previewMorphWeights.length == 0) { resetMorphPreview(profile()); }
        if (previewMorphWeights.length == 0) { message = "У модели нет morph targets."; return; }
        morphTargetCursor = Math.floorMod(morphTargetCursor + direction, previewMorphWeights.length);
        message = "Morph target " + (morphTargetCursor + 1) + "/" + previewMorphWeights.length
                + " · вес " + String.format(java.util.Locale.ROOT, "%.2f", previewMorphWeights[morphTargetCursor]);
    }

    private String serializeMorphPreview() {
        StringBuilder value = new StringBuilder();
        for (int i = 0; i < previewMorphWeights.length; i++) {
            float weight = previewMorphWeights[i];
            if (!Float.isFinite(weight) || Math.abs(weight) < 0.0001F) continue;
            if (!value.isEmpty()) value.append(',');
            value.append(i).append(':').append(Float.toString(weight));
        }
        return value.isEmpty() ? "none" : value.toString();
    }

    private void restoreMorphPreview(String raw) {
        resetMorphPreview(profile());
        if (raw == null || raw.isBlank() || raw.equalsIgnoreCase("none")) return;
        for (String entry : raw.split(",", -1)) {
            String[] pair = entry.trim().split(":", -1);
            if (pair.length != 2) continue;
            try {
                int index = Integer.parseInt(pair[0].trim());
                float weight = Float.parseFloat(pair[1].trim());
                if (index >= 0 && index < previewMorphWeights.length && Float.isFinite(weight))
                    previewMorphWeights[index] = Math.max(-1.0F, Math.min(1.0F, weight));
            } catch (NumberFormatException ignored) { }
        }
    }

    private void adjustMorph(float delta) {
        if (previewMorphWeights.length == 0) { resetMorphPreview(profile()); }
        if (previewMorphWeights.length == 0) { message = "У модели нет morph targets."; return; }
        previewMorphWeights[morphTargetCursor] = Math.max(-1.0F,
                Math.min(1.0F, previewMorphWeights[morphTargetCursor] + delta));
        message = "Morph " + (morphTargetCursor + 1) + " = "
                + String.format(java.util.Locale.ROOT, "%.2f", previewMorphWeights[morphTargetCursor]);
    }

    private void cycleBodyPart() {
        String id = profile();
        java.util.List<NpcModelCatalog.BodyPart> parts = NpcModelCatalog.bodyParts(id).values().stream()
                .sorted(java.util.Comparator.comparing(NpcModelCatalog.BodyPart::section).thenComparing(NpcModelCatalog.BodyPart::slot)).toList();
        if (parts.isEmpty()) { message = "У этой GLB-модели нет body_parts в model.json."; return; }
        NpcModelCatalog.BodyPart part = parts.get(Math.floorMod(bodyPartCursor++, parts.size()));
        if (part.sourceModel() != null) {
            String componentId = NpcModelCatalog.findDecodedProfileByModel(part.sourceModel()).orElse(null);
            if (componentId != null) {
                java.util.List<String> rigIssues = GlbPreviewRenderer.skinRigDiagnostics(id, componentId);
                if (!rigIssues.isEmpty()) {
                    message = "Несовместимый скелет " + part.slot() + ": " + rigIssues.get(0);
                    return;
                }
            }
        }
        String nodeKey = part.node().toLowerCase(java.util.Locale.ROOT);
        boolean willHide = !hiddenBodyNodes.contains(nodeKey);
        java.util.Map<String, String> proposed = new java.util.LinkedHashMap<>();
        for (NpcModelCatalog.BodyPart candidate : parts) {
            String candidateNode = candidate.node().toLowerCase(java.util.Locale.ROOT);
            boolean hidden = hiddenBodyNodes.contains(candidateNode);
            if (candidate == part) hidden = willHide;
            if (!hidden) proposed.put(candidate.slot(), candidate.node());
        }
        java.util.List<String> diagnostics = NpcModelCatalog.validateBodyComposition(id, proposed);
        if (!diagnostics.isEmpty()) {
            message = "Нельзя изменить " + part.slot() + ": " + diagnostics.get(0);
            return;
        }
        if (willHide) hiddenBodyNodes.add(nodeKey); else hiddenBodyNodes.remove(nodeKey);
        message = "Раздел " + part.section() + " · " + part.slot() + " · " + (willHide ? "скрыта" : "показана");
    }

    private void addCatalogAbility(String abilityId) {
        if (abilityId == null || abilityId.isBlank() || abilities == null) return;
        java.util.Set<String> selected = new java.util.LinkedHashSet<>();
        if (!abilities.getValue().isBlank() && !abilities.getValue().equalsIgnoreCase("none"))
            selected.addAll(java.util.Arrays.stream(abilities.getValue().split(","))
                    .map(String::trim).filter(value -> !value.isBlank()).toList());
        if (selected.contains(abilityId)) {
            message = "Способность уже добавлена: " + abilityId;
            return;
        }
        if (selected.size() >= 64) {
            message = "Достигнут лимит в 64 способности для одного профиля.";
            return;
        }
        selected.add(abilityId);
        abilities.setValue(String.join(",", selected));
        message = "Добавлена способность " + abilityId + " · " + abilitySource(abilityId);
    }

    private static String abilitySource(String id) {
        int separator = id.indexOf(':');
        return separator > 0 ? "мод " + id.substring(0, separator) : "MAQAN";
    }

    private void addCatalogAbility() {
        var catalog = dev.worldforge.people.CharacterAbilityCatalog.snapshot();
        if (catalog.isEmpty()) { message = "Каталог способностей пуст."; return; }
        java.util.Set<String> selected = new java.util.LinkedHashSet<>();
        if (abilities != null && !abilities.getValue().isBlank() && !abilities.getValue().equalsIgnoreCase("none"))
            selected.addAll(java.util.Arrays.stream(abilities.getValue().split(",")).map(String::trim).filter(v -> !v.isBlank()).toList());
        String next = catalog.stream().map(dev.worldforge.people.CharacterAbilityCatalog.Definition::id)
                .filter(id -> !selected.contains(id)).findFirst().orElse(null);
        if (next == null) { message = "Все доступные способности уже добавлены."; return; }
        selected.add(next);
        abilities.setValue(String.join(",", selected));
        message = "Добавлена способность " + next;
    }

    private void addCatalogSkill() {
        var catalog = dev.worldforge.people.CharacterStats.allSkills();
        if (catalog.isEmpty()) { message = "Каталог навыков пуст."; return; }
        java.util.Map<String, Integer> selected = new java.util.LinkedHashMap<>();
        if (skills != null && !skills.getValue().isBlank() && !skills.getValue().equalsIgnoreCase("none")) {
            for (String entry : skills.getValue().split(",")) {
                String[] pair = entry.trim().split(":", 2);
                if (pair.length == 2) try { selected.put(pair[0], Math.max(0, Math.min(20, Integer.parseInt(pair[1])))); }
                catch (NumberFormatException ignored) { }
            }
        }
        String next = catalog.stream().map(dev.worldforge.people.CharacterStats.Skill::id)
                .filter(id -> !selected.containsKey(id)).findFirst().orElse(null);
        if (next == null) { message = "Все доступные навыки уже добавлены."; return; }
        selected.put(next, 10);
        skills.setValue(selected.entrySet().stream().map(e -> e.getKey() + ":" + e.getValue())
                .collect(java.util.stream.Collectors.joining(",")));
        message = "Добавлен навык " + next + " · уровень 10";
    }

    private void addCatalogEquipment() {
        var items = ForgeRegistries.ITEMS.getKeys().stream().filter(id -> !id.getNamespace().equals("air"))
                .sorted().toList();
        if (items.isEmpty()) { message = "Каталог предметов пуст."; return; }
        String current = equipment == null ? "" : equipment.getValue();
        java.util.Map<String, String> slots = new java.util.LinkedHashMap<>();
        if (!current.isBlank() && !current.equalsIgnoreCase("none")) {
            for (String entry : current.split(",")) {
                String[] pair = entry.trim().split("=", 2);
                if (pair.length == 2) slots.put(pair[0], pair[1]);
            }
        }
        String[] order = {"mainhand", "offhand", "head", "chest", "legs", "feet"};
        String slot = java.util.Arrays.stream(order).filter(value -> !slots.containsKey(value)).findFirst().orElse("mainhand");
        String next = items.stream().map(Object::toString).filter(id -> !id.equals("minecraft:air"))
                .filter(id -> !id.equals(slots.get(slot))).findFirst().orElse("minecraft:iron_sword");
        slots.put(slot, next);
        equipment.setValue(slots.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue())
                .collect(java.util.stream.Collectors.joining(",")));
        message = "Для слота " + slot + " выбран " + next + ". Можно вручную заменить ID предмета.";
    }

    private void cycleSavedTemplate() {
        List<String> ids = NpcTemplateClientCache.ids();
        if (ids.isEmpty()) {
            CharacterProfileNet.requestNpcTemplates();
            message = "Запрошен список шаблонов с сервера.";
            return;
        }
        selectedTemplateIndex = Math.floorMod(selectedTemplateIndex + 1, ids.size());
        pendingTemplateId = ids.get(selectedTemplateIndex);
        appliedTemplateId = "";
        if (templateId != null) templateId.setValue(pendingTemplateId);
        CharacterProfileNet.requestNpcTemplate(pendingTemplateId);
        applyCachedTemplate();
    }

    private void applyCachedTemplate() {
        if (pendingTemplateId.isBlank() || pendingTemplateId.equals(appliedTemplateId)) return;
        var data = NpcTemplateClientCache.get(pendingTemplateId);
        if (data.isEmpty()) return;
        String entity = data.getOrDefault("entity_type", "");
        for (int i = 0; i < installedMobTypes.size(); i++) {
            if (!installedMobTypes.get(i).toString().equals(entity)) continue;
            selectEntityType(installedMobTypes.get(i));
            break;
        }
        int professionChoice = professions.indexOf(data.getOrDefault("profession", "none"));
        if (professionChoice >= 0) professionIndex = professionChoice;
        int roleChoice = java.util.Arrays.asList(NPC_ROLES).indexOf(data.getOrDefault("role", "general"));
        if (roleChoice >= 0) roleIndex = roleChoice;
        int behaviorChoice = java.util.Arrays.asList(BEHAVIOR_PROFILES).indexOf(data.getOrDefault("profile", "balanced"));
        if (behaviorChoice >= 0) behaviorProfileIndex = behaviorChoice;
        if (attributes != null) attributes.setValue(data.getOrDefault("attributes", "5,5,5,5,5"));
        if (abilities != null) abilities.setValue(data.getOrDefault("abilities", "none"));
        if (skills != null) skills.setValue(data.getOrDefault("skills", "none"));
        if (equipment != null) equipment.setValue(data.getOrDefault("equipment", "none"));
        if (combatStats != null) combatStats.setValue(data.getOrDefault("combat_stats", ""));
        if (animationMapping != null)
            animationMapping.setValue(String.valueOf(data.getOrDefault("animationMapping", "")));
        appliedTemplateId = pendingTemplateId;
        message = "Загружен шаблон " + pendingTemplateId + ". Параметры применены к редактору.";
    }

    private List<ResourceLocation> visibleMobTypes() {
        String query = entitySearch == null ? "" : entitySearch.getValue().trim().toLowerCase(java.util.Locale.ROOT);
        return installedMobTypes.stream()
                .filter(id -> entityNamespace.equals("all") || id.getNamespace().equals(entityNamespace))
                .filter(id -> query.isBlank() || id.toString().toLowerCase(java.util.Locale.ROOT).contains(query))
                .toList();
    }

    private void cycleMob(int direction) {
        if (direction == 0) {
            nativeModelSelected = false;
            mobTypeIndex = -1;
            selectedEntityTypeId = "";
            clearMobPreview();
            return;
        }
        List<ResourceLocation> visible = visibleMobTypes();
        if (visible.isEmpty()) { mobTypeIndex = -1; message = "По фильтру не найдено Mob-сущностей."; return; }
        int current = mobTypeIndex < 0 ? -1 : visible.indexOf(installedMobTypes.get(mobTypeIndex));
        int next = current < 0 ? (direction > 0 ? 0 : visible.size() - 1)
                : Math.floorMod(current + direction, visible.size());
        selectEntityType(visible.get(next));
    }

    private void applyExistingProfile() {
        if (editingEntityUuid == null || editingProfileLoaded) return;
        var data = ClientProfileCache.get(editingEntityUuid);
        if (data.isEmpty()) return;
        name.setValue(String.valueOf(data.getOrDefault("name", "NPC")));
        String savedEntityType = String.valueOf(data.getOrDefault("entityType", ""));
        ResourceLocation savedEntityId = ResourceLocation.tryParse(savedEntityType);
        if (savedEntityId != null) {
            selectedEntityTypeId = savedEntityId.toString();
            int sourceIndex = installedMobTypes.indexOf(savedEntityId);
            if (sourceIndex >= 0) mobTypeIndex = sourceIndex;
        }
        if (Minecraft.getInstance().level != null) {
            Entity selected = null;
            for (Entity candidate : Minecraft.getInstance().level.entitiesForRendering()) {
                if (editingEntityUuid.equals(candidate.getUUID())) {
                    selected = candidate;
                    break;
                }
            }
            if (selected instanceof Mob living) {
                // Detached clone keeps the source mod's renderer and current equipment.
                Entity preview = living.getType().create(Minecraft.getInstance().level);
                if (preview instanceof Mob clone) {
                    for (net.minecraft.world.entity.EquipmentSlot slot : net.minecraft.world.entity.EquipmentSlot.values())
                        clone.setItemSlot(slot, living.getItemBySlot(slot).copy());
                    mobPreview = clone;
                } else if (preview != null) preview.discard();
            }
        }
        // The snapshot's EntityType is authoritative even when the original mob is outside
        // the client's render distance and therefore absent from entitiesForRendering().
        if (mobPreview == null && savedEntityId != null && installedMobTypes.contains(savedEntityId))
            createMobPreview(savedEntityId);
        String savedVisualProfile = String.valueOf(data.getOrDefault("visualProfile", ""));
        if (!savedVisualProfile.isBlank()) {
            nativeModelSelected = false;
            selectedEntityTypeId = "";
            int visualIndex = profiles.indexOf(savedVisualProfile);
            if (visualIndex >= 0) {
                profileIndex = visualIndex;
                mobTypeIndex = -1;
                if (mobPreview != null) mobPreview.discard();
                mobPreview = null;
                message = "Визуальный профиль восстановлен: " + savedVisualProfile;
            } else {
                message = "Визуальный профиль недоступен (мод или ресурс отсутствует): " + savedVisualProfile;
            }
        } else {
            // The snapshot belongs to an existing Mob; keep its registered renderer/model.
            nativeModelSelected = !selectedEntityTypeId.isBlank();
            if (nativeModelSelected) message = mobPreview != null
                    ? "Исходная модель сохранена: " + selectedEntityTypeId + ". Настройки применяются без замены EntityType."
                    : "Исходная модель сохранена: " + selectedEntityTypeId + ", но локальный preview недоступен.";
        }
        culture.setValue(String.valueOf(data.getOrDefault("culture", "none")));
        Object savedTraits = data.get("traits");
        traits.setValue(savedTraits instanceof List<?> values ? values.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")) : "none");
        age.setValue(String.valueOf(data.getOrDefault("age", 25)));
        String professionId = String.valueOf(data.getOrDefault("profession", "none"));
        int professionChoice = professions.indexOf(professionId);
        if (professionChoice >= 0) professionIndex = professionChoice;
        roleIndex = Math.max(0, java.util.Arrays.asList(NPC_ROLES)
                .indexOf(String.valueOf(data.getOrDefault("role", "general"))));
        behaviorProfileIndex = Math.max(0, java.util.Arrays.asList(BEHAVIOR_PROFILES)
                .indexOf(String.valueOf(data.getOrDefault("behaviorProfile", "balanced"))));
        Object rawAttributes = data.get("attributes");
        if (rawAttributes instanceof java.util.Map<?, ?> values) {
            attributes.setValue(java.util.Arrays.stream(dev.worldforge.people.CharacterStats.ATTRS)
                    .map(key -> { Object raw = values.get(key); return String.valueOf(raw == null ? 5 : raw); })
                    .collect(java.util.stream.Collectors.joining(",")));
        }
        Object rawAbilities = data.get("abilities");
        if (rawAbilities instanceof java.util.List<?> values) {
            abilities.setValue(values.stream().filter(java.util.Map.class::isInstance)
                    .map(java.util.Map.class::cast).map(row -> String.valueOf(row.get("id")))
                    .filter(id -> !id.isBlank()).collect(java.util.stream.Collectors.joining(",")));
        }
        Object rawSkills = data.get("skills");
        if (rawSkills instanceof java.util.Map<?, ?> values) {
            skills.setValue(values.entrySet().stream().filter(entry -> entry.getKey() instanceof String)
                    .map(entry -> entry.getKey() + ":" + entry.getValue())
                    .collect(java.util.stream.Collectors.joining(",")));
        }
        Object rawCombatStats = data.get("combatStats");
        if (rawCombatStats instanceof java.util.Map<?, ?> values) {
            combatStats.setValue(values.entrySet().stream()
                    .filter(entry -> entry.getKey() instanceof String && entry.getValue() instanceof Number)
                    .map(entry -> entry.getKey() + ":" + entry.getValue())
                    .collect(java.util.stream.Collectors.joining(",")));
        }
        Object rawEquipment = data.get("equipment");
        if (rawEquipment instanceof java.util.Map<?, ?> values) {
            equipment.setValue(values.entrySet().stream().filter(entry -> entry.getKey() instanceof String)
                    .map(entry -> {
                        Object raw = entry.getValue();
                        if (!(raw instanceof java.util.Map<?, ?> row)) return "";
                        String id = String.valueOf(row.get("id") == null ? "" : row.get("id"));
                        String itemData = String.valueOf(row.get("data") == null ? "" : row.get("data"));
                        // Preserve the complete canonical ItemStack payload (enchantments,
                        // damage, custom name and modded NBT) when loading an existing profile.
                        return id.isBlank() ? "" : entry.getKey() + "=" + id
                                + (itemData.isBlank() ? "" : "@" + itemData);
                    }).filter(value -> !value.endsWith("="))
                    .collect(java.util.stream.Collectors.joining(",")));
        }
        restoreMorphPreview(String.valueOf(data.getOrDefault("morphWeights", "")));
        editingProfileLoaded = true;
        message = "Профиль загружен по UUID. Морфы восстановлены; изменения применятся к этому же мобу.";
    }

    private void saveExistingNpc() {
        if (editingEntityUuid == null || !editingProfileLoaded) {
            message = "Профиль ещё загружается; сохранение недоступно.";
            return;
        }
        int ageYears;
        try { ageYears = Integer.parseInt(age.getValue().trim()); }
        catch (NumberFormatException invalid) { message = "Возраст должен быть числом от 1 до 120."; return; }
        String cultureId = culture.getValue().isBlank() ? "none" : culture.getValue().trim();
        String traitIds = traits.getValue().isBlank() ? "none" : traits.getValue().trim();
        if (ageYears < 1 || ageYears > 120 || !cultureId.matches("none|[a-zA-Z0-9_.-]{1,48}")
                || (!traitIds.equalsIgnoreCase("none") && !java.util.Arrays.stream(traitIds.split(",", -1))
                .allMatch(traitValue -> traitValue.trim().matches("[a-zA-Z0-9_.:-]{1,64}")))) {
            message = "Проверьте возраст, ID культуры и черты (через запятую)."; return;
        }
        CharacterProfileNet.saveNpcProfile(editingEntityUuid, name.getValue().trim(), profession(),
                NPC_ROLES[roleIndex], BEHAVIOR_PROFILES[behaviorProfileIndex], cultureId, traitIds, ageYears,
                attributes.getValue().trim(),
                abilities.getValue().isBlank() ? "none" : abilities.getValue().trim(),
                skills.getValue().isBlank() ? "none" : skills.getValue().trim(),
                equipment.getValue().isBlank() ? "none" : equipment.getValue().trim(),
                combatStats.getValue().isBlank() ? "none" : combatStats.getValue().trim(),
                profile(), animationMapping.getValue().trim(), serializeMorphPreview());
        message = "Отправлено сохранение профиля. Сущность не пересоздаётся.";
    }

    private void create() {
        String profile = profile();
        String value = name == null ? "" : name.getValue().trim();
        if (value.isBlank()) { message = "Введите имя персонажа."; return; }
        String escaped = "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        String gender = message.startsWith("Пол: женский") ? "f" : "m";
        int ageYears;
        try { ageYears = Integer.parseInt(age.getValue().trim()); }
        catch (NumberFormatException invalid) { message = "Возраст должен быть числом от 1 до 120."; return; }
        String cultureId = culture.getValue().isBlank() ? "none" : culture.getValue().trim();
        String traitIds = traits.getValue().isBlank() ? "none" : traits.getValue().trim();
        if (ageYears < 1 || ageYears > 120 || !cultureId.matches("none|[a-zA-Z0-9_.-]{1,48}")
                || (!traitIds.equalsIgnoreCase("none") && !java.util.Arrays.stream(traitIds.split(",", -1))
                .allMatch(traitId -> traitId.trim().matches("[a-zA-Z0-9_.:-]{1,64}")))) {
            message = "Проверьте возраст, ID культуры и черты (через запятую)."; return;
        }
        if (mobTypeIndex >= 0 && mobTypeIndex < installedMobTypes.size()) {
            ResourceLocation entityType = installedMobTypes.get(mobTypeIndex);
            String squad = squadId == null ? "" : squadId.getValue().trim();
            String assignment = " " + (squad.isBlank() ? "none" : squad) + " " + NPC_ROLES[roleIndex]
                    + " " + BEHAVIOR_PROFILES[behaviorProfileIndex];
            String statValues = attributes == null ? "5,5,5,5,5" : attributes.getValue().trim();
            String abilityIds = abilities == null || abilities.getValue().isBlank() ? "none" : abilities.getValue().trim();
            String skillRanks = skills == null || skills.getValue().isBlank() ? "none" : skills.getValue().trim();
            String equipmentSlots = equipment == null || equipment.getValue().isBlank() ? "none" : equipment.getValue().trim();
            String combatValues = combatStats == null || combatStats.getValue().isBlank() ? "none" : combatStats.getValue().trim();
            ClientViews.command("wfpeople createentity " + escaped + " " + profession() + " " + gender
                    + " " + cultureId + " " + traitIds + " " + ageYears + " creative_spawn " + entityType
                    + assignment + " " + statValues + " " + abilityIds + " " + skillRanks + " " + equipmentSlots + "|wfcombat|" + combatValues);
        } else if (profile.isBlank())
            ClientViews.command("wfpeople create " + escaped + " " + profession() + " 1 " + gender
                    + " " + cultureId + " " + traitIds + " " + ageYears + " creative_spawn");
        else
            ClientViews.command("wfpeople createvisual " + escaped + " " + profession() + " " + gender
                    + " " + cultureId + " " + traitIds + " " + ageYears + " creative_spawn " + profile());
        onClose();
    }

    private void saveTemplate() {
        if (mobTypeIndex < 0 || mobTypeIndex >= installedMobTypes.size()) {
            message = "Для шаблона выберите исходную модель моба.";
            return;
        }
        String id = templateId == null ? "" : templateId.getValue().trim();
        if (!id.matches("[a-zA-Z0-9_.:-]{1,64}")) {
            message = "Введите корректный ID шаблона.";
            return;
        }
        String statValues = attributes == null ? "5,5,5,5,5" : attributes.getValue().trim();
        String abilityIds = abilities == null || abilities.getValue().isBlank() ? "none" : abilities.getValue().trim();
        String skillRanks = skills == null || skills.getValue().isBlank() ? "none" : skills.getValue().trim();
        String equipmentSlots = equipment == null || equipment.getValue().isBlank() ? "none" : equipment.getValue().trim();
        String combatValues = combatStats == null || combatStats.getValue().isBlank() ? "none" : combatStats.getValue().trim();
        ClientViews.command("wfpeople template save " + id + " " + installedMobTypes.get(mobTypeIndex)
                + " " + profession() + " " + NPC_ROLES[roleIndex] + " " + BEHAVIOR_PROFILES[behaviorProfileIndex]
                + " " + statValues + " " + (abilityIds.isBlank() ? "none" : abilityIds)
                + " " + (skillRanks.isBlank() ? "none" : skillRanks)
                + " " + (equipmentSlots.isBlank() ? "none" : equipmentSlots)
                + "|wfcombat|" + (combatValues.isBlank() ? "none" : combatValues));
        message = "Отправлена команда сохранения шаблона " + id;
    }

    @Override
    public void tick() {
        super.tick();
        previewSeconds += 0.05F;
        applyCachedTemplate();
        applyExistingProfile();
    }

    @Override
    public void onClose() {
        clearMobPreview();
        super.onClose();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partialTick) {
        renderBackground(g);
        int left = width / 2 - 178, top = Math.max(8, height / 2 - 220);
        g.fill(left, top, left + 356, top + 460, 0xEE101821);
        g.fill(left, top, left + 356, top + 2, 0xFFD4AD68);
        g.drawString(font, editingEntityUuid == null ? "КОНСТРУКТОР NPC · ПРОСМОТР МОДЕЛИ"
                : "РЕДАКТИРОВАНИЕ NPC · UUID " + editingEntityUuid.toString().substring(0, 8), left + 12, top + 9, 0xFFF1D9A4);
        g.drawString(font, "ИМЯ", left + 12, top + 24, 0xFFB9C7D8);
        g.drawString(font, "МОДЕЛЬ / ENTITYTYPE", left + 12, top + 57, 0xFFB9C7D8);
        String modelChoice = !selectedEntityTypeId.isBlank() ? selectedEntityTypeId
                : mobTypeIndex >= 0 && mobTypeIndex < installedMobTypes.size()
                ? installedMobTypes.get(mobTypeIndex).toString()
                : nativeModelSelected ? "Исходная модель NPC" : (profile().isBlank() ? "Нет GLB-моделей" : profile());
        g.drawString(font, font.plainSubstrByWidth(modelChoice, 176), left + 42, top + 72, 0xFFE4D6B8);
        g.drawString(font, "ПРОФЕССИЯ: " + profession(), left + 12, top + 126, 0xFFB9C7D8);
        String selectedMob = !selectedEntityTypeId.isBlank() ? selectedEntityTypeId
                : mobTypeIndex >= 0 && mobTypeIndex < installedMobTypes.size()
                ? installedMobTypes.get(mobTypeIndex).toString()
                : nativeModelSelected ? "Исходная модель выбранного NPC" : "GLB / стандартный NPC";
        g.drawString(font, "ПОИСК И ФИЛЬТР МОДА", left + 12, top + 184, 0xFFB9C7D8);
        g.drawString(font, "Найдено: " + visibleMobTypes().size() + " / " + installedMobTypes.size(),
                left + 12, top + 210, 0xFF8998A8);
        g.drawString(font, "ТИП: " + font.plainSubstrByWidth(selectedMob, 184), left + 12, top + 142, 0xFF9ED7B0);
        g.drawString(font, "КУЛЬТУРА · ЧЕРТЫ · ВОЗРАСТ", left + 12, top + 204, 0xFFB9C7D8);
        g.drawString(font, "ХАРАКТЕРИСТИКИ 0-20: дипломатия, военное дело,", left + 12, top + 238, 0xFFB9C7D8);
        g.drawString(font, "интрига, управление, знания", left + 12, top + 246, 0xFF8998A8);
        g.drawString(font, "СПОСОБНОСТИ: MAQAN + установленные моды", left + 12, top + 270, 0xFFB9C7D8);
        g.drawString(font, "НАВЫКИ: skill_id:уровень (0-20)", left + 12, top + 290, 0xFFB9C7D8);
        g.drawString(font, "ЭКИПИРОВКА: слот=namespace:item", left + 12, top + 314, 0xFFB9C7D8);
        g.drawString(font, "БОЕВЫЕ: HP, урон, броня, скорость, мана, выносливость", left + 12, top + 334, 0xFFB9C7D8);
        g.drawString(font, "ключ:значение через запятую; пусто = исходные параметры", left + 12, top + 358, 0xFF8998A8);
        g.drawString(font, "ШАБЛОН: ID сохраняется в мире", left + 12, top + 382, 0xFFB9C7D8);
        g.fill(left + 224, top + 28, left + 344, top + 190, 0xFF080D14);
        g.renderOutline(left + 224, top + 28, 120, 162, 0xFF5A6B7C);
        if (mobPreview != null) {
            InventoryScreen.renderEntityInInventoryFollowsMouse(g, left + 284, top + 181,
                    Math.max(24, Math.round(62 * zoom)), (float) (mx - (left + 284)),
                    (float) (my - (top + 105)), mobPreview);
        } else if (!profile().isBlank()) {
            ResourceLocation previewId = ResourceLocation.tryParse(profile());
            GlbModelLoader.Model model = NpcModelCatalog.decoded(profile()).orElse(null);
            NpcAnimationMapping.Playback previewPlayback = NpcAnimationMapping.resolvePlayback(
                    "idle", animationMapping == null ? "" : animationMapping.getValue())
                    .orElseGet(() -> {
                        String legacyClip = model == null ? null : NpcAnimationController.resolveClip(
                                NpcModelCatalog.find(profile()).orElse(null), model, "idle");
                        return legacyClip == null ? null
                                : new NpcAnimationMapping.Playback(legacyClip, 1.0F, true, 10);
                    });
            if (previewPlayback == null) previewPlayback =
                    new NpcAnimationMapping.Playback("idle", 1.0F, true, 10);
            boolean providerPreview = previewId != null && GeckoLibModelProviderRegistry.renderPreview(
                    g, previewId, left + 228, top + 31, 112, 154, yaw, zoom,
                    previewPlayback, previewSeconds);
            boolean drawn = providerPreview || (model != null && (previewPlayback == null
                    ? GlbPreviewRenderer.renderProfile(g, profile(),
                    left + 228, top + 31, 112, 154, GlbPreviewRenderer.View.FULL_BODY,
                    yaw, zoom, partialTick)
                    : GlbPreviewRenderer.renderMorphPreview(g, profile(),
                    left + 228, top + 31, 112, 154, GlbPreviewRenderer.View.FULL_BODY,
                    yaw, zoom, previewPlayback.clip(), previewSeconds * previewPlayback.speed(),
                    previewPlayback.loop(), partialTick, hiddenBodyNodes, previewMorphWeights)));
            if (!drawn) {
                boolean providerKnown = previewId != null && !GeckoLibModelProviderRegistry.matching(previewId).isEmpty();
                g.drawCenteredString(font, providerKnown ? "Provider preview недоступен" : "Модель не декодирована",
                        left + 284, top + 105, 0xFFFF8888);
            }
        }
        if (mobPreview == null && (profile().isBlank()
                || (!GlbPreviewRenderer.isDecoded(profile())
                && (ResourceLocation.tryParse(profile()) == null
                || !GeckoLibModelProviderRegistry.canRender(ResourceLocation.tryParse(profile())))))) {
            if (Minecraft.getInstance().player != null) {
                InventoryScreen.renderEntityInInventoryFollowsMouse(g, left + 284, top + 181, 62,
                        (float) (mx - (left + 284)), (float) (my - (top + 105)),
                        Minecraft.getInstance().player);
            } else g.drawCenteredString(font, "Нет GLB · будет стандартный NPC", left + 284, top + 105, 0xFF8998A8);
        }
        g.drawString(font, "Масштаб " + Math.round(zoom * 100) + "%", left + 224, top + 194, 0xFFB9C7D8);
        g.drawString(font, previewMorphWeights.length == 0 ? "Морфы: нет"
                : "Морф " + (morphTargetCursor + 1) + "/" + previewMorphWeights.length + " = "
                + String.format(java.util.Locale.ROOT, "%.2f", previewMorphWeights[morphTargetCursor]),
                left + 224, top + 216, 0xFF9ED7B0);
        ResourceLocation selectedVisual = ResourceLocation.tryParse(profile());
        String rendererStatus = selectedVisual == null
                ? (!selectedEntityTypeId.isBlank() ? "Исходный renderer: " + selectedEntityTypeId
                : "Renderer: штатный fallback")
                : NpcVisualAdapterRegistry.describeVisual(selectedVisual);
        g.drawString(font, "Клип · скорость · loop/once", left + 12, top + 352, 0xFFB9C7D8);
        g.drawString(font, font.plainSubstrByWidth(rendererStatus, 204),
                left + 12, top + 434, 0xFF8FC7D8);
        if (selectedVisual != null) {
            List<String> clips = GeckoLibModelProviderRegistry.animationClips(selectedVisual);
            if (!clips.isEmpty()) {
                String clipSummary = "Анимации: " + String.join(", ", clips);
                g.drawString(font, font.plainSubstrByWidth(clipSummary, 204),
                        left + 12, top + 382, 0xFFB9C7D8);
            }
        }
        g.drawString(font, font.plainSubstrByWidth(message, 204), left + 12, top + 446, 0xFFE4D6B8);
        super.render(g, mx, my, partialTick);
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (button == 0 && x >= width / 2 + 46 && x <= width / 2 + 166
                && y >= height / 2 - 122 && y <= height / 2 + 40) {
            dragging = true; lastMouseX = x; return true;
        }
        return super.mouseClicked(x, y, button);
    }

    @Override
    public boolean mouseDragged(double x, double y, int button, double dx, double dy) {
        if (dragging && button == 0) {
            yaw += (float) (x - lastMouseX) * 1.2F;
            lastMouseX = x;
            return true;
        }
        return super.mouseDragged(x, y, button, dx, dy);
    }

    @Override
    public boolean mouseReleased(double x, double y, int button) {
        if (button == 0 && dragging) { dragging = false; return true; }
        return super.mouseReleased(x, y, button);
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        zoom = Math.max(0.45F, Math.min(3.0F, zoom + (delta > 0 ? 0.12F : -0.12F)));
        return true;
    }
}
