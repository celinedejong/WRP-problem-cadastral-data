/** Comments by AI, This class provides methods for building routing graphs from weighted polygons. */
package com.graduation.graph;

import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.jgrapht.Graph;
import org.jgrapht.Graphs;
import org.jgrapht.graph.DefaultUndirectedWeightedGraph;
import org.locationtech.jts.geom.Envelope;
import org.locationtech.jts.geom.Geometry;
import org.locationtech.jts.geom.GeometryFactory;
import org.locationtech.jts.geom.LinearRing;
import org.locationtech.jts.geom.Polygon;
import org.locationtech.jts.geom.TopologyException;
import org.locationtech.jts.index.strtree.STRtree;

import org.locationtech.jts.triangulate.polygon.ConstrainedDelaunayTriangulator;

import com.graduation.model.Vertex;
import com.graduation.model.RegionEdge;
import com.graduation.model.ParsedGeoJSONData;
import com.graduation.model.FaceRecord;
import com.graduation.util.GeometryUtils;


/** Constructs routing graphs from weighted polygons. Face and triangle graphs share Steiner points along common edges. */
public class GraphBuilder {

    /** Encode rounded coordinates as a lookup key for vertices shared across regions. */
    private static String vertexKey(Vertex vertex) {
        long xKey = Math.round(vertex.x * 10000.0);
        long yKey = Math.round(vertex.y * 10000.0);
        return xKey + "_" + yKey;
    }


    /** Reuse the graph's canonical vertex for a coordinate or register it on first encounter. */
    private static Vertex internVertex(
            Graph<Vertex, RegionEdge> graph,
            Map<String, Vertex> canonicalVertices,
            Vertex vertex) {
        String key = vertexKey(vertex);
        Vertex existing = canonicalVertices.get(key);
        if (existing != null) {
            return existing;
        }
        canonicalVertices.put(key, vertex);
        graph.addVertex(vertex);
        return vertex;
    }

    /** Serialize the weighted graph for use by a later benchmark or coordinate query. */
    public static void saveGraphToFile(Graph<Vertex, RegionEdge> graph, String filePath) throws IOException {
        var destination = java.nio.file.Path.of(filePath).toAbsolutePath();
        java.nio.file.Files.createDirectories(destination.getParent());
        var temporary = java.nio.file.Files.createTempFile(destination.getParent(), "graph-cache-", ".tmp");
        try {
            try (ObjectOutputStream outputStream = new ObjectOutputStream(java.nio.file.Files.newOutputStream(temporary))) {
                outputStream.writeObject(graph);
            }
            try {
                java.nio.file.Files.move(temporary, destination, java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ex) {
                java.nio.file.Files.move(temporary, destination, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            java.nio.file.Files.deleteIfExists(temporary);
        }
        System.out.println("Graph successfully saved to: " + filePath);
    }

    /** Read the saved graph and restore its vertices, region edges and routing costs. */
    @SuppressWarnings("unchecked")
    public static Graph<Vertex, RegionEdge> loadGraphFromFile(String filePath) throws IOException, ClassNotFoundException {
        try (FileInputStream fileStream = new FileInputStream(filePath);
             ObjectInputStream inputStream = new ObjectInputStream(fileStream)) {
            Object loaded = inputStream.readObject();
            if (!(loaded instanceof Graph<?, ?>)) throw new IOException("Invalid graph cache: " + filePath);
            return (Graph<Vertex, RegionEdge>) loaded;
        }
    }

    /** Collapse eligible chains of degree-two vertices while combining the costs along each chain. */
    public static int simplifyDegreeTwoChains(Graph<Vertex, RegionEdge> graph) {
        int removedVertices = 0;
        boolean changed;
        do {
            changed = false;
            List<Vertex> candidates = new ArrayList<>(graph.vertexSet());
            for (Vertex vertex : candidates) {
                if (!graph.containsVertex(vertex) || graph.degreeOf(vertex) != 2) {
                    continue;
                }

                List<RegionEdge> incident = new ArrayList<>(graph.edgesOf(vertex));
                RegionEdge first = incident.get(0);
                RegionEdge second = incident.get(1);
                if (!java.util.Objects.equals(first.regionId, second.regionId)) {
                    continue;
                }

                Vertex left = Graphs.getOppositeVertex(graph, first, vertex);
                Vertex right = Graphs.getOppositeVertex(graph, second, vertex);
                if (left.equals(right)) {
                    continue;
                }

                double mergedWeight = graph.getEdgeWeight(first) + graph.getEdgeWeight(second);
                RegionEdge existing = graph.getEdge(left, right);
                if (existing != null && existing != first && existing != second
                        && graph.getEdgeWeight(existing) <= mergedWeight + 1e-12) {
                    graph.removeVertex(vertex);
                    removedVertices++;
                    changed = true;
                    break;
                }

                graph.removeEdge(first);
                graph.removeEdge(second);
                graph.removeVertex(vertex);

                RegionEdge replacement = graph.getEdge(left, right);
                if (replacement == null) {
                    replacement = new RegionEdge(first.regionId);
                    graph.addEdge(left, right, replacement);
                }
                graph.setEdgeWeight(replacement, Math.min(graph.getEdgeWeight(replacement), mergedWeight));
                removedVertices++;
                changed = true;
                break;
            }
        } while (changed);
        return removedVertices;
    }

    /** Test whether the geometries intersect, handling topology failures in the overlay input. */
    private static boolean safeIntersects(Geometry left, Geometry right) {
        try {
            return left.intersects(right);
        } catch (TopologyException ex) {
            try {
                Geometry repairedLeft = left.buffer(0);
                if (repairedLeft != null && !repairedLeft.isEmpty() && repairedLeft.intersects(right)) {
                    return true;
                }
                Geometry repairedRight = right.buffer(0);
                return repairedRight != null && !repairedRight.isEmpty() && left.intersects(repairedRight);
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    /** Compute the shared geometry, retrying the overlay when the initial intersection fails. */
    private static Geometry safeIntersection(Geometry left, Geometry right) {
        try {
            return left.intersection(right);
        } catch (TopologyException ex) {
            try {
                Geometry repairedLeft = left.buffer(0);
                if (repairedLeft != null && !repairedLeft.isEmpty()) {
                    try { return repairedLeft.intersection(right); } catch (TopologyException ignored) {}
                }
                Geometry repairedRight = right.buffer(0);
                if (repairedRight != null && !repairedRight.isEmpty()) {
                    try { return left.intersection(repairedRight); } catch (TopologyException ignored) {}
                }
                if (repairedLeft != null && !repairedLeft.isEmpty() && repairedRight != null && !repairedRight.isEmpty()) {
                    try { return repairedLeft.intersection(repairedRight); } catch (TopologyException ignored) {}
                }
            } catch (Exception ignored) {}
            return left.getFactory().createPolygon();
        }
    }

    /** Test whether a candidate parent covers the child geometry or its interior point. */
    private static boolean safeContains(Geometry container, Geometry contained) {
        try {
            return container.covers(contained) || container.covers(contained.getInteriorPoint());
        } catch (TopologyException ex) {
            try {
                Geometry repairedContainer = container.buffer(0);
                return repairedContainer != null
                        && !repairedContainer.isEmpty()
                        && (repairedContainer.covers(contained)
                                || repairedContainer.covers(contained.getInteriorPoint()));
            } catch (Exception ignored) {
                return false;
            }
        }
    }

    /** Subtract the child geometry while handling topology errors in the input. */
    private static Geometry safeDifference(Geometry left, Geometry right) {
        try {
            return left.difference(right);
        } catch (TopologyException ex) {
            try {
                Geometry repairedLeft = left.buffer(0);
                if (repairedLeft != null && !repairedLeft.isEmpty()) {
                    try { return repairedLeft.difference(right); } catch (TopologyException ignored) {}
                }
                Geometry repairedRight = right.buffer(0);
                if (repairedRight != null && !repairedRight.isEmpty()) {
                    try { return left.difference(repairedRight); } catch (TopologyException ignored) {}
                }
                if (repairedLeft != null && !repairedLeft.isEmpty() && repairedRight != null && !repairedRight.isEmpty()) {
                    try { return repairedLeft.difference(repairedRight); } catch (TopologyException ignored) {}
                }
            } catch (Exception ignored) {}
            return left;
        }
    }

    /** Identify immediate nested regions so the parent face can exclude their interiors. */
    private static List<List<Integer>> buildDirectContainmentChildren(List<Polygon> polygons, STRtree polyIndex) {
        int polygonCount = polygons.size();
        int[] parentIndex = new int[polygonCount];
        Arrays.fill(parentIndex, -1);
        double[] parentArea = new double[polygonCount];
        Arrays.fill(parentArea, Double.POSITIVE_INFINITY);

        for (int candidateIndex = 0; candidateIndex < polygonCount; candidateIndex++) {
            Polygon candidate = polygons.get(candidateIndex);

            @SuppressWarnings("unchecked")
            List<Integer> possibleContainers = polyIndex.query(candidate.getEnvelopeInternal());
            for (int containerIndex : possibleContainers) {
                if (containerIndex == candidateIndex) {
                    continue;
                }

                Polygon container = polygons.get(containerIndex);
                if (container.getArea() <= candidate.getArea()) {
                    continue;
                }

                if (safeContains(container, candidate)) {
                    double containerArea = container.getArea();
                    if (containerArea < parentArea[candidateIndex]) {
                        parentArea[candidateIndex] = containerArea;
                        parentIndex[candidateIndex] = containerIndex;
                    }
                }
            }
        }

        List<List<Integer>> children = new ArrayList<>(polygonCount);
        for (int i = 0; i < polygonCount; i++) {
            children.add(new ArrayList<>());
        }

        for (int childIndex = 0; childIndex < polygonCount; childIndex++) {
            int containerIndex = parentIndex[childIndex];
            if (containerIndex >= 0) {
                children.get(containerIndex).add(childIndex);
            }
        }

        return children;
    }

    /** Builds a raster graph using the cell coverage and costs defined by this builder. */
    public static Graph<Vertex, RegionEdge> buildGridGraphFromGeoJSON(String filePath, double cellSize) throws IOException {
        ParsedGeoJSONData geoData = GeoJSONParser.parseFeaturesFromGeoJSON(filePath);
        GeometryFactory gf = geoData.getGeometryFactory();
        List<FaceRecord> faces = geoData.getFaces();

        Graph<Vertex, RegionEdge> graph = new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
        Envelope totalEnvelope = new Envelope();

        for (FaceRecord face : faces) {
            totalEnvelope.expandToInclude(face.getPolygon().getEnvelopeInternal());
        }

        STRtree polyIndex = new STRtree();
        for (int i = 0; i < faces.size(); i++) {
            polyIndex.insert(faces.get(i).getPolygon().getEnvelopeInternal(), i);
        }
        polyIndex.build();

        double minX = totalEnvelope.getMinX();
        double maxX = totalEnvelope.getMaxX();
        double minY = totalEnvelope.getMinY();
        double maxY = totalEnvelope.getMaxY();

        int cols = (int) Math.ceil((maxX - minX) / cellSize);
        int rows = (int) Math.ceil((maxY - minY) / cellSize);

        System.out.printf("Grid Dimensions: %d rows x %d columns (Cell Size: %.1fm)%n", rows, cols, cellSize);

        Vertex[][] gridVertices = new Vertex[rows][cols];
        double[][] cellWeights = new double[rows][cols];
        boolean[][] isMissingDataCell = new boolean[rows][cols];

        double targetCellArea = cellSize * cellSize;
        double AREA_TOLERANCE = 1e-4;
        
        System.out.println("Starting grid cell generation and coverage analysis...");
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                double cMinX = minX + c * cellSize;
                double cMaxX = cMinX + cellSize;
                double cMinY = minY + r * cellSize;
                double cMaxY = cMinY + cellSize;
                
                Envelope cellEnv = new Envelope(cMinX, cMaxX, cMinY, cMaxY);
                Polygon cellPolygon = (Polygon) gf.toGeometry(cellEnv);

                @SuppressWarnings("unchecked")
                List<Integer> candidates = polyIndex.query(cellEnv);
                
                double maxWeight = -1.0;
                List<Geometry> intersections = new ArrayList<>();

                for (int idx : candidates) {
                    FaceRecord face = faces.get(idx);
                    Polygon regionPoly = face.getPolygon();
                    if (safeIntersects(cellPolygon, regionPoly)) {
                        double w = face.getWeight();
                        if (w > maxWeight) maxWeight = w;
                        
                        Geometry intersection = safeIntersection(cellPolygon, regionPoly);
                        if (intersection != null && !intersection.isEmpty()) {
                            intersections.add(intersection);
                        }
                    }
                }
                
                // Safe Union with buffer fallback to prevent TopologyExceptions
                double coveredArea = 0.0;
                if (!intersections.isEmpty()) {
                    Geometry unifiedCoverage = null;
                    try {
                        unifiedCoverage = org.locationtech.jts.operation.union.UnaryUnionOp.union(intersections);
                    } catch (TopologyException ex) {
                        try {
                            List<Geometry> repairedIntersections = new ArrayList<>();
                            for (Geometry geom : intersections) {
                                Geometry repaired = geom.buffer(1e-7);
                                if (repaired != null && !repaired.isEmpty()) {
                                    repairedIntersections.add(repaired);
                                }
                            }
                            unifiedCoverage = org.locationtech.jts.operation.union.UnaryUnionOp.union(repairedIntersections);
                        } catch (Exception ignored) {
                            for (Geometry geom : intersections) {
                                coveredArea += geom.getArea();
                            }
                        }
                    }
                    if (unifiedCoverage != null) {
                        coveredArea = unifiedCoverage.getArea();
                    }
                }
                
                boolean cellHasMissingData = (targetCellArea - coveredArea) > AREA_TOLERANCE;
                cellWeights[r][c] = maxWeight;
                isMissingDataCell[r][c] = cellHasMissingData;

                double centerX = cMinX + (cellSize / 2.0);
                double centerY = cMinY + (cellSize / 2.0);
                gridVertices[r][c] = new Vertex(centerX, centerY, false);
            }
        }

        int[] dr = {-1, 1, 0, 0, -1, -1, 1, 1};
        int[] dc = {0, 0, -1, 1, -1, 1, -1, 1};

        System.out.println("Grid cell generation complete. Constructing graph connectivity...");

        int totalCellsCreated = 0;
        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                if (isMissingDataCell[r][c]) {
                    boolean adjacentToFullyValidRegion = false;
                    for (int i = 0; i < 8; i++) {
                        int nr = r + dr[i];
                        int nc = c + dc[i];
                        if (nr >= 0 && nr < rows && nc >= 0 && nc < cols) {
                            if (cellWeights[nr][nc] >= 0) {
                                adjacentToFullyValidRegion = true;
                                break;
                            }
                        }
                    }
                    cellWeights[r][c] = adjacentToFullyValidRegion ? 10000.0 : Double.POSITIVE_INFINITY;
                }
                graph.addVertex(gridVertices[r][c]);
                totalCellsCreated++;
            }
        }

        for (int r = 0; r < rows; r++) {
            for (int c = 0; c < cols; c++) {
                Vertex u = gridVertices[r][c];
                double wA = cellWeights[r][c];

                for (int i = 0; i < 8; i++) {
                    int nr = r + dr[i];
                    int nc = c + dc[i];

                    if (nr >= 0 && nr < rows && nc >= 0 && nc < cols) {
                        Vertex v = gridVertices[nr][nc];
                        double wB = cellWeights[nr][nc];
                        
                        boolean isDiagonal = (dr[i] != 0 && dc[i] != 0);
                        double edgeWeight = isDiagonal 
                            ? cellSize * Math.sqrt(2.0) * (wA + wB) 
                            : cellSize * (wA + wB);

                        if (graph.getEdge(u, v) == null) {
                            RegionEdge edge = new RegionEdge("grid_cell");
                            graph.addEdge(u, v, edge);
                            graph.setEdgeWeight(edge, edgeWeight);
                        }
                    }
                }
            }
        }

        System.out.println("Grid Graph compilation complete. Total Vertices: " + totalCellsCreated);
        return graph;
    }

    /** Controls boundary sampling density and the selection of connections within each face. */
    public static final class AdaptiveOptions {
        // The stride limits distributed sources on large faces. Ring anchors add sources for small holes.
        public static final int MAX_DISTRIBUTED_SOURCES = 256;
        public final double epsilon, maxSpacing, minSpacing;
        /** Opt-in experiment diagnostics; populated once sampling completes. */
        public boolean collectSamplingStatistics;
        public Map<String, Double> samplingStatistics;

        public final int fullVisibilityLimit, angleSectors, candidateLimit;
        public final boolean fullVisibility;

        /** Set the spacing, visibility and candidate limits used for adaptive boundary sampling. */
        public AdaptiveOptions(double maxSpacing) {
            // A spacing floor limits refinement where cadastral boundaries nearly coincide.
            this(0.25, maxSpacing, 10, 200, 16, 96, false);
        }

        /** Set the spacing, visibility and candidate limits used for adaptive boundary sampling. */
        public AdaptiveOptions(double epsilon, double maxSpacing, double minSpacing,
                int fullVisibilityLimit, int angleSectors, int candidateLimit, boolean fullVisibility) {
            if (!Double.isFinite(epsilon) || epsilon <= 0 || epsilon >= 1
                    || !Double.isFinite(maxSpacing) || !Double.isFinite(minSpacing)
                    || minSpacing < 0.001 || maxSpacing < 2 * minSpacing
                    || fullVisibilityLimit < 0 || angleSectors < 1 || candidateLimit < angleSectors) {
                throw new IllegalArgumentException("Invalid adaptive options: 0<epsilon<1, "
                        + "0.001<=minSpacing<=maxSpacing/2, candidateLimit>=angleSectors>=1.");
            }
            this.epsilon = epsilon;
            this.maxSpacing = maxSpacing;
            this.minSpacing = minSpacing;
            this.fullVisibilityLimit = fullVisibilityLimit;
            this.angleSectors = angleSectors;
            this.candidateLimit = candidateLimit;
            this.fullVisibility = fullVisibility;
        }
    }

    /** Builds a graph on the original faces. sampleStep sets the maximum boundary spacing in map units. */
    public static Graph<Vertex, RegionEdge> buildGraphFromGeoJSON(String filePath, double sampleStep)
            throws IOException {
        return buildGraphFromGeoJSON(filePath, new AdaptiveOptions(sampleStep));
    }

    /** Build a routing graph on the polygonal faces using their weights and sampled boundary vertices. */
    public static Graph<Vertex, RegionEdge> buildGraphFromGeoJSON(String filePath, AdaptiveOptions options)
            throws IOException {
        java.util.Objects.requireNonNull(options, "options");
        List<FaceRecord> faces = GeoJSONParser.parseFeaturesFromGeoJSON(filePath).getFaces();

        return buildAdaptiveGraph(faces, options, false);
    }

    /** Triangulates each region, preserving its boundary and holes as constraints.
     * A segment inside a triangle has cost equal to its length times the parent region weight.
     * A shared edge takes the cheaper of its incident regions.
     */
    public static Graph<Vertex, RegionEdge> buildTriangulationGraphFromGeoJSON(
            String filePath, double sampleStep) throws IOException {
        return buildTriangulationGraphFromGeoJSON(filePath, new AdaptiveOptions(sampleStep));
    }


    /** Triangulate the weighted regions before sampling boundaries and connecting points within each triangle. */
    public static Graph<Vertex, RegionEdge> buildTriangulationGraphFromGeoJSON(
            String filePath, AdaptiveOptions options) throws IOException {
        java.util.Objects.requireNonNull(options, "options");
        List<FaceRecord> faces = GeoJSONParser.parseFeaturesFromGeoJSON(filePath).getFaces();
        return buildAdaptiveGraph(faces, options, true);
    }

    /** Within each triangle, select the nearest eligible point per target side and angular sector.
     * In the section 5.2.1 comparison the dense sampling parameters stay fixed.
     * Dividing the full turn into 32 or 64 sectors changes which edges are retained
     * between the sampled points (sector widths of 11.25 or 5.625 degrees).
     * This static edge selection is inspired by Aleksandrov et al. (1999, Section 2.3).
     * The selected edges are fixed before any shortest-path query.
     */
    public static Graph<Vertex, RegionEdge> buildConeTriangulationGraphFromGeoJSON(
            String filePath, AdaptiveOptions options, int sectors) throws IOException {
        java.util.Objects.requireNonNull(options, "options");
        if (sectors < 8 || sectors > 256)
            throw new IllegalArgumentException("Triangle cone sectors must be between 8 and 256");
        List<FaceRecord> faces = GeoJSONParser.parseFeaturesFromGeoJSON(filePath).getFaces();
        return buildAdaptiveGraph(faces, options, true, sectors);
    }



    /** Assemble the routing graph from face boundaries, shared Steiner points and the selected interior-edge policy. */
    private static Graph<Vertex, RegionEdge> buildAdaptiveGraph(
            List<FaceRecord> faces, AdaptiveOptions options, boolean triangulate) {
        return buildAdaptiveGraph(faces, options, triangulate, 0);
    }

    /** Assemble the routing graph from face boundaries, shared Steiner points and the selected interior-edge policy. */
    private static Graph<Vertex, RegionEdge> buildAdaptiveGraph(
            List<FaceRecord> faces, AdaptiveOptions options, boolean triangulate, int triangleConeSectors) {
        Graph<Vertex, RegionEdge> graph = new DefaultUndirectedWeightedGraph<>(RegionEdge.class);
        if (faces.isEmpty()) {
            if (options.collectSamplingStatistics) options.samplingStatistics = Map.of("segments_total", 0.0);
            return graph;
        }
        AdaptiveContext ctx = new AdaptiveContext(graph, options, triangleConeSectors);
        for (FaceRecord f : faces) {
            if (!Double.isFinite(f.getWeight()) || f.getWeight() <= 0) {
                throw new IllegalArgumentException("Invalid region geometry/weight: " + f.getId());
            }
            for (List<Vertex> ring : f.getRings()) for (Vertex v : ring) ctx.vertex(v);
        }

        if (triangulate) {
            faces = triangulateFaces(faces);
            // Seed all triangle endpoints before splitting shared sides, including
            // vertices introduced when subtracting a boundary-touching child.
            for (FaceRecord f : faces) {
                for (List<Vertex> ring : f.getRings()) for (Vertex v : ring) ctx.vertex(v);
            }
        }
        List<AdaptiveFace> cells = adaptiveFaces(faces, ctx, !triangulate);

        for (AdaptiveSegment s : ctx.segments.values()) {
            ctx.segmentIndex.insert(new Envelope(s.a.x, s.b.x, s.a.y, s.b.y), s);
        }
        ctx.segmentIndex.build();
        Map<Vertex, Double> radii = new HashMap<>();
        for (Map.Entry<Vertex, double[]> entry : ctx.weights.entrySet()) {
            double[] w = entry.getValue();
            double d = ctx.clearance(entry.getKey(), null);
            // Section 4.3.1, Eq. (15): d is the clearance to a nonincident segment.
            // The incident weight ratio shrinks the radius at a sharp cost transition, so
            // the first Steiner point can lie closer to the vertex where a route changes region.
            radii.put(entry.getKey(), (w[0] / w[1]) * d / 5.0);
        }
        for (AdaptiveSegment s : ctx.segments.values()) adaptiveSamples(s, radii, ctx);
        if (options.collectSamplingStatistics) options.samplingStatistics = samplingStatistics(ctx, radii);
        System.out.printf("Sampling complete: %d vertices; connecting %d faces%n", graph.vertexSet().size(), cells.size());
        int completed = 0;
        for (AdaptiveFace cell : cells) {

            adaptiveConnections(cell, ctx, triangulate);
            cell.membership.clear(); // release per-face lookup after its connections are built
        }
        System.out.printf("Adaptive graph: vertices=%d, edges=%d, visibilityTests=%d, "
                        + "connectivityRepairTests=%d, spacingFloorEvents=%d%n",
                graph.vertexSet().size(), graph.edgeSet().size(), ctx.visibilityTests,
                ctx.repairTests, ctx.floorEvents);
        return graph;
    }


    // Each triangle retains its parent region ID so route edges can be traced back to the terrain.
    /** Split polygonal regions into constrained triangles, carrying each parent region's weight and ID to its triangles. */
    static List<FaceRecord> triangulateFaces(List<FaceRecord> faces) {
        STRtree index = new STRtree();
        int[] parent = new int[faces.size()];
        Arrays.fill(parent, -1);
        for (int i = 0; i < faces.size(); i++) {
            FaceRecord face = faces.get(i);
            Polygon polygon = face.getPolygon();

            if (!Double.isFinite(face.getWeight()) || face.getWeight() <= 0) {
                throw new IllegalArgumentException("Invalid weight for region " + face.getId() + ": " + face.getWeight());
            }
            if (polygon == null) throw new IllegalArgumentException("Missing polygon for region " + face.getId());
            var error = new org.locationtech.jts.operation.valid.IsValidOp(polygon).getValidationError();
            if (error != null || polygon.isEmpty() || !Double.isFinite(polygon.getArea()) || polygon.getArea() <= 0) {
                throw new IllegalArgumentException("Cannot triangulate region " + face.getId() + ": "
                        + (error != null ? error : "empty or zero/non-finite area")
                        + ". Run SpatialDataProcessor and use its coverage GeoJSON.");
            }

            index.insert(polygon.getEnvelopeInternal(), i);
        }
        index.build();
        for (int i = 0; i < faces.size(); i++) {
            Polygon a = faces.get(i).getPolygon();
            @SuppressWarnings("unchecked")
            List<Integer> nearby = index.query(a.getEnvelopeInternal());
            for (int j : nearby) {
                if (j <= i) continue;
                Polygon b = faces.get(j).getPolygon();
                // Boundary-only contact is allowed. For an area overlap, only
                // complete containment has an unambiguous existing convention.
                if (!a.relate(b).matches("2********")) continue;
                int child, container;
                if (a.getArea() > b.getArea() && a.covers(b)) {
                    child = j; container = i;
                } else if (b.getArea() > a.getArea() && b.covers(a)) {
                    child = i; container = j;
                } else {
                    throw new IllegalArgumentException("Overlapping regions without containment: "
                            + faces.get(i).getId() + " and " + faces.get(j).getId());
                }
                if (parent[child] < 0 || faces.get(container).getPolygon().getArea()
                        < faces.get(parent[child]).getPolygon().getArea()) {
                    parent[child] = container;
                }
            }
        }
        List<List<Integer>> children = new ArrayList<>();
        for (int i = 0; i < faces.size(); i++) children.add(new ArrayList<>());
        for (int i = 0; i < parent.length; i++) {
            if (parent[i] >= 0) children.get(parent[i]).add(i);
        }
        List<FaceRecord> triangles = new ArrayList<>();
        for (int i = 0; i < faces.size(); i++) {
            FaceRecord owner = faces.get(i);
            try {
                Geometry area = owner.getPolygon();
                for (int child : children.get(i)) {
                    // Strict operation: never fall back to the uncut parent.
                    area = area.difference(faces.get(child).getPolygon());
                }
                Geometry mesh = ConstrainedDelaunayTriangulator.triangulate(area);
                double triangleArea = 0;
                for (int j = 0; j < mesh.getNumGeometries(); j++) {
                    Polygon triangle = (Polygon) mesh.getGeometryN(j);
                    org.locationtech.jts.geom.Coordinate[] coordinates =
                            triangle.getExteriorRing().getCoordinates();
                    if (coordinates.length != 4 || triangle.getArea() <= 0) {
                        throw new IllegalArgumentException("Degenerate triangle");
                    }
                    List<Vertex> ring = new ArrayList<>(3);
                    for (int k = 0; k < 3; k++) {
                        ring.add(new Vertex(coordinates[k].x, coordinates[k].y, false));
                    }
                    triangles.add(new FaceRecord(triangle, owner.getWeight(), owner.getId(),
                            ring, java.util.Collections.singletonList(ring), owner.getLayerType(),
                            owner.getTerrainAttributes(), owner.isOpenbaar()));
                    triangleArea += triangle.getArea();
                }
                if (Math.abs(triangleArea - area.getArea()) > Math.max(1e-10, area.getArea() * 1e-9)) {
                    throw new IllegalArgumentException("Triangle area does not match region area");
                }
            } catch (RuntimeException ex) {
                throw new IllegalArgumentException("Cannot triangulate region " + owner.getId(), ex);
            }
        }
        System.out.printf("Constrained triangulation: %d regions -> %d triangles%n", faces.size(), triangles.size());
        return triangles;
    }


    private static final class AdaptiveSegment {
        final Vertex a, b;
        final List<Vertex> samples = new ArrayList<>();
        boolean adjacentToBuilding;
        /** Represent one boundary interval whose samples can be shared by its incident faces. */
        AdaptiveSegment(Vertex a, Vertex b) { this.a = a; this.b = b; }
    }

    private static final class AdaptiveFace {
        final Geometry area;
        final Geometry boundary;
        final FaceRecord owner;
        final List<List<AdaptiveSegment>> rings = new ArrayList<>();
        final Map<Vertex, Set<AdaptiveSegment>> membership = new HashMap<>();
        // A side can consist of several segments where another boundary meets the triangle.
        final Map<AdaptiveSegment, Integer> triangleSideMasks = new HashMap<>();
        /** Associate a cell's polygonal area with the terrain region that supplies its edge costs. */
        AdaptiveFace(Geometry area, FaceRecord owner) {
            // Existing synthetic-hole subtraction may return non-polygonal output.
            // Visibility only needs area components, so drop non-area parts safely.
            Geometry normalized = area;
            if (normalized == null || normalized.isEmpty()) {
                normalized = owner.getPolygon().getFactory().createMultiPolygon(new Polygon[0]);
            } else if (!(normalized instanceof org.locationtech.jts.geom.Polygonal)) {
                @SuppressWarnings("unchecked")
                List<Polygon> parts = org.locationtech.jts.geom.util.PolygonExtracter.getPolygons(normalized);
                normalized = normalized.getFactory().createMultiPolygon(parts.toArray(new Polygon[0]));
            }
            this.area = normalized; this.boundary = normalized.getBoundary(); this.owner = owner;
        }
    }

    private static final class ClearanceQuery {
        final Vertex point;
        final AdaptiveSegment excluded;
        /** Pair a sample location with the segment excluded from its nearest-boundary search. */
        ClearanceQuery(Vertex point, AdaptiveSegment excluded) { this.point = point; this.excluded = excluded; }
    }

    private static final class AdaptiveContext {
        final Graph<Vertex, RegionEdge> graph;
        final AdaptiveOptions options;
        final Map<String, Vertex> vertices = new LinkedHashMap<>();
        final Map<String, AdaptiveSegment> segments = new LinkedHashMap<>();
        final Map<Vertex, double[]> weights = new HashMap<>();
        final STRtree segmentIndex = new STRtree();
        final int triangleConeSectors;
        long visibilityTests, repairTests, floorEvents, refinementLeaves, refinementFloorLeaves;
        /** Collect the shared vertices, segments and spatial indexes for one graph construction. */
        AdaptiveContext(Graph<Vertex, RegionEdge> graph, AdaptiveOptions options, int triangleConeSectors) {
            this.graph = graph; this.options = options; this.triangleConeSectors = triangleConeSectors;
        }
        /** Return the canonical graph vertex for these coordinates. */
        Vertex vertex(Vertex v) {
            if (!Double.isFinite(v.x) || !Double.isFinite(v.y)) {
                throw new IllegalArgumentException("Non-finite coordinate.");
            }
            return internVertex(graph, vertices, v);
        }
        /** Update the minimum and maximum incident terrain weights used in the vertex's sampling radius. */
        void weight(Vertex v, double weight) {
            double[] w = weights.computeIfAbsent(v, k -> new double[] {weight, weight});
            w[0] = Math.min(w[0], weight); w[1] = Math.max(w[1], weight);
        }
        /** Find the distance to the nearest eligible boundary segment at this location. */
        double clearance(Vertex p, AdaptiveSegment excluded) {
            ClearanceQuery q = new ClearanceQuery(p, excluded);
            Object nearest = segmentIndex.nearestNeighbour(new Envelope(p.x, p.x, p.y, p.y), q,
                    (left, right) -> {
                        Object l = left.getItem(), r = right.getItem();
                        ClearanceQuery query = l instanceof ClearanceQuery ? (ClearanceQuery) l : (ClearanceQuery) r;
                        AdaptiveSegment s = l instanceof AdaptiveSegment ? (AdaptiveSegment) l : (AdaptiveSegment) r;
                        return adaptiveClearanceDistance(query, s);
                    });
            if (nearest == null) return options.maxSpacing;
            double distance = adaptiveClearanceDistance(q, (AdaptiveSegment) nearest);
            if (!Double.isFinite(distance)) return options.maxSpacing;
            return distance;
        }
    }

    /** Evaluate a spatial-index distance while excluding the query's own or incident boundary as appropriate. */
    private static double adaptiveClearanceDistance(ClearanceQuery q, AdaptiveSegment s) {
        if (q.excluded == s || (q.excluded == null && (q.point == s.a || q.point == s.b))) {
            return Double.POSITIVE_INFINITY;
        }
        return org.locationtech.jts.algorithm.Distance.pointToSegment(
                new org.locationtech.jts.geom.Coordinate(q.point.x, q.point.y),
                new org.locationtech.jts.geom.Coordinate(s.a.x, s.a.y),
                new org.locationtech.jts.geom.Coordinate(s.b.x, s.b.y));
    }

    // Build cells from polygon rings. Original faces may enclose child regions that need subtracting.
    /** Convert weighted regions into cells and register shared boundary segments, including splits at T-junctions. */
    private static List<AdaptiveFace> adaptiveFaces(List<FaceRecord> faces, AdaptiveContext ctx,
            boolean subtractChildren) {
        List<Polygon> polygons = new ArrayList<>();
        STRtree index = new STRtree();
        for (int i = 0; i < faces.size(); i++) {
            polygons.add(faces.get(i).getPolygon());
            index.insert(polygons.get(i).getEnvelopeInternal(), i);
        }
        index.build();

        List<List<Integer>> children = new ArrayList<>();
        if (subtractChildren) {
            children = buildDirectContainmentChildren(polygons, index);
        } else {
            // Constrained triangulation already produces cells with disjoint interiors.
            for (int i = 0; i < faces.size(); i++) children.add(java.util.Collections.emptyList());
        }

        // Split the graph boundary chain at existing T-junction vertices; keep the polygon rings intact.
        STRtree existingPoints = new STRtree();
        for (Vertex v : ctx.vertices.values()) existingPoints.insert(new Envelope(v.x, v.x, v.y, v.y), v);
        existingPoints.build();
        List<AdaptiveFace> result = new ArrayList<>();
        for (int i = 0; i < faces.size(); i++) {
            FaceRecord owner = faces.get(i);
            Geometry visibleArea = owner.getPolygon();
            List<List<Vertex>> rings = new ArrayList<>(owner.getRings());
            for (int child : children.get(i)) {
                rings.add(faces.get(child).getBoundary());
                visibleArea = safeDifference(visibleArea, faces.get(child).getPolygon());
            }
            AdaptiveFace face = new AdaptiveFace(visibleArea, owner);
            for (List<Vertex> input : rings) {
                List<AdaptiveSegment> ring = new ArrayList<>();
                for (int j = 0; j < input.size(); j++) {
                    Vertex a = ctx.vertex(input.get(j));
                    Vertex b = ctx.vertex(input.get((j + 1) % input.size()));
                    if (a == b) continue;
                    List<Vertex> chain = new ArrayList<>(); chain.add(a); chain.add(b);
                    @SuppressWarnings("unchecked")
                    List<Vertex> nearby = existingPoints.query(new Envelope(a.x, b.x, a.y, b.y));
                    for (Vertex v : nearby) {
                        if (v == a || v == b) continue;
                        double d = org.locationtech.jts.algorithm.Distance.pointToSegment(
                                new org.locationtech.jts.geom.Coordinate(v.x, v.y),
                                new org.locationtech.jts.geom.Coordinate(a.x, a.y),
                                new org.locationtech.jts.geom.Coordinate(b.x, b.y));
                        if (d <= GeometryUtils.EPS) chain.add(v);
                    }
                    chain.sort(java.util.Comparator.comparingDouble(v ->
                            (v.x - a.x) * (b.x - a.x) + (v.y - a.y) * (b.y - a.y)));
                    for (int k = 1; k < chain.size(); k++) {
                        Vertex u = chain.get(k - 1), v = chain.get(k);
                        String ka = vertexKey(u), kb = vertexKey(v);
                        String key = ka.compareTo(kb) < 0 ? ka + ":" + kb : kb + ":" + ka;

                        AdaptiveSegment segment = ctx.segments.computeIfAbsent(key, unused -> new AdaptiveSegment(u, v));
                        
                        if ("BAG_GEBOUWEN".equals(owner.getLayerType())) segment.adjacentToBuilding = true;

                        ring.add(segment);
                        if (!subtractChildren) face.triangleSideMasks.merge(segment, 1 << j, (x, y) -> x | y);

                        ctx.weight(u, owner.getWeight()); ctx.weight(v, owner.getWeight());
                    }
                }
                face.rings.add(ring);
            }
            result.add(face);
        }
        return result;
    }

    // Place Steiner points outside the endpoint vicinities and refine intervals along the segment.
    /** Place shared Steiner points along one boundary interval using its endpoint radii and spacing limits. */
    private static void adaptiveSamples(AdaptiveSegment s, Map<Vertex, Double> radii, AdaptiveContext ctx) {
        // Building boundaries keep their original endpoints; other eligible segments receive Steiner points.
        if (s.adjacentToBuilding) {
            s.samples.add(s.a); s.samples.add(s.b);
            return;
        }
        double length = Math.hypot(s.b.x - s.a.x, s.b.y - s.a.y);
        s.samples.add(s.a);
        if (length > 2 * ctx.options.minSpacing) {
            // Eq. (16): start with epsilon times the local radius at each end. Limit
            // that offset by the spacing parameters and by a quarter of this segment,
            // leaving a middle interval for recursive refinement.
            double rawA = ctx.options.epsilon * radii.get(s.a);
            double rawB = ctx.options.epsilon * radii.get(s.b);
            if (rawA < ctx.options.minSpacing || rawB < ctx.options.minSpacing) ctx.floorEvents++;
            double a = Math.min(length / 4, Math.min(ctx.options.maxSpacing,
                    Math.max(ctx.options.minSpacing, rawA)));
            double b = length - Math.min(length / 4, Math.min(ctx.options.maxSpacing,
                    Math.max(ctx.options.minSpacing, rawB)));
            Vertex left = adaptivePoint(s, a / length), right = adaptivePoint(s, b / length);
            s.samples.add(ctx.vertex(left));
            adaptiveRefine(s, a, b, left, right, length, 0, ctx);
        } else ctx.floorEvents++;
        s.samples.add(s.b);
    }

    // Unique segments are counted once, even when shared by neighbouring cells.
    /** Aggregate spacing and refinement measurements for the prepared graph metadata. */
    private static Map<String, Double> samplingStatistics(AdaptiveContext ctx, Map<Vertex, Double> radii) {
        Map<String, Double> out = new java.util.TreeMap<>();
        List<Double> gaps = new ArrayList<>(), offsets = new ArrayList<>(), clearances = new ArrayList<>(), ratios = new ArrayList<>();
        long buildings = 0, shortSegments = 0, sampled = 0, floor = 0, cap = 0, sensitive = 0;
        long[] bins = new long[7];
        double[] limits = {5, 10, 25, 50, 100, 200};
        for (AdaptiveSegment s : ctx.segments.values()) {
            double length = Math.hypot(s.b.x-s.a.x, s.b.y-s.a.y);
            // Building boundaries keep their original endpoints; other eligible segments receive Steiner points.
        if (s.adjacentToBuilding) { buildings++; continue; }
            if (length <= 2 * ctx.options.minSpacing) { shortSegments++; continue; }
            sampled++;
            for (Vertex v : new Vertex[] {s.a, s.b}) {
                double[] w = ctx.weights.get(v);
                double ratio = w[0]/w[1], raw = ctx.options.epsilon*radii.get(v);
                double upper = Math.min(length/4, ctx.options.maxSpacing);
                ratios.add(ratio); clearances.add(radii.get(v)*5/ratio);
                offsets.add(Math.min(upper, Math.max(ctx.options.minSpacing, raw)));
                // Exclusive categories: a short-segment cap can override the floor.
                if (upper <= ctx.options.minSpacing || raw >= upper) cap++;
                else if (raw <= ctx.options.minSpacing) floor++;
                else sensitive++;
            }
            for (int i=1; i<s.samples.size(); i++) {
                Vertex a=s.samples.get(i-1), b=s.samples.get(i);
                double gap=Math.hypot(b.x-a.x,b.y-a.y);
                gaps.add(gap);
                int bin=0; while (bin<limits.length && gap>limits[bin]) bin++;
                bins[bin]++;
            }
        }
        out.put("segments_total", (double)ctx.segments.size());
        out.put("segments_building_skipped", (double)buildings);
        out.put("segments_short_skipped", (double)shortSegments);
        out.put("segments_sampled", (double)sampled);
        summarize(out,"gap_m",gaps); summarize(out,"endpoint_offset_m",offsets);
        summarize(out,"endpoint_clearance_m",clearances); summarize(out,"endpoint_weight_ratio",ratios);
        out.put("endpoint_offsets_floor_limited", (double)floor);
        out.put("endpoint_offsets_cap_limited", (double)cap);
        out.put("endpoint_offsets_weight_sensitive", (double)sensitive);
        if (!offsets.isEmpty()) {
            out.put("endpoint_offsets_floor_pct",100.0*floor/offsets.size());
            out.put("endpoint_offsets_weight_sensitive_pct",100.0*sensitive/offsets.size());
        }
        out.put("refinement_intervals",(double)ctx.refinementLeaves);
        out.put("refinement_floor_only_intervals",(double)ctx.refinementFloorLeaves);
        if (ctx.refinementLeaves>0) out.put("refinement_floor_only_pct",100.0*ctx.refinementFloorLeaves/ctx.refinementLeaves);
        String[] labels={"0_to_5","gt5_to_10","gt10_to_25","gt25_to_50","gt50_to_100","gt100_to_200","gt200"};
        for(int i=0;i<bins.length;i++) out.put("gap_bin_"+labels[i]+"_count",(double)bins[i]);
        return java.util.Collections.unmodifiableMap(out);
    }

    /** Add descriptive statistics for one collection of sampling measurements. */
    private static void summarize(Map<String,Double> out,String name,List<Double> values) {
        out.put(name+"_count",(double)values.size());
        if(values.isEmpty()) return;
        values.sort(Double::compare);
        int n=values.size();
        out.put(name+"_min",values.get(0)); out.put(name+"_max",values.get(n-1));
        out.put(name+"_mean",values.stream().mapToDouble(Double::doubleValue).average().orElseThrow());
        out.put(name+"_median",(values.get((n-1)/2)+values.get(n/2))/2);
        out.put(name+"_p95",values.get((int)Math.ceil(0.95*n)-1));
    }

    /** Interpolate a boundary vertex at the given fraction of the segment length. */
    private static Vertex adaptivePoint(AdaptiveSegment s, double t) {
        return new Vertex(s.a.x + t * (s.b.x - s.a.x), s.a.y + t * (s.b.y - s.a.y), false);
    }

    /** Bisect an interval until the clearance-based spacing criterion or the minimum spacing floor is reached. */
    private static void adaptiveRefine(AdaptiveSegment s, double a, double b, Vertex left, Vertex right,
            double length, int depth, AdaptiveContext ctx) {
        double gap = b - a;
        double clearance = Math.min(ctx.clearance(left, s), ctx.clearance(right, s));
        // Distance to a fixed set is 1-Lipschitz: this conservative rule also
        // controls an unseen dip between the interval endpoints.
        // Eq. (17) limits gaps using the smaller endpoint clearance. The separate
        // 2 * minSpacing stop prevents further subdivision in narrow corridors.
        double allowed = Math.min(ctx.options.maxSpacing,
                ctx.options.epsilon * clearance / (1 + ctx.options.epsilon));
        if (gap <= allowed || gap <= 2 * ctx.options.minSpacing) {
            if (ctx.options.collectSamplingStatistics) {
                ctx.refinementLeaves++;
                if (gap > allowed) ctx.refinementFloorLeaves++;
            }
            if (gap > allowed) ctx.floorEvents++;
            s.samples.add(ctx.vertex(right));
            return;
        }
        if (depth >= 60) throw new IllegalArgumentException("Adaptive sampling failed to converge.");
        double mid = (a + b) / 2;
        Vertex center = adaptivePoint(s, mid / length);
        adaptiveRefine(s, a, mid, left, center, length, depth + 1, ctx);
        adaptiveRefine(s, mid, b, center, right, length, depth + 1, ctx);
    }

    // Sections 4.3.2 and 4.3.3 use different tests for a proposed chord. A chord
    // across a concave polygon can cut through a hole or leave its terrain region.
    // A triangle contains every chord between its boundary points, so a connection
    // between different sides needs no polygon visibility test.
    /** Connect boundary chains and eligible interior chords for one cell using its visibility policy. */
    private static void adaptiveConnections(AdaptiveFace face, AdaptiveContext ctx, boolean convexTriangle) {
        boolean boundaryOnly = "BAG_GEBOUWEN".equals(face.owner.getLayerType());
        // A corner belongs to both incident sides.
        Map<Vertex, Integer> triangleNodeSides = convexTriangle ? new HashMap<>() : null;
        java.util.LinkedHashSet<Vertex> unique = new java.util.LinkedHashSet<>();
        for (List<AdaptiveSegment> ring : face.rings) for (AdaptiveSegment s : ring) {
            unique.addAll(s.samples);
            for (Vertex v : s.samples) {
                face.membership.computeIfAbsent(v, k -> new HashSet<>()).add(s);
                // Interior side samples inherit the side of their boundary segment.
                if (convexTriangle) triangleNodeSides.merge(v, face.triangleSideMasks.get(s), (x, y) -> x | y);
            }
        }
        List<Vertex> nodes = new ArrayList<>(unique);
        if (nodes.size() < 2) return;
        Map<Vertex, Integer> indices = new HashMap<>();
        for (int i = 0; i < nodes.size(); i++) indices.put(nodes.get(i), i);
        AdaptiveComponents components = new AdaptiveComponents(nodes.size());
        for (List<AdaptiveSegment> ring : face.rings) {
            for (AdaptiveSegment s : ring) {
                for (int i = 1; i < s.samples.size(); i++) {
                    adaptiveAdd(ctx.graph, s.samples.get(i - 1), s.samples.get(i), face.owner);
                    components.join(indices.get(s.samples.get(i - 1)), indices.get(s.samples.get(i)));
                }
            }
        }
        if (boundaryOnly) return;
        if (convexTriangle && ctx.triangleConeSectors > 0) {
            triangleConeConnections(nodes, triangleNodeSides, face.owner, ctx);
            // Consecutive boundary edges already connect the triangle boundary cycle.
            if (components.count != 1) throw new IllegalStateException("Disconnected triangle boundary");
            return;
        }

        AdaptiveVisibility prepared = convexTriangle ? null : new AdaptiveVisibility(face.area);
        if (ctx.options.fullVisibility || nodes.size() <= ctx.options.fullVisibilityLimit) {
            for (int i = 0; i < nodes.size(); i++) for (int j = i + 1; j < nodes.size(); j++) {
                if (adaptiveCanConnect(nodes.get(i), nodes.get(j), prepared, face, ctx, triangleNodeSides)) {
                    adaptiveAdd(ctx.graph, nodes.get(i), nodes.get(j), face.owner); components.join(i, j);
                }
            }
        } else {
            AdaptiveTree tree = new AdaptiveTree(nodes, 0);
            Set<Integer> sources = new java.util.LinkedHashSet<>();
            int stride = Math.max(1, (int) Math.ceil(nodes.size() / (double) AdaptiveOptions.MAX_DISTRIBUTED_SOURCES));
            for (int i = 0; i < nodes.size(); i += stride) sources.add(i);
            // Give every ring distributed anchors, including small holes that
            // a whole-face stride could otherwise skip.
            for (List<AdaptiveSegment> ring : face.rings) {
                for (int anchor = 0; anchor < Math.min(3, ring.size()); anchor++) {
                    sources.add(indices.get(ring.get(anchor * ring.size() / Math.min(3, ring.size())).a));
                }
            }
            for (int i : sources) {
                Vertex source = nodes.get(i);
                // Query each angular sector spatially, so dense nearby boundary
                // samples cannot consume the entire budget before distant
                // interior directions are considered.
                for (int sector = 0; sector < ctx.options.angleSectors; sector++) {
                    AdaptiveNearest nearest = new AdaptiveNearest(tree, source, sector, ctx.options.angleSectors);
                    int budget = ctx.options.candidateLimit / ctx.options.angleSectors
                            + (sector < ctx.options.candidateLimit % ctx.options.angleSectors ? 1 : 0);
                    int checked = 0;
                    while (nearest.hasNext() && checked < budget) {
                        Vertex target = nearest.next();
                        if (target == null) break;
                        if (source == target) continue;
                        checked++;
                        if (adaptiveCanConnect(source, target, prepared, face, ctx, triangleNodeSides)) {
                            adaptiveAdd(ctx.graph, source, target, face.owner);
                            components.join(i, indices.get(target));
                            break;
                        }
                    }
                }
            }
            // For nonconvex faces, try a bounded number of extra visibility edges to join local components.
            long repairBudget = convexTriangle ? 0 : Math.max(4096L, 8L * nodes.size());
            for (int i = 0; i < nodes.size() && components.count > 1 && repairBudget > 0; i++) {
                Vertex source = nodes.get(i);
                AdaptiveNearest nearest = new AdaptiveNearest(tree, source);
                while (nearest.hasNext() && components.count > 1 && repairBudget-- > 0) {
                    Vertex target = nearest.next();
                    int j = indices.get(target);
                    if (components.root(i) == components.root(j)) continue;
                    ctx.repairTests++;
                    if (adaptiveCanConnect(source, target, prepared, face, ctx, triangleNodeSides)) {
                        adaptiveAdd(ctx.graph, source, target, face.owner); components.join(i, j);
                    }
                }
            }
        }
        if (components.count > 1) {
            System.out.println("Unconnected boundary components in region " + face.owner.getId() + ": " + components.count);
        }
    }

    /** Separate target-side searches prevent an edge toward one side from suppressing
     * every connection toward another side. A replacement can then finish along the
     * retained boundary chain of that same target side. All selected edges stay within
     * their convex triangle. The undirected union includes selections from either end.
     */
    private static void triangleConeConnections(List<Vertex> nodes, Map<Vertex, Integer> sideMasks,
                                               FaceRecord owner, AdaptiveContext ctx) {
        AdaptiveTree[] sides = new AdaptiveTree[3];
        for (int side = 0; side < 3; side++) {
            List<Vertex> points = new ArrayList<>();
            for (Vertex v : nodes) if ((sideMasks.get(v) & (1 << side)) != 0) points.add(v);
            if (points.isEmpty()) throw new IllegalStateException("Triangle side has no vertices");
            sides[side] = new AdaptiveTree(points, 0);
        }
        for (Vertex source : nodes) {
            int sourceMask = sideMasks.get(source);
            for (int side = 0; side < 3; side++) {
                if ((sourceMask & (1 << side)) != 0) continue; // already linked along boundary
                for (int sector = 0; sector < ctx.triangleConeSectors; sector++) {
                    AdaptiveNearest nearest = new AdaptiveNearest(sides[side], source, sector, ctx.triangleConeSectors);
                    while (nearest.hasNext()) {
                        Vertex target = nearest.next();
                        if (target == null) break;
                        if (source == target || (sourceMask & sideMasks.get(target)) != 0) continue;
                        adaptiveAdd(ctx.graph, source, target, owner);
                        break;
                    }
                }
            }
        }
    }

    /** Check whether a candidate chord is allowed by the cell geometry and its boundary-side rules. */
    private static boolean adaptiveCanConnect(Vertex a, Vertex b,
            AdaptiveVisibility prepared, AdaptiveFace face, AdaptiveContext ctx,
            Map<Vertex, Integer> triangleNodeSides) {
        if (triangleNodeSides != null) {
            // Same-side travel already has a consecutive boundary chain. Any
            // other pair lies within this convex triangle and may connect directly.
            return a != b && (triangleNodeSides.get(a) & triangleNodeSides.get(b)) == 0;
        }
        return adaptiveVisible(a, b, prepared, face, ctx);
    }


    /** Test a candidate segment against the face visibility constraints. */
    private static boolean adaptiveVisible(Vertex a, Vertex b,
            AdaptiveVisibility prepared, AdaptiveFace face, AdaptiveContext ctx) {
        ctx.visibilityTests++;
        // These points already have a consecutive boundary chain. Avoid
        // constructing/testing a redundant visibility shortcut along that edge.
        Set<AdaptiveSegment> first = face.membership.get(a), second = face.membership.get(b);
        if (first != null && second != null) {
            for (AdaptiveSegment edge : first) if (second.contains(edge)) return false;
        }
        return prepared.visible(a, b);
    }

    // Use nearby boundary intersections to split the candidate segment. Test each open
    // interval separately because a chord can leave and re-enter a nonconvex face.
    private static final class AdaptiveVisibility {
        final STRtree boundaries = new STRtree();
        final org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator locator;
        final boolean empty;
        /** Index the face boundary so repeated chord checks can examine nearby segments. */
        AdaptiveVisibility(Geometry area) {
            Geometry normalized = area;
            if (normalized != null && !normalized.isEmpty()
                    && !(normalized instanceof org.locationtech.jts.geom.Polygonal)) {
                @SuppressWarnings("unchecked")
                List<Polygon> parts = org.locationtech.jts.geom.util.PolygonExtracter.getPolygons(normalized);
                normalized = normalized.getFactory().createMultiPolygon(parts.toArray(new Polygon[0]));
            }
            empty = normalized == null || normalized.isEmpty();
            if (empty) {
                locator = null;
                return;
            }
            locator = new org.locationtech.jts.algorithm.locate.IndexedPointInAreaLocator(normalized);
            Geometry boundary = normalized.getBoundary();
            for (int i = 0; i < boundary.getNumGeometries(); i++) {
                org.locationtech.jts.geom.Coordinate[] c = boundary.getGeometryN(i).getCoordinates();
                for (int j = 1; j < c.length; j++) {
                    boundaries.insert(new Envelope(c[j - 1], c[j]),
                            new org.locationtech.jts.geom.Coordinate[] {c[j - 1], c[j]});
                }
            }
            boundaries.build();
        }
        /** Split a chord at boundary intersections and check its interior intervals against the face. */
        boolean visible(Vertex a, Vertex b) {
            if (empty || locator == null || a.equals(b)) return false;
            org.locationtech.jts.geom.Coordinate start = new org.locationtech.jts.geom.Coordinate(a.x, a.y);
            org.locationtech.jts.geom.Coordinate end = new org.locationtech.jts.geom.Coordinate(b.x, b.y);
            if (locator.locate(start) == org.locationtech.jts.geom.Location.EXTERIOR
                    || locator.locate(end) == org.locationtech.jts.geom.Location.EXTERIOR) return false;
            double dx = b.x - a.x, dy = b.y - a.y;
            boolean useX = Math.abs(dx) >= Math.abs(dy);
            List<Double> cuts = new ArrayList<>(); cuts.add(0.0); cuts.add(1.0);
            org.locationtech.jts.algorithm.RobustLineIntersector intersection =
                    new org.locationtech.jts.algorithm.RobustLineIntersector();
            @SuppressWarnings("unchecked")
            List<org.locationtech.jts.geom.Coordinate[]> nearby = boundaries.query(new Envelope(start, end));
            for (org.locationtech.jts.geom.Coordinate[] edge : nearby) {
                intersection.computeIntersection(start, end, edge[0], edge[1]);
                for (int i = 0; i < intersection.getIntersectionNum(); i++) {
                    org.locationtech.jts.geom.Coordinate point = intersection.getIntersection(i);
                    double t = useX ? (point.x - a.x) / dx : (point.y - a.y) / dy;
                    if (t > 0 && t < 1) cuts.add(t);
                }
            }
            cuts.sort(Double::compare);
            boolean interior = false;
            for (int i = 1; i < cuts.size(); i++) {
                double left = cuts.get(i - 1), right = cuts.get(i);
                if (left == right) continue;
                double t = left + (right - left) / 2;
                if (!(t > left && t < right)) return false; // conservative at numerical resolution
                int location = locator.locate(new org.locationtech.jts.geom.Coordinate(a.x + t * dx, a.y + t * dy));
                if (location == org.locationtech.jts.geom.Location.EXTERIOR) return false;
                interior |= location == org.locationtech.jts.geom.Location.INTERIOR;
            }
            // Boundary-only travel is represented by consecutive boundary edges.
            return interior;
        }
    }

    /** Insert the region's weighted edge or retain the cheaper traversal on a shared connection. */
    private static void adaptiveAdd(Graph<Vertex, RegionEdge> graph, Vertex a, Vertex b, FaceRecord owner) {
        if (a == b) return;
        double cost = owner.getWeight() * Math.hypot(a.x - b.x, a.y - b.y);
        if (!(cost > 0) || !Double.isFinite(cost)) throw new IllegalArgumentException("Invalid edge cost.");
        RegionEdge old = graph.getEdge(a, b);
        if (old != null && graph.getEdgeWeight(old) <= cost) return;
        // Replace both cost and metadata when the neighbouring region is cheaper.
        if (old != null) graph.removeEdge(old);
        RegionEdge edge = new RegionEdge(owner.getId());
        graph.addEdge(a, b, edge); graph.setEdgeWeight(edge, cost);
    }

    private static final class AdaptiveComponents {
        final int[] parent, size;
        int count;
        /** Initialise a disjoint-set structure with one component per local graph node. */
        AdaptiveComponents(int n) {
            parent = new int[n]; size = new int[n]; count = n;
            for (int i = 0; i < n; i++) { parent[i] = i; size[i] = 1; }
        }
        /** Find the representative of a node's local connectivity component. */
        int root(int x) { while (x != parent[x]) { parent[x] = parent[parent[x]]; x = parent[x]; } return x; }
        /** Merge the components containing two local nodes. */
        void join(int a, int b) {
            a = root(a); b = root(b); if (a == b) return;
            if (size[a] < size[b]) { int t = a; a = b; b = t; }
            parent[b] = a; size[a] += size[b]; count--;
        }
    }

    // Visit k-d tree nodes in distance order to find nearby candidates without sorting all vertices.
    private static final class AdaptiveTree {
        final Vertex point;
        final AdaptiveTree left, right;
        final Envelope bounds = new Envelope();
        /** Partition candidate vertices by coordinate for spatial nearest-neighbour searches. */
        AdaptiveTree(List<Vertex> input, int depth) {
            List<Vertex> sorted = new ArrayList<>(input);
            sorted.sort(depth % 2 == 0
                    ? java.util.Comparator.comparingDouble((Vertex v) -> v.x).thenComparingDouble(v -> v.y)
                    : java.util.Comparator.comparingDouble((Vertex v) -> v.y).thenComparingDouble(v -> v.x));
            int mid = sorted.size() / 2; point = sorted.get(mid);
            left = mid == 0 ? null : new AdaptiveTree(sorted.subList(0, mid), depth + 1);
            right = mid + 1 == sorted.size() ? null : new AdaptiveTree(sorted.subList(mid + 1, sorted.size()), depth + 1);
            bounds.expandToInclude(point.x, point.y);
            if (left != null) bounds.expandToInclude(left.bounds);
            if (right != null) bounds.expandToInclude(right.bounds);
        }
    }

    private static final class AdaptiveNearest {
        private static final class Entry {
            final AdaptiveTree tree; final Vertex point; final double distance; final long sequence;
            /** Record a queued point or subtree with its distance bound and ordering tie-breaker. */
            Entry(AdaptiveTree tree, Vertex point, double distance, long sequence) {
                this.tree = tree; this.point = point; this.distance = distance; this.sequence = sequence;
            }
        }
        final Vertex source;
        final int sector, sectors;
        final java.util.PriorityQueue<Entry> queue = new java.util.PriorityQueue<>(
                java.util.Comparator.comparingDouble((Entry e) -> e.distance).thenComparingLong(e -> e.sequence));
        long sequence;
        /** Initialise a distance-ordered search over the candidate tree from a source vertex. */
        AdaptiveNearest(AdaptiveTree tree, Vertex source) { this(tree, source, 0, 1); }
        /** Initialise a distance-ordered search over the candidate tree from a source vertex. */
        AdaptiveNearest(AdaptiveTree tree, Vertex source, int sector, int sectors) {
            this.source = source; this.sector = sector; this.sectors = sectors; add(tree);
        }
        /** Check whether a candidate point lies in this search's angular sector. */
        boolean accepts(Vertex p) {
            if (sectors == 1) return true;
            double angle = Math.atan2(p.y - source.y, p.x - source.x) + Math.PI;
            return Math.min(sectors - 1, (int) (angle * sectors / (2 * Math.PI))) == sector;
        }
        /** Test whether a subtree's bounds could contain a candidate in the requested sector. */
        boolean intersectsSector(Envelope box) {
            if (sectors == 1) return true;
            double start = -Math.PI + 2 * Math.PI * sector / sectors;
            double end = -Math.PI + 2 * Math.PI * (sector + 1) / sectors;
            double maximumStart = Double.NEGATIVE_INFINITY, minimumEnd = Double.POSITIVE_INFINITY;
            for (double x : new double[] {box.getMinX(), box.getMaxX()}) {
                for (double y : new double[] {box.getMinY(), box.getMaxY()}) {
                    maximumStart = Math.max(maximumStart, Math.cos(start) * (y - source.y) - Math.sin(start) * (x - source.x));
                    minimumEnd = Math.min(minimumEnd, Math.cos(end) * (y - source.y) - Math.sin(end) * (x - source.x));
                }
            }
            // Conservative rejection only; exact angle filtering occurs at points.
            return maximumStart >= -1e-9 && minimumEnd <= 1e-9;
        }
        /** Queue an eligible subtree or point for distance-ordered exploration. */
        void add(AdaptiveTree tree) {
            if (tree != null && intersectsSector(tree.bounds)) queue.add(new Entry(tree, null,
                    tree.bounds.distance(new Envelope(source.x, source.x, source.y, source.y)), sequence++));
        }
        /** Check whether any points or unexplored subtrees remain in the search queue. */
        boolean hasNext() { return !queue.isEmpty(); }
        /** Expand nearer subtrees until the next eligible candidate vertex is found. */
        Vertex next() {
            while (!queue.isEmpty()) {
                Entry entry = queue.remove();
                if (entry.point != null) return entry.point;
                AdaptiveTree t = entry.tree;
                if (accepts(t.point)) queue.add(new Entry(null, t.point,
                        Math.hypot(t.point.x - source.x, t.point.y - source.y), sequence++));
                add(t.left); add(t.right);
            }
            return null; // sector may contain bounding boxes but no actual point
        }
    }


}
