package com.graduation.graph;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.graduation.model.ParsedGeoJSONData;
import com.graduation.model.Vertex;
import com.graduation.util.GeometryUtils;
import com.graduation.model.FaceRecord;
import com.graduation.model.TerrainAttributes;
import java.util.Locale;

public class GeoJSONParser {

    /** Assign the experiment's traversal penalty from the terrain layer and public-access label. */
    public static double assignWeight(String layerType, boolean publicAccess) {
        return assignWeight(layerType, publicAccess, TerrainAttributes.UNKNOWN);
    }

    /** Author-selected relative penalties, not calibrated installation prices. */
    public static double assignWeight(String layerType, boolean publicAccess, TerrainAttributes attributes) {
        String type = attributes.type().toLowerCase(Locale.ROOT).trim();
        double base = switch (layerType) {
            case "SPOREN" -> 15;
            case "BAG_GEBOUWEN" -> 500;
            case "WATER" -> switch (type) {
                case "greppel, droge sloot", "greppel/droge sloot", "droge sloot" -> 4;
                default -> 12;
            };
            case "ONBEGROEID" -> surfaceWeight(type, false);
            case "WEGEN" -> surfaceWeight(type, true);
            case "BEGROEID" -> vegetationWeight(type);
            case "PERCELEN" -> 1;
            default -> throw new IllegalArgumentException("Unknown layer type: " + layerType);
        };
        // Apply the access surcharge only to vegetated and unvegetated terrain.
        return base + (!publicAccess && (layerType.equals("BEGROEID") || layerType.equals("ONBEGROEID")) ? 4 : 0);
    }

    /** Look up the paving penalty for a road or unvegetated terrain surface. */
    private static double surfaceWeight(String type, boolean road) {
        return switch (type) {
            case "onverhard", "zand" -> road ? 2 : 1;
            case "open verharding" -> road ? 5 : 4;
            case "gesloten verharding" -> 8;
            case "half verhard" -> road ? 3 : 2;
            default -> road ? 8 : 4;
        };
    }

    /** Look up the traversal penalty for a vegetation class, with a fallback for unclassified terrain. */
    private static double vegetationWeight(String type) {
        return switch (type) {
            case "grasland agrarisch", "grasland overig", "grasland" -> 1.5;
            case "bouwland" -> 2;
            case "groenvoorziening" -> 2.5;
            case "struiken", "houtwal" -> 4;
            case "loofbos", "naaldbos", "gemengd bos", "bos", "fruitteelt", "boomteelt" -> 5;
            case "moeras", "rietland" -> 8;
            default -> 4;
        };
    }

    /** Read polygon features and their rings, terrain attributes and routing weights into face records. */
    public static ParsedGeoJSONData parseFeaturesFromGeoJSON(String filePath) throws IOException {
        ObjectMapper mapper = new ObjectMapper();
        System.out.println("Reading and parsing GeoJSON file: " + filePath);
        JsonNode root = mapper.readTree(new File(filePath));
        JsonNode features = root.get("features");

        if (features == null) {
            throw new IllegalArgumentException("Invalid GeoJSON: 'features' array missing.");
        }

        GeometryFactory gf = new GeometryFactory();
        List<FaceRecord> faceRecords = new ArrayList<>();

        for (JsonNode feature : features) {
            JsonNode props = feature.get("properties");
            JsonNode geomNode = feature.get("geometry");
            if (geomNode == null || props == null) continue;
            if (!"Polygon".equals(geomNode.get("type").asText())) continue;

            JsonNode rings = geomNode.get("coordinates");
            JsonNode outerRing = rings.get(0);

            // Extract boundary vertices (handling duplicated closing coordinate)
            List<List<Vertex>> faceRings = new ArrayList<>();
            List<Vertex> boundaryVertices = new ArrayList<>();
            int ringCount = outerRing.size();
            int effectiveCount = (ringCount > 0 && GeometryUtils.pointsEqual(
                    new Vertex(outerRing.get(0).get(0).asDouble(), outerRing.get(0).get(1).asDouble()),
                    new Vertex(outerRing.get(ringCount - 1).get(0).asDouble(), outerRing.get(ringCount - 1).get(1).asDouble())
            )) ? ringCount - 1 : ringCount;

            for (int i = 0; i < effectiveCount; i++) {
                double x = outerRing.get(i).get(0).asDouble();
                double y = outerRing.get(i).get(1).asDouble();
                boundaryVertices.add(new Vertex(x, y));
            }
            faceRings.add(boundaryVertices);

            for (int r = 1; r < rings.size(); r++) {
                JsonNode holeRing = rings.get(r);
                List<Vertex> holeVertices = GeometryUtils.ringNodeToVertexList(holeRing);
                faceRings.add(holeVertices);
            }

            LinearRing shell = GeometryUtils.ringNodeToLinearRing(gf, outerRing);
            LinearRing[] holes = new LinearRing[Math.max(0, rings.size() - 1)];
            for (int r = 1; r < rings.size(); r++) {
                holes[r - 1] = GeometryUtils.ringNodeToLinearRing(gf, rings.get(r));
            }
            Polygon poly = gf.createPolygon(shell, holes.length == 0 ? null : holes);

            int faceIndex = faceRecords.size();
            String id = props.has("id") ? props.get("id").asText() : "face_" + (faceIndex + 1);
            if (!props.path("layer_type").isTextual() || !props.path("openbaar").isBoolean())
                throw new IllegalArgumentException("Face " + id + " requires layer_type and boolean openbaar");
            String layerType = props.get("layer_type").asText();
            boolean openbaar = props.get("openbaar").asBoolean();
            TerrainAttributes attributes = TerrainAttributes.fromProperties(layerType, props);
            double faceWeightModifier = assignWeight(layerType, openbaar, attributes);
            faceRecords.add(new FaceRecord(poly, faceWeightModifier, id, boundaryVertices, faceRings,
                    layerType, attributes, openbaar));

            // Explicit hole rings are represented only inside their parent polygon.
            // If a hole is also present as a separate Polygon feature in the
            // GeoJSON, that feature is parsed independently in its own iteration.
        }


        String mode = root.path("experiment_weight_mode").asText("normal");
        if (!java.util.Set.of("normal", "equal", "inverse").contains(mode))
            throw new IllegalArgumentException("Unknown experiment weight mode: " + mode);
        if (!mode.equals("normal") && !faceRecords.isEmpty()) {
            double minimum = faceRecords.stream().mapToDouble(FaceRecord::getWeight).min().orElseThrow();
            double maximum = faceRecords.stream().mapToDouble(FaceRecord::getWeight).max().orElseThrow();
            List<FaceRecord> transformed = new ArrayList<>();
            for (FaceRecord face : faceRecords) transformed.add(new FaceRecord(face.getPolygon(),
                    mode.equals("equal") ? 1 : minimum + maximum - face.getWeight(), face.getId(),
                    face.getBoundary(), face.getRings(), face.getLayerType(), face.getTerrainAttributes(), face.isOpenbaar()));
            faceRecords = transformed;
        }
        return new ParsedGeoJSONData(gf, faceRecords);
    }
}
