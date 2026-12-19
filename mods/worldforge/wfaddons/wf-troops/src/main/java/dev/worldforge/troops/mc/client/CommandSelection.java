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
    record Snapshot(Map<String, List<String>> squads, List<String> individuals) {
        Snapshot {
            Map<String, List<String>> copy = new LinkedHashMap<>();
            if (squads != null) squads.forEach((id, members) ->
                    copy.put(id, members == null ? List.of() : List.copyOf(members)));
            squads = Map.copyOf(copy);
            individuals = individuals == null ? List.of() : List.copyOf(individuals);
        }
    }

    private final Map<String, List<String>> squads = new LinkedHashMap<>();
    private final Set<String> individuals = new LinkedHashSet<>();

    void clear() {
        squads.clear();
        individuals.clear();
    }

    void replaceIndividuals(List<String> ids) {
        clear();
        if (ids == null) return;
        for (String id : ids) {
            if (id == null || id.isBlank() || entityCount() >= 200) continue;
            individuals.add(id);
        }
    }

    void removeIndividual(String id) {
        if (id != null && !id.isBlank()) individuals.remove(id);
    }

    void addIndividuals(List<String> ids) {
        if (ids == null) return;
        for (String id : ids) {
            if (id == null || id.isBlank() || individuals.contains(id) || isSquadMember(id)
                    || entityCount() >= 200) continue;
            individuals.add(id);
        }
    }

    void selectIndividual(String id, boolean additive) {
        if (id == null || id.isBlank()) return;
        if (!additive) {
            clear();
            individuals.add(id);
            return;
        }

        // Explicitly Shift-clicking one member of a selected squad changes only
        // the temporary command selection: the remaining loaded members become
        // individual recipients. The canonical squad roster is never modified.
        String containingSquad = null;
        List<String> containingMembers = List.of();
        for (Map.Entry<String, List<String>> entry : squads.entrySet()) {
            if (entry.getValue().contains(id)) {
                containingSquad = entry.getKey();
                containingMembers = entry.getValue();
                break;
            }
        }
        if (containingSquad != null) {
            squads.remove(containingSquad);
            // Convert the whole temporary squad selection into individual recipients.
            // The clicked member is included: Shift-click changes selection granularity,
            // it must not silently discard the other selected soldiers.
            for (String memberId : containingMembers) {
                if (memberId != null && !memberId.isBlank()
                        && (individuals.contains(memberId) || entityCount() < 200))
                    individuals.add(memberId);
            }
            return;
        }

        if (!individuals.remove(id) && entityCount() < 200) individuals.add(id);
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
            if (entityCount() + ids.stream().filter(id -> !individuals.contains(id)).count() > 200) return;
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

    Snapshot snapshot() { return new Snapshot(squads, new ArrayList<>(individuals)); }

    void restore(Snapshot snapshot) {
        clear();
        if (snapshot == null) return;
        for (Map.Entry<String, List<String>> entry : snapshot.squads().entrySet()) {
            if (entityCount() + entry.getValue().size() > 200) break;
            squads.put(entry.getKey(), entry.getValue());
        }
        for (String id : snapshot.individuals()) {
            if (entityCount() >= 200) break;
            if (!isSquadMember(id)) individuals.add(id);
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
    int squadCount() { return squads.size(); }
    int individualCount() { return individuals.size(); }
    boolean isEmpty() { return squads.isEmpty() && individuals.isEmpty(); }

    private boolean isSquadMember(String id) {
        for (List<String> members : squads.values()) if (members.contains(id)) return true;
        return false;
    }

    private int entityCount() {
        int count = individuals.size();
        for (List<String> members : squads.values()) count += members.size();
        return count;
    }
}
