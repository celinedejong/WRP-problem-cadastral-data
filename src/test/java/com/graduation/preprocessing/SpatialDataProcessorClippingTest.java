/** AI generatedTest class for the spatial data processor clipping. */
package com.graduation.preprocessing;

import static org.junit.Assert.*;
import java.nio.file.*;
import java.util.*;
import org.junit.Test;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.coverage.CoverageUnion;
import com.fasterxml.jackson.databind.ObjectMapper;

public class SpatialDataProcessorClippingTest {
    /** Parse a WKT geometry for the clipping fixture. */
    private Geometry shape(String wkt) throws Exception { return new WKTReader().read(wkt); }
    /** Return the ten-metre square used as the clipping extent. */
    private Geometry box() throws Exception { return shape("POLYGON ((0 0,10 0,10 10,0 10,0 0))"); }
    /** Process the supplied fixture layers with the test boundary and simplification tolerance. */
    private List<SpatialDataProcessor.AttributePolygon> run(List<Geometry> tracks, List<Geometry> water,
            List<Geometry> parcels, List<Point> labels, double tolerance) throws Exception {
        return SpatialDataProcessor.processLayers(tracks, List.of(), water, List.of(), List.of(), List.of(),
                parcels, labels, new GeometryFactory(), tolerance, box());
    }
    /** Check that clipping retains interior area and discards features contributing only outside or touching geometry. */
    @Test public void clipsCrossingObjectsAndDiscardsOutsideAndBoundaryTouches() throws Exception {
        var water = shape("POLYGON ((-5 -5,5 -5,5 15,-5 15,-5 -5))");
        water.setUserData(new ObjectMapper().readTree("{\"class\":\"waterloop\"}"));
        var parcels = List.of(shape("POLYGON ((-5 -5,15 -5,15 15,-5 15,-5 -5))"),
                shape("POLYGON ((10 2,12 2,12 4,10 4,10 2))"),
                shape("POLYGON ((20 20,30 20,30 30,20 30,20 20))"));
        var cells = run(List.of(), List.of(water), parcels, List.of((Point)shape("POINT (2 5)")), 2);
        assertEquals(100, cells.stream().mapToDouble(c -> c.geometry.getArea()).sum(), 1e-9);
        assertEquals(50, cells.stream().filter(c -> c.type == SpatialDataProcessor.LayerType.WATER)
                .mapToDouble(c -> c.geometry.getArea()).sum(), 1e-9);
        assertTrue(cells.stream().allMatch(c -> c.isOpenbaar));
        assertTrue(cells.stream().filter(c -> c.type == SpatialDataProcessor.LayerType.WATER)
                .allMatch(c -> c.terrainAttributes.type().equals("waterloop")));
        for (var cell : cells) assertTrue(box().covers(cell.geometry));
        SpatialDataProcessor.validateCoverage(cells.stream().map(c -> c.geometry).toArray(Geometry[]::new), "clipped");
    }
    /** Check that a railway buffer can contribute area even when its centreline lies outside the study boundary. */
    @Test public void railwayBufferIsClippedEvenWhenCentrelineIsOutside() throws Exception {
        var cells = run(List.of(shape("LINESTRING (-5 -1,15 -1)")), List.of(), List.of(), List.of(), 2);
        assertEquals(15, cells.stream().mapToDouble(c -> c.geometry.getArea()).sum(), 1e-9);
        for (var cell : cells) { assertTrue(box().covers(cell.geometry)); assertFalse(cell.isOpenbaar); }
    }
    /** Verify that inputs without positive area inside the boundary give an empty coverage. */
    @Test public void allOutsideOrTouchingProducesEmptyCoverage() throws Exception {
        var cells = run(List.of(), List.of(), List.of(
                shape("POLYGON ((10 2,12 2,12 4,10 4,10 2))"),
                shape("POLYGON ((10 10,12 10,12 12,10 12,10 10))")), List.of(), 2);
        assertTrue(cells.isEmpty());
    }
    /** Exercise mixed-dimensional intersections and access labels outside the study extent. */
    @Test public void mixedIntersectionKeepsOnlyAreaAndOutsideLabelsDoNotApply() throws Exception {
        var water = shape("MULTIPOLYGON (((-1 -1,5 -1,5 5,-1 5,-1 -1)),((10 7,12 7,12 9,10 9,10 7)))");
        var cells = run(List.of(), List.of(water), List.of(), List.of((Point)shape("POINT (-0.5 2)")), 0);
        assertEquals(25, cells.stream().mapToDouble(c -> c.geometry.getArea()).sum(), 1e-9);
        assertTrue(cells.stream().noneMatch(c -> c.isOpenbaar));
    }
    /** Check that simplifying clipped cells preserves the outer study footprint and interior holes. */
    @Test public void simplificationPreservesFootprintAndHoles() throws Exception {
        var parcel = shape("POLYGON ((-2 -2,12 -2,12 12,-2 12,-2 -2),(7 7,7 8,8 8,8 7,7 7))");
        var water = shape("POLYGON ((-2 -2,5 -2,5 0,5.1 2,4.9 4,5.1 6,5 10,5 12,-2 12,-2 -2))");
        Geometry[] before = run(List.of(), List.of(water), List.of(parcel), List.of(), 0).stream()
                .map(c -> c.geometry).toArray(Geometry[]::new);
        Geometry[] after = run(List.of(), List.of(water), List.of(parcel), List.of(), 2).stream()
                .map(c -> c.geometry).toArray(Geometry[]::new);
        assertTrue(CoverageUnion.union(before).equalsTopo(CoverageUnion.union(after)));
        assertTrue(SpatialDataProcessor.uniqueVertices(after) < SpatialDataProcessor.uniqueVertices(before));
    }
    /** Test parsing and validation of the study rectangle and projected coordinate system. */
    @Test public void boundaryFileValidatesBoundsAndCrs() throws Exception {
        Path file = Files.createTempFile("clip-boundary", ".json");
        try {
            Files.writeString(file, "{\"crs\":\"EPSG:28992\",\"minX\":29797,\"minY\":392522,\"maxX\":32413,\"maxY\":394146}");
            var boundary = SpatialDataProcessor.loadBoundary(file);
            assertEquals(new Envelope(29797,32413,392522,394146), boundary.getEnvelopeInternal());
            for (String invalid : List.of("{}", "null",
                    "{\"crs\":\"EPSG:4326\",\"minX\":0,\"minY\":0,\"maxX\":10,\"maxY\":10}",
                    "{\"crs\":\"EPSG:28992\",\"minX\":10,\"minY\":0,\"maxX\":0,\"maxY\":10}",
                    "{\"crs\":\"EPSG:28992\",\"minX\":0,\"minY\":0,\"maxX\":0,\"maxY\":10}",
                    "{\"crs\":\"EPSG:28992\",\"minX\":\"0\",\"minY\":0,\"maxX\":10,\"maxY\":10}")) {
                Files.writeString(file, invalid);
                assertThrows(IllegalArgumentException.class, () -> SpatialDataProcessor.loadBoundary(file));
            }
        } finally { Files.delete(file); }
        assertNull(SpatialDataProcessor.loadBoundary(file));
    }
}
