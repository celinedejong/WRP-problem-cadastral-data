/** AI generated Test class for sampling statistics. */
package com.graduation.experiment;

import com.graduation.graph.GraphBuilder;
import com.graduation.model.*;
import org.jgrapht.Graph;
import org.junit.Test;
import org.locationtech.jts.geom.*;
import java.util.*;
import static org.junit.Assert.*;

public class SamplingStatisticsTest {
    /** Create a weighted triangular face of the requested height for a controlled sampling case. */
    private FaceRecord triangle(String id, double weight, double height) {
        List<Vertex> ring=List.of(new Vertex(0,0),new Vertex(200,0),new Vertex(100,height));
        Polygon polygon=new GeometryFactory().createPolygon(new Coordinate[]{new Coordinate(0,0),new Coordinate(200,0),new Coordinate(100,height),new Coordinate(0,0)});
        return new FaceRecord(polygon,weight,id,ring,List.of(ring),"PERCELEN");
    }
    /** Build the graph fixture using the supplied adaptive sampling options. */
    @SuppressWarnings("unchecked")
    private Graph<Vertex,RegionEdge> build(GraphBuilder.AdaptiveOptions options) throws Exception {
        var method=GraphBuilder.class.getDeclaredMethod("buildAdaptiveGraph",List.class,GraphBuilder.AdaptiveOptions.class,boolean.class);
        method.setAccessible(true);
        return (Graph<Vertex,RegionEdge>)method.invoke(null,List.of(triangle("a",1,Math.sqrt(3)*100),triangle("b",10,-Math.sqrt(3)*100)),options,false);
    }
    /** Check measured spacing on a known triangle and verify that collecting statistics preserves the graph. */
    @Test public void knownTriangleSpacingAndUnchangedGraph() throws Exception {
        var options=new GraphBuilder.AdaptiveOptions(0.25,200,25,200,16,96,false);
        var plain=build(options);
        options.collectSamplingStatistics=true;
        var observed=build(options);
        var stats=options.samplingStatistics;
        assertEquals(5,stats.get("segments_sampled"),0);
        assertEquals(30,stats.get("gap_m_count"),0);
        assertEquals(25,stats.get("gap_m_min"),1e-8);
        assertEquals(37.5,stats.get("gap_m_median"),1e-8);
        assertEquals(37.5,stats.get("gap_m_max"),1e-8);
        assertEquals(100,stats.get("endpoint_offsets_floor_pct"),0);
        assertEquals(100,stats.get("refinement_floor_only_pct"),0);
        assertEquals(plain.vertexSet(),observed.vertexSet());
        assertEquals(plain.edgeSet().size(),observed.edgeSet().size());
        for(var edge:plain.edgeSet()) {
            var other=observed.getEdge(plain.getEdgeSource(edge),plain.getEdgeTarget(edge));
            assertNotNull(other); assertEquals(plain.getEdgeWeight(edge),observed.getEdgeWeight(other),0);
        }
    }
    /** Exercise short-segment statistics and loading metadata written before sampling telemetry was available. */
    @Test public void shortSegmentsExcludedAndOldMetadataReadable() throws Exception {
        var options=new GraphBuilder.AdaptiveOptions(0.25,400,101,200,16,96,false);
        options.collectSamplingStatistics=true; build(options);
        assertEquals(5,options.samplingStatistics.get("segments_short_skipped"),0);
        assertEquals(0,options.samplingStatistics.get("gap_m_count"),0);
        assertFalse(options.samplingStatistics.containsKey("gap_m_mean"));
        var m=new ExperimentFiles.Metadata(ExperimentFiles.VERSION,ExperimentFiles.variants().get(0),"a","b",null,null,1,0,0L,0,0,null,0,0,0,0);
        var tree=ExperimentFiles.JSON.valueToTree(m);
        ((com.fasterxml.jackson.databind.node.ObjectNode)tree).remove("sampling");
        assertNull(ExperimentFiles.JSON.treeToValue(tree,ExperimentFiles.Metadata.class).sampling());
        var saved=m.withSampling(options.samplingStatistics);
        assertEquals(saved,ExperimentFiles.JSON.readValue(ExperimentFiles.JSON.writeValueAsString(saved),ExperimentFiles.Metadata.class));
    }
    /** Inspect the generated workbook for the worksheet containing the sampling diagnostics. */
    @Test public void workbookContainsSamplingSheet() throws Exception {
        var options=new GraphBuilder.AdaptiveOptions(0.25,200,25,200,16,96,false);
        options.collectSamplingStatistics=true; build(options);
        var m=new ExperimentFiles.Metadata(ExperimentFiles.VERSION,ExperimentFiles.variants().get(0),"a","b",null,null,1,0,0L,0,0,null,0,0,0,0).withSampling(options.samplingStatistics);
        var dir=java.nio.file.Files.createTempDirectory("sampling-workbook-");
        var path=dir.resolve("result.xlsx");
        try {
            ExperimentWorkbook.write(path,"test",new ExperimentFiles.PairSet(ExperimentFiles.VERSION,0,42,"test",List.of()),
                List.of(new SingleGraphExperiment.Result(m,List.of(),null,0,null,
                    SingleGraphExperiment.DEFAULT_REPEATS,SingleGraphExperiment.DEFAULT_WARMUP)));
            try(var zip=new java.util.zip.ZipFile(path.toFile())) {
                String xml=new String(zip.getInputStream(zip.getEntry("xl/worksheets/sheet5.xml")).readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
                assertTrue(xml.contains("gap_m_median")); assertTrue(xml.contains("37.5"));
                assertTrue(xml.contains("endpoint_offsets_floor_pct"));
            }
        } finally { java.nio.file.Files.deleteIfExists(path); java.nio.file.Files.deleteIfExists(dir); }
    }
}
