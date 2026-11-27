/** Comments by AI, This class runs a single graph experiment, measuring the performance of different algorithms on a given graph. */
package com.graduation.experiment;

import com.graduation.graph.*;
import com.graduation.io.DataLayout;
import com.graduation.model.*;
import org.jgrapht.Graph;
import org.jgrapht.alg.shortestpath.DijkstraShortestPath;
import org.jgrapht.alg.shortestpath.AStarShortestPath;
import org.jgrapht.alg.interfaces.AStarAdmissibleHeuristic;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.index.strtree.STRtree;
import java.nio.file.*;
import java.util.*;
import static com.graduation.experiment.ExperimentFiles.*;

/** Load-only benchmark. Loading, snapping, validation and workbook I/O are never timed. */
public final class SingleGraphExperiment {
    // Section 5.4 uses 500 warm-up queries per algorithm before timing. The five
    // timed repetitions produce one median for each algorithm and source-destination pair.
    static final int DEFAULT_REPEATS = 5, DEFAULT_WARMUP = 500;
    private static volatile double sink;
    private static final Comparator<Vertex> ORDER = Comparator.comparingDouble((Vertex v) -> v.x).thenComparingDouble(v -> v.y);
    record Query(String algorithm, int pairId, Pair original, Vertex source, Vertex destination, double sourceSnapM,
                 double destinationSnapM, boolean reachable, double cost, double pathDistanceM,
                 double medianMs, List<Double> repetitionsMs) {}
    record Result(Metadata metadata, List<Query> queries, Double heuristicScale, double heuristicSetupMs,
                  Metadata baseMetadata, int repeats, int warmup) {}
    /** Prevent instantiation of this class of static experiment entry points. */
    private SingleGraphExperiment() {}
    /** Measure a prepared graph on its saved pairs and write a workbook for this run. */
    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("SingleGraphExperiment --region REGION --graph ID [--data-root PATH] [--output results/NAME.xlsx]"
                    + " [--pair-limit N] [--repeats N] [--warmup N]"); return;
        }
        var options = DataLayout.arguments(args, Set.of("region", "dataset", "data-root", "graph", "output", "pair-limit", "repeats", "warmup"));
        if (!options.containsKey("graph")) throw new IllegalArgumentException("Specify --graph ID; see PrepareExperiments --help");
        var layout = DataLayout.from(options);
        Path output = output(layout, options.get("output"), "single_graph");
        int repeats = parsePositiveInt(options.get("repeats"), "repeats", DEFAULT_REPEATS);
        int warmup = parseNonNegativeInt(options.get("warmup"), "warmup", DEFAULT_WARMUP);
        int pairLimit = parsePositiveInt(options.get("pair-limit"), "pair-limit", Integer.MAX_VALUE);
        var pairs = limitPairs(readPairs(directory(layout)), pairLimit);
        Result result = run(directory(layout), options.get("graph"), pairs, repeats, warmup);
        ExperimentWorkbook.write(output, layout.region(), pairs, List.of(result));
        System.out.println("Experiment complete: " + output);
    }
    /** Resolve a fresh Excel output path inside the region and protect the prepared graph directory. */
    static Path output(DataLayout layout, String explicit, String label) throws Exception {
        Path path = layout.results(label, explicit);
        if (explicit == null) path = path.resolveSibling(path.getFileName() + ".xlsx");
        if (!path.getFileName().toString().endsWith(".xlsx")) throw new IllegalArgumentException("Output must end in .xlsx");
        if (path.startsWith(directory(layout))) throw new IllegalArgumentException("Results must be outside the prepared suite");
        if (Files.exists(path)) throw new IllegalArgumentException("Output already exists: " + path);
        return path;
    }
    /** Load and validate the graph, snap the saved endpoints and measure the algorithms applicable to its representation. */
    static Result run(Path directory, String id, PairSet pairs) throws Exception {
        return run(directory, id, pairs, DEFAULT_REPEATS, DEFAULT_WARMUP);
    }
    /** Load and validate the graph, snap the saved endpoints and measure the algorithms applicable to its representation. */
    static Result run(Path directory, String id, PairSet pairs, int repeats, int warmup) throws Exception {
        long started = System.nanoTime();
        Metadata metadata = readMetadata(directory, id);
        boolean verboseGrid = metadata.variant().kind().equals("grid");
        if (metadata.variant().kind().startsWith("tri_cone"))
            throw new IllegalArgumentException("Cone base graphs are preparation-only; query their ch_cone variant instead");
        String base = metadata.baseId() == null ? id : metadata.baseId();
        if (verboseGrid) System.out.println("Loading graph artifact for " + id + " from " + graph(directory, base));
        var graph = GraphBuilder.loadGraphFromFile(graph(directory, base).toString());
        if (verboseGrid) System.out.println("Loaded graph for " + id + ": vertices=" + graph.vertexSet().size() + ", edges=" + graph.edgeSet().size());
        if (verboseGrid) System.out.println("Validating graph topology for " + id + "...");
        ShortestPathExperiment.validateGraph(graph);
        ContractionHierarchy.PreparedHierarchy hierarchy = metadata.baseId() == null ? null
                : ContractionHierarchy.loadFromFile(graph(directory, id).toString(), graph);
        if (hierarchy != null && !hierarchy.usesContractionHierarchy()) throw new IllegalStateException("CH cache required");
        if (verboseGrid) System.out.println("Building nearest-vertex index for " + id + "...");
        Nearest nearest = new Nearest(graph.vertexSet());
        if (verboseGrid) System.out.println("Snapping " + pairs.count() + " pair endpoints to graph vertices for " + id + "...");
        List<ShortestPathExperiment.QueryPair> snapped = new ArrayList<>(pairs.pairs().size());
        int snapStep = progressStep(pairs.count());
        for (int i = 0; i < pairs.pairs().size(); i++) {
            Pair pair = pairs.pairs().get(i);
            snapped.add(new ShortestPathExperiment.QueryPair(
                nearest.find(pair.sourceX(), pair.sourceY()), nearest.find(pair.destinationX(), pair.destinationY())));
            if (verboseGrid && ((i + 1) % snapStep == 0 || i + 1 == pairs.pairs().size()))
            System.out.println("Snapping progress for " + id + ": " + (i + 1) + "/" + pairs.pairs().size());
        }
        System.out.println("Measuring " + id + " (" + (hierarchy == null ? "Dijkstra and A*" : "CH")
                + "): " + warmup + " warmups per algorithm, " + pairs.count() + " pairs, " + repeats + " repetitions");
        GridPathCost gridCost = verboseGrid ? new GridPathCost(map(directory, metadata.variant())) : null;
        var measured = measure(metadata, graph, hierarchy, pairs, snapped, repeats, warmup, gridCost);
        if (verboseGrid) System.out.println("Finished measurements for " + id + " in "
            + String.format(Locale.ROOT, "%.1f", (System.nanoTime() - started) / 1e9) + " s");
        return new Result(measured.metadata(), measured.queries(), measured.heuristicScale(), measured.heuristicSetupMs(),
            metadata.baseId() == null ? null : readMetadata(directory, metadata.baseId()), repeats, warmup);
    }
    /** Take the requested prefix of saved pairs, preserving their order and dataset metadata. */
    private static PairSet limitPairs(PairSet pairSet, int pairLimit) {
        if (pairLimit >= pairSet.pairs().size()) return pairSet;
        if (pairLimit < 1) throw new IllegalArgumentException("pair-limit must be at least 1");
        return new PairSet(pairSet.version(), pairLimit, pairSet.seed(), pairSet.distribution(),
                List.copyOf(pairSet.pairs().subList(0, pairLimit)));
    }
    /** Read a positive integer option, using the default when the option is absent. */
    private static int parsePositiveInt(String value, String name, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        int parsed;
        try { parsed = Integer.parseInt(value); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Invalid --" + name + ": " + value); }
        if (parsed < 1) throw new IllegalArgumentException("--" + name + " must be at least 1");
        return parsed;
    }
    /** Read an integer option that permits zero, as required for disabling warm-up queries. */
    private static int parseNonNegativeInt(String value, String name, int fallback) {
        if (value == null || value.isBlank()) return fallback;
        int parsed;
        try { parsed = Integer.parseInt(value); }
        catch (NumberFormatException ex) { throw new IllegalArgumentException("Invalid --" + name + ": " + value); }
        if (parsed < 0) throw new IllegalArgumentException("--" + name + " must be at least 0");
        return parsed;
    }
    /** Warm up and time the algorithms per snapped pair, then validate and assemble workbook rows outside the timed search. */
    static Result measure(Metadata metadata, Graph<Vertex, RegionEdge> graph,
                          ContractionHierarchy.PreparedHierarchy hierarchy, PairSet pairs,
                          List<ShortestPathExperiment.QueryPair> snapped, int repeats, int warmup) {
        return measure(metadata, graph, hierarchy, pairs, snapped, repeats, warmup, null);
    }

    /** Warm up and time the algorithms per snapped pair, then validate and assemble workbook rows outside the timed search. */
    private static Result measure(Metadata metadata, Graph<Vertex, RegionEdge> graph,
                                  ContractionHierarchy.PreparedHierarchy hierarchy, PairSet pairs,
                                  List<ShortestPathExperiment.QueryPair> snapped, int repeats, int warmup,
                                  GridPathCost gridCost) {
        if (repeats < 1 || warmup < 0 || snapped.isEmpty() || snapped.size() != pairs.pairs().size())
            throw new IllegalArgumentException("Invalid measurement settings");
        if (hierarchy != null && !hierarchy.usesContractionHierarchy()) throw new IllegalArgumentException("Real CH required");
        boolean verboseGrid = metadata != null && metadata.variant().kind().equals("grid");
        List<String> algorithms = hierarchy == null ? List.of("dijkstra", "astar") : List.of("ch");
        long setupStart = System.nanoTime();
        Double scale = hierarchy == null ? heuristicScale(graph) : null;
        double setupMs = hierarchy == null ? (System.nanoTime() - setupStart) / 1e6 : 0;
        if (verboseGrid && hierarchy == null)
            System.out.println("Heuristic setup complete: scale=" + scale + ", setup="
                    + String.format(Locale.ROOT, "%.3f", setupMs) + " ms");
        AStarAdmissibleHeuristic<Vertex> heuristic = (a,b) -> estimate(a,b,scale == null ? 0 : scale);
        int warmupStep = progressStep(Math.max(warmup, 1));
        for (int i = 0; i < warmup; i++) {
            if (verboseGrid && ((i + 1) % warmupStep == 0 || i + 1 == warmup))
                System.out.println("Warmup progress: " + (i + 1) + "/" + warmup);
            for (int offset = 0; offset < algorithms.size(); offset++) {
            String algorithm = algorithms.get((i + offset) % algorithms.size());
            sink = query(graph, hierarchy, snapped.get(i % snapped.size()), algorithm, heuristic).cost;
            }
        }
        if (verboseGrid && warmup == 0) System.out.println("Warmup skipped (0 queries)");
        long[][][] timings = new long[algorithms.size()][snapped.size()][repeats];
        ShortestPathExperiment.Route[][] routes = new ShortestPathExperiment.Route[algorithms.size()][snapped.size()];
        PathResult[][] reportedPaths = gridCost == null ? null : new PathResult[algorithms.size()][snapped.size()];
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < snapped.size(); i++) order.add(i);
        Random random = new Random(42 ^ 0x5DEECE66DL);
        int pairStep = progressStep(snapped.size());
        for (int repetition = 0; repetition < repeats; repetition++) {
            long repetitionStart = System.nanoTime();
            if (verboseGrid) System.out.println("Repetition " + (repetition + 1) + "/" + repeats + " started");
            Collections.shuffle(order, random);
            int processed = 0;
            for (int i : order) {
                var pair = snapped.get(i);
                PathResult[] paths = new PathResult[algorithms.size()];
                // Alternate which algorithm runs first, and finish both timings before validation.
                for (int offset = 0; offset < algorithms.size(); offset++) {
                    int method = (i + repetition + offset) % algorithms.size();
                    String algorithm = algorithms.get(method);
                    long start = System.nanoTime();
                    PathResult path = query(graph, hierarchy, pair, algorithm, heuristic);
                    timings[method][i][repetition] = System.nanoTime() - start;
                    paths[method] = path;
                }
                for (int method = 0; method < algorithms.size(); method++) {
                    var route = ShortestPathExperiment.route(graph, pair, paths[method]);
                    if (routes[method][i] != null) sameCost(routes[method][i], route);
                    routes[method][i] = route;
                    if (reportedPaths != null && repetition == repeats - 1) reportedPaths[method][i] = paths[method];
                }
                if (hierarchy == null) sameCost(routes[0][i],routes[1][i]);
                processed++;
                if (verboseGrid && (processed % pairStep == 0 || processed == snapped.size()))
                    System.out.println("Repetition " + (repetition + 1) + "/" + repeats + " progress: "
                            + processed + "/" + snapped.size());
            }
            if (verboseGrid) System.out.println("Repetition " + (repetition + 1) + "/" + repeats + " finished in "
                    + String.format(Locale.ROOT, "%.1f", (System.nanoTime() - repetitionStart) / 1e9) + " s");
        }
        // Check ordinary CH results against Dijkstra after timing. Cone hierarchies skip this comparison.
        if (hierarchy != null && (metadata == null || cones(metadata.variant()) == 0)) {
            if (verboseGrid) System.out.println("Running post-measurement CH vs Dijkstra validation...");
            for (int i = 0; i < snapped.size(); i++) {
                sameCost(routes[0][i], ShortestPathExperiment.route(graph, snapped.get(i),
                        query(graph, null, snapped.get(i), "dijkstra", heuristic)));
                if (verboseGrid && ((i + 1) % pairStep == 0 || i + 1 == snapped.size()))
                    System.out.println("CH validation progress: " + (i + 1) + "/" + snapped.size());
            }
        }
        List<Query> queries = new ArrayList<>();
        for (int method = 0; method < algorithms.size(); method++) for (int i = 0; i < snapped.size(); i++) {
            Pair original = pairs.pairs().get(i); var pair = snapped.get(i); var route = routes[method][i];
            // Grid search optimises cell-edge weights. Report the weighted length of that route across terrain faces.
            double reportedCost = gridCost == null ? route.cost() : gridCost.compute(reportedPaths[method][i].path);
            queries.add(new Query(algorithms.get(method), i + 1, original, pair.source(), pair.destination(),
                    Math.hypot(original.sourceX()-pair.source().x, original.sourceY()-pair.source().y),
                    Math.hypot(original.destinationX()-pair.destination().x, original.destinationY()-pair.destination().y),
                    route.reachable(), reportedCost, route.distance(), ShortestPathExperiment.median(timings[method][i]) / 1e6,
                    Arrays.stream(timings[method][i]).mapToDouble(n -> n / 1e6).boxed().toList()));
        }
        return new Result(metadata, List.copyOf(queries), scale, setupMs, null, repeats, warmup);
    }
    /** Choose the interval between progress messages for the current workload. */
    private static int progressStep(int total) {
        if (total <= 0) return 1;
        return Math.max(1, total / 10);
    }
    /** Dispatch a snapped pair to Dijkstra, A* or the prepared hierarchy and return its vertex path and cost. */
    static PathResult query(Graph<Vertex, RegionEdge> graph, ContractionHierarchy.PreparedHierarchy hierarchy,
                                    ShortestPathExperiment.QueryPair pair, String algorithm,
                                    AStarAdmissibleHeuristic<Vertex> heuristic) {
        if (algorithm.equals("ch")) return hierarchy.findShortestPath(pair.source(), pair.destination()).pathResult();
        var path = switch (algorithm) {
            case "dijkstra" -> new DijkstraShortestPath<>(graph).getPath(pair.source(), pair.destination());
            case "astar" -> new AStarShortestPath<>(graph, heuristic).getPath(pair.source(), pair.destination());
            default -> throw new IllegalArgumentException("Unknown query algorithm: " + algorithm);
        };
        return path == null ? new PathResult(List.of(), Double.MAX_VALUE) : new PathResult(path.getVertexList(), path.getWeight());
    }
    /**
     * Section 4.4.2 uses straight-line distance as a lower bound. The benchmark scales
     * that distance by the smallest observed edge cost per metre, with a roundoff margin.
     * Each edge costs at least this factor times its length, and any path between two
     * vertices covers at least their straight-line distance. A zero factor gives h = 0.
     */
    static double heuristicScale(Graph<Vertex, RegionEdge> graph) {
        double minimum = Double.POSITIVE_INFINITY;
        for (RegionEdge edge : graph.edgeSet()) {
            double cost = graph.getEdgeWeight(edge);
            if (!Double.isFinite(cost) || cost < 0) throw new IllegalArgumentException("Invalid edge cost");
            Vertex a = graph.getEdgeSource(edge), b = graph.getEdgeTarget(edge);
            double length = Math.hypot(a.x-b.x,a.y-b.y);
            if (length > 0) minimum = Math.min(minimum,cost/length);
        }
        // Conservative roundoff margin; zero-cost edges or no useful bound give a zero heuristic.
        return Double.isFinite(minimum) && minimum > 0 ? Math.max(0,Math.nextDown(minimum)*(1-1e-12)) : 0;
    }
    /** Scale straight-line distance by the graph's lower bound on cost per metre. */
    static double estimate(Vertex a, Vertex b, double scale) {
        double value = scale * Math.hypot(a.x-b.x,a.y-b.y);
        return Double.isFinite(value) ? value : 0;
    }
    /** Check that two algorithms agree on reachability and weighted routing cost. */
    private static void sameCost(ShortestPathExperiment.Route a, ShortestPathExperiment.Route b) {
        if (a.reachable() != b.reachable() || (a.reachable() &&
                Math.abs(a.cost()-b.cost()) > 1e-9 * Math.max(1, Math.max(Math.abs(a.cost()), Math.abs(b.cost())))))
            throw new IllegalStateException("Shortest-path costs disagree");
    }
    static final class Nearest {
        private final STRtree tree = new STRtree();
        /** Build a spatial index over this graph's vertices for endpoint snapping. */
        Nearest(Collection<Vertex> vertices) {
            if (vertices.isEmpty()) throw new IllegalArgumentException("Cannot snap to an empty graph");
            for (Vertex v : vertices) tree.insert(new Envelope(v.x, v.x, v.y, v.y), v);
            tree.build();
        }
        /** Snap a coordinate to the nearest indexed vertex, breaking exact distance ties by coordinate order. */
        Vertex find(double x, double y) {
            Vertex query = new Vertex(x,y);
            Vertex nearest = (Vertex) tree.nearestNeighbour(new Envelope(x,x,y,y), query, (a,b) -> {
                Vertex va = (Vertex)a.getItem(), vb = (Vertex)b.getItem();
                return Math.hypot(va.x-vb.x, va.y-vb.y);
            });
            double distance = Math.hypot(nearest.x-x, nearest.y-y);
            Envelope candidates = new Envelope(x,x,y,y); candidates.expandBy(Math.nextUp(distance));
            for (Object item : tree.query(candidates)) {
                Vertex v = (Vertex)item; double d = Math.hypot(v.x-x, v.y-y);
                if (d < distance || (Double.compare(d,distance) == 0 && ORDER.compare(v, nearest) < 0)) {
                    nearest = v; distance = d;
                }
            }
            return nearest;
        }
    }
}
