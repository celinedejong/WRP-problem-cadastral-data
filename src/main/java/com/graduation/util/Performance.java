/** Commented by AI to measure and report the performance of the graph algorithms. */
package com.graduation.util;

import java.util.ArrayList;
import java.util.List;

import com.graduation.model.Vertex;

public class Performance {
    public record PerformanceStats(double cost, double buildTimeMs, double algoTimeMs) {}

    public record ContractionHierarchyStats(
            double cost,
            double buildTimeMs,
            double hierarchyBuildTimeMs,
            double chDijkstraTimeMs,
            int originalEdges,
            int shortcutEdges) {
    }

    /** Place regularly spaced interior points along an edge in canonical endpoint order. */
    public static List<Vertex> sampleEdge(Vertex a, Vertex b, double step) {
        // Adjacent faces can traverse the same edge in opposite directions. Sample it in a
        // canonical direction so both faces compute identical floating-point coordinates.
        Vertex start = a;
        Vertex end = b;

        if (start.x > end.x || (Math.abs(start.x - end.x) < 1e-6 && start.y > end.y)) {
            start = b;
            end = a;
        }

        List<Vertex> samples = new ArrayList<>();
        double dx = end.x - start.x;
        double dy = end.y - start.y;
        double len = Math.hypot(dx, dy);

        if (len <= GeometryUtils.EPS || step <= GeometryUtils.EPS) return samples;

        int count = (int) Math.floor(len / step);
        for (int k = 1; k <= count; k++) {
            double dist = k * step;
            if (dist >= len - GeometryUtils.EPS) break;
            double t = dist / len;

            double sx = start.x + dx * t;
            double sy = start.y + dy * t;
            samples.add(new Vertex(sx, sy, false));
        }
        return samples;
    }
}
