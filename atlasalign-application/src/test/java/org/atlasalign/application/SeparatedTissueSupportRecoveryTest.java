package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.BitSet;
import java.util.OptionalDouble;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.MaskBounds;
import org.junit.jupiter.api.Test;

class SeparatedTissueSupportRecoveryTest {

    @Test
    void recoversDimOuterTissueWhileKeepingTwoLateralPiecesSeparate() {
        final int width = 400;
        final int height = 240;
        final float[] pixels = twoDimPieces(width, height);
        final TissueSegmentationResult base = new TissueSegmenter().segment(
                width, height, pixels);
        final BinaryMask primaryMask = threshold(pixels, width, height, 82);
        final TissueSegmentationResult primary = asOrdinarySupport(
                base, primaryMask, 82);
        final TissueGeometryResult primaryGeometry = geometry(
                primaryMask, SectionGeometry.PARTIAL_OR_DAMAGED);

        final var recovered = new SeparatedTissueSupportRecovery().suggest(
                width, height, pixels, primary, primaryGeometry);

        assertTrue(recovered.isPresent());
        final var result = recovered.orElseThrow();
        assertTrue(result.backgroundP99() < 30);
        assertTrue(result.threshold() < 35);
        assertTrue(result.addedAreaRatio() >= 1.10);
        assertTrue(result.retainedPrimaryFraction() >= 0.95);
        assertTrue(new TissueGeometryClassifier()
                .supportsDisjoinedLateralPieces(result.supportMask()));
    }

    @Test
    void refusesNormalFullSectionAndLowContrastBackground() {
        final int width = 400;
        final int height = 240;
        final float[] pixels = twoDimPieces(width, height);
        final TissueSegmentationResult base = new TissueSegmenter().segment(
                width, height, pixels);
        final BinaryMask primaryMask = threshold(pixels, width, height, 82);
        final TissueSegmentationResult primary = asOrdinarySupport(
                base, primaryMask, 82);

        assertTrue(new SeparatedTissueSupportRecovery().suggest(width, height,
                pixels, primary, geometry(primaryMask, SectionGeometry.FULL)).isEmpty());
        assertTrue(new SeparatedTissueSupportRecovery().suggest(width, height,
                pixels, primary, geometry(primaryMask,
                        SectionGeometry.PARTIAL_OR_DAMAGED, 1, 1)).isEmpty(),
                "recovery needs two substantial components in the primary mask");

        final float[] flatContrast = pixels.clone();
        for (int index = 0; index < flatContrast.length; index++) {
            if (flatContrast[index] > 8) flatContrast[index] = 14;
        }
        assertTrue(new SeparatedTissueSupportRecovery().suggest(width, height,
                flatContrast, primary, geometry(primaryMask,
                        SectionGeometry.PARTIAL_OR_DAMAGED)).isEmpty());
    }

    private static float[] twoDimPieces(final int width, final int height) {
        final float[] pixels = new float[width * height];
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                final int index = y * width + x;
                final double noise = (x * 13 + y * 7) % 9;
                pixels[index] = (float) (2 + noise * 0.5);
                final double left = ellipse(x, y, 105, 120, 68, 90);
                final double right = ellipse(x, y, 295, 120, 68, 90);
                final double tissue = Math.min(left, right);
                if (tissue < 1) {
                    pixels[index] = (float) (47 + 59 * (1 - tissue) + noise * 0.5);
                }
            }
        }
        return pixels;
    }

    private static double ellipse(
            final int x, final int y, final int cx, final int cy,
            final int rx, final int ry) {
        final double dx = (x - cx) / (double) rx;
        final double dy = (y - cy) / (double) ry;
        return dx * dx + dy * dy;
    }

    private static BinaryMask threshold(
            final float[] pixels, final int width, final int height, final float cutoff) {
        final BitSet bits = new BitSet(pixels.length);
        for (int index = 0; index < pixels.length; index++) {
            if (pixels[index] > cutoff) bits.set(index);
        }
        return BinaryMask.fromBitSet(width, height, bits);
    }

    private static TissueSegmentationResult asOrdinarySupport(
            final TissueSegmentationResult base, final BinaryMask mask, final float cutoff) {
        return new TissueSegmentationResult(mask, TissuePolarity.BRIGHT_ON_DARK,
                cutoff, (double) mask.foregroundCount() / (mask.width() * mask.height()),
                base.largestComponentFraction(), 0, TissueSegmentationMethod.ORDINARY_OTSU,
                base.histogramLowerBound(), base.histogramUpperBound(),
                base.percentileWindowFallback(), base.candidateScore(),
                base.candidates(), base.auditNotes(), mask,
                TissueSupportDetectionMethod.SEGMENTATION_MASK);
    }

    private static TissueGeometryResult geometry(
            final BinaryMask mask, final SectionGeometry geometry) {
        return geometry(mask, geometry, 2, 2);
    }

    private static TissueGeometryResult geometry(
            final BinaryMask mask,
            final SectionGeometry geometry,
            final int connectedComponents,
            final int substantialComponents) {
        final MaskBounds bounds = mask.bounds();
        return new TissueGeometryResult(geometry, bounds,
                (double) bounds.width() / bounds.height(),
                (double) mask.foregroundCount() / (bounds.width() * bounds.height()),
                0.10, 0.10, 0.50, 1.0, connectedComponents,
                substantialComponents, OptionalDouble.empty());
    }
}
