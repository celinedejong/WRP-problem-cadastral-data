/** Commented by AI to provide utility methods for geometric operations. */
package com.graduation.util;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LineString;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.TopologyException;

import com.fasterxml.jackson.databind.JsonNode;

import com.graduation.model.Vertex;

public class GeometryUtils {

    // ---------- Geometry helpers ----------
    public static final double EPS = 1e-8;

    /** Compare two projected locations within the geometry tolerance. */
    public static boolean pointsEqual(Vertex a, Vertex b) {
        return Math.abs(a.x - b.x) < EPS && Math.abs(a.y - b.y) < EPS;
    }

    // Checks whether the segment is fully inside the polygon or on its boundary.
    // JTS covers() returns false if the segment crosses a hole.
    /** Check that a candidate segment stays inside the polygon or on its boundary. */
    public static boolean isSegmentInsidePolygon(Vertex a, Vertex b, Polygon polygon) {
        GeometryFactory gf = new GeometryFactory();
        LineString segment = gf.createLineString(new Coordinate[] {
                new Coordinate(a.x, a.y),
                new Coordinate(b.x, b.y)
        });

        try {
            return polygon.covers(segment);
        } catch (TopologyException ex) {
            Geometry repaired = polygon.buffer(0);
            if (repaired == null || repaired.isEmpty()) {
                return false;
            }

            try {
                return repaired.covers(segment);
            } catch (TopologyException ignored) {
                return false;
            }
        }
    }

    /** Convert a GeoJSON coordinate ring into a JTS linear ring. */
    public static LinearRing ringNodeToLinearRing(GeometryFactory gf, JsonNode ringNode) {
        int ringCount = ringNode.size();
        if (ringCount < 3) {
            throw new IllegalArgumentException("Invalid GeoJSON polygon ring: fewer than 3 points.");
        }

        boolean closed = pointsEqual(
                new Vertex(ringNode.get(0).get(0).asDouble(), ringNode.get(0).get(1).asDouble()),
                new Vertex(ringNode.get(ringCount - 1).get(0).asDouble(), ringNode.get(ringCount - 1).get(1).asDouble())
        );
        int effectiveCount = closed ? ringCount - 1 : ringCount;

        Coordinate[] coords = new Coordinate[effectiveCount + 1];
        for (int i = 0; i < effectiveCount; i++) {
            coords[i] = new Coordinate(ringNode.get(i).get(0).asDouble(), ringNode.get(i).get(1).asDouble());
        }
        coords[effectiveCount] = coords[0];
        return gf.createLinearRing(coords);
    }

    /** Read the distinct positions along a GeoJSON ring without repeating its closing vertex. */
    public static List<Vertex> ringNodeToVertexList(JsonNode ringNode) {
        int ringCount = ringNode.size();
        if (ringCount < 3) {
            throw new IllegalArgumentException("Invalid GeoJSON polygon ring: fewer than 3 points.");
        }

        boolean closed = pointsEqual(
                new Vertex(ringNode.get(0).get(0).asDouble(), ringNode.get(0).get(1).asDouble()),
                new Vertex(ringNode.get(ringCount - 1).get(0).asDouble(), ringNode.get(ringCount - 1).get(1).asDouble())
        );
        int effectiveCount = closed ? ringCount - 1 : ringCount;

        List<Vertex> vertices = new ArrayList<>();
        for (int i = 0; i < effectiveCount; i++) {
            vertices.add(new Vertex(ringNode.get(i).get(0).asDouble(), ringNode.get(i).get(1).asDouble()));
        }
        return vertices;
    }

    /** Find the vertex closest to the supplied projected coordinates. */
    public static Vertex findNearestVertex(Collection<Vertex> verts, double x, double y) {
        Vertex best = null;
        double bestDist2 = Double.MAX_VALUE;
        for (Vertex v : verts) {
            double dx = v.x - x;
            double dy = v.y - y;
            double d2 = dx*dx + dy*dy;
            if (d2 < bestDist2) {
                bestDist2 = d2;
                best = v;
            }
        }
        return best;
    }

    // Create a canonical key for an undirected edge based on rounded coordinates
    /** Create a rounded, direction-independent identifier for a shared segment. */
    public static String edgeKey(Vertex a, Vertex b) {
        long ax = Math.round(a.x * 10000.0), ay = Math.round(a.y * 10000.0);
        long bx = Math.round(b.x * 10000.0), by = Math.round(b.y * 10000.0);
        if (ax < bx || (ax == bx && ay <= by)) {
            return ax + "_" + ay + "__" + bx + "_" + by;
        } else {
            return bx + "_" + by + "__" + ax + "_" + ay;
        }
    }
}
