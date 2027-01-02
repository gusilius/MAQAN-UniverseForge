package dev.worldforge.mod.client;

/**
 * Aspect-preserving political atlas viewport.
 *
 * The map fills the usable screen area instead of shrinking into a small
 * letterboxed rectangle. Excess map edges are intentionally clipped by the
 * screen viewport; zooming out remains available to inspect the whole world.
 */
public final class MapViewportFit {
    private MapViewportFit() {}

    public record Result(double zoom, double x, double y) {
        public Result {
            if (!Double.isFinite(zoom) || zoom <= 0.0
                    || !Double.isFinite(x) || !Double.isFinite(y))
                throw new IllegalArgumentException("invalid map viewport transform");
        }
    }

    public static Result calculate(int screenWidth, int screenHeight,
                                   int mapWidth, int mapHeight,
                                   int topReserve, int bottomReserve,
                                   int horizontalInset, boolean immersive) {
        if (screenWidth <= 0 || screenHeight <= 0 || mapWidth <= 0 || mapHeight <= 0
                || topReserve < 0 || bottomReserve < 0 || horizontalInset < 0)
            throw new IllegalArgumentException("invalid map viewport dimensions");
        int left = immersive ? 0 : horizontalInset;
        int right = immersive ? screenWidth : Math.max(left + 1, screenWidth - horizontalInset);
        int top = immersive ? 0 : Math.min(screenHeight - 1, topReserve);
        int bottom = immersive ? screenHeight
                : Math.max(top + 1, screenHeight - bottomReserve);
        double availableWidth = Math.max(1, right - left);
        double availableHeight = Math.max(1, bottom - top);
        // Cover, not contain: the cartography reaches every edge of the viewport.
        double zoom = Math.max(availableWidth / mapWidth, availableHeight / mapHeight);
        double x = left + (availableWidth - mapWidth * zoom) * 0.5;
        double y = top + (availableHeight - mapHeight * zoom) * 0.5;
        return new Result(zoom, x, y);
    }
}
