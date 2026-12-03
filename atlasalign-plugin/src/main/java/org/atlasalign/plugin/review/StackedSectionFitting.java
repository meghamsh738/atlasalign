package org.atlasalign.plugin.review;

import org.atlasalign.application.AlignmentReviewState;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.manual.StackedPieceTransform2D;
import org.atlasalign.application.manual.StackedPieceTransform2D.Band;
import org.atlasalign.application.manual.StackedPieceTransform2D.Column;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.atlasalign.core.Point2D;

import java.awt.geom.Path2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Fit two substantial dorsal/ventral pieces only when both have a corresponding atlas domain. */
public final class StackedSectionFitting {
    private StackedSectionFitting() {}

    public static Optional<StackedPieceTransform2D> suggest(
            AlignmentReviewState state, AtlasCoronalPlane plane, AtlasRegionCatalog catalog) {
        var content = state.content();
        if (content.reviewSectionMode() != ReviewSectionMode.FULL
                || !content.orientation().confirmed()
                || content.reviewedTissueSupport().isEmpty()
                || content.outlineWarp().isPresent()
                || content.localWarp().isPresent()
                || content.hemisphereWarp().isPresent()
                || !content.manualSidePlacement().isIdentity()) return Optional.empty();
        var support = content.reviewedTissueSupport().orElseThrow();
        var polygons =
                support.polygons().stream()
                        .sorted(Comparator.comparingDouble(StackedSectionFitting::area).reversed())
                        .toList();
        if (polygons.size() < 2
                || area(polygons.get(1)) < 0.22 * area(polygons.get(0))
                || polygons.size() > 2 && area(polygons.get(2)) > 0.25 * area(polygons.get(1))) {
            return Optional.empty();
        }
        int width = support.supportMask().width(), height = support.supportMask().height();
        var first = polygonSpans(polygons.get(0), width, height);
        var second = polygonSpans(polygons.get(1), width, height);
        var upper = first.minY < second.minY ? first : second;
        var lower = first == upper ? second : first;
        if (lower.minY - upper.maxY < -0.12 * Math.min(upper.height(), lower.height())
                || Math.min(upper.maxX, lower.maxX) - Math.max(upper.minX, lower.minX)
                        < 0.65 * Math.min(upper.width(), lower.width())
                || Math.min(upper.height(), lower.height()) < 0.14 * height)
            return Optional.empty();

        if (!new org.atlasalign.application.TissueGeometryClassifier()
                .supportsStackedBilateralLevel(support.supportMask())) return Optional.empty();

        // Both labels must be substantial on the selected plane. No AP index or filename drives
        // assignment.
        var cerebellum = catalog.resolveExactAcronym("CB");
        var brainstem = catalog.resolveExactAcronym("BS");
        if (cerebellum.isEmpty() || brainstem.isEmpty()) return Optional.empty();
        var upperIds = new java.util.HashSet<>(cerebellum.orElseThrow().includedRegionIds());
        catalog.resolveExactAcronym("arb").ifPresent(r -> upperIds.addAll(r.includedRegionIds()));
        var lowerIds = brainstem.orElseThrow().includedRegionIds();
        var labels = plane.annotationId();
        byte[] group = new byte[labels.length];
        int labelled = 0;
        int assigned = 0;
        for (int i = 0; i < labels.length; i++) {
            int label = labels[i];
            if (label == 0) continue;
            labelled++;
            if (upperIds.contains(label)) group[i] = 1;
            else if (lowerIds.contains(label)) group[i] = 2;
            if (group[i] != 0) assigned++;
        }
        // Other major atlas structures make an upper/lower assignment ambiguous.
        if (assigned < 0.75 * labelled) return Optional.empty();
        var inv = state.preOutlineAtlasToPreview().inverse();
        byte[] displayed = new byte[width * height];
        var atlasUpper = new Spans(width, height);
        var atlasLower = new Spans(width, height);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int ax = (int) Math.round(inv.m00() * x + inv.m01() * y + inv.m02());
                int ay = (int) Math.round(inv.m10() * x + inv.m11() * y + inv.m12());
                if (ax < 0 || ax >= plane.width() || ay < 0 || ay >= plane.height()) continue;
                byte part = group[ay * plane.width() + ax];
                displayed[y * width + x] = part;
                if (part == 1) atlasUpper.add(x, y);
                if (part == 2) atlasLower.add(x, y);
            }
        }
        if (Math.min(atlasUpper.count, atlasLower.count) < 0.025 * width * height
                || atlasUpper.maxY - atlasLower.minY
                        > 0.45 * Math.min(atlasUpper.height(), atlasLower.height())
                || atlasUpper.minY >= atlasLower.minY
                || atlasUpper.maxY >= atlasLower.maxY) return Optional.empty();
        var bands = new ArrayList<Band>();
        addBands(bands, atlasUpper, upper, new double[] {0, .07, .18, .32, .48, .64, .78, .86});
        addBands(bands, atlasLower, lower, new double[] {.20, .30, .44, .60, .76, .89, .95, 1});
        if (bands.size() < 9) return Optional.empty();
        var firstPass = new StackedPieceTransform2D(width, height, bands);
        var projectedUpper = new Spans(width, height);
        var projectedLower = new Spans(width, height);
        for (int y = 0; y < height; y++) {
            // The first pass is affine in x on each individual row.
            var a = firstPass.apply(new Point2D(0, y));
            var b = firstPass.apply(new Point2D(width - 1, y));
            double scale = (b.x() - a.x()) / (width - 1);
            int yy = (int) Math.round(a.y());
            if (yy < 0 || yy >= height) continue;
            for (int x = 0; x < width; x++) {
                byte part = displayed[y * width + x];
                if (part == 0) continue;
                int xx = (int) Math.round(a.x() + scale * x);
                if (xx < 0 || xx >= width) continue;
                (part == 1 ? projectedUpper : projectedLower).add(xx, yy);
            }
        }
        var columns = columnMatches(projectedUpper, projectedLower, upper, lower, width, height);
        return columns.size() < 5
                ? Optional.empty()
                : Optional.of(new StackedPieceTransform2D(width, height, bands, columns));
    }

    private static void addBands(
            List<Band> result, Spans source, Spans target, double[] fractions) {
        int radius = Math.max(2, Math.min(source.height(), target.height()) / 90);
        for (double f : fractions) {
            double sourceY = source.minY + f * (source.height() - 1),
                    targetY = target.minY + f * (target.height() - 1);
            double stable = Math.max(.07, Math.min(.93, f));
            int sy = source.minY + (int) Math.round(stable * (source.height() - 1));
            int ty = target.minY + (int) Math.round(stable * (target.height() - 1));
            var s = source.row(sy, radius);
            var t = target.row(ty, radius);
            if (s == null || t == null || s.length() < 5 || t.length() < 5) continue;
            if (!result.isEmpty()
                    && (sourceY <= result.get(result.size() - 1).sourceY() + 1
                            || targetY <= result.get(result.size() - 1).targetY() + 1)) continue;
            double scale = Math.max(.55, Math.min(1.75, t.length() / s.length()));
            result.add(
                    new Band(
                            sourceY,
                            s.center(),
                            s.length(),
                            targetY,
                            t.center(),
                            s.length() * scale));
        }
    }

    private static List<Column> columnMatches(
            Spans atlasU, Spans atlasL, Spans tissueU, Spans tissueL, int width, int height) {
        var result = new ArrayList<Column>();
        int radius = Math.max(2, width / 120), step = Math.max(4, width / 70);
        for (int x = 0; x < width; x += step) {
            var au = atlasU.column(x, radius);
            var al = atlasL.column(x, radius);
            var tu = tissueU.column(x, radius);
            var tl = tissueL.column(x, radius);
            if (au == null || al == null || tu == null || tl == null) continue;
            double[] s = ordered(au, al, height), t = ordered(tu, tl, height);
            if (s == null || t == null) continue;
            boolean close = true;
            for (int k = 0; k < s.length; k++) close &= Math.abs(s[k] - t[k]) < .16 * height;
            if (!close) continue;
            result.add(
                    new Column(
                            x, List.of(s[0], s[1], s[2], s[3]), List.of(t[0], t[1], t[2], t[3])));
        }
        // Taper the correction where one piece disappears from the column.
        if (result.size() >= 5) {
            var first = result.get(0);
            var last = result.get(result.size() - 1);
            if (first.x() > 0)
                result.add(
                        0,
                        new Column(
                                Math.max(0, first.x() - 4 * step),
                                first.sourceY(),
                                first.sourceY()));
            if (last.x() < width - 1)
                result.add(
                        new Column(
                                Math.min(width - 1, last.x() + 4 * step),
                                last.sourceY(),
                                last.sourceY()));
        }
        return result;
    }

    private static double[] ordered(Span upper, Span lower, int height) {
        if (Math.min(upper.length(), lower.length()) < height * .045
                || upper.max - lower.min > height * .035) return null;
        double mid = (upper.max + lower.min) * .5, bridge = Math.max(1.5, height * .0025);
        double a = Math.min(upper.max, mid - bridge), b = Math.max(lower.min, mid + bridge);
        return a > upper.min + 1 && b < lower.max - 1
                ? new double[] {upper.min, a, b, lower.max}
                : null;
    }

    private static Spans polygonSpans(List<Point2D> vertices, int w, int h) {
        var path = new Path2D.Double();
        path.moveTo(vertices.get(0).x(), vertices.get(0).y());
        for (int i = 1; i < vertices.size(); i++)
            path.lineTo(vertices.get(i).x(), vertices.get(i).y());
        path.closePath();
        var raster = new BufferedImage(w, h, BufferedImage.TYPE_BYTE_GRAY);
        var g = raster.createGraphics();
        try {
            g.setColor(java.awt.Color.WHITE);
            g.fill(path);
        } finally {
            g.dispose();
        }
        byte[] data = ((DataBufferByte) raster.getRaster().getDataBuffer()).getData();
        var spans = new Spans(w, h);
        for (int i = 0; i < data.length; i++) if (data[i] != 0) spans.add(i % w, i / w);
        return spans;
    }

    private static double area(List<Point2D> p) {
        double sum = 0;
        for (int i = 0; i < p.size(); i++) {
            var a = p.get(i);
            var b = p.get((i + 1) % p.size());
            sum += a.x() * b.y() - a.y() * b.x();
        }
        return Math.abs(sum) * .5;
    }

    private record Span(double min, double max) {
        double center() {
            return (min + max) * .5;
        }

        double length() {
            return max - min + 1;
        }
    }

    private static final class Spans {
        final int[] left, right, top, bottom;
        int minX, minY, maxX = -1, maxY = -1, count;

        Spans(int w, int h) {
            left = new int[h];
            right = new int[h];
            top = new int[w];
            bottom = new int[w];
            Arrays.fill(left, w);
            Arrays.fill(top, h);
            Arrays.fill(right, -1);
            Arrays.fill(bottom, -1);
            minX = w;
            minY = h;
        }

        void add(int x, int y) {
            left[y] = Math.min(left[y], x);
            right[y] = Math.max(right[y], x);
            top[x] = Math.min(top[x], y);
            bottom[x] = Math.max(bottom[x], y);
            minX = Math.min(minX, x);
            maxX = Math.max(maxX, x);
            minY = Math.min(minY, y);
            maxY = Math.max(maxY, y);
            count++;
        }

        int width() {
            return maxX - minX + 1;
        }

        int height() {
            return maxY - minY + 1;
        }

        Span row(int y, int radius) {
            return medianSpan(left, right, y, radius);
        }

        Span column(int x, int radius) {
            return medianSpan(top, bottom, x, radius);
        }

        private static Span medianSpan(int[] low, int[] high, int index, int radius) {
            int[] a = new int[2 * radius + 1], b = new int[a.length];
            int n = 0;
            for (int i = Math.max(0, index - radius);
                    i <= Math.min(high.length - 1, index + radius);
                    i++)
                if (high[i] >= low[i]) {
                    a[n] = low[i];
                    b[n] = high[i];
                    n++;
                }
            if (n < radius) return null;
            Arrays.sort(a, 0, n);
            Arrays.sort(b, 0, n);
            return new Span(a[n / 2], b[n / 2]);
        }
    }
}
