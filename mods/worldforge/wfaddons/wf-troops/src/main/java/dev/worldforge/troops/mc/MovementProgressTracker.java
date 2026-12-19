package dev.worldforge.troops.mc;

/**
 * Small per-order progress monitor. It is deliberately independent of entity AI:
 * callers decide how to replan or report a stalled command.
 */
final class MovementProgressTracker {
    enum State { INITIALIZED, MOVED, WAITING, STALLED }

    private final double movementThresholdSquared;
    private final long stallTicks;
    private double lastX = Double.NaN;
    private double lastZ = Double.NaN;
    private long lastProgressTick = Long.MIN_VALUE;

    MovementProgressTracker(double movementThreshold, long stallTicks) {
        if (!Double.isFinite(movementThreshold) || movementThreshold <= 0.0D || stallTicks <= 0L) {
            throw new IllegalArgumentException("Progress thresholds must be positive");
        }
        this.movementThresholdSquared = movementThreshold * movementThreshold;
        this.stallTicks = stallTicks;
    }

    State update(double x, double z, long tick) {
        if (!Double.isFinite(x) || !Double.isFinite(z) || tick < 0L) {
            throw new IllegalArgumentException("Position and tick must be valid");
        }
        if (lastProgressTick == Long.MIN_VALUE) {
            lastX = x;
            lastZ = z;
            lastProgressTick = tick;
            return State.INITIALIZED;
        }
        double dx = x - lastX;
        double dz = z - lastZ;
        if (dx * dx + dz * dz >= movementThresholdSquared) {
            lastX = x;
            lastZ = z;
            lastProgressTick = tick;
            return State.MOVED;
        }
        if (tick - lastProgressTick >= stallTicks) {
            lastX = x;
            lastZ = z;
            lastProgressTick = tick;
            return State.STALLED;
        }
        return State.WAITING;
    }
}
