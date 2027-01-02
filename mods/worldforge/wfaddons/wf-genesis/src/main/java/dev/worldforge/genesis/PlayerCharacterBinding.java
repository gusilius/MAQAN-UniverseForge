package dev.worldforge.genesis;

import dev.worldforge.people.Character;
import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.CharacterAuthority;
import dev.worldforge.people.CharacterRegistry;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Resolves a Minecraft account to its canonical WorldForge Character.
 * Callers own the returned lease and must keep it open while using the Character.
 */
public final class PlayerCharacterBinding {
    private static final String PLAYER_UUID = "genesis.player_uuid";

    private PlayerCharacterBinding() { }

    public static CharacterAccessService.Lease resolveExisting(
            String playerUuid,
            String savedGlobalId,
            CharacterAuthority authority,
            Collection<CharacterRegistry> mapRegistries,
            CharacterRegistry playerRegistry) {
        String accountId = canonicalUuid(playerUuid, "player UUID");
        Objects.requireNonNull(authority, "authority");
        Objects.requireNonNull(mapRegistries, "mapRegistries");
        Objects.requireNonNull(playerRegistry, "playerRegistry");

        String savedId = savedGlobalId == null || savedGlobalId.isBlank()
                ? "" : canonicalUuid(savedGlobalId, "saved Character UUID");

        // The registry rebuilds this UUID-only index from persisted genesis.player_uuid values.
        // Resolve IDs first, then pin only the one canonical Character needed by this operation.
        Set<String> indexedIds = new LinkedHashSet<>();
        for (CharacterRegistry registry : mapRegistries) {
            if (registry == null) continue;
            String globalId = registry.playerGlobalIdForAccount(accountId);
            if (globalId != null) indexedIds.add(globalId);
        }
        String playerGlobalId = playerRegistry.playerGlobalIdForAccount(accountId);
        if (playerGlobalId != null) indexedIds.add(playerGlobalId);
        if (indexedIds.size() > 1)
            throw new IllegalStateException("Minecraft player UUID is bound to multiple Characters");

        String indexedId = indexedIds.isEmpty() ? null : indexedIds.iterator().next();
        String targetId = savedId.isEmpty() ? indexedId : savedId;
        if (targetId == null) return null;
        if (indexedId != null && !targetId.equals(indexedId))
            throw new IllegalStateException("Minecraft player UUID and saved Character UUID resolve to different Characters");

        CharacterAccessService.Lease lease = authority.acquireGlobal(targetId);
        if (lease == null) {
            if (!savedId.isEmpty())
                throw new IllegalStateException("Saved Character UUID does not exist; refusing to create a replacement");
            throw new IllegalStateException("Indexed Genesis Character is missing from its canonical registry: " + targetId);
        }
        try {
            Character person = lease.get();
            String boundPlayer = canonicalUuid(
                    String.valueOf(person.props.getOrDefault(PLAYER_UUID, "")), "bound player UUID");
            if (!accountId.equals(boundPlayer)) {
                throw new IllegalStateException("Saved Character UUID belongs to a different Minecraft player");
            }
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    /** New Genesis identities always live in the dedicated world-wide player partition. */
    public static CharacterAccessService.Lease resolveOrCreate(
            String playerUuid,
            String savedGlobalId,
            CharacterAuthority authority,
            Collection<CharacterRegistry> mapRegistries,
            CharacterRegistry playerRegistry,
            String name,
            String culture,
            String gender,
            int birthYear) {
        String accountId = canonicalUuid(playerUuid, "player UUID");
        CharacterAccessService.Lease existing =
                resolveExisting(accountId, savedGlobalId, authority, mapRegistries, playerRegistry);
        if (existing != null) return existing;
        if (authority.registry("__players__") != playerRegistry)
            throw new IllegalStateException("Dedicated world-wide player Character partition is not registered");

        Character created = playerRegistry.create(name, "", culture, gender, birthYear);
        CharacterAccessService.Lease lease = authority.acquireGlobal(created.globalId);
        if (lease == null)
            throw new IllegalStateException("New Genesis Character could not be pinned in its canonical registry");
        try {
            Character person = lease.get();
            person.props.put(PLAYER_UUID, accountId);
            playerRegistry.indexPlayerBinding(person.id, accountId);
            CharacterRegistry.recordCharacterMutation(person);
            lease.markDirty();
            return lease;
        } catch (RuntimeException | Error failure) {
            lease.close();
            throw failure;
        }
    }

    private static String canonicalUuid(String value, String label) {
        try {
            return UUID.fromString(Objects.requireNonNull(value, label)).toString();
        } catch (RuntimeException ex) {
            throw new IllegalArgumentException("Invalid " + label, ex);
        }
    }
}
