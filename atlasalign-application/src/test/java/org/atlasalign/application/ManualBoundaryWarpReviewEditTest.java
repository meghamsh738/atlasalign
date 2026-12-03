package org.atlasalign.application;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.atlasalign.application.manual.BoundaryWarpSolver;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;
import org.atlasalign.application.manual.ManualWarpControl;
import org.atlasalign.application.manual.ManualWarpControlOrigin;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class ManualBoundaryWarpReviewEditTest {

    private static final String INPUT_HASH = "b".repeat(64);

    @Test
    void includedBorderControlsCannotBeUnanchored() {
        final var session =
                new AlignmentReviewSession(ReviewTestFixtures.basis(SectionGeometry.FULL));
        final var controls = borderControls();
        final var before = session.state();
        final var field =
                ManualHemisphereWarp2D.fitConstrained(
                        java.util.Optional.empty(),
                        controls,
                        new org.atlasalign.application.manual.ManualWarpConstraints(
                                java.util.Set.of(), List.of(), java.util.Set.of()),
                        before.content().orientation(),
                        before.content().reviewSectionMode(),
                        new ManualHemisphereWarp2D.MidlineSegment(
                                new Point2D(49.5, 0), new Point2D(49.5, 79)),
                        100,
                        80);
        org.junit.jupiter.api.Assertions.assertThrows(
                IllegalArgumentException.class,
                () ->
                        session.apply(
                                new ReviewEdit.ApplyManualBoundaryWarp(
                                        ManualHemisphereWarp2D.AtlasSide.LEFT,
                                        BoundaryWarpSolver.GROUP_ID,
                                        controls,
                                        ManualWarpPrecondition.capture(before),
                                        field,
                                        field.algorithmRevision(),
                                        INPUT_HASH)));
        assertEquals(before, session.state());
    }

    @Test
    void appliedBorderGroupIsOneManualOnlyRevisionWithExactUndoRedo() {
        final AlignmentReviewBasis basis = ReviewTestFixtures.basis(
                SectionGeometry.FULL);
        final AlignmentReviewSession session =
                new AlignmentReviewSession(basis);
        final AlignmentReviewContent before = session.state().content();
        final ReviewConfidenceReport confidenceBefore = session.confidence();
        final List<ManualWarpControl> controls = borderControls();
        final ManualWarpPrecondition precondition =
                ManualWarpPrecondition.capture(session.state());
        final ManualHemisphereWarp2D field = ManualHemisphereWarp2D.fit(
                controls, before.orientation(), before.reviewSectionMode(),
                new ManualHemisphereWarp2D.MidlineSegment(
                        new Point2D(49.5, 0), new Point2D(49.5, 79)),
                100, 80);

        session.apply(new ReviewEdit.ApplyManualBoundaryWarp(
                ManualHemisphereWarp2D.AtlasSide.LEFT,
                BoundaryWarpSolver.GROUP_ID, controls, precondition, field,
                BoundaryWarpSolver.SOLVER_REVISION, INPUT_HASH));

        final AlignmentReviewContent applied = session.state().content();
        assertEquals(1, session.state().contentRevision());
        assertEquals(ReviewOperation.APPLY_MANUAL_BOUNDARY_WARP,
                session.auditTrail().get(0).operation());
        assertTrue(session.auditTrail().get(0).description()
                .contains("manual geometry only, confidence unchanged"));
        assertEquals(controls, applied.hemisphereWarp()
                .orElseThrow().controls());
        assertTrue(applied.landmarks().isEmpty());
        assertEquals(before.coronalLevel(), applied.coronalLevel());
        assertEquals(before.atlasPlaneTilt(), applied.atlasPlaneTilt());
        assertEquals(before.orientation(), applied.orientation());
        assertEquals(before.observedHemisphere(),
                applied.observedHemisphere());
        assertEquals(confidenceBefore.category(),
                session.confidence().category());
        assertEquals(confidenceBefore.reasons(),
                session.confidence().reasons());
        assertTrue(session.state().activeLandmarkResiduals().isEmpty());

        assertTrue(session.undo());
        assertEquals(before, session.state().content());
        assertTrue(session.redo());
        assertEquals(applied, session.state().content());
    }

    @Test
    void staleBorderApplyInstallsNoRevisionOrAuditEntry() {
        final AlignmentReviewBasis basis = ReviewTestFixtures.basis(
                SectionGeometry.FULL);
        final AlignmentReviewSession session =
                new AlignmentReviewSession(basis);
        final List<ManualWarpControl> controls = borderControls();
        final ManualWarpPrecondition captured =
                ManualWarpPrecondition.capture(session.state());
        final long capturedRevision = session.state().contentRevision();
        final ManualHemisphereWarp2D field = ManualHemisphereWarp2D.fit(
                controls, session.state().content().orientation(),
                ReviewSectionMode.FULL,
                new ManualHemisphereWarp2D.MidlineSegment(
                        new Point2D(49.5, 0), new Point2D(49.5, 79)),
                100, 80);
        session.apply(new ReviewEdit.SetAtlasPlaneTilt(
                new AtlasPlaneTilt(1, 0)));
        final AlignmentReviewContent changed = session.state().content();
        final int auditSize = session.auditTrail().size();

        assertFalse(session.applyIfCurrentRevision(capturedRevision,
                new ReviewEdit.ApplyManualBoundaryWarp(
                        ManualHemisphereWarp2D.AtlasSide.LEFT,
                        BoundaryWarpSolver.GROUP_ID, controls, captured,
                        field, BoundaryWarpSolver.SOLVER_REVISION,
                        INPUT_HASH)));

        assertEquals(changed, session.state().content());
        assertEquals(auditSize, session.auditTrail().size());
    }

    @Test
    void eitherSideFailureLeavesCompoundApplyWithoutHistoryOrPartialInstallation() {
        final var session = new AlignmentReviewSession(ReviewTestFixtures.basis(SectionGeometry.FULL));
        final var before = session.state();
        final var left = borderControls();
        final var right = left.stream().map(control -> new ManualWarpControl("right-" + control.id(),
                ManualHemisphereWarp2D.AtlasSide.RIGHT, control.origin(), control.groupId(),
                new Point2D(99 - control.sourcePoint().x(), control.sourcePoint().y()),
                new Point2D(99 - control.targetPoint().x(), control.targetPoint().y()))).toList();
        final var midline = new ManualHemisphereWarp2D.MidlineSegment(new Point2D(49.5, 0), new Point2D(49.5, 79));
        final var leftWarp = ManualHemisphereWarp2D.fit(left, before.content().orientation(), ReviewSectionMode.FULL, midline, 100, 80);
        final var rightWarp = ManualHemisphereWarp2D.fit(right, before.content().orientation(), ReviewSectionMode.FULL, midline, 100, 80);
        final var precondition = ManualWarpPrecondition.capture(before);
        final var first = new ReviewEdit.ApplyManualBoundaryWarp(ManualHemisphereWarp2D.AtlasSide.LEFT,
                BoundaryWarpSolver.GROUP_ID, left, precondition, leftWarp, BoundaryWarpSolver.SOLVER_REVISION, INPUT_HASH);
        final var second = new ReviewEdit.ApplyManualBoundaryWarp(ManualHemisphereWarp2D.AtlasSide.RIGHT,
                BoundaryWarpSolver.GROUP_ID, right, precondition, rightWarp, BoundaryWarpSolver.SOLVER_REVISION, INPUT_HASH);
        // First reduction succeeds locally; second intentionally has the unstaged precondition.
        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() -> first.apply(before.content(), before.basis()));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> session.apply(new ReviewEdit.ApplyManualBoundaryWarps(List.of(first, second))));
        assertEquals(before, session.state());
        assertTrue(session.auditTrail().isEmpty());
        assertFalse(session.undo());
    }

    private static List<ManualWarpControl> borderControls() {
        final List<Point2D> sources = List.of(
                new Point2D(22, 10), new Point2D(10, 25),
                new Point2D(8, 50), new Point2D(25, 68),
                new Point2D(42, 55), new Point2D(40, 22));
        final List<ManualWarpControl> result = new ArrayList<>();
        for (int index = 0; index < sources.size(); index++) {
            result.add(new ManualWarpControl("border-" + index,
                    ManualHemisphereWarp2D.AtlasSide.LEFT,
                    ManualWarpControlOrigin.ATLAS_TISSUE_BOUNDARY_PAIR,
                    BoundaryWarpSolver.GROUP_ID,
                    sources.get(index), sources.get(index)));
        }
        return List.copyOf(result);
    }
}
