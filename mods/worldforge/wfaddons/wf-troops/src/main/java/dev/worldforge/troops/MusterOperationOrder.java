package dev.worldforge.troops;

import java.util.List;

/** Deterministic round-robin cursor for fair scheduling of pending army deployments. */
public final class MusterOperationOrder {
    private MusterOperationOrder() {}

    /**
     * Returns the index immediately after the last served operation. If that
     * operation is no longer pending, scheduling safely restarts at index zero.
     */
    public static int nextIndex(List<String> operationIds, String lastServedId) {
        if (operationIds == null || operationIds.isEmpty()) return 0;
        if (lastServedId != null && !lastServedId.isBlank()) {
            for (int i = 0; i < operationIds.size(); i++) {
                if (lastServedId.equals(operationIds.get(i))) return (i + 1) % operationIds.size();
            }
        }
        return 0;
    }
}
