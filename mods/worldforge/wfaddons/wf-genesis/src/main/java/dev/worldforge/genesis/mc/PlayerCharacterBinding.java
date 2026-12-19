package dev.worldforge.genesis.mc;

import dev.worldforge.people.CharacterAccessService;
import dev.worldforge.people.CharacterAuthority;
import dev.worldforge.people.CharacterRegistry;

import java.util.Collection;
import java.util.Objects;

/**
 * Minecraft-side compatibility facade. Callers own and close the returned lease.
 */
public final class PlayerCharacterBinding {
    private PlayerCharacterBinding() { }

    public static CharacterAccessService.Lease resolveExisting(
            String playerUuid,
            String savedGlobalId,
            CharacterAuthority authority,
            Collection<CharacterRegistry> mapRegistries,
            CharacterRegistry playerRegistry) {
        return dev.worldforge.genesis.PlayerCharacterBinding.resolveExisting(
                playerUuid, savedGlobalId, Objects.requireNonNull(authority, "authority"),
                Objects.requireNonNull(mapRegistries, "mapRegistries"),
                Objects.requireNonNull(playerRegistry, "playerRegistry"));
    }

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
        return dev.worldforge.genesis.PlayerCharacterBinding.resolveOrCreate(
                playerUuid, savedGlobalId, Objects.requireNonNull(authority, "authority"),
                Objects.requireNonNull(mapRegistries, "mapRegistries"),
                Objects.requireNonNull(playerRegistry, "playerRegistry"),
                name, culture, gender, birthYear);
    }
}
