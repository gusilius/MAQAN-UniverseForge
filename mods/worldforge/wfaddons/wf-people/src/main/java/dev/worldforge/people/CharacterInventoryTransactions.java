package dev.worldforge.people;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * Write-ahead transaction for one Character-to-container item movement.
 * The destination commit is persisted before the source debit; recovery completes
 * a missing debit or discards an uncommitted prepare marker without guessing.
 */
public final class CharacterInventoryTransactions {
    @FunctionalInterface public interface Persister { boolean persist(Character character); }

    private static final String PREPARED = "PREPARED";
    private static final String DESTINATION_COMMITTED = "DESTINATION_COMMITTED";
    private static final String SOURCE_COMMITTED = "SOURCE_COMMITTED";
    private static final String BOTH_COMMITTED = "BOTH_COMMITTED";

    private CharacterInventoryTransactions() { }


    /**
     * Storage-aware entry point: both endpoints remain leased and transaction-pinned
     * through prepare, item mutation, durable commit and marker cleanup.
     */
    public static boolean executeExactStorageAware(String transactionId, CharacterAuthority authority,
                                                   Character owner, Character actor, String containerId,
                                                   String itemId, String data, int sourceSlot, int amount,
                                                   boolean deposit, Persister persister) {
        return executeExact(transactionId, authority, owner, actor, containerId, itemId,
                data, sourceSlot, amount, deposit, persister);
    }

    public static boolean executeExact(String transactionId, CharacterAuthority authority,
                                       Character owner, Character actor, String containerId,
                                       String itemId, String data, int sourceSlot, int amount,
                                       boolean deposit, Persister persister) {
        Objects.requireNonNull(authority); Objects.requireNonNull(owner);
        Objects.requireNonNull(actor); Objects.requireNonNull(persister);
        if (owner.globalId == null || actor.globalId == null
                || owner.globalId.isBlank() || actor.globalId.isBlank()) return false;
        boolean[] result = {false};
        CharacterAccessService.mutateGlobals(authority, java.util.List.of(owner.globalId, actor.globalId), people -> {
            Character canonicalOwner = people.get(owner.globalId);
            Character canonicalActor = people.get(actor.globalId);
            if (canonicalOwner != owner || canonicalActor != actor) return;
            result[0] = executeExactPinned(transactionId, authority, canonicalOwner, canonicalActor,
                    containerId, itemId, data, sourceSlot, amount, deposit, persister);
        });
        return result[0];
    }

    private static boolean executeExactPinned(String transactionId, CharacterAuthority authority,
                                              Character owner, Character actor, String containerId,
                                              String itemId, String data, int sourceSlot, int amount,
                                              boolean deposit, Persister persister) {
        if (transactionId == null || transactionId.isBlank() || amount < 1 || !actor.alive
                || !CharacterInventory.canAccessContainer(owner, containerId, actor)
                || CharacterInventory.hasPendingTransfer(owner)
                || CharacterInventory.hasPendingTransfer(actor)) return false;

        Character source = deposit ? actor : owner;
        Character destination = deposit ? owner : actor;
        CharacterRegistry sourceRegistry = authority.registryForGlobal(source.globalId);
        CharacterRegistry destinationRegistry = authority.registryForGlobal(destination.globalId);
        if (sourceRegistry == null || destinationRegistry == null) return false;

        String markerKey = CharacterInventory.transferMarkerKey(transactionId);
        if (CharacterInventory.transferMarker(source, markerKey) != null
                || (destination != source && CharacterInventory.transferMarker(destination, markerKey) != null))
            return false;

        Map<String, Object> common = new LinkedHashMap<>();
        common.put("transaction_id", transactionId);
        common.put("operation", deposit ? "deposit" : "withdraw");
        common.put("source_global_id", source.globalId);
        common.put("destination_global_id", destination.globalId);
        common.put("owner_global_id", owner.globalId);
        common.put("container_id", containerId);
        common.put("item_id", itemId);
        common.put("item_data", data == null ? "" : data);
        common.put("source_slot", deposit ? sourceSlot : -1);
        common.put("amount", amount);

        if (source == destination) {
            Map<String, Object> before = new LinkedHashMap<>(source.props);
            CharacterInventory.putTransferMarker(source, markerKey, marker(common, "both", PREPARED));
            authority.noteInventoryTransfer(transactionId, source.globalId, destination.globalId);
            if (!persister.persist(source)) return false;
            if (!mutate(owner, actor, containerId, itemId, data, sourceSlot, amount, deposit)) {
                restore(source, before);
                authority.clearInventoryTransfer(transactionId);
                persister.persist(source);
                return false;
            }
            CharacterInventory.putTransferMarker(source, markerKey, marker(common, "both", BOTH_COMMITTED));
            if (!persister.persist(source)) return false;
            CharacterInventory.removeTransferMarker(source, markerKey);
            authority.clearInventoryTransfer(transactionId);
            persister.persist(source); // Cleanup-only failure is recovered by startup.
            return true;
        }

        Map<String, Object> sourceBefore = new LinkedHashMap<>(source.props);
        Map<String, Object> destinationBefore = new LinkedHashMap<>(destination.props);
        CharacterInventory.putTransferMarker(source, markerKey, marker(common, "source", PREPARED));
        CharacterInventory.putTransferMarker(destination, markerKey, marker(common, "destination", PREPARED));
        authority.noteInventoryTransfer(transactionId, source.globalId, destination.globalId);
        // PREPARED is durable before either inventory changes. A partial prepare is safe to discard.
        if (!persister.persist(source)) return false;

        if (!mutate(owner, actor, containerId, itemId, data, sourceSlot, amount, deposit)) {
            restore(source, sourceBefore);
            restore(destination, destinationBefore);
            authority.clearInventoryTransfer(transactionId);
            persister.persist(source);
            return false;
        }

        // Both phases are changed in memory before the destination-first registry save.
        // If the source file is not reached, its disk copy still says PREPARED and recovery
        // will debit it exactly once using the already committed destination marker.
        CharacterInventory.putTransferMarker(destination, markerKey,
                marker(common, "destination", DESTINATION_COMMITTED));
        CharacterInventory.putTransferMarker(source, markerKey,
                marker(common, "source", SOURCE_COMMITTED));
        if (!persister.persist(source)) return false;

        CharacterInventory.removeTransferMarker(source, markerKey);
        CharacterInventory.removeTransferMarker(destination, markerKey);
        authority.clearInventoryTransfer(transactionId);
        persister.persist(source); // The item movement itself is already durably committed.
        return true;
    }

    private static boolean mutate(Character owner, Character actor, String containerId,
                                  String itemId, String data, int slot, int amount, boolean deposit) {
        return deposit
                ? CharacterInventory.depositExact(owner, containerId, actor, itemId, data, slot, amount)
                : CharacterInventory.withdrawExact(owner, containerId, actor, itemId, data, amount);
    }

    private static void restore(Character person, Map<String, Object> snapshot) {
        person.props.clear();
        person.props.putAll(snapshot);
    }

    private static Map<String, Object> marker(Map<String, Object> common, String role, String phase) {
        Map<String, Object> result = new LinkedHashMap<>(common);
        result.put("role", role);
        result.put("phase", phase);
        return result;
    }

    private static final java.util.List<String> TRANSACTION_FIELDS = java.util.List.of(
            "transaction_id", "operation", "source_global_id", "destination_global_id",
            "owner_global_id", "container_id", "item_id", "item_data", "source_slot", "amount");

    private static Map<String, Object> transactionHeader(Map<String, Object> marker) {
        Map<String, Object> header = new LinkedHashMap<>();
        for (String field : TRANSACTION_FIELDS) header.put(field, marker.get(field));
        return header;
    }

    /** Validate marker provenance before recovery is allowed to mutate either endpoint. */
    private static boolean validMarker(String propertyKey, Map<String, Object> marker,
                                       Character person, String role, Map<String, Character> people) {
        Object tx = marker.get("transaction_id");
        Object operation = marker.get("operation");
        Object sourceRaw = marker.get("source_global_id");
        Object destinationRaw = marker.get("destination_global_id");
        Object ownerRaw = marker.get("owner_global_id");
        Object containerRaw = marker.get("container_id");
        Object itemRaw = marker.get("item_id");
        Object dataRaw = marker.get("item_data");
        Object slotRaw = marker.get("source_slot");
        Object amountRaw = marker.get("amount");
        if (!(tx instanceof String transactionId) || transactionId.isBlank()
                || !propertyKey.equals(CharacterInventory.transferMarkerKey(transactionId))
                || !(operation instanceof String op)
                || !(sourceRaw instanceof String sourceId)
                || !(destinationRaw instanceof String destinationId)
                || !(ownerRaw instanceof String ownerId)
                || !(containerRaw instanceof String containerId)
                || !(itemRaw instanceof String itemId)
                || !(dataRaw instanceof String data)
                || !(slotRaw instanceof Number slotNumber)
                || !(amountRaw instanceof Number amountNumber)) return false;

        long rawSlot = slotNumber.longValue();
        long amount = amountNumber.longValue();
        if (slotNumber.doubleValue() != rawSlot || amountNumber.doubleValue() != amount
                || rawSlot < -1 || rawSlot > 35 || amount < 1 || amount > Integer.MAX_VALUE
                || !containerId.matches("[a-z0-9_.-]{1,96}")) return false;
        int sourceSlot = (int) rawSlot;
        try {
            if (!java.util.UUID.fromString(sourceId).toString().equals(sourceId)
                    || !java.util.UUID.fromString(destinationId).toString().equals(destinationId)
                    || !java.util.UUID.fromString(ownerId).toString().equals(ownerId)) return false;
            new CharacterInventory.Item(itemId, 1, data, "deposit".equals(op) ? sourceSlot : -1);
        } catch (RuntimeException invalid) {
            return false;
        }

        Character source = people.get(sourceId);
        Character destination = people.get(destinationId);
        Character owner = people.get(ownerId);
        if (source == null || destination == null || owner == null
                || !source.globalId.equals(sourceId)
                || !destination.globalId.equals(destinationId)
                || !owner.globalId.equals(ownerId)) return false;

        if ("deposit".equals(op)) {
            if (!ownerId.equals(destinationId) || sourceSlot < 0 || sourceSlot > 35) return false;
        } else if ("withdraw".equals(op)) {
            if (!ownerId.equals(sourceId) || sourceSlot != -1) return false;
        } else return false;

        String phase = String.valueOf(marker.get("phase"));
        return switch (role) {
            case "source" -> person == source
                    && (PREPARED.equals(phase) || SOURCE_COMMITTED.equals(phase));
            case "destination" -> person == destination
                    && (PREPARED.equals(phase) || DESTINATION_COMMITTED.equals(phase));
            case "both" -> person == source && source == destination
                    && (PREPARED.equals(phase) || BOTH_COMMITTED.equals(phase));
            default -> false;
        };
    }

    /** Reconcile sparse UUID transaction entries without scanning or materializing the world population. */
    public static boolean reconcile(CharacterAuthority authority, Persister persister) {
        Objects.requireNonNull(authority);
        Objects.requireNonNull(persister);
        // A malformed marker is not represented in the UUID transaction index. Never report
        // recovery success while such durable state remains attached to a canonical Character.
        if (authority.hasMalformedInventoryTransferMarkers()) return false;
        for (CharacterAuthority.InventoryTransfer transfer : authority.pendingInventoryTransfers()) {
            String transactionId = transfer.transactionId();
            String sourceId = transfer.sourceGlobalId();
            String destinationId = transfer.destinationGlobalId();
            String key = CharacterInventory.transferMarkerKey(transactionId);
            final boolean[] valid = {true};
            try {
                CharacterAccessService.mutateScoped(authority, null,
                        java.util.List.of(sourceId, destinationId), people -> {
                    Character source = people.get(sourceId);
                    Character destination = people.get(destinationId);
                    Map<String, Object> sourceMarker = markerRecord(source, key);
                    Map<String, Object> destinationMarker = source == destination
                            ? null : markerRecord(destination, key);
                    if (source == destination) {
                        if (sourceMarker == null) return false;
                        if (!validMarker(key, sourceMarker, source, "both", people)) {
                            valid[0] = false;
                            return false;
                        }
                        CharacterInventory.removeTransferMarker(source, key);
                        if (!persister.persist(source)) valid[0] = false;
                        return true;
                    }
                    if (sourceMarker == null && destinationMarker == null) return false;
                    if (sourceMarker != null && !validMarker(key, sourceMarker, source, "source", people)) {
                        valid[0] = false;
                        return false;
                    }
                    if (destinationMarker != null
                            && !validMarker(key, destinationMarker, destination, "destination", people)) {
                        valid[0] = false;
                        return false;
                    }
                    Map<String, Object> header = transactionHeader(sourceMarker != null
                            ? sourceMarker : destinationMarker);
                    if (sourceMarker != null && destinationMarker != null
                            && !header.equals(transactionHeader(destinationMarker))) {
                        valid[0] = false;
                        return false;
                    }

                    String destinationPhase = destinationMarker == null
                            ? "" : String.valueOf(destinationMarker.get("phase"));
                    String sourcePhase = sourceMarker == null
                            ? "" : String.valueOf(sourceMarker.get("phase"));
                    if (DESTINATION_COMMITTED.equals(destinationPhase)) {
                        if (sourceMarker != null && PREPARED.equals(sourcePhase)) {
                            if (!CharacterInventory.completeTransferSourceDebit(source, sourceMarker)) {
                                valid[0] = false;
                                return false;
                            }
                            sourceMarker.put("phase", SOURCE_COMMITTED);
                            CharacterInventory.putTransferMarker(source, key, sourceMarker);
                            if (!persister.persist(source)) valid[0] = false;
                        } else if (sourceMarker != null && !SOURCE_COMMITTED.equals(sourcePhase)) {
                            valid[0] = false;
                            return false;
                        }
                        if (sourceMarker != null) {
                            CharacterInventory.removeTransferMarker(source, key);
                            if (!persister.persist(source)) valid[0] = false;
                        }
                        if (destinationMarker != null) {
                            CharacterInventory.removeTransferMarker(destination, key);
                            if (!persister.persist(destination)) valid[0] = false;
                        }
                        return true;
                    }
                    if (SOURCE_COMMITTED.equals(sourcePhase) && destinationMarker == null) {
                        CharacterInventory.removeTransferMarker(source, key);
                        if (!persister.persist(source)) valid[0] = false;
                        return true;
                    }
                    if ((sourceMarker == null || PREPARED.equals(sourcePhase))
                            && (destinationMarker == null || PREPARED.equals(destinationPhase))) {
                        if (sourceMarker != null) {
                            CharacterInventory.removeTransferMarker(source, key);
                            if (!persister.persist(source)) valid[0] = false;
                        }
                        if (destinationMarker != null) {
                            CharacterInventory.removeTransferMarker(destination, key);
                            if (!persister.persist(destination)) valid[0] = false;
                        }
                        return true;
                    }
                    valid[0] = false;
                    return false;
                });
            } catch (RuntimeException | Error failure) {
                return false;
            }
            if (!valid[0]) return false;
            authority.clearInventoryTransfer(transactionId);
        }
        return true;
    }

    private static Map<String, Object> markerRecord(Character person, String key) {
        if (!person.props.containsKey(key)) return null;
        Object raw = CharacterInventory.transferMarker(person, key);
        if (!(raw instanceof Map<?, ?> map))
            throw new IllegalStateException("Malformed inventory transfer marker " + key);
        Map<String, Object> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet())
            if (entry.getKey() instanceof String name) result.put(name, entry.getValue());
        return result;
    }

}
