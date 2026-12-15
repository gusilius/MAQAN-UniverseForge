package dev.worldforge.people;

import java.util.Optional;

/**
 * Framework-independent test-harness view of the metadata API.
 * Production CharacterAbilityCatalog is compiled by the real Gradle/Forge build.
 */
public final class CharacterAbilityCatalog {
    public record Definition(String name, Category category, String effectSummary) {}
    public enum Category { COMBAT, DEFENSE, MOBILITY, LEADERSHIP, UTILITY, MAGIC, MODDED }
    private CharacterAbilityCatalog() {}
    public static Optional<Definition> find(String id) { return Optional.empty(); }
}
