package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.client.ClientViews;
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
            {"loadout_variants","Варианты id@вес@slot=item;slot=item через запятую","veteran@3@mainhand=minecraft:iron_sword;head=minecraft:iron_helmet,scout@1@mainhand=minecraft:bow;feet=minecraft:leather_boots"}
    };

    public EntityProductEditorScreen(Screen parent,String colonyId,int buildingUid) {
        this(parent,colonyId,buildingUid,null);
    }

    public EntityProductEditorScreen(Screen parent,String colonyId,int buildingUid,String profileJson) {
        super(Component.literal("MAQAN · Профиль производства моба"));
        this.parent=parent; this.colonyId=colonyId; this.buildingUid=buildingUid;
        Map<String,Object> parsedProfile = new LinkedHashMap<>();
        if(profileJson!=null && !profileJson.isBlank()) {
            Object parsed=Json.parse(profileJson);
            if(parsed instanceof Map<?,?> map) for(var entry:map.entrySet())
                if(entry.getKey() instanceof String key) parsedProfile.put(key,entry.getValue());
        }
        this.existingProfile=Map.copyOf(parsedProfile);
    }

    @Override public boolean isPauseScreen() { return false; }

    @Override protected void init() {
        fields.clear();
        int left=width/2-190, top=Math.max(28,height/12);
        int rowHeight=31;
        for(int i=0;i<FIELD_DATA.length;i++) {
            String[] data=FIELD_DATA[i];
            int col=i%2, row=i/2;
            EditBox box=new EditBox(font,left+col*194,top+row*rowHeight+12,186,18,Component.literal(data[1]));
            box.setMaxLength(data[0].equals("name")?80:(data[0].equals("abilities")?8192:512));
            box.setValue(initialValue(data[0],data[2]));
            fields.put(data[0],box);
            addRenderableWidget(box);
        }
        addRenderableWidget(Button.builder(Component.literal("Выбрать Mob"),b ->
                MobCatalogScreen.openForProduction(this,id -> {
                    EditBox entityField=fields.get("entity_type");
                    if(entityField!=null) entityField.setValue(id);
                })).bounds(left,top+10*rowHeight+8,185,20).build());
        addRenderableWidget(Button.builder(Component.literal("Каталог способностей"),b ->
                minecraft.setScreen(new AbilityCatalogScreen(this,value("abilities"),selected -> {
                    EditBox abilityField=fields.get("abilities");
                    if(abilityField!=null) abilityField.setValue(selected);
                }))).bounds(left+194,top+10*rowHeight+8,186,20).build());
        addRenderableWidget(Button.builder(Component.literal(existingProfile.isEmpty()?"Сохранить профиль и подключить":"Сохранить изменения и подключить"),b -> save())
                .bounds(left,top+10*rowHeight+32,270,20).build());
        addRenderableWidget(Button.builder(Component.literal("Назад"),b -> minecraft.setScreen(parent))
                .bounds(left+278,top+9*rowHeight+32,102,20).build());
    }

    private void save() {
        try {
            Map<String,Object> profile=new LinkedHashMap<>();
            for(String[] data:FIELD_DATA) profile.put(data[0],fields.get(data[0]).getValue().trim());
            profile.put("compatible_buildings",tokens(value("compatible_buildings")));
            profile.put("eligible_professions",tokens(value("eligible_professions")));
            Map<String,Integer> cost=new LinkedHashMap<>();
            for(String token:value("cost").split("[,;]")) {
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
            if(!Set.of("none","external_mob").contains(adapter))
                throw new IllegalArgumentException("Неизвестный адаптер");
            if(Boolean.parseBoolean(addToSquad) && !adapter.equals("external_mob"))
                throw new IllegalArgumentException("Для постоянного отряда нужен адаптер external_mob");
            if(value("entity_type").isBlank() || value("staff_profession").isBlank()
                    || tokens(value("eligible_professions")).isEmpty())
                throw new IllegalArgumentException("Укажите EntityType и допустимые профессии специалиста");
            String encoded=Base64.getUrlEncoder().withoutPadding().encodeToString(
                    Json.write(profile).getBytes(StandardCharsets.UTF_8));
            ClientViews.command("wftroops production profile "+colonyId+" "+buildingUid+" "+encoded);
            minecraft.setScreen(parent);
        } catch(RuntimeException failure) {
            error=failure.getMessage()==null?"Проверьте поля профиля":failure.getMessage();
        }
    }

    private String initialValue(String key,String fallback) {
        Object value=existingProfile.get(key);
        if(value==null) return fallback;
        if(value instanceof Map<?,?> map && (key.equals("cost") || key.equals("equipment")))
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
        if(value instanceof List<?> list)
            return list.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(","));
        return String.valueOf(value);
    }
    private String value(String key) { return fields.get(key).getValue().trim(); }
    private static List<String> tokens(String raw) {
        return Arrays.stream(raw.split("[,;\\s]+")).map(String::trim)
                .filter(s->!s.isEmpty()).distinct().toList();
    }

    @Override public void render(GuiGraphics g,int mouseX,int mouseY,float partialTick) {
        renderBackground(g);
        int left=width/2-190,top=Math.max(28,height/12);
        g.drawCenteredString(font,"СОЗДАНИЕ ПРОФИЛЯ ПРОИЗВОДСТВА МОБА",width/2,top-16,0xE8C878);
        for(int i=0;i<FIELD_DATA.length;i++) {
            int col=i%2,row=i/2;
            g.drawString(font,FIELD_DATA[i][1],left+col*194,top+row*31,0xD8D8D8);
        }
        g.drawString(font,"Профиль сохранится в worldforge/wf_troops_units.json",left,top+9*31+3,0xAFC7D8);
        if(!error.isBlank()) g.drawString(font,font.plainSubstrByWidth(error,370),left,top+9*31-4,0xFF7777);
        super.render(g,mouseX,mouseY,partialTick);
    }
}
