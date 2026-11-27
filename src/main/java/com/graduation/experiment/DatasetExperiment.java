/** Comments by AI, This class runs a dataset experiment, measuring each available graph and saving the results. */

package com.graduation.experiment;

import com.graduation.io.DataLayout;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import static com.graduation.experiment.ExperimentFiles.*;

/** Runs prepared graphs, saving each result before proceeding to the next graph. */
public final class DatasetExperiment {
    /** Prevent instantiation of this class of static experiment entry points. */
    private DatasetExperiment() {}
    /** Load the overlap pairs, measure each available graph and write per-graph and combined workbooks for one region. */
    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("DatasetExperiment --region REGION [--data-root PATH] [--output results/NAME.xlsx] [--include-grid true|false]\n"
                    + "Runs non-grid + grid graphs by default, querying only CH for cone variants. Saves NAME_per_graph/GRAPH_ID.xlsx after each graph,\n"
                    + "then saves the combined NAME.xlsx after all graphs finish."); return;
        }
        var options = DataLayout.arguments(args, Set.of("region", "dataset", "data-root", "output", "include-grid"));
        var layout = DataLayout.from(options);
        boolean includeGrid = !options.containsKey("include-grid") || Boolean.parseBoolean(options.get("include-grid"));
        var directory = directory(layout);
        var output = SingleGraphExperiment.output(layout, options.get("output"), "all_graphs");
        String filename = output.getFileName().toString();
        var perGraphDirectory = output.resolveSibling(filename.substring(0, filename.length() - 5) + "_per_graph");
        var selected = variants().stream()
            .filter(v -> ExperimentFiles.queried(v) || (includeGrid && v.kind().equals("grid")))
            .sorted(Comparator
                .comparing((Variant v) -> !v.kind().equals("grid"))
                .thenComparingInt(v -> v.kind().equals("grid") ? v.grid() : Integer.MAX_VALUE)
                .thenComparing(Variant::id))
            .toList();
        var pairs = readOverlappingPairs(directory);
        System.out.println("Using overlap pairs: " + directory.resolve("pairs_overlap.json").toAbsolutePath());
        long started = System.nanoTime();
        System.out.println("Validating prepared artifacts in " + directory + "...");
        List<Variant> prepared = new ArrayList<>();
        for (var variant : selected) {
            Path metadataPath = metadata(directory, variant.id());
            if (!Files.isRegularFile(metadataPath)) {
                System.out.println("Skipping " + variant.id() + ": metadata is absent (for example, CH was intentionally skipped because the graph exceeded sizing limits).");
                continue;
            }
            readMetadata(directory, variant.id());
            prepared.add(variant);
        }
        selected = prepared;
        if (selected.isEmpty()) {
            System.out.println("No prepared artifacts remain for this dataset; nothing to measure.");
            return;
        }
        // Reserve a fresh output directory to avoid mixing results from different runs.
        Files.createDirectories(perGraphDirectory.toAbsolutePath().getParent());
        Files.createDirectory(perGraphDirectory);
        String label = includeGrid ? "non-grid + grid" : "non-grid";
        System.out.println("Running " + selected.size() + " " + label + " graphs; intermediate Excel files: " + perGraphDirectory);
        System.out.println("Execution order: " + selected.stream().map(Variant::id).toList());
        var results = new ArrayList<SingleGraphExperiment.Result>();
        for (int i = 0; i < selected.size(); i++) {
            var variant = selected.get(i);
            long graphStarted = System.nanoTime();
            System.out.println("[" + (i + 1) + "/" + selected.size() + "] Starting " + variant.id());
            var result = SingleGraphExperiment.run(directory, variant.id(), pairs);
            var graphOutput = perGraphDirectory.resolve(variant.id() + ".xlsx");
            ExperimentWorkbook.write(graphOutput, layout.region(), pairs, List.of(result));
            results.add(result);
            double graphMs = (System.nanoTime() - graphStarted) / 1e6;
            System.out.println("[" + (i + 1) + "/" + selected.size() + "] Saved graph results: " + graphOutput
                + " (" + String.format(java.util.Locale.ROOT, "%.1f", graphMs / 1000.0) + " s)");
        }
        ExperimentWorkbook.write(output, layout.region(), pairs, results);
        double totalMs = (System.nanoTime() - started) / 1e6;
        System.out.println("Experiment complete: " + output + " (" + String.format(java.util.Locale.ROOT, "%.1f", totalMs / 1000.0) + " s)");
    }
}
