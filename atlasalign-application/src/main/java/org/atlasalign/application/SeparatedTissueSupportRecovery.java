package org.atlasalign.application;

import java.util.Arrays;
import java.util.BitSet;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.atlasalign.core.BinaryMask;

/** Recovers a conservative exterior support for two bright tissue pieces on a dark field. */
public final class SeparatedTissueSupportRecovery {

    private static final double MINIMUM_ADDED_AREA_RATIO = 1.10;
    private static final double MINIMUM_PRIMARY_COVERAGE = 0.95;
    private static final double MAXIMUM_RECOVERED_AREA_FRACTION = 0.85;
    private static final double MINIMUM_BACKGROUND_SIGNAL_GAP = 3.0;
    private static final double MINIMUM_RELATIVE_SIGNAL_GAP = 0.50;

    /** Accepted mask and measurements used to decide whether it is safe to suggest. */
    public record Recovery(
            BinaryMask supportMask,
            double backgroundMedian,
            double backgroundP99,
            double robustBackgroundNoise,
            double threshold,
            double addedAreaRatio,
            double retainedPrimaryFraction) {

        public Recovery {
            supportMask = Objects.requireNonNull(supportMask, "supportMask");
            if (supportMask.isEmpty()
                    || !Double.isFinite(backgroundMedian)
                    || !Double.isFinite(backgroundP99)
                    || !Double.isFinite(robustBackgroundNoise)
                    || !Double.isFinite(threshold)
                    || !Double.isFinite(addedAreaRatio)
                    || !Double.isFinite(retainedPrimaryFraction)
                    || addedAreaRatio < 1
                    || retainedPrimaryFraction < 0
                    || retainedPrimaryFraction > 1) {
                throw new IllegalArgumentException("Recovered support measurements are invalid");
            }
        }
    }

    /**
     * Proposes a lower-noise-threshold support only for a damaged bright-on-dark
     * case whose candidate still resolves into two substantial lateral pieces.
     * The segmentation mask and its statistics are never changed.
     */
    public Optional<Recovery> suggest(
            final int width,
            final int height,
            final float[] previewPixels,
            final TissueSegmentationResult segmentation,
            final TissueGeometryResult primaryGeometry) {
        Objects.requireNonNull(previewPixels, "previewPixels");
        Objects.requireNonNull(segmentation, "segmentation");
        Objects.requireNonNull(primaryGeometry, "primaryGeometry");
        if (width <= 0 || height <= 0
                || previewPixels.length != Math.multiplyExact(width, height)
                || segmentation.mask().width() != width
                || segmentation.mask().height() != height
                || segmentation.supportMask().width() != width
                || segmentation.supportMask().height() != height) {
            throw new IllegalArgumentException("Recovery inputs must share preview geometry");
        }
        if (segmentation.polarity() != TissuePolarity.BRIGHT_ON_DARK
                || segmentation.supportDetectionMethod()
                        != TissueSupportDetectionMethod.SEGMENTATION_MASK
                || primaryGeometry.geometry() == SectionGeometry.FULL
                || primaryGeometry.geometry() == SectionGeometry.IMAGE_LEFT_HALF
                || primaryGeometry.geometry() == SectionGeometry.IMAGE_RIGHT_HALF
                || primaryGeometry.substantialComponentCount() < 2) {
            return Optional.empty();
        }
        for (final float value : previewPixels) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("Recovery preview contains a non-finite value");
            }
        }

        final Optional<Background> backgroundEstimate = backgroundFromCorners(
                width, height, previewPixels);
        if (backgroundEstimate.isEmpty()) return Optional.empty();
        final Background background = backgroundEstimate.orElseThrow();
        final double tissueSignal = medianInside(
                previewPixels, segmentation.supportMask());
        final double threshold = Math.max(background.p99(),
                background.median() + 3.0 * background.noise());
        final double signalGap = tissueSignal - threshold;
        if (!(signalGap >= Math.max(MINIMUM_BACKGROUND_SIGNAL_GAP * background.noise(),
                MINIMUM_RELATIVE_SIGNAL_GAP * tissueSignal))
                || !(segmentation.threshold() > threshold + 2.0 * background.noise())) {
            return Optional.empty();
        }

        final int radius = Math.max(1, Math.min(4,
                (int) Math.round(Math.min(width, height) / 256.0)));
        final float[] smoothed = boxBlur(width, height, previewPixels, radius);
        final boolean[] foreground = new boolean[smoothed.length];
        for (int index = 0; index < smoothed.length; index++) {
            foreground[index] = smoothed[index] > threshold;
        }
        BinaryMask recovered = TissueSupportDetector.retainComponents(
                width, height, foreground);
        if (recovered.isEmpty()) return Optional.empty();
        recovered = fillInteriorHoles(recovered);

        final BinaryMask prior = segmentation.supportMask();
        final double priorCoverage = overlapFraction(prior, recovered);
        final double areaRatio = (double) recovered.foregroundCount()
                / prior.foregroundCount();
        final double recoveredArea = (double) recovered.foregroundCount()
                / previewPixels.length;
        if (priorCoverage < MINIMUM_PRIMARY_COVERAGE
                || areaRatio < MINIMUM_ADDED_AREA_RATIO
                || recoveredArea > MAXIMUM_RECOVERED_AREA_FRACTION
                || !new TissueGeometryClassifier()
                        .supportsDisjoinedLateralPieces(recovered)) {
            return Optional.empty();
        }
        return Optional.of(new Recovery(recovered, background.median(), background.p99(),
                background.noise(), threshold, areaRatio, priorCoverage));
    }

    private record Background(double median, double p99, double noise) { }

    private record BackgroundTile(double median, double noise, float[] values) { }

    private static Optional<Background> backgroundFromCorners(
            final int width, final int height, final float[] pixels) {
        if (width < 10 || height < 10) return Optional.empty();
        final int tileSize = Math.max(5, Math.min(64,
                (int) Math.round(Math.min(width, height) * 0.04)));
        final List<BackgroundTile> tiles = new ArrayList<>(4);
        addCornerTile(tiles, width, height, pixels, 0, 0, tileSize);
        addCornerTile(tiles, width, height, pixels, width - tileSize, 0, tileSize);
        addCornerTile(tiles, width, height, pixels, 0, height - tileSize, tileSize);
        addCornerTile(tiles, width, height, pixels,
                width - tileSize, height - tileSize, tileSize);
        final List<BackgroundTile> byMedian = tiles.stream()
                .sorted(Comparator.comparingDouble(BackgroundTile::median))
                .toList();
        final float[] lowestNoiseValues = {
            (float) byMedian.get(0).noise(), (float) byMedian.get(1).noise()
        };
        Arrays.sort(lowestNoiseValues);
        final double backgroundTolerance = Math.max(5.0,
                6.0 * percentile(lowestNoiseValues, 0.50));
        final double lowestMedian = byMedian.get(0).median();
        final List<BackgroundTile> backgroundTiles = tiles.stream()
                .filter(tile -> tile.median() <= lowestMedian + backgroundTolerance)
                .toList();
        if (backgroundTiles.size() < 2) return Optional.empty();
        final float[] pooled = new float[Math.multiplyExact(
                backgroundTiles.size(), Math.multiplyExact(tileSize, tileSize))];
        final float[] tileP99s = new float[backgroundTiles.size()];
        int offset = 0;
        for (int tileIndex = 0; tileIndex < backgroundTiles.size(); tileIndex++) {
            final BackgroundTile tile = backgroundTiles.get(tileIndex);
            System.arraycopy(tile.values(), 0, pooled, offset, tile.values().length);
            offset += tile.values().length;
            final float[] sorted = tile.values().clone();
            Arrays.sort(sorted);
            tileP99s[tileIndex] = (float) percentile(sorted, 0.99);
        }
        Arrays.sort(pooled);
        final double median = percentile(pooled, 0.50);
        final float[] deviations = new float[pooled.length];
        for (int index = 0; index < pooled.length; index++) {
            deviations[index] = (float) Math.abs(pooled[index] - median);
        }
        Arrays.sort(deviations);
        Arrays.sort(tileP99s);
        final double p99 = percentile(tileP99s, 0.75);
        final double noise = 1.4826 * percentile(deviations, 0.50);
        return Optional.of(new Background(median, p99, noise));
    }

    private static void addCornerTile(
            final List<BackgroundTile> tiles,
            final int width,
            final int height,
            final float[] pixels,
            final int left,
            final int top,
            final int size) {
        final float[] values = new float[Math.multiplyExact(size, size)];
        int offset = 0;
        for (int y = top; y < top + size; y++) {
            System.arraycopy(pixels, y * width + left, values, offset, size);
            offset += size;
        }
        final float[] sorted = values.clone();
        Arrays.sort(sorted);
        final double median = percentile(sorted, 0.50);
        final float[] deviations = new float[values.length];
        for (int index = 0; index < values.length; index++) {
            deviations[index] = (float) Math.abs(values[index] - median);
        }
        Arrays.sort(deviations);
        tiles.add(new BackgroundTile(median,
                1.4826 * percentile(deviations, 0.50), values));
    }

    private static double medianInside(final float[] pixels, final BinaryMask mask) {
        final BitSet inside = mask.copyBits();
        final int count = inside.cardinality();
        final float[] values = new float[count];
        int offset = 0;
        for (int index = inside.nextSetBit(0); index >= 0;
                index = inside.nextSetBit(index + 1)) {
            values[offset++] = pixels[index];
        }
        Arrays.sort(values);
        return percentile(values, 0.50);
    }

    private static double percentile(final float[] sorted, final double q) {
        if (sorted.length == 0) return Double.NaN;
        final double position = q * (sorted.length - 1);
        final int lower = (int) Math.floor(position);
        final int upper = (int) Math.ceil(position);
        final double fraction = position - lower;
        return sorted[lower] * (1.0 - fraction) + sorted[upper] * fraction;
    }

    private static float[] boxBlur(
            final int width, final int height, final float[] source, final int radius) {
        final float[] horizontal = new float[source.length];
        final float[] result = new float[source.length];
        for (int y = 0; y < height; y++) {
            double sum = 0;
            int start = 0;
            int end = Math.min(width - 1, radius);
            for (int x = start; x <= end; x++) sum += source[y * width + x];
            for (int x = 0; x < width; x++) {
                horizontal[y * width + x] = (float) (sum / (end - start + 1));
                final int nextStart = Math.max(0, x + 1 - radius);
                final int nextEnd = Math.min(width - 1, x + 1 + radius);
                if (nextStart > start) sum -= source[y * width + start];
                if (nextEnd > end) sum += source[y * width + nextEnd];
                start = nextStart;
                end = nextEnd;
            }
        }
        for (int x = 0; x < width; x++) {
            double sum = 0;
            int start = 0;
            int end = Math.min(height - 1, radius);
            for (int y = start; y <= end; y++) sum += horizontal[y * width + x];
            for (int y = 0; y < height; y++) {
                result[y * width + x] = (float) (sum / (end - start + 1));
                final int nextStart = Math.max(0, y + 1 - radius);
                final int nextEnd = Math.min(height - 1, y + 1 + radius);
                if (nextStart > start) sum -= horizontal[start * width + x];
                if (nextEnd > end) sum += horizontal[nextEnd * width + x];
                start = nextStart;
                end = nextEnd;
            }
        }
        return result;
    }

    private static BinaryMask fillInteriorHoles(final BinaryMask mask) {
        final BitSet remaining = mask.copyBits();
        final BitSet combined = new BitSet(Math.multiplyExact(mask.width(), mask.height()));
        final int[] queue = new int[mask.foregroundCount()];
        final int width = mask.width();
        final int height = mask.height();
        while (!remaining.isEmpty()) {
            final int start = remaining.nextSetBit(0);
            final BitSet component = new BitSet(Math.multiplyExact(width, height));
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            remaining.clear(start);
            while (head < tail) {
                final int index = queue[head++];
                component.set(index);
                final int x = index % width;
                final int y = index / width;
                for (int dy = -1; dy <= 1; dy++) {
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) continue;
                        final int nx = x + dx;
                        final int ny = y + dy;
                        if (nx < 0 || nx >= width || ny < 0 || ny >= height) continue;
                        final int neighbor = ny * width + nx;
                        if (remaining.get(neighbor)) {
                            remaining.clear(neighbor);
                            queue[tail++] = neighbor;
                        }
                    }
                }
            }
            final BinaryMask filled = fillSingleComponentHoles(
                    BinaryMask.fromBitSet(width, height, component));
            combined.or(filled.copyBits());
        }
        return BinaryMask.fromBitSet(width, height, combined);
    }

    private static BinaryMask fillSingleComponentHoles(final BinaryMask mask) {
        final int width = mask.width();
        final int height = mask.height();
        final int pixelCount = Math.multiplyExact(width, height);
        final boolean[] exterior = new boolean[pixelCount];
        final int[] queue = new int[pixelCount];
        int tail = 0;
        for (int x = 0; x < width; x++) {
            tail = enqueue(x, mask, exterior, queue, tail);
            tail = enqueue((height - 1) * width + x, mask, exterior, queue, tail);
        }
        for (int y = 1; y < height - 1; y++) {
            tail = enqueue(y * width, mask, exterior, queue, tail);
            tail = enqueue(y * width + width - 1, mask, exterior, queue, tail);
        }
        int head = 0;
        while (head < tail) {
            final int index = queue[head++];
            final int x = index % width;
            final int y = index / width;
            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dy == 0) continue;
                    final int nx = x + dx;
                    final int ny = y + dy;
                    if (nx >= 0 && nx < width && ny >= 0 && ny < height) {
                        tail = enqueue(ny * width + nx, mask, exterior, queue, tail);
                    }
                }
            }
        }
        final BitSet filled = new BitSet(pixelCount);
        for (int index = 0; index < pixelCount; index++) {
            if (!exterior[index]) filled.set(index);
        }
        return BinaryMask.fromBitSet(width, height, filled);
    }

    private static int enqueue(
            final int index, final BinaryMask mask, final boolean[] exterior,
            final int[] queue, final int tail) {
        if (!mask.contains(index % mask.width(), index / mask.width())
                && !exterior[index]) {
            exterior[index] = true;
            queue[tail] = index;
            return tail + 1;
        }
        return tail;
    }

    private static double overlapFraction(final BinaryMask expected, final BinaryMask candidate) {
        final BitSet overlap = expected.copyBits();
        overlap.and(candidate.copyBits());
        return expected.foregroundCount() == 0 ? 0
                : (double) overlap.cardinality() / expected.foregroundCount();
    }
}
