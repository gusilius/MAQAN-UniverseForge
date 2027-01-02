package dev.worldforge.people.mc;

import java.util.Locale;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.registries.ForgeRegistries;
import net.minecraftforge.common.ToolActions;

/**
 * Lightweight equipment classification shared by MAQAN combat diagnostics and optional
 * execution adapters. It never decides damage or replaces Epic Fight's weapon moveset.
 * Registry IDs are used instead of hard-coded Item classes so modded weapons can participate.
 */
public record WeaponCombatProfile(Family family, String mainhandId, String offhandId,
                                  boolean shieldEquipped, boolean twoHanded) {
    public enum Family { UNARMED, SWORD, GREAT_WEAPON, AXE, POLEARM, BOW, CROSSBOW, FIREARM, TRIDENT, MACE, DAGGER, GENERIC }

    public WeaponCombatProfile {
        family = family == null ? Family.GENERIC : family;
        mainhandId = mainhandId == null ? "" : mainhandId;
        offhandId = offhandId == null ? "" : offhandId;
        shieldEquipped = shieldEquipped && !twoHanded;
    }

    public static WeaponCombatProfile unarmed() {
        return new WeaponCombatProfile(Family.UNARMED, "", "", false, false);
    }

    public static WeaponCombatProfile resolve(String mainhandId, String offhandId, boolean offhandIsShield) {
        Family family = classify(mainhandId);
        boolean twoHanded = isTwoHanded(mainhandId, family);
        return new WeaponCombatProfile(family, mainhandId, offhandId, offhandIsShield, twoHanded);
    }

    /** Resolve live equipment, including Forge's shared shield action for modded shields. */
    public static WeaponCombatProfile resolve(LivingEntity entity) {
        if (entity == null) return unarmed();
        ItemStack main = entity.getMainHandItem();
        ItemStack off = entity.getOffhandItem();
        var mainId = ForgeRegistries.ITEMS.getKey(main.getItem());
        var offId = ForgeRegistries.ITEMS.getKey(off.getItem());
        boolean shield = off.canPerformAction(ToolActions.SHIELD_BLOCK);
        return resolve(mainId == null ? "" : mainId.toString(),
                offId == null ? "" : offId.toString(), shield);
    }

    /** Classifies both vanilla and third-party item registry paths conservatively. */
    public static Family classify(String registryId) {
        if (registryId == null || registryId.isBlank()) return Family.UNARMED;
        String path = registryId.toLowerCase(Locale.ROOT);
        int separator = path.indexOf(':');
        if (separator >= 0) path = path.substring(separator + 1);
        if (path.contains("crossbow")) return Family.CROSSBOW;
        if (path.equals("bow") || path.endsWith("_bow")) return Family.BOW;
        if (path.contains("firearm") || path.contains("musket") || path.contains("arquebus")
                || path.contains("rifle") || path.contains("pistol") || path.contains("revolver")
                || path.contains("shotgun") || path.contains("blunderbuss") || path.contains("hand_cannon")
                || path.contains("flintlock") || path.contains("gun")) return Family.FIREARM;
        if (path.contains("trident")) return Family.TRIDENT;
        if (path.contains("halberd") || path.contains("polearm") || path.contains("pike")
                || path.contains("lance") || path.contains("glaive") || path.contains("spear"))
            return Family.POLEARM;
        if (path.contains("mace") || path.contains("hammer")) return Family.MACE;
        if (path.contains("dagger") || path.contains("knife")) return Family.DAGGER;
        if (path.contains("greatsword") || path.contains("greataxe") || path.contains("warhammer")) return Family.GREAT_WEAPON;
        if (path.contains("sword") || path.contains("blade") || path.contains("katana")) return Family.SWORD;
        if (path.contains("axe") || path.contains("hatchet")) return Family.AXE;
        return Family.GENERIC;
    }

    public boolean isRanged() {
        return family == Family.BOW || family == Family.CROSSBOW || family == Family.FIREARM
                || family == Family.TRIDENT;
    }

    public boolean isComboWeapon() {
        return family == Family.SWORD || family == Family.GREAT_WEAPON || family == Family.AXE
                || family == Family.POLEARM || family == Family.MACE || family == Family.DAGGER;
    }

    private static boolean isTwoHanded(String registryId, Family family) {
        if (family == Family.POLEARM) return true;
        if (registryId == null) return false;
        String path = registryId.toLowerCase(Locale.ROOT);
        return path.contains("two_handed") || path.contains("two-handed")
                || path.contains("greatsword") || path.contains("greataxe")
                || path.contains("warhammer");
    }
}
