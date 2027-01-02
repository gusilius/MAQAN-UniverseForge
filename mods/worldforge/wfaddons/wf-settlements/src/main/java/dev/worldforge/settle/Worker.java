package dev.worldforge.settle;

/** Рабочая проекция поселения. person stores the canonical global Character UUID (blank only for legacy/unbound workers). */
public final class Worker {
    public record ManualOrder(double x,double z) {}
    public static final int MAX_MANUAL_ORDERS=16;
    /** Ordered physical construction sites; building stores the one active site. */
    public static final int MAX_CONSTRUCTION_SITES=32;
    public final java.util.ArrayDeque<Integer> constructionQueue=new java.util.ArrayDeque<>();
    public final java.util.ArrayDeque<ManualOrder> orderQueue=new java.util.ArrayDeque<>();
    public final int id;
    public String name, profession = "laborer", person = "";
    /** Current assigned job, separate from permanent profession/specialization. */
    public String assignedProfession = "";
    /** General workers are versatile but intentionally do not gain profession skill ranks. */
    public String permanentProfession() { return profession == null || profession.isBlank() ? "laborer" : profession; }
    public boolean generalist() { return "laborer".equals(permanentProfession()) || "general_worker".equals(permanentProfession()); }
    public String workRole() { return assignedProfession == null || assignedProfession.isBlank() ? permanentProfession() : assignedProfession; }
    /**
     * General workers are capable of every ordinary settlement task. Specialists
     * remain restricted to their trade; equivalent profession names share a role.
     */
    public boolean canPerform(String role) {
        if (role == null || role.isBlank()) return false;
        // Building is a universal core capability: every resident can erect a basic
        // structure. A permanent builder profession improves speed/quality but is not
        // a gate that prevents other trades from helping with ordinary construction.
        if ("builder".equals(role) || generalist()) return true;
        String permanent = permanentProfession();
        return switch (role) {
            case "lumberjack", "forester" -> "lumberjack".equals(permanent) || "forester".equals(permanent);
            case "farmer", "gardener" -> "farmer".equals(permanent) || "gardener".equals(permanent);
            case "hauler" -> "porter".equals(permanent);
            // Camel handlers are a specialized stablehand role; keep both profession
            // spellings interoperable with existing settlement saves and definitions.
            case "camel_handler" -> "camel_handler".equals(permanent)
                    || "stablehand".equals(permanent) || "stable_hand".equals(permanent);
            case "stablehand", "stable_hand" -> "stablehand".equals(permanent) || "stable_hand".equals(permanent)
                    || "camel_handler".equals(permanent);
            default -> permanent.equals(role);
        };
    }
    public double productivity(String role) {
        if (!canPerform(role)) return 0;
        String permanent = permanentProfession();
        if (generalist()) return 1.0;
        if ("builder".equals(role)) return "builder".equals(permanent) ? 1.5 : 1.0;
        return switch (role) {
            case "lumberjack", "forester" -> "forester".equals(permanent) ? 1.35 : 1.5;
            case "builder" -> 1.5;
            case "miner" -> 1.35;
            case "hauler" -> 1.25;
            case "farmer", "gardener" -> "gardener".equals(permanent) ? 1.2 : 1.25;
            default -> 1.2;
        };
    }
    public int building;            // uid здания, 0 - свободен
    public String status = "свободен";
    public double x = Settlement.SPAWN_X, z = Settlement.SPAWN_Z;   // положение для показа (блоки от центра поселения)
    public java.util.Map<String, Integer> jobPrio;                   // приоритеты работ 0..4 (null - по умолчанию), см. Settlement.workPriority
    public boolean moving;                                            // шёл в последнем шаге (не сохраняется)
    /** Ручной приказ RTS: удерживать назначенную точку. */
    public boolean manualOrder;
    /** A formation slot is a persistent post, not a one-shot move waypoint. */
    public boolean formationHold;
    /** Workplace suspended by a temporary RTS order; restored when its route finishes. */
    public int manualReturnBuilding;
    /** Follow the settlement ruler/player instead of the assigned workplace. */
    public boolean manualFollow;
    public String manualFollowOwner = "";
    public double orderX, orderZ;
    /** Canonical formation slot retained while a temporary stuck-member detour is active. */
    public boolean formationRecovery;
    public double formationBaseX, formationBaseZ;
    /** Autonomous daily-life state temporarily suspends work without changing profession or job assignment. */
    public String lifeAction = "";
    public double lifeTargetX, lifeTargetZ;
    public double lifeActionUntil;
    /** Physical lifecycle for an autonomous action: travelling -> performing -> completion by the authoritative adapter. */
    public String lifeActionStage = "";
    public String lifeSocialTarget = "";
    public double lifeActionDuration;
    public double haulProgress;
    public boolean manualHauler;

    Worker(int id, String name) { this.id = id; this.name = name; }
}
