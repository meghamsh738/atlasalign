package org.atlasalign.plugin.review;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.atlasalign.application.AlignmentReviewState;
import org.atlasalign.application.HalfFitSideSuggestion;
import org.atlasalign.application.ReviewedTissueSupport;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.Point2D;
import org.atlasalign.atlas.AtlasCoronalPlane;

/** Shared placed-atlas/tissue support decision for every local stage. */
record PlacedAtlasSideSupport(
        ManualHemisphereWarp2D.AtlasSide side,
        List<Point2D> distributedInteriorPoints) {

    static final int MINIMUM_REMNANT_SAMPLES = 4;

    PlacedAtlasSideSupport {
        side = Objects.requireNonNull(side, "side");
        distributedInteriorPoints = List.copyOf(Objects.requireNonNull(
                distributedInteriorPoints, "distributedInteriorPoints"));
    }

    boolean remnantEligible() {
        return distributedInteriorPoints.size() >= MINIMUM_REMNANT_SAMPLES;
    }

    static PlacedAtlasSideSupport evaluate(
            final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side,
            final int preferredCount) {
        return evaluate(state, side, preferredCount, null);
    }

    static PlacedAtlasSideSupport evaluate(final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side, final int preferredCount,
            final AtlasCoronalPlane plane) {
        for (final int candidate : java.util.stream.IntStream.of(
                preferredCount, 48, 32, 24, 16, 12, 8, 6, 4).distinct().toArray()) {
            if (candidate > preferredCount) {
                continue;
            }
            try {
                return new PlacedAtlasSideSupport(side,
                        interiorPoints(state, side, candidate, plane));
            } catch (final IllegalArgumentException unsupported) {
                // Try the next supported density.
            }
        }
        return new PlacedAtlasSideSupport(side, List.of());
    }

    static ManualHemisphereWarp2D.AtlasSide visibleHalfSide(
            final AlignmentReviewState state) {
        return HalfFitSideSuggestion.atlasSideFor(
                state.basis().proposal().geometry().geometry(),
                state.content().orientation(),
                state.content().observedHemisphere())
                .orElseThrow(() -> new IllegalStateException(
                        "Choose a supported visible side for this Half section."));
    }

    static List<Point2D> interiorPoints(
            final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side,
            final int count) {
        return interiorPoints(state, side, count, null);
    }

    private static List<Point2D> interiorPoints(final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side, final int count,
            final AtlasCoronalPlane plane) {
        final ReviewedTissueSupport reviewed = state.content()
                .reviewedTissueSupport().orElse(null);
        final BinaryMask mask = reviewed == null
                ? state.basis().segmentation().orElseThrow(() ->
                        new IllegalStateException(
                                "No copied-preview tissue contrast mask is available"))
                        .mask()
                : reviewed.supportMask();
        final List<Point2D> candidates = new ArrayList<>();
        final int step = Math.max(2,
                Math.min(mask.width(), mask.height()) / 24);
        for (int y = step; y + step < mask.height(); y += step) {
            for (int x = step; x + step < mask.width(); x += step) {
                final Point2D point = new Point2D(x, y);
                if (mask.contains(x, y)
                        && containsPlacedAtlasSide(state, side, point)
                        && (plane == null || containsAtlasInterior(state, side, point, plane))
                        && mask.contains(x - 1, y)
                        && mask.contains(x + 1, y)
                        && mask.contains(x, y - 1)
                        && mask.contains(x, y + 1)) {
                    candidates.add(point);
                }
            }
        }
        if (candidates.size() < count) {
            throw new IllegalArgumentException(
                    "The reviewed side is too narrow for " + count
                            + " safely interior controls");
        }
        final List<Point2D> selected = new ArrayList<>();
        selected.add(candidates.get(0));
        while (selected.size() < count) {
            Point2D best = null;
            double bestDistance = -1;
            for (final Point2D candidate : candidates) {
                if (selected.contains(candidate)) {
                    continue;
                }
                double nearest = Double.POSITIVE_INFINITY;
                for (final Point2D existing : selected) {
                    nearest = Math.min(nearest,
                            distance(candidate, existing));
                }
                if (nearest > bestDistance) {
                    bestDistance = nearest;
                    best = candidate;
                }
            }
            selected.add(Objects.requireNonNull(best));
        }
        // Sampling is in the CURRENT tissue overlay. Controls store the input
        // to the side field, so inserting a handle must not warp that point twice.
        return selected.stream().map(point -> state.content().hemisphereWarp()
                .map(warp -> warp.inverse(side, point)).orElse(point)).toList();
    }

    static boolean containsPlacedAtlasSide(
            final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side,
            final Point2D previewPoint) {
        try {
            final Point2D atlas = atlasPoint(state, side, previewPoint);
            final double width = state.basis().atlas().atlasPlaneWidth();
            final double height = state.basis().atlas().atlasPlaneHeight();
            final double middle = (width - 1.0) * 0.5;
            final boolean requestedRawSide = side
                    == ManualHemisphereWarp2D.AtlasSide.LEFT
                    ? atlas.x() < middle - 1e-6
                    : atlas.x() > middle + 1e-6;
            return requestedRawSide
                    && atlas.x() >= 0 && atlas.x() <= width - 1.0
                    && atlas.y() >= 0 && atlas.y() <= height - 1.0;
        } catch (final RuntimeException unsafeInverse) {
            return false;
        }
    }

    static boolean containsAtlasInterior(final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side, final Point2D point,
            final AtlasCoronalPlane plane) {
        try {
            final var atlas = atlasPoint(state, side, point);
            final int x = (int) Math.floor(atlas.x()), y = (int) Math.floor(atlas.y());
            return x > 0 && y > 0 && x + 1 < plane.width() && y + 1 < plane.height()
                    && plane.annotationId(x, y) != 0 && plane.annotationId(x - 1, y) != 0
                    && plane.annotationId(x + 1, y) != 0 && plane.annotationId(x, y - 1) != 0
                    && plane.annotationId(x, y + 1) != 0;
        } catch (RuntimeException unsafeInverse) { return false; }
    }

    private static Point2D atlasPoint(final AlignmentReviewState state,
            final ManualHemisphereWarp2D.AtlasSide side, final Point2D previewPoint) {
        final Point2D beforeWarp = state.content().hemisphereWarp()
                .map(warp -> warp.inverse(side, previewPoint)).orElse(previewPoint);
        final Point2D beforeSidePlacement = state.content().manualSidePlacement().inverse(side, beforeWarp);
        final Point2D beforePostOutline = state.content().postOutlinePreviewAdjustment().inverse().apply(beforeSidePlacement);
        final Point2D beforeOutline = state.content().outlineWarp()
                .map(warp -> warp.inverse(beforePostOutline)).orElse(beforePostOutline);
        return state.preOutlineAtlasToPreview().inverse().apply(beforeOutline);
    }

    private static double distance(
            final Point2D first,
            final Point2D second) {
        return Math.hypot(first.x() - second.x(),
                first.y() - second.y());
    }
}
