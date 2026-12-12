package dev.worldforge.troops;

/**
 * Deterministic circular scan helpers for large staged muster plans.
 * Cursor state is intentionally ephemeral; the muster ledger remains authoritative.
 */
public final class MusterSpawnCursor {
    private MusterSpawnCursor() {}

    public static int normalize(int cursor, int size) {
        if (size <= 0) throw new IllegalArgumentException("spawn plan must not be empty");
        return Math.floorMod(cursor, size);
    }

    public static int advance(int cursor, int size) {
        return (normalize(cursor, size) + 1) % size;
    }
}
