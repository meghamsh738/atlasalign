package org.atlasalign.plugin.batch;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.atlasalign.core.Point2D;

/** Source-coordinate marker checks and line-split preview geometry. */
final class BatchMarkerGeometry {

    private static final double EPSILON = 1e-8;

    private BatchMarkerGeometry() {
    }

    static List<Point2D> checked(
            final List<Point2D> vertices,
            final int sourceWidth,
            final int sourceHeight) {
        final List<Point2D> points = List.copyOf(Objects.requireNonNull(
                vertices, "vertices"));
        if (points.size() < 3) {
            throw new IllegalArgumentException(
                    "A section marker needs at least three points");
        }
        for (final Point2D point : points) {
            if (!Double.isFinite(point.x()) || !Double.isFinite(point.y())
                    || point.x() < 0 || point.y() < 0
                    || point.x() > sourceWidth || point.y() > sourceHeight) {
                throw new IllegalArgumentException(
                        "A section marker must stay inside source image bounds");
            }
        }
        if (Math.abs(signedTwiceArea(points)) < 2
                || hasSelfIntersection(points)) {
            throw new IllegalArgumentException(
                    "A section marker must enclose a simple, nonzero source-space area");
        }
        final Bounds bounds = bounds(points);
        if (bounds.width() < 2 || bounds.height() < 2) {
            throw new IllegalArgumentException(
                    "A section marker must enclose at least a 2 by 2 source-pixel area");
        }
        return points;
    }

    static List<List<Point2D>> splitByLine(
            final List<Point2D> polygon,
            final Point2D lineStart,
            final Point2D lineEnd,
            final int sourceWidth,
            final int sourceHeight) {
        final List<Point2D> checked = checked(polygon,
                sourceWidth, sourceHeight);
        if (distanceSquared(lineStart, lineEnd) < 1) {
            throw new IllegalArgumentException(
                    "Draw a split line at least one source pixel long");
        }
        final List<Point2D> positive = clip(checked, lineStart, lineEnd, true);
        final List<Point2D> negative = clip(checked, lineStart, lineEnd, false);
        final List<Point2D> first = checked(positive,
                sourceWidth, sourceHeight);
        final List<Point2D> second = checked(negative,
                sourceWidth, sourceHeight);
        return List.of(first, second);
    }

    static Bounds bounds(final List<Point2D> vertices) {
        final double left = vertices.stream().mapToDouble(Point2D::x)
                .min().orElseThrow();
        final double top = vertices.stream().mapToDouble(Point2D::y)
                .min().orElseThrow();
        final double right = vertices.stream().mapToDouble(Point2D::x)
                .max().orElseThrow();
        final double bottom = vertices.stream().mapToDouble(Point2D::y)
                .max().orElseThrow();
        return new Bounds(Math.max(0, (int) Math.floor(left)),
                Math.max(0, (int) Math.floor(top)),
                Math.max(0, (int) Math.ceil(right))
                        - Math.max(0, (int) Math.floor(left)),
                Math.max(0, (int) Math.ceil(bottom))
                        - Math.max(0, (int) Math.floor(top)));
    }

    private static List<Point2D> clip(
            final List<Point2D> polygon,
            final Point2D lineStart,
            final Point2D lineEnd,
            final boolean keepPositive) {
        final List<Point2D> output = new ArrayList<>();
        Point2D previous = polygon.get(polygon.size() - 1);
        double previousSide = side(previous, lineStart, lineEnd);
        boolean previousInside = inside(previousSide, keepPositive);
        for (final Point2D current : polygon) {
            final double currentSide = side(current, lineStart, lineEnd);
            final boolean currentInside = inside(currentSide, keepPositive);
            if (currentInside != previousInside) {
                final double divisor = previousSide - currentSide;
                if (Math.abs(divisor) > EPSILON) {
                    final double t = previousSide / divisor;
                    appendDistinct(output, new Point2D(
                            previous.x() + t * (current.x() - previous.x()),
                            previous.y() + t * (current.y() - previous.y())));
                }
            }
            if (currentInside) appendDistinct(output, current);
            previous = current;
            previousSide = currentSide;
            previousInside = currentInside;
        }
        if (output.size() > 1 && same(output.get(0),
                output.get(output.size() - 1))) {
            output.remove(output.size() - 1);
        }
        return List.copyOf(output);
    }

    private static void appendDistinct(
            final List<Point2D> points,
            final Point2D candidate) {
        if (points.isEmpty() || !same(points.get(points.size() - 1), candidate)) {
            points.add(candidate);
        }
    }

    private static boolean inside(final double side, final boolean positive) {
        return positive ? side >= -EPSILON : side <= EPSILON;
    }

    private static double side(
            final Point2D point,
            final Point2D start,
            final Point2D end) {
        return (end.x() - start.x()) * (point.y() - start.y())
                - (end.y() - start.y()) * (point.x() - start.x());
    }

    private static double signedTwiceArea(final List<Point2D> points) {
        double area = 0;
        for (int index = 0; index < points.size(); index++) {
            final Point2D current = points.get(index);
            final Point2D next = points.get((index + 1) % points.size());
            area += current.x() * next.y() - next.x() * current.y();
        }
        return area;
    }

    private static boolean hasSelfIntersection(final List<Point2D> points) {
        for (int first = 0; first < points.size(); first++) {
            final Point2D a = points.get(first);
            final Point2D b = points.get((first + 1) % points.size());
            for (int second = first + 1; second < points.size(); second++) {
                if (second == first || second == first + 1
                        || (first == 0 && second == points.size() - 1)) {
                    continue;
                }
                final Point2D c = points.get(second);
                final Point2D d = points.get((second + 1) % points.size());
                if (segmentsIntersect(a, b, c, d)) return true;
            }
        }
        return false;
    }

    private static boolean segmentsIntersect(
            final Point2D a, final Point2D b,
            final Point2D c, final Point2D d) {
        final double abC = side(c, a, b);
        final double abD = side(d, a, b);
        final double cdA = side(a, c, d);
        final double cdB = side(b, c, d);
        return opposite(abC, abD) && opposite(cdA, cdB)
                || Math.abs(abC) <= EPSILON && onSegment(a, b, c)
                || Math.abs(abD) <= EPSILON && onSegment(a, b, d)
                || Math.abs(cdA) <= EPSILON && onSegment(c, d, a)
                || Math.abs(cdB) <= EPSILON && onSegment(c, d, b);
    }

    private static boolean opposite(final double first, final double second) {
        return first < -EPSILON && second > EPSILON
                || first > EPSILON && second < -EPSILON;
    }

    private static boolean onSegment(
            final Point2D start, final Point2D end, final Point2D point) {
        return point.x() >= Math.min(start.x(), end.x()) - EPSILON
                && point.x() <= Math.max(start.x(), end.x()) + EPSILON
                && point.y() >= Math.min(start.y(), end.y()) - EPSILON
                && point.y() <= Math.max(start.y(), end.y()) + EPSILON;
    }

    private static boolean same(final Point2D first, final Point2D second) {
        return distanceSquared(first, second) <= EPSILON * EPSILON;
    }

    private static double distanceSquared(
            final Point2D first, final Point2D second) {
        return Math.pow(first.x() - second.x(), 2)
                + Math.pow(first.y() - second.y(), 2);
    }

    record Bounds(int x, int y, int width, int height) {
    }
}
