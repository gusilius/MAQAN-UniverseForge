package dev.worldforge.troops;

import java.util.*;

/**
 * Строи отряда. Места задаются в локальных координатах отряда: x - вправо от направления движения, z - вперёд; (0,0) - центр.
 * place() поворачивает места на курс (yaw Майнкрафта: 0 - на юг, +Z) и сдвигает в точку. Чистая математика.
 */
public final class Formations {
    private Formations() {}

    public enum Type {
        LINE("Шеренга"), BLOCK("Каре"), COLUMN("Колонна"), WEDGE("Клин"), CIRCLE("Круг"),
        LOOSE("Россыпь"), CROSS("Крест"), SQUARE("Квадрат"),
        OVAL("Овал"), CONE("Конус"), TESTUDO("Черепаха");
        public final String title;
        Type(String t) { title = t; }
        public Type next() { return values()[(ordinal() + 1) % values().length]; }
    }

    public record Slot(double x, double z) {}
    public record Plan(List<Slot> slots, List<double[]> world, int[] assignment) {}
    /** Geometry of a Total-War-style front-line drag. Endpoints are the visible front edge. */
    public record Drag(double centerX, double centerZ, double yaw, int columns) {}

    /** A persisted editable front edge. Left/right are relative to the formation's facing, not entity yaw. */
    public record FrontEdit(double leftX, double leftZ, double rightX, double rightZ,
                            double centerX, double centerZ, double yaw, int columns) {
        public FrontEdit {
            if (!Double.isFinite(leftX) || !Double.isFinite(leftZ)
                    || !Double.isFinite(rightX) || !Double.isFinite(rightZ)
                    || !Double.isFinite(centerX) || !Double.isFinite(centerZ)
                    || !Double.isFinite(yaw) || columns < 1)
                throw new IllegalArgumentException("invalid editable formation front");
        }
    }

    /** Builds a front edge from the current Total-War drag without depending on entity facing. */
    public static FrontEdit frontEdit(double leftX, double leftZ, double rightX, double rightZ,
                                      int participants, double spacing, double yaw) {
        if (participants <= 0 || !Double.isFinite(spacing) || spacing <= 0
                || !Double.isFinite(yaw))
            throw new IllegalArgumentException("invalid formation front parameters");
        double dx = rightX - leftX, dz = rightZ - leftZ;
        double length = Math.hypot(dx, dz);
        if (!Double.isFinite(length)) throw new IllegalArgumentException("invalid formation front length");
        int columns = Math.max(1, Math.min(participants,
                (int) Math.floor(length / spacing) + 1));
        return new FrontEdit(leftX, leftZ, rightX, rightZ,
                (leftX + rightX) * 0.5D, (leftZ + rightZ) * 0.5D, yaw, columns);
    }

    /**
     * Resizes one end while the opposite end remains fixed. The moved point is projected
     * onto the current frontage axis; this prevents diagonal mouse noise from rotating
     * the formation and keeps the original facing unchanged.
     */
    public static FrontEdit resizeFront(FrontEdit current, double movedX, double movedZ,
                                        boolean moveLeft, int participants, double spacing) {
        if (current == null || participants <= 0 || !Double.isFinite(movedX)
                || !Double.isFinite(movedZ) || !Double.isFinite(spacing) || spacing <= 0)
            throw new IllegalArgumentException("invalid formation edge resize");
        double yawRad = Math.toRadians(current.yaw());
        double axisX = -Math.cos(yawRad), axisZ = -Math.sin(yawRad);
        double fixedX = moveLeft ? current.rightX() : current.leftX();
        double fixedZ = moveLeft ? current.rightZ() : current.leftZ();
        double projected = (movedX - fixedX) * axisX + (movedZ - fixedZ) * axisZ;
        double minLength = Math.max(0.5D, spacing * 0.5D);
        if (moveLeft) projected = Math.min(-minLength, projected);
        else projected = Math.max(minLength, projected);
        double changedX = fixedX + axisX * projected;
        double changedZ = fixedZ + axisZ * projected;
        double leftX = moveLeft ? changedX : fixedX;
        double leftZ = moveLeft ? changedZ : fixedZ;
        double rightX = moveLeft ? fixedX : changedX;
        double rightZ = moveLeft ? fixedZ : changedZ;
        return frontEdit(leftX, leftZ, rightX, rightZ, participants, spacing, current.yaw());
    }

    /** Generates the same topology with independently adjustable lateral and rank spacing. */
    public static List<Slot> slotsWithSpacing(Type type, int participants,
                                               double lateralSpacing, double rankSpacing,
                                               int columns, double depthScale) {
        if (!Double.isFinite(lateralSpacing) || lateralSpacing < 0.5D || lateralSpacing > 8.0D
                || !Double.isFinite(rankSpacing) || rankSpacing < 0.5D || rankSpacing > 8.0D
                || !Double.isFinite(depthScale) || depthScale < 0.5D || depthScale > 3.0D)
            throw new IllegalArgumentException("invalid independent formation spacing");
        List<Slot> normalized = slots(type, participants, 1.0D, columns, 1.0D);
        List<Slot> scaled = new ArrayList<>(normalized.size());
        for (Slot slot : normalized)
            scaled.add(new Slot(slot.x() * lateralSpacing, slot.z() * rankSpacing * depthScale));
        return List.copyOf(scaled);
    }

    /** Same topology with an independently editable, exact front-line span. */
    public static List<Slot> slotsWithSpacing(Type type, int participants,
                                               double lateralSpacing, double rankSpacing,
                                               int columns, double depthScale, double frontSpan) {
        if (!Double.isFinite(frontSpan) || frontSpan < 0.0D || frontSpan > 512.0D)
            throw new IllegalArgumentException("invalid formation front span");
        List<Slot> base = slotsWithSpacing(type, participants, lateralSpacing, rankSpacing, columns, depthScale);
        if (frontSpan <= 0.0D || base.size() < 2) return base;
        double minX = base.stream().mapToDouble(Slot::x).min().orElse(0.0D);
        double maxX = base.stream().mapToDouble(Slot::x).max().orElse(0.0D);
        double currentSpan = maxX - minX;
        if (currentSpan <= 1.0e-8D) return base;
        double centerX = (minX + maxX) * 0.5D;
        double scale = frontSpan / currentSpan;
        List<Slot> adjusted = new ArrayList<>(base.size());
        for (Slot slot : base)
            adjusted.add(new Slot(centerX + (slot.x() - centerX) * scale, slot.z()));
        return List.copyOf(adjusted);
    }

    public static Drag drag(double startX, double startZ, double endX, double endZ,
                            int participants, double spacing, double fallbackYaw) {
        if (participants <= 0 || !Double.isFinite(startX) || !Double.isFinite(startZ)
                || !Double.isFinite(endX) || !Double.isFinite(endZ)
                || !Double.isFinite(spacing) || spacing <= 0 || !Double.isFinite(fallbackYaw))
            throw new IllegalArgumentException("invalid formation drag geometry");
        double dx = endX - startX, dz = endZ - startZ;
        double length = Math.hypot(dx, dz);
        if (length < 0.75D)
            return new Drag(startX, startZ, fallbackYaw, 1);
        // The dragged segment is the actual front rank. Formations use local X
        // as the front edge and local +Z as forward, so face perpendicular to it.
        double yaw = yawTo(startX, startZ, endX, endZ) - 90.0D;
        double centerX = (startX + endX) * 0.5D;
        double centerZ = (startZ + endZ) * 0.5D;
        int columns = Math.max(1, Math.min(participants,
                (int) Math.floor(length / spacing) + 1));
        return new Drag(centerX, centerZ, yaw, columns);
    }
    public static Plan plan(Type type, int n, double spacing, List<String> roles, List<double[]> currentLocal, double cx, double cz, double yaw) {
        // One deterministic geometry implementation is authoritative for both
        // client previews and server movement. The optional native provider previously
        // produced a different footprint for several layouts, which made the visible
        // Total-War ghost disagree with the actual destinations. Keep formation geometry
        // in this pure Java planner until a versioned native schema can prove parity.
        List<Slot> local = slots(type, n, spacing);
        return new Plan(List.copyOf(local), List.copyOf(place(local, cx, cz, yaw)), roles == null || roles.isEmpty() ? new int[0] : assign(roles, local, currentLocal));
    }

    /** Default preset geometry. */
    public static List<Slot> slots(Type type, int n, double spacing) {
        int columns = switch (type) {
            case LINE -> Math.min(Math.max(1, n), 12);
            case BLOCK -> Math.max(1, (int) Math.ceil(Math.sqrt(Math.max(1, n) * 1.4D)));
            case COLUMN -> Math.min(Math.max(1, n), 2);
            default -> 0;
        };
        return slots(type, n, spacing, columns);
    }

    /** Drag-deployed footprint with independently adjustable front width and rank depth. */
    public static List<Slot> slots(Type type, int n, double spacing, int columns, double depthScale) {
        if (!Double.isFinite(depthScale) || depthScale < 0.5D || depthScale > 3.0D)
            throw new IllegalArgumentException("invalid formation depth scale");
        List<Slot> out = slots(type, n, spacing, columns);
        if (Math.abs(depthScale - 1.0D) > 1.0e-6D)
            out.replaceAll(slot -> new Slot(slot.x(), slot.z() * depthScale));
        return out;
    }

    /** Drag-deployed rectangular footprint; columns are the width selected by the user. */
    public static List<Slot> slots(Type type, int n, double spacing, int columns) {
        List<Slot> out = new ArrayList<>();
        if (n <= 0) return out;
        switch (type) {
            case LINE, BLOCK, COLUMN -> rows(out, n,
                    columns > 0 ? Math.max(1, Math.min(n, columns)) : switch (type) {
                        case LINE -> Math.min(n, 12);
                        case BLOCK -> Math.max(1, (int) Math.ceil(Math.sqrt(n * 1.4D)));
                        default -> Math.min(n, 2);
                    }, spacing);
            case WEDGE, CONE -> {
                int row = 0, placed = 0;
                int maxWidth = columns > 0 ? Math.max(1, Math.min(n, columns))
                        : Math.max(1, (int)Math.ceil(Math.sqrt(n * 2.0D)));
                while (placed < n) {
                    int inRow = type == Type.WEDGE
                            ? Math.min(maxWidth, row + 1)
                            : Math.min(maxWidth, row * 2 + 1);
                    for (int i = 0; i < inRow && placed < n; i++, placed++)
                        out.add(new Slot((i - (inRow - 1) / 2.0D) * spacing, -row * spacing));
                    row++;
                }
                double mz = out.stream().mapToDouble(Slot::z).average().orElse(0);
                out.replaceAll(slot -> new Slot(slot.x(), slot.z() - mz));
            }
            case CIRCLE, OVAL -> {
                int width = columns > 0 ? Math.max(1, Math.min(n, columns)) : Math.max(3, (int)Math.ceil(Math.sqrt(n) * 2.0D));
                double radiusX = Math.max(spacing * 0.5D, (width - 1) * spacing * 0.5D);
                double radiusZ = type == Type.OVAL ? Math.max(spacing * 0.5D, radiusX * 0.62D) : radiusX;
                int ring = 0, placed = 0;
                while (placed < n) {
                    if (ring == 0) {
                        out.add(new Slot(0, 0)); placed++;
                    } else {
                        double rx = radiusX * ring / Math.max(1.0D, Math.ceil(Math.sqrt(n) / 2.0D));
                        double rz = radiusZ * ring / Math.max(1.0D, Math.ceil(Math.sqrt(n) / 2.0D));
                        int cap = Math.max(6, (int)Math.ceil(2.0D * Math.PI * Math.max(rx, rz) / spacing));
                        for (int i = 0; i < cap && placed < n; i++, placed++) {
                            double angle = 2.0D * Math.PI * i / cap;
                            out.add(new Slot(Math.sin(angle) * rx, Math.cos(angle) * rz));
                        }
                    }
                    ring++;
                }
            }
            case TESTUDO -> rows(out, n,
                    columns > 0 ? Math.max(1, Math.min(n, columns)) : Math.max(1, (int)Math.ceil(Math.sqrt(n))),
                    spacing * 0.82D);
            case CROSS -> {
                if (n > 0) out.add(new Slot(0, 0));
                int[][] directions = {{0,1},{1,0},{0,-1},{-1,0}};
                for (int radius = 1; out.size() < n; radius++) {
                    for (int[] direction : directions) {
                        if (out.size() >= n) break;
                        out.add(new Slot(direction[0] * radius * spacing,
                                direction[1] * radius * spacing));
                    }
                    // Wider ranks keep larger groups compact while preserving the cross arms.
                    for (int[] direction : new int[][]{{1,1},{1,-1},{-1,-1},{-1,1}}) {
                        if (out.size() >= n) break;
                        out.add(new Slot(direction[0] * radius * spacing,
                                direction[1] * radius * spacing));
                    }
                }
            }
            case SQUARE -> {
                int ring = 0;
                while (out.size() < n) {
                    if (ring == 0) {
                        out.add(new Slot(0, 0));
                    } else {
                        int side = ring * 2;
                        for (int x = -ring; x <= ring && out.size() < n; x++)
                            out.add(new Slot(x * spacing, -ring * spacing));
                        for (int z = -ring + 1; z <= ring && out.size() < n; z++)
                            out.add(new Slot(ring * spacing, z * spacing));
                        for (int x = ring - 1; x >= -ring && out.size() < n; x--)
                            out.add(new Slot(x * spacing, ring * spacing));
                        for (int z = ring - 1; z > -ring && out.size() < n; z--)
                            out.add(new Slot(-ring * spacing, z * spacing));
                    }
                    ring++;
                }
            }
            case LOOSE -> {
                Random rng = new Random(n * 31L + 7);
                double side = Math.max(columns > 0 ? columns : 2, Math.sqrt(n)) * spacing * 1.6D;
                for (int i = 0; i < n; i++) out.add(new Slot((rng.nextDouble() - 0.5D) * side, (rng.nextDouble() - 0.5D) * side));
            }
        }
        // Center the complete footprint, including an incomplete final rank.
        // Wedges/cones can have an asymmetric last row; without this normalization
        // their center drifts away from the RMB drag axis as the unit count changes.
        if (out.size() > 1) {
            double minX = out.stream().mapToDouble(Slot::x).min().orElse(0.0D);
            double maxX = out.stream().mapToDouble(Slot::x).max().orElse(0.0D);
            double centerX = (minX + maxX) * 0.5D;
            if (Math.abs(centerX) > 1.0e-9D)
                out.replaceAll(slot -> new Slot(slot.x() - centerX, slot.z()));
        }
        // A dragged frontage scales every preset, not only rectangular ranks.
        // This makes circles/ovals, wedges/cones, squares and crosses respond to
        // the same RMB width control while preserving their own topology.
        if (columns > 1 && out.size() > 1) {
            double minX = out.stream().mapToDouble(Slot::x).min().orElse(0.0D);
            double maxX = out.stream().mapToDouble(Slot::x).max().orElse(0.0D);
            double currentWidth = maxX - minX;
            double requestedWidth = Math.max(spacing * 0.5D,
                    (Math.min(n, columns) - 1.0D) * spacing);
            if (currentWidth > 1.0e-6D && requestedWidth > 0.0D) {
                double centerX = (minX + maxX) * 0.5D;
                double scale = requestedWidth / currentWidth;
                out.replaceAll(slot -> new Slot(centerX + (slot.x() - centerX) * scale, slot.z()));
            }
        }
        return out;
    }

    private static void rows(List<Slot> out, int n, int perRow, double spacing) {
        int rowsCount = (n + perRow - 1) / perRow;
        for (int i = 0; i < n; i++) {
            int r = i / perRow, c = i % perRow, inRow = Math.min(perRow, n - r * perRow);
            out.add(new Slot((c - (inRow - 1) / 2.0) * spacing, ((rowsCount - 1) / 2.0 - r) * spacing));
        }
    }

    /** Поворот мест на курс и сдвиг: {x, z} в блоках мира. */
    public static List<double[]> place(List<Slot> slots, double cx, double cz, double yawDeg) {
        double rad = Math.toRadians(yawDeg), fx = -Math.sin(rad), fz = Math.cos(rad), rx = -fz, rz = fx;      // вперёд и вправо в мире
        List<double[]> out = new ArrayList<>();
        for (Slot s : slots) out.add(new double[]{cx + rx * s.x() + fx * s.z(), cz + rz * s.x() + fz * s.z()});
        return out;
    }

    /**
     * A formation is ready only when every loaded participant is close to its own
     * persistent slot. Averages are deliberately not used: one straggler must not
     * make the whole army appear assembled.
     */
    public static boolean allArrived(List<double[]> destinations, List<double[]> current,
                                     double tolerance) {
        if (destinations == null || current == null || destinations.isEmpty()
                || destinations.size() != current.size() || !Double.isFinite(tolerance)
                || tolerance < 0) return false;
        double limit = tolerance * tolerance;
        for (int i = 0; i < destinations.size(); i++) {
            double[] target = destinations.get(i), position = current.get(i);
            if (target == null || position == null || target.length < 2 || position.length < 2
                    || !Double.isFinite(target[0]) || !Double.isFinite(target[1])
                    || !Double.isFinite(position[0]) || !Double.isFinite(position[1])) return false;
            double dx = target[0] - position[0], dz = target[1] - position[1];
            if (dx * dx + dz * dz > limit) return false;
        }
        return true;
    }

    /** True when a combat target stays inside the unit's short formation leash. */
    public static boolean withinLeash(double slotX, double slotZ, double targetX, double targetZ,
                                      double leash) {
        if (!Double.isFinite(slotX) || !Double.isFinite(slotZ)
                || !Double.isFinite(targetX) || !Double.isFinite(targetZ)
                || !Double.isFinite(leash) || leash < 0) return false;
        double dx = targetX - slotX, dz = targetZ - slotZ;
        return dx * dx + dz * dz <= leash * leash;
    }

    /** Курс, чтобы смотреть из (fx,fz) на (tx,tz). */
    public static double yawTo(double fx, double fz, double tx, double tz) { return Math.toDegrees(Math.atan2(-(tx - fx), tz - fz)); }

    /**
     * Раздаёт места солдатам: ближние к фронту (по роли) идут вперёд: ближний бой впереди, стрелки и поддержка позади; внутри роли - по боковому положению,
     * чтобы строй не перекрещивался. roles[i] - роль i-го солдата; возвращает индекс места для каждого солдата.
     */
    public static int[] assign(List<String> roles, List<Slot> slots, List<double[]> currentLocal) {
        if (roles == null || roles.isEmpty()) return new int[0];
        int n = roles.size();
        if (slots == null || slots.size() < n)
            throw new IllegalArgumentException("formation slots must cover every role");
        for (int i = 0; i < n; i++) {
            if (slots.get(i) == null || !Double.isFinite(slots.get(i).x())
                    || !Double.isFinite(slots.get(i).z()))
                throw new IllegalArgumentException("formation slot coordinates must be finite");
        }

        Integer[] unitOrder = new Integer[n], slotOrder = new Integer[n];
        for (int i = 0; i < n; i++) { unitOrder[i] = i; slotOrder[i] = i; }

        // Cavalry is assigned to the outer wings first, rather than being packed
        // into the same depth lane as infantry. This is only the automatic preset:
        // callers may still override any member's slot with an explicit order.
        List<Integer> cavalry = new ArrayList<>();
        List<Integer> remainingUnits = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (roleGroup(roles.get(i)) == 4) cavalry.add(i);
            else remainingUnits.add(i);
        }
        List<Integer> flankSlots = new ArrayList<>(Arrays.asList(slotOrder));
        flankSlots.sort(Comparator.<Integer>comparingDouble(i -> -Math.abs(slots.get(i).x()))
                .thenComparingDouble(i -> -slots.get(i).z())
                .thenComparingDouble(i -> slots.get(i).x()));
        cavalry.sort(Comparator.<Integer>comparingDouble(i -> currentX(currentLocal, i))
                .thenComparingInt(Integer::intValue));
        int[] res = new int[n];
        boolean[] used = new boolean[n];
        int cavalryCount = Math.min(cavalry.size(), n);
        for (int k = 0; k < cavalryCount; k++) {
            int slot = flankSlots.get(k);
            res[cavalry.get(k)] = slot;
            used[slot] = true;
        }

        List<Integer> freeSlots = new ArrayList<>();
        for (int i = 0; i < n; i++) if (!used[i]) freeSlots.add(i);
        freeSlots.sort(Comparator.<Integer>comparingDouble(i -> -slots.get(i).z())
                .thenComparingDouble(i -> slots.get(i).x()));
        remainingUnits.sort(Comparator.<Integer>comparingInt(i -> roleGroup(roles.get(i)))
                .thenComparingDouble(i -> currentX(currentLocal, i))
                .thenComparingInt(Integer::intValue));
        for (int k = 0; k < remainingUnits.size(); k++)
            res[remainingUnits.get(k)] = freeSlots.get(k);
        return res;
    }

    private static double currentX(List<double[]> currentLocal, int index) {
        if (currentLocal == null || index >= currentLocal.size()) return 0.0;
        double[] position = currentLocal.get(index);
        return position != null && position.length > 0 && Double.isFinite(position[0])
                ? position[0] : 0.0;
    }

    /** Automatic tactical grouping; unknown/custom roles remain unconstrained. */
    private static int roleGroup(String role) {
        if (role == null) return 5;
        return switch (role.trim().toLowerCase(Locale.ROOT)) {
            case "melee" -> 0;
            case "ranged" -> 1;
            case "support" -> 2;
            case "siege" -> 3;
            case "cavalry" -> 4;
            default -> 5;
        };
    }
}
