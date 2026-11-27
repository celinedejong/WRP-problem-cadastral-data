/** AI generated Test class for the spatial data processor. */
package com.graduation.preprocessing;

import static org.junit.Assert.*;
import java.nio.file.*;
import java.util.*;
import org.junit.Test;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.io.WKTReader;
import com.fasterxml.jackson.databind.ObjectMapper;

public class SpatialDataProcessorTest {
    /** Parse a WKT fixture into a JTS geometry. */
    private Geometry shape(String wkt) throws Exception { return new WKTReader().read(wkt); }
    /** Build the labelled coverage from the synthetic layers using the requested simplification tolerance. */
    private List<SpatialDataProcessor.AttributePolygon> run(List<Geometry> buildings, List<Geometry> water,
            List<Geometry> parcels, List<Point> labels, double tolerance) {
        return SpatialDataProcessor.processLayers(List.of(), buildings, water, List.of(), List.of(), List.of(),
                parcels, labels, new GeometryFactory(), tolerance);
    }
    /** Sum the areas of result cells assigned to one source layer. */
    private double area(List<SpatialDataProcessor.AttributePolygon> cells, SpatialDataProcessor.LayerType type) {
        return cells.stream().filter(p -> p.type == type).mapToDouble(p -> p.geometry.getArea()).sum();
    }
    /** Check source precedence in overlapping areas and conservation of the total covered area. */
    @Test public void overlappingLayersRespectPriorityAndTotalArea() throws Exception {
        Geometry box = shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        Geometry building = shape("POLYGON ((3 3,7 3,7 7,3 7,3 3))");
        var cells = run(List.of(building), List.of(box), List.of(box), List.of(), 0);
        assertEquals(16, area(cells, SpatialDataProcessor.LayerType.BAG_GEBOUWEN), 1e-9);
        assertEquals(84, area(cells, SpatialDataProcessor.LayerType.WATER), 1e-9);
        assertEquals(0, area(cells, SpatialDataProcessor.LayerType.PERCELEN), 0);
    }
    /** Verify that overlay and simplification preserve gaps with no source coverage. */
    @Test public void uncoveredHolesStayEmpty() throws Exception {
        var cells = run(List.of(), List.of(), List.of(shape(
                "POLYGON ((0 0,10 0,10 10,0 10,0 0),(3 3,3 7,7 7,7 3,3 3))")), List.of(), 0.05);
        assertEquals(84, area(cells, SpatialDataProcessor.LayerType.PERCELEN), 1e-9);
    }
    /** Check that lower-priority boundaries do not leave artificial internal seams in a building. */
    @Test public void lowerPriorityCutsAndSliversDissolveIntoTheirBuilding() throws Exception {
        Geometry building = shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        var parcels = List.of(shape("POLYGON ((0 0,5 0,5 10,0 10,0 0))"),
                shape("POLYGON ((0 0,10 0,10 0.001,0 0))"));
        for (double tolerance : new double[] {0, 2}) {
            var cells = run(List.of(building), List.of(), parcels, List.of(), tolerance);
            assertEquals(1, cells.size());
            assertEquals(SpatialDataProcessor.LayerType.BAG_GEBOUWEN, cells.get(0).type);
            assertFalse(cells.get(0).isOpenbaar);
            assertTrue(building.equalsTopo(cells.get(0).geometry));
        }
    }
    /** Verify that neighbouring source features retain separate identities even when their attributes match. */
    @Test public void adjacentSourcesWithIdenticalAttributesStaySeparate() throws Exception {
        var buildings = List.of(shape("POLYGON ((0 0,5 0,5 10,0 10,0 0))"),
                shape("POLYGON ((5 0,10 0,10 10,5 10,5 0))"));
        var cells = run(buildings, List.of(), List.of(), List.of(), 0);
        assertEquals(2, cells.size());
        for (int i = 0; i < 2; i++) assertTrue(buildings.get(i).equalsTopo(cells.get(i).geometry));
    }
    /** Exercise the near-collinear hole fixture that can produce an invalid ring during union. */
    @Test public void dissolvingNearCollinearSliverAtHoleDoesNotCreateSelfIntersection() throws Exception {
        // Reduced from the actual failing owner group in test2. Both inputs are valid,
        // but JTS 1.20's fast coverage union produces a self-intersecting hole here.
        Geometry owner = shape("""
                POLYGON ((31290.532 393458.841, 31295.014 393477.339, 31307.714 393474.556,
                31307.7213 393474.5544, 31306.712 393470.275, 31305.335 393464.439,
                31303.894 393458.329, 31310.72 393456.796, 31312.144 393462.832,
                31313.521 393468.669, 31314.5597 393473.0715, 31318.465 393472.17,
                31314.13 393454.281, 31290.532 393458.841),
                (31293.402 393464.664, 31295.588 393464.119, 31295.633 393464.298,
                31301.951 393462.72, 31302.543 393465.092, 31303.135 393467.464,
                31300.105 393468.221, 31299.522 393465.889, 31296.235 393466.71,
                31296.186 393466.514, 31294 393467.059, 31293.402 393464.664),
                (31300.871 393471.677, 31303.892 393470.997, 31304.442 393473.444,
                31301.421 393474.124, 31300.871 393471.677))
                """);
        Geometry sliver = shape("POLYGON ((31295.633 393464.298, 31296.186 393466.514, "
                + "31296.235 393466.71, 31295.633 393464.298))");
        Geometry[] inputs = {owner, sliver};
        SpatialDataProcessor.validateCoverage(inputs, "regression inputs");
        assertFalse(org.locationtech.jts.coverage.CoverageUnion.union(inputs).isValid());
        Geometry merged = SpatialDataProcessor.dissolveOwnerCells(List.of(inputs));
        SpatialDataProcessor.validateCoverage(new Geometry[] {merged}, "regression result");
        assertTrue(merged instanceof Polygon);
        // The sliver partitions one original hole into two; neither void is filled.
        assertEquals(3, ((Polygon) merged).getNumInteriorRing());
        assertEquals(owner.getArea() + sliver.getArea(), merged.getArea(), 1e-8);
    }
    /** Check the separate output components of a source split by a higher-priority strip. */
    @Test public void higherPriorityStripKeepsDisconnectedOwnerPartsSeparate() throws Exception {
        Geometry water = shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        Geometry building = shape("POLYGON ((4 0,6 0,6 10,4 10,4 0))");
        Geometry parcel = shape("POLYGON ((0 0,10 0,10 5,0 5,0 0))");
        var cells = run(List.of(building), List.of(water), List.of(parcel), List.of(), 0);
        assertEquals(3, cells.size());
        assertEquals(2, cells.stream().filter(p -> p.type == SpatialDataProcessor.LayerType.WATER).count());
        assertEquals(80, area(cells, SpatialDataProcessor.LayerType.WATER), 1e-9);
        assertTrue(cells.stream().allMatch(p -> p.geometry instanceof Polygon));
    }
    /** Verify that dissolving surrounding cells preserves the higher-priority region inside their hole. */
    @Test public void dissolvingRetainsHoleOccupiedByHigherPrioritySource() throws Exception {
        Geometry water = shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        Geometry building = shape("POLYGON ((3 3,7 3,7 7,3 7,3 3))");
        Geometry parcel = shape("POLYGON ((0 0,5 0,5 10,0 10,0 0))");
        var cells = run(List.of(building), List.of(water), List.of(parcel), List.of(), 0);
        assertEquals(2, cells.size());
        var waterCell = cells.stream().filter(p -> p.type == SpatialDataProcessor.LayerType.WATER).findFirst().orElseThrow();
        assertEquals(1, ((Polygon) waterCell.geometry).getNumInteriorRing());
        assertEquals(84, waterCell.geometry.getArea(), 1e-9);
    }
    /** Simplify a shared winding boundary and check that neighbouring cells still meet and retain their labels. */
    @Test public void sharedZigzagSimplifiesTogetherAndAttributesSurvive() throws Exception {
        Geometry water = shape("POLYGON ((0 0,5 0,5.02 2,4.98 4,5.02 6,4.98 8,5 10,0 10,0 0))");
        Geometry parcel = shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        var labels = List.of((Point) shape("POINT (2 5)"));
        var before = run(List.of(), List.of(water), List.of(parcel), labels, 0);
        var after = run(List.of(), List.of(water), List.of(parcel), labels, 0.5);
        assertEquals(before.size(), after.size());
        assertTrue(after.stream().mapToInt(p -> p.geometry.getNumPoints()).sum()
                < before.stream().mapToInt(p -> p.geometry.getNumPoints()).sum());
        for (int i = 0; i < before.size(); i++) {
            assertEquals(before.get(i).type, after.get(i).type);
            assertEquals(before.get(i).isOpenbaar, after.get(i).isOpenbaar);
        }
        assertTrue(after.stream().allMatch(p -> p.isOpenbaar));
        SpatialDataProcessor.validateCoverage(after.stream().map(p -> p.geometry).toArray(Geometry[]::new), "test");
        assertEquals(100, after.stream().mapToDouble(p -> p.geometry.getArea()).sum(), 1e-9);
    }
    /** Check that a repairable source geometry produces a valid coverage after preprocessing. */
    @Test public void invalidSourceIsRepairedBeforeCoverageConstruction() throws Exception {
        var cells = run(List.of(), List.of(shape("POLYGON ((0 0,4 4,0 4,4 0,0 0))")), List.of(), List.of(), 0);
        assertEquals(8, area(cells, SpatialDataProcessor.LayerType.WATER), 1e-9);
    }
    /** Verify correct source assignment for a narrow cell whose interior point is sensitive to rounding. */
    @Test public void narrowCellKeepsInteriorPointAndLayer() throws Exception {
        var cells = run(List.of(shape("POLYGON ((160000 374000,160001 374000.0001,160001 374000,160000 374000))")),
                List.of(), List.of(), List.of(), 0);
        assertEquals(1, cells.size());
        assertEquals(SpatialDataProcessor.LayerType.BAG_GEBOUWEN, cells.get(0).type);
    }
    /** Exercise coverage checks on overlapping cells and inconsistent shared boundaries. */
    @Test public void validationRejectsOverlapAndMismatchedSharedEdges() throws Exception {
        Geometry a = shape("POLYGON ((0 0,5 0,5 5,0 5,0 0))");
        Geometry overlap = shape("POLYGON ((4 0,10 0,10 5,4 5,4 0))");
        Geometry mismatch = shape("POLYGON ((5 0,10 0,10 5,5 5,5 2,5 0))");
        assertThrows(IllegalStateException.class, () -> SpatialDataProcessor.validateCoverage(new Geometry[]{a, overlap}, "test"));
        assertThrows(IllegalStateException.class, () -> SpatialDataProcessor.validateCoverage(new Geometry[]{a, mismatch}, "test"));
    }
    /** Verify error handling for invalid simplification settings and geometries that collapse. */
    @Test public void toleranceAndCollapsedInputsFailClearly() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> run(List.of(), List.of(), List.of(), List.of(), -1));
        Geometry collapsed = shape("POLYGON ((0 0,1 0,2 0,0 0))");
        assertThrows(IllegalArgumentException.class, () -> run(List.of(), List.of(collapsed), List.of(), List.of(), 0));
        assertTrue(run(List.of(), List.of(), List.of(), List.of(), 0.05).isEmpty());
    }
    /** Read the exported coverage and check its geometry and terrain labels. */
    @Test public void exportPreservesGeometryAndLabels() throws Exception {
        var cells = run(List.of(), List.of(), List.of(shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))")), List.of(), 0.05);
        Path output = Files.createTempFile("coverage-test-", ".geojson");
        try {
            SpatialDataProcessor.saveToGeoJSON(cells, output, 0.05);
            var json = new ObjectMapper().readTree(Files.readString(output));
            assertEquals(cells.size(), json.path("features").size());
            assertEquals("PERCELEN", json.path("features").get(0).path("properties").path("layer_type").asText());
            assertTrue(json.path("features").get(0).path("properties").path("openbaar").asBoolean());
        } finally { Files.delete(output); }
    }
    /** Overlay the seven polygonal layers and check their precedence in the result. */
    @Test public void allSevenLayersUseTheirDeclaredPriority() throws Exception {
        Geometry box = shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        for (int highest = 1; highest < 7; highest++) {
            List<List<Geometry>> layers = new ArrayList<>();
            for (int i = 0; i < 7; i++) layers.add(i >= highest ? List.of(box) : List.of());
            var cells = SpatialDataProcessor.processLayers(layers.get(0), layers.get(1), layers.get(2),
                    layers.get(3), layers.get(4), layers.get(5), layers.get(6), List.of(), new GeometryFactory(), 0);
            assertEquals(100, area(cells, SpatialDataProcessor.LayerType.values()[highest]), 1e-9);
        }
        var tracks = SpatialDataProcessor.processLayers(List.of(shape("LINESTRING (0 5,10 5)")),
                List.of(box), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), new GeometryFactory(), 0);
        assertTrue(area(tracks, SpatialDataProcessor.LayerType.SPOREN) > 50);
        assertEquals(50, area(tracks, SpatialDataProcessor.LayerType.BAG_GEBOUWEN), 1e-9);
        assertTrue(tracks.stream().noneMatch(p -> p.isOpenbaar));
    }
    /** Check public-access classification per cell, including points on its boundary. */
    @Test public void publicLabelsApplyPerCellIncludingBoundary() throws Exception {
        Geometry water = shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        Geometry parcel = shape("POLYGON ((5 0,10 0,10 10,5 10,5 0))");
        var cells = run(List.of(), List.of(water), List.of(parcel), List.of((Point)shape("POINT (2 5)")), 0.05);
        assertEquals(2, cells.size());
        assertEquals(1, cells.stream().filter(p -> p.isOpenbaar).count());
        var boundary = run(List.of(), List.of(water), List.of(parcel), List.of((Point)shape("POINT (5 5)")), 0.05);
        assertTrue(boundary.stream().allMatch(p -> p.isOpenbaar));
    }

    /** Trace terrain attributes through source loading, overlay, simplification, export and reloading. */
    @Test public void terrainSurvivesLoadingOverlaySimplificationExportAndParsing() throws Exception {
        Path source = Files.createTempFile("terrain-source-", ".geojson");
        Path output = Files.createTempFile("terrain-output-", ".geojson");
        try {
            Files.writeString(source, """
                {"type":"FeatureCollection","features":[{"type":"Feature",
                "properties":{"class":"grasland overig","plus-fysiekVoorkomen":"waardeOnbekend"},
                "geometry":{"type":"Polygon","coordinates":[[[0,0],[10,0],[10,10],[0,10],[0,0]]]}}]}
                """);
            var vegetation = SpatialDataProcessor.loadGeometries(source);
            var parcels = List.of(shape("POLYGON ((5 0,10 0,10 10,5 10,5 0))"));
            var cells = SpatialDataProcessor.processLayers(List.of(), List.of(), List.of(), vegetation,
                    List.of(), List.of(), parcels, List.of((Point)shape("POINT (2 5)")), new GeometryFactory(), 0.5);
            assertEquals(2, cells.size());
            SpatialDataProcessor.saveToGeoJSON(cells, output, 0.5);
            var faces = com.graduation.graph.GeoJSONParser.parseFeaturesFromGeoJSON(output.toString()).getFaces();
            assertEquals(2, faces.size());
            assertEquals(1, faces.stream().filter(f -> f.isOpenbaar()).count());
            for (var face : faces) {
                assertEquals("BEGROEID", face.getLayerType());
                assertEquals("grasland overig", face.getTerrainAttributes().type());
                assertEquals("", face.getTerrainAttributes().detail());
                assertEquals(face.isOpenbaar() ? 1.5 : 5.5, face.getWeight(), 0);
            }
        } finally { Files.deleteIfExists(source); Files.deleteIfExists(output); }
    }
}
