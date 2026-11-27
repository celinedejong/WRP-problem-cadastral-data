/** Comments by AI, This class runs a shortest path experiment, measuring the performance of different algorithms on a given graph. */
package com.graduation.experiment;

import com.graduation.graph.ContractionHierarchy;
import com.graduation.graph.GraphCache;
import com.graduation.io.DataLayout;
import com.graduation.model.PathResult;
import com.graduation.model.RegionEdge;
import com.graduation.model.Vertex;
import org.jgrapht.Graph;
import org.jgrapht.alg.connectivity.ConnectivityInspector;
import org.jgrapht.alg.connectivity.KosarajuStrongConnectivityInspector;
import org.jgrapht.alg.shortestpath.BidirectionalDijkstraShortestPath;
import org.jgrapht.alg.shortestpath.DijkstraShortestPath;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Reproducible query benchmark; graph building, CH preparation and I/O are outside query timing. */
public final class ShortestPathExperiment {
    private static final Comparator<Vertex> VERTEX_ORDER =
            Comparator.comparingDouble((Vertex v) -> v.x).thenComparingDouble(v -> v.y);
    private static volatile double warmupSink;

    /** Prevent instantiation of this class of static experiment entry points. */
    private ShortestPathExperiment() { }

    public record Settings(DataLayout layout, Path map5, Path map2, Path output, int pairs,
                           int repeats, int warmup, long seed, double sampleStep,
                           String baseline, Path pairsFile, String pairScope) {
        /** Validate benchmark sizes, spacing and options before running the experiment. */
        public Settings {
            if (pairs < 1 || repeats < 1 || warmup < 0 || !Double.isFinite(sampleStep) || sampleStep < 200)
                throw new IllegalArgumentException("pairs/repeats must be positive, warmup nonnegative, sample-step >= 200 m");
            if (!Set.of("dijkstra", "bidirectional").contains(baseline))
                throw new IllegalArgumentException("baseline must be dijkstra or bidirectional");
            if (!Set.of("all", "largest-component").contains(pairScope))
                throw new IllegalArgumentException("pair-scope must be all or largest-component");
            if (!output.getFileName().toString().endsWith(".csv"))
                throw new IllegalArgumentException("output must be a new .csv file inside the region");
        }
        /** Return the selected dataset name from the region layout. */
        public String dataset() { return layout.region(); }
        /** Locate the saved graph artifacts used by this benchmark. */
        public Path cacheDir() { return layout.regionDirectory(); }

        /** Translate command-line options into dataset paths and measurement settings. */
        public static Settings parse(String[] args) throws IOException {
            var values = new HashMap<>(DataLayout.arguments(args, Set.of("region", "dataset", "data-root", "map5", "map2",
                    "output", "pairs", "repeats", "warmup", "seed", "sample-step", "baseline", "pairs-file", "pair-scope")));
            if (!values.containsKey("region") && !values.containsKey("dataset"))
                values.put("region", "test2");
            DataLayout layout = DataLayout.from(values);
            Path output = layout.results("eight_graphs", values.get("output"));
            if (!values.containsKey("output")) output = output.resolveSibling(output.getFileName() + ".csv");
            return new Settings(layout, selectMap(layout, values.get("map5"), 5), selectMap(layout, values.get("map2"), 2), output,
                    Integer.parseInt(values.getOrDefault("pairs", "1000")), Integer.parseInt(values.getOrDefault("repeats", "5")),
                    Integer.parseInt(values.getOrDefault("warmup", "200")), Long.parseLong(values.getOrDefault("seed", "42")),
                    Double.parseDouble(values.getOrDefault("sample-step", "1000")), values.getOrDefault("baseline", "dijkstra"),
                    values.containsKey("pairs-file") ? layout.withinRegion(values.get("pairs-file")) : null,
                    values.getOrDefault("pair-scope", "largest-component"));
        }
        /** Resolve an explicit map filename or choose a validated map for the requested tolerance. */
        private static Path selectMap(DataLayout layout, String explicit, int tolerance) throws IOException {
            if (explicit != null && !explicit.endsWith(".geojson")) explicit += ".geojson";
            String requested = "map_test2_tolerance" + tolerance + "m.geojson";
            if (explicit == null && Files.isRegularFile(layout.regionDirectory().resolve(requested))) explicit = requested;
            return layout.selectMap(explicit, tolerance);
        }
    }
    /** Run the configurable shortest-path benchmark using the supplied command-line settings. */
    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("""
                    ShortestPathExperiment: both Steiner graph types, with/without CH, at tolerances 5 and 2.
                      --region REGION              Default: test2 
                      --data-root PATH             Optional explicit Data folder
                      --map5 FILENAME --map2 FILENAME   Optional tolerance-specific maps in the region
                      --pairs 1000 --repeats 5 --warmup 200 --seed 42 --sample-step 1000
                      --baseline dijkstra|bidirectional --pair-scope largest-component|all
                      --output results/NAME.csv    Optional new CSV file within the region
                      --pairs-file results/OLD.csv Replay exact coordinates shared by all four base graphs
                    One CSV contains all eight configurations; caches are shared with the route runner.
                    """);
            return;
        }
        execute(Settings.parse(args));
    }

    // Vertex.equals rounds coordinates; the cross-map intersection must use exact coordinates instead.
    record Coordinate(double x, double y) {
        /** Copy a graph vertex's coordinates into the saved-pair representation. */
        static Coordinate of(Vertex vertex) { return new Coordinate(vertex.x, vertex.y); }
        /** Construct a vertex from the stored endpoint coordinates. */
        Vertex vertex() { return new Vertex(x, y); }
    }
    record Configuration(String name, Double computationMs, List<Route> routes, List<Double> searchMs) { }

    /** Prepare the configurations, choose or replay query pairs, and write the measured results. */
    public static void execute(Settings settings) throws Exception {
        Path output = settings.output().toAbsolutePath().normalize();
        if (Files.exists(output)) throw new IOException("Output already exists: " + output);
        List<GraphCache.Specification> specs = new ArrayList<>();
        for (int tolerance : new int[] {5, 2}) for (var kind : List.of(GraphCache.Kind.NON_TRIANGULATED, GraphCache.Kind.TRIANGULATED))
            specs.add(GraphCache.specification(settings.layout(), tolerance == 5 ? settings.map5() : settings.map2(),
                    tolerance, settings.sampleStep(), kind));

        // First establish shared endpoints. Retain coordinates, not four large graphs in memory.
        Set<Coordinate> common = null;
        for (var spec : specs) {
            var loaded = GraphCache.graph(spec);
            validateGraph(loaded.graph());
            var candidates = settings.pairScope().equals("all") ? loaded.graph().vertexSet() : largestComponent(loaded.graph());
            Set<Coordinate> coordinates = new HashSet<>();
            for (Vertex vertex : candidates) coordinates.add(Coordinate.of(vertex));
            if (common == null) common = coordinates; else common.retainAll(coordinates);
        }
        List<Vertex> candidates = common.stream().map(Coordinate::vertex).sorted(VERTEX_ORDER).toList();
        System.out.println("Exact endpoint coordinates shared by all four base graphs: " + candidates.size());
        List<QueryPair> pairs = settings.pairsFile() == null
                ? samplePairs(candidates, settings.pairs(), settings.seed()) : readPairs(settings.pairsFile(), candidates);
        List<Configuration> configurations = new ArrayList<>();
        var options = GraphCache.hierarchyOptions();
        for (var spec : specs) {
            // Base graphs were saved during the first pass; this only loads them.
            var loaded = GraphCache.graph(spec);
            GraphCache.LoadedHierarchy hierarchy = null;
            try {
                // Try compatible cached hierarchies before applying limits to new construction.
                hierarchy = GraphCache.hierarchy(spec, loaded.graph(), options, true);
            } catch (GraphCache.HierarchySizeLimitException ex) {
                System.out.println("Skipping CH for tolerance " + DataLayout.number(spec.tolerance()) + " "
                        + spec.kind().label + ": " + ex.getMessage() + ". Its four CSV fields will be empty.");
            }
            String suffix = spec.kind() == GraphCache.Kind.TRIANGULATED ? "tri" : "nontri";
            String tolerance = "t" + DataLayout.number(spec.tolerance());
            System.out.println("Measuring " + tolerance + " " + spec.kind().label + (hierarchy == null ? " without CH (CH skipped)" : " with and without CH"));
            var results = measure(loaded.graph(), hierarchy == null ? null : hierarchy.hierarchy(), pairs, settings.baseline(),
                    settings.repeats(), settings.warmup(), settings.seed());
            configurations.add(new Configuration(tolerance + "_steiner_" + suffix, loaded.computationMs(),
                    results.stream().map(PairResult::noCh).toList(), results.stream().map(r -> median(r.noChNanos()) / 1e6).toList()));
            configurations.add(new Configuration(tolerance + "_ch_" + suffix, hierarchy == null ? null : hierarchy.computationMs(),
                    results.stream().map(PairResult::ch).toList(), results.stream().map(r -> r.chNanos().length == 0 ? Double.NaN : median(r.chNanos()) / 1e6).toList()));
        }
        List<String> order = List.of("t5_steiner_nontri", "t5_steiner_tri", "t5_ch_nontri", "t5_ch_tri",
                "t2_steiner_nontri", "t2_steiner_tri", "t2_ch_nontri", "t2_ch_tri");
        configurations.sort(Comparator.comparingInt(c -> order.indexOf(c.name())));
        for (var configuration : configurations) if (configuration.computationMs() == null && !configuration.routes().isEmpty() && configuration.routes().getFirst() != null)
            System.out.println("Original build time unknown for " + configuration.name() + "; CSV precompute field will be blank (cache reused).");
        Files.createDirectories(output.getParent());
        Path temporary = Files.createTempFile(output.getParent(), "eight-graphs-", ".tmp");
        try {
            writeResults(temporary, pairs, configurations);
            // No REPLACE_EXISTING: never overwrite another run's results.
            Files.move(temporary, output);
        } finally { Files.deleteIfExists(temporary); }
        System.out.println("Experiment complete: " + output);
    }

    public record QueryPair(Vertex source, Vertex destination) {
        /** Return the straight-line distance between the original endpoints in metres. */
        public double euclideanDistance() { return distance(source, destination); }
    }
    public record Route(boolean reachable, double cost, double distance) { }
    public record PairResult(Route noCh, Route ch, long[] noChNanos, long[] chNanos) { }
    private record TimedPath(PathResult path, long nanos) { }

    /** Reject unusable graph coordinates or edge weights before shortest-path measurements. */
    static void validateGraph(Graph<Vertex, RegionEdge> graph) {
        for (Vertex vertex : graph.vertexSet())
            if (!Double.isFinite(vertex.x) || !Double.isFinite(vertex.y))
                throw new IllegalArgumentException("Non-finite vertex coordinates");
        for (RegionEdge edge : graph.edgeSet())
            if (!Double.isFinite(graph.getEdgeWeight(edge)) || graph.getEdgeWeight(edge) < 0)
                throw new IllegalArgumentException("Shortest paths require finite nonnegative weights");
    }

    /** Select a largest connected component, using strong connectivity for directed graphs. */
    static List<Vertex> largestComponent(Graph<Vertex, RegionEdge> graph) {
        List<Set<Vertex>> components = graph.getType().isDirected()
                ? new KosarajuStrongConnectivityInspector<>(graph).stronglyConnectedSets()
                : new ConnectivityInspector<>(graph).connectedSets();
        // Coordinate tie-break makes equal-size component selection independent of insertion order.
        Set<Vertex> selected = components.stream().min(Comparator.<Set<Vertex>>comparingInt(Set::size).reversed()
                .thenComparing(set -> Collections.min(set, VERTEX_ORDER), VERTEX_ORDER)).orElse(Set.of());
        return selected.stream().sorted(VERTEX_ORDER).toList();
    }

    /** Draw reproducible ordered pairs from the eligible vertices without repeating a pair. */
    static List<QueryPair> samplePairs(List<Vertex> vertices, int count, long seed) {
        long total = (long) vertices.size() * (vertices.size() - 1);
        if (count < 1 || count > total)
            throw new IllegalArgumentException("Requested " + count + " pairs, but component supports " + total + " distinct ordered pairs");
        // Partial Fisher-Yates over an implicit n*(n-1) array; O(count) memory, no rejection loop.
        Random random = new Random(seed);
        Map<Long, Long> swaps = new HashMap<>();
        List<QueryPair> result = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            long last = total - i - 1;
            long index = random.nextLong(last + 1);
            long chosen = swaps.getOrDefault(index, index);
            if (index != last) swaps.put(index, swaps.getOrDefault(last, last));
            swaps.remove(last);
            int source = (int) (chosen / (vertices.size() - 1));
            int target = (int) (chosen % (vertices.size() - 1));
            if (target >= source) target++;
            result.add(new QueryPair(vertices.get(source), vertices.get(target)));
        }
        return result;
    }

    /** Read saved endpoint coordinates and resolve them to eligible vertices for this run. */
    static List<QueryPair> readPairs(Path file, Graph<Vertex, RegionEdge> graph) throws IOException {
        return readPairs(file, graph.vertexSet());
    }

    /** Read saved endpoint coordinates and resolve them to eligible vertices for this run. */
    static List<QueryPair> readPairs(Path file, Collection<Vertex> candidates) throws IOException {
        Map<Vertex, Vertex> vertices = new HashMap<>();
        candidates.forEach(vertex -> vertices.put(vertex, vertex));
        try (var reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
            String header = reader.readLine();
            if (header == null) throw new IOException("Empty pairs file");
            List<String> columns = Arrays.asList(header.replace("\uFEFF", "").split(",", -1));
            int[] positions = {columns.indexOf("source_x"), columns.indexOf("source_y"),
                    columns.indexOf("destination_x"), columns.indexOf("destination_y")};
            for (int position : positions) if (position < 0)
                throw new IOException("Pairs CSV needs source_x,source_y,destination_x,destination_y columns");
            List<QueryPair> result = new ArrayList<>();
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) continue;
                try {
                    String[] cells = line.split(",", -1);
                    Vertex source = exactVertex(vertices, Double.parseDouble(cells[positions[0]]), Double.parseDouble(cells[positions[1]]));
                    Vertex target = exactVertex(vertices, Double.parseDouble(cells[positions[2]]), Double.parseDouble(cells[positions[3]]));
                    result.add(new QueryPair(source, target));
                } catch (RuntimeException ex) {
                    throw new IOException("Invalid pair at data row " + (result.size() + 1) + "; use exact graph coordinates", ex);
                }
            }
            if (result.isEmpty()) throw new IOException("Pairs file has no pairs");
            return result;
        }
    }

    /** Resolve a saved endpoint to its matching graph vertex or reject the pair. */
    private static Vertex exactVertex(Map<Vertex, Vertex> vertices, double x, double y) {
        Vertex vertex = vertices.get(new Vertex(x, y));
        if (vertex == null || Double.compare(x, vertex.x) != 0 || Double.compare(y, vertex.y) != 0)
            throw new IllegalArgumentException("Coordinates are not an existing graph vertex");
        return vertex;
    }

    /** Warm up the searches and collect repeated baseline and hierarchy timings on the same pairs. */
    static List<PairResult> measure(Graph<Vertex, RegionEdge> graph,
            ContractionHierarchy.PreparedHierarchy hierarchy, List<QueryPair> pairs, String baseline,
            int repeats, int warmup, long seed) {
        if (hierarchy != null && !hierarchy.usesContractionHierarchy()) throw new IllegalArgumentException("A real CH is required");
        if (pairs.isEmpty() || repeats < 1 || warmup < 0 || !Set.of("dijkstra", "bidirectional").contains(baseline))
            throw new IllegalArgumentException("Invalid measurement settings");
        System.out.printf("Warming up %d pairs per method; then measuring %d pairs x %d repetitions%n", warmup, pairs.size(), repeats);
        for (int i = 0; i < warmup; i++) {
            QueryPair pair = pairs.get(i % pairs.size());
            if (hierarchy == null) {
                warmupSink = noCh(graph, pair, baseline).cost;
            } else if (i % 2 == 0) {
                warmupSink = noCh(graph, pair, baseline).cost;
                warmupSink = hierarchy.findShortestPath(pair.source(), pair.destination()).pathResult().cost;
            } else {
                warmupSink = hierarchy.findShortestPath(pair.source(), pair.destination()).pathResult().cost;
                warmupSink = noCh(graph, pair, baseline).cost;
            }
        }
        List<PairResult> results = new ArrayList<>(Collections.nCopies(pairs.size(), null));
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < pairs.size(); i++) order.add(i);
        Random random = new Random(seed ^ 0x5DEECE66DL);
        {
            for (int repetition = 0; repetition < repeats; repetition++) {
                Collections.shuffle(order, random);
                for (int index : order) {
                    QueryPair pair = pairs.get(index);
                    boolean noChFirst = ((index + repetition) & 1) == 0;
                    // Both queries finish before validation, so neither includes reporting work.
                    TimedPath a, b;
                    if (hierarchy == null) {
                        a = timeNoCh(graph, pair, baseline); b = null;
                    } else if (noChFirst) {
                        a = timeNoCh(graph, pair, baseline); b = timeCh(hierarchy, pair);
                    } else {
                        b = timeCh(hierarchy, pair); a = timeNoCh(graph, pair, baseline);
                    }
                    Route noChRoute = route(graph, pair, a.path());
                    Route chRoute = b == null ? null : route(graph, pair, b.path());
                    if (chRoute != null && !sameCost(noChRoute, chRoute))
                        throw new IllegalStateException("CH and baseline disagree at pair " + (index + 1));
                    PairResult result = results.get(index);
                    if (result == null) {
                        result = new PairResult(noChRoute, chRoute, new long[repeats], new long[hierarchy == null ? 0 : repeats]);
                        results.set(index, result);
                    } else if (!sameCost(result.noCh(), noChRoute) || (chRoute != null && !sameCost(result.ch(), chRoute))) {
                        throw new IllegalStateException("Path cost changed between repetitions at pair " + (index + 1));
                    }
                    result.noChNanos()[repetition] = a.nanos();
                    if (b != null) result.chNanos()[repetition] = b.nanos();
                }
                System.out.printf("Completed repetition %d/%d (%d pairs)%n", repetition + 1, repeats, pairs.size());
            }
        }
        return results;
    }

    /** Run the selected baseline shortest-path algorithm on the base graph. */
    private static PathResult noCh(Graph<Vertex, RegionEdge> graph, QueryPair pair, String baseline) {
        var path = baseline.equals("bidirectional")
                ? new BidirectionalDijkstraShortestPath<>(graph).getPath(pair.source(), pair.destination())
                : new DijkstraShortestPath<>(graph).getPath(pair.source(), pair.destination());
        return path == null ? new PathResult(List.of(), Double.MAX_VALUE)
                : new PathResult(path.getVertexList(), path.getWeight());
    }
    /** Time one baseline query and retain its route for subsequent validation. */
    private static TimedPath timeNoCh(Graph<Vertex, RegionEdge> graph, QueryPair pair, String baseline) {
        long start = System.nanoTime();
        PathResult path = noCh(graph, pair, baseline);
        long elapsed = System.nanoTime() - start;
        return new TimedPath(path, elapsed);
    }
    /** Time one prepared-hierarchy query and retain the unpacked route. */
    private static TimedPath timeCh(ContractionHierarchy.PreparedHierarchy hierarchy, QueryPair pair) {
        long start = System.nanoTime();
        PathResult path = hierarchy.findShortestPath(pair.source(), pair.destination()).pathResult();
        long elapsed = System.nanoTime() - start;
        return new TimedPath(path, elapsed);
    }

    /** Validate the returned vertex sequence and compute its weighted cost and physical length. */
    static Route route(Graph<Vertex, RegionEdge> graph, QueryPair pair, PathResult path) {
        if (path.path.isEmpty()) return new Route(false, Double.NaN, Double.NaN);
        if (!pair.source().equals(path.path.getFirst()) || !pair.destination().equals(path.path.getLast()))
            throw new IllegalStateException("Returned route endpoints do not match the query");
        double length = 0, cost = 0;
        for (int i = 1; i < path.path.size(); i++) {
            Vertex source = path.path.get(i - 1), target = path.path.get(i);
            var edges = graph.getAllEdges(source, target);
            if (edges == null || edges.isEmpty()) throw new IllegalStateException("Returned route contains a missing edge");
            cost += edges.stream().mapToDouble(graph::getEdgeWeight).min().orElseThrow();
            length += distance(source, target);
        }
        if (!close(cost, path.cost)) throw new IllegalStateException("Returned route cost differs from its edge costs");
        return new Route(true, path.cost, length);
    }
    /** Check that two searches agree on reachability and on the optimal cost within numerical tolerance. */
    private static boolean sameCost(Route a, Route b) {
        return a.reachable() == b.reachable() && (!a.reachable() || close(a.cost(), b.cost()));
    }
    /** Compare two finite costs using a tolerance scaled to their magnitude. */
    private static boolean close(double a, double b) {
        return Double.isFinite(a) && Double.isFinite(b) && Math.abs(a - b) <= 1e-9 * Math.max(1, Math.max(Math.abs(a), Math.abs(b)));
    }
    /** Compute straight-line distance in projected map coordinates. */
    private static double distance(Vertex a, Vertex b) { return Math.hypot(a.x - b.x, a.y - b.y); }

    /** Save the ordered query pairs so other configurations can replay them. */
    static void writePairs(Path file, List<QueryPair> pairs) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            writer.write("pair_id,source_x,source_y,destination_x,destination_y,euclidean_distance_m\n");
            for (int i = 0; i < pairs.size(); i++) writer.write(pairColumns(i, pairs.get(i)) + "\n");
        }
    }
    /** Format a pair ID, endpoint coordinates and straight-line distance for CSV output. */
    private static String pairColumns(int index, QueryPair pair) {
        return (index + 1) + "," + pair.source().x + "," + pair.source().y + ","
                + pair.destination().x + "," + pair.destination().y + "," + pair.euclideanDistance();
    }
    /** Format a finite measurement as text and leave a missing or nonfinite measurement blank. */
    private static String number(double value) { return Double.isFinite(value) ? Double.toString(value) : ""; }
    /** Compute the median of the repeated measurements for a query. */
    static double median(long[] values) {
        long[] sorted = values.clone(); Arrays.sort(sorted);
        int middle = sorted.length / 2;
        return sorted.length % 2 == 0 ? sorted[middle - 1] / 2.0 + sorted[middle] / 2.0 : sorted[middle];
    }
    /** Write the configuration and per-pair benchmark measurements to CSV. */
    static void writeResults(Path file, List<QueryPair> pairs, List<Configuration> configurations) throws IOException {
        try (BufferedWriter writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8)) {
            writer.write("pair_id,source_x,source_y,destination_x,destination_y,euclidean_distance_m");
            for (var c : configurations) for (String field : List.of("precompute_ms", "path_cost", "search_time_ms", "path_distance_m"))
                writer.write("," + c.name() + "_" + field);
            writer.newLine();
            for (int i = 0; i < pairs.size(); i++) {
                writer.write(pairColumns(i, pairs.get(i)));
                for (var c : configurations) {
                    Route route = c.routes().get(i);
                    if (route == null) {
                        writer.write(",,,,"); // Skipped CH: no preprocessing, cost, search time, or distance.
                        continue;
                    }
                    writer.write("," + (c.computationMs() == null ? "" : number(c.computationMs())) + "," + number(route.cost())
                            + "," + number(c.searchMs().get(i)) + "," + number(route.distance()));
                }
                writer.newLine();
            }
        }
    }
}
