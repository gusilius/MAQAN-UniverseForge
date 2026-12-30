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
    void rejectsInvalidCareerThresholdOrdering() {
        ProfessionDefs definitions = new ProfessionDefs();
        assertThrows(IllegalArgumentException.class, () -> definitions.add("""
                {"id":"invalid","name":"Invalid","category":"specialist",
                 "primary_skill":"medicine","journeyman_rank":10,
                 "expert_rank":5,"master_rank":20}
                """));
    }
}
