/** Comments by AI, This class prepares the experiments by building maps, query pairs, graphs and contraction hierarchies. */
package com.graduation.experiment;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.graduation.graph.*;
import com.graduation.io.DataLayout;
import com.graduation.model.*;
import com.graduation.preprocessing.SpatialDataProcessor;
import org.jgrapht.Graph;
import java.nio.file.*;
import java.util.*;
import static com.graduation.experiment.ExperimentFiles.*;

/** Prepares maps, query pairs, graphs and contraction hierarchies. Completed artifacts are validated before reuse. */
public final class PrepareExperiments {
    private enum Task { EXPERIMENT, OVERLAP_PAIRS, QUERY_GRAPH }

    /** Prevent instantiation of this class of static experiment entry points. */
    private PrepareExperiments() {}
    /** Parse the dataset and graph options and dispatch the requested preparation task. */
    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("PrepareExperiments --region REGION [--data-root PATH] [--graph ID] [--overlap-only | --graph-only]\n"
                    + "Builds " + variants().size() + " variants by default; saves 1000 pairs with seed 42.\n"
                    + "--graph-only: prepare the selected graph for coordinate queries without generating benchmark pairs.\n"
                    + "--overlap-only: create missing pairs_overlap.json from saved maps; never build graphs or maps.\n"
                    + "IDs: " + variants().stream().map(Variant::id).toList()); return;
        }
        boolean overlapOnly = Arrays.asList(args).contains("--overlap-only");
        boolean graphOnly = Arrays.asList(args).contains("--graph-only");
        if (graphOnly && overlapOnly) throw new IllegalArgumentException("Choose one preparation mode");
        String[] layoutArgs = Arrays.stream(args)
                .filter(arg -> !arg.equals("--overlap-only") && !arg.equals("--graph-only")).toArray(String[]::new);
        var options = DataLayout.arguments(layoutArgs, Set.of("region", "dataset", "data-root", "graph"));
        var layout = DataLayout.from(options);
        if (graphOnly) {
            if (!options.containsKey("graph")) throw new IllegalArgumentException("--graph-only requires --graph ID");
            prepareForQuery(layout, options.get("graph"));
        } else {
            prepare(layout, options.get("graph"), overlapOnly);
        }
    }
    /** Prepare or reuse the requested artifacts for this dataset under its preparation lock. */
    public static void prepare(DataLayout layout, String graphId) throws Exception {
        prepare(layout, graphId, false);
    }
    /** Select regular preparation or overlap-pair generation from the caller's overlap-only flag. */
    public static void prepare(DataLayout layout, String graphId, boolean overlapOnly) throws Exception {
        prepare(layout, graphId, overlapOnly ? Task.OVERLAP_PAIRS : Task.EXPERIMENT);
    }

    /** Build one selected graph and any required base without generating benchmark pairs. */
    static void prepareForQuery(DataLayout layout, String graphId) throws Exception {
        prepare(layout, graphId, Task.QUERY_GRAPH);
    }

    /** Prepare or reuse the requested artifacts for this dataset under its preparation lock. */
    private static void prepare(DataLayout layout, String graphId, Task task) throws Exception {
        Path directory = directory(layout);
        Files.createDirectories(directory);
        try (var channel = java.nio.channels.FileChannel.open(directory.resolve("preparation.lock"),
                StandardOpenOption.CREATE, StandardOpenOption.WRITE)) {
            try (var lock = channel.tryLock()) {
                if (lock == null) throw new IllegalStateException("Another preparation is already running for this dataset");
                if (task == Task.OVERLAP_PAIRS) {
                    ensureOverlappingPairs(directory);
                } else {
                    prepareLocked(layout, graphId, task);
                }
            }
        }
    }
    /** Check the spatial-input fingerprint, prepare shared maps and build only the variants selected for this task. */
    private static void prepareLocked(DataLayout layout, String graphId, Task task) throws Exception {
        List<Variant> selected = graphId == null ? variants() : List.of(variant(graphId));
        Path directory = directory(layout);
        Files.createDirectories(directory);
        // Reject source changes instead of quietly mixing datasets in one experiment suite.
        Map<String, String> inputs = new TreeMap<>();
        for (String name : List.of("spoor", "gebouwen", "water", "begroeid", "onbegroeid", "weg", "perceel", "openbaar"))
            inputs.put(name, GraphCache.sha256(layout.spatialInput().resolve(name + ".geojson")));
        Path fingerprint = directory.resolve("inputs.json");
        if (Files.exists(fingerprint)) {
            if (!JSON.readTree(fingerprint.toFile()).equals(JSON.valueToTree(inputs)))
                throw new IllegalStateException("Spatial inputs changed. Use a separate dataset folder for a new suite.");
        } else writeNew(fingerprint, inputs);
        Path maps = directory.resolve("maps");
        // Reuse the existing map suite for cone variants. A fresh dataset can build its maps directly.
        boolean coneOnly = selected.stream().allMatch(v -> cones(v) > 0);
        if (coneOnly && Files.exists(maps)) {
            if (!Files.isRegularFile(maps.resolve("hashes.json")))
                throw new IllegalStateException("Incomplete cone graph inputs: missing map hashes");
        } else ensureMaps(layout, maps);
        var hashes = JSON.readTree(maps.resolve("hashes.json").toFile());
        for (var iterator = hashes.fields(); iterator.hasNext();) {
            var field = iterator.next(); verify(maps.resolve(field.getKey()), field.getValue().asText());
        }
        if (task == Task.EXPERIMENT) {
            Path pairs = directory.resolve("pairs.json");
            if (!Files.exists(pairs)) {
                writeNew(pairs, generatePairs(maps.resolve("map_t5_normal.geojson")));
            }
            ensureOverlappingPairs(directory);
            // Existing pairs are deliberately preserved, including their original coverage label.
            readPairs(directory);
        }
        for (Variant v : selected) prepareVariant(directory, v);
        if (task == Task.QUERY_GRAPH && !Files.isRegularFile(metadata(directory, graphId))) {
            throw new IllegalStateException("Could not prepare " + graphId + ". See the hierarchy size limits reported above.");
        }
        System.out.println("Prepared experiment files: " + directory);
    }
    /** Reuse existing overlap pairs or generate them from the three verified normal-weight maps. */
    private static void ensureOverlappingPairs(Path directory) throws Exception {
        Path output = directory.resolve("pairs_overlap.json");
        if (Files.exists(output)) {
            if (!Files.isRegularFile(output))
                throw new IllegalStateException("Overlap pair output is not a regular file: " + output);
            System.out.println("Preserving existing overlap pairs: " + output.toAbsolutePath());
            return;
        }
        Path maps = directory.resolve("maps");
        Path hashesPath = maps.resolve("hashes.json");
        var hashes = Files.isRegularFile(hashesPath) ? JSON.readTree(hashesPath.toFile()) : null;
        for (String name : List.of("map_t1_normal.geojson", "map_t3_normal.geojson", "map_t5_normal.geojson")) {
            Path map = maps.resolve(name);
            if (!Files.isRegularFile(map))
                throw new IllegalStateException("Missing saved map: " + map.toAbsolutePath()
                        + ". Overlap pair creation does not regenerate maps or graphs; check the dataset path.");
            if (hashes != null) {
                if (!hashes.hasNonNull(name))
                    throw new IllegalStateException("Missing saved hash for " + map.toAbsolutePath());
                verify(map, hashes.get(name).asText());
            }
        }
        PairSet pairs = generateOverlappingPairs(directory);
        writeNew(output, pairs);
        System.out.println("Wrote overlap pairs to " + output.toAbsolutePath() + " (" + pairs.count() + " pairs)");
    }
    /** Create the five experiment maps on first use and handle missing files in an existing map suite. */
    private static void ensureMaps(DataLayout layout, Path maps) throws Exception {
        List<String> required = List.of(
                "map_t1_normal.geojson",
                "map_t3_normal.geojson",
                "map_t5_normal.geojson",
                "map_t3_equal.geojson",
                "map_t3_inverse.geojson");
        if (!Files.exists(maps)) {
            Path staging = Files.createTempDirectory(maps.getParent(), "maps-staging-");
            populateStandardMaps(layout, staging);
            Files.move(staging, maps);
            return;
        }
        boolean missingRequired = !Files.exists(maps.resolve("hashes.json"));
        if (!missingRequired) for (String name : required) {
            if (!Files.isRegularFile(maps.resolve(name))) { missingRequired = true; break; }
        }
        if (!missingRequired) return;
        System.out.println("Repairing experiment maps for tolerance baseline 1/3/5...");
        Path staging = Files.createTempDirectory(maps.getParent(), "maps-repair-");
        try {
            populateStandardMaps(layout, staging);
            for (String name : required) {
                Path source = staging.resolve(name), target = maps.resolve(name);
                if (!Files.exists(target)) Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
            }
            Map<String,String> hashes = new TreeMap<>();
            Path hashesPath = maps.resolve("hashes.json");
            if (Files.exists(hashesPath)) {
                var tree = JSON.readTree(hashesPath.toFile());
                for (var iterator = tree.fields(); iterator.hasNext();) {
                    var field = iterator.next();
                    hashes.put(field.getKey(), field.getValue().asText());
                }
            }
            for (String name : required) hashes.put(name, GraphCache.sha256(maps.resolve(name)));
            writeNew(hashesPath, hashes);
        } finally {
            try (var files = Files.list(staging)) {
                for (Path file : files.toList()) Files.deleteIfExists(file);
            }
            Files.deleteIfExists(staging);
        }
    }
    /** Generate the three normal-weight maps and the equal and inverse versions of the tolerance-3 map. */
    private static void populateStandardMaps(DataLayout layout, Path staging) throws Exception {
        SpatialDataProcessor.prepareExperimentMaps(layout, staging);
        for (int tolerance : new int[] {1,3,5})
            Files.move(staging.resolve("map_t" + tolerance + ".geojson"), staging.resolve("map_t" + tolerance + "_normal.geojson"));
        for (String mode : List.of("equal", "inverse")) {
            ObjectNode root = (ObjectNode) JSON.readTree(staging.resolve("map_t3_normal.geojson").toFile());
            root.put("experiment_weight_mode", mode);
            writeNew(staging.resolve("map_t3_" + mode + ".geojson"), root);
        }
        Map<String,String> hashes = new TreeMap<>();
        try (var files = Files.list(staging)) {
            for (Path file : files.sorted().toList()) hashes.put(file.getFileName().toString(), GraphCache.sha256(file));
        }
        writeNew(staging.resolve("hashes.json"), hashes);
    }
    /** Draw 1,000 reproducible ordered pairs from the vertices of the supplied map. */
    static PairSet generatePairs(Path map) throws Exception {
        return generateRandomPairs(mapVertices(map), 1000, 42,
                "uniform-vertices-in-normal-tolerance5-map",
                "Tolerance-5 map provides only %d unique vertices; need at least 33 to form 1000 distinct ordered pairs");
    }

    // Section 5.3: selecting from the intersection gives each tolerance the same
    // original endpoint coordinates. Grid nodes are cell centres, so the snapped
    // location can still differ by grid resolution even for the same saved pair.
    /** Intersect the three vertex sets before sampling so each tolerance starts with the same original coordinates. */
    static PairSet generateOverlappingPairs(Path directory) throws Exception {
        List<Path> maps = List.of(
                directory.resolve("maps").resolve("map_t1_normal.geojson"),
                directory.resolve("maps").resolve("map_t3_normal.geojson"),
                directory.resolve("maps").resolve("map_t5_normal.geojson"));
        Set<Vertex> overlap = new HashSet<>(mapVertices(maps.getFirst()));
        for (int i = 1; i < maps.size(); i++) overlap.retainAll(mapVertices(maps.get(i)));
        System.out.println("Shared vertices across 1m/3m/5m maps: " + overlap.size());
        List<Vertex> ordered = new ArrayList<>(overlap);
        ordered.sort(Comparator.comparingDouble((Vertex vertex) -> vertex.x)
                .thenComparingDouble(vertex -> vertex.y));
        return generateRandomPairs(ordered, 1000, 42, "overlap-vertices-t1-t3-t5",
                "The 1m/3m/5m overlap contains only %d shared vertices; need at least 33 to form 1000 distinct ordered pairs.");
    }

    /** Write a newly generated overlap pair set for the supplied experiment directory. */
    static void forceWriteOverlappingPairs(Path directory) throws Exception {
        Path output = directory.resolve("pairs_overlap.json");
        PairSet pairs = generateOverlappingPairs(directory);
        writeNew(output, pairs);
        System.out.println("Wrote overlap pairs to " + output + " (" + pairs.count() + " pairs)");
    }

    /** Collect the distinct vertex coordinates available as query endpoints in a terrain map. */
    static Set<Vertex> mapVertices(Path map) throws Exception {
        var parsed = GeoJSONParser.parseFeaturesFromGeoJSON(map.toString());
        LinkedHashSet<Vertex> vertexSet = new LinkedHashSet<>();
        for (FaceRecord face : parsed.getFaces()) {
            for (List<Vertex> ring : face.getRings()) vertexSet.addAll(ring);
        }
        return Set.copyOf(vertexSet);
    }

    /** Sample distinct ordered endpoint pairs from the candidate vertices with a reproducible seed. */
    private static PairSet generateRandomPairs(Collection<Vertex> vertices, int count, long seed, String distribution,
                                              String sizeMessage) {
        List<Vertex> ordered = new ArrayList<>(vertices);
        long maxPairs = (long) ordered.size() * Math.max(0, ordered.size() - 1);
        if (maxPairs < count)
            throw new IllegalStateException(String.format(sizeMessage, ordered.size()));

        Random random = new Random(seed);
        List<Pair> pairs = new ArrayList<>(count);
        Set<Pair> seen = new HashSet<>();
        while (pairs.size() < count) {
            Vertex a = ordered.get(random.nextInt(ordered.size()));
            Vertex b = ordered.get(random.nextInt(ordered.size()));
            if (a.equals(b)) continue;
            Pair pair = new Pair(a.x, a.y, b.x, b.y, Math.hypot(a.x - b.x, a.y - b.y));
            if (seen.add(pair)) pairs.add(pair);
        }
        return new PairSet(VERSION, count, seed, distribution, pairs);
    }
    /** Build or verify one variant and its metadata. A hierarchy first prepares its base and checks its size limits. */
    static void prepareVariant(Path directory, Variant v) throws Exception {
        Path source = map(directory, v);
        String mapHash = GraphCache.sha256(source);
        if (Files.exists(metadata(directory, v.id()))) {
            Metadata existing = readMetadata(directory, v.id());
            if (!existing.mapHash().equals(mapHash)) throw new IllegalStateException("Map changed for " + v.id());
            System.out.println("Reusing prepared " + v.id());
            if (existing.sampling() == null && !v.kind().equals("grid"))
                System.out.println("Sampling statistics unavailable in this older cache; collect them in a fresh preparation.");
            return;
        }
        Path cache = graph(directory, v.id());
        if (Files.exists(cache)) throw new IllegalStateException("Incomplete artifact without metadata: " + cache
                + ". Move it aside explicitly before resuming preparation.");
        var mapMetadata = JSON.readTree(source.toFile());
        int removed = mapMetadata.required("removed_vertices").asInt();
        double coverageMs = mapMetadata.required("coverage_computation_ms").asDouble();
        double simplificationMs = mapMetadata.required("simplification_ms").asDouble();
        Metadata result;
        if (v.kind().equals("ch")) {
            String baseId = baseId(v);
            prepareVariant(directory, variant(baseId));
            Metadata base = readMetadata(directory, baseId);
            var graph = GraphBuilder.loadGraphFromFile(graph(directory, baseId).toString());
            var options = GraphCache.hierarchyOptions();
            if (!options.force() && (graph.vertexSet().size() > options.maxVertices() || graph.edgeSet().size() > options.maxEdges())) {
                System.out.println("Skipping CH for " + v.id() + ": graph exceeds limits ("
                        + graph.vertexSet().size() + " vertices, " + graph.edgeSet().size() + " edges; limits "
                        + options.maxVertices() + " vertices, " + options.maxEdges() + " edges)."
                        + " The rest of the suite will continue without this CH artifact.");
                return;
            }
            var hierarchy = ContractionHierarchy.prepare(graph, options);
            if (!hierarchy.usesContractionHierarchy()) {
                System.out.println("Skipping CH for " + v.id() + ": size limit or fallback logic disabled CH construction."
                        + " The rest of the suite will continue without this CH artifact.");
                return;
            }
            // The precomputation comparison in section 5.5 uses the build time already
            // captured by prepare(). Serializing and hashing the hierarchy happen afterward.
            hierarchy.saveToFile(cache.toString());
            var metrics = hierarchy.buildMetrics();
            result = new Metadata(VERSION, v, mapHash, GraphCache.sha256(cache), baseId, base.graphHash(),
                    graph.vertexSet().size(), metrics.contractedEdges(), base.sampledVertices(), base.addedVertices(),
                    removed, metrics.shortcutEdges(), metrics.hierarchyBuildTimeMs(), base.buildMs(), coverageMs, simplificationMs).withSampling(base.sampling());
        } else {
            System.out.println("Building " + v.id());
            long started = System.nanoTime();
            var options = v.kind().equals("grid") ? null
                    : new GraphBuilder.AdaptiveOptions(0.25, v.maxSpacing(), v.minSpacing(), 200, 16, 96, false);
            if (options != null) options.collectSamplingStatistics = true;
            Graph<Vertex, RegionEdge> graph = switch (v.kind()) {
                case "faces" -> GraphBuilder.buildGraphFromGeoJSON(source.toString(), options);
                case "tri" -> GraphBuilder.buildTriangulationGraphFromGeoJSON(source.toString(), options);
                case "tri_cone32", "tri_cone64" -> GraphBuilder.buildConeTriangulationGraphFromGeoJSON(source.toString(), options, cones(v));
                case "grid" -> ExperimentGridGraph.build(source, v.grid());
                default -> throw new IllegalArgumentException(v.kind());
            };
            double buildMs = (System.nanoTime() - started) / 1e6;
            ShortestPathExperiment.validateGraph(graph);
            Set<Vertex> originals = new HashSet<>();
            for (var face : GeoJSONParser.parseFeaturesFromGeoJSON(source.toString()).getFaces())
                for (var ring : face.getRings()) originals.addAll(ring);
            long added = graph.vertexSet().stream().filter(vertex -> !originals.contains(vertex)).count();
            Long sampled = v.kind().equals("grid") ? null : graph.vertexSet().stream().filter(vertex -> !vertex.original).count();
            GraphBuilder.saveGraphToFile(graph, cache.toString());
            result = new Metadata(VERSION, v, mapHash, GraphCache.sha256(cache), null, null,
                    graph.vertexSet().size(), graph.edgeSet().size(), sampled, added, removed, null,
                    buildMs, 0, coverageMs, simplificationMs).withSampling(options == null ? null : options.samplingStatistics);
        }
        writeNew(metadata(directory, v.id()), result);
    }
}
