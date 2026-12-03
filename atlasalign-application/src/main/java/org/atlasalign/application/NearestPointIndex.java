package org.atlasalign.application;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import org.atlasalign.core.Point2D;

/** Immutable spatial index for exact nearest-boundary distances. */
final class NearestPointIndex {
    private static final int LEAF_SIZE = 12;
    private static final Comparator<Point2D> BY_X = Comparator.comparingDouble(Point2D::x);
    private static final Comparator<Point2D> BY_Y = Comparator.comparingDouble(Point2D::y);
    private final Point2D[] points;
    private final Node root;

    NearestPointIndex(final List<Point2D> points) {
        this.points = Objects.requireNonNull(points, "points").toArray(Point2D[]::new);
        if (this.points.length == 0) {
            throw new IllegalArgumentException("Nearest-point index must not be empty");
        }
        root = build(0, this.points.length);
    }

    private Node build(final int from, final int to) {
        double minX = Double.POSITIVE_INFINITY, minY = Double.POSITIVE_INFINITY;
        double maxX = Double.NEGATIVE_INFINITY, maxY = Double.NEGATIVE_INFINITY;
        for (int i = from; i < to; i++) {
            final Point2D p = Objects.requireNonNull(points[i], "point");
            minX = Math.min(minX, p.x());
            maxX = Math.max(maxX, p.x());
            minY = Math.min(minY, p.y());
            maxY = Math.max(maxY, p.y());
        }
        if (to - from <= LEAF_SIZE) {
            return new Node(minX, minY, maxX, maxY, from, to, null, null);
        }
        Arrays.sort(points, from, to, maxX - minX >= maxY - minY ? BY_X : BY_Y);
        final int mid = from + (to - from) / 2;
        return new Node(minX, minY, maxX, maxY, from, to, build(from, mid), build(mid, to));
    }

    double nearestSquaredDistance(final Point2D point) {
        return nearestSquaredDistance(point.x(), point.y());
    }

    double nearestSquaredDistance(final double x, final double y) {
        if (!Double.isFinite(x) || !Double.isFinite(y)) {
            throw new IllegalArgumentException("Nearest-point query coordinates must be finite");
        }
        return nearest(root, x, y, Double.POSITIVE_INFINITY);
    }

    private double nearest(final Node node, final double x, final double y, double best) {
        if (node.left == null) {
            for (int i = node.from; i < node.to; i++) {
                final double dx = x - points[i].x();
                final double dy = y - points[i].y();
                best = Math.min(best, dx * dx + dy * dy);
            }
            return best;
        }
        final double leftBound = node.left.distanceBound(x, y);
        final double rightBound = node.right.distanceBound(x, y);
        // The closest point in a rectangle is a lower bound for every point inside it.
        if (leftBound <= rightBound) {
            if (leftBound < best) best = nearest(node.left, x, y, best);
            if (rightBound < best) best = nearest(node.right, x, y, best);
        } else {
            if (rightBound < best) best = nearest(node.right, x, y, best);
            if (leftBound < best) best = nearest(node.left, x, y, best);
        }
        return best;
    }

    private record Node(double minX, double minY, double maxX, double maxY,
                        int from, int to, Node left, Node right) {
        double distanceBound(final double x, final double y) {
            final double dx = Math.max(0, Math.max(minX - x, x - maxX));
            final double dy = Math.max(0, Math.max(minY - y, y - maxY));
            return dx * dx + dy * dy;
        }
    }
}
