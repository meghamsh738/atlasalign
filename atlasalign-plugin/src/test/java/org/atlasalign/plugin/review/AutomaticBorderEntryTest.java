package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import org.atlasalign.application.*;
import org.atlasalign.application.manual.*;
import org.atlasalign.core.BinaryMask;
import org.junit.jupiter.api.Test;

class AutomaticBorderEntryTest {
    @Test void restoringBorderUiDoesNotStartFittingBeforeOrAfterThePlaneLoads() throws Exception {
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
            final var session = new AlignmentReviewSession(basis);
            final var pending = new java.util.ArrayList<Runnable>();
            try (final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                    ReviewPluginFixtures::plane,
                    () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                    pending::add, Runnable::run)) {
                final var panel = new SwingReviewPanel(controller);
                controller.attach(panel);
                final var d = org.atlasalign.plugin.project.ReviewUiState.defaults();
                final var saved = new org.atlasalign.plugin.project.ReviewUiState(
                        ReviewWorkflowStage.BORDER, ReviewCanvas.InteractionTool.BORDER,
                        d.comparison(), d.viewport(), d.landmarkLabels(), d.deformationGrid(),
                        d.displacementLines(), d.singleTissuePane(), d.selectedGuideArgb(), d.dimGuideArgb(),
                        d.regionStrokeWidth(), d.overlayOpacity(), d.aspectRatioLocked(), d.outerBoundariesOnly(),
                        d.activeSide(), d.selectedRegionId(), d.showAtlasAnatomy(), d.placementTool());
                final var before = session.state().content();
                assertFalse(pending.isEmpty(), "Atlas plane must still be waiting to load");
                panel.restoreProjectUi(saved);
                assertEquals(ReviewWorkflowStage.BORDER, panel.captureProjectUi().stage());
                assertFalse(controller.boundaryWarpState().loading());
                assertTrue(controller.boundaryWarpState().drafts().isEmpty());
                while (!pending.isEmpty()) pending.remove(0).run();
                assertEquals(before, session.state().content());
                assertEquals(0, session.state().contentRevision());
                assertTrue(controller.boundaryWarpState().drafts().isEmpty());
                assertFalse(controller.canApplyBoundaryWarp());
            }
        });
    }

    @Test void entrySnapsBothSidesAndLeavesInstallationExplicit() {
        final boolean[] pixels = new boolean[100 * 80];
        for (int y = 8; y < 56; y++) for (int x = 12; x < 80; x++) pixels[y * 100 + x] = true;
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(BinaryMask.fromBooleans(100, 80, pixels));
        final var session = new AlignmentReviewSession(basis);
        try (final var controller = new ReviewController(session, ReviewPluginFixtures.preview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run)) {
            controller.attach(new ReviewView() {
                public void render(ReviewViewModel model) { }
                public void showError(String title, String message) { fail(title + ": " + message); }
                public void reviewClosed() { }
            });
            final var before = session.state().content();
            controller.previewBoundaryWarpOnEntry(ManualHemisphereWarp2D.AtlasSide.LEFT, 24, false);
            assertEquals(before, session.state().content(), "Entering Border cannot install geometry");
            assertEquals(0, session.state().contentRevision());
            assertTrue(controller.canApplyBoundaryWarp(), controller.boundaryWarpState().message().orElse("no status"));
            for (final var request : controller.boundaryWarpState().drafts()) {
                assertEquals(24, request.matches().size());
                assertTrue(request.matches().stream().allMatch(BoundaryFitMatch::included));
                assertTrue(request.matches().stream().anyMatch(match -> match.atlasPreviewPoint().y() > 55),
                        "Lower rim must contain generated points on each side");
            }
            final var first = controller.boundaryWarpState().draft().orElseThrow().matches().get(4);
            controller.completeBoundaryWarpMatch(first.id(), first.tissuePreviewPoint());
            assertFalse(controller.canApplyBoundaryWarp());
            assertTrue(controller.boundaryWarpState().primary().dirty());
            assertTrue(controller.boundaryWarpState().secondary().dirty());
            assertTrue(controller.boundaryWarpState().secondary().candidate().isEmpty());
            final var manualDrafts = controller.boundaryWarpState().drafts();
            controller.previewBoundaryWarpOnEntry(ManualHemisphereWarp2D.AtlasSide.LEFT, 24, false);
            assertEquals(manualDrafts, controller.boundaryWarpState().drafts(),
                    "Returning to Border must retain every existing target and identity");
            assertFalse(controller.canApplyBoundaryWarp(),
                    "Returning to a manual draft cannot recalculate it or enable Apply");
            controller.calculateBoundaryWarpPreview();
            assertTrue(controller.canApplyBoundaryWarp(), controller.boundaryWarpState().message().orElse("no status"));
            assertTrue(controller.boundaryWarpState().primary().manuallyEditedTargetIds().contains(first.id()));
            controller.applyBoundaryWarp();
            final var applied = session.state().content();
            assertEquals(1, session.state().contentRevision());
            assertTrue(applied.hemisphereWarp().isPresent());
            assertFalse(controller.canAutoFitToSection());
            controller.undo();
            assertEquals(before, session.state().content());
            controller.redo();
            assertEquals(applied, session.state().content());
            assertEquals(basis.sourceSnapshot(), session.state().basis().sourceSnapshot());
        }
    }
}
