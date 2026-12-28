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
    public double unitCycleOverride;
    /** Per-instance production profiles: starts with the definition defaults, then can be customized in-world. */
    public final java.util.Set<String> productionProfiles = new java.util.LinkedHashSet<>();
    /** Additional per-instance specialist slots supplied by attached production profiles. */
    public final java.util.Map<String, Integer> productionStaffSlots = new java.util.TreeMap<>();
    public boolean attachProductionProfile(String profileId) {
        if (profileId == null || !profileId.matches("[a-z0-9_.-]{1,64}"))
            throw new IllegalArgumentException("Некорректный ID профиля производства");
        return productionProfiles.add(profileId);
    }
    public boolean detachProductionProfile(String profileId) {
        return profileId != null && productionProfiles.remove(profileId);
    }
    public void addProductionStaffRole(String role) {
        if (role == null || !role.matches("[a-z0-9_.:-]{1,64}"))
            throw new IllegalArgumentException("Некорректная профессия специалиста");
        productionStaffSlots.put(role, 1);
    }
    public String unitTemplate() { return unitTemplateOverride.isBlank() ? def.unitTemplate : "__disabled__".equals(unitTemplateOverride) ? "" : unitTemplateOverride; }
    public double cycle() { return unitCycleOverride > 0.0D ? unitCycleOverride : def.cycle; }
    public boolean produces() { return cycle() > 0.0D && (!def.out.isEmpty() || !unitTemplate().isBlank()); }
    public void setUnitCycle(double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0.0D || seconds > 86400.0D)
            throw new IllegalArgumentException("Цикл производства должен быть от 0 до 86400 секунд");
        unitCycleOverride = seconds;
    }
    public void setUnitTemplate(String id) {
        if (id == null || id.isBlank()) { unitTemplateOverride = ""; return; }
        if (id.equalsIgnoreCase("none") || id.equals("__disabled__")) { unitTemplateOverride = "__disabled__"; return; }
        if (!id.matches("[a-zA-Z0-9_.:-]{1,64}")) throw new IllegalArgumentException("Некорректный ID шаблона NPC");
        unitTemplateOverride = id;
    }
    /** Produced goods waiting for a resident hauler to deliver them to the shared settlement store. */
    public final java.util.Map<String, Double> localStock = new java.util.TreeMap<>();

    Building(int uid, Defs.Building def, int x, int z) {
        this.uid = uid; this.def = def; this.x = x; this.z = z;
        this.productionProfiles.addAll(def.productionProfiles);
    }
}
