package org.atlasalign.application.roi;

import java.awt.geom.Area;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;
import java.awt.geom.PathIterator;
import java.awt.geom.Rectangle2D;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.TreeSet;
import org.atlasalign.core.Point2D;

/** Source-coordinate boolean geometry used by reviewer ROI trimming. */
final class ReviewerRoiGeometry {

    record TrimGeometry(
            ReviewerRoiSession.TrimStatus status,
            List<List<ReviewerRoiSession.TrimContour>> affectedComponents,
            List<ReviewerRoiSession.TrimContour> remainingContours) {
        TrimGeometry {
            status = Objects.requireNonNull(status, "status");
            affectedComponents = affectedComponents.stream()
                    .map(List::copyOf).toList();
            remainingContours = List.copyOf(remainingContours);
        }
    }

    private record Ring(
            List<Point2D> vertices,
            Path2D path,
            double absoluteArea,
            Point2D interior,
            double minimumX,
            double minimumY,
            double maximumX,
            double maximumY,
            int parent,
            int depth) {
        private Ring withParent(final int updatedParent,
                final int updatedDepth) {
            return new Ring(vertices, path, absoluteArea, interior,
                    minimumX, minimumY, maximumX, maximumY,
                    updatedParent, updatedDepth);
        }
    }

    private record Edge(Point2D first, Point2D second) {
    }

    private record Crossing(Edge edge, double y) {
    }

    private record Component(Area area,
            List<ReviewerRoiSession.TrimContour> contours,
            double minimumX,
            double minimumY,
            double maximumX,
            double maximumY) {
    }

    private ReviewerRoiGeometry() {
    }

    static TrimGeometry removeAt(
            final ReviewerRoi roi,
            final Point2D sourcePoint) {
        final Area original = areaOf(roi);
        final List<Component> components = components(original);
        final Component target = components.stream()
                .filter(component -> containsOrTouches(component, sourcePoint))
                .min(componentOrder()).orElse(null);
        if (target == null) {
            return unchanged(original);
        }
        return subtract(original, List.of(target));
    }

    static TrimGeometry removeAtVertices(
            final ReviewerRoi roi,
            final List<Point2D> sourcePoints) {
        final Area original = areaOf(roi);
        if (sourcePoints.isEmpty()) {
            return unchanged(original);
        }
        final List<Component> components = components(original);
        final List<Component> selected = components.stream()
                .filter(component -> sourcePoints.stream().anyMatch(point ->
                        containsOrTouches(component, point)))
                .sorted(componentOrder()).toList();
        return selected.isEmpty() ? unchanged(original)
                : subtract(original, selected);
    }

    static TrimGeometry cut(
            final ReviewerRoi roi,
            final List<Point2D> cutVertices) {
        final Area original = areaOf(roi);
        final Area cutter = areaOfPolygon(cutVertices);
        if (cutter.isEmpty()) {
            return unchanged(original);
        }
        final Area affected = new Area(original);
        affected.intersect(cutter);
        if (affected.isEmpty()) {
            return unchanged(original);
        }
        final List<Component> removed = components(affected);
        return subtract(original, removed);
    }

    static ReviewerRoi withContours(
            final ReviewerRoi original,
            final List<ReviewerRoiSession.TrimContour> contours,
            final String idPrefix) {
        final List<ReviewerRoiPart> parts = new ArrayList<>();
        int partIndex = 0;
        for (final ReviewerRoiSession.TrimContour contour : contours) {
            final List<ReviewerRoiVertex> vertices = new ArrayList<>();
            int vertexIndex = 0;
            for (final Point2D point : contour.vertices()) {
                vertices.add(new ReviewerRoiVertex(idPrefix + "-v-"
                        + partIndex + "-" + vertexIndex++, point));
            }
            parts.add(new ReviewerRoiPart(idPrefix + "-p-" + partIndex++,
                    contour.operation(), vertices, true));
        }
        return original.withParts(parts);
    }

    /** Builds one exact Area from closed rings whose nesting is even-odd. */
    static Area areaOfEvenOddLoops(final List<List<Point2D>> loops) {
        final Path2D path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        for (final List<Point2D> loop : loops) {
            if (loop.size() < 3) {
                throw new IllegalArgumentException(
                        "Each atlas region outline needs at least three points");
            }
            final Point2D first = loop.get(0);
            path.moveTo(first.x(), first.y());
            for (int index = 1; index < loop.size(); index++) {
                final Point2D point = loop.get(index);
                path.lineTo(point.x(), point.y());
            }
            path.closePath();
        }
        return new Area(path);
    }

    private static TrimGeometry unchanged(final Area original) {
        return new TrimGeometry(ReviewerRoiSession.TrimStatus.NO_CHANGE,
                List.of(), contours(original));
    }

    private static TrimGeometry subtract(
            final Area original,
            final List<Component> removedComponents) {
        if (removedComponents.isEmpty()) {
            return unchanged(original);
        }
        final Area affected = new Area();
        for (final Component component : removedComponents) {
            affected.add(new Area(component.area()));
        }
        final Area remaining = new Area(original);
        remaining.subtract(affected);
        final List<List<ReviewerRoiSession.TrimContour>> removed =
                removedComponents.stream().sorted(componentOrder())
                        .map(Component::contours).toList();
        final List<ReviewerRoiSession.TrimContour> remainder =
                contours(remaining);
        final ReviewerRoiSession.TrimStatus status = remaining.isEmpty()
                ? ReviewerRoiSession.TrimStatus.WOULD_EMPTY_ROI
                : ReviewerRoiSession.TrimStatus.READY;
        return new TrimGeometry(status, removed, remainder);
    }

    private static Area areaOf(final ReviewerRoi roi) {
        final Area additions = new Area();
        final Area subtractions = new Area();
        for (final ReviewerRoiPart part : roi.parts()) {
            if (!part.finished()) {
                continue;
            }
            final Area polygon = new Area(path(part.vertices().stream()
                    .map(ReviewerRoiVertex::sourcePoint).toList()));
            if (part.operation() == RoiPartOperation.ADD) {
                additions.add(polygon);
            } else {
                subtractions.add(polygon);
            }
        }
        additions.subtract(subtractions);
        return additions;
    }

    private static Area areaOfPolygon(final List<Point2D> vertices) {
        if (vertices.size() < 3) {
            return new Area();
        }
        return new Area(path(vertices));
    }

    private static Path2D path(final List<Point2D> vertices) {
        final Path2D path = new Path2D.Double(Path2D.WIND_EVEN_ODD);
        if (vertices.isEmpty()) {
            return path;
        }
        final Point2D first = vertices.get(0);
        path.moveTo(first.x(), first.y());
        for (int index = 1; index < vertices.size(); index++) {
            final Point2D point = vertices.get(index);
            path.lineTo(point.x(), point.y());
        }
        path.closePath();
        return path;
    }

    private static List<Component> components(final Area area) {
        if (area.isEmpty()) {
            return List.of();
        }
        final List<Ring> raw = readRings(area);
        final List<Ring> nested = classifyNesting(raw);
        final List<Component> result = new ArrayList<>();
        for (int index = 0; index < nested.size(); index++) {
            final Ring outer = nested.get(index);
            if ((outer.depth() & 1) != 0) {
                continue;
            }
            final Area componentArea = new Area(outer.path());
            final List<ReviewerRoiSession.TrimContour> componentContours =
                    new ArrayList<>();
            componentContours.add(new ReviewerRoiSession.TrimContour(
                    RoiPartOperation.ADD, outer.vertices()));
            for (int childIndex = 0; childIndex < nested.size(); childIndex++) {
                final Ring hole = nested.get(childIndex);
                if (hole.parent() == index
                        && hole.depth() == outer.depth() + 1) {
                    componentArea.subtract(new Area(hole.path()));
                    componentContours.add(
                            new ReviewerRoiSession.TrimContour(
                                    RoiPartOperation.SUBTRACT,
                                    hole.vertices()));
                }
            }
            if (!componentArea.isEmpty()) {
                result.add(new Component(componentArea,
                        List.copyOf(componentContours), outer.minimumX(),
                        outer.minimumY(), outer.maximumX(),
                        outer.maximumY()));
            }
        }
        result.sort(componentOrder());
        return List.copyOf(result);
    }

    static List<ReviewerRoiSession.TrimContour> contours(
            final Area area) {
        if (area.isEmpty()) {
            return List.of();
        }
        final List<Ring> rings = classifyNesting(readRings(area));
        if (rings.stream().anyMatch(ring -> ring.depth() > 1)) {
            throw new IllegalStateException(
                    "Trimmed ROI geometry contains nested islands that the ROI model cannot represent");
        }
        return rings.stream().sorted(ringOrder()).map(ring ->
                new ReviewerRoiSession.TrimContour(
                        (ring.depth() & 1) == 0 ? RoiPartOperation.ADD
                                : RoiPartOperation.SUBTRACT,
                        ring.vertices())).toList();
    }

    /**
     * Converts an exact Area into the ROI model's ADD/SUBTRACT polygons.
     * Ordinary exteriors and holes keep their existing contours. If the
     * outline contains an island inside a hole, only the missing area is
     * decomposed into hole-free subtractive trapezoids.
     */
    static List<ReviewerRoiSession.TrimContour> roiContours(
            final Area area) {
        Objects.requireNonNull(area, "area");
        if (area.isEmpty()) return List.of();

        final List<Ring> rings = classifyNesting(readRings(area));
        if (rings.stream().noneMatch(ring -> ring.depth() > 1)) {
            final List<ReviewerRoiSession.TrimContour> regular =
                    contours(area);
            requireEquivalent(area, regular);
            return regular;
        }

        final Area additions = new Area();
        final List<ReviewerRoiSession.TrimContour> represented =
                new ArrayList<>();
        for (final Ring ring : rings) {
            if ((ring.depth() & 1) == 0) {
                additions.add(new Area(ring.path()));
                represented.add(new ReviewerRoiSession.TrimContour(
                        RoiPartOperation.ADD, ring.vertices()));
            }
        }

        final Area missing = new Area(additions);
        missing.subtract(area);
        for (final List<Point2D> polygon : decomposeIntoTrapezoids(missing)) {
            represented.add(new ReviewerRoiSession.TrimContour(
                    RoiPartOperation.SUBTRACT, polygon));
        }
        final List<ReviewerRoiSession.TrimContour> result =
                List.copyOf(represented);
        requireEquivalent(area, result);
        return result;
    }

    private static void requireEquivalent(
            final Area expected,
            final List<ReviewerRoiSession.TrimContour> contours) {
        final Area additions = new Area();
        final Area subtractions = new Area();
        for (final ReviewerRoiSession.TrimContour contour : contours) {
            final Area polygon = new Area(path(contour.vertices()));
            if (contour.operation() == RoiPartOperation.ADD) {
                additions.add(polygon);
            } else {
                subtractions.add(polygon);
            }
        }
        additions.subtract(subtractions);
        additions.exclusiveOr(new Area(expected));
        if (!additions.isEmpty()) {
            throw new IllegalStateException(
                    "The atlas outline cannot be represented without changing its filled area");
        }
    }

    /** Partitions a polygonal Area into disjoint, hole-free vertical slabs. */
    private static List<List<Point2D>> decomposeIntoTrapezoids(
            final Area area) {
        if (area.isEmpty()) return List.of();
        final List<Ring> rings = readRings(area);
        final TreeSet<Double> xValues = new TreeSet<>();
        final List<Edge> edges = new ArrayList<>();
        for (final Ring ring : rings) {
            for (int index = 0; index < ring.vertices().size(); index++) {
                final Point2D first = ring.vertices().get(index);
                final Point2D second = ring.vertices().get(
                        (index + 1) % ring.vertices().size());
                xValues.add(first.x());
                if (first.x() != second.x()) {
                    edges.add(new Edge(first, second));
                }
            }
        }
        final List<Double> xs = List.copyOf(xValues);
        final List<List<Point2D>> result = new ArrayList<>();
        for (int slab = 0; slab + 1 < xs.size(); slab++) {
            final double left = xs.get(slab);
            final double right = xs.get(slab + 1);
            if (!(right > left)) continue;
            final double middle = (left + right) * 0.5;
            final List<Crossing> crossings = edges.stream()
                    .filter(edge -> middle > Math.min(edge.first().x(),
                            edge.second().x())
                            && middle < Math.max(edge.first().x(),
                                    edge.second().x()))
                    .map(edge -> new Crossing(edge, edgeYAtX(edge, middle)))
                    .sorted(Comparator.comparingDouble(Crossing::y))
                    .toList();
            if ((crossings.size() & 1) != 0) {
                throw new IllegalStateException(
                        "The missing atlas area has an open boundary");
            }
            for (int crossing = 0; crossing + 1 < crossings.size();
                    crossing += 2) {
                final Edge top = crossings.get(crossing).edge();
                final Edge bottom = crossings.get(crossing + 1).edge();
                final List<Point2D> polygon = simplifyPolygon(List.of(
                        new Point2D(left, edgeYAtX(top, left)),
                        new Point2D(right, edgeYAtX(top, right)),
                        new Point2D(right, edgeYAtX(bottom, right)),
                        new Point2D(left, edgeYAtX(bottom, left))));
                if (polygon.size() >= 3
                        && !new Area(path(polygon)).isEmpty()) {
                    result.add(polygon);
                }
            }
        }
        return List.copyOf(result);
    }

    private static List<Point2D> simplifyPolygon(
            final List<Point2D> source) {
        final List<Point2D> result = new ArrayList<>();
        for (final Point2D point : source) {
            if (result.isEmpty() || !result.get(result.size() - 1)
                    .equals(point)) {
                result.add(point);
            }
        }
        if (result.size() > 1 && result.get(0).equals(
                result.get(result.size() - 1))) {
            result.remove(result.size() - 1);
        }
        return List.copyOf(result);
    }

    private static double edgeYAtX(final Edge edge, final double x) {
        final double fraction = (x - edge.first().x())
                / (edge.second().x() - edge.first().x());
        return edge.first().y()
                + (edge.second().y() - edge.first().y()) * fraction;
    }

    private static List<Ring> readRings(final Area area) {
        final List<Ring> result = new ArrayList<>();
        final PathIterator iterator = area.getPathIterator(null, 0.01);
        final double[] coordinates = new double[6];
        final List<Point2D> points = new ArrayList<>();
        while (!iterator.isDone()) {
            final int type = iterator.currentSegment(coordinates);
            if (type == PathIterator.SEG_MOVETO) {
                addRing(points, result);
                points.clear();
                points.add(new Point2D(coordinates[0], coordinates[1]));
            } else if (type == PathIterator.SEG_LINETO) {
                final Point2D point = new Point2D(coordinates[0],
                        coordinates[1]);
                if (points.isEmpty() || !points.get(points.size() - 1)
                        .equals(point)) {
                    points.add(point);
                }
            } else if (type == PathIterator.SEG_CLOSE) {
                addRing(points, result);
                points.clear();
            } else {
                throw new IllegalStateException(
                        "Flattened Area path contained a curved segment");
            }
            iterator.next();
        }
        addRing(points, result);
        // parent values are indexes into the input list, so keep this order.
        return List.copyOf(result);
    }

    private static void addRing(final List<Point2D> source,
            final List<Ring> destination) {
        final List<Point2D> vertices = new ArrayList<>(source);
        if (vertices.size() > 1 && vertices.get(0).equals(
                vertices.get(vertices.size() - 1))) {
            vertices.remove(vertices.size() - 1);
        }
        if (vertices.size() < 3) {
            return;
        }
        final double signedArea = signedArea(vertices);
        if (!Double.isFinite(signedArea) || signedArea == 0.0) {
            return;
        }
        final Path2D ringPath = path(vertices);
        final double minimumX = vertices.stream().mapToDouble(Point2D::x)
                .min().orElseThrow();
        final double minimumY = vertices.stream().mapToDouble(Point2D::y)
                .min().orElseThrow();
        final double maximumX = vertices.stream().mapToDouble(Point2D::x)
                .max().orElseThrow();
        final double maximumY = vertices.stream().mapToDouble(Point2D::y)
                .max().orElseThrow();
        destination.add(new Ring(List.copyOf(vertices), ringPath,
                Math.abs(signedArea), null, minimumX, minimumY,
                maximumX, maximumY, -1, -1));
    }

    private static List<Ring> classifyNesting(final List<Ring> source) {
        final List<Ring> withSamples = new ArrayList<>();
        for (int index = 0; index < source.size(); index++) {
            withSamples.add(withInterior(source.get(index), source, index));
        }
        final List<Ring> result = new ArrayList<>();
        for (int index = 0; index < withSamples.size(); index++) {
            final Ring child = withSamples.get(index);
            int parent = -1;
            double parentArea = Double.POSITIVE_INFINITY;
            for (int candidateIndex = 0;
                    candidateIndex < withSamples.size(); candidateIndex++) {
                if (candidateIndex == index) {
                    continue;
                }
                final Ring candidate = withSamples.get(candidateIndex);
                if (candidate.absoluteArea() > child.absoluteArea()
                        && candidate.absoluteArea() < parentArea
                        && candidate.path().contains(child.interior().x(),
                                child.interior().y())) {
                    parent = candidateIndex;
                    parentArea = candidate.absoluteArea();
                }
            }
            int depth = 0;
            int ancestor = parent;
            int remaining = withSamples.size();
            while (ancestor >= 0 && remaining-- > 0) {
                depth++;
                ancestor = directParent(withSamples.get(ancestor),
                        withSamples);
            }
            result.add(child.withParent(parent, depth));
        }
        // parent values refer to the original path indices. Keep this order
        // until callers have consumed those references; output contours are
        // sorted at the point where their order becomes externally visible.
        return List.copyOf(result);
    }

    private static int directParent(final Ring ring,
            final List<Ring> rings) {
        int parent = -1;
        double parentArea = Double.POSITIVE_INFINITY;
        for (int index = 0; index < rings.size(); index++) {
            final Ring candidate = rings.get(index);
            if (candidate == ring
                    || candidate.absoluteArea() <= ring.absoluteArea()
                    || candidate.absoluteArea() >= parentArea) {
                continue;
            }
            if (candidate.path().contains(ring.interior().x(),
                    ring.interior().y())) {
                parent = index;
                parentArea = candidate.absoluteArea();
            }
        }
        return parent;
    }

    private static Ring withInterior(final Ring ring,
            final List<Ring> rings, final int ringIndex) {
        final double orientation = signedArea(ring.vertices());
        final double scale = Math.max(1.0,
                Math.max(ring.maximumX() - ring.minimumX(),
                        ring.maximumY() - ring.minimumY()));
        double bestClearance = -1;
        Point2D bestInterior = null;
        double bestEdgeLength = 0;
        double bestMidX = 0;
        double bestMidY = 0;
        double bestNormalX = 0;
        double bestNormalY = 0;
        for (int index = 0; index < ring.vertices().size(); index++) {
            final Point2D first = ring.vertices().get(index);
            final Point2D second = ring.vertices().get(
                    (index + 1) % ring.vertices().size());
            final double dx = second.x() - first.x();
            final double dy = second.y() - first.y();
            final double length = Math.hypot(dx, dy);
            if (length <= 1e-12) {
                continue;
            }
            final double normalX = (orientation > 0 ? -dy : dy) / length;
            final double normalY = (orientation > 0 ? dx : -dx) / length;
            final double middleX = (first.x() + second.x()) * 0.5;
            final double middleY = (first.y() + second.y()) * 0.5;
            double clearance = Double.POSITIVE_INFINITY;
            for (int otherIndex = 0; otherIndex < rings.size(); otherIndex++) {
                if (otherIndex == ringIndex) {
                    continue;
                }
                final List<Point2D> other = rings.get(otherIndex).vertices();
                for (int edge = 0; edge < other.size(); edge++) {
                    final Point2D a = other.get(edge);
                    final Point2D b = other.get((edge + 1) % other.size());
                    clearance = Math.min(clearance,
                            Line2D.ptSegDist(a.x(), a.y(), b.x(), b.y(),
                                    middleX, middleY));
                }
            }
            final double clearanceLimit = Double.isInfinite(clearance)
                    ? scale * 0.01 : clearance * 0.25;
            final double maximumOffset = Math.min(length * 0.25,
                    Math.max(0, clearanceLimit));
            if (maximumOffset > bestClearance) {
                bestClearance = maximumOffset;
                bestEdgeLength = length;
                bestMidX = middleX;
                bestMidY = middleY;
                bestNormalX = normalX;
                bestNormalY = normalY;
            }
        }
        if (bestEdgeLength <= 0 || bestClearance <= 0) {
            throw new IllegalStateException(
                    "Cannot identify an interior point for a trim contour");
        }
        final Rectangle2D bounds = ring.path().getBounds2D();
        final double coordinateMagnitude = Math.max(1.0,
                Math.max(Math.abs(bounds.getMinX()),
                        Math.max(Math.abs(bounds.getMaxX()),
                                Math.max(Math.abs(bounds.getMinY()),
                                        Math.abs(bounds.getMaxY())))));
        final double representableOffset = Math.ulp(coordinateMagnitude) * 32;
        double offset = Math.min(bestClearance,
                Math.min(bestEdgeLength * 1e-4, scale * 1e-7));
        offset = Math.max(offset, representableOffset);
        offset = Math.min(offset, bestClearance);
        Point2D interior = null;
        for (int attempt = 0; attempt < 16 && offset <= bestClearance;
                attempt++, offset *= 2) {
            final Point2D candidate = new Point2D(
                    bestMidX + bestNormalX * offset,
                    bestMidY + bestNormalY * offset);
            if (ring.path().contains(candidate.x(), candidate.y())) {
                interior = candidate;
                break;
            }
        }
        if (interior == null) {
            throw new IllegalStateException(
                    "Cannot find an interior sample for a trim contour");
        }
        return new Ring(ring.vertices(), ring.path(), ring.absoluteArea(),
                interior, ring.minimumX(), ring.minimumY(), ring.maximumX(),
                ring.maximumY(), ring.parent(), ring.depth());
    }

    private static boolean containsOrTouches(final Component component,
            final Point2D point) {
        if (component.area().contains(point.x(), point.y())) {
            return true;
        }
        for (final ReviewerRoiSession.TrimContour contour
                : component.contours()) {
            for (int index = 0; index < contour.vertices().size(); index++) {
                final Point2D first = contour.vertices().get(index);
                final Point2D second = contour.vertices().get(
                        (index + 1) % contour.vertices().size());
                final double tolerance = Math.max(1e-8,
                        32 * Math.ulp(Math.max(1.0,
                                Math.max(Math.abs(point.x()),
                                        Math.abs(point.y())))));
                if (Line2D.ptSegDist(first.x(), first.y(), second.x(),
                        second.y(), point.x(), point.y()) <= tolerance) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Comparator<Component> componentOrder() {
        return Comparator.comparingDouble(Component::minimumX)
                .thenComparingDouble(Component::minimumY)
                .thenComparingDouble(Component::maximumX)
                .thenComparingDouble(Component::maximumY);
    }

    private static Comparator<Ring> ringOrder() {
        return Comparator.comparingInt(Ring::depth)
                .thenComparingDouble(Ring::minimumX)
                .thenComparingDouble(Ring::minimumY)
                .thenComparing(Comparator.comparingDouble(
                        Ring::absoluteArea).reversed());
    }

    private static double signedArea(final List<Point2D> vertices) {
        double sum = 0;
        for (int index = 0; index < vertices.size(); index++) {
            final Point2D first = vertices.get(index);
            final Point2D second = vertices.get(
                    (index + 1) % vertices.size());
            sum += first.x() * second.y() - second.x() * first.y();
        }
        return sum * 0.5;
    }
}
