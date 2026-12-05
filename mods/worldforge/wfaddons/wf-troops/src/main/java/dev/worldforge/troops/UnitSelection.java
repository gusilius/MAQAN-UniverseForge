package dev.worldforge.troops;

import java.util.*;

/**
 * Выделение мышкой, как в RTS: клик, рамка, Shift - добавить/убрать, двойной клик - все того же типа на экране, Ctrl+цифра - группа, цифра - вызвать группу.
 * Работает с экранными прямоугольниками: ключи - UUID, координаты - уже спроецированные позиции на экране.
 */
public final class UnitSelection {
    public record Screen(String id, String type, double x, double y, double radius, boolean visible) {}

    private final LinkedHashSet<String> selected = new LinkedHashSet<>();
    private final Map<Integer, List<String>> groups = new HashMap<>();
    private String lastClick = ""; private long lastClickMs;
    public static final long DOUBLE_MS = 350;

    public Set<String> selected() { return Collections.unmodifiableSet(selected); }
    public boolean isSelected(String id) { return id != null && selected.contains(id); }
    public void clear() { selected.clear(); }
    public void set(Collection<String> ids) {
        selected.clear();
        if (ids != null) for (String id : ids) if (id != null && !id.isBlank()) selected.add(id);
    }

    private static boolean valid(Screen s) {
        return s != null && s.id() != null && !s.id().isBlank()
                && s.type() != null && !s.type().isBlank()
                && Double.isFinite(s.x()) && Double.isFinite(s.y())
                && Double.isFinite(s.radius()) && s.radius() >= 0;
    }

    private static Screen nearest(List<Screen> all, double mx, double my) {
        Screen best = null; double bd = Double.MAX_VALUE;
        if (all == null || !Double.isFinite(mx) || !Double.isFinite(my)) return null;
        for (Screen s : all) {
            if (!valid(s) || !s.visible()) continue;
            double d = Math.hypot(s.x() - mx, s.y() - my);
            if (d <= Math.max(s.radius(), 8) && d < bd) { bd = d; best = s; }
        }
        return best;
    }

    /** Клик. Возвращает true, если попали по солдату. */
    public boolean click(List<Screen> all, double mx, double my, boolean shift, long nowMs) {
        if (all == null || !Double.isFinite(mx) || !Double.isFinite(my) || nowMs < 0) return false;
        Screen hit = nearest(all, mx, my);
        if (hit == null) {
            lastClick = "";
            lastClickMs = 0;
            if (!shift) selected.clear();
            return false;
        }
        // A modifier-click is a toggle operation, not the first half of a
        // double-click gesture. Reset the gesture so the next ordinary click
        // cannot unexpectedly select every unit of the same type.
        if (shift) {
            lastClick = "";
            lastClickMs = 0;
            if (!selected.remove(hit.id())) selected.add(hit.id());
            return true;
        }
        if (hit.id().equals(lastClick) && nowMs >= lastClickMs && nowMs - lastClickMs <= DOUBLE_MS) {
            selected.clear();
            for (Screen s : all) if (valid(s) && s.visible() && s.type().equals(hit.type())) selected.add(s.id());
            lastClick = "";
            lastClickMs = 0;
            return true;
        }
        lastClick = hit.id();
        lastClickMs = nowMs;
        selected.clear();
        selected.add(hit.id());
        return true;
    }

    /** Рамка: все видимые внутри прямоугольника. Слишком маленькая рамка считается кликом. */
    public int box(List<Screen> all, double x1, double y1, double x2, double y2, boolean shift) {
        if (all == null || !Double.isFinite(x1) || !Double.isFinite(y1)
                || !Double.isFinite(x2) || !Double.isFinite(y2)) return 0;
        double minX = Math.min(x1, x2), maxX = Math.max(x1, x2), minY = Math.min(y1, y2), maxY = Math.max(y1, y2);
        if (!shift) selected.clear();
        int n = 0;
        Set<String> matched = new HashSet<>();
        for (Screen s : all) {
            if (!valid(s) || !s.visible() || !matched.add(s.id())) continue;
            // A projected unit occupies a screen-space footprint, not a single pixel.
            // Select it when that footprint intersects the drag rectangle, even if
            // its projected center lies just outside the marquee.
            double nearestX = Math.max(minX, Math.min(maxX, s.x()));
            double nearestY = Math.max(minY, Math.min(maxY, s.y()));
            double dx = s.x() - nearestX;
            double dy = s.y() - nearestY;
            double radius = Math.max(0.0D, s.radius());
            if (dx * dx + dy * dy > radius * radius) continue;
            if (shift && !selected.remove(s.id())) selected.add(s.id());
            else if (!shift) selected.add(s.id());
            n++;
        }
        return n;
    }

    public static boolean isBox(double x1, double y1, double x2, double y2) {
        return Double.isFinite(x1) && Double.isFinite(y1) && Double.isFinite(x2) && Double.isFinite(y2)
                && (Math.abs(x2 - x1) > 5 || Math.abs(y2 - y1) > 5);
    }

    public void saveGroup(int n) { if (n >= 1 && n <= 9) groups.put(n, new ArrayList<>(selected)); }

    /** Вызов группы; fallback - тех, кого уже нет в живых (alive), выкидываем. */
    public boolean recallGroup(int n, Set<String> alive) {
        if (n < 1 || n > 9 || alive == null) return false;
        List<String> g = groups.get(n);
        if (g == null) return false;
        g.retainAll(alive);
        selected.clear(); selected.addAll(g);
        return !g.isEmpty();
    }

    public void retain(Set<String> alive) {
        if (alive == null) { selected.clear(); groups.clear(); return; }
        selected.retainAll(alive);
        for (List<String> group : groups.values()) group.removeIf(id -> !alive.contains(id));
    }
}
