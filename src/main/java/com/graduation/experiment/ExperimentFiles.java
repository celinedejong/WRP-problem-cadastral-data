/** Comments by AI, This class provides utility methods for managing experiment files and data. */

package com.graduation.experiment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.graduation.graph.GraphCache;
import com.graduation.io.DataLayout;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

final class ExperimentFiles {
    static final ObjectMapper JSON = new ObjectMapper();
    static final String VERSION = "experiment_terrain_v2";
    // Alias preserves existing grid metadata (step=0, absent minSpacing=0).
    // Steiner IDs include both parameters, so old Steiner artifacts are never reused.
    record Variant(String id, String kind, int tolerance,
                   @com.fasterxml.jackson.annotation.JsonAlias("step") int maxSpacing,
                   int minSpacing, String weights, int grid) {}
    record Metadata(String version, Variant variant, String mapHash, String graphHash, String baseId,
                    String baseHash, int vertices, int edges, Long sampledVertices, long addedVertices,
                    int removedVertices, Integer shortcuts, double buildMs, double baseBuildMs,
                    double coverageMs, double simplificationMs, Map<String, Double> sampling) {
        /** Construct a graph metadata record without optional sampling statistics. */
        Metadata(String version, Variant variant, String mapHash, String graphHash, String baseId,
                 String baseHash, int vertices, int edges, Long sampledVertices, long addedVertices,
                 int removedVertices, Integer shortcuts, double buildMs, double baseBuildMs,
                 double coverageMs, double simplificationMs) {
            this(version, variant, mapHash, graphHash, baseId, baseHash, vertices, edges, sampledVertices,
                    addedVertices, removedVertices, shortcuts, buildMs, baseBuildMs, coverageMs, simplificationMs, null);
        }
        /** Return the same graph metadata with the supplied sampling statistics attached. */
        Metadata withSampling(Map<String, Double> statistics) {
            return new Metadata(version, variant, mapHash, graphHash, baseId, baseHash, vertices, edges,
                    sampledVertices, addedVertices, removedVertices, shortcuts, buildMs, baseBuildMs,
                    coverageMs, simplificationMs, statistics);
        }
    }
    record Pair(double sourceX, double sourceY, double destinationX, double destinationY, double euclideanM) {}
    record PairSet(String version, int count, long seed, String distribution, List<Pair> pairs) {}
    /** Enumerate the graph IDs and build parameters used in the experiment. */
    static List<Variant> variants() {
        List<Variant> result = new ArrayList<>();
        for (int[] setting : new int[][] {{3,1000,100}, {3,400,50}, {3,200,25}, {1,400,50}, {5,400,50}})
            add(result, setting[0], setting[1], setting[2], "normal");
        add(result, 3, 400, 50, "equal"); add(result, 3, 400, 50, "inverse");
        for (int grid : new int[] {5,10}) result.add(new Variant("grid_" + grid + "m", "grid", 3, 0, 0, "normal", grid));
        for (int cones : new int[] {32,64}) {
            result.add(new Variant(graphId("tri_cone" + cones, 3, 200, 25, "normal"), "tri_cone" + cones, 3, 200, 25, "normal", 0));
            result.add(new Variant(graphId("ch_cone" + cones, 3, 200, 25, "normal"), "ch", 3, 200, 25, "normal", 0));
        }
        return List.copyOf(result);
    }
    /** Read the number of angular sectors from a cone variant ID, or return zero for an ordinary graph. */
    static int cones(Variant v) {
        return v.id().startsWith("tri_cone32_") || v.id().startsWith("ch_cone32_") ? 32
                : v.id().startsWith("tri_cone64_") || v.id().startsWith("ch_cone64_") ? 64 : 0;
    }
    /** Identify the non-grid variants measured by the dataset runner. Cone bases support preparation and their hierarchies supply the measurements. */
    static boolean queried(Variant v) { return !v.kind().equals("grid") && !v.kind().startsWith("tri_cone"); }
    /** Return the triangulated graph ID required to build or load this contraction hierarchy. */
    static String baseId(Variant v) {
        return graphId(cones(v) == 0 ? "tri" : "tri_cone" + cones(v), v.tolerance(), v.maxSpacing(), v.minSpacing(), v.weights());
    }
    /** Encode representation, tolerance, boundary spacing and weighting scheme in a graph ID. */
    static String graphId(String kind, int tolerance, int maxSpacing, int minSpacing, String weights) {
        return kind + "_t" + tolerance + "_max" + maxSpacing + "_min" + minSpacing + "_" + weights;
    }
    /** Register the face, triangulated and hierarchy variants for one parameter combination. */
    private static void add(List<Variant> out, int tolerance, int maxSpacing, int minSpacing, String weights) {
        for (String kind : List.of("faces", "tri", "ch")) out.add(new Variant(
                graphId(kind, tolerance, maxSpacing, minSpacing, weights), kind, tolerance, maxSpacing, minSpacing, weights, 0));
    }
    /** Look up a configured graph by ID and reject unknown IDs before resolving any file paths. */
    static Variant variant(String id) {
        return variants().stream().filter(v -> v.id().equals(id)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Unknown graph: " + id));
    }
    /** Locate the versioned experiment directory inside this region. */
    static Path directory(DataLayout layout) { return layout.regionDirectory().resolve("experiments").resolve(VERSION); }
    /** Locate the serialized graph or hierarchy for a configured ID. */
    static Path graph(Path directory, String id) { variant(id); return directory.resolve("graphs").resolve(id + ".ser"); }
    /** Locate the JSON build record for a configured graph ID. */
    static Path metadata(Path directory, String id) { variant(id); return directory.resolve("graphs").resolve(id + ".json"); }
    /** Select the prepared terrain map for the variant's simplification tolerance and weighting scheme. */
    static Path map(Path directory, Variant v) { return directory.resolve("maps").resolve("map_t" + v.tolerance() + "_" + v.weights() + ".geojson"); }
    // A hierarchy references its base by hash. Verify both artifacts before using the saved ranks.
    /** Read the build record and verify the variant, graph checksum and any referenced base graph. */
    static Metadata readMetadata(Path directory, String id) throws Exception {
        Path path = metadata(directory, id);
        if (!Files.isRegularFile(path)) throw new IOException("Not prepared: " + id + ". Run PrepareExperiments first.");
        Metadata metadata = JSON.readValue(path.toFile(), Metadata.class);
        if (!VERSION.equals(metadata.version()) || !variant(id).equals(metadata.variant()))
            throw new IOException("Incompatible metadata for " + id);
        verify(graph(directory, id), metadata.graphHash());
        if (metadata.baseId() != null) verify(graph(directory, metadata.baseId()), metadata.baseHash());
        return metadata;
    }
    /** Check that a prepared file exists and matches the recorded SHA-256 digest. */
    static void verify(Path path, String hash) throws Exception {
        if (!Files.isRegularFile(path) || !GraphCache.sha256(path).equals(hash))
            throw new IOException("Missing or changed prepared file: " + path + ". No rebuilding was attempted.");
    }
    /** Write JSON to a temporary file and publish it under the requested name. */
    static void writeNew(Path path, Object data) throws Exception {
        Files.createDirectories(path.getParent());
        Path temporary = Files.createTempFile(path.getParent(), "prepared-", ".tmp");
        try { JSON.writerWithDefaultPrettyPrinter().writeValue(temporary.toFile(), data); Files.move(temporary, path); }
        finally { Files.deleteIfExists(temporary); }
    }
    /** Load the saved source-destination pairs for the single-graph benchmark. */
    static PairSet readPairs(Path directory) throws Exception {
        return readPairsFile(directory.resolve("pairs.json"));
    }
    /** Load the saved pairs drawn from vertices shared by all three simplified maps. */
    static PairSet readOverlappingPairs(Path directory) throws Exception {
        Path path = directory.resolve("pairs_overlap.json");
        if (!Files.isRegularFile(path))
            throw new IOException("Missing overlap pairs: " + path.toAbsolutePath()
                    + ". Run PrepareExperiments with --overlap-only for this region first.");
        PairSet set = readPairsFile(path);
        if (!"overlap-vertices-t1-t3-t5".equals(set.distribution()))
            throw new IOException("Unexpected overlap pair distribution in " + path.toAbsolutePath());
        return set;
    }
    /** Deserialize a pair set and check its version, size and contents before measurement. */
    private static PairSet readPairsFile(Path path) throws Exception {
        PairSet set = JSON.readValue(path.toFile(), PairSet.class);
        if (!VERSION.equals(set.version()) || set.count() != 1000 || set.seed() != 42 || set.pairs().size() != set.count())
            throw new IOException("Incompatible saved pairs");
        if (new HashSet<>(set.pairs()).size() != set.count()) throw new IOException("Duplicate saved pairs");
        for (Pair p : set.pairs()) {
            double distance = Math.hypot(p.sourceX() - p.destinationX(), p.sourceY() - p.destinationY());
            if (!Double.isFinite(distance) || distance == 0 || Double.compare(distance, p.euclideanM()) != 0)
                throw new IOException("Invalid saved pair");
        }
        return set;
    }
}
