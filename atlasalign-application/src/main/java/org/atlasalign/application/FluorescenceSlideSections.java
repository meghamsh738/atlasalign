package org.atlasalign.application;

import org.atlasalign.core.Point2D;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Finds whole fluorescent sections from their broad tissue cores, including dim outer tissue. */
final class FluorescenceSlideSections {
    private static final double MAX_FRAGMENT_AREA_FRACTION = 0.20;
    private static final double MINIMUM_VERTICAL_OVERLAP_FRACTION = 0.60;

    private FluorescenceSlideSections() {}

    static SlideSectionSuggester.Result suggest(
            int[] pixels,
            int w,
            int h,
            int sw,
            int sh,
            long minimumArea,
            BooleanSupplier cancelled) {
        int[] smoothed = boxMean(pixels, w, h, cancelled);
        int[] histogram = new int[256];
        for (int value : smoothed) histogram[value]++;
        int background = SlideSectionSuggester.percentile(histogram, smoothed.length, 0.15);
        int otsu = SlideSectionSuggester.otsuThreshold(histogram);
        // Include dim contiguous tissue between strongly stained structures.
        int threshold = background + (int) Math.floor(Math.max(0, otsu - background) * 0.23);
        threshold = excludeScannerBackground(histogram, threshold, otsu);
        int[] distance = new int[pixels.length];
        int[] distanceCounts = new int[Math.min(w, h) + 1];
        int tissuePixels =
                distanceToBackground(
                        smoothed, w, h, threshold, distance, distanceCounts, cancelled);
        int radius = SlideSectionSuggester.percentile(distanceCounts, tissuePixels, 0.96);
        int coreDepth = (int) Math.floor(radius * 0.25);
        int minCoreArea = Math.max(1, (int) Math.round(radius * radius * 0.16));

        // An eroded component supplies a seed. Simultaneously grow all seeds through
        // the original foreground to recover the rim without fusing adjacent sections.
        int[] labels = new int[pixels.length];
        int[] queue = new int[pixels.length];
        int count = 0;
        for (int i = 0; i < labels.length; i++) {
            if ((i & 0x3fff) == 0) SlideSectionSuggester.checkCancelled(cancelled);
            if (distance[i] <= coreDepth || labels[i] != 0) continue;
            labels[i] = -1;
            queue[0] = i;
            int tail = grow(queue, 1, labels, distance, coreDepth, w, h, cancelled);
            if (tail >= minCoreArea) {
                count++;
                for (int j = 0; j < tail; j++) labels[queue[j]] = count;
            }
        }
        int tail = 0;
        for (int i = 0; i < labels.length; i++) {
            if (labels[i] > 0) queue[tail++] = i;
            else labels[i] = 0;
        }
        grow(queue, tail, labels, distance, 0, w, h, cancelled);

        int[] xMin = new int[count + 1], xMax = new int[count + 1];
        int[] yMin = new int[count + 1], yMax = new int[count + 1], area = new int[count + 1];
        Arrays.fill(xMin, w);
        Arrays.fill(yMin, h);
        for (int i = 0; i < labels.length; i++) {
            if ((i & 0x3fff) == 0) SlideSectionSuggester.checkCancelled(cancelled);
            int id = labels[i];
            if (id == 0) continue;
            int x = i % w, y = i / w;
            xMin[id] = Math.min(xMin[id], x);
            xMax[id] = Math.max(xMax[id], x);
            yMin[id] = Math.min(yMin[id], y);
            yMax[id] = Math.max(yMax[id], y);
            area[id]++;
        }
        List<SlideSectionSuggester.Suggestion> proposals = new ArrayList<>();
        double sx = (double) sw / w, sy = (double) sh / h;
        for (int id = 1; id <= count; id++) {
            double sourceArea = area[id] * sx * sy;
            if (sourceArea < minimumArea) continue;
            int pad =
                    (int)
                            Math.round(
                                    .04
                                            * Math.max(
                                                    xMax[id] - xMin[id] + 1,
                                                    yMax[id] - yMin[id] + 1));
            double l = sx * Math.max(0, xMin[id] - pad);
            double r = Math.min(sw,
                    sx * Math.min(w, xMax[id] + 1 + pad));
            double t = sy * Math.max(0, yMin[id] - pad);
            double b = Math.min(sh,
                    sy * Math.min(h, yMax[id] + 1 + pad));
            if (r - l < 2 || b - t < 2) continue;
            proposals.add(
                    new SlideSectionSuggester.Suggestion(
                            List.of(
                                    new Point2D(l, t),
                                    new Point2D(r, t),
                                    new Point2D(r, b),
                                    new Point2D(l, b)),
                            area[id],
                            sourceArea));
        }
        return new SlideSectionSuggester.Result(
                threshold,
                SlideSectionSuggester.Polarity.BRIGHT_FOREGROUND,
                w,
                h,
                sw,
                sh,
                SlideSectionSuggester.readingOrder(
                        mergeAlignedFragments(proposals)),
                proposals.isEmpty()
                        ? "No bright tissue sections met the minimum area."
                        : "Bright tissue sections. Review and accept each section explicitly.");
    }

    // A scanner may leave black pixels outside the acquired tiles and a second,
    // nonzero background inside them. A cutoff within that peak joins sections
    // through the empty tile between them. Move just past its upper shoulder.
    private static int excludeScannerBackground(int[] histogram, int cutoff, int otsu) {
        if (cutoff < 1 || histogram[0] == 0) return cutoff;
        int peak = 1;
        for (int i = 2; i <= cutoff; i++) {
            if (histogram[i] > histogram[peak]) peak = i;
        }
        if (histogram[peak] == 0 || histogram[0] < histogram[peak] / 4) return cutoff;
        int upper = cutoff;
        while (upper < otsu / 2 && histogram[upper] > histogram[peak] * 0.10) {
            upper++;
        }
        return upper;
    }

    /**
     * Groups a small, vertically overlapping fragment with a larger proposal
     * when its full horizontal span lies inside the larger crop. The merged
     * crop uses the union of both bounds so no source tissue is clipped.
     */
    private static List<SlideSectionSuggester.Suggestion> mergeAlignedFragments(
            final List<SlideSectionSuggester.Suggestion> proposals) {
        if (proposals.size() < 2) return List.copyOf(proposals);
        final List<SlideSectionSuggester.Suggestion> largestFirst =
                new ArrayList<>(proposals);
        largestFirst.sort((left, right) -> Double.compare(
                right.approximateSourceArea(), left.approximateSourceArea()));
        final List<SlideSectionSuggester.Suggestion> merged =
                new ArrayList<>();
        for (final SlideSectionSuggester.Suggestion proposal : largestFirst) {
            int match = -1;
            for (int index = 0; index < merged.size(); index++) {
                final SlideSectionSuggester.Suggestion section = merged.get(index);
                if (isAlignedFragment(section, proposal)) {
                    merged.set(index, union(section, proposal));
                    match = index;
                    break;
                }
            }
            if (match < 0) merged.add(proposal);
        }
        return List.copyOf(merged);
    }

    private static boolean isAlignedFragment(
            final SlideSectionSuggester.Suggestion section,
            final SlideSectionSuggester.Suggestion fragment) {
        if (fragment.approximateSourceArea()
                > section.approximateSourceArea() * MAX_FRAGMENT_AREA_FRACTION) {
            return false;
        }
        final List<Point2D> sectionBounds = section.sourceBounds();
        final List<Point2D> fragmentBounds = fragment.sourceBounds();
        final double fragmentHeight = fragmentBounds.get(2).y()
                - fragmentBounds.get(0).y();
        if (fragmentBounds.get(0).x() < sectionBounds.get(0).x()
                || fragmentBounds.get(2).x() > sectionBounds.get(2).x()
                || fragmentHeight <= 0) {
            return false;
        }
        final double verticalOverlap = Math.max(0,
                Math.min(sectionBounds.get(2).y(), fragmentBounds.get(2).y())
                        - Math.max(sectionBounds.get(0).y(), fragmentBounds.get(0).y()));
        return verticalOverlap >= fragmentHeight
                * MINIMUM_VERTICAL_OVERLAP_FRACTION;
    }

    private static SlideSectionSuggester.Suggestion union(
            final SlideSectionSuggester.Suggestion first,
            final SlideSectionSuggester.Suggestion second) {
        final List<Point2D> firstBounds = first.sourceBounds();
        final List<Point2D> secondBounds = second.sourceBounds();
        final double left = Math.min(firstBounds.get(0).x(),
                secondBounds.get(0).x());
        final double top = Math.min(firstBounds.get(0).y(),
                secondBounds.get(0).y());
        final double right = Math.max(firstBounds.get(2).x(),
                secondBounds.get(2).x());
        final double bottom = Math.max(firstBounds.get(2).y(),
                secondBounds.get(2).y());
        return new SlideSectionSuggester.Suggestion(List.of(
                new Point2D(left, top), new Point2D(right, top),
                new Point2D(right, bottom), new Point2D(left, bottom)),
                Math.addExact(first.previewComponentPixels(),
                        second.previewComponentPixels()),
                first.approximateSourceArea() + second.approximateSourceArea());
    }

    private static int grow(
            int[] queue,
            int tail,
            int[] labels,
            int[] distance,
            int depth,
            int w,
            int h,
            BooleanSupplier cancelled) {
        for (int head = 0; head < tail; head++) {
            if ((head & 0x3fff) == 0) SlideSectionSuggester.checkCancelled(cancelled);
            int at = queue[head], x = at % w, y = at / w;
            for (int yy = Math.max(0, y - 1); yy <= Math.min(h - 1, y + 1); yy++) {
                for (int xx = Math.max(0, x - 1); xx <= Math.min(w - 1, x + 1); xx++) {
                    int n = yy * w + xx;
                    if (labels[n] == 0 && distance[n] > depth) {
                        labels[n] = labels[at];
                        queue[tail++] = n;
                    }
                }
            }
        }
        return tail;
    }

    private static int[] boxMean(int[] pixels, int w, int h, BooleanSupplier cancelled) {
        int[] integral = new int[(w + 1) * (h + 1)];
        for (int y = 0; y < h; y++) {
            SlideSectionSuggester.checkCancelled(cancelled);
            int sum = 0;
            for (int x = 0; x < w; x++) {
                sum += pixels[y * w + x];
                integral[(y + 1) * (w + 1) + x + 1] = integral[y * (w + 1) + x + 1] + sum;
            }
        }
        int[] mean = new int[pixels.length];
        for (int y = 0; y < h; y++) {
            SlideSectionSuggester.checkCancelled(cancelled);
            int top = Math.max(0, y - 2), bottom = Math.min(h, y + 3);
            for (int x = 0; x < w; x++) {
                int left = Math.max(0, x - 2), right = Math.min(w, x + 3);
                int sum =
                        integral[bottom * (w + 1) + right]
                                - integral[bottom * (w + 1) + left]
                                - integral[top * (w + 1) + right]
                                + integral[top * (w + 1) + left];
                mean[y * w + x] = sum / ((bottom - top) * (right - left));
            }
        }
        return mean;
    }

    // Eight-neighbor distance to the nearest background pixel or outside the field.
    private static int distanceToBackground(
            int[] gray,
            int w,
            int h,
            int threshold,
            int[] d,
            int[] histogram,
            BooleanSupplier cancelled) {
        for (int y = 0; y < h; y++) {
            SlideSectionSuggester.checkCancelled(cancelled);
            for (int x = 0; x < w; x++) {
                int p = y * w + x;
                if (gray[p] <= threshold) continue;
                d[p] =
                        y == 0 || x == 0 || x == w - 1
                                ? 1
                                : 1
                                        + Math.min(
                                                Math.min(d[p - 1], d[p - w - 1]),
                                                Math.min(d[p - w], d[p - w + 1]));
            }
        }
        int foreground = 0;
        for (int y = h - 1; y >= 0; y--) {
            SlideSectionSuggester.checkCancelled(cancelled);
            for (int x = w - 1; x >= 0; x--) {
                int p = y * w + x;
                if (d[p] == 0) continue;
                d[p] =
                        y == h - 1 || x == 0 || x == w - 1
                                ? 1
                                : Math.min(
                                        d[p],
                                        1
                                                + Math.min(
                                                        Math.min(d[p + 1], d[p + w + 1]),
                                                        Math.min(d[p + w], d[p + w - 1])));
                histogram[d[p]]++;
                foreground++;
            }
        }
        return foreground;
    }
}
