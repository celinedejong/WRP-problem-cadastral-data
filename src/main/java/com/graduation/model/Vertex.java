/** Commented by AI to represent a vertex in the graph, identified by its projected coordinates. */
package com.graduation.model;

import java.io.Serializable;
import java.util.Objects;

/** Graph vertex identified by projected coordinates rounded to four decimal places. */
public class Vertex implements Serializable {
    private static final long serialVersionUID = 1L;

    public final double x;
    public final double y;
    public final boolean original;

    /** Store projected coordinates and the flag distinguishing original from sampled vertices. */
    public Vertex(double x, double y) {
        this(x, y, true);
    }

    /** Store projected coordinates and the flag distinguishing original from sampled vertices. */
    public Vertex(double x, double y, boolean original) {
        this.x = x;
        this.y = y;
        this.original = original;
    }

    /** Compare vertex identity using coordinates rounded to four decimal places. */
    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (o == null || getClass() != o.getClass()) return false;
        Vertex vertex = (Vertex) o;
        return Math.round(vertex.x * 10000.0) == Math.round(x * 10000.0)
                && Math.round(vertex.y * 10000.0) == Math.round(y * 10000.0);
    }

    /** Hash the same rounded coordinates used by vertex equality. */
    @Override
    public int hashCode() {
        return Objects.hash(Math.round(x * 10000.0), Math.round(y * 10000.0));
    }

    /** Format the projected coordinate pair for display. */
    @Override
    public String toString() {
        return String.format("(%.2f, %.2f)", x, y);
    }
}