package dev.worldforge.people.mc;

import net.minecraft.world.entity.Mob;

import java.util.Locale;

/**
 * MAQAN-owned combat doctrine selector.
 *
 * The doctrine is authoritative and independent of optional animation/spell mods.
 * Optional adapters may enrich execution, but never define whether the unit can fight.
 */
public final class CombatDoctrine {
    public static final String ROLE_TAG = "wf_people_combat_role";

    private CombatDoctrine() {}

    /** Resolve the authored tactical role; legacy and unconfigured NPCs remain functional as UNKNOWN. */
    public static TacticalAbilityPolicy.Role role(Mob mob) {
        if (mob == null) return TacticalAbilityPolicy.Role.UNKNOWN;
        return parseRole(mob.getPersistentData().getString(ROLE_TAG));
    }

    static TacticalAbilityPolicy.Role parseRole(String raw) {
        if (raw == null || raw.isBlank()) return TacticalAbilityPolicy.Role.UNKNOWN;
        String value = raw.trim().toUpperCase(Locale.ROOT);
        return switch (value) {
            case "INFANTRY", "MELEE", "SWORDSMAN", "SWORD", "SHIELD", "SPEARMAN", "PIKEMAN" ->
                    TacticalAbilityPolicy.Role.MELEE;
            case "ARCHER", "RANGED", "CROSSBOWMAN", "GUNNER" -> TacticalAbilityPolicy.Role.RANGED;
            case "CAVALRY", "MOUNTED", "HORSEMAN" -> TacticalAbilityPolicy.Role.CAVALRY;
            case "HEALER", "MEDIC", "SUPPORT" -> TacticalAbilityPolicy.Role.SUPPORT;
            case "MAGE", "WIZARD", "SORCERER", "SPELLCASTER" -> TacticalAbilityPolicy.Role.MAGE;
            case "SIEGE", "ARTILLERY" -> TacticalAbilityPolicy.Role.SIEGE;
            default -> TacticalAbilityPolicy.Role.UNKNOWN;
        };
    }
}
