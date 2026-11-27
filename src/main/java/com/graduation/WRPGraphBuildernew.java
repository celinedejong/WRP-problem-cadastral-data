package com.graduation;

import com.graduation.graph.GraphCache;
import com.graduation.io.DataLayout;
import com.graduation.model.Vertex;
import com.graduation.util.GeoJsonExporter;
import com.graduation.util.GeometryUtils;
import java.nio.file.Files;
import java.util.*;

/** Build/cache either Steiner graph and its CH, then answer one route query. */
public class WRPGraphBuildernew {
    /** Load or build the selected Steiner representation and hierarchy and run a single snapped route query. */
    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("WRPGraphBuildernew --region REGION --tolerance 5 --graph-type triangulated|non-triangulated|both "
                    + "[--data-root PATH] [--map FILENAME] [--sample-step 1000] "
                    + "[--source-x X --source-y Y --destination-x X --destination-y Y]");
            return;
        }
        var values = DataLayout.arguments(args, Set.of("region", "dataset", "data-root", "tolerance", "graph-type",
                "map", "sample-step", "source-x", "source-y", "destination-x", "destination-y"));
        var layout = DataLayout.from(values);
        double tolerance = Double.parseDouble(values.getOrDefault("tolerance", "5"));
        double step = Double.parseDouble(values.getOrDefault("sample-step", "1000"));
        var map = layout.selectMap(values.get("map"), tolerance);
        for (var kind : GraphCache.Kind.selection(values.getOrDefault("graph-type", "triangulated"))) {
            var spec = GraphCache.specification(layout, map, tolerance, step, kind);
            var loadedGraph = GraphCache.graph(spec);
            var graph = loadedGraph.graph();
            var loadedHierarchy = GraphCache.hierarchy(spec, graph, GraphCache.hierarchyOptions(), false);
            var prepared = loadedHierarchy.hierarchy();
            System.out.printf("%s: %,d vertices, %,d edges, graph cache=%s, CH cache=%s%n",
                    kind.label, graph.vertexSet().size(), graph.edgeSet().size(), loadedGraph.cacheHit(), loadedHierarchy.cacheHit());
            var output = layout.results("route_" + kind.label + "_tolerance" + DataLayout.number(tolerance)
                    + "m_step" + DataLayout.number(step) + "m", null);
            Files.createDirectories(output);
            if (graph.vertexSet().isEmpty()) { System.out.println("No route: empty graph"); continue; }
            List<Vertex> vertices = new ArrayList<>(graph.vertexSet());
            vertices.sort(Comparator.comparingDouble((Vertex v) -> v.x).thenComparingDouble(v -> v.y));
            Vertex source = GeometryUtils.findNearestVertex(vertices,
                    Double.parseDouble(values.getOrDefault("source-x", "159883")),
                    Double.parseDouble(values.getOrDefault("source-y", "374202")));
            Vertex target = GeometryUtils.findNearestVertex(vertices,
                    Double.parseDouble(values.getOrDefault("destination-x", "161744")),
                    Double.parseDouble(values.getOrDefault("destination-y", "376448")));
            var result = prepared.findShortestPath(source, target);
            var metadata = new LinkedHashMap<String, Object>();
            metadata.put("region", layout.region()); metadata.put("source_map", map.toString());
            metadata.put("graph_type", kind.label); metadata.put("tolerance_metres", tolerance);
            metadata.put("sample_step_metres", step); metadata.put("graph_cache", spec.graphPath().toString());
            metadata.put("ch_cache", loadedHierarchy.path().toString()); metadata.put("graph_cache_hit", loadedGraph.cacheHit());
            metadata.put("ch_cache_hit", loadedHierarchy.cacheHit()); metadata.put("uses_ch", prepared.usesContractionHierarchy());
            metadata.put("graph_setup_ms", loadedGraph.setupMs()); metadata.put("ch_setup_ms", loadedHierarchy.setupMs());
            metadata.put("query_ms", result.metrics().queryTimeMs()); metadata.put("source", List.of(source.x, source.y));
            metadata.put("destination", List.of(target.x, target.y)); metadata.put("reachable", !result.pathResult().path.isEmpty());
            metadata.put("path_cost", result.pathResult().path.isEmpty() ? null : result.pathResult().cost);
            new com.fasterxml.jackson.databind.ObjectMapper().writerWithDefaultPrettyPrinter()
                    .writeValue(output.resolve("metadata.json").toFile(), metadata);
            System.out.println("Route results: " + output);
        }
    }
}