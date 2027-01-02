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
    void mapsSettlementWorkOrdersToProfessionActionsWithoutGeneralWorkBypass() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                [
                  {"id":"lumberjack","name":"Lumberjack","primary_skill":"survival",
                   "work_actions":["fell_trees","process_timber"]},
                  {"id":"miner","name":"Miner","primary_skill":"engineering",
                   "work_actions":["extract_ore","extract_stone"]},
                  {"id":"builder","name":"Builder","primary_skill":"construction",
                   "work_actions":["survey_site","clear_site","demolish_structure"]},
                  {"id":"generic","name":"Generic","primary_skill":"survival",
                   "work_actions":["perform_general_work"]}
                ]
                """);
        Character character = new Character("work-mode-test", "Work Mode Test");
        assertTrue(definitions.get("lumberjack").canPerformWorkMode(character, "wood"));
        assertFalse(definitions.get("lumberjack").canPerformWorkMode(character, "ore"));
        assertTrue(definitions.get("miner").canPerformWorkMode(character, "ore"));
        assertTrue(definitions.get("builder").canPerformWorkMode(character, "level"));
        assertTrue(definitions.get("builder").canPerformWorkMode(character, "clear"));
        assertTrue(definitions.get("builder").canPerformWorkMode(character, "demolish"));
        assertFalse(definitions.get("generic").canPerformWorkMode(character, "wood"));
        assertFalse(definitions.get("generic").canPerformWorkMode(character, "unknown"));
    }

    @Test
    void returnsProfessionSkillOnlyForAuthorizedCompletedWorkMode() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                [
                  {"id":"beekeeper","name":"Beekeeper","primary_skill":"animal_handling",
                   "work_actions":["harvest_honey"]},
                  {"id":"miner","name":"Miner","primary_skill":"engineering",
                   "work_actions":["extract_ore"]}
                ]
                """);
        Character character = new Character("profession-xp-test", "Profession XP Test");
        assertEquals("animal_handling", definitions.get("beekeeper").skillForWorkMode(character, "honey"));
        assertEquals("", definitions.get("beekeeper").skillForWorkMode(character, "ore"));
        assertEquals("engineering", definitions.get("miner").skillForWorkMode(character, "ore"));
        assertEquals("", definitions.get("miner").skillForWorkMode(character, "unknown"));
    }

    @Test
    void masteryUnlocksBoundedWorkRateAndExpertCanTrainSameProfessionApprentice() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                {"id":"smith","name":"Smith","category":"specialist",
                 "work_domain":"crafts","primary_skill":"craftsmanship",
                 "work_actions":["forge_metal"],"journeyman_rank":5,
                 "expert_rank":10,"master_rank":20}
                """);
        ProfessionDef smith = definitions.get("smith");
        Character mentor = new Character("smith-mentor", "Smith Mentor");
        Character apprentice = new Character("smith-apprentice", "Smith Apprentice");
        PopulationSimulation.assignProfession(mentor, definitions, "smith", 100);
        PopulationSimulation.assignProfession(apprentice, definitions, "smith", 100);

        assertEquals(1.0D, smith.masteryWorkRate(apprentice), 0.0001D);
        CharacterStats.trainSkill(mentor, "craftsmanship", 1000L);
        assertEquals(1.12D, smith.masteryWorkRate(mentor), 0.0001D);

        assertEquals(0, smith.mentorApprentice(mentor, apprentice, "forge_metal", "craftsmanship", 25L));
        assertEquals(25L, PopulationSimulation.trainingXp(apprentice, "craftsmanship"));
        for (int i = 0; i < 3; i++)
            smith.mentorApprentice(mentor, apprentice, "forge_metal", "craftsmanship", 25L);
        assertEquals(1, CharacterStats.skillRank(apprentice, "craftsmanship"));
        assertThrows(IllegalArgumentException.class,
                () -> smith.mentorApprentice(mentor, apprentice, "forge_metal", "craftsmanship", 26L));
        assertThrows(IllegalStateException.class,
                () -> smith.mentorApprentice(apprentice, mentor, "forge_metal", "craftsmanship", 10L));
    }



    @Test
    void secondaryCurriculumSkillsCanBeTaughtAfterPrimarySkillIsAdvanced() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                {"id":"field_medic","name":"Field Medic","primary_skill":"medicine",
                 "training_skills":["medicine","survival"],"work_actions":["treat_wounded"],
                 "journeyman_rank":5,"expert_rank":10,"master_rank":20}
                """);
        ProfessionDef medic = definitions.get("field_medic");
        Character mentor = new Character("curriculum-master", "Master");
        Character apprentice = new Character("curriculum-student", "Student");
        PopulationSimulation.assignProfession(mentor, definitions, "field_medic", 100);
        PopulationSimulation.assignProfession(apprentice, definitions, "field_medic", 100);
        CharacterStats.trainSkill(mentor, "medicine", 3000L);
        CharacterStats.trainSkill(mentor, "survival", 3000L);
        CharacterStats.trainSkill(apprentice, "medicine", 3000L);
        assertEquals("survival", medic.mentorshipSkill(mentor, apprentice));
        assertEquals(1, medic.mentorshipCapacity(mentor, "survival"));
        assertEquals("apprentice", medic.mentorshipStage(apprentice, "survival"));
        assertEquals("advanced", medic.mentorshipStage(apprentice, "medicine"));
        assertEquals(0, medic.mentorApprentice(mentor, apprentice, "treat_wounded", "survival", 5L));
        assertEquals(5L, PopulationSimulation.trainingXp(apprentice, "survival"));
    }

    @Test
    void practicalQualificationRequiresCompletedProfessionOwnedActions() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                {"id":"smith","name":"Smith","primary_skill":"craftsmanship",
                 "training_skills":["craftsmanship"],
                 "work_actions":["forge_metal","temper_blade"],
                 "practical_requirements":{"forge_metal":3,"temper_blade":2},
                 "journeyman_rank":5,"expert_rank":10,"master_rank":20}
                """);
        ProfessionDef smith = definitions.get("smith");
        Character character = new Character("practical-smith", "Practical Smith");
        PopulationSimulation.assignProfession(character, definitions, "smith", 100);
        CharacterStats.trainSkill(character, "craftsmanship", 2000L);
        assertEquals("apprentice", smith.qualification(character));
        for (int i = 0; i < 3; i++)
            PopulationSimulation.recordProfessionPractice(character, "smith", "forge_metal");
        assertFalse(smith.meetsPracticalRequirements(character));
        PopulationSimulation.recordProfessionPractice(character, "smith", "temper_blade");
        assertFalse(smith.meetsPracticalRequirements(character));
        PopulationSimulation.recordProfessionPractice(character, "smith", "temper_blade");
        assertTrue(smith.meetsPracticalRequirements(character));
        assertEquals("master", smith.qualification(character));
        assertThrows(IllegalStateException.class,
                () -> PopulationSimulation.recordProfessionPractice(character, "carpenter", "forge_metal"));
        assertThrows(IllegalArgumentException.class, () -> definitions.add("""
                {"id":"bad_practice","name":"Bad","primary_skill":"craftsmanship",
                 "work_actions":["forge_metal"],"practical_requirements":{"temper_blade":1}}
                """));
    }

    @Test
    void buildsOrderedProfessionCurriculumAndRejectsUnknownSkills() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                {"id":"field_medic","name":"Field Medic","primary_skill":"medicine",
                 "required_skills":{"medicine":2,"survival":1},
                 "training_skills":["medicine","survival"],
                 "work_actions":["treat_wounded"],"expert_rank":10}
                """);
        ProfessionDef medic = definitions.get("field_medic");
        assertEquals(java.util.List.of("medicine", "survival"), medic.trainingSkills);
        Character mentor = new Character("medic-mentor", "Mentor");
        Character apprentice = new Character("medic-apprentice", "Apprentice");
        CharacterStats.trainSkill(mentor, "medicine", 2000L);
        CharacterStats.trainSkill(mentor, "survival", 2000L);
        assertEquals("medicine", medic.mentorshipSkill(mentor, apprentice));
        CharacterStats.trainSkill(apprentice, "medicine", 2000L);
        assertEquals("survival", medic.mentorshipSkill(mentor, apprentice));
        assertThrows(IllegalArgumentException.class, () -> definitions.add("""
                {"id":"bad_curriculum","name":"Bad","primary_skill":"medicine",
                 "training_skills":["not_a_real_skill"],"work_actions":["treat_wounded"]}
                """));
    }

    @Test
    void workplaceMentorshipCapacityUsesExistingBuildingStaffSlots() {
        ProfessionDef profession = new ProfessionDefs().get("smith");
        if (profession == null) {
            ProfessionDefs definitions = new ProfessionDefs();
            definitions.add("""
                    {"id":"smith","name":"Smith","primary_skill":"craftsmanship",
                     "work_actions":["forge_metal"],"journeyman_rank":5,
                     "expert_rank":10,"master_rank":20}
                    """);
            profession = definitions.get("smith");
        }
        assertEquals(0, profession.mentorshipWorkplaceCapacity(0));
        assertEquals(1, profession.mentorshipWorkplaceCapacity(1));
        assertEquals(1, profession.mentorshipWorkplaceCapacity(2));
        assertEquals(2, profession.mentorshipWorkplaceCapacity(3));
        assertEquals(4, profession.mentorshipWorkplaceCapacity(8));
        assertEquals(8, profession.mentorshipWorkplaceCapacity(100));
    }

    @Test
    void mentorshipCapacityAndCurriculumFollowCanonicalSkillRanks() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                {"id":"smith","name":"Smith","primary_skill":"craftsmanship",
                 "work_actions":["forge_metal"],"journeyman_rank":5,
                 "expert_rank":10,"master_rank":20}
                """);
        ProfessionDef smith = definitions.get("smith");
        Character novice = new Character("smith-novice", "Smith Novice");
        Character expert = new Character("smith-expert", "Smith Expert");
        Character master = new Character("smith-master", "Smith Master");
        assertEquals(0, smith.mentorshipCapacity(novice));
        assertEquals("apprentice", smith.mentorshipStage(novice));
        CharacterStats.trainSkill(expert, "craftsmanship", 1000L);
        CharacterStats.trainSkill(master, "craftsmanship", 2000L);
        assertEquals(1, smith.mentorshipCapacity(expert));
        assertEquals(3, smith.mentorshipCapacity(master));
        assertEquals("advanced", smith.mentorshipStage(expert));
        assertEquals("advanced", smith.mentorshipStage(master));
        CharacterStats.trainSkill(novice, "craftsmanship", 500L);
        assertEquals("journeyman", smith.mentorshipStage(novice));
    }

    @Test
    void resolvesWorkModeActionOnlyWhenProfessionOwnsTheAction() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                [
                  {"id":"lumberjack","name":"Lumberjack","primary_skill":"survival",
                   "work_actions":["fell_trees","process_timber"]},
                  {"id":"generic","name":"Generic","primary_skill":"craftsmanship",
                   "work_actions":["perform_general_work"]}
                ]
                """);
        assertEquals("fell_trees", definitions.get("lumberjack").actionForWorkMode("wood"));
        assertEquals("", definitions.get("lumberjack").actionForWorkMode("ore"));
        assertEquals("", definitions.get("generic").actionForWorkMode("wood"));
        assertEquals("", definitions.get("lumberjack").actionForWorkMode("unknown"));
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

    @Test
    void issuesDurableCareerCertificateOnlyAfterQualificationAndPractice() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                {"id":"smith","name":"Smith","primary_skill":"craftsmanship",
                 "work_actions":["forge_metal"],"practical_requirements":{"forge_metal":2},
                 "journeyman_rank":5,"expert_rank":10,"master_rank":20}
                """);
        Character smith = new Character("certified-smith", "Certified Smith");
        PopulationSimulation.assignProfession(smith, definitions, "smith", 100);
        CharacterStats.trainSkill(smith, "craftsmanship", 500L);

        assertThrows(IllegalStateException.class,
                () -> PopulationSimulation.issueProfessionCertificate(smith, definitions, "smith", "blacksmith_guild", 101));
        PopulationSimulation.recordProfessionPractice(smith, "smith", "forge_metal");
        PopulationSimulation.recordProfessionPractice(smith, "smith", "forge_metal");
        assertTrue(PopulationSimulation.issueProfessionCertificate(smith, definitions, "smith", "blacksmith_guild", 101));
        assertFalse(PopulationSimulation.issueProfessionCertificate(smith, definitions, "smith", "blacksmith_guild", 101));
        assertTrue(PopulationSimulation.hasProfessionCertificate(smith, "smith"));
        assertEquals(1, PopulationSimulation.professionCertificates(smith).size());
        assertEquals("journeyman", PopulationSimulation.professionCertificates(smith).get(0).qualification());
        assertEquals("blacksmith_guild", PopulationSimulation.professionCertificates(smith).get(0).issuerId());

        PopulationSimulation.assignProfession(smith, "carpenter", 102);
        assertTrue(PopulationSimulation.hasProfessionCertificate(smith, "smith"));
    }

    @Test
    void certificationGatesOnlyExplicitlyProtectedProfessionalActions() {
        ProfessionDefs definitions = new ProfessionDefs();
        definitions.add("""
                {"id":"smith","name":"Smith","primary_skill":"craftsmanship",
                 "work_actions":["forge_metal","temper_blade"],
                 "certified_actions":["temper_blade"],
                 "journeyman_rank":5,"expert_rank":10,"master_rank":20}
                """);
        ProfessionDef smith = definitions.get("smith");
        Character smithCharacter = new Character("licensed-smith", "Licensed Smith");
        PopulationSimulation.assignProfession(smithCharacter, definitions, "smith", 100);
        CharacterStats.trainSkill(smithCharacter, "craftsmanship", 500L);

        assertTrue(smith.canPerform(smithCharacter, "forge_metal"));
        assertFalse(smith.canPerform(smithCharacter, "temper_blade"));
        assertTrue(PopulationSimulation.issueProfessionCertificate(
                smithCharacter, definitions, "smith", "blacksmith_guild", 101));
        assertTrue(smith.canPerform(smithCharacter, "temper_blade"));

        assertThrows(IllegalArgumentException.class, () -> definitions.add("""
                {"id":"invalid_license","name":"Invalid","primary_skill":"craftsmanship",
                 "work_actions":["forge_metal"],"certified_actions":["unknown_action"]}
                """));
    }
}
