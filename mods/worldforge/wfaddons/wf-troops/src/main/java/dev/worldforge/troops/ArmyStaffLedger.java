package dev.worldforge.troops;

import dev.worldforge.mod.Json;

import java.util.*;

/**
 * Persistent staff appointments, operational plans, campaign history and shared intelligence inbox.
 * Spycraft and diplomacy panels publish to the same intelligence dossier; consumers must not clone reports.
 */
public final class ArmyStaffLedger {
    public enum Office {
        CHIEF_OF_STAFF("Начальник штаба"), QUARTERMASTER("Интендант"), INTELLIGENCE("Начальник разведки"),
        SURGEON("Главный хирург"), ENGINEER("Главный инженер"), TRAINING("Начальник обучения"),
        SCOUTMASTER("Начальник дозора"), DIPLOMATIC_LIAISON("Связной дипломатии");
        public final String title;
        Office(String title) { this.title = title; }
    }
    public enum Objective { CAPTURE, DEFEND, RAID, ESCORT, RELIEF, SIEGE, RECON, INTERDICT }
    public enum Phase { PLANNING, ASSEMBLING, ADVANCING, ENGAGING, RESUPPLYING, HOLDING, COMPLETED, ABORTED }
    public enum IntelKind { MILITARY, DIPLOMATIC, COURT, ECONOMIC, SPY_NETWORK, RUMOR }

    public record Appointment(String armyKey, Office office, String characterId, long appointedDay) {}
    public record Waypoint(double x, double z, String note) {
        public Waypoint {
            if (!Double.isFinite(x) || !Double.isFinite(z)) throw new IllegalArgumentException("invalid waypoint");
            note = clean(note, 120);
        }
    }
    public record HistoryEvent(long day, String kind, String text) {}

    public static final class Operation {
        public final String id, armyKey, owner;
        public final Objective objective;
        public final double targetX, targetZ;
        public final LinkedHashSet<String> squadIds = new LinkedHashSet<>();
        public final List<Waypoint> waypoints = new ArrayList<>();
        public final List<HistoryEvent> history = new ArrayList<>();
        public Phase phase = Phase.PLANNING;
        public double minimumSupplyReadiness = 0.55;
        public String result = "";
        public long createdDay, updatedDay;

        private Operation(String id, String armyKey, String owner, Objective objective,
                          double targetX, double targetZ, long day) {
            this.id=id; this.armyKey=armyKey; this.owner=owner; this.objective=objective;
            this.targetX=targetX; this.targetZ=targetZ; createdDay=updatedDay=day;
            event(day, "created", objective.name());
        }
        public boolean assign(String squadId, String squadOwner, long day) {
            if (terminal() || blank(squadId) || !owner.equals(squadOwner)) return false;
            boolean changed=squadIds.add(squadId);
            if(changed) event(day,"assigned",squadId);
            return changed;
        }
        public boolean unassign(String squadId, long day) {
            if(terminal() || !squadIds.remove(squadId)) return false;
            event(day,"unassigned",squadId); return true;
        }
        public boolean addWaypoint(double x,double z,String note,long day) {
            if(terminal() || waypoints.size()>=64 || !Double.isFinite(x)||!Double.isFinite(z)) return false;
            waypoints.add(new Waypoint(x,z,note)); event(day,"waypoint",note); return true;
        }
        public boolean setMinimumSupplyReadiness(double value,long day) {
            if(!Double.isFinite(value)||value<0||value>1||terminal()) return false;
            minimumSupplyReadiness=value; event(day,"readiness_threshold",Double.toString(value)); return true;
        }
        public boolean transition(Phase next,String detail,long day,double readiness) {
            if(next==null||terminal()||!allowed(phase,next)) return false;
            if(next==Phase.ADVANCING && (!Double.isFinite(readiness)||readiness<minimumSupplyReadiness)) {
                phase=Phase.RESUPPLYING; event(day,"supply_block","readiness="+readiness); return false;
            }
            phase=next; if(next==Phase.COMPLETED||next==Phase.ABORTED) result=clean(detail,240);
            event(day,next.name(),detail); return true;
        }
        public boolean terminal(){return phase==Phase.COMPLETED||phase==Phase.ABORTED;}
        private void event(long day,String kind,String text){
            updatedDay=Math.max(updatedDay,day);
            history.add(new HistoryEvent(day,clean(kind,48),clean(text,240)));
            while(history.size()>64)history.remove(0);
        }
    }

    /** Shared dossier item. Reports are evidence-tagged; the ledger never invents enemy facts. */
    public record IntelligenceReport(String id, String realmId, String targetRealm, IntelKind kind,
            String sourcePanel, String sourceRef, String title, String summary, double confidence,
            long createdDay, long expiresDay, boolean actionable) {}

    private final Map<String, Appointment> appointments = new LinkedHashMap<>();
    private final Map<String, Operation> operations = new LinkedHashMap<>();
    private final LinkedHashMap<String, IntelligenceReport> intelligence = new LinkedHashMap<>();
    private static final int MAX_REPORTS = 2048;

    public synchronized boolean appoint(String armyKey, Office office, String characterId, long day) {
        if(blank(armyKey)||office==null||!validCharacterId(characterId)||day<0)return false;
        appointments.put(appointmentKey(armyKey,office),new Appointment(armyKey,office,characterId,day));
        return true;
    }
    public synchronized boolean clearAppointment(String armyKey,Office office) {
        return appointments.remove(appointmentKey(armyKey,office))!=null;
    }
    public synchronized Appointment appointment(String armyKey,Office office){return appointments.get(appointmentKey(armyKey,office));}
    public synchronized List<Appointment> appointments(String armyKey){
        List<Appointment> out=new ArrayList<>();
        for(Appointment a:appointments.values())if(a.armyKey().equals(armyKey))out.add(a);
        return List.copyOf(out);
    }

    public synchronized Operation createOperation(String id,String armyKey,String owner,Objective objective,
            double targetX,double targetZ,long day){
        if(blank(id)||id.length()>96||blank(armyKey)||blank(owner)||objective==null||day<0
                ||!Double.isFinite(targetX)||!Double.isFinite(targetZ)||operations.containsKey(id))return null;
        Operation value=new Operation(id,armyKey,owner,objective,targetX,targetZ,day);
        operations.put(id,value);return value;
    }
    public synchronized Operation operation(String id){return operations.get(id);}
    public synchronized List<Operation> operationsForArmy(String armyKey,String owner){
        List<Operation> out=new ArrayList<>();
        for(Operation op:operations.values())if(op.armyKey.equals(armyKey)&&op.owner.equals(owner))out.add(op);
        return List.copyOf(out);
    }

    /** Idempotent upsert keyed by source event; spy, court and diplomacy panels share this inbox. */
    public synchronized boolean publishIntelligence(IntelligenceReport report) {
        if(report==null||blank(report.id())||report.id().length()>128||blank(report.realmId())
                ||report.kind()==null||blank(report.sourcePanel())||blank(report.title())
                ||!Double.isFinite(report.confidence())||report.confidence()<0||report.confidence()>1
                ||report.createdDay()<0||report.expiresDay()<report.createdDay())return false;
        IntelligenceReport safe=new IntelligenceReport(report.id(),clean(report.realmId(),64),
                clean(report.targetRealm(),64),report.kind(),clean(report.sourcePanel(),48),
                clean(report.sourceRef(),128),clean(report.title(),120),clean(report.summary(),600),
                report.confidence(),report.createdDay(),report.expiresDay(),report.actionable());
        intelligence.put(safe.id(),safe);
        while(intelligence.size()>MAX_REPORTS)intelligence.remove(intelligence.keySet().iterator().next());
        return true;
    }
    public synchronized List<IntelligenceReport> intelligenceForRealm(String realmId,long day){
        if(blank(realmId)||day<0)return List.of();
        List<IntelligenceReport> out=new ArrayList<>();
        for(IntelligenceReport report:intelligence.values())
            if(report.realmId().equals(realmId)&&report.expiresDay()>=day)out.add(report);
        out.sort(Comparator.comparingLong(IntelligenceReport::createdDay).reversed()
                .thenComparing(IntelligenceReport::id));
        return List.copyOf(out);
    }
    public synchronized boolean dismissIntelligence(String reportId,String realmId){
        IntelligenceReport report=intelligence.get(reportId);
        return report!=null&&report.realmId().equals(realmId)&&intelligence.remove(reportId)!=null;
    }

    public synchronized String toJson(){
        List<Object> officeRows=new ArrayList<>();
        for(Appointment a:appointments.values())officeRows.add(Map.of("army",a.armyKey(),"office",a.office().name(),
                "character",a.characterId(),"day",a.appointedDay()));
        List<Object> operationRows=new ArrayList<>();
        for(Operation op:operations.values()){
            List<Object> waypoints=new ArrayList<>();
            for(Waypoint w:op.waypoints)waypoints.add(Map.of("x",w.x(),"z",w.z(),"note",w.note()));
            List<Object> events=new ArrayList<>();
            for(HistoryEvent e:op.history)events.add(Map.of("day",e.day(),"kind",e.kind(),"text",e.text()));
            Map<String,Object> operationRow=new LinkedHashMap<>();
            operationRow.put("id",op.id); operationRow.put("army",op.armyKey); operationRow.put("owner",op.owner);
            operationRow.put("objective",op.objective.name()); operationRow.put("x",op.targetX); operationRow.put("z",op.targetZ);
            operationRow.put("squads",new ArrayList<>(op.squadIds)); operationRow.put("waypoints",waypoints);
            operationRow.put("history",events); operationRow.put("phase",op.phase.name());
            operationRow.put("minimumReadiness",op.minimumSupplyReadiness); operationRow.put("result",op.result);
            operationRow.put("createdDay",op.createdDay); operationRow.put("updatedDay",op.updatedDay);
            operationRows.add(operationRow);
        }
        List<Object> reports=new ArrayList<>();
        for(IntelligenceReport r:intelligence.values()){
            Map<String,Object> report=new LinkedHashMap<>();
            report.put("id",r.id()); report.put("realm",r.realmId()); report.put("target",r.targetRealm());
            report.put("kind",r.kind().name()); report.put("source",r.sourcePanel()); report.put("sourceRef",r.sourceRef());
            report.put("title",r.title()); report.put("summary",r.summary()); report.put("confidence",r.confidence());
            report.put("created",r.createdDay()); report.put("expires",r.expiresDay()); report.put("actionable",r.actionable());
            reports.add(report);
        }
        return Json.write(Map.of("format","wf-army-staff/1","appointments",officeRows,
                "operations",operationRows,"intelligence",reports));
    }

    public synchronized void fromJson(String json){
        Object parsed=Json.parse(json==null?"":json);
        if(!(parsed instanceof Map<?,?> root)||!"wf-army-staff/1".equals(root.get("format"))
                ||!(root.get("appointments") instanceof List<?> officeRows)
                ||!(root.get("operations") instanceof List<?> operationRows)
                ||!(root.get("intelligence") instanceof List<?> reportRows))
            throw new IllegalArgumentException("Invalid army staff snapshot");
        Map<String,Appointment> nextAppointments=new LinkedHashMap<>();
        Map<String,Operation> nextOperations=new LinkedHashMap<>();
        LinkedHashMap<String,IntelligenceReport> nextReports=new LinkedHashMap<>();
        for(Object raw:officeRows){
            if(!(raw instanceof Map<?,?> m))throw new IllegalArgumentException("Invalid staff appointment");
            String army=str(m.get("army")),character=str(m.get("character"));
            Office office=enumValue(Office.class,str(m.get("office")));
            long day=num(m.get("day"),-1);
            if(blank(army)||office==null||!validCharacterId(character)||day<0
                    ||nextAppointments.putIfAbsent(appointmentKey(army,office),new Appointment(army,office,character,day))!=null)
                throw new IllegalArgumentException("Invalid or duplicate staff appointment");
        }
        for(Object raw:operationRows){
            if(!(raw instanceof Map<?,?> m))throw new IllegalArgumentException("Invalid staff operation");
            String id=str(m.get("id")),army=str(m.get("army")),owner=str(m.get("owner"));
            Objective objective=enumValue(Objective.class,str(m.get("objective")));
            Phase phase=enumValue(Phase.class,str(m.get("phase")));
            double x=decimal(m.get("x"),Double.NaN),z=decimal(m.get("z"),Double.NaN);
            long created=num(m.get("createdDay"),-1),updated=num(m.get("updatedDay"),-1);
            Operation op=createOperation(id,army,owner,objective,x,z,created);
            if(op==null||phase==null||updated<created)throw new IllegalArgumentException("Invalid staff operation identity");
            op.phase=phase;op.result=clean(str(m.get("result")),240);op.updatedDay=updated;
            op.minimumSupplyReadiness=decimal(m.get("minimumReadiness"),0.55);
            if(op.minimumSupplyReadiness<0||op.minimumSupplyReadiness>1)throw new IllegalArgumentException("Invalid operation supply threshold");
            if(m.get("squads") instanceof List<?> ids)for(Object value:ids)
                if(value instanceof String squad&&!blank(squad))op.squadIds.add(squad);
            if(m.get("waypoints") instanceof List<?> points)for(Object value:points){
                if(!(value instanceof Map<?,?> p)||!op.addWaypoint(decimal(p.get("x"),Double.NaN),
                        decimal(p.get("z"),Double.NaN),str(p.get("note")),created))
                    throw new IllegalArgumentException("Invalid operation waypoint");
            }
            op.history.clear();
            if(m.get("history") instanceof List<?> events)for(Object value:events){
                if(!(value instanceof Map<?,?> e))throw new IllegalArgumentException("Invalid operation history");
                op.history.add(new HistoryEvent(num(e.get("day"),-1),clean(str(e.get("kind")),48),clean(str(e.get("text")),240)));
            }
            if(nextOperations.putIfAbsent(id,op)!=null)throw new IllegalArgumentException("Duplicate operation");
        }
        for(Object raw:reportRows){
            if(!(raw instanceof Map<?,?> m))throw new IllegalArgumentException("Invalid shared intelligence report");
            IntelKind kind=enumValue(IntelKind.class,str(m.get("kind")));
            IntelligenceReport report=new IntelligenceReport(str(m.get("id")),str(m.get("realm")),str(m.get("target")),
                    kind,str(m.get("source")),str(m.get("sourceRef")),str(m.get("title")),str(m.get("summary")),
                    decimal(m.get("confidence"),Double.NaN),num(m.get("created"),-1),num(m.get("expires"),-1),
                    Boolean.TRUE.equals(m.get("actionable")));
            if(kind==null||!validReport(report)||nextReports.putIfAbsent(report.id(),report)!=null)
                throw new IllegalArgumentException("Invalid or duplicate shared intelligence report");
        }
        appointments.clear();appointments.putAll(nextAppointments);
        operations.clear();operations.putAll(nextOperations);
        intelligence.clear();intelligence.putAll(nextReports);
    }
    public synchronized void clear(){appointments.clear();operations.clear();intelligence.clear();}

    private static boolean validReport(IntelligenceReport r){return !blank(r.id())&&!blank(r.realmId())
            &&r.confidence()>=0&&r.confidence()<=1&&Double.isFinite(r.confidence())
            &&r.createdDay()>=0&&r.expiresDay()>=r.createdDay()&&!blank(r.sourcePanel())&&!blank(r.title());}
    private static String appointmentKey(String army,Office office){return army+"|"+office.name();}
    private static boolean allowed(Phase from,Phase to){
        return switch(from){
            case PLANNING->to==Phase.ASSEMBLING||to==Phase.ABORTED;
            case ASSEMBLING->to==Phase.ADVANCING||to==Phase.RESUPPLYING||to==Phase.ABORTED;
            case ADVANCING->to==Phase.ENGAGING||to==Phase.HOLDING||to==Phase.RESUPPLYING||to==Phase.COMPLETED||to==Phase.ABORTED;
            case ENGAGING->to==Phase.HOLDING||to==Phase.ADVANCING||to==Phase.COMPLETED||to==Phase.ABORTED;
            case RESUPPLYING->to==Phase.ADVANCING||to==Phase.ABORTED;
            case HOLDING->to==Phase.ADVANCING||to==Phase.RESUPPLYING||to==Phase.COMPLETED||to==Phase.ABORTED;
            case COMPLETED,ABORTED->false;
        };
    }
    private static <E extends Enum<E>> E enumValue(Class<E> type,String value){try{return Enum.valueOf(type,value);}catch(Exception ignored){return null;}}
    private static boolean validCharacterId(String id){return !blank(id)&&id.length()<=64&&id.matches("[A-Za-z0-9_.:-]+");}
    private static String str(Object v){return v instanceof String s?s:"";}
    private static long num(Object v,long fallback){return v instanceof Number n?n.longValue():fallback;}
    private static double decimal(Object v,double fallback){return v instanceof Number n?n.doubleValue():fallback;}
    private static String clean(String v,int max){if(v==null)return "";String s=v.replaceAll("[\\p{Cntrl}]"," ").trim();return s.length()>max?s.substring(0,max):s;}
    private static boolean blank(String v){return v==null||v.isBlank();}
}
