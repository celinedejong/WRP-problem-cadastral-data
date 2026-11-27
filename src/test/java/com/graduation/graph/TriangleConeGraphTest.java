/** Test class for the triangle cone graph. */
package com.graduation.graph;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.graduation.model.*;
import org.jgrapht.Graph;
import org.jgrapht.alg.shortestpath.DijkstraShortestPath;
import org.junit.*;
import org.junit.rules.TemporaryFolder;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.io.geojson.GeoJsonWriter;
import java.nio.file.*;
import java.util.*;
import static org.junit.Assert.*;

public class TriangleConeGraphTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private static final int SECTORS = 16;
    // Force dense reference connections. Cone selection should only change edges, never vertices.
    private static final GraphBuilder.AdaptiveOptions OPTIONS =
            new GraphBuilder.AdaptiveOptions(0.25, 40, 5, 200, 16, 96, true);
    /** Write the requested polygons and layer labels as a temporary input for cone-graph construction. */
    private Path map(String[] shapes, String[] layers) throws Exception {
        var json = new ObjectMapper(); var root = json.createObjectNode(); root.put("type", "FeatureCollection");
        var features = root.putArray("features");
        for (int i=0;i<shapes.length;i++) {
            var feature = features.addObject(); feature.put("type","Feature");
            feature.putObject("properties").put("id","face"+i).put("layer_type",layers[i]).put("openbaar",true);
            feature.set("geometry",json.readTree(new GeoJsonWriter().write(new WKTReader().read(shapes[i]))));
        }
        Path path = temporary.newFile().toPath(); json.writeValue(path.toFile(),root); return path;
    }
    /** Compare cone and reference connections on the fixture and measure the route-cost difference. */
    private double compare(String label, Path map, boolean reduction) throws Exception {
        return compare(label,map,reduction,SECTORS);
    }
    /** Compare cone and reference connections on the fixture and measure the route-cost difference. */
    private double compare(String label, Path map, boolean reduction, int sectors) throws Exception {
        var dense = GraphBuilder.buildTriangulationGraphFromGeoJSON(map.toString(),OPTIONS);
        var sparse = GraphBuilder.buildConeTriangulationGraphFromGeoJSON(map.toString(),OPTIONS,sectors);
        assertEquals(dense.vertexSet(),sparse.vertexSet());
        assertTrue(sparse.edgeSet().size() <= dense.edgeSet().size());
        if (reduction) assertTrue(sparse.edgeSet().size() < dense.edgeSet().size());
        for (RegionEdge edge:sparse.edgeSet()) {
            Vertex a=sparse.getEdgeSource(edge), b=sparse.getEdgeTarget(edge);
            RegionEdge original=dense.getEdge(a,b); assertNotNull(original);
            assertEquals(dense.getEdgeWeight(original),sparse.getEdgeWeight(edge),1e-9);
            assertEquals(original.regionId,edge.regionId);
        }
        double worst=1;
        // Exact arithmetic geometric detour benchmark; this is not a proof of the paper's full theorem.
        double localDetour=1+2*Math.sin(Math.PI/sectors);
        for (Vertex source:dense.vertexSet()) {
            var reference=new DijkstraShortestPath<>(dense).getPaths(source);
            var candidate=new DijkstraShortestPath<>(sparse).getPaths(source);
            for (Vertex target:dense.vertexSet()) {
                double a=reference.getWeight(target), b=candidate.getWeight(target);
                if (Double.isInfinite(a)) { assertTrue(Double.isInfinite(b)); continue; }
                assertTrue(b+1e-8>=a);
                assertTrue("Detour too large: "+a+" -> "+b,b<=a*localDetour+1e-8);
                if(a>0) worst=Math.max(worst,b/a);
            }
        }
        System.out.printf(Locale.ROOT,"CONE_RESULT %s sectors=%d vertices=%d dense_edges=%d cone_edges=%d reduction_pct=%.2f worst_cost_ratio=%.6f%n",
                label,sectors,dense.vertexSet().size(),dense.edgeSet().size(),sparse.edgeSet().size(),
                100.0*(dense.edgeSet().size()-sparse.edgeSet().size())/Math.max(1,dense.edgeSet().size()),worst);
        return worst;
    }
    /** Verify cone selection reduces connections on a large triangle while retaining its boundary sample set. */
    @Test public void largeTriangleReducesEdgesWithIdenticalSamples() throws Exception {
        compare("triangle",map(new String[]{"POLYGON ((0 0,400 0,0 400,0 0))"},new String[]{"PERCELEN"}),true);
    }
    /** Check shared connections and edge attribution across adjacent faces of different weights. */
    @Test public void weightedNeighbouringFacesPreserveCostsAndRegionOwnership() throws Exception {
        compare("weighted",map(new String[]{"POLYGON ((0 0,200 0,200 200,0 200,0 0))",
                "POLYGON ((200 0,400 0,400 200,200 200,200 0))"},new String[]{"PERCELEN","WATER"}),true);
    }
    /** Compare angular resolutions on a fixture where the choice of retained connections affects the detour. */
    @Test public void narrowerConesOfferAnAccuracyTradeoff() throws Exception {
        Path map=map(new String[]{"POLYGON ((0 0,200 0,200 200,0 200,0 0))",
                "POLYGON ((200 0,400 0,400 200,200 200,200 0))"},new String[]{"PERCELEN","WATER"});
        double ratio32=compare("weighted",map,true,32);
        double ratio64=compare("weighted",map,true,64);
        assertTrue(ratio64<=ratio32+1e-9);
    }
    /** Check that the cone graph preserves connectivity on narrow and holed test geometries. */
    @Test public void holesAndSkinnyTrianglesKeepReachability() throws Exception {
        compare("hole",map(new String[]{"POLYGON ((0 0,200 0,200 200,0 200,0 0),(50 50,50 100,100 100,100 50,50 50))"},new String[]{"PERCELEN"}),true);
        compare("skinny",map(new String[]{"POLYGON ((0 0,400 0,399 10,0 0))"},new String[]{"PERCELEN"}),true);
    }
    /** Check that the cone representation observes the building boundary restriction. */
    @Test public void buildingsKeepBoundaryOnlyRule() throws Exception {
        compare("building",map(new String[]{"POLYGON ((0 0,200 0,200 200,0 200,0 0))"},new String[]{"BAG_GEBOUWEN"}),false);
    }
    /** Compare routes across repeated cone builds and the hierarchy built from the sparse graph. */
    @Test public void hierarchyAndRepeatBuildAgreeOnSparseGraph() throws Exception {
        Path map=map(new String[]{"POLYGON ((0 0,200 0,0 200,0 0))"},new String[]{"PERCELEN"});
        var graph=GraphBuilder.buildConeTriangulationGraphFromGeoJSON(map.toString(),OPTIONS,SECTORS);
        var repeat=GraphBuilder.buildConeTriangulationGraphFromGeoJSON(map.toString(),OPTIONS,SECTORS);
        assertEquals(graph.vertexSet(),repeat.vertexSet()); assertEquals(graph.edgeSet().size(),repeat.edgeSet().size());
        for (RegionEdge edge:graph.edgeSet()) {
            var second=repeat.getEdge(graph.getEdgeSource(edge),graph.getEdgeTarget(edge)); assertNotNull(second);
            assertEquals(graph.getEdgeWeight(edge),repeat.getEdgeWeight(second),0);
        }
        var options=new ContractionHierarchy.Options(1,10000,100000,false,0,42);
        var hierarchy=ContractionHierarchy.prepare(graph,options);
        assertTrue(hierarchy.usesContractionHierarchy());
        List<Vertex> vertices=new ArrayList<>(graph.vertexSet());
        for(int i=0;i<Math.min(20,vertices.size());i++) {
            Vertex a=vertices.get(i),b=vertices.get(vertices.size()-i-1);
            assertEquals(new DijkstraShortestPath<>(graph).getPathWeight(a,b),hierarchy.findShortestPath(a,b).pathResult().cost,1e-8);
        }
        assertThrows(IllegalArgumentException.class,()->GraphBuilder.buildConeTriangulationGraphFromGeoJSON(map.toString(),OPTIONS,0));
    }
}
