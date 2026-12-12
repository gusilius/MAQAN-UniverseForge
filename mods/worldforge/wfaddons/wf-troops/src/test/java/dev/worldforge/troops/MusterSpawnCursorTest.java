package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MusterSpawnCursorTest {
    @Test
    void scanCursorWrapsWithoutStarvingLaterParticipants() {
        int size = 5;
        int cursor = 0;
        int[] firstPass = new int[2];
        for (int i = 0; i < firstPass.length; i++) {
            firstPass[i] = cursor;
            cursor = MusterSpawnCursor.advance(cursor, size);
        }
        assertArrayEquals(new int[]{0, 1}, firstPass);

        int[] secondPass = new int[2];
        for (int i = 0; i < secondPass.length; i++) {
            secondPass[i] = cursor;
            cursor = MusterSpawnCursor.advance(cursor, size);
        }
        assertArrayEquals(new int[]{2, 3}, secondPass);
        assertEquals(4, cursor);
        assertEquals(0, MusterSpawnCursor.advance(cursor, size));
    }

    @Test
    void normalizesCursorAfterPlanShapeChangesAndRejectsEmptyPlans() {
        assertEquals(1, MusterSpawnCursor.normalize(6, 5));
        assertEquals(4, MusterSpawnCursor.normalize(-1, 5));
        assertThrows(IllegalArgumentException.class, () -> MusterSpawnCursor.normalize(0, 0));
        assertThrows(IllegalArgumentException.class, () -> MusterSpawnCursor.advance(0, -1));
    }
}
