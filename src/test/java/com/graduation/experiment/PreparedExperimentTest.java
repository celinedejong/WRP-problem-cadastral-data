/** AI generated test class for the prepared experiment. */
package com.graduation.experiment;

import com.graduation.graph.*;
import com.graduation.io.DataLayout;
import com.graduation.model.*;
import com.graduation.preprocessing.SpatialDataProcessor;
import org.jgrapht.graph.DefaultUndirectedWeightedGraph;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.io.geojson.GeoJsonWriter;
import java.nio.file.*;
import java.util.*;
import java.util.zip.ZipFile;
import javax.xml.parsers.DocumentBuilderFactory;
import static org.junit.Assert.*;
import static com.graduation.experiment.ExperimentFiles.*;

public class PreparedExperimentTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    /** Create a temporary dataset with eight input layers and a water boundary inside a parcel. */
    private Path fixture() throws Exception {
        Path region = temporary.newFolder("dataset").toPath();
        Path input = Files.createDirectory(region.resolve("spatial_input"));
        for (String name : List.of("spoor","gebouwen","water","begroeid","onbegroeid","weg","perceel","openbaar")) {
            var root = JSON.createObjectNode(); root.put("type","FeatureCollection"); var features = root.putArray("features");
            String wkt = switch (name) {
                case "perceel" -> "POLYGON ((0 0,40 0,40 40,0 40,0 0))";
                case "water" -> "POLYGON ((0 0,20 0,20.2 10,19.8 20,20.2 30,20 40,0 40,0 0))";
                default -> null;
            };
            if (wkt != null) {
                var feature = features.addObject(); feature.put("type","Feature"); feature.putObject("properties");
                feature.set("geometry", JSON.readTree(new GeoJsonWriter().write(new WKTReader().read(wkt))));
            }
            JSON.writeValue(input.resolve(name+".geojson").toFile(),root);
        }
        return region;
    }
    /** Verify a first coordinate query builds only the requested cone hierarchy and base and that a second query reuses them. */
    @Test public void coordinateQueryBuildsOnlyItsConeHierarchyAndBase() throws Exception {
        var layout = new DataLayout(fixture());
        String id = "ch_cone32_t3_max200_min25_normal";
        String[] query = {"--region", layout.region(), "--data-root", layout.regionDirectory().getParent().toString(),
                "--graph", id, "--source-x", "0", "--source-y", "0", "--destination-x", "40", "--destination-y", "40"};
        SingleQuery.main(query);
        Path suite = directory(layout);
        assertTrue(Files.isRegularFile(graph(suite, id)));
        assertTrue(Files.isRegularFile(graph(suite, baseId(variant(id)))));
        try (var graphs = Files.list(suite.resolve("graphs"))) {
            assertEquals(2, graphs.filter(path -> path.toString().endsWith(".ser")).count());
        }
        assertFalse(Files.exists(suite.resolve("pairs.json")));
        assertFalse(Files.exists(suite.resolve("pairs_overlap.json")));
        assertFalse(Files.exists(layout.regionDirectory().resolve("results")));
        var modified = Files.getLastModifiedTime(graph(suite, id));
        SingleQuery.main(query);
        assertEquals(modified, Files.getLastModifiedTime(graph(suite, id)));
    }

    /** Exercise preparation, cache reuse and workbook generation, checking the graph, pair and measurement records. */
    @Test public void preparesVariantsReusesEverythingAndRunsLoadOnlyWorkbook() throws Exception {
        var layout = new DataLayout(fixture());
        PrepareExperiments.prepare(layout,"tri_t3_max200_min25_normal");
        for (var v : variants()) if (cones(v) == 0) PrepareExperiments.prepareVariant(directory(layout),v);
        var originalArtifacts = snapshot(directory(layout));
        var originalTimes = new HashMap<Path,java.nio.file.attribute.FileTime>();
        for (var path : originalArtifacts.keySet()) originalTimes.put(path,Files.getLastModifiedTime(path));
        for (int count : new int[] {32,64})
            PrepareExperiments.prepare(layout,"ch_cone" + count + "_t3_max200_min25_normal");
        for (var path : originalArtifacts.keySet()) {
            assertEquals(originalArtifacts.get(path),GraphCache.sha256(path));
            if (!path.getFileName().toString().equals("preparation.lock")) assertEquals(originalTimes.get(path),Files.getLastModifiedTime(path));
        }
        Path suite = directory(layout);
        assertEquals(27,variants().size());
        assertEquals(27,variants().stream().map(Variant::id).distinct().count());
        Map<Path,String> before = snapshot(suite);
        Map<Path,java.nio.file.attribute.FileTime> times = new HashMap<>();
        for (Path path : before.keySet()) times.put(path,Files.getLastModifiedTime(path));
        PrepareExperiments.prepare(layout,null);
        assertEquals(before,snapshot(suite));
        for (Path path : times.keySet()) assertEquals(times.get(path),Files.getLastModifiedTime(path));
        var pairs = readPairs(suite);
        assertEquals(pairs,PrepareExperiments.generatePairs(suite.resolve("maps/map_t5_normal.geojson")));
        assertEquals(1000,new HashSet<>(pairs.pairs()).size());
        var overlap = PrepareExperiments.generateOverlappingPairs(suite);
        assertEquals(1000, overlap.pairs().size());
        assertEquals(1000, new HashSet<>(overlap.pairs()).size());
        Set<Vertex> shared = new HashSet<>();
        for (var path : List.of(suite.resolve("maps/map_t1_normal.geojson"), suite.resolve("maps/map_t3_normal.geojson"), suite.resolve("maps/map_t5_normal.geojson"))) {
            var vertices = new HashSet<>(PrepareExperiments.mapVertices(path));
            if (shared.isEmpty()) shared.addAll(vertices); else shared.retainAll(vertices);
        }
        assertFalse(shared.isEmpty());
        for (var pair : overlap.pairs()) {
            assertTrue(shared.contains(new Vertex(pair.sourceX(), pair.sourceY())));
            assertTrue(shared.contains(new Vertex(pair.destinationX(), pair.destinationY())));
        }
        for (var v : variants()) {
            Metadata m = readMetadata(suite,v.id());
            assertTrue(m.vertices()>0); assertTrue(m.buildMs()>=0); assertTrue(m.removedVertices()>=0);
            if (v.kind().equals("ch")) assertNotNull(m.shortcuts());
        }
        DatasetExperiment.main(new String[] {"--data-root",layout.regionDirectory().getParent().toString(),
                "--region",layout.region(),"--output","results/all.xlsx"});
        assertEquals(before,snapshot(suite));
        for (Path path : times.keySet()) assertEquals(times.get(path),Files.getLastModifiedTime(path));
        Path workbook = layout.regionDirectory().resolve("results/all.xlsx");
        try (ZipFile zip = new ZipFile(workbook.toFile())) {
            var parser = DocumentBuilderFactory.newInstance().newDocumentBuilder();
            for (var entries = zip.entries(); entries.hasMoreElements();) {
                var entry = entries.nextElement();
                try (var in = zip.getInputStream(entry)) { parser.parse(in); }
            }
            try (var in = zip.getInputStream(zip.getEntry("xl/worksheets/sheet1.xml"))) {
                var document = parser.parse(in);
                assertEquals(26,document.getElementsByTagName("row").getLength());
                String text = document.getDocumentElement().getTextContent();
                assertTrue(text.contains("max_spacing_m")); assertTrue(text.contains("min_spacing_m"));
            }
            try (var in = zip.getInputStream(zip.getEntry("xl/worksheets/sheet3.xml"))) {
                var document = parser.parse(in);
                assertEquals(41001,document.getElementsByTagName("row").getLength());
                String queryText = document.getDocumentElement().getTextContent();
                assertTrue(queryText.contains("repeat_" + SingleGraphExperiment.DEFAULT_REPEATS + "_ms"));
                assertFalse(queryText.contains("repeat_" + (SingleGraphExperiment.DEFAULT_REPEATS + 1) + "_ms"));
                var rows = document.getElementsByTagName("row");
                Map<String,Integer> counts = new HashMap<>();
                for (int i=1;i<rows.getLength();i++) {
                    var cells = ((org.w3c.dom.Element)rows.item(i)).getElementsByTagName("c");
                    String graphId = cells.item(0).getTextContent(), algorithm = cells.item(1).getTextContent();
                    assertEquals(graphId.startsWith("ch_"),algorithm.equals("ch"));
                    counts.merge(algorithm,1,Integer::sum);
                }
                assertEquals(Map.of("dijkstra",16000,"astar",16000,"ch",9000),counts);
            }
        }
        Path checkpoints = workbook.resolveSibling("all_per_graph");
        try (var files = Files.list(checkpoints)) { assertEquals(25, files.count()); }
        for (var variant : variants()) {
            assertEquals(queried(variant), Files.exists(checkpoints.resolve(variant.id() + ".xlsx")));
            if (cones(variant)>0 && variant.kind().equals("ch")) {
                var metadata=readMetadata(suite,variant.id());
                assertEquals(baseId(variant),metadata.baseId());
                var ordinary=GraphBuilder.loadGraphFromFile(graph(suite,"tri_t3_max200_min25_normal").toString());
                var sparse=GraphBuilder.loadGraphFromFile(graph(suite,metadata.baseId()).toString());
                assertEquals(ordinary.vertexSet(),sparse.vertexSet());
            }
        }
        SingleGraphExperiment.main(new String[] {"--data-root",layout.regionDirectory().getParent().toString(),
                "--region",layout.region(),"--graph","grid_10m","--output","results/single.xlsx"});
        assertThrows(IllegalArgumentException.class, () -> SingleGraphExperiment.output(layout,"results/single.xlsx","test"));
        Path corrupt = graph(suite,"faces_t3_max400_min50_normal");
        Files.writeString(corrupt,"damaged");
        assertThrows(java.io.IOException.class, () -> SingleGraphExperiment.run(suite,"faces_t3_max400_min50_normal",pairs));
        assertEquals("damaged",Files.readString(corrupt));
        Files.delete(corrupt);
        assertThrows(java.io.IOException.class, () -> SingleGraphExperiment.run(suite,"faces_t3_max400_min50_normal",pairs));
        assertFalse(Files.exists(corrupt));
    }
    /** Fingerprint the files in a prepared suite so the test can detect unexpected rebuilds. */
    private Map<Path,String> snapshot(Path directory) throws Exception {
        Map<Path,String> result = new TreeMap<>();
        try (var paths = Files.walk(directory)) { for (Path path : paths.filter(Files::isRegularFile).toList()) result.put(path,GraphCache.sha256(path)); }
        return result;
    }
    /** Check that exceeding a CH size limit leaves the other graph variants available for measurement. */
    @Test public void oversizedChVariantsAreSkippedButOtherGraphsStillRun() throws Exception {
        var layout = new DataLayout(fixture());
        var previous = new HashMap<String, String>();
        for (String property : List.of("wrp.ch.maxEdges", "wrp.ch.maxVertices", "wrp.ch.force")) {
            previous.put(property, System.getProperty(property));
        }
        try {
            System.setProperty("wrp.ch.maxEdges", "10");
            System.setProperty("wrp.ch.maxVertices", "100");
            System.setProperty("wrp.ch.force", "false");
            PrepareExperiments.prepare(layout, null);
            assertFalse(Files.exists(metadata(directory(layout), "ch_t3_max200_min25_normal")));
            assertTrue(Files.exists(metadata(directory(layout), "tri_t3_max200_min25_normal")));
            DatasetExperiment.main(new String[] {"--data-root", layout.regionDirectory().getParent().toString(),
                    "--region", layout.region(), "--output", "results/partial.xlsx", "--include-grid", "false"});
            assertTrue(Files.exists(layout.regionDirectory().resolve("results/partial.xlsx")));
        } finally {
            for (var entry : previous.entrySet()) {
                if (entry.getValue() == null) System.clearProperty(entry.getKey());
                else System.setProperty(entry.getKey(), entry.getValue());
            }
        }
    }

    /** Verify equal weights are one and inverse weights reverse the original range of terrain penalties. */
    @Test public void weightTransformReversesExistingRangeAndEqualMeansOne() throws Exception {
        var layout = new DataLayout(fixture());
        PrepareExperiments.prepare(layout,"faces_t3_max400_min50_inverse");
        Path maps = directory(layout).resolve("maps");
        var normal = GeoJSONParser.parseFeaturesFromGeoJSON(maps.resolve("map_t3_normal.geojson").toString()).getFaces();
        var inverse = GeoJSONParser.parseFeaturesFromGeoJSON(maps.resolve("map_t3_inverse.geojson").toString()).getFaces();
        var equal = GeoJSONParser.parseFeaturesFromGeoJSON(maps.resolve("map_t3_equal.geojson").toString()).getFaces();
        double sum = normal.stream().mapToDouble(f -> f.getWeight()).min().orElseThrow()
                + normal.stream().mapToDouble(f -> f.getWeight()).max().orElseThrow();
        for (int i=0;i<normal.size();i++) { assertEquals(sum-normal.get(i).getWeight(),inverse.get(i).getWeight(),0); assertEquals(1,equal.get(i).getWeight(),0); }
        Path input = layout.spatialInput().resolve("water.geojson"); Files.writeString(input,Files.readString(input)+" ");
        assertThrows(IllegalStateException.class, () -> PrepareExperiments.prepare(layout,null));
    }
    /** Check unit terrain gives geometric edge length and excluded cells do not create links across a hole. */
    @Test public void gridUniformCostHasNoFactorTwoAndNoEdgesAcrossHole() throws Exception {
        Path map = temporary.newFile("uniform.geojson").toPath();
        var root = JSON.createObjectNode(); root.put("type","FeatureCollection");
        var feature = root.putArray("features").addObject(); feature.put("type","Feature");
        feature.putObject("properties").put("layer_type","PERCELEN").put("openbaar",true);
        feature.set("geometry",JSON.readTree(new GeoJsonWriter().write(new WKTReader().read(
                "POLYGON ((0 0,12 0,12 12,0 12,0 0),(4 4,4 8,8 8,8 4,4 4))"))));
        JSON.writeValue(map.toFile(),root);
        var graph = ExperimentGridGraph.build(map,2);
        assertEquals(32,graph.vertexSet().size());
        Geometry coverage = GeoJSONParser.parseFeaturesFromGeoJSON(map.toString()).getFaces().getFirst().getPolygon();
        for (RegionEdge edge : graph.edgeSet()) {
            Vertex a=graph.getEdgeSource(edge),b=graph.getEdgeTarget(edge);
            assertEquals(Math.hypot(a.x-b.x,a.y-b.y),graph.getEdgeWeight(edge),1e-9);
            assertTrue(coverage.covers(new GeometryFactory().createLineString(new Coordinate[]{new Coordinate(a.x,a.y),new Coordinate(b.x,b.y)})));
        }
    }
    /** Exercise equidistant snap candidates, coincident endpoints and unreachable routes in the query output. */
    @Test public void snappingUsesNearestWithStableTiesAndUnreachableRemainsExplicit() {
        var graph = new DefaultUndirectedWeightedGraph<Vertex,RegionEdge>(RegionEdge.class);
        Vertex a=new Vertex(-1,0), b=new Vertex(1,0), isolated=new Vertex(10,0);
        graph.addVertex(b); graph.addVertex(isolated); graph.addVertex(a);
        RegionEdge edge=new RegionEdge("test"); graph.addEdge(a,b,edge); graph.setEdgeWeight(edge,2);
        var nearest = new SingleGraphExperiment.Nearest(graph.vertexSet());
        assertEquals(a,nearest.find(0,0)); assertEquals(b,nearest.find(0.9,0));
        var pairs = new PairSet(VERSION,2,42,"test",List.of(new Pair(-1,0,10,0,11),new Pair(-1,0,-0.9,0,0.1)));
        var snapped = List.of(new ShortestPathExperiment.QueryPair(a,isolated),new ShortestPathExperiment.QueryPair(a,a));
        var results=SingleGraphExperiment.measure(null,graph,null,pairs,snapped,4,2).queries();
        assertFalse(results.get(0).reachable()); assertTrue(Double.isNaN(results.get(0).cost()));
        assertTrue(results.get(1).reachable()); assertEquals(0,results.get(1).cost(),0);
        assertEquals(4,results.get(0).repetitionsMs().size());
        assertEquals(4,results.size());
        assertEquals("dijkstra",results.get(0).algorithm()); assertEquals("astar",results.get(2).algorithm());
        assertFalse(results.get(2).reachable()); assertEquals(0,results.get(3).cost(),0);
    }
    /** Verify that closing coordinates and vertices shared by adjacent polygons are counted once. */
    @Test public void uniqueBoundaryCountsDoNotDuplicateClosuresOrSharedCoordinates() throws Exception {
        Geometry a=new WKTReader().read("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        Geometry b=new WKTReader().read("POLYGON ((10 0,20 0,20 10,10 10,10 0))");
        assertEquals(6,SpatialDataProcessor.uniqueVertices(new Geometry[]{a,b}));
    }
    /** Compare boundary sample counts across spacing settings against the vertices actually added. */
    @Test public void sampledCountsRecordActualAddedVerticesAndChangeWithStep() throws Exception {
        Path directory = temporary.newFolder("sampling").toPath();
        Files.createDirectories(directory.resolve("maps"));
        var root = JSON.createObjectNode(); root.put("type","FeatureCollection");
        root.put("removed_vertices",0); root.put("coverage_computation_ms",1); root.put("simplification_ms",1);
        var feature = root.putArray("features").addObject(); feature.put("type","Feature");
        feature.putObject("properties").put("layer_type","PERCELEN").put("openbaar",true);
        feature.set("geometry",JSON.readTree(new GeoJsonWriter().write(new WKTReader().read(
                "POLYGON ((0 0,150 0,150 150,0 150,0 0))"))));
        JSON.writeValue(directory.resolve("maps/map_t3_normal.geojson").toFile(),root);
        for (int[] spacing : new int[][]{{1000,100},{400,50},{200,25}}) {
            var variant = variant(graphId("faces",3,spacing[0],spacing[1],"normal"));
            PrepareExperiments.prepareVariant(directory,variant);
            var metadata = readMetadata(directory,variant.id());
            if (spacing[1] == 100) assertEquals(0,metadata.sampledVertices().longValue());
            else assertTrue(metadata.sampledVertices()>0);
            assertEquals(metadata.vertices()-4,metadata.sampledVertices().longValue());
            assertEquals(metadata.addedVertices(),metadata.sampledVertices().longValue());
        }
        assertTrue(readMetadata(directory,"faces_t3_max200_min25_normal").sampledVertices()
            > readMetadata(directory,"faces_t3_max400_min50_normal").sampledVertices());
    }

    /** Check profile IDs, compatibility with older grid metadata and reuse of existing artifacts. */
    @Test public void profilesAndOldGridCachesRemainCompatible() throws Exception {
        for (var v : variants()) {
            if (v.kind().equals("grid")) { assertEquals(0,v.maxSpacing()); assertEquals(0,v.minSpacing()); continue; }
            String kind = cones(v)>0 && v.kind().equals("ch") ? "ch_cone" + cones(v) : v.kind();
            assertEquals(v.id(),graphId(kind,v.tolerance(),v.maxSpacing(),v.minSpacing(),v.weights()));
            if (v.tolerance()!=3 || !v.weights().equals("normal")) {
                assertEquals(400,v.maxSpacing()); assertEquals(50,v.minSpacing());
            }
        }
        assertThrows(IllegalArgumentException.class, () -> variant("faces_t3_s1000_normal"));
        var layout = new DataLayout(fixture());
        PrepareExperiments.prepare(layout,"grid_10m");
        Path suite = directory(layout), file = metadata(suite,"grid_10m");
        var root = (com.fasterxml.jackson.databind.node.ObjectNode)JSON.readTree(file.toFile());
        var v = (com.fasterxml.jackson.databind.node.ObjectNode)root.get("variant");
        v.remove("maxSpacing"); v.remove("minSpacing"); v.put("step",0);
        JSON.writeValue(file.toFile(),root);
        Files.writeString(suite.resolve("graphs/faces_t3_s1000_normal.ser"),"old graph untouched");
        Map<Path,String> before = snapshot(suite);
        PrepareExperiments.prepare(layout,"grid_10m");
        assertEquals(before,snapshot(suite));
        assertEquals(variant("grid_10m"),readMetadata(suite,"grid_10m").variant());
        PrepareExperiments.prepare(layout,"faces_t3_max400_min50_normal");
        for (var entry : before.entrySet()) assertEquals(entry.getValue(),GraphCache.sha256(entry.getKey()));
    }

    /** Construct a cheap indirect route and verify A* matches Dijkstra when edge cost per metre is below one. */
    @Test public void astarFindsCheapDetourWithSubunitWeightsAndAdmissibleBound() {
        var graph = new DefaultUndirectedWeightedGraph<Vertex,RegionEdge>(RegionEdge.class);
        Vertex source=new Vertex(0,0), target=new Vertex(10,0), detour=new Vertex(0,100);
        for (Vertex v:List.of(source,target,detour)) graph.addVertex(v);
        addEdge(graph,source,target,5); addEdge(graph,source,detour,1); addEdge(graph,detour,target,1);
        double scale=SingleGraphExperiment.heuristicScale(graph);
        assertTrue(scale>0); assertTrue(scale<0.01);
        for (Vertex goal:graph.vertexSet()) for (Vertex from:graph.vertexSet()) {
            double exact = new org.jgrapht.alg.shortestpath.DijkstraShortestPath<>(graph).getPathWeight(from,goal);
            assertTrue(SingleGraphExperiment.estimate(from,goal,scale)<=exact+1e-12);
        }
        var pairs=new PairSet(VERSION,1,42,"test",List.of(new Pair(0,0,10,0,10)));
        var result=SingleGraphExperiment.measure(null,graph,null,pairs,
                List.of(new ShortestPathExperiment.QueryPair(source,target)),4,200);
        assertEquals(2,result.queries().size());
        for (var q:result.queries()) { assertEquals(2,q.cost(),0); assertEquals(4,q.repetitionsMs().size()); }
        assertEquals(scale,result.heuristicScale(),0);
    }

    /** Verify a zero-cost edge reduces the A* lower bound to zero while preserving the optimal cost. */
    @Test public void zeroCostEdgesGiveZeroHeuristicAndAlgorithmsStillAgree() {
        var graph = new DefaultUndirectedWeightedGraph<Vertex,RegionEdge>(RegionEdge.class);
        Vertex a=new Vertex(0,0),b=new Vertex(10,0),c=new Vertex(20,0);
        for (Vertex v:List.of(a,b,c)) graph.addVertex(v);
        addEdge(graph,a,b,0); addEdge(graph,b,c,2);
        assertEquals(0,SingleGraphExperiment.heuristicScale(graph),0);
        var pairs=new PairSet(VERSION,1,42,"test",List.of(new Pair(0,0,20,0,20)));
        var result=SingleGraphExperiment.measure(null,graph,null,pairs,
                List.of(new ShortestPathExperiment.QueryPair(a,c)),4,2);
        for(var q:result.queries()) assertEquals(2,q.cost(),0);
        var empty=new DefaultUndirectedWeightedGraph<Vertex,RegionEdge>(RegionEdge.class);
        empty.addVertex(a); assertEquals(0,SingleGraphExperiment.heuristicScale(empty),0);
    }
    /** Insert a fixture edge with the specified routing cost. */
    private void addEdge(org.jgrapht.Graph<Vertex,RegionEdge> graph,Vertex a,Vertex b,double cost) {
        var edge=new RegionEdge("test"); graph.addEdge(a,b,edge); graph.setEdgeWeight(edge,cost);
    }
}
