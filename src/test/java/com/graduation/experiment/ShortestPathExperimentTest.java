
/** AI generated Test class for the shortest path experiment. */
package com.graduation.experiment;

import com.graduation.graph.GraphCache;
import com.graduation.graph.ContractionHierarchy;
import com.graduation.model.RegionEdge;
import com.graduation.model.Vertex;
import org.jgrapht.Graph;
import org.jgrapht.graph.DefaultDirectedWeightedGraph;
import org.jgrapht.graph.DefaultUndirectedWeightedGraph;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.Assert.*;

public class ShortestPathExperimentTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();

    /** Build a small directed or undirected fixture for comparing baseline and hierarchy queries. */
    private Graph<Vertex, RegionEdge> graph(boolean directed) {
        Graph<Vertex, RegionEdge> graph = directed
                ? new DefaultDirectedWeightedGraph<>(RegionEdge.class)
                : new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
        Vertex a = new Vertex(0, 0), b = new Vertex(3, 0), c = new Vertex(3, 4), isolated = new Vertex(99, 99);
        List.of(a, b, c, isolated).forEach(graph::addVertex);
        edge(graph, a, b, 6); edge(graph, b, c, 8); edge(graph, a, c, 50);
        return graph;
    }
    /** Connect two fixture vertices with the requested test weight. */
    private void edge(Graph<Vertex, RegionEdge> graph, Vertex a, Vertex b, double weight) {
        RegionEdge edge = new RegionEdge("test"); graph.addEdge(a, b, edge); graph.setEdgeWeight(edge, weight);
    }
    /** Build a hierarchy for a fixture graph with the test preparation settings. */
    private ContractionHierarchy.PreparedHierarchy prepare(Graph<Vertex, RegionEdge> graph) {
        return ContractionHierarchy.prepare(graph, new ContractionHierarchy.Options(1, 1000, 10000, false, 0, 42));
    }

    /** Check repeatability and uniqueness of sampled pairs and the error for an oversized request. */
    @Test public void samplesUniqueReproduciblePairsAndRejectsImpossibleCounts() {
        var graph = graph(false);
        List<Vertex> vertices = ShortestPathExperiment.largestComponent(graph);
        assertEquals(3, vertices.size());
        var pairs = ShortestPathExperiment.samplePairs(vertices, 6, 42);
        assertEquals(6, new HashSet<>(pairs).size());
        assertEquals(pairs, ShortestPathExperiment.samplePairs(vertices, 6, 42));
        for (var pair : pairs) assertNotEquals(pair.source(), pair.destination());
        assertThrows(IllegalArgumentException.class, () -> ShortestPathExperiment.samplePairs(vertices, 7, 42));
        assertThrows(IllegalArgumentException.class, () -> ShortestPathExperiment.samplePairs(List.of(), 1, 42));
        assertThrows(IllegalArgumentException.class, () -> ShortestPathExperiment.samplePairs(List.of(vertices.getFirst()), 1, 42));
    }

    /** Check deterministic component selection and mutual reachability for sampled directed pairs. */
    @Test public void componentSelectionIsDeterministicAndDirectedPairsAreStronglyConnected() {
        Graph<Vertex, RegionEdge> graph = new DefaultDirectedWeightedGraph<>(RegionEdge.class);
        Vertex a = new Vertex(0, 0), b = new Vertex(1, 0), c = new Vertex(5, 0), d = new Vertex(6, 0);
        List.of(d, c, b, a).forEach(graph::addVertex);
        edge(graph, a, b, 1); edge(graph, b, a, 1); edge(graph, c, d, 1); edge(graph, d, c, 1);
        edge(graph, b, c, 1);
        assertEquals(List.of(a, b), ShortestPathExperiment.largestComponent(graph));
    }

    /** Verify that endpoint separation, travelled distance and accumulated edge cost are recorded separately. */
    @Test public void recordsSeparateEuclideanDistanceWeightedCostAndRouteLength() throws Exception {
        for (boolean directed : List.of(false, true)) for (String baseline : List.of("dijkstra", "bidirectional")) {
            var graph = graph(directed);
            var pairs = List.of(new ShortestPathExperiment.QueryPair(new Vertex(0, 0), new Vertex(3, 4)),
                    new ShortestPathExperiment.QueryPair(new Vertex(0, 0), new Vertex(99, 99)),
                    new ShortestPathExperiment.QueryPair(new Vertex(3, 0), new Vertex(3, 0)));
            var results = ShortestPathExperiment.measure(graph, prepare(graph), pairs, baseline, 3, 2, 42);
            assertEquals(5, pairs.getFirst().euclideanDistance(), 0);
            assertEquals(14, results.getFirst().noCh().cost(), 0);
            assertEquals(14, results.getFirst().ch().cost(), 0);
            assertEquals(7, results.getFirst().noCh().distance(), 0);
            assertEquals(7, results.getFirst().ch().distance(), 0);
            assertFalse(results.get(1).noCh().reachable());
            assertFalse(results.get(1).ch().reachable());
            assertEquals(0, results.get(2).ch().distance(), 0);
            assertEquals(0, results.get(2).ch().cost(), 0);
            for (var result : results) {
                assertEquals(3, result.noChNanos().length);
                for (long nanos : result.noChNanos()) assertTrue(nanos >= 0);
                for (long nanos : result.chNanos()) assertTrue(nanos >= 0);
            }

        }
    }

    /** Replay a saved workload and check that coordinates outside the eligible vertex set are rejected. */
    @Test public void savedPairsReplayExactlyAndInvalidCoordinatesAreRejected() throws Exception {
        var graph = graph(false);
        var pairs = ShortestPathExperiment.samplePairs(ShortestPathExperiment.largestComponent(graph), 6, 19);
        Path file = temporary.newFile().toPath();
        ShortestPathExperiment.writePairs(file, pairs);
        assertEquals(pairs, ShortestPathExperiment.readPairs(file, graph));
        Files.writeString(file, "source_x,source_y,destination_x,destination_y\n0,0,7,8\n");
        assertThrows(java.io.IOException.class, () -> ShortestPathExperiment.readPairs(file, graph));
    }

    /** Ensure the benchmark rejects a fallback used as CH and detects inconsistent route costs. */
    @Test public void rejectsFallbackAndDetectsWrongGraphCosts() throws Exception {
        var graph = graph(false);
        var pairs = List.of(new ShortestPathExperiment.QueryPair(new Vertex(0, 0), new Vertex(3, 4)));
        var fallback = ContractionHierarchy.prepare(graph, new ContractionHierarchy.Options(1, 0, 0, false, 0, 42));
        assertThrows(IllegalArgumentException.class,
                () -> ShortestPathExperiment.measure(graph, fallback, pairs, "dijkstra", 1, 0, 42));
        var prepared = prepare(graph);
        graph.setEdgeWeight(graph.getEdge(new Vertex(0, 0), new Vertex(3, 0)), 1);
        assertThrows(IllegalStateException.class,
                () -> ShortestPathExperiment.measure(graph, prepared, pairs, "dijkstra", 1, 0, 42));
    }

    /** Check benchmark defaults and the summary statistics used in its output. */
    @Test public void defaultsAndStatistics() throws Exception {
        Path root = temporary.newFolder().toPath();
        for (String region : List.of("test2", "another_region")) {
            Path directory = Files.createDirectories(root.resolve(region));
            for (int tolerance : new int[] {5, 2}) Files.writeString(directory.resolve("map_test" + tolerance + ".geojson"), "{\"preprocessing_version\":\"coverage_jts_1.20_v1\",\"simplification_tolerance_metres\":" + tolerance + ",\"features\":[]}");
        }
        var settings = ShortestPathExperiment.Settings.parse(new String[] {"--data-root", root.toString()});
        assertEquals("test2", settings.dataset()); assertEquals(1000, settings.pairs());
        assertEquals(5, settings.repeats()); assertEquals(42, settings.seed());
        assertEquals(root.resolve("test2"), settings.cacheDir());
        assertEquals("another_region", ShortestPathExperiment.Settings.parse(new String[] {"--data-root", root.toString(), "--region", "another_region"}).dataset());
        assertEquals("all", ShortestPathExperiment.Settings.parse(new String[] {"--data-root", root.toString(), "--pair-scope", "all"}).pairScope());
        assertThrows(IllegalArgumentException.class, () -> ShortestPathExperiment.Settings.parse(new String[] {"--data-root", root.toString(), "--region", "typo"}));
        assertThrows(IllegalArgumentException.class, () -> ShortestPathExperiment.Settings.parse(new String[] {"--data-root", root.toString(), "--repeats", "0"}));
        assertThrows(IllegalArgumentException.class, () -> ShortestPathExperiment.Settings.parse(new String[] {"--typo", "0"}));
        assertEquals(2.5, ShortestPathExperiment.median(new long[] {4, 1, 3, 2}), 0);
        assertEquals(3, ShortestPathExperiment.median(new long[] {1, 9, 3}), 0);
    }
    /** Run the legacy configurations and check that they share their caches and produce one combined CSV. */
    @Test public void eightConfigurationsWriteOneCsvAndReuseAllCaches() throws Exception {
        Path directory = temporary.newFolder().toPath();
        for (int tolerance : new int[] {5, 2}) Files.writeString(directory.resolve("map_t" + tolerance + ".geojson"), """
                {"type":"FeatureCollection","preprocessing_version":"coverage_jts_1.20_v1","simplification_tolerance_metres":%d,"features":[
                {"type":"Feature","properties":{"id":"test","layer_type":"PERCELEN","openbaar":true},
                "geometry":{"type":"Polygon","coordinates":[[[0,0],[200,0],[200,200],[0,200],[0,0]]]}}]}
                """.formatted(tolerance));
        Map<Path, byte[]> caches = new HashMap<>();
        Map<Path, java.nio.file.attribute.FileTime> modified = new HashMap<>();
        List<String> firstRows = null;
        for (int run = 1; run <= 2; run++) {
            Path output = directory.resolve("results/run" + run + ".csv");
            ShortestPathExperiment.execute(ShortestPathExperiment.Settings.parse(new String[] {
                    "--data-root", directory.getParent().toString(), "--region", directory.getFileName().toString(),
                    "--output", output.toString(), "--pairs", "10", "--repeats", "2", "--warmup", "2"}));
            List<String> rows = Files.readAllLines(output);
            assertEquals(11, rows.size());
            assertEquals(38, rows.getFirst().split(",", -1).length);
            for (int row = 1; row < rows.size(); row++) {
                String[] cells = rows.get(row).split(",", -1);
                assertEquals(38, cells.length);
                for (int c = 6; c < cells.length; c += 4) {
                    assertTrue(Double.parseDouble(cells[c]) >= 0);
                    assertTrue(Double.parseDouble(cells[c + 2]) >= 0);
                    assertTrue(Double.parseDouble(cells[c + 3]) + 1e-9 >= Double.parseDouble(cells[5]));
                }
                for (int c : new int[] {6, 10, 22, 26})
                    assertEquals(Double.parseDouble(cells[c + 1]), Double.parseDouble(cells[c + 9]), 1e-8);
                if (firstRows != null) {
                    String[] first = firstRows.get(row).split(",", -1);
                    for (int c = 0; c < cells.length; c++) if (c < 6 || (c - 6) % 4 != 2) assertEquals(first[c], cells[c]);
                }
            }
            if (run == 1) {
                firstRows = rows;
                try (var files = Files.list(directory)) {
                    for (Path file : files.filter(f -> f.toString().endsWith(".ser")).toList()) {
                        caches.put(file, Files.readAllBytes(file)); modified.put(file, Files.getLastModifiedTime(file));
                        assertNotNull(GraphCache.readComputationTime(file));
                    }
                }
                assertEquals(8, caches.size());
            } else for (Path file : caches.keySet()) {
                assertArrayEquals(caches.get(file), Files.readAllBytes(file));
                assertEquals(modified.get(file), Files.getLastModifiedTime(file));
            }
        }
        try (var files = Files.list(directory.resolve("results"))) { assertEquals(2, files.count()); }
        assertThrows(java.io.IOException.class, () -> ShortestPathExperiment.execute(
                ShortestPathExperiment.Settings.parse(new String[] {"--data-root", directory.getParent().toString(),
                        "--region", directory.getFileName().toString(), "--output", "results/run1.csv"})));

        // Old caches have no recoverable historical timing; do not rebuild them just to fill a cell.
        for (Path file : caches.keySet()) Files.delete(file.resolveSibling(file.getFileName() + ".timing.json"));
        ShortestPathExperiment.main(new String[] {"--data-root", directory.getParent().toString(),
                "--region", directory.getFileName().toString(), "--output", "results/replay.csv",
                "--pairs-file", "results/run1.csv", "--repeats", "1", "--warmup", "0"});
        var replay = Files.readAllLines(directory.resolve("results/replay.csv"));
        assertEquals(firstRows.size(), replay.size());
        for (int row = 1; row < replay.size(); row++) {
            String[] cells = replay.get(row).split(",", -1);
            for (int c = 6; c < 38; c += 4) assertEquals("", cells[c]);
            assertArrayEquals(Arrays.copyOf(firstRows.get(row).split(","), 6), Arrays.copyOf(cells, 6));
        }
        for (Path file : caches.keySet()) {
            assertArrayEquals(caches.get(file), Files.readAllBytes(file));
            assertEquals(modified.get(file), Files.getLastModifiedTime(file));
        }
    }

    /** Check that size limits apply to new CH builds while existing hierarchies and baseline queries remain usable. */
    @Test public void sizeLimitsSkipOnlyChAndCachedHierarchiesStillRun() throws Exception {
        Path directory = temporary.newFolder().toPath();
        for (int tolerance : new int[] {5, 2}) Files.writeString(directory.resolve("map_t" + tolerance + ".geojson"), """
                {"type":"FeatureCollection","preprocessing_version":"coverage_jts_1.20_v1","simplification_tolerance_metres":%d,"features":[
                {"type":"Feature","properties":{"id":"test","layer_type":"PERCELEN","openbaar":true},
                "geometry":{"type":"Polygon","coordinates":[[[0,0],[200,0],[200,200],[0,200],[0,0]]]}}]}
                """.formatted(tolerance));
        var properties = List.of("wrp.ch.maxVertices", "wrp.ch.maxEdges", "wrp.ch.force");
        Map<String, String> previous = new HashMap<>();
        for (String property : properties) previous.put(property, System.getProperty(property));
        try {
            System.setProperty("wrp.ch.force", "false");
            for (int run = 0; run < 3; run++) {
                // First skip all by edge limit; then build only 4-vertex nontri CHs;
                // finally lower both limits to zero and reuse those cached CHs.
                System.setProperty("wrp.ch.maxVertices", run == 0 ? "100" : run == 1 ? "4" : "0");
                System.setProperty("wrp.ch.maxEdges", run == 1 ? "100" : "0");
                ShortestPathExperiment.main(new String[] {"--data-root", directory.getParent().toString(),
                        "--region", directory.getFileName().toString(), "--output", "results/skip" + run + ".csv",
                        "--pairs", "10", "--repeats", "2", "--warmup", "2"});
                var rows = Files.readAllLines(directory.resolve("results/skip" + run + ".csv"));
                assertEquals(11, rows.size());
                assertEquals(38, rows.getFirst().split(",", -1).length);
                for (String row : rows.subList(1, rows.size())) {
                    var cells = row.split(",", -1);
                    assertEquals(38, cells.length);
                    for (int start : new int[] {6, 10, 22, 26})
                        for (int c = start; c < start + 4; c++) assertTrue(Double.parseDouble(cells[c]) >= 0);
                    for (int start : new int[] {14, 18, 30, 34}) {
                        boolean skipped = run == 0 || start == 18 || start == 34;
                        for (int c = start; c < start + 4; c++) {
                            if (skipped) assertEquals("", cells[c]);
                            else assertTrue(Double.parseDouble(cells[c]) >= 0);
                        }
                        if (!skipped) assertEquals(Double.parseDouble(cells[start - 7]), Double.parseDouble(cells[start + 1]), 1e-8);
                    }
                }
                try (var files = Files.list(directory)) {
                    assertEquals(run == 0 ? 0 : 2, files.filter(f -> f.getFileName().toString().startsWith("ch_")
                            && f.toString().endsWith(".ser")).count());
                }
            }
        } finally {
            for (String property : properties) {
                if (previous.get(property) == null) System.clearProperty(property);
                else System.setProperty(property, previous.get(property));
            }
        }
    }
}
