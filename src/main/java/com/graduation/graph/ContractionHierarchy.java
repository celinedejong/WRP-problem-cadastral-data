/** Comments by AI, This class represents a contraction hierarchy for efficient shortest path queries. */
package com.graduation.graph;

import com.graduation.model.PathResult;
import com.graduation.model.RegionEdge;
import com.graduation.model.Vertex;
import com.graduation.util.GeoJsonExporter;
import org.jgrapht.Graph;
import org.jgrapht.GraphPath;
import org.jgrapht.alg.shortestpath.BidirectionalDijkstraShortestPath;
import org.jgrapht.alg.shortestpath.ContractionHierarchyBidirectionalDijkstra;
import org.jgrapht.alg.shortestpath.ContractionHierarchyPrecomputation;
import java.io.IOException;
import java.io.Serializable;
import java.lang.reflect.Field;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/** Prepare once, then query many times. The input graph and weights must remain unchanged. */
public final class ContractionHierarchy {
    /** Prevent instantiation of this class of static operations. */
    private ContractionHierarchy() { }

    /** Original edges are input edges; shortcutEdges and contractedEdges count directed CH arcs. */
    public record HierarchyMetrics(int originalEdges, int shortcutEdges, int contractedEdges,
                                   double hierarchyBuildTimeMs, double queryTimeMs) { }
    public record SearchResult(PathResult pathResult, HierarchyMetrics metrics) { }

    public record Options(int parallelism, int maxVertices, int maxEdges, boolean force,
                          long progressIntervalMs, long seed) {
        /** Validate worker count, graph size limits and progress interval for hierarchy construction. */
        public Options {
            if (parallelism < 1 || maxVertices < 0 || maxEdges < 0 || progressIntervalMs < 0) {
                throw new IllegalArgumentException("Invalid CH options");
            }
        }

        /** Read hierarchy settings from system properties with the experiment's default limits and seed. */
        public static Options defaults() {
            int workers = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() - 1));
            return new Options(Integer.getInteger("wrp.ch.threads", workers),
                    Integer.getInteger("wrp.ch.maxVertices", 300_000),
                    Integer.getInteger("wrp.ch.maxEdges", 280_000),
                    Boolean.getBoolean("wrp.ch.force"),
                    Long.getLong("wrp.ch.progressIntervalMs", 120_000L),
                    Long.getLong("wrp.ch.seed", 42L));
        }
    }

    /** Build a hierarchy for the weighted graph, or select the exact fallback when the size limits apply. */
    public static PreparedHierarchy prepare(Graph<Vertex, RegionEdge> graph) {
        return prepare(graph, Options.defaults());
    }

    /** Build a hierarchy for the weighted graph, or select the exact fallback when the size limits apply. */
    public static PreparedHierarchy prepare(Graph<Vertex, RegionEdge> graph, Options options) {
        Objects.requireNonNull(graph, "graph");
        Objects.requireNonNull(options, "options");
        long started = System.nanoTime();
        for (RegionEdge edge : graph.edgeSet()) {
            double weight = graph.getEdgeWeight(edge);
            if (!Double.isFinite(weight) || weight < 0) {
                throw new IllegalArgumentException("CH requires finite, nonnegative edge weights");
            }
        }
        if (!options.force() && (graph.vertexSet().size() > options.maxVertices()
                || graph.edgeSet().size() > options.maxEdges())) {
            System.out.println("CH size limit exceeded; using exact bidirectional Dijkstra.");
            return new PreparedHierarchy(graph, null, 0, elapsedMs(started));
        }
        int workers = Math.min(options.parallelism(), Math.max(1, graph.vertexSet().size()));
        ThreadPoolExecutor executor = (ThreadPoolExecutor) Executors.newFixedThreadPool(workers);
        AtomicInteger randomSequence = new AtomicInteger();
        Supplier<Random> randomSupplier =
                () -> new Random(options.seed() + randomSequence.getAndIncrement());
        try {
            System.out.printf("Building CH: %,d vertices, %,d edges, %d workers%n",
                    graph.vertexSet().size(), graph.edgeSet().size(), workers);
            ContractionHierarchyPrecomputation<Vertex, RegionEdge> precomputation =
                    new ContractionHierarchyPrecomputation<>(graph, randomSupplier, executor);
            try (ProgressLogger ignored = ProgressLogger.start(precomputation,
                    graph.vertexSet().size(), options.progressIntervalMs())) {
                var hierarchy = precomputation.computeContractionHierarchy();
                int shortcuts = countShortcuts(hierarchy);
                double buildMs = elapsedMs(started);
                System.out.printf("CH ready in %.2f ms; %,d directed arcs, %,d shortcut arcs%n",
                        buildMs, hierarchy.getContractionGraph().edgeSet().size(), shortcuts);
                return new PreparedHierarchy(graph, hierarchy, shortcuts, buildMs);
            }
        } finally {
            executor.shutdownNow();
        }
    }

    /** Read a saved hierarchy and bind its arcs to the supplied base graph. */
    public static PreparedHierarchy loadFromFile(String filePath, Graph<Vertex, RegionEdge> graph)
            throws IOException, ClassNotFoundException {
        return PreparedHierarchy.loadFromFile(filePath, graph);
    }

    public static final class PreparedHierarchy {
        private final Graph<Vertex, RegionEdge> graph;
        private final ContractionHierarchyPrecomputation.ContractionHierarchy<Vertex, RegionEdge> hierarchy;
        private final HierarchyMetrics buildMetrics;

        /** Store the base graph, optional hierarchy and construction metrics used by subsequent queries. */
        PreparedHierarchy(Graph<Vertex, RegionEdge> graph,
                ContractionHierarchyPrecomputation.ContractionHierarchy<Vertex, RegionEdge> hierarchy,
                int shortcuts, double buildMs) {
            this.graph = graph;
            this.hierarchy = hierarchy;
            this.buildMetrics = new HierarchyMetrics(graph.edgeSet().size(), shortcuts,
                    hierarchy == null ? graph.edgeSet().size() : hierarchy.getContractionGraph().edgeSet().size(),
                    buildMs, 0);
        }

        /** Report whether queries use a prepared hierarchy or the fallback search. */
        public boolean usesContractionHierarchy() { return hierarchy != null; }
        /** Return the construction time and graph and shortcut counts captured during preparation. */
        public HierarchyMetrics buildMetrics() { return buildMetrics; }

        /** Does not rebuild. Build time in the result is metadata, not time spent on this query. */
        public SearchResult findShortestPath(Vertex start, Vertex end) {
            long started = System.nanoTime();
            PathResult result = noPath();
            if (start != null && end != null && graph.containsVertex(start) && graph.containsVertex(end)) {
                GraphPath<Vertex, RegionEdge> path = hierarchy == null
                        ? new BidirectionalDijkstraShortestPath<>(graph).getPath(start, end)
                        : new ContractionHierarchyBidirectionalDijkstra<>(hierarchy).getPath(start, end);
                if (path != null) result = new PathResult(path.getVertexList(), path.getWeight());
            }
            return new SearchResult(result, new HierarchyMetrics(buildMetrics.originalEdges(),
                    buildMetrics.shortcutEdges(), buildMetrics.contractedEdges(),
                    buildMetrics.hierarchyBuildTimeMs(), elapsedMs(started)));
        }

        /** Serialize the contraction ranks and shortcuts for later queries against the same base graph. */
        public void saveToFile(String filePath) throws IOException {
            HierarchyPersistence.save(filePath, hierarchy);
        }

        /** Read a saved hierarchy and bind its arcs to the supplied base graph. */
        public static PreparedHierarchy loadFromFile(String filePath, Graph<Vertex, RegionEdge> graph)
                throws IOException, ClassNotFoundException {
            return HierarchyPersistence.load(filePath, graph);
        }

        /** Optional; exporting can consume substantial memory. */
        public void exportGeoJson(String filePath) throws IOException {
            if (hierarchy == null) throw new IllegalStateException("No CH was built (size limit exceeded)");
            GeoJsonExporter.exportContractionHierarchyGraphToGeoJSON(hierarchy, filePath);
        }
    }

    // Java serialization uses these nested class names. Keep the data types here for existing .ser files.
    static final class HierarchySnapshot implements Serializable {
        // Version 1 discarded nested shortcuts and cannot be recovered without rebuilding.
        private static final long serialVersionUID = 2L;

        final List<SerializedVertex> vertices;
        final List<SerializedEdge> edges;
        final List<OriginalEdge> originalEdges;
        final boolean directed;
        final int shortcutCount;

        /** Store the vertex, arc and original-edge records needed to reconstruct a hierarchy. */
        HierarchySnapshot(List<SerializedVertex> vertices, List<SerializedEdge> edges,
                          List<OriginalEdge> originalEdges, boolean directed, int shortcutCount) {
            this.vertices = vertices;
            this.edges = edges;
            this.originalEdges = originalEdges;
            this.directed = directed;
            this.shortcutCount = shortcutCount;
        }

    }

    record SerializedVertex(int vertexId, double x, double y, boolean original, int contractionLevel)
            implements Serializable { }

    record SerializedEdge(int sourceVertexId, int targetVertexId, double weight,
                                 int originalEdgeId, boolean upward,
                                 int originalEdges, int leftBypassId, int rightBypassId)
            implements Serializable { }

    record OriginalEdge(int source, int target, double weight, String regionId)
            implements Serializable { }

    /** Create the empty path and cost sentinel returned for an unavailable route. */
    private static PathResult noPath() { return new PathResult(Collections.emptyList(), Double.MAX_VALUE); }
    /** Convert elapsed time from a nanoTime start value to milliseconds. */
    private static double elapsedMs(long started) { return (System.nanoTime() - started) / 1_000_000.0; }

    /** Count directed contraction arcs that store a pair of bypassed edges. */
    static int countShortcuts(
            ContractionHierarchyPrecomputation.ContractionHierarchy<Vertex, RegionEdge> hierarchy) {
        // JGraphT 1.5.3 has no public shortcut accessor. Resolve the field once, not per arc.
        try {
            Field field = ContractionHierarchyPrecomputation.ContractionEdge.class.getDeclaredField("bypassedEdges");
            field.setAccessible(true);
            int count = 0;
            for (var edge : hierarchy.getContractionGraph().edgeSet()) if (field.get(edge) != null) count++;
            return count;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("Unsupported JGraphT shortcut representation", ex);
        }
    }

    private static final class ProgressLogger implements AutoCloseable {
        private final ScheduledExecutorService scheduler;
        /** Retain the scheduler that reports progress during a hierarchy build. */
        private ProgressLogger(ScheduledExecutorService scheduler) { this.scheduler = scheduler; }

        /** Schedule progress messages when enabled and supported by the installed JGraphT implementation. */
        static ProgressLogger start(ContractionHierarchyPrecomputation<?, ?> precomputation,
                                    int total, long intervalMs) {
            if (intervalMs == 0 || total == 0) return new ProgressLogger(null);
            try {
                Field field = ContractionHierarchyPrecomputation.class.getDeclaredField("contractionLevelCounter");
                field.setAccessible(true);
                AtomicInteger counter = (AtomicInteger) field.get(precomputation);
                ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread thread = new Thread(r, "wrp-ch-progress");
                    thread.setDaemon(true);
                    return thread;
                });
                long started = System.nanoTime();
                // Only read the atomic counter; the graph is being mutated on another thread.
                scheduler.scheduleAtFixedRate(() -> System.out.printf(
                        "CH progress: %,d/%,d contracted; %.1f s elapsed (initial priority work may take time)%n",
                        counter.get(), total, elapsedMs(started) / 1000), intervalMs, intervalMs, TimeUnit.MILLISECONDS);
                return new ProgressLogger(scheduler);
            } catch (ReflectiveOperationException | RuntimeException ex) {
                System.out.println("CH progress unavailable: " + ex.getMessage());
                return new ProgressLogger(null);
            }
        }

        /** Stop the progress scheduler after hierarchy preparation finishes. */
        @Override public void close() { if (scheduler != null) scheduler.shutdownNow(); }
    }
}
