package dev.worldforge.troops.mc.client;

import dev.worldforge.mod.Json;
import dev.worldforge.mod.client.ClientViews;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Full-screen campaign command room. All displayed state is a projection of the canonical
 * ArmyHierarchy, OperationalSupply and ArmyStaffLedger snapshots; this screen owns no army state.
 */
public final class ArmyStaffScreen extends Screen {
    private record SquadRow(String id, String name, int count, String formation, String stance,
                            String order, String leader, double morale, boolean routed, double x, double z,
                            List<String> modelTypes) {}
    private static final class DivisionRow {
        String id, name, commander;
        final List<SquadRow> squads = new ArrayList<>();
    }
    private static final class CorpsRow {
        String id, name, commander;
        final List<SquadRow> squads = new ArrayList<>();
        final List<DivisionRow> divisions = new ArrayList<>();
    }
    private record StrategicUnitRow(String id, String name, int count) {}
    private static final class ArmyRow {
        int id;
        String key, name, realm, commander, formationKind = "ARMY";
        int strategicMen;
        final List<StrategicUnitRow> strategicRoster = new ArrayList<>();
        final List<CorpsRow> corps = new ArrayList<>();
    }
    private record Appointment(String army, String office, String character, long day) {}
    private record OperationRow(String id, String army, String owner, String objective, String phase,
                                double readiness, String result, List<String> squads, List<String> history) {}
    private record IntelRow(String id, String title, String summary, String kind, String source,
                            double confidence, long created, long expires) {}
    private record SupplyRow(String id, double readiness, double rations, double consumed, double shortageDays) {}
    private record FormationTypeRow(String id, String name) {}

    private enum Tab {
        OVERVIEW("Обзор"), COMMAND("Командование"), STAFF("Штаб"), SUPPLY("Снабжение"),
        OPERATIONS("Операции"), FORMATIONS("Формирования"), INTEL("Разведка"), HISTORY("История");
        final String title;
        Tab(String title) { this.title = title; }
    }

    private final List<ArmyRow> armies = new ArrayList<>();
    private final List<Appointment> appointments = new ArrayList<>();
    private final List<OperationRow> operations = new ArrayList<>();
    private final List<IntelRow> intelligence = new ArrayList<>();
    private final List<SupplyRow> supplies = new ArrayList<>();
    private final List<FormationTypeRow> formationTypes = new ArrayList<>();
    private int armyIndex, corpsIndex, divisionIndex, scroll;
    private int selectedLevel = 0;
    private String selectedSquad = "", selectedOperation = "", selectedIntel = "";
    private Tab tab = Tab.OVERVIEW;
    private String selectedOffice = "CHIEF_OF_STAFF";
    private EditBox characterBox, operationBox, xBox, zBox, formationNameBox, formationCompositionBox, formationCountBox;
    private String characterValue = "", operationValue = "operation-1", xValue = "0", zValue = "0";
    private String formationName = "Новый дозор", formationComposition = "", formationUnitCount = "8";
    private int formationTypeIndex;
    private dev.worldforge.army.Army.FormationKind formationKind = dev.worldforge.army.Army.FormationKind.SCOUT_PATROL;
    private String message = "Выберите армию или соединение слева.";
    private int leftX, leftW, centerX, centerW, rightX, rightW, panelY, panelH;
    private static final String[] OFFICES = {"CHIEF_OF_STAFF","QUARTERMASTER","INTELLIGENCE","SURGEON",
            "ENGINEER","TRAINING","SCOUTMASTER","DIPLOMATIC_LIAISON"};
    private static final String[] OFFICE_TITLES = {"Начальник штаба","Интендант","Начальник разведки",
            "Главный хирург","Главный инженер","Начальник обучения","Начальник дозора","Связной дипломатии"};

    public ArmyStaffScreen(String payload) {
        super(Component.literal("MAQAN · Главное командование"));
        readPayload(payload);
    }

    public static void open(String payload) {
        net.minecraft.client.Minecraft.getInstance().setScreen(new ArmyStaffScreen(payload));
    }

    private void readPayload(String payload) {
        try {
            Object parsed = Json.parse(payload == null ? "{}" : payload);
            if (!(parsed instanceof Map<?, ?> root)) return;
            if (root.get("armies") instanceof List<?> rows) for (Object item : rows) {
                if (!(item instanceof Map<?, ?> map)) continue;
                ArmyRow army = new ArmyRow();
                army.id = integer(map.get("armyId"));
                army.key = string(map.get("armyKey"));
                army.name = string(map.get("name"));
                army.realm = string(map.get("realm"));
                army.commander = string(map.get("commander"));
                army.formationKind = string(map.get("formationKind"));
                army.strategicMen = integer(map.get("strategicMen"));
                if (map.get("strategicUnits") instanceof List<?> strategicRows) for (Object rawUnit : strategicRows) {
                    if (rawUnit instanceof Map<?, ?> unit)
                        army.strategicRoster.add(new StrategicUnitRow(string(unit.get("id")),
                                string(unit.get("name")), integer(unit.get("count"))));
                }
                if (map.get("corps") instanceof List<?> corpsRows) for (Object rawCorps : corpsRows) {
                    if (!(rawCorps instanceof Map<?, ?> cm)) continue;
                    CorpsRow corps = new CorpsRow();
                    corps.id = string(cm.get("id")); corps.name = string(cm.get("name"));
                    corps.commander = string(cm.get("commander"));
                    readSquads(cm.get("squads"), corps.squads);
                    if (cm.get("divisions") instanceof List<?> divRows) for (Object rawDivision : divRows) {
                        if (!(rawDivision instanceof Map<?, ?> dm)) continue;
                        DivisionRow division = new DivisionRow();
                        division.id = string(dm.get("id")); division.name = string(dm.get("name"));
                        division.commander = string(dm.get("commander"));
                        readSquads(dm.get("squads"), division.squads);
                        corps.divisions.add(division);
                    }
                    army.corps.add(corps);
                }
                armies.add(army);
            }
            if (root.get("staff") instanceof Map<?, ?> staff
                    && staff.get("appointments") instanceof List<?> rows) for (Object raw : rows) {
                if (raw instanceof Map<?, ?> m) appointments.add(new Appointment(string(m.get("army")), string(m.get("office")),
                        string(m.get("character")), number(m.get("day"))));
            }
            if (root.get("staff") instanceof Map<?, ?> staff
                    && staff.get("operations") instanceof List<?> rows) for (Object raw : rows) {
                if (!(raw instanceof Map<?, ?> m)) continue;
                List<String> squads = new ArrayList<>(), history = new ArrayList<>();
                if (m.get("squads") instanceof List<?> ids) for (Object id : ids) if (id instanceof String s) squads.add(s);
                if (m.get("history") instanceof List<?> events) for (Object event : events)
                    if (event instanceof Map<?, ?> e) history.add(string(e.get("kind")) + ": " + string(e.get("text")));
                operations.add(new OperationRow(string(m.get("id")), string(m.get("army")), string(m.get("owner")),
                        string(m.get("objective")), string(m.get("phase")), decimal(m.get("minimumReadiness"), .55),
                        string(m.get("result")), List.copyOf(squads), List.copyOf(history)));
            }
            if (root.get("staff") instanceof Map<?, ?> staff
                    && staff.get("intelligence") instanceof List<?> rows) for (Object raw : rows) {
                if (!(raw instanceof Map<?, ?> m)) continue;
                intelligence.add(new IntelRow(string(m.get("id")), string(m.get("title")), string(m.get("summary")),
                        string(m.get("kind")), string(m.get("source")), decimal(m.get("confidence"), 0),
                        number(m.get("created")), number(m.get("expires"))));
            }
            if (root.get("formationTypes") instanceof List<?> types) for (Object raw : types) {
                if (raw instanceof Map<?, ?> type) {
                    String id = string(type.get("id")), name = string(type.get("name"));
                    if (!id.isBlank()) formationTypes.add(new FormationTypeRow(id, name.isBlank() ? id : name));
                }
            }
            if (root.get("supply") instanceof Map<?, ?> supply
                    && supply.get("states") instanceof List<?> rows) for (Object raw : rows) {
                if (!(raw instanceof Map<?, ?> m)) continue;
                supplies.add(new SupplyRow(string(m.get("id")), decimal(m.get("readiness"), 1),
                        decimal(m.get("rations"), 0), decimal(m.get("consumed"), 0),
                        decimal(m.get("days_without_full_rations"), 0)));
            }
        } catch (RuntimeException malformed) {
            message = "Часть штабных данных повреждена. Обновите сводку; исходные сохранения не менялись.";
        }
    }

    private static void readSquads(Object raw, List<SquadRow> out) {
        if (raw instanceof List<?> rows) for (Object row : rows) {
            if (!(row instanceof Map<?, ?> m)) continue;
            out.add(new SquadRow(string(m.get("id")), string(m.get("name")), integer(m.get("n")),
                    string(m.get("formation")), string(m.get("stance")), string(m.get("order")),
                    string(m.get("leader")), decimal(m.get("morale"), 0), Boolean.TRUE.equals(m.get("routed")),
                    decimal(m.get("x"), 0), decimal(m.get("z"), 0), stringList(m.get("modelTypes"))));
        }
    }
    private static String modelTypeLabel(String id) {
        int split = id.indexOf(':');
        return split < 0 ? id : id.substring(split + 1).replace('_', ' ');
    }
    private static List<String> stringList(Object value) {
        if (!(value instanceof List<?> values)) return List.of();
        List<String> result = new ArrayList<>();
        for (Object item : values) if (item instanceof String text && !text.isBlank() && result.size() < 8)
            result.add(text);
        return List.copyOf(result);
    }
    private static String string(Object v) { return v instanceof String s ? s : ""; }
    private static int integer(Object v) { return v instanceof Number n ? n.intValue() : 0; }
    private static long number(Object v) { return v instanceof Number n ? n.longValue() : 0L; }
    private static double decimal(Object v, double fallback) { return v instanceof Number n ? n.doubleValue() : fallback; }
    private ArmyRow army() { return armies.isEmpty() ? null : armies.get(Math.floorMod(armyIndex, armies.size())); }
    private CorpsRow corps() { ArmyRow a=army(); return a==null||a.corps.isEmpty()?null:a.corps.get(Math.floorMod(corpsIndex,a.corps.size())); }
    private DivisionRow division() { CorpsRow c=corps(); return c==null||c.divisions.isEmpty()?null:c.divisions.get(Math.floorMod(divisionIndex,c.divisions.size())); }
    private SquadRow selectedSquad() {
        if (selectedSquad.isBlank()) return null;
        CorpsRow c=corps();
        if(c==null)return null;
        for(SquadRow s:c.squads)if(s.id.equals(selectedSquad))return s;
        for(DivisionRow d:c.divisions)for(SquadRow s:d.squads)if(s.id.equals(selectedSquad))return s;
        return null;
    }
    private OperationRow operation() {
        for(OperationRow op:operations)if(op.id.equals(selectedOperation))return op;
        for(OperationRow op:operations)if(army()!=null&&op.army().equals(army().key))return op;
        return null;
    }
    private List<SquadRow> allSquads() {
        List<SquadRow> out=new ArrayList<>();
        CorpsRow c=corps(); if(c==null)return out;
        out.addAll(c.squads); for(DivisionRow d:c.divisions)out.addAll(d.squads);
        return out;
    }

    @Override public boolean isPauseScreen() { return false; }
    @Override protected void init() { rebuild(); }

    private void geometry() {
        panelY = 12;
        panelH = Math.max(1, height - 24);
        int gap = Math.max(5, Math.min(10, width / 120));
        int inner = Math.max(1, width - 24 - gap * 2);
        leftX = 12;
        // Give the working area the largest share; keep the tree and action rail
        // proportional on ordinary resolutions and prevent negative/off-screen
        // widths on compact GUI scales.
        if (inner >= 900) {
            leftW = Math.max(220, Math.min(360, (int)(inner * .25)));
            rightW = Math.max(250, Math.min(390, (int)(inner * .27)));
        } else {
            leftW = Math.max(170, (int)(inner * .25));
            rightW = Math.max(190, (int)(inner * .25));
        }
        int remaining = inner - leftW - rightW;
        if (remaining < 180) {
            int reduce = 180 - remaining;
            int fromRight = Math.min(reduce, Math.max(0, rightW - 150));
            rightW -= fromRight;
            reduce -= fromRight;
            leftW = Math.max(130, leftW - reduce);
            remaining = inner - leftW - rightW;
        }
        centerW = Math.max(1, remaining);
        centerX = leftX + leftW + gap;
        rightX = centerX + centerW + gap;
        rightW = Math.max(1, width - 12 - rightX);
    }

    private void rebuild() {
        clearWidgets(); geometry();
        int y=panelY+panelH-170;
        if(tab==Tab.FORMATIONS) {
            formationNameBox=new EditBox(font,rightX+12,y,rightW-24,20,Component.literal("Название соединения"));
            formationNameBox.setMaxLength(64); formationNameBox.setValue(formationName);
            formationNameBox.setResponder(v->formationName=v); addRenderableWidget(formationNameBox);
            formationCountBox=new EditBox(font,rightX+12,y+28,rightW-24,20,Component.literal("Количество выбранного типа"));
            formationCountBox.setMaxLength(6); formationCountBox.setValue(formationUnitCount);
            formationCountBox.setResponder(v->formationUnitCount=v); addRenderableWidget(formationCountBox);
            formationCompositionBox=new EditBox(font,rightX+12,y+56,rightW-24,20,Component.literal("Состав набираемого соединения"));
            formationCompositionBox.setMaxLength(512); formationCompositionBox.setValue(formationComposition);
            formationCompositionBox.setEditable(false); addRenderableWidget(formationCompositionBox);
        } else {
            characterBox=new EditBox(font,rightX+12,y,rightW-24,20,Component.literal("Character globalId"));
            characterBox.setMaxLength(64); characterBox.setValue(characterValue);
            characterBox.setResponder(v->characterValue=v); addRenderableWidget(characterBox);
            operationBox=new EditBox(font,rightX+12,y+28,rightW-24,20,Component.literal("ID операции"));
            operationBox.setMaxLength(96); operationBox.setValue(operationValue);
            operationBox.setResponder(v->operationValue=v); addRenderableWidget(operationBox);
            xBox=new EditBox(font,rightX+12,y+56,Math.max(60,(rightW-32)/2),20,Component.literal("X"));
            xBox.setMaxLength(16); xBox.setValue(xValue); xBox.setResponder(v->xValue=v); addRenderableWidget(xBox);
            zBox=new EditBox(font,rightX+20+Math.max(60,(rightW-32)/2),y+56,Math.max(60,(rightW-32)/2),20,Component.literal("Z"));
            zBox.setMaxLength(16); zBox.setValue(zValue); zBox.setResponder(v->zValue=v); addRenderableWidget(zBox);
        }

        int tabY=panelY+44, tabW=Math.max(66,(width-24)/Tab.values().length);
        for(Tab value:Tab.values()) {
            int tx=12+value.ordinal()*tabW;
            addRenderableWidget(Button.builder(Component.literal(value.title),b->{tab=value;scroll=0;rebuild();})
                    .bounds(tx,tabY,tabW-3,22).build());
        }
        addRenderableWidget(Button.builder(Component.literal("Обновить"),b->ClientViews.command("wftroops staff"))
                .bounds(width-104,16,92,22).build());

        int by=panelY+panelH-(tab==Tab.FORMATIONS?94:78);
        if(tab==Tab.STAFF) {
            addRenderableWidget(Button.builder(Component.literal("Должность: "+officeTitle()),b->cycleOffice())
                    .bounds(rightX+12,by,Math.max(100,rightW-24),20).build());
            addRenderableWidget(Button.builder(Component.literal("Назначить специалиста"),b->appoint())
                    .bounds(rightX+12,by+24,Math.max(100,rightW-24),20).build());
        } else if(tab==Tab.OPERATIONS) {
            addRenderableWidget(Button.builder(Component.literal("Создать операцию"),b->createOperation())
                    .bounds(rightX+12,by,Math.max(100,rightW-24),20).build());
            addRenderableWidget(Button.builder(Component.literal("Подключить выбранный отряд"),b->assignOperation())
                    .bounds(rightX+12,by+24,Math.max(100,rightW-24),20).build());
            int half=Math.max(48,(rightW-30)/2);
            addRenderableWidget(Button.builder(Component.literal("Сбор"),b->setOperationPhase("ASSEMBLING"))
                    .bounds(rightX+12,by+48,half,18).build());
            addRenderableWidget(Button.builder(Component.literal("Марш"),b->setOperationPhase("ADVANCING"))
                    .bounds(rightX+18+half,by+48,half,18).build());
            addRenderableWidget(Button.builder(Component.literal("Удерживать"),b->setOperationPhase("HOLDING"))
                    .bounds(rightX+12,by+69,half,18).build());
            addRenderableWidget(Button.builder(Component.literal("Завершить"),b->setOperationPhase("COMPLETED"))
                    .bounds(rightX+18+half,by+69,half,18).build());
        } else if(tab==Tab.COMMAND) {
            addRenderableWidget(Button.builder(Component.literal("Создать корпус"),b->create("corps"))
                    .bounds(rightX+12,by,Math.max(100,rightW-24),20).build());
            addRenderableWidget(Button.builder(Component.literal("Создать дивизию"),b->create("division"))
                    .bounds(rightX+12,by+24,Math.max(100,rightW-24),20).build());
        } else if(tab==Tab.FORMATIONS) {
            addRenderableWidget(Button.builder(Component.literal("Тип: "+formationKindTitle()),b->cycleFormationKind())
                    .bounds(rightX+12,by,Math.max(100,rightW-24),18).build());
            addRenderableWidget(Button.builder(Component.literal("Добавить выбранные войска"),b->addFormationUnit())
                    .bounds(rightX+12,by+21,Math.max(100,rightW-24),18).build());
            addRenderableWidget(Button.builder(Component.literal("Убрать последнюю позицию"),b->removeFormationUnit())
                    .bounds(rightX+12,by+42,Math.max(100,rightW-24),18).build());
            addRenderableWidget(Button.builder(Component.literal("Сформировать соединение"),b->createFormation())
                    .bounds(rightX+12,by+63,Math.max(100,rightW-24),20).build());
        }
        addRenderableWidget(Button.builder(Component.literal("Закрыть"),b->onClose())
                .bounds(width-104,40,92,18).build());
    }

    private static String formationKindTitle(String value) {
        return switch(value==null?"":value) {
            case "SCOUT_PATROL" -> "Разведывательный дозор";
            case "DETACHMENT" -> "Отдельный отряд";
            case "BATTLE_GROUP" -> "Боевая группа";
            case "CORPS" -> "Корпус";
            case "ARMY" -> "Армия";
            default -> "Соединение";
        };
    }
    private String formationKindTitle() {
        return switch(formationKind) {
            case SCOUT_PATROL -> "Разведывательный дозор";
            case DETACHMENT -> "Отдельный отряд";
            case BATTLE_GROUP -> "Боевая группа";
            case CORPS -> "Корпус";
            case ARMY -> "Самостоятельная армия";
        };
    }
    private String selectedFormationTypeName() {
        return formationTypes.isEmpty() ? "Нет типов войск"
                : formationTypes.get(Math.floorMod(formationTypeIndex,formationTypes.size())).name();
    }
    private FormationTypeRow selectedFormationType() {
        return formationTypes.isEmpty() ? null : formationTypes.get(Math.floorMod(formationTypeIndex,formationTypes.size()));
    }
    private int formationSelectedCount(String unitId) {
        try { return parseFormationComposition(formationComposition).getOrDefault(unitId,0); }
        catch(IllegalArgumentException invalid) { return 0; }
    }
    private void addFormationUnit() {
        ArmyRow source=army(); FormationTypeRow type=selectedFormationType();
        if(source==null||type==null){message="Выберите исходное соединение и доступный тип войск.";return;}
        StrategicUnitRow available=null;
        for(StrategicUnitRow row:source.strategicRoster)if(row.id().equals(type.id())){available=row;break;}
        if(available==null||available.count()<=0){message="В исходном соединении нет выбранного типа войск.";return;}
        try {
            int amount=Integer.parseInt(formationUnitCount.trim());
            if(amount<=0||amount>100000)throw new NumberFormatException();
            Map<String,Integer> composition=parseFormationComposition(formationComposition);
            int current=composition.getOrDefault(type.id(),0);
            if(amount>available.count()-current){message="В исходном соединении недостаточно "+available.name()+"; доступно ещё "+Math.max(0,available.count()-current)+".";return;}
            if(!composition.containsKey(type.id())&&composition.size()>=32){message="В одном соединении допускается не более 32 типов войск.";return;}
            composition.put(type.id(),current+amount);
            formationComposition=writeFormationComposition(composition);
            message="Добавлено: "+available.name()+" × "+amount+".";
            rebuild();
        } catch(NumberFormatException invalid){message="Количество должно быть целым числом от 1 до 100000.";}
        catch(IllegalArgumentException invalid){message="Состав повреждён. Удалите ошибочную позицию или обновите штаб.";}
    }
    private void removeFormationUnit() {
        try {
            Map<String,Integer> composition=parseFormationComposition(formationComposition);
            if(composition.isEmpty()){message="Состав пока пуст.";return;}
            String last=null;for(String id:composition.keySet())last=id;
            composition.remove(last);formationComposition=writeFormationComposition(composition);
            message="Последний тип войск удалён.";rebuild();
        } catch(IllegalArgumentException invalid){formationComposition="";message="Повреждённый состав очищен.";rebuild();}
    }
    private static Map<String,Integer> parseFormationComposition(String raw) {
        Map<String,Integer> result=new LinkedHashMap<>();
        if(raw==null||raw.isBlank())return result;
        for(String part:raw.split(",")) {
            String[] pair=part.split(":",2);
            if(pair.length!=2||!pair[0].matches("[a-zA-Z0-9_.-]{1,96}"))throw new IllegalArgumentException("invalid type");
            int amount;
            try{amount=Integer.parseInt(pair[1]);}catch(NumberFormatException invalid){throw new IllegalArgumentException("invalid count",invalid);}
            if(amount<=0||amount>100000||result.putIfAbsent(pair[0],amount)!=null)throw new IllegalArgumentException("invalid entry");
        }
        if(result.size()>32)throw new IllegalArgumentException("too many types");
        return result;
    }
    private static String writeFormationComposition(Map<String,Integer> composition) {
        StringBuilder out=new StringBuilder();
        for(Map.Entry<String,Integer> entry:composition.entrySet()) {
            if(out.length()>0)out.append(',');
            out.append(entry.getKey()).append(':').append(entry.getValue());
        }
        return out.toString();
    }
    private void cycleFormationKind() {
        dev.worldforge.army.Army.FormationKind[] choices = {
                dev.worldforge.army.Army.FormationKind.SCOUT_PATROL,
                dev.worldforge.army.Army.FormationKind.DETACHMENT,
                dev.worldforge.army.Army.FormationKind.BATTLE_GROUP,
                dev.worldforge.army.Army.FormationKind.CORPS,
                dev.worldforge.army.Army.FormationKind.ARMY
        };
        int index=0;for(int i=0;i<choices.length;i++)if(choices[i]==formationKind)index=i;
        formationKind=choices[(index+1)%choices.length];rebuild();
    }
    private void cycleFormationUnit() {
        ArmyRow source=army();
        if(source==null||source.strategicRoster.isEmpty()){message="В исходном соединении нет доступных войск.";return;}
        List<FormationTypeRow> available=new ArrayList<>();
        for(FormationTypeRow type:formationTypes)
            if(source.strategicRoster.stream().anyMatch(unit->unit.id().equals(type.id())&&unit.count()>0))available.add(type);
        if(available.isEmpty()){message="Каталог не содержит типов из состава выбранной армии.";return;}
        FormationTypeRow current=selectedFormationType();
        int next=0;
        for(int i=0;i<available.size();i++)if(current!=null&&available.get(i).id().equals(current.id()))next=(i+1)%available.size();
        FormationTypeRow chosen=available.get(next);
        for(int i=0;i<formationTypes.size();i++)if(formationTypes.get(i).id().equals(chosen.id())){formationTypeIndex=i;break;}
        message="Выбран тип: "+chosen.name();rebuild();
    }
    private void createFormation() {
        ArmyRow source=army();
        if(source==null){message="Выберите исходную армию слева.";return;}
        if(formationTypes.isEmpty()){message="Каталог типов войск не получен от сервера.";return;}
        try {
            String composition=writeFormationComposition(parseFormationComposition(formationComposition));
            String name=formationName.trim();
            if(name.isBlank()||composition.isBlank())throw new IllegalArgumentException();
            String request=UUID.randomUUID().toString();
            ClientViews.command("wftroops staffformationmix create "+source.id+" "+formationKind.name()
                    +" "+request+" "+composition+" "+name);
            ClientViews.command("wftroops staff");
            message="Формирование отправлено серверу. Смешанный состав будет отделён от исходной армии без дублирования.";
        } catch(IllegalArgumentException invalid) { message="Проверьте название и состав: spear:8,archer:4."; }
    }

    private String officeTitle() {
        for(int i=0;i<OFFICES.length;i++)if(OFFICES[i].equals(selectedOffice))return OFFICE_TITLES[i];
        return OFFICE_TITLES[0];
    }
    private void cycleOffice() {
        for(int i=0;i<OFFICES.length;i++)if(OFFICES[i].equals(selectedOffice)) {
            selectedOffice=OFFICES[(i+1)%OFFICES.length]; rebuild(); return;
        }
    }
    private void appoint() {
        if(army()==null||characterValue.isBlank()){message="Выберите армию и введите Character ID живого персонажа.";return;}
        ClientViews.command("wftroops staffappoint "+army().id+" "+selectedOffice+" "+characterValue.trim());
        message="Запрос назначения отправлен серверу. Личность проверяется по реестру населения.";
    }
    private void createOperation() {
        try {
            if(army()==null)throw new IllegalArgumentException();
            double x=Double.parseDouble(xValue.trim()),z=Double.parseDouble(zValue.trim());
            if(!Double.isFinite(x)||!Double.isFinite(z)||operationValue.isBlank())throw new IllegalArgumentException();
            ClientViews.command("wftroops staffoperation create "+army().id+" "+operationValue.trim()+" DEFEND "+x+" "+z);
            message="Создание операции отправлено серверу.";
        } catch(RuntimeException invalid) { message="Нужны ID операции и числовые координаты X/Z."; }
    }
    private void assignOperation() {
        OperationRow op=operation(); SquadRow squad=selectedSquad();
        if(op==null||squad==null){message="Выберите операцию и постоянный отряд.";return;}
        ClientViews.command("wftroops staffoperation assign "+op.id+" "+squad.id);
        message="Запрос включения отряда отправлен серверу.";
    }
    private void setOperationPhase(String phase) {
        OperationRow op=operation();
        if(op==null){message="Сначала выберите операцию.";return;}
        ClientViews.command("wftroops staffoperation phase "+op.id+" "+phase);
        message="Запрос изменения фазы операции отправлен серверу.";
    }
    private void create(String level) {
        String name=operationValue.trim();
        if(name.isBlank()){message="Введите название в поле ID операции.";return;}
        if("corps".equals(level)) {
            if(army()==null){message="Сначала выберите армию.";return;}
            ClientViews.command("wftroops corps create "+army().id+" "+name);
        } else {
            if(corps()==null){message="Сначала выберите корпус.";return;}
            ClientViews.command("wftroops division create "+corps().id+" "+name);
        }
        message="Создание подразделения отправлено серверу.";
    }
    private void issueOrder(String kind) {
        try {
            double x=Double.parseDouble(xValue.trim()),z=Double.parseDouble(zValue.trim());
            if(!Double.isFinite(x)||!Double.isFinite(z))throw new NumberFormatException();
            String level,id;
            if(selectedLevel==0&&army()!=null){level="army";id=Integer.toString(army().id);}
            else if(selectedLevel==1&&corps()!=null){level="corps";id=corps().id;}
            else if(selectedLevel==2&&division()!=null){level="division";id=division().id;}
            else {message="Выберите армию, корпус или дивизию.";return;}
            ClientViews.command("wftroops stafforder "+level+" "+id+" "+kind+" "+x+" "+z+" false");
            message="Приказ "+kind+" отправлен серверу.";
        } catch(NumberFormatException invalid) { message="Координаты X/Z должны быть числами."; }
    }

    @Override public void render(GuiGraphics g,int mx,int my,float partialTick) {
        renderBackground(g); geometry();
        g.fill(0,0,width,height,0xE9080D14);
        g.fill(0,0,width,3,0xFFD2A65D);
        g.fill(12,12,width-12,height-12,0xF0121B27);
        g.fill(12,12,width-12,14,0xFFD2A65D);
        g.drawString(font,"MAQAN  /  ГЛАВНОЕ КОМАНДОВАНИЕ",24,22,0xFFFFD993);
        g.drawString(font,army()==null?"Нет выбранной армии":"Театр: "+army().realm+"   ·   "+army().name,24,34,0xFFB9C7D8);
        g.drawString(font,"АРМИИ И СОЕДИНЕНИЯ",leftX+12,panelY+78,0xFFE8C78B);
        g.drawString(font,"РАБОЧАЯ ОБЛАСТЬ",centerX+12,panelY+78,0xFFE8C78B);
        g.drawString(font,"ПАНЕЛЬ ДЕЙСТВИЙ",rightX+12,panelY+78,0xFFE8C78B);
        panel(g,leftX,panelY+94,leftW,panelH-110);
        panel(g,centerX,panelY+94,centerW,panelH-110);
        panel(g,rightX,panelY+94,rightW,panelH-110);
        renderTree(g,mx,my);
        renderWorkspace(g);
        renderActionPanel(g);
        g.drawString(font,message,24,height-21,0xFFE8C78B);
        super.render(g,mx,my,partialTick);
    }

    private void panel(GuiGraphics g,int x,int y,int w,int h) {
        g.fill(x,y,x+w,y+h,0xE91B2634); g.fill(x,y,x+w, y+1,0xFF526071);
        g.fill(x,y,x+1,y+h,0xFF526071);
    }
    private void renderTree(GuiGraphics g,int mx,int my) {
        int y=panelY+106-scroll, bottom=panelY+panelH-30;
        for(int ai=0;ai<armies.size();ai++) {
            ArmyRow a=armies.get(ai);
            String formationLabel=formationKindTitle(a.formationKind);
            String rowLabel="▣  "+a.name+"  ·  "+formationLabel+"  ·  "+a.strategicMen;
            if(y>=panelY+98&&y<bottom) treeRow(g,leftX+8,y,leftW-16,rowLabel,ai==armyIndex&&selectedLevel==0);
            y+=19; if(ai!=armyIndex)continue;
            for(int ci=0;ci<a.corps.size();ci++) {
                CorpsRow c=a.corps.get(ci);
                if(y>=panelY+98&&y<bottom)treeRow(g,leftX+20,y,leftW-28,"▸  "+c.name+"  ("+count(c.squads)+")",ci==corpsIndex&&selectedLevel==1);
                y+=18;if(ci!=corpsIndex)continue;
                for(int di=0;di<c.divisions.size();di++) {
                    DivisionRow d=c.divisions.get(di);
                    if(y>=panelY+98&&y<bottom)treeRow(g,leftX+32,y,leftW-40,"▪  "+d.name+"  ("+count(d.squads)+")",di==divisionIndex&&selectedLevel==2);
                    y+=17;if(di!=divisionIndex)continue;
                    for(SquadRow squad:d.squads) {
                        if(y>=panelY+98&&y<bottom)treeRow(g,leftX+44,y,leftW-52,"•  "+squad.name+"  ·  "+squad.count,selectedSquad.equals(squad.id));
                        y+=16;
                    }
                }
                for(SquadRow squad:c.squads) {
                    boolean inDivision=c.divisions.stream().anyMatch(d->d.squads.stream().anyMatch(s->s.id.equals(squad.id)));
                    if(inDivision)continue;
                    if(y>=panelY+98&&y<bottom)treeRow(g,leftX+32,y,leftW-40,"•  "+squad.name+"  ·  "+squad.count,selectedSquad.equals(squad.id));
                    y+=16;
                }
            }
        }
        if(armies.isEmpty())g.drawString(font,"Нет стратегических армий.",leftX+14,panelY+116,0xFFBAC5D1);
    }
    private static int count(List<SquadRow> squads){return squads.stream().mapToInt(SquadRow::count).sum();}
    private void treeRow(GuiGraphics g,int x,int y,int w,String text,boolean selected) {
        g.fill(x,y-2,x+w,y+12,selected?0xFF55452E:0x00222222);
        g.drawString(font,font.plainSubstrByWidth(text,w-8),x+4,y,selected?0xFFFFD58B:0xFFE0E7EF);
    }

    /** Read-only canonical Character details shared by army, corps, division, squad and staff cards. */
    private int renderCommanderProfile(GuiGraphics g, String globalId, int x, int y, int width) {
        if (globalId == null || globalId.isBlank()) return y;
        dev.worldforge.people.mc.client.ClientProfileCache.requestGlobal(globalId);
        Map<String,Object> profile = dev.worldforge.people.mc.client.ClientProfileCache.getGlobal(globalId);
        if (profile.isEmpty()) return y;
        Object name = profile.get("name"), profession = profile.get("profession"), level = profile.get("level");
        String label = String.valueOf(name == null ? shortId(globalId) : name);
        String role = String.valueOf(profession == null || String.valueOf(profession).isBlank()
                ? "профессия не задана" : profession);
        line(g, font.plainSubstrByWidth(label + " · " + role + " · ур. "
                + String.valueOf(level == null ? "—" : level), Math.max(40, width)), x, y, 0xFF9FC7E8);
        y += 14;
        Object skills = profile.get("skills");
        if (skills instanceof Map<?,?> map && !map.isEmpty()) {
            Object command = map.get("command"), leadership = map.get("leadership");
            if (command != null || leadership != null) {
                line(g, "Командование " + String.valueOf(command == null ? 0 : command)
                        + " · лидерство " + String.valueOf(leadership == null ? 0 : leadership),
                        x + 8, y, 0xFFB9C7D8);
                y += 13;
            }
        }
        Object abilities = profile.get("abilities");
        if (abilities instanceof List<?> rows && !rows.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (Object raw : rows) if (raw instanceof Map<?,?> ability && ability.get("name") != null
                    && names.size() < 3) names.add(String.valueOf(ability.get("name")));
            if (!names.isEmpty()) {
                line(g, font.plainSubstrByWidth("Способности: " + String.join(", ", names), Math.max(40, width)),
                        x + 8, y, 0xFFB9C7D8);
                y += 13;
            }
        }
        return y;
    }

    private void renderWorkspace(GuiGraphics g) {
        int x=centerX+14,y=panelY+108,w=centerW-28;
        ArmyRow a=army(); CorpsRow c=corps(); DivisionRow d=division(); SquadRow squad=selectedSquad();
        switch(tab) {
            case OVERVIEW -> {
                if(a==null){line(g,"Стратегическая армия не выбрана.",x,y,0xFFBEC9D5);break;}
                line(g,a.name+"  /  "+a.realm+"  ·  "+formationKindTitle(a.formationKind),x,y,0xFFFFD993);y+=22;
                line(g,"Командующий: "+shortId(a.commander),x,y,0xFFE2E8EF);y+=17;
                if (!a.commander.isBlank()) {
                    dev.worldforge.people.mc.client.ClientProfileCache.requestGlobal(a.commander);
                    Map<String,Object> commanderProfile =
                            dev.worldforge.people.mc.client.ClientProfileCache.getGlobal(a.commander);
                    if (!commanderProfile.isEmpty()) {
                        Object profession = commanderProfile.get("profession");
                        Object level = commanderProfile.get("level");
                        line(g,"Досье командира: "+String.valueOf(commanderProfile.getOrDefault("name", a.commander)),x,y,0xFF9FC7E8);y+=15;
                        line(g,"Профессия: "+String.valueOf(profession==null?"—":profession)
                                +" · уровень "+String.valueOf(level==null?"—":level),x,y,0xFFB9C7D8);y+=15;
                        Object skills = commanderProfile.get("skills");
                        if (skills instanceof Map<?,?> skillMap) {
                            line(g,"Командование "+String.valueOf(skillMap.get("command") == null ? 0 : skillMap.get("command"))
                                    +" · лидерство "+String.valueOf(skillMap.get("leadership") == null ? 0 : skillMap.get("leadership")),x,y,0xFFB9C7D8);y+=15;
                        }
                        Object abilities = commanderProfile.get("abilities");
                        if (abilities instanceof List<?> abilityRows && !abilityRows.isEmpty()) {
                            List<String> names = new ArrayList<>();
                            for (Object raw : abilityRows) if (raw instanceof Map<?,?> ability
                                    && ability.get("name") != null && names.size() < 3)
                                names.add(String.valueOf(ability.get("name")));
                            if (!names.isEmpty()) { line(g,"Способности: "+String.join(", ",names),x,y,0xFFB9C7D8);y+=15; }
                        }
                    }
                }
                line(g,"Стратегическая численность: "+a.strategicMen,x,y,0xFFE2E8EF);y+=18;
                java.util.Set<String> armyModels = new java.util.TreeSet<>();
                for(CorpsRow cr:a.corps) {
                    for(SquadRow sr:cr.squads) armyModels.addAll(sr.modelTypes());
                    for(DivisionRow dr:cr.divisions) for(SquadRow sr:dr.squads) armyModels.addAll(sr.modelTypes());
                }
                if(!armyModels.isEmpty()) {
                    line(g,"Модели модов: "+String.join(", ",armyModels.stream().map(ArmyStaffScreen::modelTypeLabel).toList()),x,y,0xFF9FC7E8);y+=16;
                }
                for(StrategicUnitRow entry:a.strategicRoster){line(g,entry.name()+" × "+entry.count(),x+8,y,0xFFB9C7D8);y+=15;}
                int squads=0,soldiers=0,broken=0;
                for(CorpsRow cr:a.corps){for(SquadRow sr:cr.squads){squads++;soldiers+=sr.count;if(sr.routed)broken++;}
                    for(DivisionRow dr:cr.divisions)for(SquadRow sr:dr.squads){squads++;soldiers+=sr.count;if(sr.routed)broken++;}}
                metric(g,x,y,w,"СОЕДИНЕНИЯ",Integer.toString(a.corps.size()),"ОБЩАЯ ЧИСЛЕННОСТЬ",Integer.toString(soldiers));y+=54;
                metric(g,x,y,w,"ПОСТОЯННЫЕ ОТРЯДЫ",Integer.toString(squads),"ОТРЯДЫ В БЕГСТВЕ",Integer.toString(broken));y+=58;
                line(g,"Командная структура",x,y,0xFFE8C78B);y+=18;
                for(CorpsRow cr:a.corps){line(g,"Корпус: "+cr.name+"  ·  командир "+shortId(cr.commander),x,y,0xFFE0E7EF);y+=16;
                    for(DivisionRow dr:cr.divisions){line(g,"    Дивизия: "+dr.name+"  ·  "+dr.squads.size()+" отрядов",x,y,0xFFB9C7D8);y+=15;}}
            }
            case FORMATIONS -> {
                line(g,"РЕДАКТОР СОСТАВА СОЕДИНЕНИЯ",x,y,0xFFFFD993);y+=22;
                line(g,"Доступный состав исходного соединения:",x,y,0xFFE2E8EF);y+=19;
                if(a==null||a.strategicRoster.isEmpty())line(g,"Нет доступных войск для выделения.",x,y,0xFFBEC9D5);
                else for(StrategicUnitRow unit:a.strategicRoster) {
                    boolean chosen=selectedFormationType()!=null&&selectedFormationType().id().equals(unit.id());
                    g.fill(x,y-2,x+w,y+15,chosen?0xFF493D2D:0x00222222);
                    int remaining=Math.max(0,unit.count()-formationSelectedCount(unit.id()));
                    line(g,(chosen?"▸ ":"  ")+unit.name()+"  ·  осталось "+remaining,x+4,y,remaining>0?(chosen?0xFFFFD58B:0xFFE2E8EF):0xFF8793A0);
                    y+=20;
                }
                y+=8;line(g,"Набираемый состав:",x,y,0xFFE8C78B);y+=19;
                try {
                    Map<String,Integer> draft=parseFormationComposition(formationComposition);
                    if(draft.isEmpty())line(g,"Выберите тип войск и добавьте его в состав.",x+4,y,0xFFBEC9D5);
                    else for(Map.Entry<String,Integer> entry:draft.entrySet()) {
                        String label=entry.getKey();
                        for(FormationTypeRow type:formationTypes)if(type.id().equals(entry.getKey())){label=type.name();break;}
                        line(g,label+"  ×  "+entry.getValue(),x+4,y,0xFFB9C7D8);y+=17;
                    }
                } catch(IllegalArgumentException invalid){line(g,"Состав некорректен — очистите последнюю позицию.",x+4,y,0xFFFF9D8D);}
                y+=12;line(g,"Тип соединения: "+formationKindTitle(),x,y,0xFFFFD58B);y+=18;
                line(g,"Источник: "+(a==null?"не выбрано":a.name)+"  ·  ID нового соединения создаст сервер.",x,y,0xFFB9C7D8);
            }
            case COMMAND -> {
                line(g,"ПРИКАЗЫ И ПОДЧИНЕНИЕ",x,y,0xFFFFD993);y+=24;
                line(g,"Выбранный уровень: "+(selectedLevel==0&&a!=null?a.name:selectedLevel==1&&c!=null?c.name:selectedLevel==2&&d!=null?d.name:squad==null?"—":squad.name),x,y,0xFFE2E8EF);y+=20;
                if(a!=null){line(g,"Командующий армией: "+shortId(a.commander),x,y,0xFFB9C7D8);y+=16;
                    y=renderCommanderProfile(g,a.commander,x+8,y,w-8);}
                if(c!=null){line(g,"Командир корпуса: "+shortId(c.commander),x,y,0xFFB9C7D8);y+=16;
                    y=renderCommanderProfile(g,c.commander,x+8,y,w-8);}
                if(d!=null){line(g,"Командир дивизии: "+shortId(d.commander),x,y,0xFFB9C7D8);y+=16;
                    y=renderCommanderProfile(g,d.commander,x+8,y,w-8);}
                if(squad!=null){line(g,"Командир отряда: "+shortId(squad.leader),x,y,0xFFB9C7D8);y+=16;
                    y=renderCommanderProfile(g,squad.leader,x+8,y,w-8);
                    line(g,"Строй: "+squad.formation+"  ·  стойка: "+squad.stance,x,y,0xFFB9C7D8);y+=16;
                    line(g,"Текущий приказ: "+squad.order,x,y,0xFFB9C7D8);y+=16;
                    if(!squad.modelTypes().isEmpty()) {
                        line(g,"Оригинальные модели: "+String.join(", ",squad.modelTypes().stream().map(ArmyStaffScreen::modelTypeLabel).toList()),x,y,0xFF9FC7E8);y+=16;
                    } else {
                        line(g,"Модели: сведения появятся при загрузке участников",x,y,0xFF8793A0);y+=16;
                    }
                }
                y+=8;line(g,"Координаты цели задаются справа. Приказ передаётся существующей RTS-иерархии.",x,y,0xFFE8C78B);
            }
            case STAFF -> {
                line(g,"ШТАБНЫЕ НАЗНАЧЕНИЯ",x,y,0xFFFFD993);y+=22;
                if(a==null){line(g,"Выберите армию.",x,y,0xFFBEC9D5);break;}
                int shown=0;
                for(Appointment ap:appointments) {
                    if(!ap.army().equals(a.key)) continue;
                    line(g,officeName(ap.office())+"  ·  "+shortId(ap.character())+"  ·  день "+ap.day(),x,y,0xFFE2E8EF);
                    y+=15;
                    dev.worldforge.people.mc.client.ClientProfileCache.requestGlobal(ap.character());
                    Map<String,Object> staffProfile = dev.worldforge.people.mc.client.ClientProfileCache.getGlobal(ap.character());
                    if (!staffProfile.isEmpty()) {
                        Object profession = staffProfile.get("profession"), level = staffProfile.get("level");
                        line(g,"    "+String.valueOf(staffProfile.getOrDefault("name", ap.character()))
                                +" · "+String.valueOf(profession == null ? "профессия не задана" : profession)
                                +" · ур. "+String.valueOf(level == null ? "—" : level),x,y,0xFF9FC7E8);
                        y+=15;
                        Object abilities = staffProfile.get("abilities");
                        if (abilities instanceof List<?> rows && !rows.isEmpty()) {
                            List<String> names = new ArrayList<>();
                            for (Object raw : rows) if (raw instanceof Map<?,?> ability
                                    && ability.get("name") != null && names.size() < 2)
                                names.add(String.valueOf(ability.get("name")));
                            if (!names.isEmpty()) { line(g,"    Способности: "+String.join(", ",names),x,y,0xFFB9C7D8); y+=14; }
                        }
                    }
                    shown++;
                }
                if(shown==0)line(g,"Штаб пока не укомплектован. Назначьте специалистов справа.",x,y,0xFFBEC9D5);
                y+=12;line(g,"Начальник штаба координирует приказы; интендант отвечает за снабжение;",x,y,0xFFB9C7D8);y+=15;
                line(g,"разведка, медицина, инженерная служба и обучение — отдельные должности.",x,y,0xFFB9C7D8);
            }
            case SUPPLY -> {
                line(g,"СНАБЖЕНИЕ И БОЕГОТОВНОСТЬ",x,y,0xFFFFD993);y+=24;
                if(supplies.isEmpty())line(g,"Нет сохранённых записей снабжения для текущего театра.",x,y,0xFFBEC9D5);
                for(SupplyRow sr:supplies){if(a!=null&&!sr.id().contains(":"+a.realm+":"+a.id+":"))continue;line(g,sr.id,x,y,0xFFE2E8EF);y+=16;
                    line(g,"Готовность "+percent(sr.readiness)+"  ·  запас "+fmt(sr.rations)+"  ·  израсходовано "+fmt(sr.consumed),x,y,0xFFB9C7D8);y+=20;
                    bar(g,x,y,w,sr.readiness);y+=25;
                    line(g,"Дней без полного пайка: "+fmt(sr.shortageDays),x,y,0xFFB9C7D8);y+=22;}
                line(g,"Дефицит пайка уже влияет на готовность, скорость и боевые параметры.",x,y,0xFFE8C78B);
            }
            case OPERATIONS -> {
                line(g,"ОПЕРАЦИОННОЕ ПЛАНИРОВАНИЕ",x,y,0xFFFFD993);y+=22;
                if(operations.stream().noneMatch(op->a!=null&&op.army().equals(a.key)))line(g,"Операций этой армии пока нет. Создайте первую справа.",x,y,0xFFBEC9D5);
                for(OperationRow op:operations){if(a!=null&&!op.army().equals(a.key))continue;boolean chosen=op.id.equals(selectedOperation);
                    g.fill(x,y-2,x+w,y+38,chosen?0xFF493D2D:0x00222222);
                    line(g,op.id+"  ·  "+op.objective+"  ·  "+op.phase,x+4,y,chosen?0xFFFFD58B:0xFFE2E8EF);y+=16;
                    line(g,"Отрядов: "+op.squads.size()+"  ·  порог снабжения: "+percent(op.readiness),x+4,y,0xFFB9C7D8);y+=20;}
                OperationRow op=operation();
                if(op!=null){line(g,"Состояние: "+op.phase+"  ·  "+op.result,x,y,0xFFE8C78B);y+=18;
                    for(String event:op.history){line(g,event,x,y,0xFFB9C7D8);y+=14;}}
            }
            case INTEL -> {
                line(g,"РАЗВЕДЫВАТЕЛЬНАЯ СВОДКА",x,y,0xFFFFD993);y+=22;
                if(intelligence.isEmpty())line(g,"Подтверждённых донесений пока нет.",x,y,0xFFBEC9D5);
                for(IntelRow report:intelligence){boolean chosen=report.id().equals(selectedIntel);
                    g.fill(x,y-2,x+w,y+48,chosen?0xFF493D2D:0x00222222);
                    line(g,report.title()+"  ·  "+report.kind(),x+4,y,chosen?0xFFFFD58B:0xFFE2E8EF);y+=16;
                    line(g,report.summary(),x+4,y,0xFFB9C7D8);y+=15;
                    line(g,"Источник: "+report.source()+"  ·  достоверность "+percent(report.confidence()),x+4,y,0xFF9DAFC2);y+=24;}
            }
            case HISTORY -> {
                line(g,"ИСТОРИЯ И ПРЕЕМСТВЕННОСТЬ",x,y,0xFFFFD993);y+=22;
                OperationRow op=operation();
                if(op==null||op.history().isEmpty())line(g,"История операций появится по мере исполнения приказов.",x,y,0xFFBEC9D5);
                else for(String event:op.history()){line(g,event,x,y,0xFFE2E8EF);y+=17;}
            }
        }
    }

    private void renderActionPanel(GuiGraphics g) {
        int x=rightX+14,y=panelY+108,w=rightW-28;
        line(g,"ВЫБРАННАЯ АРМИЯ",x,y,0xFFE8C78B);y+=18;
        line(g,army()==null?"—":army().name,x,y,0xFFE2E8EF);y+=20;
        int fieldY=panelY+panelH-142;
        line(g,"Character globalId",x,fieldY-12,0xFFB9C7D8);
        line(g,"ID операции",x,fieldY+16,0xFFB9C7D8);
        line(g,"Координаты цели",x,fieldY+44,0xFFB9C7D8);
        if(tab==Tab.FORMATIONS) {
            line(g,"НАЗВАНИЕ",x,y,0xFFE8C78B);y+=17;
            line(g,formationName,x,y,0xFFE2E8EF);y+=20;
            line(g,"ЧИСЛО БОЙЦОВ ДОБАВЛЕНИЯ",x,y,0xFFE8C78B);y+=17;
            line(g,formationUnitCount,x,y,0xFFE2E8EF);y+=20;
            line(g,"НАБРАНО",x,y,0xFFE8C78B);y+=17;
            line(g,formationComposition.isBlank()?"Пока пусто":font.plainSubstrByWidth(formationComposition,w),x,y,0xFFE2E8EF);y+=20;
            line(g,"Тип: "+formationKindTitle(),x,y,0xFFB9C7D8);
        } else if(tab==Tab.STAFF) {
            line(g,"Назначение должности",x,y,0xFFE8C78B);y+=18;
            line(g,officeTitle(),x,y,0xFFE2E8EF);
        } else if(tab==Tab.OPERATIONS) {
            line(g,"Новая операция: DEFEND",x,y,0xFFE8C78B);y+=18;
            OperationRow op=operation();
            line(g,op==null?"Операция не выбрана":"Выбрана: "+op.id,x,y,0xFFE2E8EF);y+=20;
            SquadRow selected=selectedSquad();
            line(g,"Выбранный отряд: "+(selected==null?"не выбран":selected.name()),x,y,0xFFB9C7D8);
        } else if(tab==Tab.COMMAND) {
            line(g,"Быстрые приказы",x,y,0xFFE8C78B);y+=18;
            line(g,"Марш / удержание / атака / отход",x,y,0xFFB9C7D8);
        } else {
            line(g,"Общая панель действий",x,y,0xFFE8C78B);y+=18;
            line(g,"Действия проверяются сервером.",x,y,0xFFB9C7D8);
        }
        y=panelY+panelH-166;
        line(g,"Координаты и ID вводятся выше.",x,y,0xFF9DAFC2);
    }

    private static void line(GuiGraphics g,String text,int x,int y,int color){g.drawString(net.minecraft.client.Minecraft.getInstance().font,text,x,y,color);}
    private static String shortId(String id){return id==null||id.isBlank()?"не назначен":id.length()>24?id.substring(0,21)+"...":id;}
    private static String officeName(String office){for(int i=0;i<OFFICES.length;i++)if(OFFICES[i].equals(office))return OFFICE_TITLES[i];return office;}
    private static String percent(double v){return Math.round(Math.max(0,Math.min(1,v))*100)+"%";}
    private static String fmt(double v){return String.format(java.util.Locale.ROOT,"%.1f",v);}
    private static void metric(GuiGraphics g,int x,int y,int w,String l1,String v1,String l2,String v2){
        int half=(w-8)/2;g.fill(x,y,x+half,y+45,0xFF263546);g.fill(x+half+8,y,x+w,y+45,0xFF263546);
        line(g,l1,x+8,y+7,0xFF9DAFC2);line(g,v1,x+8,y+23,0xFFFFD58B);
        line(g,l2,x+half+16,y+7,0xFF9DAFC2);line(g,v2,x+half+16,y+23,0xFFFFD58B);
    }
    private static void bar(GuiGraphics g,int x,int y,int w,double value){
        g.fill(x,y,x+w,y+7,0xFF3A4654);g.fill(x,y,x+(int)(w*Math.max(0,Math.min(1,value))),y+7,0xFFD2A65D);
    }

    @Override public boolean mouseClicked(double mx,double my,int button) {
        if(button==0) {
            int y=panelY+106-scroll,bottom=panelY+panelH-30;
            for(int ai=0;ai<armies.size();ai++){
                ArmyRow a=armies.get(ai);
                if(hit(mx,my,leftX+8,y,leftW-16,16)){armyIndex=ai;corpsIndex=divisionIndex=0;selectedLevel=0;selectedSquad="";rebuild();return true;} y+=19;
                if(ai!=armyIndex)continue;
                for(int ci=0;ci<a.corps.size();ci++){
                    CorpsRow c=a.corps.get(ci);
                    if(hit(mx,my,leftX+20,y,leftW-28,15)){corpsIndex=ci;divisionIndex=0;selectedLevel=1;selectedSquad="";rebuild();return true;} y+=18;
                    if(ci!=corpsIndex)continue;
                    for(int di=0;di<c.divisions.size();di++){
                        DivisionRow d=c.divisions.get(di);
                        if(hit(mx,my,leftX+32,y,leftW-40,14)){divisionIndex=di;selectedLevel=2;selectedSquad="";rebuild();return true;} y+=17;
                        if(di!=divisionIndex)continue;
                        for(SquadRow squad:d.squads){if(hit(mx,my,leftX+44,y,leftW-52,14)){selectedSquad=squad.id;selectedLevel=3;rebuild();return true;}y+=16;}
                    }
                    for(SquadRow squad:c.squads){
                        if(c.divisions.stream().anyMatch(d->d.squads.stream().anyMatch(s->s.id.equals(squad.id))))continue;
                        if(hit(mx,my,leftX+32,y,leftW-40,14)){selectedSquad=squad.id;selectedLevel=3;rebuild();return true;}y+=16;
                    }
                }
                break;
            }
            if(tab==Tab.OPERATIONS) {
                int x=centerX+14,yy=panelY+130;
                for(OperationRow op:operations){if(hit(mx,my,x,yy,centerW-28,36)){selectedOperation=op.id;rebuild();return true;}yy+=36;}
            }
            if(tab==Tab.INTEL) {
                int x=centerX+14,yy=panelY+130;
                for(IntelRow report:intelligence){if(hit(mx,my,x,yy,centerW-28,48)){selectedIntel=report.id();rebuild();return true;}yy+=52;}
            }
            if(tab==Tab.FORMATIONS&&army()!=null) {
                int x=centerX+14,yy=panelY+127;
                for(StrategicUnitRow unit:army().strategicRoster) {
                    if(hit(mx,my,x,yy,centerW-28,18)) {
                        for(int i=0;i<formationTypes.size();i++)if(formationTypes.get(i).id().equals(unit.id())) {
                            formationTypeIndex=i;message="Выбран тип: "+unit.name()+" · доступно "+unit.count();rebuild();return true;
                        }
                    }
                    yy+=20;
                }
            }
        }
        return super.mouseClicked(mx,my,button);
    }
    @Override public boolean mouseScrolled(double mx,double my,double delta) {
        if(mx>=leftX&&mx<=leftX+leftW){scroll=Math.max(0,scroll-(int)(delta*28));return true;}
        return super.mouseScrolled(mx,my,delta);
    }
    private static boolean hit(double mx,double my,int x,int y,int w,int h){return mx>=x&&mx<x+w&&my>=y-2&&my<y+h-2;}
}