package dev.worldforge.settle;

/** Здание поселения. PLANNED - ждёт материалов, BUILDING - строят, DONE - работает. */
public final class Building {
    public enum State { PLANNED, BUILDING, DONE }

    public final int uid;
    public final Defs.Building def;
    public final int x, z;
    public State state = State.PLANNED;
    public double progress, cycleTime;
    public int priority = 5;                 // 1..9, выше - раньше получает рабочих и материалы
    public boolean unpaid;                   // не хватило серебра на содержание (не сохраняется)
    public boolean paused;                   // производство остановлено вручную
    /** Existing Minecraft structure adopted into the simulation; do not place a duplicate blueprint. */
    public boolean externallyMaterialized;
    public String status = "";
    /** Per-building owner override; blank means use the data-pack definition. */
    public String unitTemplateOverride = "";
    public String unitTemplate() { return unitTemplateOverride.isBlank() ? def.unitTemplate : unitTemplateOverride; }
    public boolean produces() { return def.produces() || (def.cycle > 0 && !unitTemplate().isBlank()); }
    public void setUnitTemplate(String id) {
        if (id == null || id.isBlank()) { unitTemplateOverride = ""; return; }
        if (!id.matches("[a-zA-Z0-9_.:-]{1,64}")) throw new IllegalArgumentException("Некорректный ID шаблона NPC");
        unitTemplateOverride = id;
    }
    /** Produced goods waiting for a resident hauler to deliver them to the shared settlement store. */
    public final java.util.Map<String, Double> localStock = new java.util.TreeMap<>();

    Building(int uid, Defs.Building def, int x, int z) { this.uid = uid; this.def = def; this.x = x; this.z = z; }
}
