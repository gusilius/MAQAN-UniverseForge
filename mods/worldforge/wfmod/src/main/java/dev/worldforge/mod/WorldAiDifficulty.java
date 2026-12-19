package dev.worldforge.mod;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** One difficulty profile shared by every AI-enabled addon in the saved world. */
public final class WorldAiDifficulty {
    public enum Level {
        VERY_EASY("very_easy", "Very Easy", 1.35, -30),
        EASY("easy", "Easy", 1.15, -15),
        NORMAL("normal", "Normal", 1.00, 0),
        HARD("hard", "Hard", 0.88, 8),
        VERY_HARD("very_hard", "Very Hard", 0.76, 16),
        EXPERT("expert", "Expert", 0.65, 24);

        private final String id, label;
        private final double reactionMultiplier;
        private final int judgementBonus;
        Level(String id, String label, double reactionMultiplier, int judgementBonus) {
            this.id = id; this.label = label;
            this.reactionMultiplier = reactionMultiplier; this.judgementBonus = judgementBonus;
        }
        public String id() { return id; }
        public String label() { return label; }
        public double reactionMultiplier() { return reactionMultiplier; }
        public int effectiveSkill(int personalSkill) {
            return Math.max(0, Math.min(100, personalSkill + judgementBonus));
        }
        public static Level parse(String value) {
            if (value == null) return null;
            for (Level level : values())
                if (level.id.equalsIgnoreCase(value) || level.name().equalsIgnoreCase(value)) return level;
            return null;
        }
    }
    private static volatile Level current = Level.NORMAL;
    private WorldAiDifficulty() {}
    public static Level current() { return current; }
    public static void set(Level level) {
        if (level == null) throw new IllegalArgumentException("AI difficulty is required");
        current = level;
    }
    public static int effectiveSkill(int personalSkill) { return current.effectiveSkill(personalSkill); }
    public static int reactionInterval(int baseTicks) {
        return Math.max(1, (int) Math.round(Math.max(1, baseTicks) * current.reactionMultiplier()));
    }
    public static Path file(Path worldRoot) {
        return worldRoot.resolve("worldforge").resolve("wf_ai_difficulty.txt");
    }
    public static void load(Path worldRoot) throws IOException {
        Path file = file(worldRoot);
        if (!Files.isRegularFile(file)) { current = Level.NORMAL; save(worldRoot); return; }
        Level loaded = Level.parse(Files.readString(file, StandardCharsets.UTF_8).trim());
        if (loaded == null) throw new IOException("Invalid world AI difficulty file: " + file);
        current = loaded;
    }
    public static void save(Path worldRoot) throws IOException {
        Path file = file(worldRoot);
        Files.createDirectories(file.toAbsolutePath().getParent());
        Path temp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(temp, current.id() + System.lineSeparator(), StandardCharsets.UTF_8);
        try {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException unsupported) {
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
