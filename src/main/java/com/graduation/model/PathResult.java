/** Commented by AI to represent the result of a pathfinding query, but checked for correctness. */
package com.graduation.model;

import java.util.*;


    /** Ordered route vertices and their total weighted traversal cost. */
public class PathResult {
    public final List<Vertex> path;
    public final double cost;

    /** Store an ordered route and its accumulated weighted cost. */
    public PathResult(List<Vertex> path, double cost) {
        this.path = path;
        this.cost = cost;
    }
}    