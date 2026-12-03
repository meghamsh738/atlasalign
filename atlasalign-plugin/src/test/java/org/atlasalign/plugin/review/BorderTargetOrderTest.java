package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ManualWarpPrecondition;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.manual.BoundaryExteriorArc;
import org.atlasalign.application.manual.BoundaryFitMatch;
import org.atlasalign.application.manual.BoundaryFitMatchOrigin;
import org.atlasalign.application.manual.BoundaryFitSample;
import org.atlasalign.application.manual.BoundaryWarpBaselinePoint;
import org.atlasalign.application.manual.BoundaryWarpRequest;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class BorderTargetOrderTest {

    @Test
    void correctsOnlyCrossedSeamTargetAndKeepsListOrderAndEditMetadata() {
        final Pair pair = pair(false, 0.0, 0.0, ReviewSectionMode.FULL);
        final var states = List.of(pair.rightState(), pair.leftState());

        final var corrected = BorderTargetOrder.correctSmallCrossings(states);

        assertEquals(2, corrected.size());
        assertSame(pair.rightState(), corrected.get(0), "Input side order is preserved");
        assertNotSame(pair.leftState(), corrected.get(1));
        final var left = match(corrected.get(1), "left-seam");
        final var right = match(corrected.get(0), "right-seam");
        assertEquals(pair.correctContourPoint(), left.tissuePreviewPoint());
        assertEquals(pair.rightTarget(), right.tissuePreviewPoint(),
                "The already sensible opposite target is not moved");
        assertEquals(BoundaryFitMatchOrigin.AUTO_SUGGESTED, left.origin());
        assertTrue(left.included());
        assertEquals(Set.of("left-seam"), corrected.get(1).manuallyEditedTargetIds(),
                "The user-edited identity remains visible after the proposed correction");
        assertEquals(2, corrected.get(1).pendingEditCount());
        assertTrue(corrected.get(1).dirty());
        assertTrue(corrected.get(1).preview().isEmpty(),
                "Any prior calculation must be invalidated after a point changes");
    }

    @Test
    void usesTheMappedMidlineUnderRotationAndReflectedOrientation() {
        for (final boolean reflected : List.of(false, true)) {
            final Pair pair = pair(reflected, 0.47, 123.0, ReviewSectionMode.FULL);
            final var corrected = BorderTargetOrder.correctSmallCrossings(
                    List.of(pair.leftState(), pair.rightState()));
            final var left = match(corrected.get(0), "left-seam");
            final var right = match(corrected.get(1), "right-seam");
            final double leftExpected = expectedSign(
                    corrected.get(0).draft().orElseThrow());
            final double rightExpected = expectedSign(
                    corrected.get(1).draft().orElseThrow());
            assertTrue(leftExpected * pair.midline().signedDistance(left.tissuePreviewPoint()) > 0,
                    "Corrected left endpoint must land on its assigned side");
            assertTrue(rightExpected * pair.midline().signedDistance(right.tissuePreviewPoint()) > 0,
                    "The right endpoint stays on its assigned side");
            assertEquals(pair.correctContourPoint(), left.tissuePreviewPoint());
        }
    }

    @Test
    void ignoresHalfDisjoinedSingleSideAndDifferentContourRequests() {
        for (final ReviewSectionMode mode : List.of(
                ReviewSectionMode.HALF, ReviewSectionMode.DISJOINED)) {
            final Pair pair = pair(false, 0, 0, mode);
            final var states = List.of(pair.leftState(), pair.rightState());
            assertEquals(states, BorderTargetOrder.correctSmallCrossings(states));
        }

        final Pair full = pair(false, 0, 0, ReviewSectionMode.FULL);
        assertEquals(List.of(full.leftState()), BorderTargetOrder.correctSmallCrossings(
                List.of(full.leftState())));
        final var differentOutline = full.rightState().draft().orElseThrow()
                .withMatches(full.rightState().draft().orElseThrow().matches());
        final var differentState = BoundaryWarpSideState.dirtyDraft(
                withDifferentContour(differentOutline), 0);
        final var separate = List.of(full.leftState(), differentState);
        assertEquals(separate, BorderTargetOrder.correctSmallCrossings(separate));
    }

    @Test
    void doesNotMoveExcludedTargetsOrSensibleTargets() {
        final Pair excluded = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withLeftSeamIncluded(false);
        final var excludedStates = List.of(excluded.leftState(), excluded.rightState());
        assertEquals(excludedStates, BorderTargetOrder.correctSmallCrossings(excludedStates));

        final Pair sensible = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withLeftTargetOnCorrectSide();
        final var sensibleStates = List.of(sensible.leftState(), sensible.rightState());
        assertEquals(sensibleStates, BorderTargetOrder.correctSmallCrossings(sensibleStates));
    }

    @Test
    void doesNotMoveASeamTargetThatIsBarelyAcrossThePlacedMidlineWhenPairOrderIsIntact() {
        final Pair ordered = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withLeftTarget(304, 130)
                .withRightTarget(315, 130);
        final var states = List.of(ordered.leftState(), ordered.rightState());
        assertEquals(states, BorderTargetOrder.correctSmallCrossings(states));
    }

    @Test
    void preservesWellSeparatedManuallyPlacedDorsalTargetsExactly() {
        final Pair separated = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withLeftTarget(290, 130)
                .withRightTarget(315, 130);
        final var left = withUserPlacedTarget(separated.leftState(), "left-seam");
        final var right = withUserPlacedTarget(separated.rightState(), "right-seam");
        final var states = List.of(left, right);

        final var corrected = BorderTargetOrder.correctSmallCrossings(states);

        assertSame(left, corrected.get(0));
        assertSame(right, corrected.get(1));
        assertEquals(states, corrected);
    }

    @Test
    void separatesOverlappingDorsalDotsEvenWhenTheirBilateralOrderIsCorrect() {
        final Pair overlapping = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withLeftTarget(299, 130)
                .withRightTarget(301, 130);
        final var leftOriginal = withUserPlacedTarget(overlapping.leftState(), "left-seam");
        final var rightOriginal = withUserPlacedTarget(overlapping.rightState(), "right-seam");
        final var states = List.of(leftOriginal, rightOriginal);

        final var corrected = BorderTargetOrder.correctSmallCrossings(states);

        assertEquals(transform(new Point2D(290, 130), 0, 0),
                match(corrected.get(0), "left-seam").tissuePreviewPoint());
        assertEquals(transform(new Point2D(310, 130), 0, 0),
                match(corrected.get(1), "right-seam").tissuePreviewPoint());
        final Point2D left = match(corrected.get(0), "left-seam").tissuePreviewPoint();
        final Point2D right = match(corrected.get(1), "right-seam").tissuePreviewPoint();
        assertTrue(Math.hypot(left.x() - right.x(), left.y() - right.y()) >= 6.0);
        assertEquals(Set.of("left-seam"), corrected.get(0).manuallyEditedTargetIds());
        assertEquals(Set.of("right-seam"), corrected.get(1).manuallyEditedTargetIds());
        assertEquals(BoundaryFitMatchOrigin.USER_PLACED,
                match(corrected.get(0), "left-seam").origin());
        assertEquals(BoundaryFitMatchOrigin.USER_PLACED,
                match(corrected.get(1), "right-seam").origin());
        assertTrue(corrected.stream().allMatch(BoundaryWarpSideState::dirty),
                "A corrected pair is a draft that must be reviewed and recalculated");
        assertTrue(corrected.stream().allMatch(state -> state.preview().isEmpty()
                        && state.candidate().isEmpty()),
                "The prior preview and Apply candidate are invalidated after target moves");
    }

    @Test
    void preservesNaturallyCloseSeamDotsWhenTargetsDoNotContractTheSourcePair() {
        final Pair close = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withLeftTarget(299.5, 130)
                .withRightTarget(300.5, 130);
        final var left = withAtlasPoint(close.leftState(), "left-seam",
                new Point2D(299.9, 145));
        final var right = withAtlasPoint(close.rightState(), "right-seam",
                new Point2D(300.1, 145));
        final var states = List.of(left, right);

        final var corrected = BorderTargetOrder.correctSmallCrossings(states);

        assertSame(left, corrected.get(0));
        assertSame(right, corrected.get(1));
        assertEquals(states, corrected);
    }

    @Test
    void stillSeparatesCoincidentTargetsWhenTheirAtlasSourcePairIsNaturallyClose() {
        final Pair coincident = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withCoincidentTargets();
        final var left = withAtlasPoint(coincident.leftState(), "left-seam",
                new Point2D(299.9, 145));
        final var right = withAtlasPoint(coincident.rightState(), "right-seam",
                new Point2D(300.1, 145));
        final var states = List.of(left, right);

        final var corrected = BorderTargetOrder.correctSmallCrossings(states);

        final Point2D correctedLeft = match(corrected.get(0), "left-seam")
                .tissuePreviewPoint();
        final Point2D correctedRight = match(corrected.get(1), "right-seam")
                .tissuePreviewPoint();
        assertEquals(transform(new Point2D(290, 130), 0, 0), correctedLeft);
        assertEquals(transform(new Point2D(310, 130), 0, 0), correctedRight);
    }

    @Test
    void separatesOnlyTrueCoincidentTargetsAlongTheObservedContour() {
        final Pair coincident = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withCoincidentTargets();
        final var states = List.of(coincident.leftState(), coincident.rightState());

        final var corrected = BorderTargetOrder.correctSmallCrossings(states);

        final Point2D leftTarget = match(corrected.get(0), "left-seam").tissuePreviewPoint();
        final Point2D rightTarget = match(corrected.get(1), "right-seam").tissuePreviewPoint();
        assertEquals(transform(new Point2D(290, 130), 0, 0), leftTarget);
        assertEquals(transform(new Point2D(310, 130), 0, 0), rightTarget);
        assertTrue(Math.hypot(leftTarget.x() - rightTarget.x(),
                leftTarget.y() - rightTarget.y()) >= 6.0);
    }

    @Test
    void leavesLargeOrNonSeamReversalsForTheReviewer() {
        final Pair tooFar = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withLeftTarget(330, 130);
        final var tooFarStates = List.of(tooFar.leftState(), tooFar.rightState());
        assertEquals(tooFarStates, BorderTargetOrder.correctSmallCrossings(tooFarStates));

        final Pair nonSeam = pair(false, 0, 0, ReviewSectionMode.FULL)
                .withNonSeamCrossing();
        final var nonSeamStates = List.of(nonSeam.leftState(), nonSeam.rightState());
        assertEquals(nonSeamStates,
                BorderTargetOrder.correctSmallCrossings(nonSeamStates));
    }

    private static BoundaryFitMatch match(
            final BoundaryWarpSideState state, final String id) {
        return state.draft().orElseThrow().matches().stream()
                .filter(value -> value.id().equals(id)).findFirst().orElseThrow();
    }

    private static BoundaryWarpSideState withUserPlacedTarget(
            final BoundaryWarpSideState state, final String id) {
        final BoundaryWarpRequest request = state.draft().orElseThrow();
        final var matches = request.matches().stream().map(match -> match.id().equals(id)
                ? new BoundaryFitMatch(match.id(), match.atlasPreviewPoint(),
                        match.tissuePreviewPoint(), BoundaryFitMatchOrigin.USER_PLACED,
                        match.included())
                : match).toList();
        return BoundaryWarpSideState.dirtyDraft(request.withMatches(matches),
                state.pendingEditCount()).withManuallyEditedTargets(Set.of(id));
    }

    private static BoundaryWarpSideState withAtlasPoint(
            final BoundaryWarpSideState state, final String id, final Point2D point) {
        final BoundaryWarpRequest request = state.draft().orElseThrow();
        final var matches = request.matches().stream().map(match -> match.id().equals(id)
                ? new BoundaryFitMatch(match.id(), point, match.tissuePreviewPoint(),
                        match.origin(), match.included())
                : match).toList();
        return BoundaryWarpSideState.dirtyDraft(request.withMatches(matches),
                state.pendingEditCount()).withManuallyEditedTargets(
                        state.manuallyEditedTargetIds());
    }

    private static double expectedSign(final BoundaryWarpRequest request) {
        return ((request.targetSide() == ManualHemisphereWarp2D.AtlasSide.LEFT)
                != request.orientation().reflected()) ? 1 : -1;
    }

    private static BoundaryWarpRequest withDifferentContour(
            final BoundaryWarpRequest request) {
        final var changed = new ArrayList<>(request.tissueBoundary());
        final var first = changed.get(0);
        changed.set(0, new BoundaryFitSample(
                new Point2D(first.point().x() + 0.25, first.point().y()), first.normal()));
        return new BoundaryWarpRequest(request.contentRevision(), request.targetSide(),
                request.orientation(), request.sectionMode(), request.atlasBoundary(), changed,
                request.matches(), request.baselinePoints(), request.priorControls(),
                request.priorWarp(), request.mappedAtlasMidline(), request.previewWidth(),
                request.previewHeight(), request.precondition(), request.sourceHash(),
                request.atlasHash(), request.exteriorArcs(), request.matchArcIds());
    }

    private static Pair pair(
            final boolean reflected,
            final double rotation,
            final double translation,
            final ReviewSectionMode mode) {
        final var orientation = reflected
                ? AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT
                : AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT;
        final Point2D dorsal = transform(new Point2D(300, 100), rotation, translation);
        final Point2D ventral = transform(new Point2D(300, 500), rotation, translation);
        final var midline = new ManualHemisphereWarp2D.MidlineSegment(dorsal, ventral);
        final double leftSign = reflected ? -1 : 1;
        final double rightSign = -leftSign;
        final Point2D leftSeam = transform(new Point2D(300 - leftSign * 15, 145), rotation, translation);
        final Point2D leftMiddle = transform(new Point2D(300 - leftSign * 15, 300), rotation, translation);
        final Point2D leftBottom = transform(new Point2D(300 - leftSign * 15, 500), rotation, translation);
        final Point2D rightSeam = transform(new Point2D(300 - rightSign * 15, 145), rotation, translation);
        final Point2D rightMiddle = transform(new Point2D(300 - rightSign * 15, 300), rotation, translation);
        final Point2D rightBottom = transform(new Point2D(300 - rightSign * 15, 500), rotation, translation);
        final Point2D crossedLeftTarget = transform(new Point2D(300 + leftSign * 4, 130), rotation, translation);
        final Point2D rightTarget = transform(new Point2D(300 - rightSign, 130), rotation, translation);
        final Point2D rightCorrection = transform(new Point2D(300 - rightSign * 10, 130), rotation, translation);
        final Point2D correction = transform(new Point2D(300 - leftSign * 10, 130), rotation, translation);
        final var tissue = List.of(sample(correction),
                sample(transform(new Point2D(300 - leftSign * 12, 131), rotation, translation)),
                sample(rightTarget),
                sample(rightCorrection),
                sample(transform(new Point2D(300 - rightSign * 16, 131), rotation, translation)));

        final String leftArcId = "left-exterior";
        final String rightArcId = "right-exterior";
        final var leftArc = new BoundaryExteriorArc(leftArcId,
                List.of(sample(leftBottom), sample(leftMiddle), sample(leftSeam)), false);
        final var rightArc = new BoundaryExteriorArc(rightArcId,
                List.of(sample(rightSeam), sample(rightMiddle), sample(rightBottom)), false);
        final var leftMatches = List.of(
                new BoundaryFitMatch("left-bottom", leftBottom, leftBottom,
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true),
                new BoundaryFitMatch("left-middle", leftMiddle, leftMiddle,
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true),
                new BoundaryFitMatch("left-seam", leftSeam, crossedLeftTarget,
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true));
        final var rightMatches = List.of(
                new BoundaryFitMatch("right-seam", rightSeam, rightTarget,
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true),
                new BoundaryFitMatch("right-middle", rightMiddle, rightMiddle,
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true),
                new BoundaryFitMatch("right-bottom", rightBottom, rightBottom,
                        BoundaryFitMatchOrigin.AUTO_SUGGESTED, true));
        final var left = request(ManualHemisphereWarp2D.AtlasSide.LEFT, orientation,
                mode, leftArc, leftMatches, tissue, midline);
        final var right = request(ManualHemisphereWarp2D.AtlasSide.RIGHT, orientation,
                mode, rightArc, rightMatches, tissue, midline);
        return new Pair(state(left, Set.of("left-seam")), state(right, Set.of()),
                correction, rightTarget, midline, leftSign);
    }

    private static BoundaryWarpRequest request(
            final ManualHemisphereWarp2D.AtlasSide side,
            final AtlasOrientation orientation,
            final ReviewSectionMode mode,
            final BoundaryExteriorArc arc,
            final List<BoundaryFitMatch> matches,
            final List<BoundaryFitSample> tissue,
            final ManualHemisphereWarp2D.MidlineSegment midline) {
        final String arcId = arc.id();
        final Map<String, String> assignments = matches.stream().collect(
                java.util.stream.Collectors.toUnmodifiableMap(
                        BoundaryFitMatch::id, ignored -> arcId));
        final List<BoundaryWarpBaselinePoint> baseline = matches.stream()
                .map(match -> new BoundaryWarpBaselinePoint(match.id(),
                        "control-" + match.id(), match.atlasPreviewPoint(),
                        match.atlasPreviewPoint()))
                .toList();
        final String hash = "a".repeat(64);
        return new BoundaryWarpRequest(0, side, orientation, mode,
                arc.samples(), tissue, matches, baseline, List.of(), Optional.empty(),
                midline, 1000, 600,
                new ManualWarpPrecondition(hash, hash, Optional.empty(), false,
                        Optional.empty(), Optional.empty()), hash, hash,
                List.of(arc), assignments);
    }

    private static BoundaryWarpSideState state(
            final BoundaryWarpRequest request, final Set<String> edited) {
        return BoundaryWarpSideState.dirtyDraft(request, 2)
                .withManuallyEditedTargets(edited);
    }

    private static BoundaryFitSample sample(final Point2D point) {
        return new BoundaryFitSample(point, new Point2D(0, 1));
    }

    private static Point2D transform(
            final Point2D point, final double rotation, final double translation) {
        final double x = point.x() * Math.cos(rotation) - point.y() * Math.sin(rotation)
                + translation;
        final double y = point.x() * Math.sin(rotation) + point.y() * Math.cos(rotation)
                + translation;
        return new Point2D(x, y);
    }

    private record Pair(
            BoundaryWarpSideState leftState,
            BoundaryWarpSideState rightState,
            Point2D correctContourPoint,
            Point2D rightTarget,
            ManualHemisphereWarp2D.MidlineSegment midline,
            double leftSign) {
        Pair withLeftSeamIncluded(final boolean included) {
            final var request = leftState.draft().orElseThrow();
            final var matches = request.matches().stream().map(match -> match.id().equals("left-seam")
                    ? match.withIncluded(included) : match).toList();
            return new Pair(state(request.withMatches(matches), leftState.manuallyEditedTargetIds()),
                    rightState, correctContourPoint, rightTarget, midline, leftSign);
        }

        Pair withLeftTargetOnCorrectSide() {
            return withLeftTarget(290, 130);
        }

        Pair withLeftTarget(final double x, final double y) {
            final var request = leftState.draft().orElseThrow();
            final var target = transform(new Point2D(x, y), 0, 0);
            final var matches = request.matches().stream().map(match -> match.id().equals("left-seam")
                    ? match.withTissuePoint(target) : match).toList();
            return new Pair(state(request.withMatches(matches), leftState.manuallyEditedTargetIds()),
                    rightState, correctContourPoint, rightTarget, midline, leftSign);
        }

        Pair withRightTarget(final double x, final double y) {
            final var request = rightState.draft().orElseThrow();
            final var target = transform(new Point2D(x, y), 0, 0);
            final var matches = request.matches().stream().map(match -> match.id().equals("right-seam")
                    ? match.withTissuePoint(target) : match).toList();
            return new Pair(leftState, state(request.withMatches(matches), rightState.manuallyEditedTargetIds()),
                    correctContourPoint, rightTarget, midline, leftSign);
        }

        Pair withCoincidentTargets() {
            final Point2D target = transform(new Point2D(300, 130), 0, 0);
            final var leftRequest = leftState.draft().orElseThrow();
            final var rightRequest = rightState.draft().orElseThrow();
            return new Pair(
                    state(leftRequest.withMatches(leftRequest.matches().stream()
                            .map(match -> match.id().equals("left-seam")
                                    ? match.withTissuePoint(target) : match).toList()),
                            leftState.manuallyEditedTargetIds()),
                    state(rightRequest.withMatches(rightRequest.matches().stream()
                            .map(match -> match.id().equals("right-seam")
                                    ? match.withTissuePoint(target) : match).toList()),
                            rightState.manuallyEditedTargetIds()),
                    correctContourPoint, rightTarget, midline, leftSign);
        }

        Pair withNonSeamCrossing() {
            final var request = leftState.draft().orElseThrow();
            final var matches = request.matches().stream().map(match -> match.id().equals("left-middle")
                    ? match.withTissuePoint(transform(new Point2D(304, 300), 0, 0)) : match).toList();
            return new Pair(state(request.withMatches(matches), leftState.manuallyEditedTargetIds()),
                    rightState, correctContourPoint, rightTarget, midline, leftSign)
                    .withRightTarget(315, 130);
        }
    }
}
