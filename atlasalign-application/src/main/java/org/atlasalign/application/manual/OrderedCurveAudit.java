package org.atlasalign.application.manual;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.atlasalign.core.Point2D;

/** Continuous ordered polyline comparison, using convex free-space cells.
 * See Alt and Godau (1995), https://webspace.science.uu.nl/~kreve101/asci/ag-cfdbt-95.pdf.
 * This is a decision/witness audit; it never changes either curve.
 */
final class OrderedCurveAudit {
    private OrderedCurveAudit() {}

    record CurvePosition(int segment, double fraction) {}
    record Match(CurvePosition first, CurvePosition second) {}
    private record Interval(double low, double high) {}

    static Optional<List<Match>> match(
            List<Point2D> first, List<Point2D> second, double tolerance) {
        Objects.requireNonNull(first);
        Objects.requireNonNull(second);
        if (first.size() < 2 || second.size() < 2
                || !Double.isFinite(tolerance) || tolerance < 0)
            throw new IllegalArgumentException("Ordered curve audit requires two polylines and a finite tolerance");
        final int m = first.size() - 1, n = second.size() - 1;
        final long cells = (long) m * n;
        if (cells > 4_000_000)
            throw new IllegalArgumentException("Ordered curve audit exceeds its detail limit");
        if (distance(first.get(0), second.get(0)) > tolerance
                || distance(first.get(m), second.get(n)) > tolerance)
            return Optional.empty();
        // Each reachable door is a suffix of its free interval. Its lower
        // endpoint suffices for propagation; the free upper endpoint is exact.
        final double[] right = new double[(int) cells], top = new double[(int) cells];
        Arrays.fill(right, Double.NaN);
        Arrays.fill(top, Double.NaN);
        for (int j = 0; j < n; j++) {
            for (int i = 0; i < m; i++) {
                final int cell = j * m + i;
                final boolean origin = i == 0 && j == 0;
                final double left = i > 0 ? right[cell - 1] : origin ? 0 : Double.NaN;
                final double bottom = j > 0 ? top[cell - m] : origin ? 0 : Double.NaN;
                if (Double.isNaN(left) && Double.isNaN(bottom)) continue;
                final Interval r = freeInterval(first.get(i + 1), second.get(j), second.get(j + 1), tolerance);
                if (r != null) {
                    final double low = Double.isNaN(bottom) ? Math.max(r.low(), left) : r.low();
                    if (low <= r.high()) right[cell] = low;
                }
                final Interval t = freeInterval(second.get(j + 1), first.get(i), first.get(i + 1), tolerance);
                if (t != null) {
                    final double low = Double.isNaN(left) ? Math.max(t.low(), bottom) : t.low();
                    if (low <= t.high()) top[cell] = low;
                }
            }
        }
        if (Double.isNaN(right[right.length - 1]) && Double.isNaN(top[top.length - 1]))
            return Optional.empty();
        // The final endpoints are free, so a reachable final door reaches (1,1).
        final List<Match> reverse = new ArrayList<>();
        int i = m - 1, j = n - 1;
        double u = 1, v = 1;
        while (true) {
            add(reverse, i + u, j + v, m, n);
            if (i == 0 && j == 0) {
                add(reverse, 0, 0, m, n);
                break;
            }
            final int cell = j * m + i;
            final double left = i > 0 ? right[cell - 1] : Double.NaN;
            final double bottom = j > 0 ? top[cell - m] : Double.NaN;
            if (!Double.isNaN(left) && left <= v) {
                add(reverse, i, j + left, m, n);
                i--;
                u = 1;
                v = left;
            } else if (!Double.isNaN(bottom) && bottom <= u) {
                add(reverse, i + bottom, j, m, n);
                j--;
                u = bottom;
                v = 1;
            } else {
                // Numerical inconsistency is never accepted as a witness.
                return Optional.empty();
            }
        }
        Collections.reverse(reverse);
        return Optional.of(List.copyOf(reverse));
    }

    private static void add(List<Match> result, double first, double second, int m, int n) {
        final var value = new Match(position(first, m), position(second, n));
        if (result.isEmpty() || !result.get(result.size() - 1).equals(value)) result.add(value);
    }

    private static CurvePosition position(double value, int segments) {
        final int segment = Math.min(segments - 1, (int) Math.floor(value));
        return new CurvePosition(segment, value - segment);
    }

    /** Parameter interval of a line segment inside a closed disk. */
    private static Interval freeInterval(Point2D point, Point2D a, Point2D b, double radius) {
        final double dx = b.x() - a.x(), dy = b.y() - a.y();
        final double px = point.x() - a.x(), py = point.y() - a.y();
        final double lengthSquared = dx * dx + dy * dy;
        if (lengthSquared == 0)
            return Math.hypot(px, py) <= radius ? new Interval(0, 1) : null;
        final double cross = px * dy - py * dx;
        final double remaining = radius * radius - cross * cross / lengthSquared;
        if (remaining < 0) return null;
        final double centre = (px * dx + py * dy) / lengthSquared;
        final double half = Math.sqrt(remaining / lengthSquared);
        final double low = Math.max(0, centre - half), high = Math.min(1, centre + half);
        return low <= high ? new Interval(low, high) : null;
    }

    private static double distance(Point2D a, Point2D b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }
}
