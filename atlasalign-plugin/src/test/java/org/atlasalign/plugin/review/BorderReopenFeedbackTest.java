package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Component;
import java.awt.Container;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import javax.swing.AbstractButton;
import javax.swing.JLabel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.application.roi.ManualRoiFootprint;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.roi.RoiPartOperation;
import org.atlasalign.core.Point2D;
import org.atlasalign.plugin.project.ReviewBorderDraftSnapshot;
import org.atlasalign.plugin.project.ReviewProject;
import org.atlasalign.plugin.project.ReviewProjectStore;
import org.atlasalign.plugin.project.ReviewUiState;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BorderReopenFeedbackTest {
    static { System.setProperty("java.awt.headless", "true"); }

    @TempDir Path temporary;

    @Test
    void archivedRecheckFlagDoesNotAskToRecalculateSavedAlignmentOrChangeRois() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var original = controller(new AlignmentReviewSession(
                    matchingBasis()), Runnable::run)) {
                final var originalPanel = new SwingReviewPanel(original);
                original.attach(originalPanel);
                original.replaceInteriorGridControlsForSupportedSides(4);
                original.startBoundaryWarp(AtlasSide.LEFT, 8, false);
                final var draft = original.snapshotBoundaryWarpDraft().orElseThrow();
                final var archived = new ReviewBorderDraftSnapshot(draft.checkpointContentRevision(),
                        draft.sourceHash(), draft.atlasHash(), Optional.empty(), draft.active(), true);
                final var rois = originalPanel.manualRoiSessionForTests();
                rois.newPolygon("S40 C2 DG", ReviewerRoiSide.BILATERAL, RoiPartOperation.ADD);
                rectangle(rois, 8, 8, 28, 28);
                rois.addPart(RoiPartOperation.ADD);
                rectangle(rois, 35, 35, 42, 42);
                rois.addPart(RoiPartOperation.SUBTRACT);
                rectangle(rois, 12, 12, 16, 16);
                rois.newPolygon("S40 C2 CTX", ReviewerRoiSide.LEFT, RoiPartOperation.ADD);
                rectangle(rois, 45, 8, 55, 20);
                originalPanel.restoreProjectUi(ui(ReviewWorkflowStage.INTERIOR));
                final var basis = original.checkpoint().basis();
                final var project = new ReviewProject(
                        new ReviewProject.SourceReference("S40.tif", Optional.empty()), "/verified/atlas",
                        original.checkpoint(), original.registrationInput(), original.displaySettings(),
                        original.exportSelection(), rois.snapshot(), originalPanel.captureProjectUi(),
                        Optional.empty(), Optional.of(archived));
                final var store = new ReviewProjectStore();
                final Path file = temporary.resolve("saved-S40.atlasalign.json");
                store.save(file, project);
                final byte[] savedBytes = store.read(file);
                final var verification = new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas());
                final var restored = store.restore(savedBytes, verification);
                final var reopenedSession = AlignmentReviewSession.restore(restored.alignment(), verification);
                final var savedRois = restored.rois();
                final var reopenedRois = ReviewerRoiSession.restore(savedRois.sectionId(), savedRois.sourceWidth(),
                        savedRois.sourceHeight(), savedRois.rois(), savedRois.activeRoiId(), savedRois.activePartId(),
                        savedRois.revision());
                final var manualCalculations = new AtomicInteger();
                try (var reopened = controller(reopenedSession, task -> {
                    manualCalculations.incrementAndGet();
                    fail("Reopening or restoring a stage must not calculate an alignment");
                })) {
                    reopened.restoreBoundaryWarpDraft(restored.borderDraft().orElseThrow());
                    final var panel = new SwingReviewPanel(reopened);
                    panel.restoreProjectUi(restored.ui());
                    reopened.attach(panel);
                    for (final var stage : List.of(ReviewWorkflowStage.INTERIOR,
                            ReviewWorkflowStage.STRUCTURE, ReviewWorkflowStage.ACCEPT_EXPORT)) {
                        panel.restoreProjectUi(ui(stage));
                        assertNoPreviewPrompt(panel);
                        assertEquals(project.alignment().content(), reopened.checkpoint().content());
                    }
                    assertTrue(reopened.checkpoint().content().hemisphereWarp().isPresent());
                    assertEquals(project.alignment().content().hemisphereWarp().orElseThrow().snapshot(),
                            reopened.checkpoint().content().hemisphereWarp().orElseThrow().snapshot());
                    assertTrue(reopened.archivedBoundaryWarpDraft().active(), "Archived points must remain available");
                    assertFalse(reopened.boundaryWarpState().active());
                    assertEquals(0, manualCalculations.get());
                    assertEquals(project.rois(), reopenedRois.snapshot());
                    for (int i = 0; i < project.rois().rois().size(); i++) {
                        final var expected = ManualRoiFootprint.rasterize(project.rois().rois().get(i),
                                savedRois.sourceWidth(), savedRois.sourceHeight());
                        final var actual = ManualRoiFootprint.rasterize(reopenedRois.snapshot().rois().get(i),
                                savedRois.sourceWidth(), savedRois.sourceHeight());
                        assertEquals(expected.bounds(), actual.bounds());
                        assertArrayEquals(expected.maskBytes(), actual.maskBytes());
                    }
                    assertArrayEquals(savedBytes, Files.readAllBytes(file), "Opening must not rewrite the saved file");
                }
            } catch (java.io.IOException error) {
                throw new java.io.UncheckedIOException(error);
            }
        });
    }

    @Test
    void reopenedPendingDraftPromptsOnlyInBorderAndSuccessfulPreviewClearsThePrompt() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var original = controller(new AlignmentReviewSession(
                    matchingBasis()), Runnable::run)) {
                original.attach(new SwingReviewPanel(original));
                original.startBoundaryWarp(AtlasSide.LEFT, 4, false);
                original.resetBoundaryWarpRequestedMoves();
                final var saved = original.snapshotBoundaryWarpDraft().orElseThrow();
                for (final boolean recheck : new boolean[] {false, true}) {
                    final var snapshot = new ReviewBorderDraftSnapshot(saved.checkpointContentRevision(),
                            saved.sourceHash(), saved.atlasHash(), saved.active(), saved.previous(), recheck);
                    final var state = original.checkpoint();
                    final var verification = new ReviewAcceptanceVerification(state.basis().sourceSnapshot(), state.basis().atlas());
                    try (var reopened = controller(AlignmentReviewSession.restore(state, verification), Runnable::run)) {
                        reopened.restoreBoundaryWarpDraft(snapshot);
                        final var panel = new SwingReviewPanel(reopened);
                        panel.restoreProjectUi(ui(ReviewWorkflowStage.STRUCTURE));
                        reopened.attach(panel);
                        assertNoPreviewPrompt(panel);
                        panel.restoreProjectUi(ui(ReviewWorkflowStage.BORDER));
                        assertPreviewPrompt(panel);
                        assertFalse(((AbstractButton) named(panel, "applyBoundaryWarp")).isEnabled());
                        assertFalse(reopened.canApplyBoundaryWarp());
                        assertEquals(state.content(), reopened.checkpoint().content());
                        reopened.calculateBoundaryWarpPreview();
                        assertTrue(reopened.canApplyBoundaryWarp(), reopened.boundaryWarpState().message().orElse(""));
                        assertNoPreviewPrompt(panel);
                        assertEquals(state.content(), reopened.checkpoint().content(), "Preview must not apply geometry");
                    }
                }
            }
        });
    }

    @Test
    void automaticApplyAndReopenDoNotCallInstalledHandlesUnappliedEdits() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try (var controller = controller(new AlignmentReviewSession(matchingBasis()), Runnable::run)) {
                final var panel = new SwingReviewPanel(controller);
                panel.restoreProjectUi(ui(ReviewWorkflowStage.BORDER));
                controller.attach(panel);
                controller.snapAndWarpToTissueBorder(AtlasSide.LEFT, 8, false);
                assertTrue(controller.checkpoint().content().hemisphereWarp().isPresent(),
                        controller.boundaryWarpState().message().orElse("No result"));
                assertNoPreviewPrompt(panel);
                assertFalse(controller.canApplyBoundaryWarp(), "A committed result cannot be applied twice");
                final var draft = controller.snapshotBoundaryWarpDraft().orElseThrow();
                controller.discardBoundaryWarpDraft();
                controller.restoreBoundaryWarpDraft(draft);
                assertNoPreviewPrompt(panel);
                final var before = controller.checkpoint().content();
                final var match = controller.boundaryWarpState().draft().orElseThrow().matches().get(1);
                controller.completeBoundaryWarpMatch(match.id(), new Point2D(
                        match.tissuePreviewPoint().x() + 1, match.tissuePreviewPoint().y()));
                assertPreviewPrompt(panel);
                assertFalse(controller.canApplyBoundaryWarp());
                assertEquals(before, controller.checkpoint().content());
            }
        });
    }

    @Test
    void cancelledBorderPreviewKeepsThePromptAndLateCompletionCannotChangeAlignment() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var work = new ArrayDeque<Runnable>();
            try (var controller = controller(new AlignmentReviewSession(
                    matchingBasis()), work::add)) {
                final var panel = new SwingReviewPanel(controller);
                panel.restoreProjectUi(ui(ReviewWorkflowStage.BORDER));
                controller.attach(panel);
                controller.startBoundaryWarp(AtlasSide.LEFT, 8, false);
                while (!work.isEmpty()) work.remove().run();
                final var before = controller.checkpoint().content();
                controller.calculateBoundaryWarpPreview();
                assertTrue(controller.boundaryWarpState().loading());
                assertNoPreviewPrompt(panel);
                controller.cancelBoundaryWarp();
                assertPreviewPrompt(panel);
                while (!work.isEmpty()) work.remove().run();
                assertEquals(before, controller.checkpoint().content());
                assertFalse(controller.canApplyBoundaryWarp());
                assertPreviewPrompt(panel);
                controller.cancelBoundaryWarp();
                assertNoPreviewPrompt(panel);
            }
        });
    }

    private static ReviewController controller(AlignmentReviewSession session, Executor worker) {
        final var basis = session.state().basis();
        return new ReviewController(session, ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, worker, Runnable::run, () -> {});
    }

    private static org.atlasalign.application.AlignmentReviewBasis matchingBasis() {
        final boolean[] tissue = new boolean[100 * 80];
        for (int y = 8; y <= 56; y++) for (int x = 12; x <= 80; x++) tissue[y * 100 + x] = true;
        return ReviewPluginFixtures.scaledAtlasBasisWithMask(org.atlasalign.core.BinaryMask.fromBooleans(100, 80, tissue));
    }

    private static void rectangle(ReviewerRoiSession rois, double x1, double y1, double x2, double y2) {
        rois.addVertices(List.of(new Point2D(x1, y1), new Point2D(x2, y1),
                new Point2D(x2, y2), new Point2D(x1, y2)));
        rois.finishActivePart();
    }

    private static ReviewUiState ui(ReviewWorkflowStage stage) {
        final var d = ReviewUiState.defaults();
        return new ReviewUiState(stage, d.tool(), d.comparison(), d.viewport(), d.landmarkLabels(),
                d.deformationGrid(), d.displacementLines(), d.singleTissuePane(), d.selectedGuideArgb(),
                d.dimGuideArgb(), d.regionStrokeWidth(), d.overlayOpacity(), d.aspectRatioLocked(),
                d.outerBoundariesOnly(), d.activeSide(), d.selectedRegionId(), d.showAtlasAnatomy());
    }

    private static void assertPreviewPrompt(SwingReviewPanel panel) {
        assertTrue(named(panel, "workflowNotice").isVisible());
        assertEquals("Border draft needs a preview before Apply", ((JLabel) named(panel, "workflowNoticeTitle")).getText());
        assertTrue(((JTextArea) named(panel, "workflowNoticeMessage")).getText().contains("To use these Border changes"));
    }

    private static void assertNoPreviewPrompt(SwingReviewPanel panel) {
        assertFalse(named(panel, "workflowNotice").isVisible()
                && ((JLabel) named(panel, "workflowNoticeTitle")).getText().contains("Border")
                && ((JLabel) named(panel, "workflowNoticeTitle")).getText().contains("preview"));
    }

    private static Component named(Container parent, String name) {
        for (final Component child : parent.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) {
                final var found = named(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }
}
