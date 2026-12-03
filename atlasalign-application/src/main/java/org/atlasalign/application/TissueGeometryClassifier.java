package org.atlasalign.application;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalDouble;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.MaskBounds;

/**
 * Classifies observed image geometry without claiming anatomical left/right.
 */
public final class TissueGeometryClassifier {

    private static final double MINIMUM_FULL_ASPECT = 1.28;
    private static final double MINIMUM_DENSE_OCCUPANCY = 0.62;
    private static final double MINIMUM_SPARSE_OCCUPANCY = 0.45;
    private static final double MINIMUM_OUTER_EDGE_DISPERSION = 0.035;
    private static final double MAXIMUM_HALF_MEDIAL_EDGE_DISPERSION = 0.04;
    private static final double HALF_EDGE_OUTLIER_TRIM_FRACTION = 0.05;
    private static final double MINIMUM_DISJOINED_PIECE_FRACTION = 0.20;
    private static final double MINIMUM_DISJOINED_TOTAL_FRACTION = 0.80;
    private static final double MINIMUM_DISJOINED_COMPONENT_FRACTION = 0.10;
    private static final double MINIMUM_DISJOINED_HORIZONTAL_GAP_FRACTION = 0.015;
    private static final double MAXIMUM_DISJOINED_HORIZONTAL_GAP_FRACTION = 0.30;
    private static final double MINIMUM_DISJOINED_MIRRORED_OVERLAP = 0.15;
    private static final double MINIMUM_DISJOINED_VERTICAL_OVERLAP = 0.55;
    private static final double MINIMUM_SPARSE_BILATERAL_OVERLAP = 0.70;
    private static final double MINIMUM_SPARSE_HEMISPHERE_BALANCE = 0.85;
    private static final double MINIMUM_HIGH_CONFIDENCE_OCCUPANCY =
            0.6538691251067112;
    private static final double MINIMUM_HIGH_CONFIDENCE_BILATERAL_OVERLAP =
            0.7901669791805024;
    private static final double MINIMUM_COMPACT_POSTERIOR_ASPECT = 1.20;
    private static final double MINIMUM_COMPACT_POSTERIOR_OCCUPANCY = 0.65;
    private static final double MINIMUM_COMPACT_POSTERIOR_OVERLAP = 0.80;
    private static final double MINIMUM_COMPACT_POSTERIOR_BALANCE = 0.95;
    private static final double MINIMUM_COMPACT_POSTERIOR_EDGE = 0.05;
    private static final double MINIMUM_VERY_COMPACT_POSTERIOR_ASPECT = 1.15;
    private static final double MAXIMUM_VERY_COMPACT_POSTERIOR_ASPECT = 1.20;
    private static final double MINIMUM_ENVELOPE_OCCUPANCY = 0.60;
    private static final double MINIMUM_ENVELOPE_OVERLAP = 0.735;
    private static final double MINIMUM_ENVELOPE_BALANCE = 0.88;
    private static final double MAXIMUM_ENVELOPE_ADDED_FRACTION = 0.06;

    private static final double MINIMUM_SUPPORT_FULL_EDGE_DISPERSION = 0.035;

    public TissueGeometryResult classify(final BinaryMask mask) {
        if (mask == null || mask.isEmpty()) {
            throw new IllegalArgumentException(
                    "Cannot classify an empty tissue mask");
        }
        final MaskBounds bounds = mask.bounds();
        final double aspect =
                (double) bounds.width() / bounds.height();
        final double occupancy = (double) mask.foregroundCount()
                / (bounds.width() * bounds.height());
        final EdgeMeasurements edges = edgeMeasurements(mask, bounds);
        final BilateralMeasurements bilateral =
                bilateralMeasurements(mask, bounds);
        final ComponentMeasurements components =
                componentMeasurements(mask);
        final TissueEnvelopeMeasurements envelope =
                envelopeMeasurements(mask);

        final SectionGeometry geometry;
        final OptionalDouble medialEdge;
        final boolean completeOuterContour =
                aspect >= MINIMUM_FULL_ASPECT
                && edges.leftDispersion()
                        >= MINIMUM_OUTER_EDGE_DISPERSION
                && edges.rightDispersion()
                        >= MINIMUM_OUTER_EDGE_DISPERSION;
        final boolean denseFullSection =
                completeOuterContour
                && occupancy >= MINIMUM_DENSE_OCCUPANCY;
        final boolean sparseButBilateralFullSection =
                completeOuterContour
                && occupancy >= MINIMUM_SPARSE_OCCUPANCY
                && bilateral.mirroredOverlap()
                        >= MINIMUM_SPARSE_BILATERAL_OVERLAP
                && bilateral.hemisphereBalance()
                        >= MINIMUM_SPARSE_HEMISPHERE_BALANCE;
        final boolean highConfidenceBilateralFullSection =
                isHighConfidenceBilateralFullSection(
                        aspect,
                        occupancy,
                        bilateral.mirroredOverlap(),
                        bilateral.hemisphereBalance(),
                        components.count());
        final boolean compactPosteriorFullSection =
                isCompactPosteriorFullSection(
                        aspect,
                        occupancy,
                        bilateral.mirroredOverlap(),
                        bilateral.hemisphereBalance(),
                        edges.leftDispersion(),
                        edges.rightDispersion(),
                        components.count());
        final boolean veryCompactPosteriorFullSection =
                isVeryCompactPosteriorFullSection(
                        aspect,
                        edges.leftDispersion(),
                        edges.rightDispersion(),
                        components.count(),
                        envelope.foregroundToBoundsFraction(),
                        envelope.bilateralMirroredOverlap(),
                        envelope.hemisphereBalance(),
                        envelope.addedPreviewFraction());
        if (denseFullSection
                && components.substantialCount() >= 2) {
            geometry = SectionGeometry.BILATERAL_REVIEW_REQUIRED;
            medialEdge = OptionalDouble.empty();
        } else if (denseFullSection
                || highConfidenceBilateralFullSection
                || compactPosteriorFullSection
                || veryCompactPosteriorFullSection) {
            geometry = SectionGeometry.FULL;
            medialEdge = OptionalDouble.empty();
        } else if (sparseButBilateralFullSection) {
            geometry = SectionGeometry.BILATERAL_REVIEW_REQUIRED;
            medialEdge = OptionalDouble.empty();
        } else if (aspect <= 1.28
                && hasHalfBoundaryEvidence(
                        edges.trimmedRightDispersion(),
                        edges.leftDispersion())) {
            geometry = SectionGeometry.IMAGE_LEFT_HALF;
            medialEdge = OptionalDouble.of(edges.meanRight());
        } else if (aspect <= 1.28
                && hasHalfBoundaryEvidence(
                        edges.trimmedLeftDispersion(),
                        edges.rightDispersion())) {
            geometry = SectionGeometry.IMAGE_RIGHT_HALF;
            medialEdge = OptionalDouble.of(edges.meanLeft());
        } else {
            geometry = SectionGeometry.PARTIAL_OR_DAMAGED;
            medialEdge = OptionalDouble.empty();
        }
        return new TissueGeometryResult(
                geometry,
                bounds,
                aspect,
                occupancy,
                edges.leftDispersion(),
                edges.rightDispersion(),
                bilateral.mirroredOverlap(),
                bilateral.hemisphereBalance(),
                components.count(),
                components.substantialCount(),
                medialEdge);
    }

    /**
     * Classifies the geometry used for automatic initialization.
     *
     * <p>The primary segmentation remains the recorded source classification.
     * An independently selected fluorescence support can provide a provisional
     * FULL route to query a starting plane only for a primary
     * PARTIAL_OR_DAMAGED result when the primary still shows fragmented signal
     * reaching both variable outer edges and the support independently passes
     * strict bilateral-FULL criteria. Callers must keep primary geometry for
     * eligibility, tilt application, acceptance, and baseline registration.
     * This method never changes a half or ambiguous-bilateral classification.</p>
     *
     * @param segmentation selected primary segmentation and crop-support pair
     * @return provisional geometry for deciding whether to query a full-image
     *         starting plane
     */
    public TissueGeometryResult classifyAutomaticInitialization(
            final TissueSegmentationResult segmentation) {
        Objects.requireNonNull(segmentation, "segmentation");
        final TissueGeometryResult primary = classify(segmentation.mask());
        return classifyAutomaticInitialization(segmentation, primary);
    }

    /**
     * Classifies the automatic-initialization route using an already measured
     * primary result. Review setup already needs the primary classification for
     * eligibility and baseline registration, so passing it here avoids scanning
     * the same mask a second time.
     *
     * @param segmentation selected primary segmentation and crop-support pair
     * @param primary the classification produced from {@code segmentation.mask()}
     * @return provisional geometry for deciding whether to query a full-image
     *         starting plane
     */
    public TissueGeometryResult classifyAutomaticInitialization(
            final TissueSegmentationResult segmentation,
            final TissueGeometryResult primary) {
        Objects.requireNonNull(segmentation, "segmentation");
        Objects.requireNonNull(primary, "primary");
        if (segmentation.supportDetectionMethod()
                        != TissueSupportDetectionMethod.FLUORESCENCE_LOCAL_CONTRAST
                || primary.geometry() != SectionGeometry.PARTIAL_OR_DAMAGED
                || !hasBilateralPrimaryExteriorEvidence(primary)) {
            return primary;
        }
        final TissueGeometryResult support = classify(
                segmentation.supportMask());
        return isStrongBilateralSupportFullSection(support)
                ? support : primary;
    }

    private static boolean hasBilateralPrimaryExteriorEvidence(
            final TissueGeometryResult primary) {
        return primary.widthToHeightRatio() >= MINIMUM_FULL_ASPECT
                && primary.connectedComponentCount() >= 2
                && primary.imageLeftEdgeDispersion()
                        >= MINIMUM_OUTER_EDGE_DISPERSION
                && primary.imageRightEdgeDispersion()
                        >= MINIMUM_OUTER_EDGE_DISPERSION
                && primary.hemisphereBalance()
                        >= MINIMUM_SPARSE_HEMISPHERE_BALANCE;
    }

    private static boolean isStrongBilateralSupportFullSection(
            final TissueGeometryResult support) {
        return support.geometry() == SectionGeometry.FULL
                && isHighConfidenceBilateralFullSection(
                        support.widthToHeightRatio(),
                        support.foregroundToBoundsFraction(),
                        support.bilateralMirroredOverlap(),
                        support.hemisphereBalance(),
                        support.connectedComponentCount())
                && support.imageLeftEdgeDispersion()
                        >= MINIMUM_SUPPORT_FULL_EDGE_DISPERSION
                && support.imageRightEdgeDispersion()
                        >= MINIMUM_SUPPORT_FULL_EDGE_DISPERSION;
    }

    static boolean isHighConfidenceBilateralFullSection(
            final double aspect,
            final double occupancy,
            final double mirroredOverlap,
            final double hemisphereBalance,
            final int connectedComponentCount) {
        return aspect >= MINIMUM_FULL_ASPECT
                && occupancy >= MINIMUM_HIGH_CONFIDENCE_OCCUPANCY
                && mirroredOverlap
                        >= MINIMUM_HIGH_CONFIDENCE_BILATERAL_OVERLAP
                && hemisphereBalance
                        >= MINIMUM_SPARSE_HEMISPHERE_BALANCE
                && connectedComponentCount == 1;
    }

    static boolean isCompactPosteriorFullSection(
            final double aspect,
            final double occupancy,
            final double mirroredOverlap,
            final double hemisphereBalance,
            final double leftEdgeDispersion,
            final double rightEdgeDispersion,
            final int connectedComponentCount) {
        return aspect >= MINIMUM_COMPACT_POSTERIOR_ASPECT
                && occupancy >= MINIMUM_COMPACT_POSTERIOR_OCCUPANCY
                && mirroredOverlap >= MINIMUM_COMPACT_POSTERIOR_OVERLAP
                && hemisphereBalance >= MINIMUM_COMPACT_POSTERIOR_BALANCE
                && leftEdgeDispersion >= MINIMUM_COMPACT_POSTERIOR_EDGE
                && rightEdgeDispersion >= MINIMUM_COMPACT_POSTERIOR_EDGE
                && connectedComponentCount == 1;
    }

    static boolean isVeryCompactPosteriorFullSection(
            final double rawAspect,
            final double rawLeftEdgeDispersion,
            final double rawRightEdgeDispersion,
            final int rawConnectedComponentCount,
            final double envelopeOccupancy,
            final double envelopeMirroredOverlap,
            final double envelopeHemisphereBalance,
            final double envelopeAddedPreviewFraction) {
        return rawAspect >= MINIMUM_VERY_COMPACT_POSTERIOR_ASPECT
                && rawAspect < MAXIMUM_VERY_COMPACT_POSTERIOR_ASPECT
                && rawLeftEdgeDispersion
                        >= MINIMUM_COMPACT_POSTERIOR_EDGE
                && rawRightEdgeDispersion
                        >= MINIMUM_COMPACT_POSTERIOR_EDGE
                && rawConnectedComponentCount == 1
                && envelopeOccupancy >= MINIMUM_ENVELOPE_OCCUPANCY
                && envelopeMirroredOverlap >= MINIMUM_ENVELOPE_OVERLAP
                && envelopeHemisphereBalance >= MINIMUM_ENVELOPE_BALANCE
                && envelopeAddedPreviewFraction
                        <= MAXIMUM_ENVELOPE_ADDED_FRACTION;
    }

    /**
     * Measures an interior-filled copy; the supplied mask is unchanged.
     *
     * @param mask selected production tissue mask
     * @return auditable envelope-only measurements
     */
    public TissueEnvelopeMeasurements envelopeMeasurements(
            final BinaryMask mask) {
        if (mask == null || mask.isEmpty()) {
            throw new IllegalArgumentException(
                    "Cannot measure an empty tissue mask");
        }
        final BinaryMask envelope = new TissueMaskEnvelope()
                .fillInteriorHoles(mask);
        final MaskBounds bounds = envelope.bounds();
        final BilateralMeasurements bilateral =
                bilateralMeasurements(envelope, bounds);
        final double occupancy = (double) envelope.foregroundCount()
                / (bounds.width() * bounds.height());
        final double addedFraction =
                (double) (envelope.foregroundCount()
                        - mask.foregroundCount())
                        / (mask.width() * mask.height());
        return new TissueEnvelopeMeasurements(
                occupancy,
                bilateral.mirroredOverlap(),
                bilateral.hemisphereBalance(),
                addedFraction);
    }

    private static ComponentMeasurements componentMeasurements(
            final BinaryMask mask) {
        final BitSet remaining = mask.copyBits();
        final int total = mask.foregroundCount();
        final int[] queue = new int[total];
        int count = 0;
        int substantialCount = 0;
        for (int start = remaining.nextSetBit(0);
                start >= 0;
                start = remaining.nextSetBit(0)) {
            count++;
            final int tail = collectComponent(mask, remaining, queue, start);
            if ((long) tail * 20 >= total) {
                substantialCount++;
            }
        }
        return new ComponentMeasurements(count, substantialCount);
    }

    private static int collectComponent(final BinaryMask mask, final BitSet remaining,
            final int[] queue, final int start) {
        int head = 0;
        int tail = 0;
        queue[tail++] = start;
        remaining.clear(start);
        while (head < tail) {
            final int current = queue[head++];
            final int x = current % mask.width();
            final int y = current / mask.width();
            for (int offsetY = -1; offsetY <= 1; offsetY++) {
                for (int offsetX = -1; offsetX <= 1; offsetX++) {
                    if (offsetX == 0 && offsetY == 0) {
                        continue;
                    }
                    final int neighborX = x + offsetX;
                    final int neighborY = y + offsetY;
                    if (neighborX < 0 || neighborX >= mask.width()
                            || neighborY < 0
                            || neighborY >= mask.height()) {
                        continue;
                    }
                    final int neighbor =
                            neighborY * mask.width() + neighborX;
                    if (remaining.get(neighbor)) {
                        remaining.clear(neighbor);
                        queue[tail++] = neighbor;
                    }
                }
            }
        }
        return tail;
    }

    /**
     * Two substantial, vertically stacked pieces can both contain bilateral anatomy.
     * They may support an original-image level estimate even when their gap makes
     * a continuous tissue outline or an automatic cutting angle unreliable.
     */
    public boolean supportsStackedBilateralLevel(final BinaryMask mask) {
        final int total = mask.foregroundCount();
        if (total < 0.15 * mask.width() * mask.height()) return false;
        final BitSet remaining = mask.copyBits();
        final int[] queue = new int[total];
        final List<BilateralComponent> pieces = new ArrayList<>(2);
        for (int start = remaining.nextSetBit(0); start >= 0;
                start = remaining.nextSetBit(start + 1)) {
            final int size = collectComponent(mask, remaining, queue, start);
            if (size < 0.15 * total) continue;
            if (pieces.size() == 2) return false;
            long sumX = 0, sumY = 0;
            int onLeft = 0;
            for (int i = 0; i < size; i++) {
                final int x = queue[i] % mask.width();
                sumX += x;
                sumY += queue[i] / mask.width();
                if (2L * x < mask.width()) onLeft++;
            }
            final int onRight = size - onLeft;
            if (2L * Math.min(onLeft, onRight) < Math.max(onLeft, onRight)) return false;
            pieces.add(new BilateralComponent(size, sumX / (double) size, sumY / (double) size));
        }
        if (pieces.size() != 2) return false;
        final BilateralComponent first = pieces.get(0);
        final BilateralComponent second = pieces.get(1);
        final double verticalGap = Math.abs(first.centerY() - second.centerY());
        final double horizontalGap = Math.abs(first.centerX() - second.centerX());
        return 4L * Math.min(first.size(), second.size()) >= Math.max(first.size(), second.size())
                && verticalGap >= 0.25 * mask.height()
                && verticalGap >= 3 * horizontalGap;
    }

    /**
     * Detects a section split into two substantial pieces that lie side by
     * side. This is a geometry-only suggestion for separately fitting the
     * two atlas sides; it does not identify anatomical laterality.
     *
     * <p>Small detached fragments are ignored. The two main pieces must be
     * substantial, occupy opposite image halves, have facing medial edges,
     * overlap vertically, and show at least modest bilateral shape evidence.
     * This deliberately rejects vertically stacked pieces and single halves.</p>
     */
    public boolean supportsDisjoinedLateralPieces(final BinaryMask mask) {
        Objects.requireNonNull(mask, "mask");
        final int total = mask.foregroundCount();
        if (total < 0.15 * mask.width() * mask.height()) {
            return false;
        }
        final int minimumComponent = Math.max(32,
                (int) Math.ceil(total * MINIMUM_DISJOINED_COMPONENT_FRACTION));
        final BitSet remaining = mask.copyBits();
        final int[] queue = new int[total];
        final List<LateralPiece> pieces = new ArrayList<>(3);
        for (int start = remaining.nextSetBit(0); start >= 0;
                start = remaining.nextSetBit(0)) {
            final int size = collectComponent(mask, remaining, queue, start);
            if (size < minimumComponent) {
                continue;
            }
            if (pieces.size() == 2) {
                return false;
            }
            long sumX = 0;
            long sumY = 0;
            int minimumX = mask.width();
            int maximumX = -1;
            int minimumY = mask.height();
            int maximumY = -1;
            int imageLeftCount = 0;
            int imageRightCount = 0;
            for (int index = 0; index < size; index++) {
                final int x = queue[index] % mask.width();
                final int y = queue[index] / mask.width();
                sumX += x;
                sumY += y;
                minimumX = Math.min(minimumX, x);
                maximumX = Math.max(maximumX, x);
                minimumY = Math.min(minimumY, y);
                maximumY = Math.max(maximumY, y);
                if (2L * x < mask.width()) {
                    imageLeftCount++;
                } else {
                    imageRightCount++;
                }
            }
            pieces.add(new LateralPiece(size, minimumX, maximumX,
                    minimumY, maximumY, sumX / (double) size,
                    sumY / (double) size,
                    imageLeftCount / (double) size,
                    imageRightCount / (double) size));
        }
        if (pieces.size() != 2) {
            return false;
        }
        final LateralPiece first = pieces.get(0);
        final LateralPiece second = pieces.get(1);
        if (Math.min(first.size(), second.size())
                        < total * MINIMUM_DISJOINED_PIECE_FRACTION
                || first.size() + second.size()
                        < total * MINIMUM_DISJOINED_TOTAL_FRACTION) {
            return false;
        }
        final LateralPiece left = first.centerX() < second.centerX()
                ? first : second;
        final LateralPiece right = left == first ? second : first;
        final double horizontalGap = right.minimumX() - left.maximumX() - 1.0;
        final double verticalOverlap = Math.max(0,
                Math.min(left.maximumY(), right.maximumY())
                        - Math.max(left.minimumY(), right.minimumY()) + 1.0);
        final double shorterVerticalSpan = Math.min(
                left.maximumY() - left.minimumY() + 1.0,
                right.maximumY() - right.minimumY() + 1.0);
        final double mirroredOverlap = bilateralMeasurements(
                mask, mask.bounds()).mirroredOverlap();
        return left.imageLeftFraction() >= 0.65
                && right.imageRightFraction() >= 0.65
                && left.maximumX() < right.minimumX()
                && left.centerX() < mask.width() * 0.5
                && right.centerX() >= mask.width() * 0.5
                && horizontalGap >= mask.width()
                        * MINIMUM_DISJOINED_HORIZONTAL_GAP_FRACTION
                && horizontalGap <= mask.width()
                        * MAXIMUM_DISJOINED_HORIZONTAL_GAP_FRACTION
                && right.centerX() - left.centerX()
                        >= mask.width() * 0.35
                && Math.abs(right.centerY() - left.centerY())
                        <= mask.height() * 0.20
                && shorterVerticalSpan > 0
                && verticalOverlap / shorterVerticalSpan
                        >= MINIMUM_DISJOINED_VERTICAL_OVERLAP
                && mirroredOverlap >= MINIMUM_DISJOINED_MIRRORED_OVERLAP;
    }

    private record BilateralComponent(int size, double centerX, double centerY) { }

    private record LateralPiece(
            int size,
            int minimumX,
            int maximumX,
            int minimumY,
            int maximumY,
            double centerX,
            double centerY,
            double imageLeftFraction,
            double imageRightFraction) {
    }

    private static BilateralMeasurements bilateralMeasurements(
            final BinaryMask mask,
            final MaskBounds bounds) {
        long intersection = 0;
        long union = 0;
        long imageLeft = 0;
        long imageRight = 0;
        final int centerTwice =
                bounds.minimumX() + bounds.maximumX();
        for (int y = bounds.minimumY(); y <= bounds.maximumY(); y++) {
            for (int x = bounds.minimumX(); x <= bounds.maximumX(); x++) {
                final boolean foreground = mask.contains(x, y);
                final int reflectedX = centerTwice - x;
                final boolean reflected =
                        mask.contains(reflectedX, y);
                if (foreground && reflected) {
                    intersection++;
                }
                if (foreground || reflected) {
                    union++;
                }
                if (foreground) {
                    final int twiceX = 2 * x;
                    if (twiceX <= centerTwice) {
                        imageLeft++;
                    }
                    if (twiceX >= centerTwice) {
                        imageRight++;
                    }
                }
            }
        }
        final double mirroredOverlap = union == 0
                ? 0 : (double) intersection / union;
        final long largerHemisphere =
                Math.max(imageLeft, imageRight);
        final double hemisphereBalance = largerHemisphere == 0
                ? 0 : (double) Math.min(imageLeft, imageRight)
                        / largerHemisphere;
        return new BilateralMeasurements(
                mirroredOverlap, hemisphereBalance);
    }

    private static EdgeMeasurements edgeMeasurements(
            final BinaryMask mask,
            final MaskBounds bounds) {
        final int margin =
                Math.max(1, (int) Math.floor(bounds.height() * 0.12));
        final int firstY = bounds.minimumY() + margin;
        final int lastY = bounds.maximumY() - margin;
        final List<Double> left = new ArrayList<>();
        final List<Double> right = new ArrayList<>();
        for (int y = firstY; y <= lastY; y++) {
            int minimum = -1;
            int maximum = -1;
            for (int x = bounds.minimumX(); x <= bounds.maximumX(); x++) {
                if (mask.contains(x, y)) {
                    if (minimum < 0) {
                        minimum = x;
                    }
                    maximum = x;
                }
            }
            if (minimum >= 0) {
                left.add((double) minimum);
                right.add((double) maximum);
            }
        }
        if (left.size() < 3) {
            return new EdgeMeasurements(1, 1, 0, 0, 1, 1);
        }
        final double meanLeft = mean(left);
        final double meanRight = mean(right);
        return new EdgeMeasurements(
                Math.min(1, standardDeviation(left, meanLeft)
                        / bounds.width()),
                Math.min(1, standardDeviation(right, meanRight)
                        / bounds.width()),
                meanLeft,
                meanRight,
                trimmedDispersion(left, bounds.width()),
                trimmedDispersion(right, bounds.width()));
    }

    private static double mean(final List<Double> values) {
        return values.stream().mapToDouble(Double::doubleValue)
                .average().orElseThrow();
    }

    private static double standardDeviation(
            final List<Double> values,
            final double mean) {
        final double variance = values.stream()
                .mapToDouble(value -> {
                    final double difference = value - mean;
                    return difference * difference;
                })
                .average()
                .orElseThrow();
        return Math.sqrt(variance);
    }

    private static boolean hasHalfBoundaryEvidence(
            final double medialBoundaryDispersion,
            final double outerBoundaryDispersion) {
        return medialBoundaryDispersion
                        <= MAXIMUM_HALF_MEDIAL_EDGE_DISPERSION
                && outerBoundaryDispersion
                        >= medialBoundaryDispersion * 2 + 0.02;
    }

    private static double trimmedDispersion(
            final List<Double> values,
            final double width) {
        if (values.size() < 5) {
            return 1;
        }
        final List<Double> sorted = new ArrayList<>(values);
        sorted.sort(Double::compareTo);
        final int trim = (int) Math.floor(
                sorted.size() * HALF_EDGE_OUTLIER_TRIM_FRACTION);
        final List<Double> central = sorted.subList(
                trim, sorted.size() - trim);
        return Math.min(1, standardDeviation(central, mean(central)) / width);
    }

    private record EdgeMeasurements(
            double leftDispersion,
            double rightDispersion,
            double meanLeft,
            double meanRight,
            double trimmedLeftDispersion,
            double trimmedRightDispersion) {
    }

    private record BilateralMeasurements(
            double mirroredOverlap,
            double hemisphereBalance) {
    }

    private record ComponentMeasurements(
            int count,
            int substantialCount) {
    }
}
