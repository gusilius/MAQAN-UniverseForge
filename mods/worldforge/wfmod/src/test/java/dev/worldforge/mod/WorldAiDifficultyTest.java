package dev.worldforge.mod;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class WorldAiDifficultyTest {
    @TempDir Path temporary;

    @AfterEach
    void restoreDefault() { WorldAiDifficulty.set(WorldAiDifficulty.Level.NORMAL); }

    @Test
    void difficultyIsOneWorldWideProfileWithNormalAsDefault() {
        assertEquals(WorldAiDifficulty.Level.NORMAL, WorldAiDifficulty.current());
        WorldAiDifficulty.set(WorldAiDifficulty.Level.EXPERT);
        assertEquals(WorldAiDifficulty.Level.EXPERT, WorldAiDifficulty.current());
        assertEquals(100, WorldAiDifficulty.effectiveSkill(90));
        assertEquals(7, WorldAiDifficulty.reactionInterval(10));
    }

    @Test
    void personalCommanderSkillRemainsDistinctAcrossGlobalDifficulty() {
        WorldAiDifficulty.set(WorldAiDifficulty.Level.EASY);
        assertTrue(WorldAiDifficulty.effectiveSkill(20) < WorldAiDifficulty.effectiveSkill(80));
        WorldAiDifficulty.set(WorldAiDifficulty.Level.HARD);
        assertTrue(WorldAiDifficulty.effectiveSkill(20) < WorldAiDifficulty.effectiveSkill(80));
    }

    @Test
    void worldDifficultyPersistsAndLoads() throws IOException {
        WorldAiDifficulty.set(WorldAiDifficulty.Level.VERY_HARD);
        WorldAiDifficulty.save(temporary);
        WorldAiDifficulty.set(WorldAiDifficulty.Level.EASY);
        WorldAiDifficulty.load(temporary);
        assertEquals(WorldAiDifficulty.Level.VERY_HARD, WorldAiDifficulty.current());
    }

    @Test
    void missingDifficultyFileCreatesNormalDefault() throws IOException {
        WorldAiDifficulty.set(WorldAiDifficulty.Level.EXPERT);
        WorldAiDifficulty.load(temporary);
        assertEquals(WorldAiDifficulty.Level.NORMAL, WorldAiDifficulty.current());
        assertTrue(Files.isRegularFile(WorldAiDifficulty.file(temporary)));
    }

    @Test
    void corruptDifficultyDoesNotSilentlyResetToNormal() throws IOException {
        Path file = WorldAiDifficulty.file(temporary);
        Files.createDirectories(file.getParent());
        Files.writeString(file, "nightmare");
        assertThrows(IOException.class, () -> WorldAiDifficulty.load(temporary));
    }

    @Test
    void parsesStableIdsAndRejectsUnknownValues() {
        assertEquals(WorldAiDifficulty.Level.VERY_EASY, WorldAiDifficulty.Level.parse("very_easy"));
        assertEquals(WorldAiDifficulty.Level.NORMAL, WorldAiDifficulty.Level.parse("NORMAL"));
        assertNull(WorldAiDifficulty.Level.parse("nightmare"));
        assertNull(WorldAiDifficulty.Level.parse(null));
    }
}
