/** AI generated Test class for the contraction hierarchy. */
package com.graduation.graph;

import com.graduation.model.*;
import org.jgrapht.Graph;
import org.jgrapht.GraphPath;
import org.jgrapht.alg.shortestpath.DijkstraShortestPath;
import org.jgrapht.graph.*;
import org.junit.Test;
import java.io.*;
import java.nio.file.Files;
import java.lang.reflect.Field;
import java.util.*;
import static org.junit.Assert.*;

public class ContractionHierarchyTest {
    /** Create reproducible hierarchy settings for a small fixture with the specified worker count. */
    private static ContractionHierarchy.Options options(int workers) {
        return new ContractionHierarchy.Options(workers, 1000, 10000, false, 0, 42);
    }

    /** Create a seeded weighted graph with isolated vertices and zero or equal-cost alternatives. */
    private static Graph<Vertex, RegionEdge> graph(boolean directed) {
        Graph<Vertex, RegionEdge> graph = directed
                ? new DefaultDirectedWeightedGraph<>(RegionEdge.class)
                : new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
        List<Vertex> vertices = new ArrayList<>();
        for (int i = 0; i < 18; i++) {
            Vertex v = new Vertex(i, i % 4);
            vertices.add(v);
            graph.addVertex(v);
        }
        Random random = new Random(123);
        for (int i = 0; i < 16; i++) for (int j = i + 1; j < 16; j++) {
            if (j == i + 1 || random.nextDouble() < 0.2) {
                RegionEdge edge = new RegionEdge("test");
                graph.addEdge(vertices.get(i), vertices.get(j), edge);
                graph.setEdgeWeight(edge, random.nextInt(10)); // includes zero and equal-cost alternatives
            }
        }
        return graph;
    }

    /** Compare hierarchy routes with Dijkstra for every ordered pair and verify each unpacked path against base edges. */
    private static void compareAllPairs(Graph<Vertex, RegionEdge> graph,
                                        ContractionHierarchy.PreparedHierarchy prepared) {
        DijkstraShortestPath<Vertex, RegionEdge> baseline = new DijkstraShortestPath<>(graph);
        for (Vertex a : graph.vertexSet()) for (Vertex b : graph.vertexSet()) {
            GraphPath<Vertex, RegionEdge> expected = baseline.getPath(a, b);
            PathResult actual = prepared.findShortestPath(a, b).pathResult();
            if (expected == null) {
                assertTrue(actual.path.isEmpty());
                assertEquals(Double.MAX_VALUE, actual.cost, 0);
            } else {
                assertEquals(expected.getWeight(), actual.cost, 1e-9);
                assertEquals(a, actual.path.getFirst());
                assertEquals(b, actual.path.getLast());
                double sum = 0;
                for (int i = 1; i < actual.path.size(); i++) {
                    RegionEdge e = graph.getEdge(actual.path.get(i - 1), actual.path.get(i));
                    assertNotNull("Unpacked path must use original edges", e);
                    sum += graph.getEdgeWeight(e);
                }
                assertEquals(actual.cost, sum, 1e-9);
            }
        }
    }

    /** Check directed and undirected hierarchies against Dijkstra with both worker counts. */
    @Test public void standardHierarchyMatchesDijkstraWithOneAndFourWorkers() {
        for (boolean directed : List.of(false, true)) for (int workers : List.of(1, 4)) {
            Graph<Vertex, RegionEdge> graph = graph(directed);
            var prepared = ContractionHierarchy.prepare(graph, options(workers));
            assertTrue(prepared.usesContractionHierarchy());
            var metrics = prepared.buildMetrics();
            compareAllPairs(graph, prepared);
            assertSame(metrics, prepared.buildMetrics());
        }
    }

    /** Force the size-limit fallback and compare its routes with Dijkstra. */
    @Test public void fallbackMatchesDijkstraEvenWithCheapLongEdges() {
        var graph = graph(false);
        var prepared = ContractionHierarchy.prepare(graph,
                new ContractionHierarchy.Options(1, 0, 0, false, 0, 42));
        assertFalse(prepared.usesContractionHierarchy());
        compareAllPairs(graph, prepared);
    }

    /** Check the default edge limit used before constructing a hierarchy. */
    @Test public void defaultMaxEdgesLimitUsesTwoHundredEightyThousand() {
        assertEquals(280_000, ContractionHierarchy.Options.defaults().maxEdges());
    }

    /** Round-trip the graph and hierarchy and verify the reloaded routes against Dijkstra. */
    @Test public void contractionHierarchyCanBeSavedAndReloaded() throws Exception {
        File cacheFile = File.createTempFile("ch-cache", ".ser");
        File graphFile = File.createTempFile("graph-cache", ".ser");
        try {
            for (boolean directed : List.of(false, true)) {
                var graph = graph(directed);
                var prepared = ContractionHierarchy.prepare(graph, options(1));
                prepared.saveToFile(cacheFile.getAbsolutePath());
                GraphBuilder.saveGraphToFile(graph, graphFile.getAbsolutePath());
                var independentGraph = GraphBuilder.loadGraphFromFile(graphFile.getAbsolutePath());
                assertNotSame(graph.vertexSet().iterator().next(), independentGraph.vertexSet().iterator().next());
                var reloaded = ContractionHierarchy.loadFromFile(cacheFile.getAbsolutePath(), independentGraph);
                assertTrue(reloaded.usesContractionHierarchy());
                assertEquals(0.0, reloaded.buildMetrics().hierarchyBuildTimeMs(), 0.0);
                assertEquals(prepared.buildMetrics().shortcutEdges(), reloaded.buildMetrics().shortcutEdges());
                compareAllPairs(independentGraph, reloaded);
                reloaded.saveToFile(cacheFile.getAbsolutePath());
                compareAllPairs(independentGraph,
                        ContractionHierarchy.loadFromFile(cacheFile.getAbsolutePath(), independentGraph));
            }
        } finally {
            Files.deleteIfExists(cacheFile.toPath());
            Files.deleteIfExists(graphFile.toPath());
        }
    }

    /** Reload shortcuts that bypass other shortcuts and verify unpacked paths use objects from the supplied base graph. */
    @Test public void cachePreservesNestedShortcutsAndGraphObjectIdentity() throws Exception {
        Graph<Vertex, RegionEdge> graph = new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
        Vertex[][] grid = new Vertex[8][8];
        for (int x = 0; x < 8; x++) for (int y = 0; y < 8; y++) {
            grid[x][y] = new Vertex(x, y);
            graph.addVertex(grid[x][y]);
        }
        for (int x = 0; x < 8; x++) for (int y = 0; y < 8; y++) {
            if (x > 0) graph.setEdgeWeight(addEdge(graph, grid[x - 1][y], grid[x][y]), 1);
            if (y > 0) graph.setEdgeWeight(addEdge(graph, grid[x][y - 1], grid[x][y]), 1);
        }
        var prepared = ContractionHierarchy.prepare(graph, options(1));
        var hierarchy = (org.jgrapht.alg.shortestpath.ContractionHierarchyPrecomputation.ContractionHierarchy<?, ?>)
                get(prepared, prepared.getClass(), "hierarchy");
        boolean nested = false;
        for (Object arc : hierarchy.getContractionGraph().edgeSet()) {
            var pair = (org.jgrapht.alg.util.Pair<?, ?>) get(arc, arc.getClass(), "bypassedEdges");
            if (pair != null && (get(pair.getFirst(), arc.getClass(), "bypassedEdges") != null
                    || get(pair.getSecond(), arc.getClass(), "bypassedEdges") != null)) nested = true;
        }
        assertTrue("Fixture must exercise shortcuts of shortcuts", nested);
        File cache = File.createTempFile("nested-ch", ".ser");
        try {
            prepared.saveToFile(cache.getAbsolutePath());
            // A separately built graph with reverse insertion order must also be reusable.
            Graph<Vertex, RegionEdge> copy = new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
            List<Vertex> reversedVertices = new ArrayList<>(graph.vertexSet());
            Collections.reverse(reversedVertices);
            for (Vertex vertex : reversedVertices) copy.addVertex(new Vertex(vertex.x, vertex.y));
            Map<Vertex, Vertex> canonical = new HashMap<>();
            for (Vertex vertex : copy.vertexSet()) canonical.put(vertex, vertex);
            List<RegionEdge> reversedEdges = new ArrayList<>(graph.edgeSet());
            Collections.reverse(reversedEdges);
            for (RegionEdge edge : reversedEdges) copy.setEdgeWeight(addEdge(copy,
                    canonical.get(graph.getEdgeTarget(edge)), canonical.get(graph.getEdgeSource(edge))), 1);
            var loaded = ContractionHierarchy.loadFromFile(cache.getAbsolutePath(), copy);
            compareAllPairs(copy, loaded);
            var loadedHierarchy = (org.jgrapht.alg.shortestpath.ContractionHierarchyPrecomputation.ContractionHierarchy<?, ?>)
                    get(loaded, loaded.getClass(), "hierarchy");
            for (Object arc : loadedHierarchy.getContractionGraph().edgeSet()) {
                Object leaf = get(arc, arc.getClass(), "edge");
                if (leaf != null) assertTrue(copy.containsEdge((RegionEdge) leaf));
            }
            for (Vertex vertex : loaded.findShortestPath(grid[0][0], grid[7][7]).pathResult().path)
                assertSame(canonical.get(vertex), vertex);
        } finally { Files.deleteIfExists(cache.toPath()); }
    }

    /** Create and return a fixture edge whose weight is set by the caller. */
    private static RegionEdge addEdge(Graph<Vertex, RegionEdge> graph, Vertex source, Vertex target) {
        RegionEdge edge = new RegionEdge("test");
        graph.addEdge(source, target, edge);
        return edge;
    }

    /** Try changed weights, topology, direction and invalid cache contents and check that loading fails. */
    @Test public void cacheRejectsChangedGraphAndUnreadableFiles() throws Exception {
        var graph = graph(false);
        File cache = File.createTempFile("invalid-ch", ".ser");
        try {
            ContractionHierarchy.prepare(graph, options(1)).saveToFile(cache.getAbsolutePath());
            var changedWeight = graph(false);
            RegionEdge edge = changedWeight.edgeSet().iterator().next();
            changedWeight.setEdgeWeight(edge, changedWeight.getEdgeWeight(edge) + 1);
            assertThrows(IOException.class, () -> ContractionHierarchy.loadFromFile(cache.getAbsolutePath(), changedWeight));
            var changedTopology = graph(false);
            edge = changedTopology.edgeSet().iterator().next();
            double weight = changedTopology.getEdgeWeight(edge);
            changedTopology.removeEdge(edge);
            changedTopology.setEdgeWeight(addEdge(changedTopology, new Vertex(16, 0), new Vertex(17, 1)), weight);
            assertThrows(IOException.class, () -> ContractionHierarchy.loadFromFile(cache.getAbsolutePath(), changedTopology));
            assertThrows(IOException.class, () -> ContractionHierarchy.loadFromFile(cache.getAbsolutePath(), graph(true)));
            try (ObjectOutputStream stream = new ObjectOutputStream(new FileOutputStream(cache))) {
                stream.writeObject("not a hierarchy");
            }
            assertThrows(IOException.class, () -> ContractionHierarchy.loadFromFile(cache.getAbsolutePath(), graph));
            Files.write(cache.toPath(), new byte[] {1, 2, 3});
            assertThrows(IOException.class, () -> ContractionHierarchy.loadFromFile(cache.getAbsolutePath(), graph));
        } finally { Files.deleteIfExists(cache.toPath()); }
    }

    /** Check the empty-route result for absent or null query endpoints. */
    @Test public void emptyGraphAndMissingEndpoints() {
        Graph<Vertex, RegionEdge> graph = new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
        var prepared = ContractionHierarchy.prepare(graph, options(1));
        assertTrue(prepared.findShortestPath(null, new Vertex(0, 0)).pathResult().path.isEmpty());
        graph = graph(false);
        prepared = ContractionHierarchy.prepare(graph, options(1));
        assertTrue(prepared.findShortestPath(new Vertex(-99, 0),
                graph.vertexSet().iterator().next()).pathResult().path.isEmpty());
    }

    /** Check that negative or nonfinite weights and invalid preparation parameters are rejected. */
    @Test public void rejectsInvalidWeightsAndOptions() {
        for (double weight : new double[] {-1, Double.NaN, Double.POSITIVE_INFINITY}) {
            var graph = graph(false);
            graph.setEdgeWeight(graph.edgeSet().iterator().next(), weight);
            assertThrows(IllegalArgumentException.class, () -> ContractionHierarchy.prepare(graph, options(1)));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new ContractionHierarchy.Options(0, 100, 100, false, 0, 1));
    }

    /** Read a JGraphT internal field so the test can verify shortcut structure and object identity. */
    private static Object get(Object object, Class<?> owner, String name) throws Exception {
        Field f = owner.getDeclaredField(name);
        f.setAccessible(true);
        return f.get(object);
    }
}
