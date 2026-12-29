package dev.worldforge.troops;

import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TroopDefsRecruitmentTest {
    @Test
    void loadsProfessionSkillEraAndEquipmentRequirementsFromJson() {
        TroopDefs defs = new TroopDefs();
        defs.load("""
                {
                  "units": [{
                    "id": "field_archer",
                    "role": "ranged",
                    "range": 16,
                    "recruitment_building": "archery_range",
                    "recruitment_cost": {"food": 2},
                    "eligible_professions": ["hunter", "guard"],
                    "required_skills": {"combat": 2, "archery": 3},
                    "era_compatibility": ["medieval", "renaissance"],
                    "required_equipment": ["minecraft:bow", "minecraft:leather_chestplate"]
                  }]
                }
                """);

        TroopDefs.Unit unit = defs.units.get("field_archer");
        assertNotNull(unit);
        assertEquals(Set.of("hunter", "guard"), unit.eligibleProfessions());
        assertEquals(Map.of("combat", 2, "archery", 3), unit.requiredSkills());
        assertEquals(Set.of("medieval", "renaissance"), unit.eras());
        assertEquals(Set.of("minecraft:bow", "minecraft:leather_chestplate"), unit.requiredEquipment());
        assertTrue(defs.validate().isEmpty());
    }

    @Test
    void acceptsDatapackDefinedRecruitmentBuildings() {
        TroopDefs defs = new TroopDefs();
        defs.load("""
                {"units":[{
                  "id":"field_engineer",
                  "role":"siege",
                  "recruitment_building":"my_pack:engineer_guild",
                  "recruitment_cost":{"iron":3},
                  "eligible_professions":["engineer"],
                  "required_skills":{"engineering":2},
                  "era_compatibility":["renaissance"]
                }]}
                """);
        assertEquals("my_pack:engineer_guild", defs.recruitmentBuilding("field_engineer"));
        assertTrue(defs.validate().isEmpty());
    }

    @Test
    void legacyArchetypesReceiveSafeRoleDefaults() {
        TroopDefs defs = new TroopDefs();
        defs.load("""
                {
                  "units": [{
                    "id": "legacy_scout",
                    "role": "ranged",
                    "recruitment_building": "archery_range",
                    "recruitment_cost": {"food": 1},
                    "weapon": "bow"
                  }]
                }
                """);

        TroopDefs.Unit unit = defs.units.get("legacy_scout");
        assertEquals(Set.of("hunter", "guard", "laborer"), unit.eligibleProfessions());
        assertEquals(Set.of("any"), unit.eras());
        assertEquals(Set.of("minecraft:bow"), unit.requiredEquipment());
    }

    @Test
    void rejectsMalformedRecruitmentMetadata() {
        TroopDefs defs = new TroopDefs();
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"units":[{
                  "id":"broken",
                  "role":"melee",
                  "recruitment_building":"barracks",
                  "recruitment_cost":{"food":1},
                  "eligible_professions":"guard"
                }]}
                """));
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"units":[{
                  "id":"broken",
                  "role":"melee",
                  "recruitment_building":"barracks",
                  "recruitment_cost":{"food":1},
                  "required_skills":{"combat":101}
                }]}
                """));
    }

    @Test
    void bundledRecruitmentArchetypesUseDedicatedBuildingTypes() throws Exception {
        try (var stream = getClass().getResourceAsStream("/data/wf_troops/wf_troops/units.json")) {
            assertNotNull(stream, "bundled unit catalogue must be available to tests");
            TroopDefs defs = new TroopDefs();
            defs.load(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            assertTrue(defs.validate().isEmpty(), () -> defs.validate().toString());
            assertEquals("barracks", defs.recruitmentBuilding("pikeman"));
            assertEquals("barracks", defs.recruitmentBuilding("footman"));
            assertEquals("archery_range", defs.recruitmentBuilding("archer"));
            assertEquals("stable", defs.recruitmentBuilding("knight"));
            assertEquals("hospital", defs.recruitmentBuilding("healer"));
            assertEquals("militia_camp", defs.recruitmentBuilding("banner_guard"));
            assertEquals("siege_workshop", defs.recruitmentBuilding("catapult"));
            assertTrue(defs.units.values().stream().filter(u -> defs.recruitmentBuilding(u).equals("barracks"))
                    .allMatch(u -> u.role().equals("melee")), "barracks must produce infantry only");
            assertTrue(defs.units.values().stream().filter(u -> defs.recruitmentBuilding(u).equals("archery_range"))
                    .allMatch(u -> u.role().equals("ranged")), "archery range must produce ranged units only");
            assertTrue(defs.units.values().stream().filter(u -> defs.recruitmentBuilding(u).equals("stable"))
                    .allMatch(u -> u.role().equals("cavalry")), "horse stable must produce cavalry only");
        }
    }

    @Test
    void loadsFlexibleForgeEntityProductionProfilesWithoutHardBuildingLocks() {
        TroopDefs defs = new TroopDefs();
        defs.load("""
                {
                  "entity_products": [{
                    "id": "camel_rider",
                    "name": "Верблюжий всадник",
                    "entity_type": "minecraft:camel",
                    "role": "cavalry",
                    "preferred_building": "stable",
                    "compatible_buildings": ["stable", "my_pack:desert_camp"],
                    "eligible_professions": ["stablehand", "trainer"],
                    "staff_profession": "stablehand",
                    "cost": {"food": 8, "leather": 3},
                    "required_ticks": 2400,
                    "adapter": "external_mob",
                    "behavior_profile": "balanced",
                    "add_to_squad": true
                  }]
                }
                """);
        var product = defs.entityProducts.get("camel_rider");
        assertNotNull(product);
        assertEquals("minecraft:camel", product.entityTypeId());
        assertEquals("stable", product.preferredBuilding());
        assertTrue(product.compatibleBuildings().contains("my_pack:desert_camp"));
        assertEquals("stablehand", product.staffProfession());
        assertEquals(Map.of("food", 8, "leather", 3), product.cost());
        assertEquals(2400, product.requiredTicks());
        assertEquals("external_mob", product.adapter());
        assertTrue(product.addToSquad());
        assertTrue(defs.validateEntityProducts().isEmpty());
    }

    @Test
    void entityProductionProfilesLoadBoundedCombatAttributesAndAbilities() {
        TroopDefs defs = new TroopDefs();
        defs.load("""
                {
                  "entity_products": [{
                    "id": "arcane_guard",
                    "entity_type": "minecraft:zombie",
                    "role": "melee",
                    "eligible_professions": ["guard"],
                    "staff_profession": "guard",
                    "cost": {"iron": 4},
                    "combat_attributes": {
                      "max_health": 60,
                      "attack_damage": 9,
                      "armor": 8,
                      "mana_max": 120,
                      "mana_regen": 1.5
                    },
                    "abilities": ["power_strike", "iron_skin", "swift"]
                  }]
                }
                """);
        var profile = defs.entityProducts.get("arcane_guard");
        assertNotNull(profile);
        assertEquals(60.0D, profile.combatAttributes().get("max_health"));
        assertEquals(9.0D, profile.combatAttributes().get("attack_damage"));
        assertEquals(120.0D, profile.combatAttributes().get("mana_max"));
        assertEquals(Set.of("power_strike", "iron_skin", "swift"), profile.abilities());
        assertTrue(defs.validateEntityProducts().isEmpty());
    }

    @Test
    void entityProductionProfilesLoadWeightedPersistentLoadoutVariants() {
        TroopDefs defs = new TroopDefs();
        defs.load("""
                {"entity_products":[{
                  "id":"royal_guard","entity_type":"minecraft:zombie","role":"melee",
                  "eligible_professions":["guard"],"cost":{"iron":2},
                  "equipment":{"offhand":"minecraft:shield"},
                  "loadout_variants":[
                    {"id":"veteran","weight":3,"equipment":{"mainhand":"minecraft:iron_sword","head":"minecraft:iron_helmet"}},
                    {"id":"scout","weight":1,"equipment":{"mainhand":"minecraft:bow","feet":"minecraft:leather_boots"}}
                  ]
                }]}
                """);
        var profile = defs.entityProducts.get("royal_guard");
        assertNotNull(profile);
        assertEquals(2, profile.loadoutVariants().size());
        assertEquals("veteran", profile.loadoutVariants().get(0).id());
        assertEquals(3, profile.loadoutVariants().get(0).weight());
        assertEquals("minecraft:iron_sword", profile.loadoutVariants().get(0).equipment().get("mainhand"));
        assertEquals("minecraft:shield", profile.equipment().get("offhand"));
        assertTrue(defs.validateEntityProducts().isEmpty());
    }

    @Test
    void entityProductionProfilesRejectDuplicateOrInvalidWeightedLoadoutVariants() {
        TroopDefs defs = new TroopDefs();
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{
                  "id":"bad_variants","entity_type":"minecraft:zombie","role":"melee",
                  "eligible_professions":["guard"],"cost":{"iron":1},
                  "loadout_variants":[
                    {"id":"same","weight":1,"equipment":{"mainhand":"minecraft:iron_sword"}},
                    {"id":"same","weight":2,"equipment":{"mainhand":"minecraft:stone_sword"}}
                  ]
                }]}
                """));
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{
                  "id":"bad_weight","entity_type":"minecraft:zombie","role":"melee",
                  "eligible_professions":["guard"],"cost":{"iron":1},
                  "loadout_variants":[{"id":"heavy","weight":0,"equipment":{"mainhand":"minecraft:iron_sword"}}]
                }]}
                """));
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{
                  "id":"empty_variant","entity_type":"minecraft:zombie","role":"melee",
                  "eligible_professions":["guard"],"cost":{"iron":1},
                  "loadout_variants":[{"id":"empty","weight":1,"equipment":{}}]
                }]}
                """));
    }

    @Test
    void entityProductionProfilesAcceptNamespacedExternalAbilityIds() {
        TroopDefs defs = new TroopDefs();
        defs.load("""
                {"entity_products":[{
                  "id":"spell_guard","entity_type":"minecraft:zombie","role":"support",
                  "eligible_professions":["mage"],"cost":{"mana_crystal":2},
                  "abilities":["power_strike","irons_spellbooks:firebolt","example_magic:arcane_blast"]
                }]}
                """);
        var profile = defs.entityProducts.get("spell_guard");
        assertNotNull(profile);
        assertTrue(profile.abilities().contains("power_strike"));
        assertTrue(profile.abilities().contains("irons_spellbooks:firebolt"));
        assertTrue(profile.abilities().contains("example_magic:arcane_blast"));
    }

    @Test
    void entityProductionProfilesRejectMalformedExternalAbilityIds() {
        TroopDefs defs = new TroopDefs();
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{
                  "id":"bad_spell","entity_type":"minecraft:zombie","role":"support",
                  "eligible_professions":["mage"],"cost":{"mana_crystal":1},
                  "abilities":["firebolt"]
                }]}
                """));
    }

    @Test
    void entityProductionProfilesRejectUnknownOrUnsafeCombatAttributes() {
        TroopDefs defs = new TroopDefs();
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{
                  "id":"bad_stat","entity_type":"minecraft:zombie","role":"melee",
                  "eligible_professions":["guard"],"cost":{"iron":1},
                  "combat_attributes":{"creative_flight":1}
                }]}
                """));
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{
                  "id":"bad_health","entity_type":"minecraft:zombie","role":"melee",
                  "eligible_professions":["guard"],"cost":{"iron":1},
                  "combat_attributes":{"max_health":0}
                }]}
                """));
    }

    @Test
    void bundledForgeProductionProfilesCoverCombatCivilianAndWorkerRoles() throws Exception {
        try (var stream = getClass().getResourceAsStream("/data/wf_troops/wf_troops/units.json")) {
            assertNotNull(stream);
            TroopDefs defs = new TroopDefs();
            defs.load(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            assertTrue(defs.validateEntityProducts().isEmpty(), () -> defs.validateEntityProducts().toString());
            assertEquals("heavy_infantry", defs.entityProducts.get("iron_golem_guard").unitClass());
            assertEquals("melee", defs.entityProducts.get("iron_golem_guard").role());
            assertEquals("ranged", defs.entityProducts.get("skeleton_archer").role());
            assertEquals("support", defs.entityProducts.get("witch_alchemist").role());
            assertEquals("civilian", defs.entityProducts.get("villager_civilian").role());
            assertEquals("worker", defs.entityProducts.get("allay_worker").role());
            assertEquals("guard", defs.entityProducts.get("iron_golem_guard").staffProfession());
            assertEquals("trainer", defs.entityProducts.get("skeleton_archer").staffProfession());
            assertEquals("alchemist", defs.entityProducts.get("witch_alchemist").staffProfession());
            assertEquals("laborer", defs.entityProducts.get("villager_civilian").staffProfession());
            assertEquals("porter", defs.entityProducts.get("allay_worker").staffProfession());
            assertFalse(defs.entityProducts.get("villager_civilian").addToSquad());
            assertFalse(defs.entityProducts.get("allay_worker").addToSquad());
        }
    }

    @Test
    void worldProfileOverrideReplacesBundledProfileWithoutCreatingDuplicate() throws Exception {
        try (var stream = getClass().getResourceAsStream("/data/wf_troops/wf_troops/units.json")) {
            assertNotNull(stream);
            TroopDefs defs = new TroopDefs();
            defs.load(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            assertEquals(7, defs.entityProducts.size());
            defs.load("""
                    {"entity_products":[{
                      "id":"horse_cavalry",
                      "name":"Улучшенный конный всадник",
                      "entity_type":"minecraft:horse",
                      "unit_class":"cavalry",
                      "role":"cavalry",
                      "preferred_building":"my_pack:royal_stables",
                      "compatible_buildings":["my_pack:royal_stables"],
                      "eligible_professions":["royal_stablehand"],
                      "staff_profession":"royal_stablehand",
                      "cost":{"gold":12,"food":9},
                      "required_ticks":4800,
                      "adapter":"external_mob",
                      "behavior_profile":"defensive",
                      "add_to_squad":true
                    }]}
                    """);
            assertEquals(7, defs.entityProducts.size());
            var horse = defs.entityProducts.get("horse_cavalry");
            assertEquals("Улучшенный конный всадник", horse.name());
            assertEquals("my_pack:royal_stables", horse.preferredBuilding());
            assertEquals(Map.of("gold",12,"food",9), horse.cost());
            assertEquals(4800, horse.requiredTicks());
        }
    }

    @Test
    void rejectsMalformedForgeEntityProductionProfiles() {
        TroopDefs defs = new TroopDefs();
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{"id":"bad","entity_type":"camel"}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{"id":"bad","entity_type":"minecraft:camel",
                  "role":"invalid","cost":{"food":1}}]}
                """));
        assertThrows(IllegalArgumentException.class, () -> defs.load("""
                {"entity_products":[{"id":"bad","entity_type":"minecraft:camel",
                  "role":"cavalry","required_ticks":0,"cost":{"food":1}}]}
                """));
    }

    @Test
    void bundledForgeProductionProfilesKeepHorseAndCamelFacilitiesSeparate() throws Exception {
        try (var stream = getClass().getResourceAsStream("/data/wf_troops/wf_troops/units.json")) {
            assertNotNull(stream);
            TroopDefs defs = new TroopDefs();
            defs.load(new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            assertTrue(defs.validateEntityProducts().isEmpty(), () -> defs.validateEntityProducts().toString());

            var horse = defs.entityProducts.get("horse_cavalry");
            var camel = defs.entityProducts.get("camel_cavalry");
            assertNotNull(horse);
            assertNotNull(camel);
            assertEquals("minecraft:horse", horse.entityTypeId());
            assertEquals("stable", horse.preferredBuilding());
            assertEquals(Set.of("stable", "village_stable"), horse.compatibleBuildings());
            assertEquals("stablehand", horse.staffProfession());
            assertEquals("minecraft:camel", camel.entityTypeId());
            assertEquals("camel_stable", camel.preferredBuilding());
            assertEquals(Set.of("camel_stable"), camel.compatibleBuildings());
            assertEquals("camel_handler", camel.staffProfession());
            assertEquals(Set.of("camel_handler"), camel.eligibleProfessions());
            assertFalse(camel.compatibleBuildings().contains("stable"));
            assertFalse(camel.eligibleProfessions().contains("stablehand"));
            assertNotEquals(horse.staffProfession(), camel.staffProfession());
        }
    }


}
