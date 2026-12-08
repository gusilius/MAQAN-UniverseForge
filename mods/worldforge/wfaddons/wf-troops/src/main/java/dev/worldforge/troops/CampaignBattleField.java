package dev.worldforge.troops;

import dev.worldforge.army.ArmyEngine;
import dev.worldforge.mod.MapData;
import dev.worldforge.mod.TitleData;

import java.util.ArrayList;
import java.util.List;

/**
 * Converts a campaign encounter's political-map pixel into a real Minecraft battlefield.
 * MapData documents a world centered at block (0,0), with bpp blocks per map pixel.
 * This class only plans positions; it never creates entities, loads chunks or teleports troops.
 */
public final class CampaignBattleField {
    /** Hard safety ceiling for one physical campaign side; strategic rosters remain uncapped by this planner. */
    public static final int MAX_SIDE_PARTICIPANTS = 10_000;

    private CampaignBattleField() {}

    public record Position(double x, double z) {
        public Position {
            if (!Double.isFinite(x) || !Double.isFinite(z))
                throw new IllegalArgumentException("battlefield position must be finite");
        }
    }

    public record Plan(int location, double centerX, double centerZ, double radius,
                       List<Position> sideA, List<Position> sideB,
                       double sideAYaw, double sideBYaw) {
        public Plan {
            if (location <= 0 || !Double.isFinite(centerX) || !Double.isFinite(centerZ)
                    || !Double.isFinite(radius) || radius < 32)
                throw new IllegalArgumentException("invalid battlefield plan");
            sideA = List.copyOf(sideA);
            sideB = List.copyOf(sideB);
            if (sideA.isEmpty() || sideB.isEmpty())
                throw new IllegalArgumentException("both campaign sides need physical participants");
        }
    }

    /** Pixel-center to world-block conversion for a map centered at (0,0). */
    public static double pixelToBlock(double pixel, int pixelCount, double blocksPerPixel) {
        if (!Double.isFinite(pixel) || pixelCount <= 0 || !Double.isFinite(blocksPerPixel)
                || blocksPerPixel <= 0)
            throw new IllegalArgumentException("invalid map pixel coordinate or scale");
        return (pixel - pixelCount / 2.0) * blocksPerPixel;
    }

    /**
     * Builds a compact two-line deployment around the actual campaign barony.
     * The defender holds the center-side nearest the settlement; the attacker starts opposite.
     * Existing entities must be validated and moved by the caller only after every chunk is loaded.
     */
    public static Plan plan(MapData map, ArmyEngine.TacticalEncounter encounter,
                            int sideACount, int sideBCount,
                            Formations.Type formation, double spacing) {
        if (map == null || encounter == null || map.titles == null || formation == null)
            throw new IllegalArgumentException("political map, encounter and formation are required");
        if (sideACount <= 0 || sideBCount <= 0 || sideACount > MAX_SIDE_PARTICIPANTS || sideBCount > MAX_SIDE_PARTICIPANTS
                || !Double.isFinite(spacing) || spacing < 0.8 || spacing > 8.0)
            throw new IllegalArgumentException("invalid battlefield force size or formation spacing");
        TitleData.Title title = map.titles.get(encounter.location());
        if (title == null || title.tier != 0)
            throw new IllegalArgumentException("campaign encounter location is not a barony on this map");

        double centerX = pixelToBlock(title.capX, map.w, map.bpp);
        double centerZ = pixelToBlock(title.capZ, map.h, map.bpp);
        int largest = Math.max(sideACount, sideBCount);
        double halfDepth = Math.ceil(Math.sqrt(largest)) * spacing;
        double separation = Math.max(24.0, halfDepth + 16.0);
        // Keep the entire formation inside the validation radius at every supported spacing.
        // A fixed 384-block cap clipped large, widely spaced armies and made valid 10k plans undeployable.
        double radius = Math.max(64.0, separation + halfDepth + 32.0);

        boolean sideADefends = encounter.defenderA();
        double sideACenterX = centerX + (sideADefends ? separation : -separation);
        double sideBCenterX = centerX + (sideADefends ? -separation : separation);
        double sideAYaw = sideADefends ? 90.0 : 270.0;
        double sideBYaw = sideADefends ? 270.0 : 90.0;

        List<Position> a = positions(formation, sideACount, spacing, sideACenterX, centerZ, sideAYaw);
        List<Position> b = positions(formation, sideBCount, spacing, sideBCenterX, centerZ, sideBYaw);
        return new Plan(encounter.location(), centerX, centerZ, radius, a, b, sideAYaw, sideBYaw);
    }

    private static List<Position> positions(Formations.Type formation, int count, double spacing,
                                            double centerX, double centerZ, double yaw) {
        List<Position> result = new ArrayList<>(count);
        for (double[] point : Formations.place(Formations.slots(formation, count, spacing),
                centerX, centerZ, yaw))
            result.add(new Position(point[0], point[1]));
        return List.copyOf(result);
    }
}
