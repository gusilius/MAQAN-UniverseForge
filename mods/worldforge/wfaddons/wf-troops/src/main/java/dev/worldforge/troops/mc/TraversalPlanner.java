package dev.worldforge.troops.mc;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;

/**
 * Bounded 3D A* over environment-provided traversal edges.
 *
 * The planner deliberately does not inspect or load chunks itself. The world adapter
 * must reject unloaded positions and expose only transitions physically supported by
 * the participant's TraversalProfile.
 */
public final class TraversalPlanner {
    public enum Mode { WALK, JUMP, SWIM, DIVE, CLIMB, FLY }

    public record Node(int x, int y, int z, Mode mode) {
        public Node {
            if (mode == null) throw new IllegalArgumentException("Movement mode is required");
        }
    }

    public record Edge(Node destination, double movementCost, double hazardCost) {
        public Edge {
            if (destination == null || !Double.isFinite(movementCost) || movementCost <= 0.0D
                    || !Double.isFinite(hazardCost) || hazardCost < 0.0D) {
                throw new IllegalArgumentException("Invalid traversal edge");
            }
        }

        double totalCost() { return movementCost + hazardCost; }
    }

    public interface Environment {
        boolean isChunkLoaded(int x, int z);
        boolean isSafe(Node node, TraversalProfile profile);
        Iterable<Edge> outgoing(Node from, TraversalProfile profile);
    }

    public record Result(List<Node> path, double cost, int visited, boolean complete) {
        public Result {
            path = List.copyOf(path);
        }
    }

    private record Open(Node node, double cost, double estimate) {}

    private TraversalPlanner() {}

    public static Result findPath(Environment environment, TraversalProfile profile,
                                   Node start, Node goal, int maxVisited) {
        if (environment == null || profile == null || start == null || goal == null
                || maxVisited <= 0 || !profile.supports(start.mode()) || !profile.supports(goal.mode())
                || !loadedAndSafe(environment, profile, start)
                || !loadedAndSafe(environment, profile, goal)) {
            return new Result(List.of(), Double.POSITIVE_INFINITY, 0, false);
        }
        if (start.equals(goal)) return new Result(List.of(start), 0.0D, 0, true);

        PriorityQueue<Open> open = new PriorityQueue<>(Comparator.comparingDouble(Open::estimate));
        Map<Node, Double> costs = new HashMap<>();
        Map<Node, Node> previous = new HashMap<>();
        costs.put(start, 0.0D);
        open.add(new Open(start, 0.0D, heuristic(start, goal)));
        int visited = 0;

        while (!open.isEmpty() && visited < maxVisited) {
            Open current = open.poll();
            double best = costs.getOrDefault(current.node(), Double.POSITIVE_INFINITY);
            if (current.cost() > best + 1.0E-8D) continue;
            visited++;
            if (current.node().equals(goal)) {
                List<Node> path = new ArrayList<>();
                Node cursor = goal;
                path.add(cursor);
                while (!cursor.equals(start)) {
                    cursor = previous.get(cursor);
                    if (cursor == null) return new Result(List.of(), Double.POSITIVE_INFINITY, visited, false);
                    path.add(cursor);
                }
                Collections.reverse(path);
                return new Result(path, best, visited, true);
            }

            Iterable<Edge> edges = environment.outgoing(current.node(), profile);
            if (edges == null) continue;
            for (Edge edge : edges) {
                if (edge == null) continue;
                Node next = edge.destination();
                if (!profile.supports(next.mode()) || !loadedAndSafe(environment, profile, next)) continue;
                double candidate = best + edge.totalCost();
                if (candidate + 1.0E-8D >= costs.getOrDefault(next, Double.POSITIVE_INFINITY)) continue;
                costs.put(next, candidate);
                previous.put(next, current.node());
                open.add(new Open(next, candidate, candidate + heuristic(next, goal)));
            }
        }
        return new Result(List.of(), Double.POSITIVE_INFINITY, visited, false);
    }

    private static boolean loadedAndSafe(Environment environment, TraversalProfile profile, Node node) {
        return environment.isChunkLoaded(node.x(), node.z()) && environment.isSafe(node, profile);
    }

    private static double heuristic(Node a, Node b) {
        double dx = (double) a.x() - b.x();
        double dy = (double) a.y() - b.y();
        double dz = (double) a.z() - b.z();
        return Math.sqrt(dx * dx + dy * dy + dz * dz);
    }
}
