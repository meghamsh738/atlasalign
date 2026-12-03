package org.atlasalign.plugin.analysis.cci;

import java.awt.image.BufferedImage;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.analysis.cci.CciGeometry;
import org.atlasalign.application.analysis.cci.CciGeometry.Midline;
import org.atlasalign.application.analysis.cci.CciGeometry.MirroredShape;
import org.atlasalign.application.analysis.cci.CciGeometry.Point;
import org.atlasalign.application.analysis.cci.CciGeometry.Polygon;
import org.atlasalign.application.analysis.cci.CciGeometry.Shape;
import org.atlasalign.core.CalibrationMetadata;

/**
 * Conservative, editable foreground proposals for CCI section tracing.
 *
 * <p>This utility proposes visible tissue from the display preview. It does
 * not identify lesions, cavities, tears, anatomical cortex, or accepted
 * reference geometry. Full-section proposals require the reviewer to state
 * which displayed half is injured. A single-hemisphere proposal contains only
 * the visible-tissue mask.</p>
 */
public final class CciInjuryTraceSuggester {

    private static final int MIN_THRESHOLD = 5;
    private static final double MIN_FOREGROUND_FRACTION = 0.015;
    private static final double MAX_FOREGROUND_FRACTION = 0.88;
    private static final double MIN_INCLUDED_COMPONENT_FRACTION = 0.025;

    private CciInjuryTraceSuggester() {
    }

    public enum Coverage {
        BOTH_HEMISPHERES_VISIBLE("Both hemispheres visible"),
        SINGLE_HEMISPHERE("One hemisphere only");

        private final String label;

        Coverage(String label) {
            this.label = label;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    /** Displayed image side, kept distinct from anatomical laterality. */
    public enum ImageSide {
        LEFT("Image left"),
        RIGHT("Image right");

        private final String label;

        ImageSide(String label) {
            this.label = label;
        }

        public ImageSide opposite() {
            return this == LEFT ? RIGHT : LEFT;
        }

        @Override
        public String toString() {
            return label;
        }
    }

    public record Suggestion(Coverage coverage, Shape referenceSource,
            MirroredShape mirroredReference, Shape observed,
            Midline proposedMidline, int foregroundPixels,
            int includedComponents, List<String> notices) {
        public Suggestion {
            Objects.requireNonNull(coverage, "coverage");
            Objects.requireNonNull(observed, "observed");
            notices = List.copyOf(Objects.requireNonNull(notices, "notices"));
            if (foregroundPixels <= 0 || includedComponents <= 0) {
                throw new IllegalArgumentException(
                        "A tissue proposal needs foreground pixels");
            }
            if (coverage == Coverage.BOTH_HEMISPHERES_VISIBLE
                    && (referenceSource == null || mirroredReference == null
                            || proposedMidline == null)) {
                throw new IllegalArgumentException(
                        "A full-section proposal needs a reference and midline");
            }
            if (coverage == Coverage.SINGLE_HEMISPHERE
                    && (referenceSource != null || mirroredReference != null
                            || proposedMidline != null)) {
                throw new IllegalArgumentException(
                        "A single-hemisphere proposal cannot invent a reference or midline");
            }
        }
    }

    /** Builds a source-coordinate proposal from the bounded, independent preview. */
    public static Suggestion suggest(BufferedImage preview,
            int sourceWidth, int sourceHeight, Coverage coverage,
            ImageSide injuredImageSide, Midline existingMidline,
            CalibrationMetadata calibration, BooleanSupplier cancelled) {
        Objects.requireNonNull(preview, "preview");
        Objects.requireNonNull(coverage, "coverage");
        Objects.requireNonNull(calibration, "calibration");
        Objects.requireNonNull(cancelled, "cancelled");
        if (sourceWidth <= 0 || sourceHeight <= 0) {
            throw new IllegalArgumentException(
                    "Source dimensions must be positive");
        }
        if (coverage == Coverage.BOTH_HEMISPHERES_VISIBLE
                && injuredImageSide == null) {
            throw new IllegalArgumentException(
                    "Choose which displayed image side is injured before suggesting a bilateral trace");
        }

        final int width = preview.getWidth();
        final int height = preview.getHeight();
        final int pixels = Math.multiplyExact(width, height);
        if (pixels < 64) {
            throw new IllegalArgumentException(
                    "The display preview is too small for a tissue proposal");
        }
        checkCancelled(cancelled);

        final byte[] luminance = luminance(preview, cancelled);
        final int background = borderMedian(luminance, width, height,
                cancelled);
        final int threshold = Math.max(MIN_THRESHOLD,
                otsuDeviationThreshold(luminance, background, cancelled));
        final boolean[] thresholded = new boolean[pixels];
        int foreground = 0;
        for (int y = 0; y < height; y++) {
            checkCancelled(cancelled);
            final int row = y * width;
            for (int x = 0; x < width; x++) {
                if (Math.abs((luminance[row + x] & 255) - background)
                        > threshold) {
                    thresholded[row + x] = true;
                    foreground++;
                }
            }
        }
        final double rawForegroundFraction = foreground / (double) pixels;
        if (foreground < 16
                || rawForegroundFraction < MIN_FOREGROUND_FRACTION
                || rawForegroundFraction > MAX_FOREGROUND_FRACTION) {
            throw new IllegalArgumentException(
                    "No clear tissue foreground was found in the preview. Adjust the image channel/display or draw the outline manually.");
        }

        final List<Component> components = components(thresholded, width,
                height, cancelled);
        if (components.isEmpty()) {
            throw new IllegalArgumentException(
                    "No connected tissue foreground was found in the preview");
        }
        components.sort((left, right) -> Integer.compare(right.area(),
                left.area()));
        final int largestArea = components.get(0).area();
        final int componentCutoff = Math.max(16,
                (int) Math.ceil(largestArea * MIN_INCLUDED_COMPONENT_FRACTION));
        final List<Component> included = components.stream()
                .filter(component -> component.area() >= componentCutoff)
                .toList();
        final boolean[] tissueMask = new boolean[pixels];
        int includedPixels = 0;
        boolean touchesEdge = false;
        for (Component component : included) {
            for (int index : component.indices()) {
                tissueMask[index] = true;
                includedPixels++;
                final int x = index % width;
                final int y = index / width;
                touchesEdge |= x == 0 || y == 0 || x == width - 1
                        || y == height - 1;
            }
        }
        final double tissueFraction = includedPixels / (double) pixels;
        if (tissueFraction < MIN_FOREGROUND_FRACTION
                || tissueFraction > MAX_FOREGROUND_FRACTION) {
            throw new IllegalArgumentException(
                    "The largest tissue region is too small or too broad to propose safely");
        }

        final List<String> notices = new ArrayList<>();
        if (included.size() > 1 || included.size() < components.size()) {
            notices.add("Disconnected foreground was left for manual review; larger separate components are shown as tissue candidates, and smaller components are not classified as artifacts.");
        }
        if (touchesEdge) {
            notices.add("The proposed foreground touches the preview edge; some tissue may be cropped.");
        }
        notices.add("Background gaps are not labeled as cavities or tears. Review and mark those separately.");

        if (coverage == Coverage.SINGLE_HEMISPHERE) {
            notices.add("Only the visible surviving-tissue outline is proposed. No contralateral reference or midline was inferred.");
            return new Suggestion(coverage, null, null,
                    shapeFromMask(tissueMask, width, height, sourceWidth,
                            sourceHeight, cancelled), null, includedPixels,
                    included.size(), notices);
        }

        final Line line = existingMidline == null
                ? estimateMidline(tissueMask, width, height, sourceWidth,
                        sourceHeight)
                : sourceLineToPreview(existingMidline, width, height,
                        sourceWidth, sourceHeight);
        final Midline midline = existingMidline == null
                ? line.toSourceMidline(width, height, sourceWidth,
                        sourceHeight)
                : existingMidline;
        final boolean[] referenceMask = new boolean[pixels];
        final boolean[] observedMask = new boolean[pixels];
        int leftCount = 0;
        int rightCount = 0;
        for (int y = 0; y < height; y++) {
            checkCancelled(cancelled);
            for (int x = 0; x < width; x++) {
                final int index = y * width + x;
                if (!tissueMask[index]) {
                    continue;
                }
                final boolean imageLeft = line.isImageLeft(x, y);
                if (imageLeft) {
                    leftCount++;
                } else {
                    rightCount++;
                }
                final boolean injured = injuredImageSide == ImageSide.LEFT
                        ? imageLeft : !imageLeft;
                if (injured) {
                    observedMask[index] = true;
                } else {
                    referenceMask[index] = true;
                }
            }
        }
        if (leftCount < includedPixels * 0.12
                || rightCount < includedPixels * 0.12) {
            throw new IllegalArgumentException(
                    "Two substantial tissue halves were not detected. Choose one-hemisphere mode or mark the midline manually.");
        }

        final Shape reference = shapeFromMask(referenceMask, width, height,
                sourceWidth, sourceHeight, cancelled);
        final Shape observed = shapeFromMask(observedMask, width, height,
                sourceWidth, sourceHeight, cancelled);
        if (reference.isEmpty() || observed.isEmpty()) {
            throw new IllegalArgumentException(
                    "The proposed midline did not separate tissue on both sides");
        }
        final MirroredShape mirror = CciGeometry.mirror(reference, midline,
                calibration);
        if (existingMidline == null) {
            notices.add("The two-point midline is estimated from the tissue width and must be checked before use.");
        } else {
            notices.add("The saved two-point midline was reused; confirm that it still matches this image.");
        }
        notices.add("The contralateral outline is a reflection proposal, not a validated anatomical match.");
        return new Suggestion(coverage, reference, mirror, observed,
                midline, includedPixels, included.size(), notices);
    }

    private static byte[] luminance(BufferedImage image,
            BooleanSupplier cancelled) {
        final int width = image.getWidth();
        final int height = image.getHeight();
        final byte[] values = new byte[Math.multiplyExact(width, height)];
        for (int y = 0; y < height; y++) {
            checkCancelled(cancelled);
            for (int x = 0; x < width; x++) {
                final int rgb = image.getRGB(x, y);
                final int red = (rgb >>> 16) & 255;
                final int green = (rgb >>> 8) & 255;
                final int blue = rgb & 255;
                values[y * width + x] = (byte) ((299 * red + 587 * green
                        + 114 * blue + 500) / 1000);
            }
        }
        return values;
    }

    private static int borderMedian(byte[] values, int width, int height,
            BooleanSupplier cancelled) {
        final int bandX = Math.max(1, Math.min(width / 4,
                (int) Math.ceil(width * 0.04)));
        final int bandY = Math.max(1, Math.min(height / 4,
                (int) Math.ceil(height * 0.04)));
        final int[] histogram = new int[256];
        long count = 0;
        for (int y = 0; y < height; y++) {
            checkCancelled(cancelled);
            for (int x = 0; x < width; x++) {
                if (x < bandX || x >= width - bandX || y < bandY
                        || y >= height - bandY) {
                    histogram[values[y * width + x] & 255]++;
                    count++;
                }
            }
        }
        final long target = (count - 1) / 2;
        long cumulative = 0;
        for (int value = 0; value < histogram.length; value++) {
            cumulative += histogram[value];
            if (cumulative > target) {
                return value;
            }
        }
        return 0;
    }

    private static int otsuDeviationThreshold(byte[] values, int background,
            BooleanSupplier cancelled) {
        final long[] histogram = new long[256];
        long total = 0;
        long sum = 0;
        for (int index = 0; index < values.length; index++) {
            if ((index & 0x3fff) == 0) {
                checkCancelled(cancelled);
            }
            final int difference = Math.abs((values[index] & 255)
                    - background);
            histogram[difference]++;
            total++;
            sum += difference;
        }
        long backgroundWeight = 0;
        long backgroundSum = 0;
        double bestVariance = -1;
        int bestThreshold = 0;
        for (int threshold = 0; threshold < histogram.length; threshold++) {
            backgroundWeight += histogram[threshold];
            backgroundSum += (long) threshold * histogram[threshold];
            if (backgroundWeight == 0) {
                continue;
            }
            final long foregroundWeight = total - backgroundWeight;
            if (foregroundWeight == 0) {
                break;
            }
            final double backgroundMean = backgroundSum
                    / (double) backgroundWeight;
            final double foregroundMean = (sum - backgroundSum)
                    / (double) foregroundWeight;
            final double difference = backgroundMean - foregroundMean;
            final double variance = backgroundWeight
                    * (double) foregroundWeight * difference * difference;
            if (variance > bestVariance) {
                bestVariance = variance;
                bestThreshold = threshold;
            }
        }
        return bestThreshold;
    }

    private static List<Component> components(boolean[] mask, int width,
            int height, BooleanSupplier cancelled) {
        final boolean[] visited = new boolean[mask.length];
        final int[] queue = new int[mask.length];
        final List<Component> components = new ArrayList<>();
        for (int start = 0; start < mask.length; start++) {
            if ((start & 0x3fff) == 0) {
                checkCancelled(cancelled);
            }
            if (!mask[start] || visited[start]) {
                continue;
            }
            int head = 0;
            int tail = 0;
            queue[tail++] = start;
            visited[start] = true;
            while (head < tail) {
                if ((head & 0x3fff) == 0) {
                    checkCancelled(cancelled);
                }
                final int index = queue[head++];
                final int x = index % width;
                final int y = index / width;
                for (int dy = -1; dy <= 1; dy++) {
                    final int ny = y + dy;
                    if (ny < 0 || ny >= height) {
                        continue;
                    }
                    for (int dx = -1; dx <= 1; dx++) {
                        if (dx == 0 && dy == 0) {
                            continue;
                        }
                        final int nx = x + dx;
                        if (nx < 0 || nx >= width) {
                            continue;
                        }
                        final int neighbor = ny * width + nx;
                        if (mask[neighbor] && !visited[neighbor]) {
                            visited[neighbor] = true;
                            queue[tail++] = neighbor;
                        }
                    }
                }
            }
            components.add(new Component(java.util.Arrays.copyOf(queue,
                    tail)));
        }
        return components;
    }

    private static Line estimateMidline(boolean[] mask, int width, int height,
            int sourceWidth, int sourceHeight) {
        int top = height;
        int bottom = -1;
        int[] left = new int[height];
        int[] right = new int[height];
        int[] counts = new int[height];
        java.util.Arrays.fill(left, width);
        java.util.Arrays.fill(right, -1);
        for (int index = 0; index < mask.length; index++) {
            if (!mask[index]) {
                continue;
            }
            final int x = index % width;
            final int y = index / width;
            left[y] = Math.min(left[y], x);
            right[y] = Math.max(right[y], x);
            counts[y]++;
            top = Math.min(top, y);
            bottom = Math.max(bottom, y);
        }
        if (bottom - top < Math.max(12, height / 10)) {
            throw new IllegalArgumentException(
                    "The tissue is too short to estimate a two-point midline");
        }
        final List<Integer> rowWidths = new ArrayList<>();
        for (int y = top; y <= bottom; y++) {
            if (right[y] >= left[y] && counts[y] >= 3) {
                rowWidths.add(right[y] - left[y] + 1);
            }
        }
        if (rowWidths.isEmpty()) {
            throw new IllegalArgumentException(
                    "The tissue width could not be measured for a midline proposal");
        }
        rowWidths.sort(Integer::compareTo);
        final double medianWidth = rowWidths.get(rowWidths.size() / 2);
        final int fitTop = top + (int) Math.round((bottom - top) * 0.12);
        final int fitBottom = bottom - (int) Math.round((bottom - top) * 0.12);
        final List<double[]> centers = new ArrayList<>();
        for (int y = fitTop; y <= fitBottom; y++) {
            if (right[y] >= left[y]
                    && right[y] - left[y] + 1 >= medianWidth * 0.35) {
                centers.add(new double[] {y, (left[y] + right[y]) / 2.0});
            }
        }
        if (centers.size() < 8) {
            throw new IllegalArgumentException(
                    "A stable midline could not be estimated. Mark it manually or use one-hemisphere mode.");
        }
        double[] fit = fitLine(centers);
        final List<double[]> inliers = new ArrayList<>();
        final double[] residuals = new double[centers.size()];
        for (int index = 0; index < centers.size(); index++) {
            final double[] center = centers.get(index);
            residuals[index] = Math.abs(center[1] - (fit[0] + fit[1]
                    * center[0]));
        }
        final double medianResidual = median(residuals);
        final double inlierLimit = Math.max(2.0,
                Math.max(width * 0.015, medianResidual * 3.0));
        for (int index = 0; index < centers.size(); index++) {
            if (residuals[index] <= inlierLimit) {
                inliers.add(centers.get(index));
            }
        }
        if (inliers.size() >= 8) {
            fit = fitLine(inliers);
        }
        final double xTop = fit[0] + fit[1] * top;
        final double xBottom = fit[0] + fit[1] * bottom;
        if (xTop < width * 0.08 || xTop > width * 0.92
                || xBottom < width * 0.08 || xBottom > width * 0.92) {
            throw new IllegalArgumentException(
                    "The estimated midline falls near an image edge; confirm section coverage or mark the line manually");
        }
        final Line line = new Line(xTop, top, xBottom, bottom);
        if (!hasVisibleMidlineGap(mask, width, fitTop, fitBottom, line)) {
            throw new IllegalArgumentException(
                    "A visible central split was not clear enough to estimate a bilateral midline. Mark the line manually or use one-hemisphere mode.");
        }
        return line;
    }

    private static boolean hasVisibleMidlineGap(boolean[] mask, int width,
            int firstRow, int lastRow, Line line) {
        int rowsWithGap = 0;
        int longestGapRun = 0;
        int currentGapRun = 0;
        final int rowCount = lastRow - firstRow + 1;
        for (int y = firstRow; y <= lastRow; y++) {
            final double fraction = (y - line.firstY())
                    / (line.secondY() - line.firstY());
            final double centerX = line.firstX() + fraction
                    * (line.secondX() - line.firstX());
            final int centerPixel = (int) Math.round(centerX);
            final boolean gap = centerPixel >= 0 && centerPixel < width
                    && !mask[y * width + centerPixel];
            if (gap) {
                rowsWithGap++;
                currentGapRun++;
                longestGapRun = Math.max(longestGapRun, currentGapRun);
            } else {
                currentGapRun = 0;
            }
        }
        final int minimumGapRows = Math.max(5,
                (int) Math.ceil(rowCount * 0.12));
        final int minimumRun = Math.max(5,
                (int) Math.ceil(rowCount * 0.08));
        return rowsWithGap >= minimumGapRows
                && longestGapRun >= minimumRun;
    }

    private static double[] fitLine(List<double[]> points) {
        double meanY = 0;
        double meanX = 0;
        for (double[] point : points) {
            meanY += point[0];
            meanX += point[1];
        }
        meanY /= points.size();
        meanX /= points.size();
        double numerator = 0;
        double denominator = 0;
        for (double[] point : points) {
            final double dy = point[0] - meanY;
            numerator += dy * (point[1] - meanX);
            denominator += dy * dy;
        }
        final double slope = denominator <= 1e-12 ? 0
                : numerator / denominator;
        return new double[] {meanX - slope * meanY, slope};
    }

    private static double median(double[] values) {
        final double[] sorted = values.clone();
        java.util.Arrays.sort(sorted);
        return sorted[sorted.length / 2];
    }

    private static Line sourceLineToPreview(Midline sourceLine, int width,
            int height, int sourceWidth, int sourceHeight) {
        final double scaleX = width / (double) sourceWidth;
        final double scaleY = height / (double) sourceHeight;
        final double firstX = (sourceLine.first().x() + 0.5) * scaleX - 0.5;
        final double firstY = (sourceLine.first().y() + 0.5) * scaleY - 0.5;
        final double secondX = (sourceLine.second().x() + 0.5) * scaleX - 0.5;
        final double secondY = (sourceLine.second().y() + 0.5) * scaleY - 0.5;
        if (Math.abs(secondY - firstY) < height * 0.08) {
            throw new IllegalArgumentException(
                    "The saved midline is too horizontal to divide a coronal section");
        }
        return secondY >= firstY ? new Line(firstX, firstY, secondX, secondY)
                : new Line(secondX, secondY, firstX, firstY);
    }

    private static Shape shapeFromMask(boolean[] mask, int width, int height,
            int sourceWidth, int sourceHeight, BooleanSupplier cancelled) {
        final Map<GridPoint, List<Edge>> outgoing = new HashMap<>();
        final List<Edge> edges = new ArrayList<>();
        for (int y = 0; y < height; y++) {
            checkCancelled(cancelled);
            final int row = y * width;
            for (int x = 0; x < width; x++) {
                if (!mask[row + x]) {
                    continue;
                }
                if (y == 0 || !mask[row - width + x]) {
                    addEdge(edges, outgoing, new GridPoint(2 * x - 1,
                            2 * y - 1), new GridPoint(2 * x + 1,
                                    2 * y - 1));
                }
                if (x == width - 1 || !mask[row + x + 1]) {
                    addEdge(edges, outgoing, new GridPoint(2 * x + 1,
                            2 * y - 1), new GridPoint(2 * x + 1,
                                    2 * y + 1));
                }
                if (y == height - 1 || !mask[row + width + x]) {
                    addEdge(edges, outgoing, new GridPoint(2 * x + 1,
                            2 * y + 1), new GridPoint(2 * x - 1,
                                    2 * y + 1));
                }
                if (x == 0 || !mask[row + x - 1]) {
                    addEdge(edges, outgoing, new GridPoint(2 * x - 1,
                            2 * y + 1), new GridPoint(2 * x - 1,
                                    2 * y - 1));
                }
            }
        }
        final double scaleX = width / (double) sourceWidth;
        final double scaleY = height / (double) sourceHeight;
        final List<Polygon> additions = new ArrayList<>();
        final List<Polygon> exclusions = new ArrayList<>();
        int polygonIndex = 0;
        for (Edge start : edges) {
            if (start.used()) {
                continue;
            }
            final List<GridPoint> loop = traceLoop(start, outgoing,
                    edges.size());
            if (loop.size() < 4) {
                continue;
            }
            final List<GridPoint> simplified = simplifyCollinear(loop);
            if (simplified.size() < 4) {
                continue;
            }
            final double area = signedArea(simplified);
            if (Math.abs(area) < 0.5) {
                continue;
            }
            final List<Point> vertices = simplified.stream()
                    .map(point -> new Point(
                            sourceCoordinate(point.x() / 2.0, scaleX),
                            sourceCoordinate(point.y() / 2.0, scaleY)))
                    .toList();
            final Polygon polygon = new Polygon("proposal-"
                    + (area > 0 ? "tissue-" : "gap-") + polygonIndex++,
                    vertices);
            (area > 0 ? additions : exclusions).add(polygon);
        }
        if (additions.isEmpty()) {
            throw new IllegalArgumentException(
                    "A closed tissue outline could not be created from the foreground mask");
        }
        return new Shape(additions, exclusions);
    }

    private static double sourceCoordinate(double previewEdge,
            double previewScale) {
        return (previewEdge + 0.5) / previewScale - 0.5;
    }

    private static void addEdge(List<Edge> edges,
            Map<GridPoint, List<Edge>> outgoing, GridPoint start,
            GridPoint end) {
        final Edge edge = new Edge(start, end);
        edges.add(edge);
        outgoing.computeIfAbsent(start, ignored -> new ArrayList<>())
                .add(edge);
    }

    private static List<GridPoint> traceLoop(Edge start,
            Map<GridPoint, List<Edge>> outgoing, int maximumEdges) {
        final List<GridPoint> points = new ArrayList<>();
        Edge current = start;
        points.add(start.start());
        for (int step = 0; step <= maximumEdges; step++) {
            current.markUsed();
            points.add(current.end());
            if (current.end().equals(start.start())) {
                return points.subList(0, points.size() - 1);
            }
            final List<Edge> next = outgoing.getOrDefault(current.end(),
                    List.of());
            current = chooseNext(current, next);
            if (current == null) {
                return List.of();
            }
        }
        return List.of();
    }

    private static Edge chooseNext(Edge incoming, List<Edge> candidates) {
        final int direction = incoming.direction();
        Edge best = null;
        int bestRank = Integer.MAX_VALUE;
        for (Edge candidate : candidates) {
            if (candidate.used()) {
                continue;
            }
            final int turn = (candidate.direction() - direction + 4) % 4;
            final int rank = switch (turn) {
                case 1 -> 0; // keep the foreground on the right at a corner
                case 0 -> 1;
                case 3 -> 2;
                default -> 3;
            };
            if (rank < bestRank) {
                best = candidate;
                bestRank = rank;
            }
        }
        return best;
    }

    private static List<GridPoint> simplifyCollinear(List<GridPoint> loop) {
        final List<GridPoint> simplified = new ArrayList<>();
        for (int index = 0; index < loop.size(); index++) {
            final GridPoint previous = loop.get((index + loop.size() - 1)
                    % loop.size());
            final GridPoint current = loop.get(index);
            final GridPoint next = loop.get((index + 1) % loop.size());
            final int ax = current.x() - previous.x();
            final int ay = current.y() - previous.y();
            final int bx = next.x() - current.x();
            final int by = next.y() - current.y();
            if (ax * by - ay * bx != 0) {
                simplified.add(current);
            }
        }
        return simplified;
    }

    private static double signedArea(List<GridPoint> points) {
        double sum = 0;
        for (int index = 0; index < points.size(); index++) {
            final GridPoint first = points.get(index);
            final GridPoint second = points.get((index + 1) % points.size());
            sum += first.x() * (double) second.y()
                    - second.x() * (double) first.y();
        }
        return sum / 8.0;
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (Thread.currentThread().isInterrupted() || cancelled.getAsBoolean()) {
            throw new CancellationException("CCI trace suggestion cancelled");
        }
    }

    private record Component(int[] indices) {
        int area() {
            return indices.length;
        }
    }

    private record GridPoint(int x, int y) {
    }

    private static final class Edge {
        private final GridPoint start;
        private final GridPoint end;
        private boolean used;

        Edge(GridPoint start, GridPoint end) {
            this.start = start;
            this.end = end;
        }

        GridPoint start() { return start; }
        GridPoint end() { return end; }
        boolean used() { return used; }
        void markUsed() { used = true; }

        int direction() {
            final int dx = end.x() - start.x();
            final int dy = end.y() - start.y();
            if (dx > 0) return 0;
            if (dy > 0) return 1;
            if (dx < 0) return 2;
            return 3;
        }
    }

    private record Line(double firstX, double firstY, double secondX,
            double secondY) {
        boolean isImageLeft(double x, double y) {
            final double cross = (x - firstX) * (secondY - firstY)
                    - (y - firstY) * (secondX - firstX);
            return cross < 0;
        }

        Midline toSourceMidline(int previewWidth, int previewHeight,
                int sourceWidth, int sourceHeight) {
            final double scaleX = previewWidth / (double) sourceWidth;
            final double scaleY = previewHeight / (double) sourceHeight;
            return new Midline(new Point(
                    sourceCoordinate(firstX, scaleX),
                    sourceCoordinate(firstY, scaleY)), new Point(
                    sourceCoordinate(secondX, scaleX),
                    sourceCoordinate(secondY, scaleY)));
        }

    }
}
