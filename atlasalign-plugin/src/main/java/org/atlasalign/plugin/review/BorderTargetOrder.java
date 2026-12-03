package org.atlasalign.plugin.review;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.manual.BoundaryExteriorArc;
import org.atlasalign.application.manual.BoundaryFitMatch;
import org.atlasalign.application.manual.BoundaryFitMatchOrigin;
import org.atlasalign.application.manual.BoundaryWarpRequest;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.core.Point2D;

/** Repairs one small, local side-order reversal or collision at a Full border seam. */
final class BorderTargetOrder {

    private static final double MAX_MOVE_PIXELS = 18.0;
    private static final double MAX_MOVE_VIEW_FRACTION = 0.04;
    private static final double ENDPOINT_PARAMETER_TOLERANCE = 0.18;
    private static final double ENDPOINT_ARC_SPACING_FRACTION = 0.70;
    private static final double SIDE_ORDER_EPSILON_PIXELS = 0.25;
    private static final double MIN_NEIGHBOR_SEPARATION_PIXELS = 2.5;
    private static final double MAX_NEIGHBOR_SEPARATION_PIXELS = 6.0;
    private static final double NEIGHBOR_SEPARATION_SPACING_FRACTION = 0.08;
    private static final double MINIMUM_CONTRACTION_PIXELS = 0.5;
    private static final double MINIMUM_CONTRACTION_FRACTION = 0.20;

    private BorderTargetOrder() { }

    /**
     * Corrects a small target crossing or collision near a dorsal or ventral
     * seam junction. The list order and every untouched
     * state remain exact. This only examines a matched Full LEFT/RIGHT pair
     * sharing one preview contour and one mapped midline.
     */
    static List<BoundaryWarpSideState> correctSmallCrossings(
            final List<BoundaryWarpSideState> sides) {
        final List<BoundaryWarpSideState> checked = List.copyOf(
                Objects.requireNonNull(sides, "sides"));
        if (checked.size() != 2) return checked;

        final BoundaryWarpSideState first = checked.get(0);
        final BoundaryWarpSideState second = checked.get(1);
        if (first.draft().isEmpty() || second.draft().isEmpty()) return checked;
        final BoundaryWarpRequest firstRequest = first.draft().orElseThrow();
        final BoundaryWarpRequest secondRequest = second.draft().orElseThrow();
        if (!compatiblePair(firstRequest, secondRequest)) return checked;

        final BoundaryWarpSideState leftState = firstRequest.targetSide()
                == ManualHemisphereWarp2D.AtlasSide.LEFT ? first : second;
        final BoundaryWarpSideState rightState = leftState == first ? second : first;
        final BoundaryWarpRequest left = leftState.draft().orElseThrow();
        final BoundaryWarpRequest right = rightState.draft().orElseThrow();
        final var midline = left.mappedAtlasMidline();

        for (final boolean dorsal : List.of(true, false)) {
            final EndpointMatch leftEndpoint = findEndpointMatch(left, dorsal);
            final EndpointMatch rightEndpoint = findEndpointMatch(right, dorsal);
            if (leftEndpoint == null || rightEndpoint == null) continue;
            if (!corresponding(leftEndpoint, rightEndpoint, midline.length())) continue;

            final double leftExpected = expectedSign(left);
            final double rightExpected = expectedSign(right);
            final double spacing = Math.min(leftEndpoint.localSpacing(),
                    rightEndpoint.localSpacing());
            final double leftTargetSide = midline.signedDistance(
                    leftEndpoint.match().tissuePreviewPoint());
            final double rightTargetSide = midline.signedDistance(
                    rightEndpoint.match().tissuePreviewPoint());
            final boolean leftOnWrongSide = leftExpected * leftTargetSide
                    < -SIDE_ORDER_EPSILON_PIXELS;
            final boolean rightOnWrongSide = rightExpected * rightTargetSide
                    < -SIDE_ORDER_EPSILON_PIXELS;
            final double targetSeparation = distance(
                    leftEndpoint.match().tissuePreviewPoint(),
                    rightEndpoint.match().tissuePreviewPoint());
            final double sourceSeparation = distance(
                    leftEndpoint.match().atlasPreviewPoint(),
                    rightEndpoint.match().atlasPreviewPoint());
            // Some atlas outlines naturally place paired source endpoints
            // close together. A small target gap alone is not evidence of a
            // collision, so require a material contraction of that pair.
            final double contraction = sourceSeparation - targetSeparation;
            final boolean coincidentTargets = targetSeparation
                    <= SIDE_ORDER_EPSILON_PIXELS;
            final boolean contractedNearbyTargets = targetSeparation
                    < minimumSeparation(spacing)
                    && contraction >= Math.max(MINIMUM_CONTRACTION_PIXELS,
                            MINIMUM_CONTRACTION_FRACTION * sourceSeparation);
            final boolean collidingTargets = coincidentTargets
                    || contractedNearbyTargets;
            final boolean orderInverted = leftExpected * (leftTargetSide - rightTargetSide)
                    <= SIDE_ORDER_EPSILON_PIXELS;

            // A target may sit just across the placed atlas midline when the
            // tissue's intact midline is offset. Move it only when the pair is
            // out of order or too close to fit safely.
            if (!orderInverted && !collidingTargets) continue;
            if (leftOnWrongSide && rightOnWrongSide) continue;

            if (collidingTargets && !leftOnWrongSide && !rightOnWrongSide) {
                final Point2D correctedLeft = nearestSafeContourPoint(
                        left, leftEndpoint.match(), rightEndpoint.match(),
                        leftExpected, spacing, leftEndpoint.localSpacing());
                final Point2D correctedRight = nearestSafeContourPoint(
                        right, rightEndpoint.match(), leftEndpoint.match(),
                        rightExpected, spacing, rightEndpoint.localSpacing());
                if (correctedLeft != null && correctedRight != null
                        && distance(correctedLeft, correctedRight)
                                >= minimumSeparation(spacing)) {
                    final ArrayList<BoundaryWarpSideState> result = new ArrayList<>(checked);
                    result.set(checked.indexOf(leftState), replaceTarget(leftState,
                            leftEndpoint.match().id(), correctedLeft));
                    result.set(checked.indexOf(rightState), replaceTarget(rightState,
                            rightEndpoint.match().id(), correctedRight));
                    return List.copyOf(result);
                }
                if (correctedLeft != null && distance(correctedLeft,
                        rightEndpoint.match().tissuePreviewPoint())
                        >= minimumSeparation(spacing)) {
                    return replaceTarget(checked, leftState,
                            leftEndpoint.match().id(), correctedLeft);
                }
                if (correctedRight != null && distance(correctedRight,
                        leftEndpoint.match().tissuePreviewPoint())
                        >= minimumSeparation(spacing)) {
                    return replaceTarget(checked, rightState,
                            rightEndpoint.match().id(), correctedRight);
                }
                continue;
            }

            if (leftOnWrongSide) {
                final Point2D correctedLeft = nearestSafeContourPoint(
                        left, leftEndpoint.match(), rightEndpoint.match(),
                        leftExpected, spacing, leftEndpoint.localSpacing());
                if (correctedLeft != null && distance(correctedLeft,
                        rightEndpoint.match().tissuePreviewPoint())
                        >= minimumSeparation(spacing)) {
                    return replaceTarget(checked, leftState,
                            leftEndpoint.match().id(), correctedLeft);
                }
            }
            if (rightOnWrongSide) {
                final Point2D correctedRight = nearestSafeContourPoint(
                        right, rightEndpoint.match(), leftEndpoint.match(),
                        rightExpected, spacing, rightEndpoint.localSpacing());
                if (correctedRight != null && distance(correctedRight,
                        leftEndpoint.match().tissuePreviewPoint())
                        >= minimumSeparation(spacing)) {
                    return replaceTarget(checked, rightState,
                            rightEndpoint.match().id(), correctedRight);
                }
            }
        }
        return checked;
    }

    private static List<BoundaryWarpSideState> replaceTarget(
            final List<BoundaryWarpSideState> states,
            final BoundaryWarpSideState state,
            final String matchId,
            final Point2D point) {
        final ArrayList<BoundaryWarpSideState> result = new ArrayList<>(states);
        result.set(states.indexOf(state), replaceTarget(state, matchId, point));
        return List.copyOf(result);
    }

    private static BoundaryWarpSideState replaceTarget(
            final BoundaryWarpSideState state,
            final String matchId,
            final Point2D point) {
        final BoundaryWarpRequest request = state.draft().orElseThrow();
        final List<BoundaryFitMatch> matches = request.matches().stream()
                .map(match -> match.id().equals(matchId)
                        ? match.withTissuePoint(point) : match)
                .toList();
        return BoundaryWarpSideState.dirtyDraft(
                        request.withMatches(matches), state.pendingEditCount())
                .withManuallyEditedTargets(state.manuallyEditedTargetIds());
    }

    private static boolean compatiblePair(
            final BoundaryWarpRequest first, final BoundaryWarpRequest second) {
        if (first.targetSide() == second.targetSide()
                || first.sectionMode() != ReviewSectionMode.FULL
                || second.sectionMode() != ReviewSectionMode.FULL
                || first.orientation() != second.orientation()
                || first.contentRevision() != second.contentRevision()
                || first.previewWidth() != second.previewWidth()
                || first.previewHeight() != second.previewHeight()
                || !first.mappedAtlasMidline().equals(second.mappedAtlasMidline())
                || !first.tissueBoundary().equals(second.tissueBoundary())) return false;
        return (first.targetSide() == ManualHemisphereWarp2D.AtlasSide.LEFT
                && second.targetSide() == ManualHemisphereWarp2D.AtlasSide.RIGHT)
                || (first.targetSide() == ManualHemisphereWarp2D.AtlasSide.RIGHT
                && second.targetSide() == ManualHemisphereWarp2D.AtlasSide.LEFT);
    }

    private static EndpointMatch findEndpointMatch(
            final BoundaryWarpRequest request, final boolean dorsal) {
        final double endParameter = dorsal ? 0.0 : 1.0;
        final double expected = expectedSign(request);
        EndpointMatch best = null;
        for (final BoundaryFitMatch match : request.matches()) {
            if (!match.included() || match.origin() == BoundaryFitMatchOrigin.DELETED) continue;
            final BoundaryExteriorArc arc = request.exteriorArcFor(match.id());
            if (arc.closed()) continue;
            final double firstParameter = midlineParameter(
                    request, arc.samples().get(0).point());
            final double lastParameter = midlineParameter(
                    request, arc.samples().get(arc.samples().size() - 1).point());
            final boolean useFirst = Math.abs(firstParameter - endParameter)
                    <= Math.abs(lastParameter - endParameter);
            final double endpointParameter = useFirst ? firstParameter : lastParameter;
            if (Math.abs(endpointParameter - endParameter)
                    > ENDPOINT_PARAMETER_TOLERANCE) continue;
            final double sourceSide = expected * request.mappedAtlasMidline()
                    .signedDistance(match.atlasPreviewPoint());
            if (sourceSide <= 1e-6) continue;

            final double position = arc.project(match.atlasPreviewPoint()).distanceAlong();
            final double toEndpoint = useFirst ? position : arc.length() - position;
            final double spacing = localMatchSpacing(request, arc, match);
            if (spacing <= 0 || toEndpoint > ENDPOINT_ARC_SPACING_FRACTION * spacing) continue;
            final double sourceParameter = midlineParameter(request, match.atlasPreviewPoint());
            if (Math.abs(sourceParameter - endParameter)
                    > ENDPOINT_PARAMETER_TOLERANCE) continue;
            final EndpointMatch candidate = new EndpointMatch(
                    match, toEndpoint / spacing, sourceParameter, spacing);
            if (best == null || candidate.endpointFraction() < best.endpointFraction()) {
                best = candidate;
            }
        }
        return best;
    }

    private static boolean corresponding(
            final EndpointMatch first, final EndpointMatch second,
            final double midlineLength) {
        final double alongTolerance = Math.max(0.035,
                Math.min(0.18, 0.75 * (first.localSpacing() + second.localSpacing())
                        / (2.0 * midlineLength)));
        return Math.abs(first.sourceParameter() - second.sourceParameter())
                <= alongTolerance;
    }

    private static Point2D nearestSafeContourPoint(
            final BoundaryWarpRequest request,
            final BoundaryFitMatch moving,
            final BoundaryFitMatch other,
            final double expectedSign,
            final double pairSpacing,
            final double localSpacing) {
        final Point2D target = moving.tissuePreviewPoint();
        final double maxMove = Math.min(MAX_MOVE_PIXELS,
                Math.min(MAX_MOVE_VIEW_FRACTION
                                * Math.min(request.previewWidth(), request.previewHeight()),
                        0.5 * localSpacing));
        final double minSeparation = Math.max(MIN_NEIGHBOR_SEPARATION_PIXELS,
                Math.min(MAX_NEIGHBOR_SEPARATION_PIXELS,
                        NEIGHBOR_SEPARATION_SPACING_FRACTION * pairSpacing));
        Point2D best = null;
        double bestDistance = Double.POSITIVE_INFINITY;
        for (final var sample : request.tissueBoundary()) {
            final Point2D candidate = sample.point();
            if (expectedSign * request.mappedAtlasMidline().signedDistance(candidate)
                    <= SIDE_ORDER_EPSILON_PIXELS) continue;
            final double distance = distance(target, candidate);
            if (distance > maxMove || distance >= bestDistance) continue;
            if (distance(candidate, other.tissuePreviewPoint()) < minSeparation) continue;
            if (Math.abs(midlineParameter(request, candidate)
                    - midlineParameter(request, other.tissuePreviewPoint()))
                    > ENDPOINT_PARAMETER_TOLERANCE) continue;
            best = candidate;
            bestDistance = distance;
        }
        return best;
    }

    private static double minimumSeparation(final double spacing) {
        return Math.max(MIN_NEIGHBOR_SEPARATION_PIXELS,
                Math.min(MAX_NEIGHBOR_SEPARATION_PIXELS,
                        NEIGHBOR_SEPARATION_SPACING_FRACTION * spacing));
    }

    private static double localMatchSpacing(
            final BoundaryWarpRequest request,
            final BoundaryExteriorArc arc,
            final BoundaryFitMatch match) {
        final double position = arc.project(match.atlasPreviewPoint()).distanceAlong();
        double nearest = Double.POSITIVE_INFINITY;
        for (final BoundaryFitMatch other : request.matches()) {
            if (other == match || !other.included()
                    || !request.matchArcIds().get(match.id())
                            .equals(request.matchArcIds().get(other.id()))) continue;
            final double otherPosition = arc.project(other.atlasPreviewPoint()).distanceAlong();
            final double gap = Math.abs(otherPosition - position);
            if (gap > 1e-6) nearest = Math.min(nearest, gap);
        }
        if (Double.isFinite(nearest)) return nearest;
        return arc.length() / Math.max(1, request.matches().size() - 1);
    }

    private static double expectedSign(final BoundaryWarpRequest request) {
        final boolean positive = (request.targetSide()
                == ManualHemisphereWarp2D.AtlasSide.LEFT)
                != request.orientation().reflected();
        return positive ? 1.0 : -1.0;
    }

    private static double midlineParameter(
            final BoundaryWarpRequest request, final Point2D point) {
        final Point2D start = request.mappedAtlasMidline().dorsal();
        final Point2D end = request.mappedAtlasMidline().ventral();
        final double dx = end.x() - start.x();
        final double dy = end.y() - start.y();
        return ((point.x() - start.x()) * dx + (point.y() - start.y()) * dy)
                / (dx * dx + dy * dy);
    }

    private static double distance(final Point2D first, final Point2D second) {
        return Math.hypot(first.x() - second.x(), first.y() - second.y());
    }

    private record EndpointMatch(
            BoundaryFitMatch match,
            double endpointFraction,
            double sourceParameter,
            double localSpacing) { }
}
