package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.atlasalign.application.*;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

/** Automatic placement is explicit review state, with exact reopen and Undo semantics. */
class AutomaticSetupWorkflowTest {
    private static final ReviewView SILENT = new ReviewView() {
        @Override public void render(ReviewViewModel model) { }
        @Override public void showError(String title, String message) { fail(title + ": " + message); }
        @Override public void reviewClosed() { }
    };

    private static ReviewController controller(AlignmentReviewSession session) {
        final var basis = session.state().basis();
        final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        controller.attach(SILENT);
        return controller;
    }

    @Test void newManualReviewFitsOnceAndManualPlacementSuspendsRefitting() {
        final var session = AlignmentReviewSession.forNewReview(ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final var source = session.state().basis().sourceSnapshot();
        try (final var controller = controller(session)) {
            assertEquals(SetupPlacementMode.AUTOMATIC, session.state().content().setupPlacementMode());
            assertTrue(controller.setupFitStatus().startsWith("Auto-fit complete"), controller.setupFitStatus());
            assertEquals(1, session.state().contentRevision());
            final var fitted = session.state().content();
            controller.translate(1, 0);
            assertEquals(SetupPlacementMode.MANUAL, session.state().content().setupPlacementMode());
            final long beforePlane = session.state().contentRevision();
            controller.setCoronalLevel(241);
            assertEquals(beforePlane + 1, session.state().contentRevision());
            controller.autoFitToSection();
            assertEquals(SetupPlacementMode.AUTOMATIC, session.state().content().setupPlacementMode());
            final long beforeAutomaticPlane = session.state().contentRevision();
            controller.setCoronalLevel(242);
            assertEquals(beforeAutomaticPlane + 2, session.state().contentRevision());
            assertEquals(source, session.state().basis().sourceSnapshot());
            assertEquals(fitted.orientation(), session.state().content().orientation());
            assertEquals(fitted.atlasPlaneTilt(), session.state().content().atlasPlaneTilt());
        }
    }

    @Test void automaticStateAndPlacementReopenWithoutRefitting() {
        final var original = AlignmentReviewSession.forNewReview(ReviewPluginFixtures.segmentedScaledAtlasBasis());
        try (final var controller = controller(original)) {
            assertTrue(controller.setupFitStatus().startsWith("Auto-fit complete"), controller.setupFitStatus());
        }
        final var checkpoint = original.checkpoint();
        final var reopened = AlignmentReviewSession.restore(checkpoint,
                new ReviewAcceptanceVerification(checkpoint.basis().sourceSnapshot(), checkpoint.basis().atlas()));
        try (final var controller = controller(reopened)) {
            assertEquals(checkpoint.content(), reopened.state().content());
            assertEquals(checkpoint.contentRevision(), reopened.state().contentRevision());
            assertFalse(controller.setupFitRunning());
        }
    }

    @Test void manualPolygonCompletesDeferredFitAndUndoRestoresAutomation() {
        final var session = new AlignmentReviewSession(ReviewPluginFixtures.scaledAtlasBasis());
        try (final var controller = controller(session)) {
            controller.autoFitToSection();
            assertEquals(0, session.state().contentRevision());
            assertTrue(controller.setupFitStatus().contains("Draw a section outline"));
            controller.replaceTissueSupportWithPolygon(List.of(new Point2D(8, 9), new Point2D(91, 12),
                    new Point2D(84, 72), new Point2D(13, 69)));
            assertTrue(controller.setupFitStatus().startsWith("Auto-fit complete"), controller.setupFitStatus());
            final var fitted = session.state().content();
            assertEquals(SetupPlacementMode.AUTOMATIC, fitted.setupPlacementMode());
            controller.translate(1, 0);
            assertEquals(SetupPlacementMode.MANUAL, session.state().content().setupPlacementMode());
            controller.undo();
            assertEquals(fitted, session.state().content());
            controller.redo();
            assertEquals(SetupPlacementMode.MANUAL, session.state().content().setupPlacementMode());
        }
    }

    @Test void fullHalfAndDisjoinedFitsPreserveBothOrientationChoices() {
        for (final var mode : ReviewSectionMode.values()) {
            for (final var orientation : List.of(AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT,
                    AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_RIGHT)) {
                final boolean[] pixels = new boolean[100 * 80];
                for (int y = 12; y < 68; y++) for (int x = 6; x < 94; x++)
                    if (mode != ReviewSectionMode.DISJOINED || x < 43 || x > 57) pixels[y * 100 + x] = true;
                final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                        org.atlasalign.core.BinaryMask.fromBooleans(100, 80, pixels));
                final var session = new AlignmentReviewSession(basis);
                if (mode != ReviewSectionMode.FULL) session.apply(new ReviewEdit.SetReviewSectionMode(mode));
                if (orientation.reflected()) session.apply(new ReviewEdit.SetAtlasOrientation(orientation));
                if (mode == ReviewSectionMode.HALF)
                    session.apply(new ReviewEdit.SetObservedHemisphere(ObservedAnatomicalHemisphere.LEFT));
                try (final var controller = controller(session)) {
                    final long revision = session.state().contentRevision();
                    controller.autoFitToSection();
                    assertTrue(controller.setupFitStatus().startsWith("Auto-fit complete"),
                            mode + " " + orientation + ": " + controller.setupFitStatus());
                    assertEquals(revision + 1, session.state().contentRevision());
                    assertEquals(orientation, session.state().content().orientation());
                    assertEquals(mode, session.state().content().reviewSectionMode());
                    if (mode == ReviewSectionMode.DISJOINED) {
                        final var right = session.state().content().manualSidePlacement().atlasRight();
                        controller.translateManualSide(org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide.LEFT, 1, 0);
                        assertEquals(right, session.state().content().manualSidePlacement().atlasRight());
                        assertEquals(SetupPlacementMode.MANUAL, session.state().content().setupPlacementMode());
                    }
                    if (mode == ReviewSectionMode.HALF)
                        assertEquals(ObservedAnatomicalHemisphere.LEFT, session.state().content().observedHemisphere());
                }
            }
        }
    }

    @Test void disjoinedFitKeepsNearbyDebrisFromReplacingEitherHemisphere() {
        final int width = 100;
        final int height = 80;
        final boolean[] pixels = new boolean[width * height];
        for (int y = 12; y < 68; y++) {
            for (int x = 6; x < 43; x++) pixels[y * width + x] = true;
            for (int x = 58; x < 95; x++) pixels[y * width + x] = true;
        }
        // The small middle fragment is closer to the rough left placement
        // than the actual left hemisphere, as can happen with segmentation
        // debris in a broken section.
        for (int y = 34; y < 46; y++)
            for (int x = 46; x < 52; x++) pixels[y * width + x] = true;

        final var support = org.atlasalign.core.BinaryMask.fromBooleans(
                width, height, pixels);
        final var paired = SetupOutlineFitting.matchDisjoinedComponents(
                support, new Point2D(49, 40), new Point2D(77, 40));

        assertEquals(37 * 56, paired.tissueForAtlasLeft().foregroundCount());
        assertEquals(37 * 56, paired.tissueForAtlasRight().foregroundCount());
        assertTrue(paired.tissueForAtlasLeft().contains(20, 40));
        assertTrue(paired.tissueForAtlasRight().contains(80, 40));
        assertFalse(paired.tissueForAtlasLeft().contains(49, 40));
        assertFalse(paired.tissueForAtlasRight().contains(49, 40));
    }

    @Test void disjoinedAutoFitInstallsBothMajorPiecePlacementsTogether() {
        final int width = 100;
        final int height = 80;
        final boolean[] pixels = new boolean[width * height];
        for (int y = 12; y < 68; y++) {
            for (int x = 6; x < 43; x++) pixels[y * width + x] = true;
            for (int x = 58; x < 95; x++) pixels[y * width + x] = true;
        }
        for (int y = 34; y < 46; y++)
            for (int x = 46; x < 52; x++) pixels[y * width + x] = true;
        final var mask = org.atlasalign.core.BinaryMask.fromBooleans(
                width, height, pixels);
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(mask);
        final var session = new AlignmentReviewSession(basis);
        session.apply(new ReviewEdit.SetReviewSectionMode(
                ReviewSectionMode.DISJOINED));
        try (final var controller = controller(session)) {
            final var before = session.state().content().manualSidePlacement();
            controller.autoFitToSection();
            assertTrue(controller.setupFitStatus().startsWith("Auto-fit complete"),
                    controller.setupFitStatus());
            final var after = session.state().content().manualSidePlacement();
            assertNotEquals(before.atlasLeft(), after.atlasLeft());
            assertNotEquals(before.atlasRight(), after.atlasRight());
            assertEquals(SetupPlacementMode.AUTOMATIC,
                    session.state().content().setupPlacementMode());
        }
    }

    @Test void cancellingQueuedSetupFitKeepsTheOriginalPlacement() {
        final var session = new AlignmentReviewSession(ReviewPluginFixtures.segmentedScaledAtlasBasis());
        final var queue = new java.util.ArrayDeque<Runnable>();
        final var basis = session.state().basis();
        try (final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                queue::add, Runnable::run)) {
            controller.attach(SILENT);
            while (!queue.isEmpty()) queue.remove().run();
            final var before = session.state().content();
            controller.autoFitToSection();
            assertTrue(controller.setupFitRunning());
            controller.cancelSetupAutoFit();
            while (!queue.isEmpty()) queue.remove().run();
            assertEquals(before, session.state().content());
            assertEquals(0, session.state().contentRevision());
        }
    }
}
