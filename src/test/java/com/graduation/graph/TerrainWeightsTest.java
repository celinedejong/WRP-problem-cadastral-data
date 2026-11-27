/** Test class for the terrain weights. */
package com.graduation.graph;

import com.graduation.model.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Test;
import org.locationtech.jts.io.WKTReader;
import org.locationtech.jts.geom.Polygon;
import java.util.List;
import java.nio.file.*;
import static org.junit.Assert.*;

public class TerrainWeightsTest {
    /** Compare terrain penalties and the public-access surcharge against the fixture's expected values. */
    @Test public void proposedWeightsAndOriginalAccessScope() {
        Object[][] cases = {
            {"ONBEGROEID", "onverhard", 1.0}, {"ONBEGROEID", "zand", 1.0},
            {"ONBEGROEID", "open verharding", 4.0}, {"ONBEGROEID", "gesloten verharding", 8.0},
            {"ONBEGROEID", "erf", 4.0}, {"ONBEGROEID", "half verhard", 2.0},
            {"BEGROEID", "grasland overig", 1.5}, {"BEGROEID", "bouwland", 2.0},
            {"BEGROEID", "groenvoorziening", 2.5}, {"BEGROEID", "houtwal", 4.0},
            {"BEGROEID", "loofbos", 5.0}, {"BEGROEID", "fruitteelt", 5.0},
            {"BEGROEID", "moeras", 8.0}, {"BEGROEID", "rietland", 8.0},
            {"WEGEN", "onverhard", 2.0}, {"WEGEN", "open verharding", 5.0},
            {"WEGEN", "gesloten verharding", 8.0}, {"WEGEN", "half verhard", 3.0},
            {"WATER", "greppel, droge sloot", 4.0}, {"WATER", "waterloop", 12.0},
            {"SPOREN", "trein", 15.0}, {"BAG_GEBOUWEN", "", 500.0}, {"PERCELEN", "", 5.0},
            {"BEGROEID", "", 4.0}, {"ONBEGROEID", "unknown", 4.0}, {"WEGEN", "", 8.0}
        };
        for (Object[] c : cases) {
            String layer = (String)c[0];
            var attributes = new TerrainAttributes((String)c[1], "", "");
            double expected = (double)c[2];
            assertEquals(layer + ": " + c[1], expected, GeoJSONParser.assignWeight(layer, true, attributes), 0);
            assertEquals(expected + (layer.equals("BEGROEID") || layer.equals("ONBEGROEID") ? 4 : 0),
                    GeoJSONParser.assignWeight(layer, false, attributes), 0);
        }
        assertThrows(IllegalArgumentException.class, () -> GeoJSONParser.assignWeight("invalid", true));
    }

    /** Check classification aliases and distinguish water types when reading source properties. */
    @Test public void sourceAliasesAndWaterClassificationRemainDistinct() throws Exception {
        var json = new ObjectMapper();
        var properties = json.readTree("""
            {"fysiek_voorkomen":"open verharding", "plus_fysiek_voorkomen":"tegels",
             "functie":"voetpad", "type":"waterloop", "plus_type":"sloot"}
            """);
        assertEquals(new TerrainAttributes("open verharding", "tegels", "voetpad"),
                TerrainAttributes.fromProperties("WEGEN", properties));
        assertEquals("waterloop", TerrainAttributes.fromProperties("WATER", properties).type());
        assertEquals("sloot", TerrainAttributes.fromProperties("WATER", properties).detail());
        assertEquals(12, GeoJSONParser.assignWeight("WATER", true,
                TerrainAttributes.fromProperties("WATER", properties)), 0);
    }

    /** Verify triangles inherit their parent terrain attributes and public-access label. */
    @Test public void triangulationRetainsTerrainAndOpenbaar() throws Exception {
        var polygon = (Polygon)new WKTReader().read("POLYGON ((0 0,10 0,10 10,0 10,0 0))");
        var attributes = new TerrainAttributes("grasland overig", "", "");
        var face = new FaceRecord(polygon, 1.5, "grass", List.of(), List.of(), "BEGROEID", attributes, true);
        var triangles = GraphBuilder.triangulateFaces(List.of(face));
        assertFalse(triangles.isEmpty());
        for (var triangle : triangles) {
            assertEquals(attributes, triangle.getTerrainAttributes());
            assertTrue(triangle.isOpenbaar());
            assertEquals(1.5, triangle.getWeight(), 0);
        }
    }

    /** Check that changing the weighting mode preserves the underlying terrain and access attributes. */
    @Test public void experimentalModesRetainFaceAttributes() throws Exception {
        Path file = Files.createTempFile("terrain-modes-", ".geojson");
        try {
            for (String mode : List.of("normal", "equal", "inverse")) {
                Files.writeString(file, """
                    {"type":"FeatureCollection","experiment_weight_mode":"%s","features":[
                    {"properties":{"layer_type":"BEGROEID","openbaar":true,"terrain_type":"grasland overig",
                    "terrain_detail":"detail","function":""},"geometry":{"type":"Polygon",
                    "coordinates":[[[0,0],[10,0],[10,10],[0,10],[0,0]]]}}]}
                    """.formatted(mode));
                var face = GeoJSONParser.parseFeaturesFromGeoJSON(file.toString()).getFaces().getFirst();
                assertEquals("grasland overig", face.getTerrainAttributes().type());
                assertEquals("detail", face.getTerrainAttributes().detail());
                assertTrue(face.isOpenbaar());
                assertEquals(mode.equals("equal") ? 1 : 1.5, face.getWeight(), 0);
            }
        } finally { Files.deleteIfExists(file); }
    }
}
