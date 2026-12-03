package org.atlasalign.application.manual;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.atlasalign.core.Point2D;

/** Fixed source-space support and a once-captured reference for one Border request. */
final class StrictBorderLocality {
    private final ManualHemisphereWarp2D.AtlasSide side;
    private final Optional<ManualHemisphereWarp2D> originalPrior;
    private final List<List<Point2D>> exterior;
    private final double bandWidth;
    private ManualHemisphereWarp2D.SideSnapshot reference;
    private List<CoreTriangle> coreTriangles = List.of();
    private List<CoreEdge> coreEdges = List.of();
    private SpatialBuckets<CoreTriangle> triangleIndex;
    private SpatialBuckets<CoreEdge> edgeIndex;
    private final java.util.function.BooleanSupplier cancelled;
    private boolean conformingExterior;

    StrictBorderLocality(BoundaryWarpRequest request) {
        this(request, () -> false);
    }

    StrictBorderLocality(BoundaryWarpRequest request, java.util.function.BooleanSupplier cancelled) {
        this.cancelled = cancelled;
        side = request.targetSide();
        originalPrior = request.priorWarp();
        conformingExterior = originalPrior.isEmpty();
        final var paths = new ArrayList<List<Point2D>>();
        double minX = Double.POSITIVE_INFINITY, maxX = Double.NEGATIVE_INFINITY;
        double minY = Double.POSITIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (var arc : request.exteriorArcs()) {
            final var points = new ArrayList<Point2D>();
            for (var sample : arc.samples()) {
                final var point = originalPrior.map(w -> w.inverse(side, sample.point()))
                        .orElse(sample.point());
                points.add(point);
                minX = Math.min(minX, point.x());
                maxX = Math.max(maxX, point.x());
                minY = Math.min(minY, point.y());
                maxY = Math.max(maxY, point.y());
            }
            if (arc.closed()) points.add(points.get(0));
            paths.add(List.copyOf(points));
        }
        exterior = List.copyOf(paths);
        // The support follows the actual selected exterior, not the preview cage.
        // A floor accommodates the reduced mesh on small outlines; the cap keeps
        // a large image from expanding the band into deep anatomy.
        bandWidth = Math.max(24.0, Math.min(48.0, .18 * Math.min(maxX - minX, maxY - minY)));
        originalPrior.ifPresent(w -> w.snapshot().sides().stream()
                .filter(s -> s.atlasSide() == side).findFirst().ifPresent(this::captureReference));
    }

    /** The identity reference is captured before the first movement and never replaced by a guide. */
    void captureReference(ManualHemisphereWarp2D.SideSnapshot snapshot) {
        if (reference != null) return;
        if (snapshot.atlasSide() != side) throw new IllegalArgumentException("Wrong Border reference side");
        final var triangles = new ArrayList<CoreTriangle>();
        final var edges = new java.util.LinkedHashSet<CoreEdge>();
        for (var t : snapshot.triangles()) {
            checkCancelled();
            final var a = snapshot.vertices().get(t.a()).source();
            final var b = snapshot.vertices().get(t.b()).source();
            final var c = snapshot.vertices().get(t.c()).source();
            if (!triangleOutsideBand(a, b, c)) continue;
            triangles.add(new CoreTriangle(a, b, c));
            edges.add(CoreEdge.ordered(a, b));
            edges.add(CoreEdge.ordered(b, c));
            edges.add(CoreEdge.ordered(c, a));
        }
        coreTriangles = List.copyOf(triangles);
        coreEdges = List.copyOf(edges);
        triangleIndex = new SpatialBuckets<>(snapshot.polygon());
        edgeIndex = new SpatialBuckets<>(snapshot.polygon());
        for (var t : coreTriangles) {
            checkCancelled();
            triangleIndex.add(t, t.a(), t.b(), t.c());
        }
        for (var e : coreEdges) {
            checkCancelled();
            edgeIndex.add(e, e.a(), e.b());
        }
        reference = snapshot;
    }

    Optional<ManualHemisphereWarp2D.SideSnapshot> reference() { return Optional.ofNullable(reference); }

    List<CoreTriangle> coreTriangles() { return coreTriangles; }

    List<List<Point2D>> exteriorPaths() { return exterior; }

    double supportWidth() { return bandWidth; }

    boolean usesConformingExterior() { return conformingExterior; }

    void enableConformingExterior() { conformingExterior = true; }

    boolean inCore(Point2D point) {
        if (triangleIndex == null) return false;
        for (var triangle : triangleIndex.at(point)) {
            checkCancelled();
            if (triangle.contains(point)) return true;
        }
        return false;
    }

    /** Includes collinear child edges introduced by later boundary refinement. */
    boolean protectsEdge(Point2D a, Point2D b) {
        if (edgeIndex == null) return false;
        for (var edge : edgeIndex.at(a)) {
            checkCancelled();
            if (edge.contains(a) && edge.contains(b)) return true;
        }
        return false;
    }

    private void checkCancelled() {
        if (cancelled.getAsBoolean()) throw new java.util.concurrent.CancellationException("Border calculation cancelled");
    }

    /** Small source-space buckets avoid scanning the entire saved mesh for every new vertex. */
    private static final class SpatialBuckets<T> {
        private static final int SIDE = 32;
        private final double minX, minY, cellWidth, cellHeight;
        private final java.util.Map<Integer, List<T>> cells = new java.util.HashMap<>();

        SpatialBuckets(List<Point2D> polygon) {
            minX = polygon.stream().mapToDouble(Point2D::x).min().orElseThrow();
            minY = polygon.stream().mapToDouble(Point2D::y).min().orElseThrow();
            cellWidth = Math.max(1e-7, (polygon.stream().mapToDouble(Point2D::x).max().orElseThrow() - minX) / SIDE);
            cellHeight = Math.max(1e-7, (polygon.stream().mapToDouble(Point2D::y).max().orElseThrow() - minY) / SIDE);
        }

        void add(T item, Point2D... points) {
            double left = Double.POSITIVE_INFINITY, top = left;
            double right = Double.NEGATIVE_INFINITY, bottom = right;
            for (var p : points) {
                left = Math.min(left, p.x()); right = Math.max(right, p.x());
                top = Math.min(top, p.y()); bottom = Math.max(bottom, p.y());
            }
            for (int x = column(left - 1e-7); x <= column(right + 1e-7); x++)
                for (int y = row(top - 1e-7); y <= row(bottom + 1e-7); y++)
                    cells.computeIfAbsent(y * SIDE + x, ignored -> new ArrayList<>()).add(item);
        }

        List<T> at(Point2D p) { return cells.getOrDefault(row(p.y()) * SIDE + column(p.x()), List.of()); }
        private int column(double x) { return Math.max(0, Math.min(SIDE - 1, (int) Math.floor((x - minX) / cellWidth))); }
        private int row(double y) { return Math.max(0, Math.min(SIDE - 1, (int) Math.floor((y - minY) / cellHeight))); }
    }

    record CoreTriangle(Point2D a, Point2D b, Point2D c) {
        boolean contains(Point2D p) {
            if (p.x() < Math.min(a.x(), Math.min(b.x(), c.x())) - 1e-8
                    || p.x() > Math.max(a.x(), Math.max(b.x(), c.x())) + 1e-8
                    || p.y() < Math.min(a.y(), Math.min(b.y(), c.y())) - 1e-8
                    || p.y() > Math.max(a.y(), Math.max(b.y(), c.y())) + 1e-8) return false;
            final double ab = cross(a, b, p), bc = cross(b, c, p), ca = cross(c, a, p);
            return (ab >= -1e-8 && bc >= -1e-8 && ca >= -1e-8)
                    || (ab <= 1e-8 && bc <= 1e-8 && ca <= 1e-8);
        }
    }

    private record CoreEdge(Point2D a, Point2D b) {
        static CoreEdge ordered(Point2D a, Point2D b) {
            return a.x() < b.x() || (a.x() == b.x() && a.y() <= b.y())
                    ? new CoreEdge(a, b) : new CoreEdge(b, a);
        }
        boolean contains(Point2D p) {
            return p.x() >= Math.min(a.x(), b.x()) - 1e-7
                    && p.x() <= Math.max(a.x(), b.x()) + 1e-7
                    && p.y() >= Math.min(a.y(), b.y()) - 1e-7
                    && p.y() <= Math.max(a.y(), b.y()) + 1e-7
                    && pointSegmentDistance(p, a, b) <= 1e-7;
        }
    }

    ManualHemisphereWarp2D.AtlasSide side() { return side; }

    Optional<ManualHemisphereWarp2D> originalPrior() { return originalPrior; }

    Point2D originalMap(Point2D source) {
        return originalPrior.map(w -> w.apply(side, source)).orElse(source);
    }

    boolean outsideBand(Point2D point) { return distanceToExterior(point) > bandWidth; }

    /** A whole source triangle is core only when no exterior segment approaches it. */
    boolean triangleOutsideBand(Point2D a, Point2D b, Point2D c) {
        for (var path : exterior) for (int i = 1; i < path.size(); i++) {
            final var u = path.get(i - 1);
            final var v = path.get(i);
            if (insideTriangle(u, a, b, c) || insideTriangle(v, a, b, c)
                    || segmentDistance(u, v, a, b) <= bandWidth
                    || segmentDistance(u, v, b, c) <= bandWidth
                    || segmentDistance(u, v, c, a) <= bandWidth) return false;
        }
        return true;
    }

    private static boolean insideTriangle(Point2D p, Point2D a, Point2D b, Point2D c) {
        final double ab = cross(a, b, p), bc = cross(b, c, p), ca = cross(c, a, p);
        return (ab >= 0 && bc >= 0 && ca >= 0) || (ab <= 0 && bc <= 0 && ca <= 0);
    }

    private static double cross(Point2D a, Point2D b, Point2D c) {
        return (b.x() - a.x()) * (c.y() - a.y())
                - (b.y() - a.y()) * (c.x() - a.x());
    }

    private static double segmentDistance(Point2D a, Point2D b, Point2D c, Point2D d) {
        final double abC = cross(a, b, c), abD = cross(a, b, d);
        final double cdA = cross(c, d, a), cdB = cross(c, d, b);
        if (abC * abD <= 0 && cdA * cdB <= 0
                && Math.max(Math.min(a.x(), b.x()), Math.min(c.x(), d.x()))
                        <= Math.min(Math.max(a.x(), b.x()), Math.max(c.x(), d.x()))
                && Math.max(Math.min(a.y(), b.y()), Math.min(c.y(), d.y()))
                        <= Math.min(Math.max(a.y(), b.y()), Math.max(c.y(), d.y()))) return 0;
        return Math.min(Math.min(pointSegmentDistance(a, c, d), pointSegmentDistance(b, c, d)),
                Math.min(pointSegmentDistance(c, a, b), pointSegmentDistance(d, a, b)));
    }

    private static double pointSegmentDistance(Point2D p, Point2D a, Point2D b) {
        final double dx = b.x() - a.x(), dy = b.y() - a.y();
        final double square = dx * dx + dy * dy;
        final double t = square == 0 ? 0 : Math.max(0, Math.min(1,
                ((p.x() - a.x()) * dx + (p.y() - a.y()) * dy) / square));
        return Math.hypot(p.x() - a.x() - t * dx, p.y() - a.y() - t * dy);
    }

    double distanceToExterior(Point2D point) {
        double best = Double.POSITIVE_INFINITY;
        for (var path : exterior) for (int i = 1; i < path.size(); i++) {
            final var a = path.get(i - 1);
            final var b = path.get(i);
            best = Math.min(best, pointSegmentDistance(point, a, b));
        }
        return best;
    }
}
