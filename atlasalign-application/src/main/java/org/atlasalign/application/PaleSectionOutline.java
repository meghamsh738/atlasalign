package org.atlasalign.application;

import java.util.Arrays;
import java.util.BitSet;
import java.util.Optional;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.MaskBounds;

/** Tests whether a uniform bright slide reveals a continuous bilateral tissue outline behind sparse staining. */
public final class PaleSectionOutline {
    private PaleSectionOutline() { }

    public static Optional<BinaryMask> suggest(final float[] pixels,
            final TissueSegmentationResult segmentation, final TissueGeometryResult primary) {
        if (primary.geometry() != SectionGeometry.PARTIAL_OR_DAMAGED
                || segmentation.polarity() != TissuePolarity.DARK_ON_BRIGHT
                || segmentation.supportDetectionMethod() != TissueSupportDetectionMethod.SEGMENTATION_MASK) {
            return Optional.empty();
        }
        final BinaryMask stain = segmentation.mask();
        final int width = stain.width();
        final int height = stain.height();
        if (width < 3 || height < 3 || pixels.length != Math.multiplyExact(width, height)) {
            return Optional.empty();
        }
        final float[] rim = new float[2 * (width + height)];
        for (int x = 0; x < width; x++) {
            rim[x] = pixels[x];
            rim[x + width] = pixels[(height - 1) * width + x];
        }
        for (int y = 0; y < height; y++) {
            rim[2 * width + y] = pixels[y * width];
            rim[2 * width + height + y] = pixels[(y + 1) * width - 1];
        }
        Arrays.sort(rim);
        final float background = rim[rim.length / 2];
        for (int i = 0; i < rim.length; i++) rim[i] = Math.abs(rim[i] - background);
        Arrays.sort(rim);
        final float[] sample = new float[Math.min(32_768, pixels.length)];
        for (int i = 0; i < sample.length; i++) sample[i] = pixels[(int) ((long) i * pixels.length / sample.length)];
        Arrays.sort(sample);
        final double contrast = (double) background - sample[sample.length / 100];
        final double noise = 1.4826 * rim[rim.length / 2]; // Median absolute deviation of the slide rim.
        if (!(contrast > 0) || noise > contrast * 0.04) return Optional.empty();
        final double band = Math.max(4 * noise, 0.08 * contrast);
        final boolean[] mask = new boolean[pixels.length];
        int outer = 0;
        int inner = 0;
        for (int i = 0; i < pixels.length; i++) {
            mask[i] = pixels[i] < background - band;
            if (mask[i]) outer++;
            if (pixels[i] < background - 1.5 * band) inner++;
        }
        // Two thresholds must give similar tissue areas, and the proposal must recover substantial missing tissue.
        if (outer < 1.12 * stain.foregroundCount() || outer > pixels.length * 0.85
                || 2.0 * inner < 0.90 * (outer + inner)) return Optional.empty();
        final BinaryMask outline = TissueSupportDetector.retainComponents(width, height, mask);
        if (outline.isEmpty()) return Optional.empty();
        final BitSet observed = stain.copyBits();
        observed.andNot(outline.copyBits());
        if (observed.cardinality() > 0.10 * stain.foregroundCount()) return Optional.empty();
        final TissueGeometryResult shape = new TissueGeometryClassifier().classify(outline);
        if (shape.geometry() != SectionGeometry.FULL || shape.connectedComponentCount() != 1
                || shape.imageLeftEdgeDispersion() < 0.035 || shape.imageRightEdgeDispersion() < 0.035
                || hasDeepNarrowNotch(outline)) return Optional.empty();
        return Optional.of(outline);
    }

    /** Look for an exterior gap deeper than a tenth of the tissue span, bracketed by tissue on both sides. */
    private static boolean hasDeepNarrowNotch(final BinaryMask mask) {
        final MaskBounds bounds = mask.bounds();
        final int w = bounds.width();
        final int h = bounds.height();
        final int[] left = new int[h], right = new int[h], top = new int[w], bottom = new int[w];
        for (final int[] edge : new int[][]{left, right, top, bottom}) Arrays.fill(edge, Integer.MAX_VALUE);
        final BitSet bits = mask.copyBits();
        for (int i = bits.nextSetBit(0); i >= 0; i = bits.nextSetBit(i + 1)) {
            final int x = i % mask.width() - bounds.minimumX();
            final int y = i / mask.width() - bounds.minimumY();
            left[y] = Math.min(left[y], x);
            right[y] = Math.min(right[y], w - 1 - x);
            top[x] = Math.min(top[x], y);
            bottom[x] = Math.min(bottom[x], h - 1 - y);
        }
        return notched(left, w) || notched(right, w) || notched(top, h) || notched(bottom, h);
    }

    private static boolean notched(final int[] edge, final int depth) {
        final int step = Math.max(2, (int) Math.round(0.04 * edge.length));
        for (int i = step; i < edge.length - step; i++) {
            final int shoulders = Math.max(edge[i - step], edge[i + step]);
            if (edge[i] != Integer.MAX_VALUE && (double) edge[i] - shoulders > 0.10 * depth) return true;
        }
        return false;
    }
}
