/** Commented and debugged greatly by AI to handle the processing of spatial data, but checked for correctness. */
package com.graduation.preprocessing;

import com.graduation.io.DataLayout;
import com.graduation.model.TerrainAttributes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.locationtech.jts.coverage.CoverageSimplifier;
import org.locationtech.jts.coverage.CoverageValidator;
import org.locationtech.jts.coverage.CoverageUnion;
import org.locationtech.jts.geom.*;
import org.locationtech.jts.geom.prep.PreparedGeometry;
import org.locationtech.jts.geom.prep.PreparedGeometryFactory;
import org.locationtech.jts.geom.util.GeometryFixer;
import org.locationtech.jts.geom.util.PolygonExtracter;
import org.locationtech.jts.index.strtree.STRtree;
import org.locationtech.jts.io.geojson.GeoJsonReader;
import org.locationtech.jts.io.geojson.GeoJsonWriter;
import org.locationtech.jts.operation.overlayng.UnaryUnionNG;
import org.locationtech.jts.operation.overlayng.OverlayNG;
import org.locationtech.jts.operation.overlayng.OverlayNGRobust;
import org.locationtech.jts.operation.polygonize.Polygonizer;
import org.locationtech.jts.precision.GeometryPrecisionReducer;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

/** Build one labelled coverage, then simplify its shared edges together (JTS 1.20).
 * Input coordinates must already be Dutch RD New (EPSG:28992), in metres.
 */
public final class SpatialDataProcessor {
    public static final double GRID_SIZE = 0.0001;
    public static final double DEFAULT_TOLERANCE_METRES = 3;
    private static final double MAX_FOOTPRINT_DIFFERENCE_M2 = 0.1;
    public static final PrecisionModel PRECISION = new PrecisionModel(1 / GRID_SIZE);
    // Floating factory keeps interior points off the rounding grid. Overlay uses PRECISION explicitly.
    private static final GeometryFactory FACTORY = new GeometryFactory(new PrecisionModel(), 28992);
    private static final ObjectMapper JSON = new ObjectMapper();

    /** Declaration order is priority: first wins. */
    public enum LayerType { SPOREN, BAG_GEBOUWEN, WATER, BEGROEID, ONBEGROEID, WEGEN, PERCELEN }

    public static final class AttributePolygon {
        public final Geometry geometry;
        public final LayerType type;
        public final boolean isOpenbaar;
        public final TerrainAttributes terrainAttributes;

        /** Associate an area with its source layer, public-access label and terrain attributes. */
        public AttributePolygon(Geometry geometry, LayerType type, boolean isOpenbaar) {
            this(geometry, type, isOpenbaar, TerrainAttributes.UNKNOWN);
        }

        /** Associate an area with its source layer, public-access label and terrain attributes. */
        public AttributePolygon(Geometry geometry, LayerType type, boolean isOpenbaar, TerrainAttributes terrainAttributes) {
            this.terrainAttributes = terrainAttributes;
            this.geometry = geometry;
            this.type = type;
            this.isOpenbaar = isOpenbaar;
        }
    }

    private record Source(Geometry geometry, PreparedGeometry prepared, LayerType type, int order, TerrainAttributes terrainAttributes) {}
    private record MergeKey(int sourceOrder, boolean isOpenbaar) {}

    /** Prevent instantiation of this class of static operations. */
    private SpatialDataProcessor() {}

    /**
     * Each tolerance in the experiment starts from the same labelled coverage (sections 3.2 and 5.2).
     * Simplifying the coverage together gives adjacent regions the same simplified boundary.
     * Applying 1, 3 and 5 metres independently also avoids carrying rounding or vertex removal
     * from one tolerance into the next.
     */
    public static void prepareExperimentMaps(DataLayout layout, Path directory) throws Exception {
        Files.createDirectories(directory);
        for (int tolerance : new int[] {1, 3, 5})
            if (Files.exists(directory.resolve("map_t" + tolerance + ".geojson")))
                throw new IllegalStateException("Experiment maps already exist; do not overwrite prepared inputs");
        Geometry studyArea = loadBoundary(layout.spatialInput().resolve("boundary.json"));
        long start = System.nanoTime();
        String[] names = {"spoor", "gebouwen", "water", "begroeid", "onbegroeid", "weg", "perceel"};
        List<List<Geometry>> layers = new ArrayList<>();
        for (String name : names) layers.add(loadGeometries(layout.spatialInput().resolve(name + ".geojson")));
        List<Point> labels = new ArrayList<>();
        for (Geometry geometry : loadGeometries(layout.spatialInput().resolve("openbaar.geojson"))) {
            if (!(geometry instanceof Point point)) throw new IllegalArgumentException("Expected public-access points");
            labels.add(point);
        }
        var original = processLayers(layers.get(0), layers.get(1), layers.get(2), layers.get(3),
                layers.get(4), layers.get(5), layers.get(6), labels, FACTORY, 0, studyArea);
        double coverageMs = (System.nanoTime() - start) / 1e6;
        Geometry[] geometry = original.stream().map(p -> p.geometry).toArray(Geometry[]::new);
        int before = uniqueVertices(geometry);
        for (int tolerance : new int[] {1, 3, 5}) {
            long simplifyStart = System.nanoTime();
            CoverageSimplifier simplifier = new CoverageSimplifier(geometry);
            simplifier.setRemovableRingSizeFactor(0);
            Geometry[] simplified = studyArea == null ? simplifier.simplify(tolerance)
                    : simplifier.simplify(tolerance, 0); // Preserve the clipped footprint.
            validateWithinBoundary(simplified, studyArea);
            validateCoverage(simplified, "Experiment tolerance " + tolerance);
            double simplifyMs = (System.nanoTime() - simplifyStart) / 1e6;
            List<AttributePolygon> cells = new ArrayList<>();
            for (int i = 0; i < simplified.length; i++)
                cells.add(new AttributePolygon(simplified[i], original.get(i).type, original.get(i).isOpenbaar, original.get(i).terrainAttributes));
            Path output = directory.resolve("map_t" + tolerance + ".geojson");
            saveToGeoJSON(cells, output, tolerance);
            ObjectNode root = (ObjectNode) JSON.readTree(output.toFile());
            root.put("boundary_vertices_before", before);
            root.put("boundary_vertices_after", uniqueVertices(simplified));
            root.put("removed_vertices", before - uniqueVertices(simplified));
            root.put("coverage_computation_ms", coverageMs);
            root.put("simplification_ms", simplifyMs);
            JSON.writerWithDefaultPrettyPrinter().writeValue(output.toFile(), root);
        }
    }

    /** Count distinct boundary coordinates across geometries, counting shared vertices only once. */
    public static int uniqueVertices(Geometry[] geometries) {
        Set<Coordinate> coordinates = new HashSet<>();
        for (Geometry geometry : geometries) for (Coordinate coordinate : geometry.getCoordinates())
            coordinates.add(new Coordinate(coordinate.x, coordinate.y));
        return coordinates.size();
    }

    /** Inputs: Data/region/spatial_input. Output: Data/region/map_region_toleranceNm.geojson. */
    public static void main(String[] args) throws Exception {
        if (Arrays.asList(args).contains("--help")) {
            System.out.println("SpatialDataProcessor --region REGION --tolerance METRES [--data-root PATH]");
            return;
        }
        var options = DataLayout.arguments(args, Set.of("region", "dataset", "data-root", "tolerance"));
        DataLayout layout = DataLayout.from(options);
        Path directory = layout.spatialInput();
        Geometry studyArea = loadBoundary(directory.resolve("boundary.json"));
        double tolerance = Double.parseDouble(options.getOrDefault("tolerance", Double.toString(DEFAULT_TOLERANCE_METRES)));
        Path output = layout.processedMap(tolerance);
        checkTolerance(tolerance);
        String[] names = {"spoor", "gebouwen", "water", "begroeid", "onbegroeid", "weg", "perceel", "openbaar"};
        for (String name : names) {
            Path input = directory.resolve(name + ".geojson");
            if (input.toAbsolutePath().normalize().equals(output.toAbsolutePath().normalize())
                    || (Files.exists(output) && Files.isSameFile(input, output))) {
                throw new IllegalArgumentException("Output must not overwrite an input dataset: " + input);
            }
        }
        System.out.println("Reading GeoJSON datasets...");
        List<List<Geometry>> layers = new ArrayList<>();
        for (int i = 0; i < 7; i++) layers.add(loadGeometries(directory.resolve(names[i] + ".geojson")));
        List<Point> labels = new ArrayList<>();
        for (Geometry geometry : loadGeometries(directory.resolve("openbaar.geojson"))) {
            if (geometry instanceof Point point) labels.add(point);
            else throw new IllegalArgumentException("openbaar.geojson must contain Point geometries");
        }
        List<AttributePolygon> coverage = processLayers(layers.get(0), layers.get(1), layers.get(2),
                layers.get(3), layers.get(4), layers.get(5), layers.get(6), labels, FACTORY, tolerance, studyArea);
        saveToGeoJSON(coverage, output, tolerance);
        System.out.printf("Wrote %,d coverage cells to %s%n", coverage.size(), output);
    }

    /** Compatibility overload; the processor consistently uses EPSG:28992 and its own precision. */
    public static List<AttributePolygon> processLayers(List<Geometry> tracks, List<Geometry> buildings,
            List<Geometry> water, List<Geometry> vegetated, List<Geometry> unvegetated,
            List<Geometry> roads, List<Geometry> parcels, List<Point> labels, GeometryFactory factory) {
        return processLayers(tracks, buildings, water, vegetated, unvegetated, roads, parcels,
                labels, factory, DEFAULT_TOLERANCE_METRES);
    }

    /** Clip and overlay the spatial layers in priority order and return labelled polygonal cells. */
    public static List<AttributePolygon> processLayers(List<Geometry> tracks, List<Geometry> buildings,
            List<Geometry> water, List<Geometry> vegetated, List<Geometry> unvegetated,
            List<Geometry> roads, List<Geometry> parcels, List<Point> labels, GeometryFactory factory,
            double toleranceMetres) {
        return processLayers(tracks, buildings, water, vegetated, unvegetated, roads, parcels,
                labels, factory, toleranceMetres, null);
    }

    /** Optional rectangular study area, in EPSG:28992; null retains the full input extent. */
    public static List<AttributePolygon> processLayers(List<Geometry> tracks, List<Geometry> buildings,
            List<Geometry> water, List<Geometry> vegetated, List<Geometry> unvegetated,
            List<Geometry> roads, List<Geometry> parcels, List<Point> labels, GeometryFactory factory,
            double toleranceMetres, Geometry studyArea) {
        checkTolerance(toleranceMetres);
        if (studyArea != null) {
            requireFinite(studyArea, "study area");
            if (!studyArea.isRectangle()) throw new IllegalArgumentException("Study area must be a rectangle");
            studyArea = normalizeArea(studyArea, "study area");
        }
        List<List<Geometry>> layers = List.of(tracks, buildings, water, vegetated, unvegetated, roads, parcels);
        List<Source> sources = new ArrayList<>();
        STRtree sourceIndex = new STRtree();
        List<Geometry> boundaries = new ArrayList<>();
        for (LayerType type : LayerType.values()) {
            int featureIndex = 0;
            for (Geometry input : layers.get(type.ordinal())) {
                String context = type + " feature " + featureIndex++;
                if (input == null) throw new IllegalArgumentException(context + ": null geometry");
                if (input.isEmpty()) continue;
                requireFinite(input, context);
                if (type == LayerType.SPOREN && !(input instanceof Lineal)) {
                    throw new IllegalArgumentException(context + ": expected railway lines");
                }
                Geometry area = normalizeArea(type == LayerType.SPOREN ? input.buffer(2.5) : input, context);
                if (studyArea != null) {
                    // Clip after buffering railways. Discard point/line-only boundary touches.
                    Geometry intersection = OverlayNG.overlay(area, studyArea, OverlayNG.INTERSECTION, PRECISION);
                    if (intersection.isEmpty()) continue;
                    List<?> polygons = PolygonExtracter.getPolygons(intersection);
                    if (polygons.isEmpty()) continue;
                    area = FACTORY.createMultiPolygon(polygons.toArray(Polygon[]::new));
                    requireArea(area, context + " after clipping");
                }
                Source source = new Source(area, PreparedGeometryFactory.prepare(area), type, sources.size(),
                        TerrainAttributes.fromProperties(type.name(), input.getUserData() instanceof JsonNode props ? props : null));
                sources.add(source);
                sourceIndex.insert(area.getEnvelopeInternal(), source);
                boundaries.add(area.getBoundary());
            }
        }
        if (sources.isEmpty()) return List.of();
        sourceIndex.build();
        STRtree labelIndex = new STRtree();
        for (Point label : labels) {
            requireFinite(label, "public label");
            if (!label.isEmpty() && (studyArea == null || studyArea.covers(label))) labelIndex.insert(label.getEnvelopeInternal(), label);
        }
        labelIndex.build();

        System.out.println("Building the shared boundary network...");
        Geometry expected = UnaryUnionNG.union(sources.stream().map(Source::geometry).toList(), FACTORY, PRECISION);
        boundaries.add(expected.getBoundary());
        Geometry network = UnaryUnionNG.union(boundaries, FACTORY, PRECISION);
        Polygonizer polygonizer = new Polygonizer();
        polygonizer.add(network);
        List<Polygon> cells = new ArrayList<>();
        for (Object polygon : polygonizer.getPolygons()) cells.add((Polygon) polygon);
        for (Polygon cell : cells) cell.normalize();
        cells.sort(Comparator.comparingDouble((Polygon p) -> p.getEnvelopeInternal().getMinX())
                .thenComparingDouble(p -> p.getEnvelopeInternal().getMinY()).thenComparing(Geometry::compareTo));

        PreparedGeometry footprint = PreparedGeometryFactory.prepare(expected);
        List<AttributePolygon> labelled = new ArrayList<>();
        Map<MergeKey, List<Geometry>> ownedCells = new LinkedHashMap<>();
        for (Polygon cell : cells) {
            Point interior = FACTORY.createGeometry(cell).getInteriorPoint();
            if (!cell.contains(interior)) throw new IllegalStateException("No strict interior point: " + cell);
            if (!footprint.covers(interior)) continue; // Preserve uncovered holes.
            Source owner = null;
            for (Object candidate : sourceIndex.query(cell.getEnvelopeInternal())) {
                Source source = (Source) candidate;
                if (source.prepared.covers(interior) && (owner == null
                        || source.type.ordinal() < owner.type.ordinal()
                        || (source.type == owner.type && source.order < owner.order))) owner = source;
            }
            // Joint grid rounding can create a boundary sliver with an interior point just outside
            // its sources. In that case use the largest actual overlap, with priority as tie-breaker.
            if (owner == null) {
                double largestOverlap = 0;
                for (Object candidate : sourceIndex.query(cell.getEnvelopeInternal())) {
                    Source source = (Source) candidate;
                    double overlap = OverlayNGRobust.overlay(cell, source.geometry, OverlayNG.INTERSECTION).getArea();
                    if (overlap > largestOverlap || (overlap == largestOverlap && overlap > 0
                            && (owner == null || source.order < owner.order))) {
                        owner = source;
                        largestOverlap = overlap;
                    }
                }
            }
            if (owner == null) {
                double maxDistance = Math.sqrt(2) * GRID_SIZE;
                for (Object candidate : sourceIndex.query(cell.getEnvelopeInternal())) {
                    Source source = (Source) candidate;
                    double distance = source.geometry.distance(cell);
                    if (distance <= maxDistance && (owner == null || source.order < owner.order)) {
                        owner = source;
                    }
                }
            }
            if (owner == null) throw new IllegalStateException("No source covers cell interior " + interior
                    + "; inspect input boundaries at grid size " + GRID_SIZE + ". Cell: " + cell);
            boolean openbaar = isOpenbaar(owner.type, cell, labelIndex);
            labelled.add(new AttributePolygon(cell, owner.type, openbaar, owner.terrainAttributes));
            ownedCells.computeIfAbsent(new MergeKey(owner.order, openbaar), key -> new ArrayList<>()).add(cell);
        }
        validateCoverage(labelled.stream().map(p -> p.geometry).toArray(Geometry[]::new), "Before dissolving");
        // Lower-priority boundaries may split a winning source into artificial faces.
        // Remove those seams, while retaining distinct sources and per-cell access labels.
        // Emit disconnected components separately so each output remains a single face.
        labelled.clear();
        for (var entry : ownedCells.entrySet()) {
            Source owner = sources.get(entry.getKey().sourceOrder());
            Geometry merged = dissolveOwnerCells(entry.getValue());
            for (Object part : PolygonExtracter.getPolygons(merged)) {
                Polygon polygon = (Polygon) part;
                polygon.normalize();
                labelled.add(new AttributePolygon(polygon, owner.type, entry.getKey().isOpenbaar(), owner.terrainAttributes));
            }
        }
        labelled.sort(Comparator.comparingDouble((AttributePolygon p) -> p.geometry.getEnvelopeInternal().getMinX())
                .thenComparingDouble(p -> p.geometry.getEnvelopeInternal().getMinY())
                .thenComparing(p -> p.geometry, Geometry::compareTo));
        Geometry[] coverage = labelled.stream().map(p -> p.geometry).toArray(Geometry[]::new);
        validateCoverage(coverage, "Before simplification");
        Geometry actual = CoverageUnion.union(coverage);
        Geometry difference = OverlayNGRobust.overlay(actual, expected, OverlayNG.SYMDIFFERENCE);
        // Joint noding may move the footprint boundary by one grid diagonal. Check the
        // location of any change, rather than accepting an arbitrary amount of missing area.
        if (difference.getArea() > MAX_FOOTPRINT_DIFFERENCE_M2
                && !expected.getBoundary().buffer(Math.sqrt(2) * GRID_SIZE).covers(difference)) {
            throw new IllegalStateException("Coverage changed beyond grid tolerance by "
                + difference.getArea() + " m2 (envelope=" + difference.getEnvelopeInternal()
                + ", parts=" + difference.getNumGeometries() + ")");
        }
        System.out.printf("Coverage footprint difference from grid rounding: %.9f m2%n", difference.getArea());

        System.out.printf("Simplifying %,d cells together with tolerance %.4f m...%n", coverage.length, toleranceMetres);
        if (toleranceMetres > 0 && coverage.length > 0) {
            CoverageSimplifier simplifier = new CoverageSimplifier(coverage);
            simplifier.setRemovableRingSizeFactor(0); // Keep small islands and holes.
            // Keep outer edges (including holes) fixed when a clipping boundary is supplied.
            coverage = studyArea == null ? simplifier.simplify(toleranceMetres)
                    : simplifier.simplify(toleranceMetres, 0);
        }
        validateCoverage(coverage, "After simplification");
        validateWithinBoundary(coverage, studyArea);
        if (coverage.length != labelled.size()) throw new IllegalStateException("Simplification changed cell count");
        List<AttributePolygon> result = new ArrayList<>();
        for (int i = 0; i < coverage.length; i++) {
            AttributePolygon attributes = labelled.get(i);
            result.add(new AttributePolygon(coverage[i], attributes.type, attributes.isOpenbaar, attributes.terrainAttributes));
        }
        return result;
    }

    /** Inputs have already passed coverage validation. Keep fast union for ordinary groups. */
    static Geometry dissolveOwnerCells(List<Geometry> cells) {
        Geometry merged;
        try {
            merged = CoverageUnion.union(cells.toArray(Geometry[]::new));
        } catch (TopologyException ex) {
            merged = null;
        }
        // Near-collinear slivers can make the fast coverage union return a self-touching
        // ring even for validated cells. Recompute from the original cells; repairing
        // the invalid result could discard a hole or change the intended ownership.
        if (merged == null || !merged.isValid()) merged = OverlayNGRobust.union(cells, FACTORY);
        requireArea(merged, "After dissolving owner cells");
        return merged;
    }

    /** A boundary is optional for older datasets, but an existing file must be valid. */
    static Geometry loadBoundary(Path path) throws Exception {
        if (Files.notExists(path)) {
            System.out.println("No boundary.json at " + path + "; clipping disabled.");
            return null;
        }
        JsonNode root = JSON.readTree(Files.readAllBytes(path));
        if (root == null || !"EPSG:28992".equals(root.path("crs").asText()))
            throw new IllegalArgumentException(path + ": boundary crs must be EPSG:28992");
        double[] bounds = new double[4];
        String[] names = {"minX", "minY", "maxX", "maxY"};
        for (int i = 0; i < names.length; i++) {
            JsonNode value = root.path(names[i]);
            if (!value.isNumber() || !Double.isFinite(value.asDouble()))
                throw new IllegalArgumentException(path + ": " + names[i] + " must be a finite number");
            bounds[i] = value.asDouble();
        }
        if (bounds[0] >= bounds[2] || bounds[1] >= bounds[3])
            throw new IllegalArgumentException(path + ": minX/minY must be less than maxX/maxY");
        Geometry boundary = normalizeArea(FACTORY.toGeometry(
                new Envelope(bounds[0], bounds[2], bounds[1], bounds[3])), "study area");
        System.out.println("Clipping to " + boundary.getEnvelopeInternal() + " (EPSG:28992)");
        return boundary;
    }

    /** Check that processed geometry lies inside the study boundary within numerical tolerance. */
    private static void validateWithinBoundary(Geometry[] coverage, Geometry studyArea) {
        if (studyArea == null) return;
        for (Geometry cell : coverage)
            if (!studyArea.covers(cell)) throw new IllegalStateException("Coverage extends outside the study area");
    }

    /** Normalise polygonal input for overlay and extract usable area components. */
    private static Geometry normalizeArea(Geometry input, String context) {
        if (!(input instanceof Polygonal)) throw new IllegalArgumentException(context + ": expected polygons");
        Geometry area = input.isValid() ? input : GeometryFixer.fix(input);
        area = GeometryPrecisionReducer.reduce(area, PRECISION);
        requireArea(area, context + " after repair and precision reduction");
        return FACTORY.createGeometry(area);
    }

    /** Decide the cell's access label using its layer and the public-access points. */
    private static boolean isOpenbaar(LayerType type, Polygon cell, STRtree labels) {
        if (type == LayerType.PERCELEN) return true;
        if (type == LayerType.SPOREN || type == LayerType.BAG_GEBOUWEN) return false;
        for (Object label : labels.query(cell.getEnvelopeInternal())) {
            if (cell.covers((Point) label)) return true;
        }
        return false;
    }

    /** Check cell validity and shared coverage topology at the specified processing stage. */
    public static void validateCoverage(Geometry[] coverage, String stage) {
        for (int i = 0; i < coverage.length; i++) requireArea(coverage[i], stage + " cell " + i);
        if (coverage.length == 0) return;
        Geometry[] invalidEdges = CoverageValidator.validate(coverage);
        for (int i = 0; i < invalidEdges.length; i++) {
            if (invalidEdges[i] != null && !invalidEdges[i].isEmpty()) {
                throw new IllegalStateException(stage + ": invalid coverage at cell " + i + ": " + invalidEdges[i]);
            }
        }
    }

    /** Reject a geometry that cannot serve as a valid area at this stage of preprocessing. */
    private static void requireArea(Geometry geometry, String context) {
        requireFinite(geometry, context);
        if (!(geometry instanceof Polygonal) || geometry.isEmpty() || !geometry.isValid()
                || !Double.isFinite(geometry.getArea()) || geometry.getArea() <= 0) {
            throw new IllegalArgumentException(context + ": invalid or collapsed area: " + geometry);
        }
    }

    /** Check every input coordinate for finite easting and northing values. */
    private static void requireFinite(Geometry geometry, String context) {
        for (Coordinate c : geometry.getCoordinates()) {
            if (!Double.isFinite(c.x) || !Double.isFinite(c.y)) {
                throw new IllegalArgumentException(context + ": non-finite coordinate");
            }
        }
    }

    /** Reject invalid simplification tolerances before geometry operations start. */
    private static void checkTolerance(double tolerance) {
        if (!Double.isFinite(tolerance) || tolerance < 0) {
            throw new IllegalArgumentException("Simplification tolerance must be finite and >= 0 metres");
        }
    }

    /** Read features for one input layer and retain their geometry and source attributes. */
    static List<Geometry> loadGeometries(Path path) throws Exception {
        JsonNode root = JSON.readTree(Files.readAllBytes(path));
        if (!"FeatureCollection".equals(root.path("type").asText()) || !root.path("features").isArray()) {
            throw new IllegalArgumentException(path + ": expected FeatureCollection");
        }
        String crs = root.path("crs").path("properties").path("name").asText();
        if (!crs.isEmpty() && !crs.endsWith(":28992")) {
            throw new IllegalArgumentException(path + ": expected EPSG:28992, got " + crs);
        }
        GeoJsonReader reader = new GeoJsonReader(FACTORY);
        List<Geometry> result = new ArrayList<>();
        int index = 0;
        for (JsonNode feature : root.path("features")) {
            try {
                if (!"Feature".equals(feature.path("type").asText()) || feature.path("geometry").isNull()
                        || feature.path("geometry").isMissingNode()) throw new IllegalArgumentException("Missing feature geometry");
                Geometry geometry = reader.read(feature.path("geometry").toString());
                // Carry properties to source construction before geometry repair/overlay.
                geometry.setUserData(feature.path("properties").deepCopy());
                requireFinite(geometry, path + " feature " + index);
                if (!geometry.isEmpty()) result.add(geometry);
            } catch (Exception ex) {
                throw new IllegalArgumentException(path + " feature " + index + ": " + ex.getMessage(), ex);
            }
            index++;
        }
        return result;
    }

    /** Write the processed coverage with its region labels and preprocessing metadata. */
    static void saveToGeoJSON(List<AttributePolygon> cells, Path output, double tolerance) throws Exception {
        ObjectNode root = JSON.createObjectNode();
        root.put("type", "FeatureCollection");
        root.putObject("crs").put("type", "name").putObject("properties").put("name", "urn:ogc:def:crs:EPSG::28992");
        root.put("preprocessing_version", "coverage_jts_1.20_terrain_v2");
        root.put("simplification_tolerance_metres", tolerance);
        root.put("precision_grid_metres", GRID_SIZE);
        ArrayNode features = root.putArray("features");
        GeoJsonWriter writer = new GeoJsonWriter(12);
        writer.setEncodeCRS(false);
        for (int i = 0; i < cells.size(); i++) {
            AttributePolygon cell = cells.get(i);
            ObjectNode feature = features.addObject();
            feature.put("type", "Feature");
            feature.putObject("properties").put("id", "cell_" + (i + 1))
                    .put("layer_type", cell.type.name()).put("openbaar", cell.isOpenbaar)
                    .put("terrain_type", cell.terrainAttributes.type())
                    .put("terrain_detail", cell.terrainAttributes.detail())
                    .put("function", cell.terrainAttributes.function());
            feature.set("geometry", JSON.readTree(writer.write(cell.geometry)));
        }
        String serialized = JSON.writerWithDefaultPrettyPrinter().writeValueAsString(root);
        List<Geometry> roundTrip = new ArrayList<>();
        GeoJsonReader reader = new GeoJsonReader(FACTORY);
        for (JsonNode feature : JSON.readTree(serialized).path("features")) {
            Geometry geometry = reader.read(feature.path("geometry").toString());
            if (!geometry.equalsExact(cells.get(roundTrip.size()).geometry)) {
                throw new IllegalStateException("GeoJSON serialization changed cell coordinates");
            }
            roundTrip.add(geometry);
        }
        validateCoverage(roundTrip.toArray(Geometry[]::new), "Serialized output");
        Files.createDirectories(output.toAbsolutePath().getParent());
        Files.writeString(output, serialized);
    }

    /** Locate a data directory from either the working directory or compiled class location. */
    public static String resolveDataDirectory() {
        return DataLayout.from(Map.of()).regionDirectory().toString();
    }
}
