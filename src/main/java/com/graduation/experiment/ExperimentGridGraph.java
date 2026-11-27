/** Comments by AI, This class builds a grid graph from a map and a grid size. */

package com.graduation.experiment;

import com.graduation.graph.GeoJSONParser;
import com.graduation.model.*;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultUndirectedWeightedGraph;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.locationtech.jts.index.strtree.STRtree;
import org.locationtech.jts.operation.union.UnaryUnionOp;
import java.nio.file.Path;
import java.util.*;

/** Eight-neighbour cells fully inside the coverage. No edges through missing coverage. */
final class ExperimentGridGraph {
    /** Build the eight-neighbour grid from fully covered cells, assigning each cell the highest terrain weight with positive-area overlap. */
    static Graph<Vertex, RegionEdge> build(Path map, double size) throws Exception {
        if (!Double.isFinite(size) || size <= 0) throw new IllegalArgumentException("Positive grid size required");
        var parsed = GeoJSONParser.parseFeaturesFromGeoJSON(map.toString());
        var faces = parsed.getFaces();
        Graph<Vertex, RegionEdge> graph = new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
        if (faces.isEmpty()) throw new IllegalArgumentException("Empty map");
        Geometry coverage = UnaryUnionOp.union(faces.stream().map(FaceRecord::getPolygon).toList());
        var prepared = PreparedGeometryFactory.prepare(coverage);
        var factory = parsed.getGeometryFactory();
        var bounds = coverage.getEnvelopeInternal();
        double rowCount = Math.ceil(bounds.getHeight() / size), colCount = Math.ceil(bounds.getWidth() / size);
        if (rowCount * colCount > Integer.MAX_VALUE) throw new IllegalArgumentException("Grid too large");
        int rows = (int) rowCount, cols = (int) colCount;
        STRtree index = new STRtree();
        for (var face : faces) index.insert(face.getPolygon().getEnvelopeInternal(), face);
        index.build();
        Vertex[] previous = new Vertex[cols];
        double[] previousWeights = new double[cols];
        for (int row = 0; row < rows; row++) {
            Vertex[] current = new Vertex[cols];
            double[] weights = new double[cols];
            for (int col = 0; col < cols; col++) {
                double x = bounds.getMinX() + col * size, y = bounds.getMinY() + row * size;
                Envelope envelope = new Envelope(x, x + size, y, y + size);
                Geometry cell = factory.toGeometry(envelope);
                if (!prepared.covers(cell)) continue;
                // Section 4.2.1 assigns one weight to the whole cell. Even a small
                // positive-area overlap with expensive terrain can set its weight.
                // Touching a polygon along an edge or at a corner contributes zero area.
                double weight = 0;
                for (Object item : index.query(envelope)) {
                    FaceRecord face = (FaceRecord) item;
                    if (face.getPolygon().intersection(cell).getArea() > 0)
                        weight = Math.max(weight, face.getWeight());
                }
                if (!Double.isFinite(weight) || weight <= 0) throw new IllegalStateException("Invalid grid cell weight");
                Vertex vertex = new Vertex(x + size / 2, y + size / 2, false);
                current[col] = vertex;
                weights[col] = weight;
                graph.addVertex(vertex);
                if (col > 0 && current[col - 1] != null)
                    connect(graph, vertex, current[col - 1], weight, weights[col - 1]);
                for (int other = Math.max(0, col - 1); other <= Math.min(cols - 1, col + 1); other++) {
                    Vertex target = previous[other];
                    if (target != null && prepared.covers(factory.createLineString(new Coordinate[] {
                            new Coordinate(vertex.x, vertex.y), new Coordinate(target.x, target.y)})))
                        connect(graph, vertex, target, weight, previousWeights[other]);
                }
            }
            previous = current;
            previousWeights = weights;
        }
        if (graph.vertexSet().isEmpty()) throw new IllegalArgumentException("No fully covered cells at grid size " + size);
        return graph;
    }
    /** Add a centre-to-centre edge and weight its length by the mean of the two cell weights. */
    private static void connect(Graph<Vertex, RegionEdge> graph, Vertex a, Vertex b, double wa, double wb) {
        RegionEdge edge = new RegionEdge("grid_cell");
        graph.addEdge(a, b, edge);
        // Half of the centre-to-centre step lies in each cell, including diagonal steps.
        graph.setEdgeWeight(edge, Math.hypot(a.x - b.x, a.y - b.y) * (wa / 2 + wb / 2));
    }
}
