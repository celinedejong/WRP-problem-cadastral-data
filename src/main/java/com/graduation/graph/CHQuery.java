/** comments by AI, This class provides a query method for finding the shortest path in a contraction hierarchy. */
package com.graduation.graph;


import org.jgrapht.Graph;
import org.jgrapht.Graphs;

import com.graduation.model.RegionEdge;


import com.graduation.model.Vertex;

import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import java.util.HashSet;
import java.util.PriorityQueue;
import java.util.Comparator;

public class CHQuery {

    public static class PathResult {
        public final double distance;
        public final Vertex meetingNode;

        /** Store the bidirectional search cost and the vertex where its two searches meet. */
        public PathResult(double distance, Vertex meetingNode) {
            this.distance = distance;
            this.meetingNode = meetingNode;
        }
    }

    /** Search upward in contraction rank from both endpoints. The lowest combined cost
     * at a common vertex gives the distance and meeting vertex returned to the caller.
     */
    public static PathResult findShortestPath(
            Graph<Vertex, RegionEdge> chGraph,
            Map<Vertex, Integer> ranks,
            Vertex source,
            Vertex target) {

        if (source.equals(target)) {
            return new PathResult(0.0, source);
        }

        Map<Vertex, Double> distS = new HashMap<>();
        Map<Vertex, Double> distT = new HashMap<>();

        PriorityQueue<Vertex> pqS = new PriorityQueue<>(Comparator.comparingDouble(distS::get));
        PriorityQueue<Vertex> pqT = new PriorityQueue<>(Comparator.comparingDouble(distT::get));

        distS.put(source, 0.0);
        distT.put(target, 0.0);
        pqS.add(source);
        pqT.add(target);

        Set<Vertex> visitedS = new HashSet<>();
        Set<Vertex> visitedT = new HashSet<>();

        double shortestDistance = Double.POSITIVE_INFINITY;
        Vertex meetingNode = null;

        while (!pqS.isEmpty() || !pqT.isEmpty()) {
            if (!pqS.isEmpty()) {
                Vertex u = pqS.poll();
                visitedS.add(u);
                double dU = distS.get(u);

                if (dU < shortestDistance) {
                    for (RegionEdge edge : chGraph.edgesOf(u)) {
                        Vertex v = Graphs.getOppositeVertex(chGraph, edge, u);

                        if (ranks.get(v) > ranks.get(u)) {
                            double weight = chGraph.getEdgeWeight(edge);
                            double newDist = dU + weight;

                            if (newDist < distS.getOrDefault(v, Double.POSITIVE_INFINITY)) {
                                distS.put(v, newDist);
                                pqS.remove(v); // Update priority queue position
                                pqS.add(v);

                                if (distT.containsKey(v)) {
                                    double potentialShortest = newDist + distT.get(v);
                                    if (potentialShortest < shortestDistance) {
                                        shortestDistance = potentialShortest;
                                        meetingNode = v;
                                    }
                                }
                            }
                        }
                    }
                }
            }

            if (!pqT.isEmpty()) {
                Vertex u = pqT.poll();
                visitedT.add(u);
                double dU = distT.get(u);

                if (dU < shortestDistance) {
                    for (RegionEdge edge : chGraph.edgesOf(u)) {
                        Vertex v = Graphs.getOppositeVertex(chGraph, edge, u);

                        if (ranks.get(v) > ranks.get(u)) {
                            double weight = chGraph.getEdgeWeight(edge);
                            double newDist = dU + weight;

                            if (newDist < distT.getOrDefault(v, Double.POSITIVE_INFINITY)) {
                                distT.put(v, newDist);
                                pqT.remove(v); // Update priority queue position
                                pqT.add(v);

                                if (distS.containsKey(v)) {
                                    double potentialShortest = newDist + distS.get(v);
                                    if (potentialShortest < shortestDistance) {
                                        shortestDistance = potentialShortest;
                                        meetingNode = v;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        return (meetingNode != null) ? new PathResult(shortestDistance, meetingNode) : null;
    }
}