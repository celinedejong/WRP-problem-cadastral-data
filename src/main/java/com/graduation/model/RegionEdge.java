/** Commented by AI to represent an edge in the graph that is associated with a specific region. */
package com.graduation.model;

import java.io.Serializable;

import org.jgrapht.graph.DefaultWeightedEdge;

/** Associates a weighted graph edge with the region used to score its traversal. */
public class RegionEdge extends DefaultWeightedEdge implements Serializable {
    private static final long serialVersionUID = 1L;

    public final String regionId;

    /** Attach a region identifier to a graph edge so the traversal can be traced to its terrain. */
    public RegionEdge(String regionId) {
        this.regionId = regionId;
    }

    /** Format the region identifier together with the underlying edge description. */
    @Override
    public String toString() {
        return regionId + " (" + super.toString() + ")";
    }
}