package org.atlasalign.application;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.atlasalign.core.Point2D;

/**
 * Creates review-only whole-slide section proposals from a bounded grayscale
 * preview. Automatic polarity can recover whole bright sections from their tissue cores.
 */
public final class SlideSectionSuggester {

    public static final int MAX_PREVIEW_DIMENSION = 2_048;

    public enum Polarity {
        AUTO("Automatic"),
        DARK_FOREGROUND("Dark regions"),
        BRIGHT_FOREGROUND("Bright regions");

        private final String displayName;

        Polarity(final String displayName) {
            this.displayName = displayName;
        }

        public String displayName() {
            return displayName;
        }
    }

    public record Settings(Polarity polarity, long minimumSourceArea) {
        public Settings {
            polarity = Objects.requireNonNull(polarity, "polarity");
            if (minimumSourceArea < 1) {
                throw new IllegalArgumentException(
                        "Minimum component area must be at least one source pixel");
            }
        }
    }

    public record Suggestion(
            List<Point2D> sourceBounds,
            int previewComponentPixels,
            double approximateSourceArea) {
        public Suggestion {
            sourceBounds = List.copyOf(Objects.requireNonNull(
                    sourceBounds, "sourceBounds"));
            if (sourceBounds.size() != 4 || previewComponentPixels < 1
                    || !Double.isFinite(approximateSourceArea)
                    || approximateSourceArea <= 0) {
                throw new IllegalArgumentException(
                        "A slide suggestion must be a valid rectangular component bound");
            }
        }
    }

    public record Result(
            int threshold,
            Polarity polarity,
            int previewWidth,
            int previewHeight,
            int sourceWidth,
            int sourceHeight,
            List<Suggestion> suggestions,
            String diagnostic) {
        public Result {
            if (threshold < 0 || threshold > 255 || previewWidth <= 0
                    || previewHeight <= 0 || sourceWidth <= 0
                    || sourceHeight <= 0) {
                throw new IllegalArgumentException(
                        "Slide-suggestion result dimensions are invalid");
            }
            polarity = Objects.requireNonNull(polarity, "polarity");
            suggestions = List.copyOf(Objects.requireNonNull(
                    suggestions, "suggestions"));
            diagnostic = diagnostic == null ? "" : diagnostic.trim();
        }
    }

    /**
     * @param grayscalePreview row-major 8-bit display values from an
     *                         independently allocated preview
     * @param previewWidth preview width
     * @param previewHeight preview height
     * @param sourceWidth original source width
     * @param sourceHeight original source height
     * @param settings slide-specific polarity and minimum source-area rule
     * @param cancelled cooperative cancellation signal
     */
    public Result suggest(
            final int[] grayscalePreview,
            final int previewWidth,
            final int previewHeight,
            final int sourceWidth,
            final int sourceHeight,
            final Settings settings,
            final BooleanSupplier cancelled) {
        final int[] pixels = Objects.requireNonNull(
                grayscalePreview, "grayscalePreview");
        final Settings rules = Objects.requireNonNull(settings, "settings");
        final BooleanSupplier cancellation = Objects.requireNonNull(
                cancelled, "cancelled");
        validateInput(pixels, previewWidth, previewHeight,
                sourceWidth, sourceHeight);
        final int[] histogram = new int[256];
        for (int index = 0; index < pixels.length; index++) {
            checkCancelled(cancellation);
            final int value = pixels[index];
            if (value < 0 || value > 255) {
                throw new IllegalArgumentException(
                        "Preview grayscale values must be in 0..255");
            }
            histogram[value]++;
        }
        final int threshold = otsuThreshold(histogram);
        if (occupiedBins(histogram) < 2) {
            return result(threshold, rules, previewWidth, previewHeight,
                    sourceWidth, sourceHeight, List.of(),
                    "The preview has no intensity contrast; no proposals were created.");
        }
        final Polarity polarity = rules.polarity() == Polarity.AUTO
                ? inferPolarity(pixels, previewWidth, previewHeight, threshold) : rules.polarity();
        if (rules.polarity() == Polarity.AUTO && polarity == Polarity.BRIGHT_FOREGROUND
                && Math.min(previewWidth, previewHeight) >= 32) {
            return FluorescenceSlideSections.suggest(pixels, previewWidth, previewHeight,
                    sourceWidth, sourceHeight, rules.minimumSourceArea(), cancellation);
        }
        final boolean[] foreground = new boolean[pixels.length];
        for (int index = 0; index < pixels.length; index++) {
            final int value = pixels[index];
            foreground[index] = polarity == Polarity.DARK_FOREGROUND
                    ? value <= threshold : value > threshold;
        }
        final List<Suggestion> suggestions = components(foreground,
                previewWidth, previewHeight, sourceWidth, sourceHeight,
                rules, cancellation);
        return result(threshold, new Settings(polarity, rules.minimumSourceArea()), previewWidth, previewHeight,
                sourceWidth, sourceHeight, suggestions,
                suggestions.isEmpty()
                        ? "No components met the selected polarity and minimum area rule."
                        : "Pending bounding-box proposals; review and accept each section explicitly.");
    }

    public Result suggest(
            final int[] grayscalePreview,
            final int previewWidth,
            final int previewHeight,
            final int sourceWidth,
            final int sourceHeight,
            final Settings settings) {
        return suggest(grayscalePreview, previewWidth, previewHeight,
                sourceWidth, sourceHeight, settings, () -> false);
    }

    private static List<Suggestion> components(
            final boolean[] foreground,
            final int width,
            final int height,
            final int sourceWidth,
            final int sourceHeight,
            final Settings settings,
            final BooleanSupplier cancelled) {
        final boolean[] visited = new boolean[foreground.length];
        final int[] queue = new int[foreground.length];
        final double scaleX = sourceWidth / (double) width;
        final double scaleY = sourceHeight / (double) height;
        final double sourceAreaPerPreviewPixel = scaleX * scaleY;
        final List<Suggestion> result = new ArrayList<>();
        for (int start = 0; start < foreground.length; start++) {
            if ((start & 0x3fff) == 0) checkCancelled(cancelled);
            if (!foreground[start] || visited[start]) continue;
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            visited[start] = true;
            int minimumX = start % width;
            int maximumX = minimumX;
            int minimumY = start / width;
            int maximumY = minimumY;
            while (head < tail) {
                if ((head & 0xfff) == 0) checkCancelled(cancelled);
                final int current = queue[head++];
                final int x = current % width;
                final int y = current / width;
                minimumX = Math.min(minimumX, x);
                maximumX = Math.max(maximumX, x);
                minimumY = Math.min(minimumY, y);
                maximumY = Math.max(maximumY, y);
                for (int offsetY = -1; offsetY <= 1; offsetY++) {
                    final int neighborY = y + offsetY;
                    if (neighborY < 0 || neighborY >= height) continue;
                    for (int offsetX = -1; offsetX <= 1; offsetX++) {
                        if (offsetX == 0 && offsetY == 0) continue;
                        final int neighborX = x + offsetX;
                        if (neighborX < 0 || neighborX >= width) continue;
                        final int neighbor = neighborY * width + neighborX;
                        if (foreground[neighbor] && !visited[neighbor]) {
                            visited[neighbor] = true;
                            queue[tail++] = neighbor;
                        }
                    }
                }
            }
            final double area = tail * sourceAreaPerPreviewPixel;
            final double left = minimumX * scaleX;
            final double top = minimumY * scaleY;
            // Multiplying the full preview extent by its reciprocal scale can
            // round a few ulps beyond the integer source edge. Keep the right
            // and bottom pixel edges exactly inside the source coordinate space.
            final double right = Math.min(sourceWidth,
                    (maximumX + 1.0) * scaleX);
            final double bottom = Math.min(sourceHeight,
                    (maximumY + 1.0) * scaleY);
            if (area < settings.minimumSourceArea()
                    || right - left < 2 || bottom - top < 2) {
                continue;
            }
            result.add(new Suggestion(List.of(
                    new Point2D(left, top), new Point2D(right, top),
                    new Point2D(right, bottom), new Point2D(left, bottom)),
                    tail, area));
        }
        return readingOrder(result);
    }

    /**
     * Orders components in slide-reading order. Exact top-edge ordering is
     * unstable for sections in the same horizontal band: a small difference
     * in their tissue boundary can move a right-hand section ahead of the
     * left-hand one. Group component centers into row bands using a tolerance
     * derived from the typical component height, then order each band from
     * left to right.
     */
    static List<Suggestion> readingOrder(
            final List<Suggestion> suggestions) {
        if (suggestions.size() < 2) return List.copyOf(suggestions);
        final List<Double> heights = suggestions.stream()
                .map(SlideSectionSuggester::height)
                .sorted()
                .toList();
        final double medianHeight = heights.get(heights.size() / 2);
        final double rowTolerance = Math.max(2.0, medianHeight * 0.6);
        final List<Suggestion> topToBottom = new ArrayList<>(suggestions);
        topToBottom.sort((left, right) -> Double.compare(
                centerY(left), centerY(right)));

        final List<List<Suggestion>> rows = new ArrayList<>();
        final List<Double> rowCenters = new ArrayList<>();
        for (final Suggestion suggestion : topToBottom) {
            final double center = centerY(suggestion);
            final int lastIndex = rows.size() - 1;
            if (lastIndex < 0
                    || center - rowCenters.get(lastIndex) > rowTolerance) {
                final List<Suggestion> row = new ArrayList<>();
                row.add(suggestion);
                rows.add(row);
                rowCenters.add(center);
            } else {
                final List<Suggestion> row = rows.get(lastIndex);
                final double previousCenter = rowCenters.get(lastIndex);
                row.add(suggestion);
                rowCenters.set(lastIndex, previousCenter
                        + (center - previousCenter) / row.size());
            }
        }

        final List<Suggestion> ordered = new ArrayList<>(suggestions.size());
        for (final List<Suggestion> row : rows) {
            row.sort((left, right) -> {
                final int byColumn = Double.compare(left.sourceBounds().get(0).x(),
                        right.sourceBounds().get(0).x());
                return byColumn != 0 ? byColumn
                        : Double.compare(centerY(left), centerY(right));
            });
            ordered.addAll(row);
        }
        return List.copyOf(ordered);
    }

    private static double centerY(final Suggestion suggestion) {
        final List<Point2D> bounds = suggestion.sourceBounds();
        return (bounds.get(0).y() + bounds.get(2).y()) / 2.0;
    }

    private static double height(final Suggestion suggestion) {
        final List<Point2D> bounds = suggestion.sourceBounds();
        return bounds.get(2).y() - bounds.get(0).y();
    }

    private static Result result(
            final int threshold,
            final Settings settings,
            final int previewWidth,
            final int previewHeight,
            final int sourceWidth,
            final int sourceHeight,
            final List<Suggestion> suggestions,
            final String diagnostic) {
        return new Result(threshold, settings.polarity(), previewWidth,
                previewHeight, sourceWidth, sourceHeight, suggestions,
                diagnostic);
    }

    private static void validateInput(
            final int[] pixels,
            final int previewWidth,
            final int previewHeight,
            final int sourceWidth,
            final int sourceHeight) {
        if (previewWidth <= 0 || previewHeight <= 0 || sourceWidth <= 0
                || sourceHeight <= 0
                || previewWidth > MAX_PREVIEW_DIMENSION
                || previewHeight > MAX_PREVIEW_DIMENSION
                || (long) previewWidth * previewHeight != pixels.length) {
            throw new IllegalArgumentException(
                    "Preview dimensions must match the pixel array and be no larger than 2048 per side");
        }
    }

    private static int occupiedBins(final int[] histogram) {
        int occupied = 0;
        for (final int count : histogram) if (count > 0) occupied++;
        return occupied;
    }

    private static Polarity inferPolarity(int[] pixels, int width, int height, int threshold) {
        // The median perimeter brightness estimates the glass background.
        int[] edge = new int[256];
        int samples = 0;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (x != 0 && y != 0 && x != width-1 && y != height-1) continue;
                edge[pixels[y*width+x]]++;
                samples++;
            }
        }
        return percentile(edge, samples, 0.5) <= threshold
                ? Polarity.BRIGHT_FOREGROUND : Polarity.DARK_FOREGROUND;
    }

    static int percentile(int[] counts, int total, double fraction) {
        int rank = Math.max(1, (int) Math.ceil(total * fraction));
        int seen = 0;
        for (int value = 0; value < counts.length; value++) {
            seen += counts[value];
            if (seen >= rank) return value;
        }
        return 0;
    }

    static int otsuThreshold(final int[] histogram) {
        long total = 0;
        double totalMoment = 0;
        for (int value = 0; value < histogram.length; value++) {
            total += histogram[value];
            totalMoment += (double) value * histogram[value];
        }
        long lowerCount = 0;
        double lowerMoment = 0;
        double bestVariance = -1;
        int threshold = 0;
        for (int value = 0; value < histogram.length - 1; value++) {
            lowerCount += histogram[value];
            lowerMoment += (double) value * histogram[value];
            final long upperCount = total - lowerCount;
            if (lowerCount == 0 || upperCount == 0) continue;
            final double lowerMean = lowerMoment / lowerCount;
            final double upperMean = (totalMoment - lowerMoment) / upperCount;
            final double difference = lowerMean - upperMean;
            final double variance = (double) lowerCount * upperCount
                    * difference * difference;
            if (variance > bestVariance) {
                bestVariance = variance;
                threshold = value;
            }
        }
        return threshold;
    }

    static void checkCancelled(final BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) throw new CancellationException();
    }
}
