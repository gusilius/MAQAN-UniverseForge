package dev.worldforge.troops.mc.client;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Ephemeral command selection. A persistent squad is one selectable object and a
 * standalone/individually-picked participant is another. This model never edits
 * canonical roster membership; it only records recipients for the next command.
 */
final class CommandSelection {
    private final Map<String, List<String>> squads = new LinkedHashMap<>();
    private final Set<String> individuals = new LinkedHashSet<>();

    void clear() {
        squads.clear();
        individuals.clear();
    }

    void selectIndividual(String id, boolean additive) {
        if (id == null || id.isBlank()) return;
        if (!additive) clear();
        if (additive && !individuals.remove(id)) {
            if (entityCount() < 200) individuals.add(id);
        } else if (!additive) {
            individuals.add(id);
        }
    }

    void applyResolved(String squadId, List<String> memberIds, int mode) {
        List<String> ids = memberIds == null ? List.of() : memberIds.stream()
                .filter(id -> id != null && !id.isBlank()).distinct().limit(200).toList();
        boolean isSquad = squadId != null && !squadId.isBlank();
        String key = isSquad ? squadId : (ids.isEmpty() ? "" : ids.get(0));
        if (key.isBlank()) return;
        if (mode == 0) clear();
        if (isSquad) {
            if (mode == 1 && squads.containsKey(key)) {
                squads.remove(key);
                return;
            }
            if (mode == 1 && individuals.contains(key)) {
                individuals.remove(key);
                return;
            }
            if (squads.containsKey(key)) return;
            if (entityCount() + ids.size() > 200) return;
            squads.put(key, List.copyOf(ids));
            individuals.removeAll(ids);
        } else {
            if (mode == 1) {
                if (!individuals.remove(key) && entityCount() < 200) individuals.add(key);
            } else if (entityCount() < 200) {
                individuals.add(key);
            }
        }
    }

    List<String> squadIds() { return List.copyOf(squads.keySet()); }
    List<String> individualIds() { return List.copyOf(individuals); }
    Map<String, List<String>> squads() { return Map.copyOf(squads); }

    List<String> entityIds() {
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (List<String> members : squads.values()) ids.addAll(members);
        ids.addAll(individuals);
        return ids.stream().limit(200).toList();
    }

    int objectCount() { return squads.size() + individuals.size(); }
    boolean isEmpty() { return squads.isEmpty() && individuals.isEmpty(); }

    private int entityCount() {
        int count = individuals.size();
        for (List<String> members : squads.values()) count += members.size();
        return count;
    }
}
