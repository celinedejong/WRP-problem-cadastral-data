/** Comments by AI, This class manages the caching of routing graphs for efficient reuse in experiments. */
package com.graduation.graph;

import com.graduation.io.DataLayout;
import com.graduation.model.*;
import org.jgrapht.Graph;
import java.io.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import com.fasterxml.jackson.databind.ObjectMapper;

/** One cache contract shared by routing and experiments. Stores full geometry, never simplified chains. */
public final class GraphCache {
    public static final String VERSION = "full_geometry_terrain_v2";
    public enum Kind {
        TRIANGULATED("triangulated"), NON_TRIANGULATED("non-triangulated");
        public final String label;
        /** Associate a graph representation with its filename and command-line label. */
        Kind(String label) { this.label = label; }
        /** Resolve a representation label to its cache kind. */
        public static Kind parse(String text) {
            for (Kind kind : values()) if (kind.label.equals(text)) return kind;
            throw new IllegalArgumentException("graph-type must be triangulated, non-triangulated, or both");
        }
        /** Expand a graph-type option into the representation or representations to prepare. */
        public static List<Kind> selection(String text) {
            return text.equals("both") ? List.of(values()) : List.of(parse(text));
        }
    }
    public record Specification(DataLayout layout, Path map, double tolerance, double step, Kind kind,
                                String mapHash, Path graphPath, String stem) { }
    public record LoadedGraph(Graph<Vertex, RegionEdge> graph, boolean cacheHit, double setupMs,
                              Double computationMs) { }
    public record LoadedHierarchy(ContractionHierarchy.PreparedHierarchy hierarchy, boolean cacheHit,
                                  double setupMs, Path path, Double computationMs) { }

    /** A recoverable experiment limit, distinct from corrupt data or query failures. */
    public static final class HierarchySizeLimitException extends IllegalStateException {
        /** Report that hierarchy construction was skipped because the configured graph-size limit was exceeded. */
        public HierarchySizeLimitException(String message) { super(message); }
    }

    /** Prevent instantiation of this class of static operations. */
    private GraphCache() { }
    /** Identify the cached graph using its dataset, source map and graph-construction parameters. */
    public static Specification specification(DataLayout layout, Path map, double tolerance, double step, Kind kind) throws Exception {
        if (!Double.isFinite(step) || step < 200) throw new IllegalArgumentException("sample-step must be >= 200 m with the current sampling floor");
        DataLayout.checkMap(map, tolerance);
        String hash = sha256(map);
        String stem = "steiner_" + kind.label + "_tolerance" + DataLayout.number(tolerance) + "m_step"
                + DataLayout.number(step) + "m_" + VERSION + "_" + hash;
        return new Specification(layout, map, tolerance, step, kind, hash,
                layout.regionDirectory().resolve("graph_" + stem + ".ser"), stem);
    }
    /** Reuse a matching graph cache or build and save the requested representation. */
    public static LoadedGraph graph(Specification spec) throws IOException, ClassNotFoundException {
        long started = System.nanoTime();
        if (Files.exists(spec.graphPath())) {
            try {
                var graph = GraphBuilder.loadGraphFromFile(spec.graphPath().toString());
                System.out.println("Loaded cached " + spec.kind().label + " graph: " + spec.graphPath());
                Double computationMs = readComputationTime(spec.graphPath());
                return new LoadedGraph(graph, true, elapsed(started), computationMs);
            } catch (IOException | ClassNotFoundException | RuntimeException ex) {
                System.out.println("Rebuilding unreadable graph cache: " + ex.getMessage());
            }
        }
        var options = new GraphBuilder.AdaptiveOptions(0.25, spec.step(), 100, 200, 16, 96, false);
        long buildStart = System.nanoTime();
        var graph = spec.kind() == Kind.TRIANGULATED
                ? GraphBuilder.buildTriangulationGraphFromGeoJSON(spec.map().toString(), options)
                : GraphBuilder.buildGraphFromGeoJSON(spec.map().toString(), options);
        double computationMs = elapsed(buildStart);
        GraphBuilder.saveGraphToFile(graph, spec.graphPath().toString());
        saveComputationTime(spec.graphPath(), computationMs);
        return new LoadedGraph(graph, false, elapsed(started), computationMs);
    }
    /** Resolve worker count, size limits and other CH preparation options for the runner. */
    public static ContractionHierarchy.Options hierarchyOptions() {
        var defaults = ContractionHierarchy.Options.defaults();
        return new ContractionHierarchy.Options(Integer.getInteger("wrp.ch.threads", 4), defaults.maxVertices(),
                defaults.maxEdges(), defaults.force(), defaults.progressIntervalMs(), defaults.seed());
    }
    /** Locate the hierarchy cache associated with this base graph and preparation configuration. */
    public static Path hierarchyPath(Specification spec, ContractionHierarchy.Options options) {
        return spec.layout().regionDirectory().resolve("ch_" + spec.stem() + "_cachev2_workers"
                + options.parallelism() + "_seed" + options.seed() + ".ser");
    }
    /** Load a matching hierarchy or prepare one, applying the caller's requirement for a real CH. */
    public static LoadedHierarchy hierarchy(Specification spec, Graph<Vertex, RegionEdge> graph,
                                            ContractionHierarchy.Options options, boolean requireCh) throws Exception {
        long started = System.nanoTime();
        Path cache = hierarchyPath(spec, options);
        if (Files.exists(cache)) {
            try {
                var hierarchy = ContractionHierarchy.loadFromFile(cache.toString(), graph);
                System.out.println("Loaded cached " + spec.kind().label + " contraction hierarchy: " + cache);
                Double computationMs = readComputationTime(cache);
                return new LoadedHierarchy(hierarchy, true, elapsed(started), cache, computationMs);
            } catch (IOException | ClassNotFoundException ex) {
                System.out.println("Rebuilding incompatible CH cache: " + ex.getMessage());
            }
        }
        if (requireCh && !options.force() && (graph.vertexSet().size() > options.maxVertices()
                || graph.edgeSet().size() > options.maxEdges()))
            throw new HierarchySizeLimitException("Graph exceeds CH limits (" + graph.vertexSet().size() + " vertices, "
                    + graph.edgeSet().size() + " edges; limits " + options.maxVertices() + " vertices, " + options.maxEdges()
                    + " edges); increase wrp.ch.maxVertices/maxEdges or explicitly set wrp.ch.force=true");
        var hierarchy = ContractionHierarchy.prepare(graph, options);
        Double computationMs = hierarchy.usesContractionHierarchy() ? hierarchy.buildMetrics().hierarchyBuildTimeMs() : null;
        if (hierarchy.usesContractionHierarchy()) {
            hierarchy.saveToFile(cache.toString());
            saveComputationTime(cache, computationMs);
        }
        return new LoadedHierarchy(hierarchy, false, elapsed(started), cache, computationMs);
    }

    /** Historical build duration is independent of loading time. Missing old metadata means unknown, not zero. */
    public static Double readComputationTime(Path cache) {
        Path metadata = cache.resolveSibling(cache.getFileName() + ".timing.json");
        if (!Files.isRegularFile(metadata)) return null;
        try {
            var root = new ObjectMapper().readTree(metadata.toFile());
            double value = root.path("computation_ms").asDouble(Double.NaN);
            if (!Double.isFinite(value) || value < 0 || !root.path("cache_sha256").asText().equals(sha256(cache))) return null;
            return value;
        } catch (Exception ex) {
            System.out.println("Build timing unavailable for " + cache.getFileName() + ": " + ex.getMessage());
            return null; // Never rebuild an expensive valid cache just to recover timing metadata.
        }
    }
    /** Store the construction time alongside the cached artifact for subsequent measurements. */
    private static void saveComputationTime(Path cache, double computationMs) {
        Path temporary = null;
        try {
            var metadata = Map.of("computation_ms", computationMs, "cache_sha256", sha256(cache));
            Path destination = cache.resolveSibling(cache.getFileName() + ".timing.json");
            temporary = Files.createTempFile(cache.getParent(), "cache-timing-", ".tmp");
            new ObjectMapper().writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), metadata);
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ex) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception ex) {
            System.out.println("Could not save build timing (graph cache is saved): " + ex.getMessage());
        } finally {
            if (temporary != null) try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
        }
    }
    /** Stream a file through SHA-256 to fingerprint its contents. */
    public static String sha256(Path file) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (InputStream stream = Files.newInputStream(file)) {
            byte[] buffer = new byte[65536]; int size;
            while ((size = stream.read(buffer)) >= 0) digest.update(buffer, 0, size);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    /** Convert elapsed monotonic time to milliseconds. */
    private static double elapsed(long start) { return (System.nanoTime() - start) / 1e6; }
}
