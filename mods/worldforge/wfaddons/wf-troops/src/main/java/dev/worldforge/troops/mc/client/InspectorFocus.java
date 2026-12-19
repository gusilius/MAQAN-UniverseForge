package dev.worldforge.troops.mc.client;

import java.util.List;
import java.util.function.Predicate;

/**
 * UI-only inspection target. It is deliberately independent from CommandSelection:
 * changing the inspected participant can never change command recipients.
 */
final class InspectorFocus {
    private String id = "";
    private String selectionSignature = "";

    String id() { return id; }

    void focus(String entityId, List<String> selectedIds) {
        if (entityId == null || entityId.isBlank()) return;
        id = entityId;
        selectionSignature = signature(selectedIds);
    }

    String update(List<String> selectedIds, String playerId, String commanderId,
                  Predicate<String> isAvailable) {
        String signature = signature(selectedIds);
        if (!signature.equals(selectionSignature) || id.isBlank()
                || isAvailable == null || !isAvailable.test(id)) {
            List<String> ids = selectedIds == null ? List.of() : selectedIds;
            id = ids.size() == 1 ? ids.get(0)
                    : playerId != null && ids.contains(playerId) ? playerId
                    : commanderId != null && !commanderId.isBlank() && ids.contains(commanderId)
                        ? commanderId
                    : !ids.isEmpty() ? ids.get(0)
                    : playerId == null ? "" : playerId;
            selectionSignature = signature;
        }
        return id;
    }

    private static String signature(List<String> ids) {
        return ids == null ? "" : ids.stream().filter(id -> id != null && !id.isBlank())
                .distinct().sorted().collect(java.util.stream.Collectors.joining("|"));
    }
}
