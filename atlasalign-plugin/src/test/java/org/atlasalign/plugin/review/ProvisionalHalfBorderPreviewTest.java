package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import java.util.ArrayDeque;
import java.util.Optional;
import org.atlasalign.application.AlignmentReviewBasis;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.BaselineRegistrationProposal;
import org.atlasalign.application.HalfAtlasCoverage;
import org.atlasalign.application.InitialPlaneProposal;
import org.atlasalign.application.InitialPlaneSource;
import org.atlasalign.application.ManualFallbackReason;
import org.atlasalign.application.ObservedAnatomicalHemisphere;
import org.atlasalign.application.RegistrationObjectiveMode;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.application.ReviewSectionMode;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.application.manual.BoundaryFitMatch;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.core.BinaryMask;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

final class ProvisionalHalfBorderPreviewTest {
    @Test
    void snapAndWarpPreviewsOnlyTheVisibleSideAndWaitsForApplyEvenWithAllDotsIncluded() {
        final AlignmentReviewBasis basis = provisionalLeftHalf();
        final var session = AlignmentReviewSession.forNewReview(basis);
        final var worker = new ArrayDeque<Runnable>();
        try (var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, worker::addLast, Runnable::run, () -> {})) {
            controller.attach(new ReviewView() {
                @Override public void render(final ReviewViewModel model) {}
                @Override public void showError(final String title, final String message) { fail(title + ": " + message); }
                @Override public void reviewClosed() {}
            });

            final var before = session.state();
            assertEquals(ReviewSectionMode.HALF, before.content().reviewSectionMode());
            assertEquals(HalfAtlasCoverage.VISIBLE_SIDE_ONLY, before.content().halfAtlasCoverage());
            assertEquals(ObservedAnatomicalHemisphere.UNSURE, before.observedAnatomicalHemisphere());
            assertFalse(before.includesAtlasPoint(new Point2D(350, 100)));
            assertTrue(worker.isEmpty());

            controller.snapAndWarpToTissueBorder(AtlasSide.RIGHT, 8, false);
            assertEquals(1, worker.size());
            worker.removeFirst().run();

            final var prepared = controller.boundaryWarpState();
            assertEquals(1, prepared.drafts().size(), prepared.message().orElse(""));
            final var draft = prepared.drafts().get(0);
            assertEquals(AtlasSide.LEFT, draft.targetSide());
            assertTrue(draft.matches().stream().allMatch(BoundaryFitMatch::included),
                    "This fixture exercises the preview requirement even without automatic omissions");
            assertFalse(controller.canApplyBoundaryWarp());
            assertEquals(before, session.state());
            assertEquals(1, worker.size(), "Preparation must hand off to a separate preview calculation");

            worker.removeFirst().run();
            assertTrue(controller.canApplyBoundaryWarp(), controller.boundaryWarpState().message().orElse(""));
            assertEquals(before, session.state(), "A validated provisional-half preview still needs Apply");

            controller.applyBoundaryWarp();
            assertEquals(1, session.state().contentRevision());
            assertTrue(session.state().content().hemisphereWarp().isPresent());
            assertTrue(session.state().content().hemisphereWarp().orElseThrow().controls().stream()
                    .allMatch(control -> control.atlasSide() == AtlasSide.LEFT));
            assertEquals(ObservedAnatomicalHemisphere.UNSURE, session.state().observedAnatomicalHemisphere());
        }
    }

    private static AlignmentReviewBasis provisionalLeftHalf() {
        final boolean[] pixels = new boolean[100 * 80];
        for (int y = 10; y < 58; y++) {
            for (int x = 12; x < 46; x++) {
                pixels[y * 100 + x] = true;
            }
        }
        final var fixture = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                SectionGeometry.IMAGE_LEFT_HALF, BinaryMask.fromBooleans(100, 80, pixels));
        final var baseline = fixture.proposal();
        final var provisional = new BaselineRegistrationProposal(
                baseline.coronalLevel(), baseline.geometry(), baseline.similarity(), baseline.affine(),
                RegistrationObjectiveMode.PROVISIONAL_HALF_OUTLINE, baseline.similarityDice(), baseline.affineDice());
        final var fallback = new InitialPlaneProposal(baseline.coronalLevel(), InitialPlaneSource.MANUAL_FALLBACK,
                Optional.empty(), Optional.of(ManualFallbackReason.VIRTUAL_HALF_PREPARATION_MANUAL_REQUIRED),
                Optional.of("Use the supplied level for this provisional Half review."));
        return new AlignmentReviewBasis(provisional, Optional.of(fallback), fixture.segmentation(),
                fixture.sourceSnapshot(), fixture.atlas(), fixture.syntheticPixelPolicy(),
                fixture.inferencePreparationProvenance(), fixture.previewDimensions());
    }
}
