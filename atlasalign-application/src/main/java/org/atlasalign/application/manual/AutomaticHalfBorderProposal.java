package org.atlasalign.application.manual;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import org.atlasalign.application.PreviewImageArea;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.core.Point2D;

/** Restricts fresh automatic half-section targets to observed, locally supported exterior. */
public final class AutomaticHalfBorderProposal {
    private AutomaticHalfBorderProposal() {}

    /** One generated target released next to a measured determinant failure. */
    public record FoldRelease(
            BoundaryWarpRequest request,
            String matchId,
            double distancePixels) {
        public FoldRelease {
            request = Objects.requireNonNull(request, "request");
            matchId = Objects.requireNonNull(matchId, "matchId");
            if (matchId.isBlank() || !Double.isFinite(distancePixels)
                    || distancePixels < 0) {
                throw new IllegalArgumentException("Fold release identity and distance are invalid");
            }
        }
    }

    public static boolean isFreshAutomaticHalfRequest(
            final BoundaryWarpRequest request) {
        final var checked = Objects.requireNonNull(request, "request");
        return checked.sectionMode() == ReviewSectionMode.HALF
                && checked.priorWarp().isEmpty()
                && !checked.matches().isEmpty()
                && checked.matches().stream().allMatch(match ->
                        match.origin() == BoundaryFitMatchOrigin.AUTO_SUGGESTED);
    }

    /**
     * Excludes only the nearest included generated target for a measured fold
     * on a fresh half-section request. The caller owns the single retry and
     * must independently limit this to a genuinely automatic atlas-matched
     * proposal.
     */
    public static Optional<FoldRelease> releaseNearestTargetAtFold(
            final BoundaryWarpRequest request,
            final ManualWarpSafetyReport failure) {
        final var checked = Objects.requireNonNull(request, "request");
        final var report = Objects.requireNonNull(failure, "failure");
        if (!isFreshAutomaticHalfRequest(checked)
                || report.gate() != ManualWarpSafetyGate.DETERMINANT
                || report.affectedSide().filter(checked.targetSide()::equals).isEmpty()
                || report.meshLocation().isEmpty()) {
            return Optional.empty();
        }
        final long includedCount = checked.matches().stream()
                .filter(BoundaryFitMatch::included).count();
        if (includedCount <= BoundaryWarpSolver.MINIMUM_INCLUDED_MATCHES) {
            return Optional.empty();
        }
        final Point2D location = report.meshLocation().orElseThrow();
        final Optional<BoundaryFitMatch> nearest = checked.matches().stream()
                .filter(BoundaryFitMatch::included)
                .filter(match -> match.origin() == BoundaryFitMatchOrigin.AUTO_SUGGESTED)
                .min(Comparator.comparingDouble((BoundaryFitMatch match) ->
                                distance(checked.baselineFor(match.id()).targetPoint(), location))
                        .thenComparing(BoundaryFitMatch::id));
        if (nearest.isEmpty()) return Optional.empty();
        final BoundaryFitMatch released = nearest.orElseThrow();
        final double distance = distance(
                checked.baselineFor(released.id()).targetPoint(), location);
        if (distance > new StrictBorderLocality(checked).supportWidth()) {
            return Optional.empty();
        }
        final BoundaryWarpRequest updated = checked.withMatches(checked.matches().stream()
                .map(match -> match.id().equals(released.id())
                        ? match.withIncluded(false) : match)
                .toList());
        return Optional.of(new FoldRelease(updated, released.id(), distance));
    }

    public static BoundaryWarpRequest restrictToObservedRim(final BoundaryWarpRequest request) {
        if (request.sectionMode() != ReviewSectionMode.HALF || request.priorWarp().isPresent()
                || request.matches().stream().anyMatch(match -> !match.included()
                        || match.origin() != BoundaryFitMatchOrigin.AUTO_SUGGESTED)) {
            return request;
        }
        final double width = new StrictBorderLocality(request).supportWidth();
        final double[] distances = request.matches().stream()
                .mapToDouble(match -> distance(request.baselineFor(match.id()).targetPoint(),
                        match.tissuePreviewPoint()))
                .sorted().toArray();
        if (distances.length < BoundaryWarpSolver.MINIMUM_INCLUDED_MATCHES) {
            return request;
        }
        final double median = median(distances);
        final double[] deviations = Arrays.stream(distances).map(value -> Math.abs(value - median)).sorted().toArray();
        // A large cut/tear can leave several consecutive points unsupported.
        // The protected-band limit still applies when those move lengths skew the sample.
        final double maximumMovement = Math.min(1.25 * width,
                Math.max(width, median + 3 * 1.4826 * median(deviations)));
        final List<FrameRun> clipped = frameRuns(request);
        final List<BoundaryFitMatch> retained = request.matches().stream()
                .map(match -> admissible(request, match, maximumMovement, width)
                        && clipped.stream().noneMatch(run -> run.contains(match.tissuePreviewPoint()))
                        ? match : match.withIncluded(false))
                .toList();
        final BoundaryWarpRequest restricted = request.withMatches(retained);
        if (retained.stream().filter(BoundaryFitMatch::included).count() < BoundaryWarpSolver.MINIMUM_INCLUDED_MATCHES
                || coverage(restricted).fraction <= 0) {
            throw new IllegalArgumentException("Too little observed rim could be matched near the atlas. Check the placement or add Border points on visible tissue.");
        }
        return restricted;
    }

    private static boolean admissible(final BoundaryWarpRequest request, final BoundaryFitMatch match,
            final double maximumMovement, final double width) {
        final Point2D point = request.baselineFor(match.id()).targetPoint();
        final Point2D target = match.tissuePreviewPoint();
        if (point.x() < -0.5 || point.y() < -0.5 || point.x() > request.previewWidth() - 0.5
                || point.y() > request.previewHeight() - 0.5 || distance(point, target) > maximumMovement) {
            return false;
        }
        final Point2D outward = request.exteriorArcFor(match.id()).project(point).sample().normal();
        // A very deep inward target could cross the fixed tissue interior.
        final double inward = (point.x() - target.x()) * outward.x() + (point.y() - target.y()) * outward.y();
        return inward <= 0.75 * width;
    }

    /** A sustained run along the photograph boundary has no visible tissue-to-background transition. */
    private record FrameRun(boolean vertical, double edge, double start, double end) {
        boolean contains(Point2D point) {
            final double along = vertical ? point.y() : point.x();
            return onEdge(point, vertical, edge) && along >= start - 0.5 && along <= end + 0.5;
        }
    }

    private static boolean onEdge(Point2D point, boolean vertical, double edge) {
        final double cross = vertical ? point.x() : point.y();
        // Raster contour coordinates may use either the last pixel centre or its outer edge.
        return edge == 0 ? cross <= 0.5 : cross >= edge - 0.5;
    }

    private static List<FrameRun> frameRuns(BoundaryWarpRequest request) {
        final List<FrameRun> result = new ArrayList<>();
        final double minLength = Math.max(4, 0.01 * Math.min(request.previewWidth(), request.previewHeight()));
        final var boundary = request.tissueBoundary();
        if (boundary.isEmpty()) return result;
        for (boolean vertical : new boolean[]{false, true}) {
            final double far = (vertical ? request.previewWidth() : request.previewHeight()) - 1;
            for (double edge : new double[]{0, far}) {
                int start = 0;
                while (start < boundary.size() && onEdge(boundary.get(start).point(), vertical, edge)) start++;
                double low = Double.POSITIVE_INFINITY;
                double high = Double.NEGATIVE_INFINITY;
                // Start away from the frame so a run crossing the contour's closing vertex stays whole.
                for (int step = 0; step <= boundary.size(); step++) {
                    Point2D point = boundary.get((start + step) % boundary.size()).point();
                    if (onEdge(point, vertical, edge)) {
                        final double along = vertical ? point.y() : point.x();
                        low = Math.min(low, along);
                        high = Math.max(high, along);
                    } else {
                        if (high - low >= minLength) result.add(new FrameRun(vertical, edge, low, high));
                        low = Double.POSITIVE_INFINITY;
                        high = Double.NEGATIVE_INFINITY;
                    }
                }
                if (high - low >= minLength) result.add(new FrameRun(vertical, edge, low, high));
            }
        }
        return result;
    }

    /** Plain image coordinates for inspecting excluded targets in the current draft. */
    public static String reviewHint(BoundaryWarpRequest request) {
        final List<FrameRun> clipped = frameRuns(request);
        int frameDots = 0;
        double largest = 0;
        Point2D inspect = null;
        for (var match : request.matches()) {
            if (match.included()) continue;
            final Point2D from = request.baselineFor(match.id()).targetPoint();
            final Point2D to = match.tissuePreviewPoint();
            if (from.x() < -0.5 || from.x() > request.previewWidth() - 0.5
                    || from.y() < -0.5 || from.y() > request.previewHeight() - 0.5
                    || clipped.stream().anyMatch(run -> run.contains(to))) {
                frameDots++;
            } else if (distance(from, to) > largest) {
                largest = distance(from, to);
                inspect = from;
            }
        }
        String hint = frameDots == 0 ? "" : frameDots == 1 ? " One excluded dot is at the image boundary."
                : " " + frameDots + " excluded dots are at the image boundary.";
        if (inspect != null && largest >= 1.0) {
            hint += " The largest gap at an excluded dot is "
                    + PreviewImageArea.describe(inspect, request.previewWidth(), request.previewHeight()) + ".";
        }
        return hint;
    }

    /** Reports the atlas arc length between adjacent included points, including open ends as gaps. */
    public static Coverage coverage(final BoundaryWarpRequest request) {
        double total = 0;
        double fitted = 0;
        for (final BoundaryExteriorArc arc : request.exteriorArcs()) {
            final double length = arc.length();
            total += length;
            final var anchors = request.matches().stream()
                    .filter(match -> arc.id().equals(request.matchArcIds().get(match.id())))
                    .map(match -> new Anchor(arc.project(request.baselineFor(match.id()).targetPoint()).distanceAlong(),
                            match.included()))
                    .sorted(Comparator.comparingDouble(Anchor::position)).toList();
            final int count = arc.closed() && anchors.size() > 1 ? anchors.size() : anchors.size() - 1;
            for (int i = 0; i < count; i++) {
                final Anchor from = anchors.get(i);
                final Anchor to = anchors.get((i + 1) % anchors.size());
                if (from.included && to.included) {
                    fitted += to.position - from.position + (i + 1 == anchors.size() ? length : 0);
                }
            }
        }
        final long included = request.matches().stream().filter(BoundaryFitMatch::included).count();
        return new Coverage(included, request.matches().size() - included, total > 0 ? fitted / total : 0);
    }

    public record Coverage(long included, long excluded, double fraction) {}

    private record Anchor(double position, boolean included) {}

    private static double median(final double[] ordered) {
        return (ordered[ordered.length / 2] + ordered[(ordered.length - 1) / 2]) * 0.5;
    }

    private static double distance(final Point2D first, final Point2D second) {
        return Math.hypot(first.x() - second.x(), first.y() - second.y());
    }
}
