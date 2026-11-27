/** Comments by AI, This class answers a single coordinate-to-coordinate query, preparing the selected graph on first use. */
package com.graduation.experiment;

import com.graduation.graph.ContractionHierarchy;
import com.graduation.graph.GraphBuilder;
import com.graduation.io.DataLayout;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Set;

import static com.graduation.experiment.ExperimentFiles.*;

/** Answer a coordinate-to-coordinate query, preparing the selected graph on first use. */
public final class SingleQuery {
    /** Prevent instantiation of this class of static experiment entry points. */
    private SingleQuery() {}

    /** Resolve the selected graph, prepare it on first use, snap the two coordinates and print the route as JSON. */
    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("SingleQuery --region REGION --graph ID --source-x X --source-y Y "
                    + "--destination-x X --destination-y Y [--data-root PATH]");
            return;
        }
        var options = DataLayout.arguments(args, Set.of("region", "data-root", "graph",
                "source-x", "source-y", "destination-x", "destination-y"));
        var id = variant(options.get("graph")).id();
        double sx = coordinate(options.get("source-x"), "source-x");
        double sy = coordinate(options.get("source-y"), "source-y");
        double dx = coordinate(options.get("destination-x"), "destination-x");
        double dy = coordinate(options.get("destination-y"), "destination-y");
        var layout = DataLayout.from(options);
        var suite = directory(layout);
        if (!Files.exists(metadata(suite, id))) {
            PrepareExperiments.prepareForQuery(layout, id);
        }
        var metadata = readMetadata(suite, id);
        var base = metadata.baseId() == null ? id : metadata.baseId();
        var graph = GraphBuilder.loadGraphFromFile(graph(suite, base).toString());
        ShortestPathExperiment.validateGraph(graph);
        // Snap to the base graph so ordinary and hierarchy queries use the same vertex coordinates.
        var nearest = new SingleGraphExperiment.Nearest(graph.vertexSet());
        var source = nearest.find(sx, sy);
        var destination = nearest.find(dx, dy);
        var hierarchy = metadata.baseId() == null ? null
                : ContractionHierarchy.loadFromFile(graph(suite, id).toString(), graph);
        if (hierarchy != null && !hierarchy.usesContractionHierarchy())
            throw new IllegalStateException("Expected a prepared contraction hierarchy for " + id);
        var algorithm = hierarchy == null ? "dijkstra" : "ch";
        var route = SingleGraphExperiment.query(graph, hierarchy,
                new ShortestPathExperiment.QueryPair(source, destination), algorithm, null);
        var result = JSON.createObjectNode();
        result.put("graph", id);
        result.put("algorithm", algorithm);
        result.putArray("snapped_source").add(source.x).add(source.y);
        result.putArray("snapped_destination").add(destination.x).add(destination.y);
        result.put("reachable", !route.path.isEmpty());
        if (route.path.isEmpty()) result.putNull("routing_cost");
        else result.put("routing_cost", route.cost);
        var coordinates = result.putArray("path_xy");
        for (var vertex : route.path) coordinates.addArray().add(vertex.x).add(vertex.y);
        System.out.println(result);
    }

    /** Parse one required projected coordinate and reject missing or nonfinite values. */
    private static double coordinate(String value, String label) {
        if (value == null) throw new IllegalArgumentException("Missing --" + label);
        double parsed = Double.parseDouble(value);
        if (!Double.isFinite(parsed)) throw new IllegalArgumentException("--" + label + " must be finite");
        return parsed;
    }
}
