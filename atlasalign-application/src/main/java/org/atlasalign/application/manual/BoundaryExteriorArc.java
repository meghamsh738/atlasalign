package org.atlasalign.application.manual;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.atlasalign.core.Point2D;

/** One ordered, connected piece of the true atlas exterior in preview space. */
public record BoundaryExteriorArc(
        String id,
        List<BoundaryFitSample> samples,
        boolean closed) {

    private static final double EPSILON = 1e-9;

    public BoundaryExteriorArc {
        id = Objects.requireNonNull(id, "id").trim();
        if (id.isEmpty()) {
            throw new IllegalArgumentException("Exterior arc id must not be blank");
        }
        final List<BoundaryFitSample> checked = new ArrayList<>(
                Objects.requireNonNull(samples, "samples"));
        if (checked.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("Exterior arc samples must not contain null");
        }
        if (closed && checked.size() > 1
                && distance(checked.get(0).point(),
                        checked.get(checked.size() - 1).point()) <= EPSILON) {
            checked.remove(checked.size() - 1);
        }
        final int minimum = closed ? 3 : 2;
        if (checked.size() < minimum) {
            throw new IllegalArgumentException("Exterior arc requires at least "
                    + minimum + (closed ? " distinct ordered samples" : " ordered samples"));
        }
        double length = 0;
        for (int index = 1; index < checked.size(); index++) {
            length += distance(checked.get(index - 1).point(), checked.get(index).point());
        }
        if (closed) {
            length += distance(checked.get(checked.size() - 1).point(), checked.get(0).point());
        }
        if (!Double.isFinite(length) || length <= EPSILON) {
            throw new IllegalArgumentException("Exterior arc must have positive finite length");
        }
        samples = List.copyOf(checked);
    }

    /** Converts the historical flat representation into exactly one arc. */
    public static BoundaryExteriorArc fromLegacy(
            final List<BoundaryFitSample> flatBoundary) {
        final List<BoundaryFitSample> checked = List.copyOf(
                Objects.requireNonNull(flatBoundary, "flatBoundary"));
        final boolean closed = checked.size() > 2
                && distance(checked.get(0).point(),
                        checked.get(checked.size() - 1).point()) <= EPSILON;
        return new BoundaryExteriorArc("legacy-exterior", checked, closed);
    }

    /** Physical preview-pixel arc length, including the closing segment. */
    public double length() {
        double result = 0;
        for (int index = 1; index < samples.size(); index++) {
            result += distance(samples.get(index - 1).point(), samples.get(index).point());
        }
        if (closed) {
            result += distance(samples.get(samples.size() - 1).point(),
                    samples.get(0).point());
        }
        return result;
    }

    /** Returns an interpolated point and outward normal at a physical arc fraction. */
    public BoundaryFitSample sampleAtFraction(final double fraction) {
        if (!Double.isFinite(fraction)) {
            throw new IllegalArgumentException("Arc fraction must be finite");
        }
        final double bounded = closed
                ? ((fraction % 1.0) + 1.0) % 1.0
                : Math.max(0.0, Math.min(1.0, fraction));
        final double target = bounded * length();
        double traversed = 0;
        final int edgeCount = closed ? samples.size() : samples.size() - 1;
        for (int index = 0; index < edgeCount; index++) {
            final BoundaryFitSample first = samples.get(index);
            final BoundaryFitSample second = samples.get((index + 1) % samples.size());
            final double edgeLength = distance(first.point(), second.point());
            if (target <= traversed + edgeLength || index == edgeCount - 1) {
                final double along = edgeLength <= EPSILON ? 0
                        : Math.max(0.0, Math.min(1.0, (target - traversed) / edgeLength));
                final Point2D point = interpolate(first.point(), second.point(), along);
                final double nx = first.normal().x()
                        + along * (second.normal().x() - first.normal().x());
                final double ny = first.normal().y()
                        + along * (second.normal().y() - first.normal().y());
                if (Math.hypot(nx, ny) <= EPSILON) {
                    return new BoundaryFitSample(point, first.normal());
                }
                return new BoundaryFitSample(point, new Point2D(nx, ny));
            }
            traversed += edgeLength;
        }
        return samples.get(samples.size() - 1);
    }

    /** Projects to this arc without crossing its open ends. */
    public Projection project(final Point2D point) {
        Objects.requireNonNull(point, "point");
        double traversed = 0;
        double bestResidual = Double.POSITIVE_INFINITY;
        Projection best = null;
        final int edgeCount = closed ? samples.size() : samples.size() - 1;
        for (int index = 0; index < edgeCount; index++) {
            final BoundaryFitSample first = samples.get(index);
            final BoundaryFitSample second = samples.get((index + 1) % samples.size());
            final double dx = second.point().x() - first.point().x();
            final double dy = second.point().y() - first.point().y();
            final double squared = dx * dx + dy * dy;
            final double fraction = squared <= EPSILON * EPSILON ? 0.0
                    : Math.max(0.0, Math.min(1.0,
                            ((point.x() - first.point().x()) * dx
                                    + (point.y() - first.point().y()) * dy) / squared));
            final Point2D projected = interpolate(first.point(), second.point(), fraction);
            final double residual = distance(point, projected);
            final double edgeLength = Math.sqrt(squared);
            if (residual < bestResidual - EPSILON) {
                final double nx = first.normal().x()
                        + fraction * (second.normal().x() - first.normal().x());
                final double ny = first.normal().y()
                        + fraction * (second.normal().y() - first.normal().y());
                final Point2D normal = Math.hypot(nx, ny) <= EPSILON
                        ? first.normal() : new Point2D(nx, ny);
                bestResidual = residual;
                best = new Projection(traversed + fraction * edgeLength,
                        new BoundaryFitSample(projected, normal), residual);
            }
            traversed += edgeLength;
        }
        return Objects.requireNonNull(best);
    }

    public record Projection(
            double distanceAlong,
            BoundaryFitSample sample,
            double residual) {
        public Projection {
            if (!Double.isFinite(distanceAlong) || !Double.isFinite(residual)
                    || distanceAlong < 0 || residual < 0) {
                throw new IllegalArgumentException("Arc projection must be finite and non-negative");
            }
            sample = Objects.requireNonNull(sample, "sample");
        }
    }

    private static Point2D interpolate(
            final Point2D first, final Point2D second, final double fraction) {
        return new Point2D(first.x() + fraction * (second.x() - first.x()),
                first.y() + fraction * (second.y() - first.y()));
    }

    private static double distance(final Point2D first, final Point2D second) {
        return Math.hypot(first.x() - second.x(), first.y() - second.y());
    }
}
