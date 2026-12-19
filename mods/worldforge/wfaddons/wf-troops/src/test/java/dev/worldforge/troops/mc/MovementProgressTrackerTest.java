package dev.worldforge.troops.mc;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MovementProgressTrackerTest {
    @Test
    void distinguishesMovementFromWaitingAndStalling() {
        MovementProgressTracker tracker = new MovementProgressTracker(0.15D, 40L);

        assertEquals(MovementProgressTracker.State.INITIALIZED, tracker.update(0.0D, 0.0D, 1L));
        assertEquals(MovementProgressTracker.State.WAITING, tracker.update(0.02D, 0.0D, 20L));
        assertEquals(MovementProgressTracker.State.STALLED, tracker.update(0.02D, 0.0D, 41L));
        assertEquals(MovementProgressTracker.State.WAITING, tracker.update(0.02D, 0.0D, 42L));
        assertEquals(MovementProgressTracker.State.STALLED, tracker.update(0.02D, 0.0D, 81L));
    }

    @Test
    void movementResetsTheStallWindow() {
        MovementProgressTracker tracker = new MovementProgressTracker(0.15D, 40L);

        tracker.update(0.0D, 0.0D, 1L);
        assertEquals(MovementProgressTracker.State.MOVED, tracker.update(0.2D, 0.0D, 2L));
        assertEquals(MovementProgressTracker.State.WAITING, tracker.update(0.2D, 0.0D, 40L));
        assertEquals(MovementProgressTracker.State.STALLED, tracker.update(0.2D, 0.0D, 42L));
    }

    @Test
    void rejectsInvalidThresholdsAndSamples() {
        assertThrows(IllegalArgumentException.class, () -> new MovementProgressTracker(0.0D, 40L));
        MovementProgressTracker tracker = new MovementProgressTracker(0.15D, 40L);
        assertThrows(IllegalArgumentException.class, () -> tracker.update(Double.NaN, 0.0D, 1L));
        assertThrows(IllegalArgumentException.class, () -> tracker.update(0.0D, 0.0D, -1L));
    }
}
