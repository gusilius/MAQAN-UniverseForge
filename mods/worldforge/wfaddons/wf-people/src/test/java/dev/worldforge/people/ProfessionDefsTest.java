package dev.worldforge.people;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

final class ProfessionDefsTest {
    @Test
    void exposesActionDefinitionsAndFiltersByCanonicalSkillRequirements() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                [
                  {"id":"field_medic","name":"Field Medic","category":"specialist",
                   "work_domain":"medicine","primary_skill":"medicine",
                   "required_skills":{"medicine":2},
                   "work_actions":["treat_wounded"],
                   "journeyman_rank":5,"expert_rank":10,"master_rank":20},
                  {"id":"herbalist","name":"Herbalist","category":"specialist",
                   "work_domain":"medicine","primary_skill":"survival",
                   "work_actions":["gather_herbs"]}
                ]
                """);
        Character character = new Character("profession-test", "Profession Test");

        assertEquals(1, definitions.definingAction("treat_wounded").size());
        assertTrue(definitions.availableFor(character, "treat_wounded").isEmpty());

        CharacterStats.trainSkill(character, "medicine", 200L);
        assertEquals(1, definitions.availableFor(character, "treat_wounded").size());
        assertEquals("apprentice", definitions.get("field_medic").qualification(character));

        CharacterStats.trainSkill(character, "medicine", 300L);
        assertEquals("journeyman", definitions.get("field_medic").qualification(character));
        assertTrue(definitions.get("field_medic").canPerform(character, "TREAT_WOUNDED"));
    }

    @Test
    void preservesRegionalSpecializationLineageAndRejectsUnknownParents() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                [
                  {"id":"base_smith","name":"Smith","category":"specialist",
                   "work_domain":"crafts","primary_skill":"craftsmanship",
                   "work_actions":["forge_metal"]},
                  {"id":"steppe_smith","name":"Steppe Smith","category":"specialist",
                   "work_domain":"crafts","primary_skill":"craftsmanship",
                   "work_actions":["forge_metal"],"specialization_parent":"base_smith",
                   "culture_scope":"steppe","era_scope":"medieval",
                   "specialization_axis":"regional_institutional"}
                ]
                """);

        ProfessionDef variant = definitions.get("steppe_smith");
        assertNotNull(variant);
        assertEquals("base_smith", variant.specializationParent);
        assertEquals("steppe", variant.cultureScope);
        assertEquals("medieval", variant.eraScope);
        assertEquals("regional_institutional", variant.specializationAxis);
        assertThrows(IllegalArgumentException.class, () -> definitions.add("""
                {"id":"orphan_variant","name":"Orphan","category":"specialist",
                 "primary_skill":"craftsmanship","work_actions":["forge_metal"],
                 "specialization_parent":"missing_parent"}
                """));
    }

    @Test
    void rejectsInvalidCareerThresholdOrdering() {
        ProfessionDefs definitions = new ProfessionDefs();
        assertThrows(IllegalArgumentException.class, () -> definitions.add("""
                {"id":"invalid","name":"Invalid","category":"specialist",
                 "primary_skill":"medicine","journeyman_rank":10,
                 "expert_rank":5,"master_rank":20}
                """));
    }
}
