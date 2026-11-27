/** Comments by AI, This class computes the cost of a path on a grid, considering the terrain weights of the underlying polygons. */
package com.graduation.experiment;

import com.graduation.graph.GeoJSONParser;
import com.graduation.model.FaceRecord;
import com.graduation.model.Vertex;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.index.strtree.STRtree;
import org.locationtech.jts.operation.overlayng.OverlayNG;
import org.locationtech.jts.operation.overlayng.OverlayNGRobust;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;

/**
 * Section 6.3 distinguishes the cost used to find a grid route from the cost of its geometry.
 * The search uses cell weights. Here each centre-to-centre segment is split across the
 * reference polygons and each portion contributes its length times its terrain weight.
 * Two routes tied on the grid can therefore receive different reported path costs.
 */
final class GridPathCost {
    private final GeometryFactory factory;
    private final STRtree index = new STRtree();

    /** Load the reference terrain polygons and index them for repeated route scoring. */
    GridPathCost(Path map) throws Exception {
        var parsed = GeoJSONParser.parseFeaturesFromGeoJSON(map.toString());
        factory = parsed.getGeometryFactory();
        if (parsed.getFaces().isEmpty()) throw new IllegalArgumentException("Empty reference map: " + map);
        for (FaceRecord face : parsed.getFaces()) {
            index.insert(face.getPolygon().getEnvelopeInternal(), face);
        }
        index.build();
    }

    /** Sum the weighted polygon-intersection lengths along the route. Return NaN for an empty path or uncovered length beyond tolerance. */
    double compute(List<Vertex> path) {
        if (path.isEmpty()) return Double.NaN;
        double cost = 0;
        for (int i = 1; i < path.size(); i++) {
            Vertex a = path.get(i - 1), b = path.get(i);
            if (a.x == b.x && a.y == b.y) continue;
            Geometry remaining = factory.createLineString(new Coordinate[] {
                    new Coordinate(a.x, a.y), new Coordinate(b.x, b.y)
            });
            List<?> nearby = index.query(remaining.getEnvelopeInternal());
            var candidates = nearby.stream()
                    .map(FaceRecord.class::cast).sorted(Comparator.comparingDouble(FaceRecord::getWeight)).toList();
            // Visit faces in ascending weight and remove each scored portion. A shared boundary is charged once at the cheaper rate.
            for (FaceRecord face : candidates) {
                Geometry polygon = face.getPolygon();
                double length = OverlayNGRobust.overlay(remaining, polygon, OverlayNG.INTERSECTION).getLength();
                if (length == 0) continue;
                cost += length * face.getWeight();
                remaining = OverlayNGRobust.overlay(remaining, polygon, OverlayNG.DIFFERENCE);
                if (remaining.isEmpty()) break;
            }
            // Allow floating-point residue from polygon clipping.
            if (remaining.getLength() > 1e-8) return Double.NaN;
        }
        return cost;
    }
}
