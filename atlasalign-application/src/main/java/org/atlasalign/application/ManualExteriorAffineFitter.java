package org.atlasalign.application;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.atlasalign.core.AffineTransform2D;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.CoordinateSpace2D;
import org.atlasalign.core.Point2D;

/** Numerical fitter used only by the reviewer-controlled manual Setup path. */
final class ManualExteriorAffineFitter {

    private static final int ANGLE_START_COUNT = 24;
    private static final int ANGLE_SECTOR_COUNT = ANGLE_START_COUNT / 2;
    private static final int MAXIMUM_OPTIMIZATION_LEVELS = 9;
    private static final int MAXIMUM_SWEEPS_PER_LEVEL = 3;
    private static final double RMS_EQUIVALENCE_TOLERANCE = 1e-6;
    private static final int CANCELLATION_CHECK_INTERVAL = 256;

    ManualSetupFit fit(
            final BinaryMask sourceAtlasMask,
            final BinaryMask destinationReviewedMask,
            final AffineTransform2D currentAtlasToPreview,
            final BooleanSupplier cancelled) {
        Objects.requireNonNull(sourceAtlasMask, "sourceAtlasMask");
        Objects.requireNonNull(
                destinationReviewedMask, "destinationReviewedMask");
        Objects.requireNonNull(currentAtlasToPreview,
                "currentAtlasToPreview");
        Objects.requireNonNull(cancelled, "cancelled");
        checkCancelled(cancelled);
        requireDirection(currentAtlasToPreview);
        requireNonEmpty(sourceAtlasMask, "sourceAtlasMask");
        requireNonEmpty(destinationReviewedMask,
                "destinationReviewedMask");

        final String inputHash = inputHash(
                sourceAtlasMask,
                destinationReviewedMask,
                currentAtlasToPreview,
                cancelled);
        final List<Point2D> sourceBoundary = exteriorBoundary(
                sourceAtlasMask, cancelled);
        final List<Point2D> destinationBoundary = exteriorBoundary(
                destinationReviewedMask, cancelled);
        final BoundaryStatistics sourceStatistics = statistics(
                sourceBoundary, "sourceAtlasMask", cancelled);
        final BoundaryStatistics destinationStatistics = statistics(
                destinationBoundary,
                "destinationReviewedMask",
                cancelled);
        final BoundaryObjective objective = new BoundaryObjective(
                sourceBoundary,
                destinationBoundary,
                cancelled);

        final double currentRms = objective.rms(currentAtlasToPreview);
        final double currentOverlap = overlap(
                sourceAtlasMask,
                destinationReviewedMask,
                currentAtlasToPreview,
                cancelled);
        final double currentPoseDistance = poseDistance(
                sourceBoundary,
                currentAtlasToPreview,
                currentAtlasToPreview,
                cancelled);
        final List<FitCandidate> candidates = new ArrayList<>();
        candidates.add(new FitCandidate(
                currentAtlasToPreview,
                currentRms,
                currentOverlap,
                currentPoseDistance));

        final double currentAngle = whitenedAngle(
                sourceStatistics,
                destinationStatistics,
                currentAtlasToPreview);
        final List<FitCandidate> bestInSector = new ArrayList<>(
                java.util.Collections.nCopies(ANGLE_SECTOR_COUNT, null));
        for (int index = 0; index < ANGLE_START_COUNT; index++) {
            checkCancelled(cancelled);
            final double angle = currentAngle
                    + 2 * Math.PI * index / ANGLE_START_COUNT;
            final AffineTransform2D seed = covarianceSeed(
                    sourceStatistics,
                    destinationStatistics,
                    angle,
                    currentAtlasToPreview.determinant() < 0);
            final double seedRms = objective.rms(seed);
            final int sector = index / 2;
            final FitCandidate incumbent = bestInSector.get(sector);
            if (incumbent == null || seedRms < incumbent.rms()) {
                bestInSector.set(sector, new FitCandidate(
                        seed, seedRms, Double.NaN, Double.NaN));
            }
        }

        for (final FitCandidate seed : bestInSector) {
            checkCancelled(cancelled);
            if (seed != null) {
                candidates.add(optimize(
                        seed.transform(),
                        objective,
                        sourceStatistics,
                        destinationStatistics,
                        currentAtlasToPreview.determinant() < 0,
                        cancelled));
            }
        }
        candidates.add(optimize(
                currentAtlasToPreview,
                objective,
                sourceStatistics,
                destinationStatistics,
                currentAtlasToPreview.determinant() < 0,
                cancelled));

        final double bestRms = Math.min(
                currentRms,
                candidates.stream()
                        .mapToDouble(FitCandidate::rms)
                        .filter(Double::isFinite)
                        .min()
                        .orElse(Double.POSITIVE_INFINITY));
        if (!Double.isFinite(bestRms)) {
            throw new IllegalArgumentException(
                    "Manual Setup could not produce a finite boundary fit");
        }
        FitCandidate selected = null;
        for (final FitCandidate candidate : candidates) {
            checkCancelled(cancelled);
            if (!Double.isFinite(candidate.rms())
                    || candidate.rms() > currentRms
                    || candidate.rms()
                    > bestRms + RMS_EQUIVALENCE_TOLERANCE) {
                continue;
            }
            final double candidateOverlap = overlap(
                    sourceAtlasMask,
                    destinationReviewedMask,
                    candidate.transform(),
                    cancelled);
            final double candidatePoseDistance = poseDistance(
                    sourceBoundary,
                    candidate.transform(),
                    currentAtlasToPreview,
                    cancelled);
            final FitCandidate measured = new FitCandidate(
                    candidate.transform(),
                    candidate.rms(),
                    candidateOverlap,
                    candidatePoseDistance);
            if (selected == null
                    || equivalentFitOrder(measured, selected) < 0) {
                selected = measured;
            }
        }
        if (selected == null) {
            throw new IllegalArgumentException(
                    "Manual Setup could not produce a finite boundary fit");
        }
        checkCancelled(cancelled);
        return new ManualSetupFit(
                selected.transform(),
                selected.rms(),
                selected.overlap(),
                inputHash);
    }

    private static FitCandidate optimize(
            final AffineTransform2D startingTransform,
            final BoundaryObjective objective,
            final BoundaryStatistics source,
            final BoundaryStatistics destination,
            final boolean reflected,
            final BooleanSupplier cancelled) {
        double[] values = parameters(
                startingTransform, source, destination);
        AffineTransform2D transform = fromParameters(
                values, source, destination, reflected);
        double best = transform == null
                ? Double.POSITIVE_INFINITY
                : objective.rms(transform);
        if (transform == null || !Double.isFinite(best)) {
            return new FitCandidate(
                    startingTransform,
                    Double.POSITIVE_INFINITY,
                    Double.NaN,
                    Double.NaN);
        }

        final double firstColumn = Math.hypot(values[0], values[2]);
        final double secondColumn = Math.hypot(values[1], values[3]);
        final double[] steps = {
            Math.max(firstColumn * 0.18, 1e-5),
            Math.max(secondColumn * 0.18, 1e-5),
            Math.max(firstColumn * 0.18, 1e-5),
            Math.max(secondColumn * 0.18, 1e-5),
            Math.max(destination.diagonal() * 0.06, 3),
            Math.max(destination.diagonal() * 0.06, 3)
        };
        for (int level = 0;
                level < MAXIMUM_OPTIMIZATION_LEVELS;
                level++) {
            checkCancelled(cancelled);
            for (int sweep = 0;
                    sweep < MAXIMUM_SWEEPS_PER_LEVEL;
                    sweep++) {
                boolean improved = false;
                for (int parameter = 0; parameter < values.length;
                        parameter++) {
                    checkCancelled(cancelled);
                    double parameterBest = best;
                    double[] selectedValues = values;
                    AffineTransform2D selectedTransform = transform;
                    for (int direction : new int[]{-1, 1}) {
                        final double[] candidateValues = values.clone();
                        candidateValues[parameter] +=
                                direction * steps[parameter];
                        final AffineTransform2D candidate = fromParameters(
                                candidateValues,
                                source,
                                destination,
                                reflected);
                        if (candidate == null) {
                            continue;
                        }
                        final double score = objective.rms(candidate);
                        if (score < parameterBest - 1e-12) {
                            parameterBest = score;
                            selectedValues = candidateValues;
                            selectedTransform = candidate;
                        }
                    }
                    if (parameterBest < best - 1e-12) {
                        values = selectedValues;
                        transform = selectedTransform;
                        best = parameterBest;
                        improved = true;
                    }
                }
                if (!improved) {
                    break;
                }
            }
            for (int index = 0; index < steps.length; index++) {
                steps[index] *= 0.5;
            }
        }
        return new FitCandidate(
                transform, best, Double.NaN, Double.NaN);
    }

    private static int equivalentFitOrder(
            final FitCandidate first,
            final FitCandidate second) {
        final double overlapDifference =
                first.overlap() - second.overlap();
        if (Math.abs(overlapDifference) > 1e-12) {
            return overlapDifference > 0 ? -1 : 1;
        }
        final double poseDifference =
                first.poseDistance() - second.poseDistance();
        if (Math.abs(poseDifference) > 1e-9) {
            return poseDifference < 0 ? -1 : 1;
        }
        return Double.compare(first.rms(), second.rms());
    }

    private static double[] parameters(
            final AffineTransform2D transform,
            final BoundaryStatistics source,
            final BoundaryStatistics destination) {
        return new double[] {
            transform.m00(),
            transform.m01(),
            transform.m10(),
            transform.m11(),
            transform.m00() * source.centroidX()
                    + transform.m01() * source.centroidY()
                    + transform.m02() - destination.centroidX(),
            transform.m10() * source.centroidX()
                    + transform.m11() * source.centroidY()
                    + transform.m12() - destination.centroidY()
        };
    }

    private static AffineTransform2D fromParameters(
            final double[] values,
            final BoundaryStatistics source,
            final BoundaryStatistics destination,
            final boolean reflected) {
        final double translationX = destination.centroidX()
                + values[4]
                - values[0] * source.centroidX()
                - values[1] * source.centroidY();
        final double translationY = destination.centroidY()
                + values[5]
                - values[2] * source.centroidX()
                - values[3] * source.centroidY();
        try {
            final AffineTransform2D transform = new AffineTransform2D(
                    CoordinateSpace2D.ATLAS_PLANE_PIXEL,
                    CoordinateSpace2D.PREVIEW_PIXEL,
                    values[0], values[1], translationX,
                    values[2], values[3], translationY);
            return (transform.determinant() < 0) == reflected
                    ? transform : null;
        } catch (IllegalArgumentException exception) {
            return null;
        }
    }

    private static AffineTransform2D covarianceSeed(
            final BoundaryStatistics source,
            final BoundaryStatistics destination,
            final double angle,
            final boolean reflected) {
        final Matrix2 sourceRoot = source.covariance().squareRoot();
        final Matrix2 sourceInverseRoot = sourceRoot.inverse();
        final Matrix2 destinationRoot =
                destination.covariance().squareRoot();
        final double cosine = Math.cos(angle);
        final double sine = Math.sin(angle);
        final Matrix2 orientation = reflected
                ? new Matrix2(-cosine, -sine, -sine, cosine)
                : new Matrix2(cosine, -sine, sine, cosine);
        final Matrix2 linear = destinationRoot
                .multiply(orientation)
                .multiply(sourceInverseRoot);
        final double translationX = destination.centroidX()
                - linear.m00() * source.centroidX()
                - linear.m01() * source.centroidY();
        final double translationY = destination.centroidY()
                - linear.m10() * source.centroidX()
                - linear.m11() * source.centroidY();
        return new AffineTransform2D(
                CoordinateSpace2D.ATLAS_PLANE_PIXEL,
                CoordinateSpace2D.PREVIEW_PIXEL,
                linear.m00(), linear.m01(), translationX,
                linear.m10(), linear.m11(), translationY);
    }

    private static double whitenedAngle(
            final BoundaryStatistics source,
            final BoundaryStatistics destination,
            final AffineTransform2D current) {
        final Matrix2 normalized = destination.covariance()
                .squareRoot()
                .inverse()
                .multiply(new Matrix2(
                        current.m00(), current.m01(),
                        current.m10(), current.m11()))
                .multiply(source.covariance().squareRoot());
        if (current.determinant() >= 0) {
            return Math.atan2(
                    normalized.m10() - normalized.m01(),
                    normalized.m00() + normalized.m11());
        }
        return Math.atan2(
                -(normalized.m01() + normalized.m10()),
                normalized.m11() - normalized.m00());
    }

    private static BoundaryStatistics statistics(
            final List<Point2D> points,
            final String name,
            final BooleanSupplier cancelled) {
        if (points.size() < 3) {
            throw new IllegalArgumentException(
                    name + " must have at least three exterior-boundary pixels");
        }
        double sumX = 0;
        double sumY = 0;
        for (int index = 0; index < points.size(); index++) {
            checkCancelledAt(cancelled, index);
            sumX += points.get(index).x();
            sumY += points.get(index).y();
        }
        final double centroidX = sumX / points.size();
        final double centroidY = sumY / points.size();
        double xx = 0;
        double xy = 0;
        double yy = 0;
        double minimumX = Double.POSITIVE_INFINITY;
        double maximumX = Double.NEGATIVE_INFINITY;
        double minimumY = Double.POSITIVE_INFINITY;
        double maximumY = Double.NEGATIVE_INFINITY;
        for (int index = 0; index < points.size(); index++) {
            checkCancelledAt(cancelled, index);
            final Point2D point = points.get(index);
            final double offsetX = point.x() - centroidX;
            final double offsetY = point.y() - centroidY;
            xx += offsetX * offsetX;
            xy += offsetX * offsetY;
            yy += offsetY * offsetY;
            minimumX = Math.min(minimumX, point.x());
            maximumX = Math.max(maximumX, point.x());
            minimumY = Math.min(minimumY, point.y());
            maximumY = Math.max(maximumY, point.y());
        }
        final double count = points.size();
        final Matrix2 covariance = new Matrix2(
                xx / count, xy / count,
                xy / count, yy / count);
        final double trace = covariance.m00() + covariance.m11();
        if (!Double.isFinite(trace)
                || trace <= 1e-12
                || covariance.determinant()
                <= trace * trace * 1e-12) {
            throw new IllegalArgumentException(
                    name + " exterior boundary is degenerate");
        }
        return new BoundaryStatistics(
                centroidX,
                centroidY,
                covariance,
                Math.hypot(maximumX - minimumX,
                        maximumY - minimumY));
    }

    private static List<Point2D> exteriorBoundary(
            final BinaryMask mask,
            final BooleanSupplier cancelled) {
        final int width = mask.width();
        final int height = mask.height();
        final int pixelCount = Math.multiplyExact(width, height);
        final boolean[] exteriorBackground = new boolean[pixelCount];
        final int[] queue = new int[pixelCount];
        int queueSize = 0;
        for (int x = 0; x < width; x++) {
            checkCancelledAt(cancelled, x);
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize, x, 0);
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize,
                    x, height - 1);
        }
        for (int y = 0; y < height; y++) {
            checkCancelledAt(cancelled, y);
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize, 0, y);
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize,
                    width - 1, y);
        }
        int next = 0;
        while (next < queueSize) {
            checkCancelledAt(cancelled, next);
            final int index = queue[next++];
            final int x = index % width;
            final int y = index / width;
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize, x - 1, y);
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize, x + 1, y);
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize, x, y - 1);
            queueSize = enqueueBackground(
                    mask, exteriorBackground, queue, queueSize, x, y + 1);
        }

        final List<Point2D> boundary = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            checkCancelledAt(cancelled, y * width);
            for (int x = 0; x < width; x++) {
                if (!mask.contains(x, y)) {
                    continue;
                }
                if (isExterior(exteriorBackground, width, height, x - 1, y)
                        || isExterior(exteriorBackground,
                                width, height, x + 1, y)
                        || isExterior(exteriorBackground,
                                width, height, x, y - 1)
                        || isExterior(exteriorBackground,
                                width, height, x, y + 1)) {
                    boundary.add(new Point2D(x, y));
                }
            }
        }
        if (boundary.isEmpty()) {
            throw new IllegalArgumentException(
                    "Registration masks need a measurable exterior boundary");
        }
        return List.copyOf(boundary);
    }

    private static int enqueueBackground(
            final BinaryMask mask,
            final boolean[] exterior,
            final int[] queue,
            final int queueSize,
            final int x,
            final int y) {
        if (x < 0 || x >= mask.width()
                || y < 0 || y >= mask.height()
                || mask.contains(x, y)) {
            return queueSize;
        }
        final int index = y * mask.width() + x;
        if (exterior[index]) {
            return queueSize;
        }
        exterior[index] = true;
        queue[queueSize] = index;
        return queueSize + 1;
    }

    private static boolean isExterior(
            final boolean[] exterior,
            final int width,
            final int height,
            final int x,
            final int y) {
        return x < 0 || x >= width
                || y < 0 || y >= height
                || exterior[y * width + x];
    }

    private static double overlap(
            final BinaryMask source,
            final BinaryMask destination,
            final AffineTransform2D sourceToDestination,
            final BooleanSupplier cancelled) {
        final AffineTransform2D inverse = sourceToDestination.inverse();
        long warpedCount = 0;
        long intersectionCount = 0;
        for (int y = 0; y < destination.height(); y++) {
            checkCancelledAt(cancelled,
                    y * destination.width());
            for (int x = 0; x < destination.width(); x++) {
                final double sourceX = inverse.m00() * x
                        + inverse.m01() * y + inverse.m02();
                final double sourceY = inverse.m10() * x
                        + inverse.m11() * y + inverse.m12();
                if (!Double.isFinite(sourceX)
                        || !Double.isFinite(sourceY)) {
                    continue;
                }
                final int roundedX = (int) Math.round(sourceX);
                final int roundedY = (int) Math.round(sourceY);
                if (source.contains(roundedX, roundedY)) {
                    warpedCount++;
                    if (destination.contains(x, y)) {
                        intersectionCount++;
                    }
                }
            }
        }
        final long total = warpedCount + destination.foregroundCount();
        return total == 0 ? 1 : 2.0 * intersectionCount / total;
    }

    private static double poseDistance(
            final List<Point2D> sourceBoundary,
            final AffineTransform2D first,
            final AffineTransform2D second,
            final BooleanSupplier cancelled) {
        double squaredDistance = 0;
        for (int index = 0; index < sourceBoundary.size(); index++) {
            checkCancelledAt(cancelled, index);
            final Point2D point = sourceBoundary.get(index);
            final double firstX = first.m00() * point.x()
                    + first.m01() * point.y() + first.m02();
            final double firstY = first.m10() * point.x()
                    + first.m11() * point.y() + first.m12();
            final double secondX = second.m00() * point.x()
                    + second.m01() * point.y() + second.m02();
            final double secondY = second.m10() * point.x()
                    + second.m11() * point.y() + second.m12();
            if (!Double.isFinite(firstX) || !Double.isFinite(firstY)
                    || !Double.isFinite(secondX)
                    || !Double.isFinite(secondY)) {
                return Double.POSITIVE_INFINITY;
            }
            final double differenceX = firstX - secondX;
            final double differenceY = firstY - secondY;
            squaredDistance += differenceX * differenceX
                    + differenceY * differenceY;
        }
        return Math.sqrt(squaredDistance / sourceBoundary.size());
    }

    private static String inputHash(
            final BinaryMask source,
            final BinaryMask destination,
            final AffineTransform2D current,
            final BooleanSupplier cancelled) {
        try {
            final MessageDigest digest = MessageDigest.getInstance("SHA-256");
            updateMaskHash(digest, "atlas-exterior-source", source,
                    cancelled);
            updateMaskHash(digest, "reviewed-preview-destination",
                    destination, cancelled);
            for (final double value : new double[] {
                current.m00(), current.m01(), current.m02(),
                current.m10(), current.m11(), current.m12()
            }) {
                updateLong(digest, Double.doubleToLongBits(value));
            }
            checkCancelled(cancelled);
            return java.util.HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable", exception);
        }
    }

    private static void updateMaskHash(
            final MessageDigest digest,
            final String role,
            final BinaryMask mask,
            final BooleanSupplier cancelled) {
        digest.update(role.getBytes(StandardCharsets.UTF_8));
        updateLong(digest, mask.width());
        updateLong(digest, mask.height());
        final byte[] bits = mask.copyBits().toByteArray();
        updateLong(digest, bits.length);
        for (int offset = 0; offset < bits.length;
                offset += CANCELLATION_CHECK_INTERVAL) {
            checkCancelled(cancelled);
            digest.update(bits,
                    offset,
                    Math.min(CANCELLATION_CHECK_INTERVAL,
                            bits.length - offset));
        }
    }

    private static void updateLong(
            final MessageDigest digest,
            final long value) {
        for (int shift = 56; shift >= 0; shift -= 8) {
            digest.update((byte) (value >>> shift));
        }
    }

    private static void requireDirection(
            final AffineTransform2D transform) {
        if (transform.sourceSpace()
                        != CoordinateSpace2D.ATLAS_PLANE_PIXEL
                || transform.destinationSpace()
                        != CoordinateSpace2D.PREVIEW_PIXEL) {
            throw new IllegalArgumentException(
                    "Current pose must map atlas-plane pixels to preview pixels");
        }
    }

    private static void requireNonEmpty(
            final BinaryMask mask,
            final String name) {
        if (mask.isEmpty()) {
            throw new IllegalArgumentException(
                    name + " must contain foreground");
        }
    }

    private static void checkCancelledAt(
            final BooleanSupplier cancelled,
            final int index) {
        if ((index & (CANCELLATION_CHECK_INTERVAL - 1)) == 0) {
            checkCancelled(cancelled);
        }
    }

    private static void checkCancelled(
            final BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException(
                    "Manual Setup affine fit cancelled");
        }
    }

    private record FitCandidate(
            AffineTransform2D transform,
            double rms,
            double overlap,
            double poseDistance) {
    }

    private record BoundaryStatistics(
            double centroidX,
            double centroidY,
            Matrix2 covariance,
            double diagonal) {
    }

    private record BoundaryObjective(
            List<Point2D> source,
            List<Point2D> destination,
            NearestPointIndex destinationIndex,
            BooleanSupplier cancelled) {

        BoundaryObjective(
                final List<Point2D> source,
                final List<Point2D> destination,
                final BooleanSupplier cancelled) {
            this(
                    source,
                    destination,
                    new NearestPointIndex(destination),
                    cancelled);
        }

        double rms(final AffineTransform2D transform) {
            checkCancelled(cancelled);
            final List<Point2D> transformedSource = new ArrayList<>(
                    source.size());
            double squaredDistance = 0;
            for (int index = 0; index < source.size(); index++) {
                checkCancelledAt(cancelled, index);
                final Point2D point = source.get(index);
                final double x = transform.m00() * point.x()
                        + transform.m01() * point.y()
                        + transform.m02();
                final double y = transform.m10() * point.x()
                        + transform.m11() * point.y()
                        + transform.m12();
                if (!Double.isFinite(x) || !Double.isFinite(y)) {
                    return Double.POSITIVE_INFINITY;
                }
                transformedSource.add(new Point2D(x, y));
                squaredDistance += destinationIndex
                        .nearestSquaredDistance(x, y);
            }
            checkCancelled(cancelled);
            final NearestPointIndex transformedIndex =
                    new NearestPointIndex(transformedSource);
            for (int index = 0; index < destination.size(); index++) {
                checkCancelledAt(cancelled, index);
                final Point2D point = destination.get(index);
                squaredDistance += transformedIndex
                        .nearestSquaredDistance(point.x(), point.y());
            }
            final double value = Math.sqrt(
                    squaredDistance
                            / (source.size() + destination.size()));
            return Double.isFinite(value)
                    ? value : Double.POSITIVE_INFINITY;
        }
    }

    private record Matrix2(
            double m00,
            double m01,
            double m10,
            double m11) {

        double determinant() {
            return m00 * m11 - m01 * m10;
        }

        Matrix2 squareRoot() {
            final double determinant = determinant();
            if (!Double.isFinite(determinant) || determinant <= 0) {
                throw new IllegalArgumentException(
                        "Boundary covariance must be positive definite");
            }
            final double rootDeterminant = Math.sqrt(determinant);
            final double denominator = Math.sqrt(
                    m00 + m11 + 2 * rootDeterminant);
            return new Matrix2(
                    (m00 + rootDeterminant) / denominator,
                    m01 / denominator,
                    m10 / denominator,
                    (m11 + rootDeterminant) / denominator);
        }

        Matrix2 inverse() {
            final double determinant = determinant();
            if (!Double.isFinite(determinant) || determinant == 0) {
                throw new IllegalArgumentException(
                        "Matrix must be invertible");
            }
            return new Matrix2(
                    m11 / determinant,
                    -m01 / determinant,
                    -m10 / determinant,
                    m00 / determinant);
        }

        Matrix2 multiply(final Matrix2 other) {
            return new Matrix2(
                    m00 * other.m00 + m01 * other.m10,
                    m00 * other.m01 + m01 * other.m11,
                    m10 * other.m00 + m11 * other.m10,
                    m10 * other.m01 + m11 * other.m11);
        }
    }
}
