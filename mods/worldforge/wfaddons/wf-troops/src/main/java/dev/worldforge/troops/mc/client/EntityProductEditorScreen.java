package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.client.ClientViews;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.charset.StandardCharsets;
import java.util.*;

/** World-scoped authoring UI for the existing Forge EntityProduct catalogue. */
public final class EntityProductEditorScreen extends Screen {
    private final Screen parent;
    private final String colonyId;
    private final int buildingUid;
    private final Map<String,EditBox> fields = new LinkedHashMap<>();
    private String error = "";
    private final Map<String,Object> existingProfile;
    private final boolean worldLibraryMode;
    private final String liveEntityUuid;
    private int activeTab = 0;

    private static final String[][] TABS = {
            {"Профиль", "id", "name", "entity_type", "unit_class", "role"},
            {"Производство", "staff_profession", "eligible_professions", "preferred_building", "compatible_buildings", "cost", "required_ticks", "adapter", "behavior_profile", "add_to_squad"},
            {"Характеристики", "combat_attributes"},
            {"Снаряжение", "equipment", "enchantments", "loadout_variants"},
            {"Способности", "abilities", "effects"},
            {"Личность", "character_profession", "character_traits", "character_skills", "character_temperament", "character_drives"},
            {"Возможности", "capabilities", "movement_mode", "capability_config"},
            {"Модовые API", "mod_attributes", "ai_profile", "visual_profile", "adapter_config"},
            {"Контент", "audio_profile", "loot_profile", "progression_profile"},
            {"Фракции и библиотека", "faction_profile", "recruitment_policy", "template_metadata"}
    };

    private static final String[][] FIELD_DATA = {
            {"id","ID профиля","new_mob"},
            {"name","Название","Новый моб"},
            {"entity_type","Forge EntityType","minecraft:zombie"},
            {"unit_class","Класс (infantry/heavy_infantry/archer/cavalry/specialist/civilian/worker/construct)","infantry"},
            {"role","Роль (melee/ranged/cavalry/support/siege/worker/civilian/mount)","melee"},
            {"staff_profession","Профессия должности","trainer"},
            {"eligible_professions","Допустимые профессии через запятую","trainer"},
            {"preferred_building","Рекомендуемое здание","barracks"},
            {"compatible_buildings","Доп. рекомендации через запятую","barracks"},
            {"cost","Цена key:value через запятую","food:5,wood:2"},
            {"required_ticks","Время производства в тиках","2400"},
            {"adapter","Адаптер (external_mob/none)","external_mob"},
            {"behavior_profile","Поведение (balanced/aggressive/defensive/passive)","balanced"},
            {"add_to_squad","Добавить в отряд (true/false)","true"},
            {"combat_attributes","Боевые параметры key:value (max_health:40,attack_damage:8,armor:4,mana_max:100,mana_regen:1)","max_health:40,attack_damage:8,armor:4"},
            {"abilities","Способности через запятую (power_strike,iron_skin,swift,vitality)","power_strike"},
            {"equipment","Экипировка slot:item через запятую","mainhand:minecraft:iron_sword,head:minecraft:iron_helmet"},
            {"effects","Эффекты namespace:id:duration:amplifier","minecraft:strength:1200:0"},
            {"enchantments","Зачарования slot:namespace:id:level","mainhand:minecraft:sharpness:3,head:minecraft:protection:2"},
            {"loadout_variants","Варианты id@вес@slot=item;slot=item через запятую","veteran@3@mainhand=minecraft:iron_sword;head=minecraft:iron_helmet,scout@1@mainhand=minecraft:bow;feet=minecraft:leather_boots"},
            {"character_profession","Профессия персонажа (ID из wf-people)","guard"},
            {"character_traits","Черты личности через запятую (ID из каталога wf-people)","brave,dutiful"},
            {"character_skills","Навыки skill:rank через запятую","melee:2,leadership:1"},
            {"character_temperament","Темперамент facet:value (0..100)","risk:60,discipline:75,empathy:50"},
            {"character_drives","Мотивация drive:value (0..100)","duty:80,security:55,prestige:30"},
            {"mod_attributes","Модовые атрибуты · JSON object","{}"},
            {"ai_profile","Настройки AI/поведения · JSON object","{}"},
            {"visual_profile","Модель/анимация · JSON object; renderer моба не заменяется","{}"},
            {"adapter_config","Конфигурация выбранного адаптера · JSON object","{}"},
            {"capabilities","Возможности: auto,ground,flying,aquatic,rideable,humanoid,ranged,combat,special","auto"},
            {"movement_mode","Режим движения (AUTO/FLIGHT_ONLY/GROUND_ONLY)","AUTO"},
            {"capability_config","Параметры возможностей (flight_altitude и настройки адаптера) · JSON object","{}"},
            {"audio_profile","Звуки событий: event -> sound, weight, volume, pitch, delay · JSON object","{}"},
            {"loot_profile","Добыча: предметы, min/max, шанс, экипировка · JSON object","{}"},
            {"progression_profile","Опыт за убийства/действия, пороги рангов и бонусы · JSON object","{}"},
            {"faction_profile","Цвета, эмблема, визуальные настройки фракции/юнита · JSON object","{}"},
            {"recruitment_policy","Источники, фракции, эпоха, технологии, отношения, лимиты · JSON object","{}"},
            {"template_metadata","Категории, теги, раса, культура, эпоха, версия, наследование · JSON object","{}"}
    };

    public EntityProductEditorScreen(Screen parent,String colonyId,int buildingUid) {
        this(parent,colonyId,buildingUid,null);
    }

    public EntityProductEditorScreen(Screen parent,String colonyId,int buildingUid,String profileJson) {
        this(parent,colonyId,buildingUid,profileJson,false,"");
    }

    private EntityProductEditorScreen(Screen parent,String colonyId,int buildingUid,String profileJson,boolean worldLibraryMode) {
        this(parent,colonyId,buildingUid,profileJson,worldLibraryMode,"");
    }

    private EntityProductEditorScreen(Screen parent,String colonyId,int buildingUid,String profileJson,
                                      boolean worldLibraryMode,String liveEntityUuid) {
        super(Component.literal(!liveEntityUuid.isBlank() ? "MAQAN · Редактирование существа"
                : worldLibraryMode ? "MAQAN · Универсальный профиль моба" : "MAQAN · Профиль производства моба"));
        this.parent=parent; this.colonyId=colonyId; this.buildingUid=buildingUid;
        this.worldLibraryMode=worldLibraryMode;
        this.liveEntityUuid=liveEntityUuid == null ? "" : liveEntityUuid;
        Map<String,Object> parsedProfile = new LinkedHashMap<>();
        if(profileJson!=null && !profileJson.isBlank()) {
            Object parsed=Json.parse(profileJson);
            if(parsed instanceof Map<?,?> map) for(var entry:map.entrySet())
                if(entry.getKey() instanceof String key) parsedProfile.put(key,entry.getValue());
        }
        this.existingProfile=Map.copyOf(parsedProfile);
    }

    public static void openForMobType(Screen parent,String entityType) {
        Map<String,Object> defaults = new LinkedHashMap<>();
        String path = entityType == null ? "mob" : entityType.replace(':','_').replace('/','_');
        defaults.put("id", "mob_" + path);
        defaults.put("name", entityType == null ? "Modded Mob" : entityType);
        defaults.put("entity_type", entityType == null ? "minecraft:zombie" : entityType);
        defaults.put("adapter", "external_mob");
        defaults.put("add_to_squad", "false");
        Minecraft.getInstance().setScreen(new EntityProductEditorScreen(parent,"_library",0,
                Json.write(defaults),true));
    }

    public static void openForLiveMob(Screen parent,String entityUuid,String profileJson) {
        Minecraft.getInstance().setScreen(new EntityProductEditorScreen(parent,"_live",0,profileJson,false,entityUuid));
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        int left=width/2-190, top=Math.max(34,height/10);
        int tabWidth=74, tabGap=3;
        for(int i=0;i<TABS.length;i++) {
            final int tab=i;
            addRenderableWidget(Button.builder(Component.literal(TABS[i][0]),b -> {
                activeTab=tab;
                rebuildWidgets();
            }).bounds(left+i*(tabWidth+tabGap),top-25,tabWidth,20).build());
        }

        String[] visible=TABS[activeTab];
        int rowHeight=43;
        for(int i=1;i<visible.length;i++) {
            String key=visible[i];
            String[] data=Arrays.stream(FIELD_DATA).filter(entry->entry[0].equals(key)).findFirst()
                    .orElseThrow(()->new IllegalStateException("Unknown editor field "+key));
            int col=(i-1)%2, row=(i-1)/2;
            EditBox box=fields.get(key);
            if(box==null) {
                box=new EditBox(font,left+col*194,top+row*rowHeight+14,186,18,Component.literal(data[1]));
                box.setMaxLength(key.equals("name")?80:(key.equals("abilities")?8192:2048));
                box.setValue(initialValue(key,data[2]));
                fields.put(key,box);
            } else {
                box.setX(left+col*194);
                box.setY(top+row*rowHeight+14);
            }
            addRenderableWidget(box);
        }

        if(activeTab==0) addRenderableWidget(Button.builder(Component.literal("Выбрать Mob"),b ->
                MobCatalogScreen.openForProduction(this,id -> {
                    EditBox entityField=fields.get("entity_type");
                    if(entityField!=null) entityField.setValue(id);
                })).bounds(left,top+245,185,20).build());
        if(activeTab==6) addRenderableWidget(Button.builder(Component.literal("Переключить режим движения"),b -> {
            EditBox mode=fields.get("movement_mode");
            if(mode!=null) mode.setValue(switch(mode.getValue().trim().toUpperCase(Locale.ROOT)) {
                case "AUTO" -> "FLIGHT_ONLY";
                case "FLIGHT_ONLY" -> "GROUND_ONLY";
                default -> "AUTO";
            });
        }).bounds(left+194,top+245,186,20).build());
        if(activeTab==4) addRenderableWidget(Button.builder(Component.literal("Каталог способностей"),b ->
                minecraft.setScreen(new AbilityCatalogScreen(this,value("abilities"),selected -> {
                    EditBox abilityField=fields.get("abilities");
                    if(abilityField!=null) abilityField.setValue(selected);
                }))).bounds(left+194,top+245,186,20).build());

        String saveLabel=!liveEntityUuid.isBlank()?"Применить к выбранному мобу"
                :worldLibraryMode?"Сохранить профиль мира"
                :existingProfile.isEmpty()?"Сохранить профиль и подключить":"Сохранить изменения и подключить";
        if (worldLibraryMode) {
            addRenderableWidget(Button.builder(Component.literal("Список шаблонов"),b ->
                    ClientViews.command("wftroops production templates list"))
                    .bounds(left,top+249,120,20).build());
            if (!String.valueOf(existingProfile.getOrDefault("id","")).isBlank()) {
                addRenderableWidget(Button.builder(Component.literal("Создать копию"),b -> {
                    String sourceId = String.valueOf(existingProfile.get("id"));
                    String copyId = value("id");
                    if (copyId.equals(sourceId)) copyId = sourceId + "_copy";
                    ClientViews.command("wftroops production templates copy "+sourceId+" "+copyId);
                }).bounds(left+126,top+249,128,20).build());
            }
        }
        addRenderableWidget(Button.builder(Component.literal(saveLabel),b -> save())
                .bounds(left,top+273,270,20).build());
        addRenderableWidget(Button.builder(Component.literal("Назад"),b -> minecraft.setScreen(parent))
                .bounds(left+278,top+273,102,20).build());
    }

    private void save() {
        try {
            Map<String,Object> profile=new LinkedHashMap<>();
            for(String[] data:FIELD_DATA) profile.put(data[0],value(data[0]));
            profile.put("compatible_buildings",tokens(value("compatible_buildings")));
            profile.put("eligible_professions",tokens(value("eligible_professions")));
            Map<String,Integer> cost=new LinkedHashMap<>();
            for(String token:value("cost").split("[,;]")) {
                if(token.isBlank())continue;
                String[] pair=token.trim().split(":",2);
                if(pair.length!=2) throw new IllegalArgumentException("Цена должна иметь вид food:5,wood:2");
                int amount=Integer.parseInt(pair[1].trim());
                if(amount<=0) throw new IllegalArgumentException("Ресурсы должны иметь положительную стоимость");
                cost.put(pair[0].trim(),amount);
            }
            profile.put("cost",cost);
            Map<String,Double> combatAttributes=new LinkedHashMap<>();
            for(String token:value("combat_attributes").split("[,;]")) {
                if(token.isBlank()) continue;
                String[] pair=token.trim().split(":",2);
                if(pair.length!=2) throw new IllegalArgumentException("Боевой параметр должен иметь вид max_health:40,attack_damage:8");
                double amount=Double.parseDouble(pair[1].trim());
                if(!Double.isFinite(amount) || amount<0) throw new IllegalArgumentException("Боевые параметры должны быть конечными и неотрицательными");
                combatAttributes.put(pair[0].trim(),amount);
            }
            profile.put("combat_attributes",combatAttributes);
            profile.put("character_profession", value("character_profession").trim());
            profile.put("character_traits", tokens(value("character_traits")));
            Map<String,Integer> characterSkills=new LinkedHashMap<>();
            for(String token:value("character_skills").split("[,;]")) {
                if(token.isBlank()) continue;
                String[] pair=token.trim().split(":",2);
                if(pair.length!=2 || !pair[0].trim().matches("[a-z0-9_.:-]{1,64}"))
                    throw new IllegalArgumentException("Навык: skill:rank, например melee:2");
                int rank=Integer.parseInt(pair[1].trim());
                if(rank<0 || rank>20) throw new IllegalArgumentException("Ранг навыка должен быть 0..20");
                characterSkills.put(pair[0].trim(),rank);
            }
            profile.put("character_skills",characterSkills);
            profile.put("character_temperament", profileValues(value("character_temperament"), "Темперамент"));
            profile.put("character_drives", profileValues(value("character_drives"), "Мотивация"));
            profile.put("mod_attributes",jsonObjectField("mod_attributes"));
            profile.put("ai_profile",jsonObjectField("ai_profile"));
            profile.put("visual_profile",jsonObjectField("visual_profile"));
            profile.put("adapter_config",jsonObjectField("adapter_config"));
            profile.put("capabilities",tokens(value("capabilities")));
            String movementMode=value("movement_mode").toUpperCase(Locale.ROOT);
            if(!Set.of("AUTO","FLIGHT_ONLY","GROUND_ONLY").contains(movementMode))
                throw new IllegalArgumentException("Режим движения: AUTO, FLIGHT_ONLY или GROUND_ONLY");
            profile.put("movement_mode",movementMode);
            profile.put("capability_config",jsonObjectField("capability_config"));
            profile.put("audio_profile",jsonObjectField("audio_profile"));
            profile.put("loot_profile",jsonObjectField("loot_profile"));
            profile.put("progression_profile",jsonObjectField("progression_profile"));
            profile.put("faction_profile",jsonObjectField("faction_profile"));
            profile.put("recruitment_policy",jsonObjectField("recruitment_policy"));
            profile.put("template_metadata",jsonObjectField("template_metadata"));
            profile.put("abilities",tokens(value("abilities")));
            Map<String,String> equipment=new LinkedHashMap<>();
            for(String token:value("equipment").split("[,;]")) {
                if(token.isBlank()) continue;
                String[] pair=token.trim().split(":",2);
                if(pair.length!=2 || !pair[0].matches("mainhand|offhand|head|chest|legs|feet")
                        || !pair[1].matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                    throw new IllegalArgumentException("Экипировка: slot:item, например mainhand:minecraft:iron_sword");
                equipment.put(pair[0],pair[1]);
            }
            profile.put("equipment",equipment);
            List<Map<String,Object>> effects=new ArrayList<>();
            for(String token:value("effects").split("[,;]")) {
                if(token.isBlank()) continue;
                String[] parts=token.trim().split(":");
                if(parts.length!=4) throw new IllegalArgumentException("Эффект: namespace:id:duration:amplifier");
                String effectId=parts[0]+":"+parts[1];
                int duration=Integer.parseInt(parts[2]), amplifier=Integer.parseInt(parts[3]);
                if(duration<1 || duration>72000 || amplifier<0 || amplifier>10)
                    throw new IllegalArgumentException("Длительность эффекта 1..72000, усиление 0..10");
                effects.add(Map.of("id",effectId,"duration",duration,"amplifier",amplifier));
            }
            profile.put("effects",effects);
            Map<String,List<Map<String,Object>>> enchantments=new LinkedHashMap<>();
            for(String token:value("enchantments").split("[,;]")) {
                if(token.isBlank()) continue;
                String[] parts=token.trim().split(":");
                if(parts.length!=4 || !Set.of("mainhand","offhand","head","chest","legs","feet").contains(parts[0]))
                    throw new IllegalArgumentException("Зачарование: slot:namespace:id:level");
                int level=Integer.parseInt(parts[3]);
                if(level<1 || level>10) throw new IllegalArgumentException("Уровень зачарования 1..10");
                enchantments.computeIfAbsent(parts[0],k->new ArrayList<>()).add(Map.of("id",parts[1]+":"+parts[2],"level",level));
            }
            profile.put("enchantments",enchantments);
            List<Map<String,Object>> variants=new ArrayList<>();
            Set<String> variantIds=new HashSet<>();
            for(String token:value("loadout_variants").split(",")) {
                if(token.isBlank()) continue;
                String[] parts=token.trim().split("@",3);
                if(parts.length!=3 || !parts[0].matches("[a-z0-9_.-]{1,48}") || !variantIds.add(parts[0]))
                    throw new IllegalArgumentException("Вариант: id@вес@slot=item;slot=item");
                int weight=Integer.parseInt(parts[1]);
                if(weight<1 || weight>10000) throw new IllegalArgumentException("Вес варианта должен быть 1..10000");
                Map<String,String> variantEquipment=new LinkedHashMap<>();
                for(String item:parts[2].split(";")) {
                    String[] pair=item.trim().split("=",2);
                    if(pair.length!=2 || !Set.of("mainhand","offhand","head","chest","legs","feet").contains(pair[0])
                            || !pair[1].matches("[a-z0-9_.-]+:[a-z0-9_./-]+"))
                        throw new IllegalArgumentException("Комплект: slot=namespace:item");
                    variantEquipment.put(pair[0],pair[1]);
                }
                if(variantEquipment.isEmpty()) throw new IllegalArgumentException("Комплект варианта не может быть пустым");
                variants.add(Map.of("id",parts[0],"weight",weight,"equipment",variantEquipment));
            }
            profile.put("loadout_variants",variants);
            int duration=Integer.parseInt(value("required_ticks"));
            if(duration<1 || duration>20_000_000) throw new IllegalArgumentException("Время производства должно быть от 1 до 20000000 тиков");
            profile.put("required_ticks",duration);
            String addToSquad=value("add_to_squad").toLowerCase(Locale.ROOT);
            if(!addToSquad.equals("true") && !addToSquad.equals("false"))
                throw new IllegalArgumentException("Добавление в отряд должно быть true или false");
            profile.put("add_to_squad",Boolean.parseBoolean(addToSquad));
            String unitClass=value("unit_class");
            if(!Set.of("infantry","heavy_infantry","archer","cavalry","specialist","civilian","worker","mount","construct").contains(unitClass))
                throw new IllegalArgumentException("Неизвестный класс моба");
            String role=value("role");
            if(!Set.of("melee","ranged","cavalry","support","siege","worker","civilian","mount").contains(role))
                throw new IllegalArgumentException("Неизвестная роль моба");
            String adapter=value("adapter");
            if(!adapter.matches("(none|external_mob|[a-z0-9_.-]+:[a-z0-9_./-]+)"))
                throw new IllegalArgumentException("Адаптер должен быть none, external_mob или namespaced ID addon");
            if(Boolean.parseBoolean(addToSquad) && !adapter.equals("external_mob"))
                throw new IllegalArgumentException("Для постоянного отряда нужен адаптер external_mob");
            if(value("entity_type").isBlank() || value("staff_profession").isBlank()
                    || tokens(value("eligible_professions")).isEmpty())
                throw new IllegalArgumentException("Укажите EntityType и допустимые профессии специалиста");
            String encoded=Base64.getUrlEncoder().withoutPadding().encodeToString(
                    Json.write(profile).getBytes(StandardCharsets.UTF_8));
            if(!liveEntityUuid.isBlank())ClientViews.command("wftroops editmob "+liveEntityUuid+" "+encoded);
            else if(worldLibraryMode)ClientViews.command("wftroops entityprofile "+encoded);
            else ClientViews.command("wftroops production profile "+colonyId+" "+buildingUid+" "+encoded);
            minecraft.setScreen(parent);
        } catch(RuntimeException failure) {
            error=failure.getMessage()==null?"Проверьте поля профиля":failure.getMessage();
        }
    }

    private Map<String,Object> jsonObjectField(String key) {
        String raw=value(key);
        if(raw.isBlank())return Map.of();
        Object parsed=Json.parse(raw);
        if(!(parsed instanceof Map<?,?> map))throw new IllegalArgumentException(key+": ожидается JSON object");
        Map<String,Object> result=new LinkedHashMap<>();
        map.forEach((k,v)->{if(k instanceof String name)result.put(name,v);});
        return result;
    }

    private String initialValue(String key,String fallback) {
        Object value=existingProfile.get(key);
        if(value==null) return fallback;
        if(value instanceof Map<?,?> map && Set.of("cost","equipment","combat_attributes",
                "character_skills","character_temperament","character_drives").contains(key))
            return map.entrySet().stream().map(e->e.getKey()+":"+e.getValue()).collect(java.util.stream.Collectors.joining(","));
        if(value instanceof List<?> list && key.equals("loadout_variants")) {
            List<String> tokens=new ArrayList<>();
            for(Object raw:list) if(raw instanceof Map<?,?> variant && variant.get("equipment") instanceof Map<?,?> items) {
                String equipment=items.entrySet().stream().map(entry->entry.getKey()+"="+entry.getValue()).collect(java.util.stream.Collectors.joining(";"));
                tokens.add(variant.get("id")+"@"+variant.get("weight")+"@"+equipment);
            }
            return String.join(",",tokens);
        }
        if(value instanceof Map<?,?> map && key.equals("enchantments")) {
            List<String> tokens=new ArrayList<>();
            for(var entry:map.entrySet()) if(entry.getValue() instanceof List<?> list)
                for(Object raw:list) if(raw instanceof Map<?,?> enchantment)
                    tokens.add(entry.getKey()+":"+enchantment.get("id")+":"+enchantment.get("level"));
            return String.join(",",tokens);
        }
        if(value instanceof List<?> list && key.equals("effects")) {
            List<String> tokens=new ArrayList<>();
            for(Object raw:list) if(raw instanceof Map<?,?> effect)
                tokens.add(effect.get("id")+":"+effect.get("duration")+":"+effect.get("amplifier"));
            return String.join(",",tokens);
        }
        if(value instanceof Map<?,?> map && Set.of("mod_attributes","ai_profile","visual_profile","adapter_config","capability_config",
                "audio_profile","loot_profile","progression_profile","faction_profile","recruitment_policy","template_metadata").contains(key))
            return Json.write(map);
        if(value instanceof List<?> list)
            return list.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        return String.valueOf(value);
    }
    private static Map<String,Integer> profileValues(String raw,String label) {
        Map<String,Integer> result=new LinkedHashMap<>();
        for(String token:raw.split("[,;]")) {
            if(token.isBlank()) continue;
            String[] pair=token.trim().split(":",2);
            if(pair.length!=2 || !pair[0].trim().matches("[a-z_]{1,48}"))
                throw new IllegalArgumentException(label+": facet:value");
            int value=Integer.parseInt(pair[1].trim());
            if(value<0 || value>100) throw new IllegalArgumentException(label+": значение должно быть 0..100");
            result.put(pair[0].trim(),value);
        }
        return result;
    }

    private String value(String key) {
        EditBox field=fields.get(key);
        if(field!=null) return field.getValue().trim();
        String[] data=Arrays.stream(FIELD_DATA).filter(entry->entry[0].equals(key)).findFirst()
                .orElseThrow(()->new IllegalArgumentException("Неизвестное поле профиля: "+key));
        return initialValue(key,data[2]).trim();
    }
    private static List<String> tokens(String raw) {
        return Arrays.stream(raw.split("[,;\\s]+")).map(String::trim)
                .filter(s->!s.isEmpty()).distinct().toList();
    }

    @Override public void render(GuiGraphics g,int mouseX,int mouseY,float partialTick) {
        renderBackground(g);
        int left=width/2-190,top=Math.max(34,height/10);
        g.drawCenteredString(font,"КОНСТРУКТОР БОЕВОЙ ЕДИНИЦЫ · "+TABS[activeTab][0].toUpperCase(Locale.ROOT),
                width/2,top-42,0xE8C878);
        String[] visible=TABS[activeTab];
        for(int i=1;i<visible.length;i++) {
            String key=visible[i];
            String[] data=Arrays.stream(FIELD_DATA).filter(entry->entry[0].equals(key)).findFirst().orElseThrow();
            int col=(i-1)%2,row=(i-1)/2;
            g.drawString(font,data[1],left+col*194,top+row*43,0xD8D8D8);
        }
        g.drawString(font,liveEntityUuid.isBlank()?"Профиль сохраняется в существующий каталог wf_troops_units.json"
                :"UUID: "+liveEntityUuid+" · исходная модель и AI не заменяются",
                left,top+225,0xAFC7D8);
        if(!error.isBlank()) g.drawString(font,font.plainSubstrByWidth(error,370),left,top+245,0xFF7777);
        super.render(g,mouseX,mouseY,partialTick);
    }
}
