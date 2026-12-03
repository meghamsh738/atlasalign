package org.atlasalign.application;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.MaskBounds;
import org.atlasalign.core.Point2D;

/** A straight medial cut edge supported by one photographed tissue footprint. */
public record PhotographedHalfOutline(TissueGeometryResult geometry, double slope, double intercept) {
    private static final double MEDIAL_RESIDUAL_FRACTION = 0.025;
    private static final int MINIMUM_EDGE_SAMPLES = 15;

    public PhotographedHalfOutline {
        if (!Double.isFinite(slope) || !Double.isFinite(intercept) || !isOneHalf(geometry)) {
            throw new IllegalArgumentException("A photographed medial edge requires one visible half and a finite line");
        }
    }

    private static boolean isOneHalf(final TissueGeometryResult geometry) {
        return geometry.geometry() == SectionGeometry.IMAGE_LEFT_HALF || geometry.geometry() == SectionGeometry.IMAGE_RIGHT_HALF;
    }

    /**
     * Finds a medial edge with image evidence over the long axis. The straight
     * line is a placement reference; it never closes gaps in the tissue mask.
     */
    public static Optional<PhotographedHalfOutline> detect(final BinaryMask support,
            final TissueGeometryResult geometry) {
        if (geometry.connectedComponentCount() != 1 || geometry.substantialComponentCount() != 1
                || !isOneHalf(geometry)) {
            return Optional.empty();
        }
        final boolean left = geometry.geometry() == SectionGeometry.IMAGE_LEFT_HALF;
        final MaskBounds box = geometry.bounds();
        final int stride = Math.max(1, (int) Math.round(0.015 * box.height()));
        final int firstY = box.minimumY() + (int) Math.ceil(0.17 * box.height());
        final int lastY = box.maximumY() - (int) Math.ceil(0.14 * box.height());
        final int frameClearance = Math.max(2, (int) Math.ceil(0.01 * box.width()));
        final List<Point2D> edge = new ArrayList<>();
        int wideRows = 0;
        for (int y = firstY; y <= lastY; y += stride) {
            int minimum = support.width();
            int maximum = -1;
            int count = 0;
            for (int x = box.minimumX(); x <= box.maximumX(); x++) {
                if (support.contains(x, y)) {
                    minimum = Math.min(minimum, x);
                    maximum = x;
                    count++;
                }
            }
            if (count < 0.25 * box.width()) {
                continue;
            }
            wideRows++;
            final int medial = left ? maximum : minimum;
            if (medial >= frameClearance && medial < support.width() - frameClearance) {
                edge.add(new Point2D(medial, y));
            }
        }
        if (edge.size() < MINIMUM_EDGE_SAMPLES || edge.size() < 0.8 * wideRows) {
            return Optional.empty();
        }

        // The median pairwise slope tolerates dark notches and interruptions.
        final double[] slopes = new double[edge.size() * (edge.size() - 1) / 2];
        int next = 0;
        for (int i = 0; i < edge.size(); i++) {
            final Point2D from = edge.get(i);
            for (int j = i + 1; j < edge.size(); j++) {
                final Point2D to = edge.get(j);
                slopes[next++] = (to.x() - from.x()) / (to.y() - from.y());
            }
        }
        final double slope = median(slopes);
        final double intercept = median(edge.stream().mapToDouble(point -> point.x() - slope * point.y()).toArray());
        final List<Point2D> inliers = edge.stream()
                .filter(point -> Math.abs(point.x() - slope * point.y() - intercept)
                        <= MEDIAL_RESIDUAL_FRACTION * box.width())
                .toList();
        if (inliers.size() < Math.max(MINIMUM_EDGE_SAMPLES, 2.0 * wideRows / 3)
                || inliers.get(inliers.size() - 1).y() - inliers.get(0).y() < 0.50 * box.height()) {
            return Optional.empty();
        }
        return Optional.of(new PhotographedHalfOutline(geometry, slope, intercept));
    }

    private static double median(final double[] values) {
        Arrays.sort(values);
        return (values[(values.length - 1) / 2] + values[values.length / 2]) * 0.5;
    }
}
