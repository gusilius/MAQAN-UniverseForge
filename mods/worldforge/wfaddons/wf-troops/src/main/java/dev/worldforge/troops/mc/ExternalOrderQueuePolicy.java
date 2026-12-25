package dev.worldforge.troops.mc;

/** Shared validation rules for bounded, durable external-mob order queues. */
final class ExternalOrderQueuePolicy {
    static final int MAX_QUEUED_ORDERS = 32;

    private ExternalOrderQueuePolicy() { }

    static boolean validCoordinates(double x, double z) {
        return Double.isFinite(x) && Double.isFinite(z);
    }

    static boolean canAppend(boolean hasActiveOrder, int queuedCount) {
        return queuedCount >= 0 && (!hasActiveOrder || queuedCount < MAX_QUEUED_ORDERS);
    }

    static boolean validPersistedOrder(int kindOrdinal, int kindCount, int stopOrdinal,
            double x, double z) {
        return kindOrdinal >= 0 && kindOrdinal < kindCount && kindOrdinal != stopOrdinal
                && validCoordinates(x, z);
    }
}
