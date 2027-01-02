package dev.worldforge.troops.mc;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TraversalPlannerTest {
    private static final TraversalProfile WALKER =
            new TraversalProfile(true, true, false, false, false, false, 3.0D, 1.0D);

    @Test
    void findsThreeDimensionalRouteAndAccountsForHazardCost() {
        var start = new TraversalPlanner.Node(0, 64, 0, TraversalPlanner.Mode.WALK);
        var raised = new TraversalPlanner.Node(1, 65, 0, TraversalPlanner.Mode.JUMP);
        var detour = new TraversalPlanner.Node(0, 64, 1, TraversalPlanner.Mode.WALK);
        var goal = new TraversalPlanner.Node(2, 65, 0, TraversalPlanner.Mode.WALK);
        TraversalPlanner.Environment world = environment(List.of(
                new TraversalPlanner.Edge(raised, 1.0D, 20.0D),
                new TraversalPlanner.Edge(detour, 1.0D, 0.0D)),
                List.of(new TraversalPlanner.Edge(goal, 1.0D, 0.0D)));

        var result = TraversalPlanner.findPath(world, WALKER, start, goal, 64);

        assertTrue(result.complete());
        assertEquals(List.of(start, detour), result.path().subList(0, 2));
        assertEquals(goal, result.path().get(result.path().size() - 1));
    }

    @Test
    void neverPlansThroughUnloadedChunks() {
        var start = new TraversalPlanner.Node(0, 64, 0, TraversalPlanner.Mode.WALK);
        var goal = new TraversalPlanner.Node(16, 64, 0, TraversalPlanner.Mode.WALK);
        var environment = new TraversalPlanner.Environment() {
            public boolean isChunkLoaded(int x, int z) { return x < 16; }
            public boolean isSafe(TraversalPlanner.Node node, TraversalProfile profile) { return true; }
            public Iterable<TraversalPlanner.Edge> outgoing(TraversalPlanner.Node from, TraversalProfile profile) {
                return List.of(new TraversalPlanner.Edge(goal, 1.0D, 0.0D));
            }
        };

        var result = TraversalPlanner.findPath(environment, WALKER, start, goal, 32);

        assertFalse(result.complete());
        assertTrue(result.path().isEmpty());
    }

    @Test
    void excludesTransitionsOutsideParticipantCapabilities() {
        var start = new TraversalPlanner.Node(0, 64, 0, TraversalPlanner.Mode.WALK);
        var water = new TraversalPlanner.Node(1, 63, 0, TraversalPlanner.Mode.DIVE);
        var goal = new TraversalPlanner.Node(2, 64, 0, TraversalPlanner.Mode.WALK);
        var environment = environment(List.of(new TraversalPlanner.Edge(water, 1.0D, 0.0D)),
                List.of(new TraversalPlanner.Edge(goal, 1.0D, 0.0D)));

        var result = TraversalPlanner.findPath(environment, WALKER, start, goal, 32);

        assertFalse(result.complete());
    }

    @Test
    void boundsSearchAndRejectsUnsafeEndpoints() {
        var start = new TraversalPlanner.Node(0, 64, 0, TraversalPlanner.Mode.WALK);
        var goal = new TraversalPlanner.Node(20, 64, 0, TraversalPlanner.Mode.WALK);
        var result = TraversalPlanner.findPath(new TraversalPlanner.Environment() {
            public boolean isChunkLoaded(int x, int z) { return true; }
            public boolean isSafe(TraversalPlanner.Node node, TraversalProfile profile) { return node.x() != 20; }
            public Iterable<TraversalPlanner.Edge> outgoing(TraversalPlanner.Node from, TraversalProfile profile) {
                return List.of();
            }
        }, WALKER, start, goal, 1);

        assertFalse(result.complete());
        assertTrue(result.path().isEmpty());
    }

    private static TraversalPlanner.Environment environment(
            List<TraversalPlanner.Edge> fromStart, List<TraversalPlanner.Edge> fromIntermediate) {
        return new TraversalPlanner.Environment() {
            public boolean isChunkLoaded(int x, int z) { return true; }
            public boolean isSafe(TraversalPlanner.Node node, TraversalProfile profile) { return true; }
            public Iterable<TraversalPlanner.Edge> outgoing(TraversalPlanner.Node from, TraversalProfile profile) {
                if (from.x() == 0 && from.z() == 0) return fromStart;
                if (from.x() == 0 && from.z() == 1) return fromIntermediate;
                if (from.x() == 1 && from.y() == 65) return fromIntermediate;
                return List.of();
            }
        };
    }
}
