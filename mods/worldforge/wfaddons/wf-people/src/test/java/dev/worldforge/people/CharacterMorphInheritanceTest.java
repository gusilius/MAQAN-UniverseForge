package dev.worldforge.people;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class CharacterMorphInheritanceTest {
    @Test
    void childReceivesTwoAllelesAndExpressedPhenotypeWithinBounds() {
        CharacterRegistry registry = new CharacterRegistry();
        Character father = registry.create("Father", "", "test", "m", 0);
        Character mother = registry.create("Mother", "", "test", "f", 0);
        father.props.put("visual.morph_genome", "0:0.8/0.6,1:-0.4/0.2");
        mother.props.put("visual.morph_genome", "0:0.2/0.4,1:0.6/0.8");

        Character child = registry.addChild(father, mother, "Child", "f", 20);

        String genome = (String) child.props.get("visual.morph_genome");
        assertNotNull(genome);
        assertTrue(genome.contains("0:"));
        assertTrue(genome.contains("1:"));
        String phenotype = (String) child.props.get("visual.morph_weights");
        assertNotNull(phenotype);
        for (String entry : phenotype.split(",")) {
            String[] pair = entry.split(":");
            float value = Float.parseFloat(pair[1]);
            assertTrue(Float.isFinite(value));
            assertTrue(value >= -1.0F && value <= 1.0F);
        }
    }

    @Test
    void legacyPhenotypeIsUsedAsHomozygousParentGenome() {
        CharacterRegistry registry = new CharacterRegistry();
        Character father = registry.create("Legacy Father", "", "test", "m", 0);
        Character mother = registry.create("Mother", "", "test", "f", 0);
        father.props.put("visual.morph_weights", "3:0.75");
        mother.props.put("visual.morph_genome", "3:-0.25/-0.25");

        Character child = registry.addChild(father, mother, "Child", "m", 20);

        assertNotNull(child.props.get("visual.morph_genome"));
        assertNotNull(child.props.get("visual.morph_weights"));
        assertTrue(((String) child.props.get("visual.morph_genome")).contains("3:"));
    }

    @Test
    void inheritanceUsesCanonicalImmutableCharacterIdentities() {
        CharacterRegistry registry = new CharacterRegistry();
        Character father = registry.create("Father", "", "test", "m", 0);
        Character mother = registry.create("Mother", "", "test", "f", 0);
        father.props.put("visual.morph_genome", "2:0.1/0.9");
        mother.props.put("visual.morph_genome", "2:-0.8/0.4");

        Character child = registry.addChild(father, mother, "Child", "f", 20);

        assertNotEquals(father.globalId, mother.globalId);
        assertNotEquals(father.globalId, child.globalId);
        assertNotEquals(mother.globalId, child.globalId);
        assertDoesNotThrow(() -> java.util.UUID.fromString(father.globalId));
        assertDoesNotThrow(() -> java.util.UUID.fromString(mother.globalId));
        assertDoesNotThrow(() -> java.util.UUID.fromString(child.globalId));
        assertNotNull(child.props.get("visual.morph_genome"));
        assertNotNull(child.props.get("visual.morph_weights"));
    }
    @Test
    void dominantAndRecessiveMorphsUseExplicitExpressionRules() {
        assertEquals(0.8F, CharacterRegistry.expressMorphAlleles(0.8F, 0.2F, "dominant"), 0.0001F);
        assertEquals(0.0F, CharacterRegistry.expressMorphAlleles(0.8F, 0.0F, "recessive"), 0.0001F);
        assertEquals(0.5F, CharacterRegistry.expressMorphAlleles(0.8F, 0.2F, "recessive"), 0.0001F);
        assertEquals(0.0F, CharacterRegistry.expressMorphAlleles(0.8F, -0.2F, "recessive"), 0.0001F);
        assertEquals(0.3F, CharacterRegistry.expressMorphAlleles(0.8F, -0.2F, "polygenic"), 0.0001F);
    }

    @Test
    void childPersistsInheritedMorphExpressionModePerLocus() {
        CharacterRegistry registry = new CharacterRegistry();
        Character father = registry.create("Father", "", "test", "m", 0);
        Character mother = registry.create("Mother", "", "test", "f", 0);
        father.props.put("visual.morph_genome", "0:0.8/0.8,1:0.8/0.8");
        mother.props.put("visual.morph_genome", "0:0.2/0.2,1:0.0/0.0");
        father.props.put("visual.morph_modes", "0:dominant,1:recessive");

        Character child = registry.addChild(father, mother, "Child", "f", 20);

        assertEquals("0:dominant,1:recessive", child.props.get("visual.morph_modes"));
        String phenotype = (String) child.props.get("visual.morph_weights");
        String genome = (String) child.props.get("visual.morph_genome");
        assertNotNull(genome);
        java.util.Map<Integer, float[]> allelesByLocus = new java.util.HashMap<>();
        for (String entry : genome.split(",")) {
            String[] pair = entry.split(":");
            String[] alleles = pair[1].split("/");
            allelesByLocus.put(Integer.parseInt(pair[0]),
                    new float[]{Float.parseFloat(alleles[0]), Float.parseFloat(alleles[1])});
        }
        float[] dominantAlleles = allelesByLocus.get(0);
        assertNotNull(dominantAlleles);
        float expectedDominant = CharacterRegistry.expressMorphAlleles(
                dominantAlleles[0], dominantAlleles[1], "dominant");
        assertTrue(phenotype.contains("0:"));
        float actualDominant = Float.parseFloat(phenotype.substring(
                phenotype.indexOf("0:") + 2).split(",")[0]);
        assertEquals(expectedDominant, actualDominant, 0.0001F);

        // A rare mutation may create a recessive allele from a zero-valued parent;
        // validate the saved expression against the inherited alleles instead of
        // assuming the recessive locus is always absent.
        float[] recessiveAlleles = allelesByLocus.get(1);
        assertNotNull(recessiveAlleles);
        float expectedRecessive = CharacterRegistry.expressMorphAlleles(
                recessiveAlleles[0], recessiveAlleles[1], "recessive");
        String recessiveEntry = java.util.Arrays.stream(phenotype.split(","))
                .filter(value -> value.startsWith("1:")).findFirst().orElse(null);
        if (Math.abs(expectedRecessive) < 0.0001F) {
            assertNull(recessiveEntry);
        } else {
            assertNotNull(recessiveEntry);
            assertEquals(expectedRecessive, Float.parseFloat(recessiveEntry.substring(2)), 0.0001F);
        }
    }

    @Test
    void childInheritsOneCoherentBiologyPackageAndOptionalGeneticTraits() {
        CharacterRegistry registry = new CharacterRegistry();
        Character father = registry.create("Father", "", "test", "m", 0);
        Character mother = registry.create("Mother", "", "test", "f", 0);
        putBiology(father, "avian", "feathers", "flight", "sight", "aerial");
        putBiology(mother, "aquatic", "scales", "swimming", "echolocation", "aquatic");
        father.props.put("origin.genetic_traits", "hollow_bones|keen_vision");
        mother.props.put("origin.genetic_traits", "gill_breathing|pressure_resistance");
        father.props.put("origin.genetic_abilities", "glide|screech");
        mother.props.put("origin.genetic_abilities", "water_breathing|sonar");

        Character child = registry.addChild(father, mother, "Child", "f", 20);

        String body = (String) child.props.get("origin.body_plan");
        String covering = (String) child.props.get("origin.covering");
        String locomotion = (String) child.props.get("origin.locomotion");
        String sense = (String) child.props.get("origin.primary_sense");
        String habitat = (String) child.props.get("origin.habitat");
        assertNotNull(child.props.get("origin.phenotype_inherited_from"));
        assertTrue((body.equals("avian") && covering.equals("feathers")
                && locomotion.equals("flight") && sense.equals("sight") && habitat.equals("aerial"))
                || (body.equals("aquatic") && covering.equals("scales")
                && locomotion.equals("swimming") && sense.equals("echolocation") && habitat.equals("aquatic")));
        assertNotNull(child.props.get("origin.genetic_traits"));
        Object inheritedAbilities = child.props.get("origin.genetic_abilities");
        assertTrue(inheritedAbilities == null
                || java.util.Set.of("glide", "screech", "water_breathing", "sonar")
                .containsAll(java.util.List.of(((String) inheritedAbilities).split("\\|"))));
    }

    @Test
    void childCanInheritBiologyFromOnlyOneBiologicalParent() {
        CharacterRegistry registry = new CharacterRegistry();
        Character father = registry.create("Father", "", "test", "m", 0);
        Character mother = registry.create("Mother", "", "test", "f", 0);
        putBiology(father, "serpentine", "scales", "slithering", "thermal", "arid");

        Character child = registry.addChild(father, mother, "Child", "m", 20);

        assertEquals("serpentine", child.props.get("origin.body_plan"));
        assertEquals("scales", child.props.get("origin.covering"));
        assertEquals("slithering", child.props.get("origin.locomotion"));
        assertEquals("thermal", child.props.get("origin.primary_sense"));
        assertEquals("arid", child.props.get("origin.habitat"));
    }

    private static void putBiology(Character character, String body, String covering,
                                   String locomotion, String sense, String habitat) {
        character.props.put("origin.body_plan", body);
        character.props.put("origin.covering", covering);
        character.props.put("origin.locomotion", locomotion);
        character.props.put("origin.primary_sense", sense);
        character.props.put("origin.habitat", habitat);
    }

}
