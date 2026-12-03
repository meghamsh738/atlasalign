package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.atlasalign.core.AffineTransform2D;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.CoordinateSpace2D;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ManualSetupAffineFitTest {

    private static final CoordinateSpace2D ATLAS =
            CoordinateSpace2D.ATLAS_PLANE_PIXEL;
    private static final CoordinateSpace2D PREVIEW =
            CoordinateSpace2D.PREVIEW_PIXEL;
    private static final MaskRegistrationEngine ENGINE =
            new MaskRegistrationEngine();

    @Test
    void fitsLargeRotationUnequalScaleAndShearUsingExteriorOnly() {
        final BinaryMask source = irregularMask(260, 200, true);
        final AffineTransform2D expected = centeredAffine(
                source,
                620,
                500,
                67,
                1.20,
                0.38,
                0.72,
                false);
        final BinaryMask cleanDestination = MaskWarp.warp(
                source, 620, 500, expected);
        final BinaryMask destination = punchPreviewHole(
                cleanDestination, 310, 250, 25);
        final AffineTransform2D current = centeredAffine(
                source, 620, 500, 0, 1, 0, 1, false);

        final ManualSetupFit fit = ENGINE.fitManualExterior(
                source, destination, current, () -> false);

        assertTrue(fit.boundaryRmsPixels() <= 1.5,
                () -> "Boundary RMS was " + fit.boundaryRmsPixels()
                        + " for " + fit.atlasToPreview());
        assertTrue(controlPointRms(expected, fit.atlasToPreview(), source)
                        <= 3.0,
                () -> "Control point RMS was "
                        + controlPointRms(expected, fit.atlasToPreview(), source)
                        + " for " + fit.atlasToPreview());
        assertTrue(fit.atlasToPreview().determinant() > 0);
        assertEquals(
                MaskWarp.dice(
                        MaskWarp.warp(source, 620, 500,
                                fit.atlasToPreview()),
                        destination),
                fit.overlap(),
                1e-12);
        assertTrue(fit.boundaryRmsPixels()
                <= symmetricBoundaryRms(
                        exteriorBoundary(source),
                        exteriorBoundary(destination),
                        current));
    }

    @Test
    void preservesConfirmedReflectionForLargeRotationAndShear() {
        final BinaryMask source = irregularMask(260, 200, false);
        final AffineTransform2D expected = centeredAffine(
                source,
                620,
                500,
                52,
                1.08,
                0.24,
                0.70,
                true);
        final BinaryMask destination = MaskWarp.warp(
                source, 620, 500, expected);
        final AffineTransform2D current = centeredAffine(
                source, 620, 500, -4, 1, 0, 1, true);

        final ManualSetupFit fit = ENGINE.fitManualExterior(
                source, destination, current, () -> false);

        assertTrue(fit.atlasToPreview().determinant() < 0,
                "The fitted pose must retain the confirmed reflection");
        assertTrue(fit.boundaryRmsPixels() <= 1.5,
                () -> "Boundary RMS was " + fit.boundaryRmsPixels());
        assertTrue(controlPointRms(expected, fit.atlasToPreview(), source)
                        <= 3.0,
                () -> "Control point RMS was "
                        + controlPointRms(expected, fit.atlasToPreview(), source)
                        + " for " + fit.atlasToPreview());
    }

    @Test
    void fitsBeyondAQuarterTurnWithoutChangingTheConfirmedReflection() {
        final BinaryMask source = irregularMask(230, 160, false);
        for (final boolean reflected : new boolean[] {false, true}) {
            final AffineTransform2D expected = centeredAffine(
                    source, 500, 400, reflected ? -143 : 137,
                    0.90, 0.15, 0.70, reflected);
            final BinaryMask destination = MaskWarp.warp(source, 500, 400, expected);
            final AffineTransform2D current = centeredAffine(
                    source, 500, 400, 0, 1, 0, 1, reflected);
            final ManualSetupFit fit = ENGINE.fitManualExterior(
                    source, destination, current, () -> false);
            assertEquals(reflected, fit.atlasToPreview().determinant() < 0);
            assertTrue(fit.boundaryRmsPixels() <= 1.5,
                    () -> "Unrestricted rotation fit RMS was " + fit.boundaryRmsPixels());
            assertTrue(controlPointRms(expected, fit.atlasToPreview(), source) <= 3.0);
        }
    }

    @Test
    void keepsAlreadyAlignedPoseAndProducesDeterministicHashAndFit() {
        final BinaryMask mask = irregularMask(180, 150, true);
        final AffineTransform2D identity = affine(1, 0, 0, 0, 1, 0);

        final ManualSetupFit first = ENGINE.fitManualExterior(
                mask, mask, identity, () -> false);
        final ManualSetupFit second = ENGINE.fitManualExterior(
                mask, mask, identity, () -> false);

        assertEquals(first, second);
        assertEquals(identity, first.atlasToPreview());
        assertEquals(0, first.boundaryRmsPixels(), 1e-12);
        assertEquals(1, first.overlap(), 1e-12);
        assertTrue(first.inputHash().matches("[0-9a-f]{64}"));
        assertNotEquals(
                first.inputHash(),
                ENGINE.fitManualExterior(
                        mask,
                        mask,
                        affine(1, 0, 0.5, 0, 1, 0),
                        () -> false).inputHash());
    }

    @Test
    void rejectsEmptyDegenerateAndWrongSpaceInputs() {
        final BinaryMask mask = irregularMask(180, 150, false);
        final AffineTransform2D identity = affine(1, 0, 0, 0, 1, 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> ENGINE.fitManualExterior(
                        BinaryMask.empty(20, 20), mask, identity,
                        () -> false));
        assertThrows(
                IllegalArgumentException.class,
                () -> ENGINE.fitManualExterior(
                        mask, BinaryMask.empty(20, 20), identity,
                        () -> false));
        assertThrows(
                IllegalArgumentException.class,
                () -> ENGINE.fitManualExterior(
                        horizontalLine(100, 20),
                        horizontalLine(100, 20),
                        identity,
                        () -> false));
        final AffineTransform2D wrongDirection = new AffineTransform2D(
                PREVIEW, ATLAS, 1, 0, 0, 0, 1, 0);
        assertThrows(
                IllegalArgumentException.class,
                () -> ENGINE.fitManualExterior(
                        mask, mask, wrongDirection, () -> false));
    }

    @Test
    void observesCancellationBeforeAndDuringMaskProcessing() {
        final BinaryMask small = irregularMask(180, 150, false);
        final AffineTransform2D identity = affine(1, 0, 0, 0, 1, 0);
        assertThrows(
                CancellationException.class,
                () -> ENGINE.fitManualExterior(
                        small, small, identity, () -> true));

        final BinaryMask large = irregularMask(440, 320, false);
        final AtomicInteger checks = new AtomicInteger();
        assertThrows(
                CancellationException.class,
                () -> ENGINE.fitManualExterior(
                        large,
                        large,
                        centeredAffine(large, 440, 320,
                                0, 1, 0, 1, false),
                        () -> checks.incrementAndGet() > 12));
        assertTrue(checks.get() > 12,
                "Cancellation should be checked again during processing");
    }

    @Test
    void completesAFullPreviewWorkloadWithinInteractiveBudget() {
        final BinaryMask source = irregularMask(953, 600, false);
        final AffineTransform2D expected = centeredAffine(
                source, 953, 600, 27, 0.68, 0.08, 0.63, false);
        final BinaryMask destination = MaskWarp.warp(
                source, 953, 600, expected);
        final AffineTransform2D current = centeredAffine(
                source, 953, 600, 0, 1, 0, 1, false);

        org.junit.jupiter.api.Assertions.assertTimeout(
                Duration.ofSeconds(20),
                () -> {
                    final ManualSetupFit fit = ENGINE.fitManualExterior(
                            source, destination, current, () -> false);
                    assertTrue(fit.boundaryRmsPixels() <= 1.5);
                });
    }

    private static BinaryMask irregularMask(
            final int width,
            final int height,
            final boolean hole) {
        final int[][] vertices = {
            {20, 42}, {42, 17}, {91, 11}, {137, 22}, {191, 13},
            {237, 44}, {225, 76}, {243, 112}, {216, 148},
            {167, 185}, {119, 174}, {75, 187}, {29, 154},
            {37, 119}, {17, 88}, {31, 65}
        };
        final double scaleX = width / 260.0;
        final double scaleY = height / 200.0;
        final boolean[] values = new boolean[Math.multiplyExact(width, height)];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                boolean inside = false;
                for (int index = 0, previous = vertices.length - 1;
                        index < vertices.length;
                        previous = index++) {
                    final int[] first = vertices[index];
                    final int[] second = vertices[previous];
                    final double firstX = first[0] * scaleX;
                    final double firstY = first[1] * scaleY;
                    final double secondX = second[0] * scaleX;
                    final double secondY = second[1] * scaleY;
                    if ((firstY > y) != (secondY > y)
                            && x < (secondX - firstX)
                            * (y - firstY) / (secondY - firstY) + firstX) {
                        inside = !inside;
                    }
                }
                if (hole && inside) {
                    final double dx = x / scaleX - 126;
                    final double dy = y / scaleY - 101;
                    if (dx * dx / 2 + dy * dy <= 9 * 9) {
                        inside = false;
                    }
                }
                values[y * width + x] = inside;
            }
        }
        return BinaryMask.fromBooleans(width, height, values);
    }

    private static BinaryMask punchPreviewHole(
            final BinaryMask mask,
            final int centerX,
            final int centerY,
            final int radius) {
        final boolean[] values = new boolean[
                Math.multiplyExact(mask.width(), mask.height())];
        for (int y = 0; y < mask.height(); y++) {
            for (int x = 0; x < mask.width(); x++) {
                final int dx = x - centerX;
                final int dy = y - centerY;
                values[y * mask.width() + x] = mask.contains(x, y)
                        && dx * dx + dy * dy > radius * radius;
            }
        }
        return BinaryMask.fromBooleans(
                mask.width(), mask.height(), values);
    }

    private static BinaryMask horizontalLine(
            final int width,
            final int height) {
        final boolean[] values = new boolean[width * height];
        for (int x = 10; x < width - 10; x++) {
            values[(height / 2) * width + x] = true;
        }
        return BinaryMask.fromBooleans(width, height, values);
    }

    private static AffineTransform2D centeredAffine(
            final BinaryMask source,
            final int destinationWidth,
            final int destinationHeight,
            final double degrees,
            final double scaleX,
            final double shear,
            final double scaleY,
            final boolean reflected) {
        final double angle = Math.toRadians(degrees);
        final double cosine = Math.cos(angle);
        final double sine = Math.sin(angle);
        final double firstX = reflected ? -scaleX : scaleX;
        final double m00 = cosine * firstX;
        final double m10 = sine * firstX;
        final double m01 = cosine * shear - sine * scaleY;
        final double m11 = sine * shear + cosine * scaleY;
        final double sourceCenterX = (source.width() - 1) * 0.5;
        final double sourceCenterY = (source.height() - 1) * 0.5;
        final double destinationCenterX = (destinationWidth - 1) * 0.5;
        final double destinationCenterY = (destinationHeight - 1) * 0.5;
        return affine(
                m00,
                m01,
                destinationCenterX
                        - m00 * sourceCenterX - m01 * sourceCenterY,
                m10,
                m11,
                destinationCenterY
                        - m10 * sourceCenterX - m11 * sourceCenterY);
    }

    private static AffineTransform2D affine(
            final double m00,
            final double m01,
            final double m02,
            final double m10,
            final double m11,
            final double m12) {
        return new AffineTransform2D(
                ATLAS, PREVIEW,
                m00, m01, m02,
                m10, m11, m12);
    }

    private static double controlPointRms(
            final AffineTransform2D expected,
            final AffineTransform2D actual,
            final BinaryMask source) {
        final double left = 24;
        final double right = Math.min(source.width() - 20, 235);
        final double top = 15;
        final double bottom = Math.min(source.height() - 10, 186);
        final List<Point2D> points = List.of(
                new Point2D(left, top),
                new Point2D(right, top),
                new Point2D(left, bottom),
                new Point2D(right, bottom),
                new Point2D((left + right) * 0.5, (top + bottom) * 0.5));
        double squared = 0;
        for (final Point2D point : points) {
            final Point2D first = expected.apply(point);
            final Point2D second = actual.apply(point);
            squared += Math.pow(first.x() - second.x(), 2)
                    + Math.pow(first.y() - second.y(), 2);
        }
        return Math.sqrt(squared / points.size());
    }

    private static List<Point2D> exteriorBoundary(
            final BinaryMask mask) {
        final int width = mask.width();
        final int height = mask.height();
        final boolean[] exterior = new boolean[width * height];
        final ArrayDeque<Integer> pending = new ArrayDeque<>();
        for (int x = 0; x < width; x++) {
            enqueue(mask, exterior, pending, x, 0);
            enqueue(mask, exterior, pending, x, height - 1);
        }
        for (int y = 0; y < height; y++) {
            enqueue(mask, exterior, pending, 0, y);
            enqueue(mask, exterior, pending, width - 1, y);
        }
        while (!pending.isEmpty()) {
            final int index = pending.removeFirst();
            final int x = index % width;
            final int y = index / width;
            enqueue(mask, exterior, pending, x - 1, y);
            enqueue(mask, exterior, pending, x + 1, y);
            enqueue(mask, exterior, pending, x, y - 1);
            enqueue(mask, exterior, pending, x, y + 1);
        }
        final List<Point2D> boundary = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (mask.contains(x, y)
                        && (isExterior(exterior, width, height, x - 1, y)
                        || isExterior(exterior, width, height, x + 1, y)
                        || isExterior(exterior, width, height, x, y - 1)
                        || isExterior(exterior, width, height, x, y + 1))) {
                    boundary.add(new Point2D(x, y));
                }
            }
        }
        return List.copyOf(boundary);
    }

    private static void enqueue(
            final BinaryMask mask,
            final boolean[] exterior,
            final ArrayDeque<Integer> pending,
            final int x,
            final int y) {
        if (x < 0 || x >= mask.width()
                || y < 0 || y >= mask.height()
                || mask.contains(x, y)) {
            return;
        }
        final int index = y * mask.width() + x;
        if (!exterior[index]) {
            exterior[index] = true;
            pending.addLast(index);
        }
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

    private static double symmetricBoundaryRms(
            final List<Point2D> source,
            final List<Point2D> destination,
            final AffineTransform2D transform) {
        final List<Point2D> mapped = new ArrayList<>();
        double sum = 0;
        for (final Point2D point : source) {
            final Point2D transformed = transform.apply(point);
            mapped.add(transformed);
            sum += nearestSquared(transformed, destination);
        }
        for (final Point2D point : destination) {
            sum += nearestSquared(point, mapped);
        }
        return Math.sqrt(sum / (source.size() + destination.size()));
    }

    private static double nearestSquared(
            final Point2D query,
            final List<Point2D> points) {
        double best = Double.POSITIVE_INFINITY;
        for (final Point2D point : points) {
            final double dx = query.x() - point.x();
            final double dy = query.y() - point.y();
            best = Math.min(best, dx * dx + dy * dy);
        }
        return best;
    }
}
