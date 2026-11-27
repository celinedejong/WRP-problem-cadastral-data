/** AI generated Test class for the graph builder triangulation. */
package com.graduation.graph;

import static org.junit.Assert.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.junit.Test;
import org.jgrapht.Graph;
import org.jgrapht.alg.connectivity.ConnectivityInspector;
import org.locationtech.jts.geom.Coordinate;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.operation.union.UnaryUnionOp;

import com.graduation.model.FaceRecord;
import com.graduation.model.RegionEdge;
import com.graduation.model.Vertex;

public class GraphBuilderTriangulationTest {
    private static final GraphBuilder.AdaptiveOptions OPTIONS =
            new GraphBuilder.AdaptiveOptions(0.25, 5, 0.5, 200, 16, 96, false);

    /** Create a weighted face from WKT for use in mesh and route assertions. */
    private static FaceRecord face(String id, double weight, String wkt) throws Exception {
        Polygon polygon = (Polygon) new WKTReader().read(wkt);
        List<List<Vertex>> rings = new ArrayList<>();
        rings.add(vertices(polygon.getExteriorRing().getCoordinates()));
        for (int i = 0; i < polygon.getNumInteriorRing(); i++) {
            rings.add(vertices(polygon.getInteriorRingN(i).getCoordinates()));
        }
        return new FaceRecord(polygon, weight, id, rings.get(0), rings, "PERCELEN");
    }

    /** Convert the fixture's polygon coordinates into graph vertices. */
    private static List<Vertex> vertices(Coordinate[] coordinates) {
        List<Vertex> result = new ArrayList<>();
        for (int i = 0; i < coordinates.length - 1; i++) {
            result.add(new Vertex(coordinates[i].x, coordinates[i].y));
        }
        return result;
    }

    /** Combine face geometries to compare the mesh footprint with the source coverage. */
    private static Geometry union(List<FaceRecord> faces) {
        return UnaryUnionOp.union(faces.stream().map(FaceRecord::getPolygon).collect(Collectors.toList()));
    }

    /** Check that triangulation preserves the source footprint and does not introduce overlapping interiors. */
    private static void assertMesh(List<FaceRecord> source, List<FaceRecord> triangles) {
        assertEquals(0, union(source).symDifference(union(triangles)).getArea(), 1e-8);
        Map<String, FaceRecord> owners = source.stream().collect(Collectors.toMap(FaceRecord::getId, f -> f));
        Geometry boundaries = UnaryUnionOp.union(triangles.stream()
                .map(f -> f.getPolygon().getBoundary()).collect(Collectors.toList()));
        double sum = 0;
        for (FaceRecord triangle : triangles) {
            assertEquals(4, triangle.getPolygon().getExteriorRing().getNumPoints());
            assertEquals(0, triangle.getPolygon().getNumInteriorRing());
            FaceRecord owner = owners.get(triangle.getId());
            assertNotNull(owner);
            assertEquals(owner.getWeight(), triangle.getWeight(), 0);
            assertEquals(owner.getLayerType(), triangle.getLayerType());
            assertTrue(owner.getPolygon().covers(triangle.getPolygon()));
            sum += triangle.getPolygon().getArea();
        }
        assertEquals(union(triangles).getArea(), sum, 1e-8); // no overlapping interiors
        for (FaceRecord original : source) {
            assertEquals(0, original.getPolygon().getBoundary().difference(boundaries).getLength(), 1e-8);
        }
    }

    /** Write the fixture faces to a temporary GeoJSON input for the public graph builder. */
    private static Path geojson(List<FaceRecord> faces) throws Exception {
        StringBuilder json = new StringBuilder("{\"type\":\"FeatureCollection\",\"features\":[");
        for (int i = 0; i < faces.size(); i++) {
            FaceRecord face = faces.get(i);
            if (i > 0) json.append(',');
            // Parser weights: public unpaved ground=1, non-public cultivated land=2+4=6.
            json.append("{\"type\":\"Feature\",\"properties\":{\"id\":\"").append(face.getId())
                    .append("\",\"layer_type\":\"").append(face.getWeight() == 6 ? "BEGROEID" : "ONBEGROEID")
                    .append("\",\"terrain_type\":\"").append(face.getWeight() == 6 ? "bouwland" : "onverhard")
                    .append("\",\"openbaar\":").append(face.getWeight() != 6)
                    .append("},\"geometry\":{\"type\":\"Polygon\",\"coordinates\":[");
            for (int r = 0; r < face.getRings().size(); r++) {
                if (r > 0) json.append(',');
                json.append('[');
                List<Vertex> ring = face.getRings().get(r);
                for (int k = 0; k <= ring.size(); k++) {
                    if (k > 0) json.append(',');
                    Vertex v = ring.get(k % ring.size());
                    json.append('[').append(v.x).append(',').append(v.y).append(']');
                }
                json.append(']');
            }
            json.append("]}}");
        }
        Path path = Files.createTempFile("triangulation-test-", ".geojson");
        Files.writeString(path, json.append("]}").toString());
        return path;
    }

    /** Build a triangulated routing graph from fixture faces and sampling options. */
    private static Graph<Vertex, RegionEdge> graph(List<FaceRecord> faces,
            GraphBuilder.AdaptiveOptions options) throws Exception {
        Path file = geojson(faces);
        try {
            return GraphBuilder.buildTriangulationGraphFromGeoJSON(file.toString(), options);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    /** Check the generated routing edges against the source terrain geometry and weights. */
    private static void assertGraph(List<FaceRecord> faces, Graph<Vertex, RegionEdge> graph) {
        List<FaceRecord> triangles = GraphBuilder.triangulateFaces(faces);
        assertFalse(graph.edgeSet().isEmpty());
        for (RegionEdge edge : graph.edgeSet()) {
            Vertex a = graph.getEdgeSource(edge), b = graph.getEdgeTarget(edge);
            Geometry line = faces.get(0).getPolygon().getFactory().createLineString(new Coordinate[] {
                    new Coordinate(a.x, a.y), new Coordinate(b.x, b.y)});
            List<FaceRecord> matching = triangles.stream().filter(t -> t.getId().equals(edge.regionId))
                    .filter(t -> t.getPolygon().buffer(1e-8).covers(line)).collect(Collectors.toList());
            assertFalse("Edge must stay in a triangle of its owner: " + a + " -> " + b, matching.isEmpty());
            assertEquals(matching.get(0).getWeight() * Math.hypot(a.x - b.x, a.y - b.y),
                    graph.getEdgeWeight(edge), 1e-9);
        }
        for (FaceRecord face : faces) for (List<Vertex> ring : face.getRings()) for (Vertex v : ring) {
            assertTrue(graph.containsVertex(v));
            assertTrue(graph.vertexSet().stream().filter(v::equals).findFirst().get().original);
        }
    }

    /** Compare triangulations of convex and concave regions with their original boundaries. */
    @Test public void convexAndConcaveCoverageAndConstraints() throws Exception {
        for (String wkt : List.of("POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0))",
                "POLYGON ((0 0, 10 0, 10 3, 3 3, 3 10, 0 10, 0 0))")) {
            List<FaceRecord> faces = List.of(face("region", 1, wkt));
            assertMesh(faces, GraphBuilder.triangulateFaces(faces));
            Graph<Vertex, RegionEdge> graph = graph(faces, OPTIONS);
            assertGraph(faces, graph);
            assertTrue(new ConnectivityInspector<>(graph).isConnected());
        }
    }

    /** Verify triangles and connections respect an explicit interior hole. */
    @Test public void explicitHoleRemainsEmpty() throws Exception {
        List<FaceRecord> faces = List.of(face("donut", 1,
                "POLYGON ((0 0, 12 0, 12 12, 0 12, 0 0), (3 3, 3 9, 9 9, 9 3, 3 3))"));
        assertMesh(faces, GraphBuilder.triangulateFaces(faces));
        Graph<Vertex, RegionEdge> graph = graph(faces, OPTIONS);
        assertGraph(faces, graph);
        assertTrue(new ConnectivityInspector<>(graph).isConnected());
    }

    /** Check that a nested region keeps its terrain cost inside the enclosing coverage. */
    @Test public void nestedRegionsKeepTheirOwnWeights() throws Exception {
        List<FaceRecord> faces = List.of(
                face("outer", 1, "POLYGON ((0 0, 20 0, 20 20, 0 20, 0 0))"),
                face("middle", 6, "POLYGON ((3 3, 17 3, 17 17, 3 17, 3 3))"),
                face("inner", 1, "POLYGON ((7 7, 13 7, 13 13, 7 13, 7 7))"));
        List<FaceRecord> triangles = GraphBuilder.triangulateFaces(faces);
        assertMesh(faces, triangles);
        assertEquals(204, triangles.stream().filter(t -> t.getId().equals("outer"))
                .mapToDouble(t -> t.getPolygon().getArea()).sum(), 1e-8);
        assertEquals(160, triangles.stream().filter(t -> t.getId().equals("middle"))
                .mapToDouble(t -> t.getPolygon().getArea()).sum(), 1e-8);
        Graph<Vertex, RegionEdge> graph = graph(faces, OPTIONS);
        assertGraph(faces, graph);
        assertTrue(new ConnectivityInspector<>(graph).isConnected());
    }

    /** Exercise a child region that separates its parent's remaining area into several pieces. */
    @Test public void childCanSplitParentIntoMultiplePolygons() throws Exception {
        List<FaceRecord> faces = List.of(
                face("outer", 1, "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0))"),
                face("strip", 6, "POLYGON ((4 0, 6 0, 6 10, 4 10, 4 0))"));
        assertMesh(faces, GraphBuilder.triangulateFaces(faces));
        Graph<Vertex, RegionEdge> graph = graph(faces, OPTIONS);
        assertGraph(faces, graph);
        assertTrue(new ConnectivityInspector<>(graph).isConnected());
    }

    /** Verify shared boundary samples at a T-junction and the cheaper incident cost for travel along it. */
    @Test public void tJunctionSharesSamplesAndChoosesCheaperBoundary() throws Exception {
        List<FaceRecord> faces = List.of(
                face("left", 6, "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0))"),
                face("bottom", 1, "POLYGON ((10 0, 20 0, 20 5, 10 5, 10 0))"),
                face("top", 1, "POLYGON ((10 5, 20 5, 20 10, 10 10, 10 5))"));
        Graph<Vertex, RegionEdge> graph = graph(faces, OPTIONS);
        assertGraph(faces, graph);
        assertTrue(new ConnectivityInspector<>(graph).isConnected());
        double sharedLength = 0;
        for (RegionEdge edge : graph.edgeSet()) {
            Vertex a = graph.getEdgeSource(edge), b = graph.getEdgeTarget(edge);
            if (a.x == 10 && b.x == 10) {
                assertNotEquals("left", edge.regionId);
                assertEquals(Math.abs(a.y - b.y), graph.getEdgeWeight(edge), 1e-9);
                sharedLength += Math.abs(a.y - b.y);
            }
        }
        assertEquals(10, sharedLength, 1e-8);
    }

    /** Check that triangulation does not connect geographically disjoint regions. */
    @Test public void disjointRegionsDoNotAcquireConnections() throws Exception {
        List<FaceRecord> faces = List.of(
                face("a", 1, "POLYGON ((0 0, 4 0, 4 4, 0 4, 0 0))"),
                face("b", 6, "POLYGON ((8 0, 12 0, 12 4, 8 4, 8 0))"));
        Graph<Vertex, RegionEdge> graph = graph(faces, OPTIONS);
        assertEquals(2, new ConnectivityInspector<>(graph).connectedSets().size());
        assertGraph(faces, graph);
    }

    /** Exercise dense and sparse edge policies on the same concave footprint and check their geometry. */
    @Test public void sparseAndFullVisibilityBothStayWithinTriangles() throws Exception {
        List<FaceRecord> faces = List.of(face("region", 1,
                "POLYGON ((0 0, 10 0, 10 3, 3 3, 3 10, 0 10, 0 0))"));
        for (boolean full : List.of(false, true)) {
            Graph<Vertex, RegionEdge> graph = graph(faces,
                    new GraphBuilder.AdaptiveOptions(0.25, 5, 0.5, 0, 16, 96, full));
            assertGraph(faces, graph);
            assertTrue(new ConnectivityInspector<>(graph).isConnected());
        }
    }

    /** Exercise the spacing-only triangulation entry point on an empty feature collection. */
    @Test public void emptyInputAndDoubleOverload() throws Exception {
        Path file = geojson(List.of());
        try {
            assertTrue(GraphBuilder.buildTriangulationGraphFromGeoJSON(file.toString(), 5).vertexSet().isEmpty());
        } finally { Files.deleteIfExists(file); }
    }

    /** Verify intersecting regions without a containment relationship are rejected. */
    @Test public void rejectsPartialOverlap() throws Exception {
        List<FaceRecord> faces = List.of(
                face("a", 1, "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0))"),
                face("b", 6, "POLYGON ((5 5, 15 5, 15 15, 5 15, 5 5))"));
        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> GraphBuilder.triangulateFaces(faces));
        assertTrue(ex.getMessage().contains("a and b"));
    }

    /** Verify coincident regions are rejected as ambiguous triangulation inputs. */
    @Test public void rejectsDuplicateRegions() throws Exception {
        List<FaceRecord> faces = List.of(
                face("a", 1, "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0))"),
                face("b", 6, "POLYGON ((0 0, 10 0, 10 10, 0 10, 0 0))"));
        assertThrows(IllegalArgumentException.class, () -> GraphBuilder.triangulateFaces(faces));
    }

    /** Exercise invalid polygons and nonpositive or nonfinite face penalties. */
    @Test public void rejectsInvalidGeometryAndWeights() throws Exception {
        FaceRecord invalid = face("bowtie", 1, "POLYGON ((0 0, 10 10, 0 10, 10 0, 0 0))");
        assertThrows(IllegalArgumentException.class, () -> GraphBuilder.triangulateFaces(List.of(invalid)));
        for (double weight : new double[] {0, -1, Double.NaN, Double.POSITIVE_INFINITY}) {
            FaceRecord bad = face("bad", weight, "POLYGON ((0 0, 10 0, 0 10, 0 0))");
            assertThrows(IllegalArgumentException.class, () -> GraphBuilder.triangulateFaces(List.of(bad)));
        }
    }

    /** Compare hierarchy queries on a triangulated fixture against the base graph's shortest paths. */
    @Test public void contractionHierarchyMatchesDijkstra() throws Exception {
        List<FaceRecord> faces = List.of(
                face("outer", 1, "POLYGON ((0 0, 12 0, 12 12, 0 12, 0 0))"),
                face("inner", 6, "POLYGON ((3 3, 9 3, 9 9, 3 9, 3 3))"));
        Graph<Vertex, RegionEdge> graph = graph(faces, OPTIONS);
        java.util.concurrent.ThreadPoolExecutor executor =
                (java.util.concurrent.ThreadPoolExecutor) java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            var hierarchy = new org.jgrapht.alg.shortestpath.ContractionHierarchyPrecomputation<>(
                    graph, () -> new java.util.Random(42), executor).computeContractionHierarchy();
            var ch = new org.jgrapht.alg.shortestpath.ContractionHierarchyBidirectionalDijkstra<>(hierarchy);
            var dijkstra = new org.jgrapht.alg.shortestpath.DijkstraShortestPath<>(graph);
            List<Vertex> vertices = new ArrayList<>(graph.vertexSet());
            for (int i = 0; i < vertices.size(); i += Math.max(1, vertices.size() / 8)) {
                Vertex start = vertices.get(i);
                for (Vertex end : List.of(vertices.get(0), vertices.get(vertices.size() - 1))) {
                    assertEquals(dijkstra.getPathWeight(start, end), ch.getPathWeight(start, end), 1e-8);
                }
            }
        } finally {
            executor.shutdownNow();
        }
    }
    // Both connection policies keep samples on triangle sides and exploit convexity.
    /** Check that samples lie on triangle sides and convex connections bypass expensive visibility tests. */
    @Test public void triangleSamplingAndConnectionsNeedNoVisibilityQueries() throws Exception {
        List<FaceRecord> faces = List.of(face("region", 1,
                "POLYGON ((0 0, 10 0, 10 3, 3 3, 3 10, 0 10, 0 0))"));
        List<FaceRecord> triangles = GraphBuilder.triangulateFaces(faces);
        for (boolean full : List.of(false, true)) {
            java.io.PrintStream saved = System.out;
            java.io.ByteArrayOutputStream output = new java.io.ByteArrayOutputStream();
            Graph<Vertex, RegionEdge> built;
            try {
                System.setOut(new java.io.PrintStream(output));
                built = graph(faces, new GraphBuilder.AdaptiveOptions(0.25, 5, 0.5, 0, 16, 96, full));
            } finally {
                System.setOut(saved);
            }
            assertTrue(output.toString().contains("visibilityTests=0, connectivityRepairTests=0"));
            assertGraph(faces, built);
            for (Vertex v : built.vertexSet()) {
                Geometry point = faces.get(0).getPolygon().getFactory().createPoint(new Coordinate(v.x, v.y));
                assertTrue("All samples must be on triangle boundaries", triangles.stream()
                        .anyMatch(t -> t.getPolygon().getBoundary().distance(point) < 1e-8));
            }
        }
    }

}
