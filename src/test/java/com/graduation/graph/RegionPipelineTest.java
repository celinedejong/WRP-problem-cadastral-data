/** AI generated Test class for the region pipeline. */
package com.graduation.graph;

import com.graduation.io.DataLayout;
import com.graduation.preprocessing.SpatialDataProcessor;
import com.graduation.experiment.ShortestPathExperiment;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class RegionPipelineTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private final ObjectMapper json = new ObjectMapper();

    /** Create a named temporary region with input files for the two pipeline entry points. */
    private DataLayout inputRegion(Path data, String name) throws Exception {
        Path region = Files.createDirectories(data.resolve(name));
        Path input = Files.createDirectories(region.resolve("spatial_input"));
        for (String layer : List.of("spoor", "gebouwen", "water", "begroeid", "onbegroeid", "weg", "openbaar"))
            Files.writeString(input.resolve(layer + ".geojson"), "{\"type\":\"FeatureCollection\",\"features\":[]}");
        Files.writeString(input.resolve("perceel.geojson"), """
                {"type":"FeatureCollection","features":[{"type":"Feature","properties":{},"geometry":{
                "type":"Polygon","coordinates":[[[0,0],[200,0],[200,200],[0,200],[0,0]]]}}]}
                """);
        return new DataLayout(region);
    }

    /** Check that experiments and single routes reuse the same caches and keep outputs within the selected region. */
    @Test public void bothPipelinesShareCachesAndKeepEverythingInTheirRegion() throws Exception {
        Path data = Files.createDirectories(temporary.newFolder().toPath().resolve("Data"));
        var layout = inputRegion(data, "any_region");
        for (double tolerance : new double[] {0, 5, 2})
            SpatialDataProcessor.main(new String[] {"--data-root", data.toString(), "--region", layout.region(),
                    "--tolerance", Double.toString(tolerance)});
        assertTrue(Files.exists(layout.processedMap(0)));
        assertTrue(Files.exists(layout.processedMap(5)));
        assertFalse(Files.exists(layout.spatialInput().resolve(layout.processedMap(5).getFileName())));
        Set<Path> paths = new HashSet<>();
        for (var kind : GraphCache.Kind.values()) {
            var spec = GraphCache.specification(layout, layout.selectMap(null, 5), 5, 1000, kind);
            var graph = GraphCache.graph(spec);
            if (paths.isEmpty()) assertFalse(graph.cacheHit());
            assertTrue(paths.add(spec.graphPath()));
            assertEquals(layout.regionDirectory(), spec.graphPath().getParent());
            var hierarchy = GraphCache.hierarchy(spec, graph.graph(), GraphCache.hierarchyOptions(), true);
            assertTrue(paths.add(hierarchy.path()));
            byte[] before = Files.readAllBytes(hierarchy.path());
            // Experiment and single-route runner must use the exact caches created above.
            ShortestPathExperiment.main(new String[] {"--data-root", data.toString(), "--region", layout.region(),
                    "--pairs", "10", "--repeats", "2", "--warmup", "1", "--output", "results/" + kind.label + ".csv"});
            assertArrayEquals(before, Files.readAllBytes(hierarchy.path()));
            com.graduation.WRPGraphBuildernew.main(new String[] {"--data-root", data.toString(), "--region", layout.region(),
                    "--graph-type", kind.label});
            assertArrayEquals(before, Files.readAllBytes(hierarchy.path()));
            var zero = GraphCache.specification(layout, layout.processedMap(0), 0, 1000, kind);
            assertNotEquals(spec.graphPath(), zero.graphPath());
            var finer = GraphCache.specification(layout, layout.processedMap(5), 5, 500, kind);
            assertNotEquals(spec.graphPath(), finer.graphPath());
            // Corrupt caches must be closed and replaceable, including on Windows.
            Files.write(spec.graphPath(), new byte[] {1, 2, 3});
            assertFalse(GraphCache.graph(spec).cacheHit());
            assertTrue(GraphCache.graph(spec).cacheHit());
        }
        assertEquals(4, paths.size());
        assertFalse(Files.exists(data.getParent().resolve("experiments")));
        ShortestPathExperiment.main(new String[] {"--data-root", data.toString(), "--region", layout.region(),
                "--pairs", "2", "--repeats", "1", "--warmup", "0", "--output", "results/both.csv"});
        assertTrue(Files.exists(layout.regionDirectory().resolve("results/both.csv")));
    }

    /** Verify map discovery accepts a unique matching map and rejects ambiguous or mismatched candidates. */
    @Test public void existingMapNamesWorkButAmbiguousOrWrongToleranceDoesNot() throws Exception {
        Path data = temporary.newFolder().toPath();
        var layout = inputRegion(data, "region");
        SpatialDataProcessor.main(new String[] {"--data-root", data.toString(), "--region", "region", "--tolerance", "5"});
        Path existing = layout.regionDirectory().resolve("map_Eindhoven_north_tolerance5.geojson");
        Files.move(layout.processedMap(5), existing);
        assertEquals(existing, layout.selectMap(null, 5));
        assertThrows(IllegalArgumentException.class, () -> layout.selectMap(existing.toString(), 0));
        Files.copy(existing, layout.regionDirectory().resolve("map_second.geojson"));
        assertThrows(IllegalArgumentException.class, () -> layout.selectMap(null, 5));
        assertEquals(existing, layout.selectMap(existing.getFileName().toString(), 5));
        assertThrows(IllegalArgumentException.class, () -> layout.withinRegion("../elsewhere"));
        assertThrows(IllegalArgumentException.class, () -> DataLayout.from(Map.of("data-root", data.toString(), "region", "..")));
    }

    /** Check that cache identity distinguishes both changed map contents and different regions. */
    @Test public void mapContentAndRegionChangesCannotReuseAnUnrelatedCache() throws Exception {
        Path data = temporary.newFolder().toPath();
        var first = inputRegion(data, "first"); var second = inputRegion(data, "second");
        for (var layout : List.of(first, second)) SpatialDataProcessor.main(new String[] {"--data-root", data.toString(), "--region", layout.region(), "--tolerance", "5"});
        var a = GraphCache.specification(first, first.processedMap(5), 5, 1000, GraphCache.Kind.TRIANGULATED);
        var b = GraphCache.specification(second, second.processedMap(5), 5, 1000, GraphCache.Kind.TRIANGULATED);
        assertNotEquals(a.graphPath(), b.graphPath());
        Files.writeString(first.processedMap(5), Files.readString(first.processedMap(5)) + "\n");
        var changed = GraphCache.specification(first, first.processedMap(5), 5, 1000, GraphCache.Kind.TRIANGULATED);
        assertNotEquals(a.graphPath(), changed.graphPath());
    }
}
