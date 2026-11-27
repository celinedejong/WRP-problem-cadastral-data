
package com.graduation.graph;

import com.graduation.model.PathResult;
import com.graduation.model.RegionEdge;
import com.graduation.model.Vertex;

import org.jgrapht.Graph;
import org.jgrapht.GraphPath;
import org.jgrapht.alg.interfaces.AStarAdmissibleHeuristic;
import org.jgrapht.alg.shortestpath.AStarShortestPath;

import java.util.Collections;


/** Runs A* with straight-line distance in map units, then reports the sum of the route edge weights. */
public class PathFinder {

    /** Run A* between two graph vertices and return the ordered path and total stored edge weight. */
    public static PathResult findShortestPath(
            Graph<Vertex, RegionEdge> graph,
            Vertex start,
            Vertex end) {

        if (!graph.containsVertex(start) || !graph.containsVertex(end)) {
            System.out.println(
                "Error: Start or End vertex does not exist in the graph network topology."
            );
            return new PathResult(Collections.emptyList(), Double.MAX_VALUE);
        }

        AStarAdmissibleHeuristic<Vertex> heuristic =
                (v1, v2) -> Math.hypot(v1.x - v2.x, v1.y - v2.y);

        AStarShortestPath<Vertex, RegionEdge> aStar =
                new AStarShortestPath<>(graph, heuristic);

        GraphPath<Vertex, RegionEdge> path =
                aStar.getPath(start, end);

        if (path == null) {
            return new PathResult(Collections.emptyList(), Double.MAX_VALUE);
        }

        double sumStored = 0.0;

        System.out.println("Per-edge diagnostics for reconstructed path:");

        for (RegionEdge e : path.getEdgeList()) {
            sumStored += graph.getEdgeWeight(e);
        }

        double totalCost = path.getWeight();

        System.out.printf(
            "Sum of stored edge weights along path = %.6f, gDistances[end]=%.6f%n",
            sumStored,
            totalCost
        );

        System.out.printf(
            "Path successfully computed! Total Path Cost = %.6f units.%n",
            totalCost
        );

        return new PathResult(
            path.getVertexList(),
            totalCost
        );
    }
}
