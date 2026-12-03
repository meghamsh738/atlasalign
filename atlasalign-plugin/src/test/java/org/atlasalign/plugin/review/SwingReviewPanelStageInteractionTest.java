package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Point;
import java.awt.event.ActionEvent;
import java.awt.event.KeyEvent;
import java.awt.event.InputEvent;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import javax.swing.JComponent;
import javax.swing.JButton;
import javax.swing.JLabel;
import javax.swing.KeyStroke;
import javax.swing.SwingUtilities;
import org.atlasalign.application.AlignmentReviewBasis;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.InitialPlaneProposal;
import org.atlasalign.application.InitialPlaneSource;
import org.atlasalign.application.ManualFallbackReason;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ObservedAnatomicalHemisphere;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.application.SectionGeometry;
import org.atlasalign.core.Point2D;
import org.atlasalign.plugin.project.ReviewUiState;
import org.junit.jupiter.api.Test;

/** Headless coverage for stage-to-canvas interaction ownership. */
class SwingReviewPanelStageInteractionTest {

    static {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void selectedSlideCropWaitsForTheAtlasThenPreviewsWithoutApplying() throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.segmentedPreview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            panel.previewBorderForNewSection();
            assertFalse(controller.boundaryWarpState().active());
            controller.attach(panel);
        });
        SwingUtilities.invokeAndWait(() -> {
            assertTrue(controller.boundaryWarpState().active());
            assertTrue(session.state().content().hemisphereWarp().isEmpty());
            assertTrue(controller.acceptedAlignment().isEmpty());
            controller.close();
        });
    }

    @Test
    void damagedSlideCropWithUnknownShapeAsksForReviewBeforeFittingBothSides() throws Exception {
        final var fixture = ReviewPluginFixtures.segmentedScaledAtlasBasis(SectionGeometry.PARTIAL_OR_DAMAGED);
        final var fallback = new InitialPlaneProposal(fixture.proposal().coronalLevel(), InitialPlaneSource.MANUAL_FALLBACK,
                Optional.empty(), Optional.of(ManualFallbackReason.VIRTUAL_HALF_PREPARATION_MANUAL_REQUIRED),
                Optional.of("The section is partial."));
        final var basis = new AlignmentReviewBasis(fixture.proposal(), Optional.of(fallback), fixture.segmentation(),
                fixture.sourceSnapshot(), fixture.atlas(), fixture.syntheticPixelPolicy(),
                fixture.inferencePreparationProvenance(), fixture.previewDimensions());
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.segmentedPreview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            panel.previewBorderForNewSection();
            assertEquals("Choose the section shape", named(panel, "workflowNoticeTitle", JLabel.class).getText());
            assertFalse(controller.boundaryWarpState().active());
            assertTrue(named(panel, "reviewSectionMode", javax.swing.JComboBox.class).isEnabled());
            named(panel, "workflowStep2", JButton.class).doClick();
            assertTrue(controller.boundaryWarpState().active(), "The reviewer can still choose Border explicitly");
            controller.close();
        });
    }

    @Test
    void borderSelectionAndNavigationKeepDraftAndClippingIndependent() throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session, ReviewPluginFixtures.segmentedPreview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run, Runnable::run);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            named(panel, "workflowStep2", JButton.class).doClick();
            named(panel, "suggestBoundaryWarpPairs", JButton.class).doClick();
            final var draft = controller.boundaryWarpState().draft().orElseThrow();
            assertEquals("Edit border points", named(panel, "suggestBoundaryWarpPairs", JButton.class).getText());
            assertTrue(draft.matches().stream().allMatch(match -> match.origin()
                    == org.atlasalign.application.manual.BoundaryFitMatchOrigin.AUTO_SUGGESTED));
            assertEquals("Snap & apply now", named(panel, "resuggestBoundaryWarpPairs", JButton.class).getText());
            assertTrue(named(panel, "resuggestBoundaryWarpPairs", JButton.class).isEnabled());
            final var canvas = panel.canvas();
            canvas.selectBorderPoint(draft.matches().get(0).id(), false);
            canvas.selectBorderPoint(draft.matches().get(1).id(), true);
            assertEquals(2, canvas.selectedBorderIds().size());
            named(panel, "toggleSelectedBoundaryWarpMatch", JButton.class).doClick();
            assertTrue(named(panel, "includeSelectedBoundaryWarpMatches", JButton.class).isEnabled());
            assertFalse(named(panel, "toggleSelectedBoundaryWarpMatch", JButton.class).isEnabled());
            named(panel, "includeSelectedBoundaryWarpMatches", JButton.class).doClick();
            final var paused = controller.boundaryWarpState();
            var before = session.state();
            boolean interiorEntered = false;
            for (int stage : new int[]{0, 3, 4, 5}) {
                named(panel, "workflowStep" + stage, JButton.class).doClick();
                assertFalse(canvas.boundaryWarpPreviewVisibleForTests());
                assertEquals(stage == 3, canvas.manualWarpEditingEnabled());
                if (stage == 3) {
                    assertTrue(session.state().content().outerBorderLocked());
                    final String instruction = canvas.interiorInstructionText().orElseThrow();
                    assertTrue(instruction.contains("Interior dots"));
                    assertTrue(instruction.contains("Current outer outline locked"));
                    assertFalse(instruction.contains("Border warp"),
                            "a paused Border draft must not own the Interior canvas banner");
                    assertFalse(instruction.contains("Target:"));
                    final var warp = session.state().content()
                            .hemisphereWarp().orElseThrow();
                    for (final var side : org.atlasalign.application.manual
                            .ManualHemisphereWarp2D.AtlasSide.values()) {
                        assertEquals(24, warp.manualControls(side).stream()
                                .filter(control -> control.origin()
                                        == org.atlasalign.application.manual
                                                .ManualWarpControlOrigin
                                                .REGULAR_INTERIOR_GRID)
                                .count());
                    }
                    before = session.state();
                } else {
                    assertEquals(before, session.state());
                }
                named(panel, "workflowStep2", JButton.class).doClick();
                if (stage == 3) {
                    final var resumed = controller.boundaryWarpState();
                    assertTrue(resumed.active());
                    assertTrue(resumed.recheckSuggested());
                    final var originalDraft = paused.draft().orElseThrow();
                    final var resumedDraft = resumed.draft().orElseThrow();
                    assertEquals(originalDraft.matches().size(),
                            resumedDraft.matches().size());
                    for (final var original : originalDraft.matches()) {
                        final var kept = resumedDraft.matches().stream()
                                .filter(match -> match.id().equals(
                                        original.id()))
                                .findFirst().orElseThrow();
                        assertEquals(original.tissuePreviewPoint(),
                                kept.tissuePreviewPoint());
                        assertEquals(original.origin(), kept.origin());
                        assertEquals(original.included(), kept.included());
                    }
                    assertEquals(paused.primary().manuallyEditedTargetIds(),
                            resumed.primary().manuallyEditedTargetIds());
                    interiorEntered = true;
                } else if (interiorEntered) {
                    assertTrue(controller.boundaryWarpState().active(),
                            "leaving and returning to later steps keeps the Border draft");
                } else {
                    assertEquals(paused, controller.boundaryWarpState());
                }
                assertTrue(canvas.boundaryWarpPreviewVisibleForTests());
                assertFalse(canvas.atlasClippingVisibleForTests());
            }
            assertEquals(before.content().tissueClippingEnabled(), session.state().content().tissueClippingEnabled());
            named(panel, "deleteSelectedBoundaryWarpMatches", JButton.class).doClick();
            final var remaining = controller.boundaryWarpState().draft().orElseThrow().matches();
            assertEquals(draft.matches().size(), remaining.size(), "deleted points retain arc-release tombstones");
            assertEquals(2, remaining.stream().filter(match ->
                    match.origin() == org.atlasalign.application.manual.BoundaryFitMatchOrigin.DELETED
                            && !match.included()).count());
            assertEquals(draft.matches().size() - 2, remaining.stream().filter(match ->
                    match.origin() != org.atlasalign.application.manual.BoundaryFitMatchOrigin.DELETED).count());
            assertEquals(before, session.state());
            controller.close();
        });
    }

    @Test
    void bilateralBorderFailureHidesPartialPreviewAndMarksFailedSide()
            throws Exception {
        final boolean[] pixels = new boolean[100 * 80];
        for (int y = 8; y <= 56; y++) {
            for (int x = 12; x <= 80; x++) {
                pixels[y * 100 + x] = true;
            }
        }
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                org.atlasalign.core.BinaryMask.fromBooleans(100, 80,
                        pixels));
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session,
                ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);

        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            panel.setSize(1280, 800);
            layoutTree(panel);
            controller.attach(panel);
            controller.startBoundaryWarp(
                    org.atlasalign.application.manual
                            .ManualHemisphereWarp2D.AtlasSide.LEFT, 4);

            final var leftDraft = controller.boundaryWarpState().draft()
                    .orElseThrow();
            final var selected = leftDraft.matches().get(
                    leftDraft.matches().size() / 2);
            final Point2D current = leftDraft.baselineFor(selected.id())
                    .targetPoint();
            controller.moveBoundaryWarpMatch(selected.id(),
                    ReviewController.BoundaryFitEndpoint.TISSUE,
                    new Point2D(current.x() + 0.1, current.y()));
            controller.calculateBoundaryWarpPreview();
            assertTrue(controller.boundaryWarpState().completePreview(),
                    "a successful two-side Full preview is the control state");

            named(panel, "workflowStep2", JButton.class).doClick();
            assertTrue(panel.canvas().boundaryWarpPreviewVisibleForTests());
            controller.activateBoundaryWarpSide(
                    org.atlasalign.application.manual
                            .ManualHemisphereWarp2D.AtlasSide.RIGHT);
            final var rightDraft = controller.boundaryWarpState().draft()
                    .orElseThrow();
            controller.moveBoundaryWarpMatch(
                    rightDraft.matches().get(1).id(),
                    ReviewController.BoundaryFitEndpoint.ATLAS,
                    rightDraft.matches().get(0).atlasPreviewPoint());
            controller.activateBoundaryWarpSide(
                    org.atlasalign.application.manual
                            .ManualHemisphereWarp2D.AtlasSide.LEFT);
            final var beforeFailedPreview = session.state();

            controller.calculateBoundaryWarpPreview();

            final var failed = controller.boundaryWarpState();
            assertEquals(beforeFailedPreview, session.state(),
                    "a failed secondary side must not install the staged primary side");
            assertTrue(failed.primary().candidate().isPresent(),
                    "the primary candidate is retained as staged work");
            assertTrue(failed.secondary().safetyReport().isPresent(),
                    "the second side reports its failure");
            assertFalse(failed.completePreview(),
                    "a single valid side must not enable a green combined preview");
            assertFalse(controller.canApplyBoundaryWarp());
            assertFalse(named(panel, "applyBoundaryWarp", JButton.class)
                    .isEnabled());

            final var failedReport = failed.secondary().safetyReport()
                    .orElseThrow();
            assertEquals(org.atlasalign.application.manual
                            .ManualHemisphereWarp2D.AtlasSide.RIGHT,
                    failedReport.affectedSide().orElseThrow());

            // The duplicate endpoint is a genuine controller rejection but
            // has no measured coordinate. Use a deterministic measured report
            // to cover the location marker and numerical Details rendering.
            final Point2D measured = new Point2D(50, 40);
            final var displayReport = org.atlasalign.application.manual
                    .ManualWarpSafetyReport.measured(
                            org.atlasalign.application.manual
                                    .ManualWarpSafetyGate.UNKNOWN,
                            2.5, 2.0,
                            org.atlasalign.application.manual
                                    .ManualHemisphereWarp2D.AtlasSide.RIGHT,
                            measured,
                            "The between-dot border curve remains outside the selected fit tolerance.");
            final var displaySecondary = BoundaryWarpSideState.calculated(
                    failed.secondary().draft().orElseThrow(), null, null,
                    displayReport);
            final var displayBoundary = new BoundaryWarpViewState(false,
                    failed.primary(), displaySecondary, failed.message(),
                    failed.recheckSuggested());
            final var currentModel = (ReviewViewModel) field(panel,
                    "latestModel");
            panel.render(new ReviewViewModel(currentModel.preview(),
                    currentModel.reviewState(), currentModel.confidence(),
                    currentModel.atlasPlane(),
                    currentModel.atlasPlaneLoading(),
                    currentModel.atlasPlaneError(),
                    currentModel.showAtlasAnatomy(),
                    currentModel.selectedAtlasRegion(),
                    currentModel.selectedAtlasContour(),
                    currentModel.canUndo(), currentModel.canRedo(),
                    currentModel.canReset(),
                    currentModel.warningsAcknowledged(),
                    currentModel.accepted(), currentModel.boundaryFit(),
                    displayBoundary, currentModel.structureAdjustment()));

            final var notice = named(panel, "workflowNotice",
                    JComponent.class);
            assertTrue(notice.isVisible());
            assertTrue(((JLabel) named(panel, "workflowNoticeTitle",
                    JLabel.class)).getText().contains("right"));
            final String details = notice.getToolTipText();
            assertTrue(details.contains("Between-dot border gap 2.50 preview px"), details);
            assertTrue(details.contains("fit tolerance 2.00 preview px"), details);
            assertTrue(details.contains("atlas right"), details);
            assertTrue(details.contains("preview (50.0, 40.0)"), details);

            final ReviewCanvas canvas = panel.canvas();
            assertFalse(canvas.completeBoundaryWarpGhostVisibleForTests(),
                    "the primary candidate must not be painted as a partial green ghost");
            canvas.setSize(800, 600);
            final Point2D marker = canvas.sourceScreenMapping()
                    .previewToScreen(measured);
            final BufferedImage rendered = new BufferedImage(800, 600,
                    BufferedImage.TYPE_INT_ARGB);
            final Graphics2D graphics = rendered.createGraphics();
            try {
                canvas.paint(graphics);
            } finally {
                graphics.dispose();
            }
            assertTrue(hasFailureMarkerNear(rendered,
                            (int) Math.round(marker.x()),
                            (int) Math.round(marker.y())),
                    "canvas should visibly mark the reported failed location at fit view");
            controller.close();
        });
    }

    @Test
    void automaticBorderButtonStartsCancellableOperationWithoutAExistingDraft() throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var queued = new java.util.ArrayDeque<Runnable>();
        final var controller = new ReviewController(session, ReviewPluginFixtures.segmentedPreview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()), Runnable::run,
                queued::addLast, Runnable::run, () -> {});
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            named(panel, "workflowStep2", JButton.class).doClick();
            final var before = session.state();
            final var button = named(panel, "resuggestBoundaryWarpPairs", JButton.class);
            assertTrue(controller.boundaryWarpState().loading(), "First Border entry starts preparation automatically");
            assertFalse(button.isEnabled());
            final var stop = named(panel, "stopBoundaryWarp", JButton.class);
            final var discard = named(panel, "cancelBoundaryWarp", JButton.class);
            assertTrue(stop.isVisible());
            assertTrue(stop.isEnabled());
            assertFalse(discard.isVisible());
            assertFalse(discard.isEnabled());
            discard.doClick();
            assertTrue(controller.boundaryWarpState().loading(),
                    "Discard must not stop or erase a running request");
            stop.doClick();
            assertFalse(controller.boundaryWarpState().loading());
            final var stopped = controller.boundaryWarpState();
            stop.doClick();
            assertEquals(stopped, controller.boundaryWarpState(),
                    "a delayed Stop click must never become Discard");
            queued.removeFirst().run();
            assertTrue(button.isEnabled());
            button.doClick();
            assertTrue(controller.boundaryWarpState().loading());
            assertEquals("Snapping dots…", controller.boundaryWarpState().message().orElseThrow());
            assertFalse(button.isEnabled());
            stop.doClick();
            assertFalse(controller.boundaryWarpState().loading());
            assertEquals(before, session.state());
            queued.removeFirst().run();
            assertEquals(before, session.state());
            assertFalse(controller.boundaryWarpState().loading());
            controller.close();
        });
    }

    @Test
    void batchNavigationIsAvailableInEveryStageWithoutChangingReview() throws Exception {
        final var basis = ReviewPluginFixtures.basis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session,
                ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            final var back = named(panel, "batchAllSections", JButton.class);
            assertFalse(back.isVisible(), "single section reviews have no batch navigation");
            final var calls = new java.util.concurrent.atomic.AtomicInteger();
            panel.setReturnToSectionsAction(calls::incrementAndGet);
            final var before = session.state();
            for (int index : new int[]{0, 2, 3, 4, 5}) {
                named(panel, "workflowStep" + index, JButton.class).doClick();
                assertTrue(back.isVisible());
                assertTrue(back.isEnabled());
                back.doClick();
                assertEquals(before, session.state());
            }
            assertEquals(5, calls.get());
            assertEquals(before, session.state());
            assertTrue(panel.compactStatusTextForTests().startsWith("Review & Export"));
            assertFalse(panel.canvas().manualWarpEditingEnabled());
            assertFalse(named(panel, "manualRoiReviewExport", JButton.class).isEnabled(),
                    "empty export must stay disabled after review renders");
            assertTrue(named(panel, "setupAtlasGuideBrowser", AtlasGuideBrowser.class) != null);
        });
    }

    @Test
    void completingInteriorHidesHandlesAndPreservesInstalledState() throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session,
                ReviewPluginFixtures.segmentedPreview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            named(panel, "workflowStep3", JButton.class).doClick();
            assertTrue(panel.canvas().manualWarpEditingEnabled());
            final var before = session.state();
            named(panel, "applyInteriorStage", JButton.class).doClick();
            assertFalse(panel.canvas().manualWarpEditingEnabled());
            assertTrue(panel.canvas().manualRoiEditingEnabled());
            assertEquals(before, session.state());
            named(panel, "workflowStep5", JButton.class).doClick();
            assertFalse(panel.canvas().manualWarpEditingEnabled());
            assertFalse(panel.canvas().manualRoiEditingEnabled());
            named(panel, "workflowStep3", JButton.class).doClick();
            assertTrue(panel.canvas().manualWarpEditingEnabled());
        });
    }

    @Test
    void simpleInteriorAddModeIsReversibleAndHasOneContinueAction()
            throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session,
                ReviewPluginFixtures.segmentedPreview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);

        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            panel.setSize(1280, 800);
            layoutTree(panel);
            named(panel, "workflowStep3", JButton.class).doClick();
            layoutTree(panel);

            final var add = named(panel, "addInteriorPoint", JButton.class);
            final var status = named(panel, "interiorActionStatus",
                    JLabel.class);
            final var before = session.state();
            assertTrue(panel.canvas().manualWarpEditingEnabled());
            assertFalse(named(panel, "applyInteriorStage",
                    JButton.class).isVisible());
            assertFalse(named(panel, "persistentNext",
                    JButton.class).isVisible());
            assertFalse(named(panel, "persistentStageSkip",
                    JButton.class).isVisible());
            assertTrue(named(panel, "persistentStagePrimary",
                    JButton.class).isVisible());
            assertEquals("Continue to ROIs",
                    named(panel, "persistentStagePrimary",
                            JButton.class).getText());

            add.doClick();
            assertTrue(panel.canvas().manualWarpPointPlacementArmed());
            assertEquals("Cancel add", add.getText());
            assertTrue(status.getToolTipText().contains("Add one Interior dot"));
            final Object escapeAction = panel.canvas().getInputMap(
                    JComponent.WHEN_IN_FOCUSED_WINDOW).get(
                            KeyStroke.getKeyStroke(KeyEvent.VK_ESCAPE, 0));
            panel.canvas().getActionMap().get(escapeAction).actionPerformed(
                    new ActionEvent(panel.canvas(),
                            ActionEvent.ACTION_PERFORMED, "escape"));
            assertFalse(panel.canvas().manualWarpPointPlacementArmed());
            assertEquals("Add dot", add.getText());
            assertTrue(status.getToolTipText().contains("Add canceled"));

            add.doClick();
            add.doClick();
            assertFalse(panel.canvas().manualWarpPointPlacementArmed());
            assertEquals("Add dot", add.getText());
            assertEquals(before, session.state(),
                    "arming or canceling one-dot placement must not create a review revision");
            controller.close();
        });
    }

    @Test
    void interiorCalculationShowsBusyCancelAndKeepsContinueReachableAtCompactSizes()
            throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var queued = new java.util.ArrayDeque<Runnable>();
        final var controller = new ReviewController(session,
                ReviewPluginFixtures.segmentedPreview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, queued::addLast, Runnable::run, () -> {});

        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            panel.setSize(1280, 800);
            layoutTree(panel);
            final var beforePreparation = session.state();
            named(panel, "workflowStep3", JButton.class).doClick();

            final var cancel = named(panel, "cancelInteriorCalculation",
                    JButton.class);
            final var status = named(panel, "interiorActionStatus",
                    JLabel.class);
            final var continueButton = named(panel,
                    "persistentStagePrimary", JButton.class);
            assertTrue(controller.manualWarpCalculationRunning());
            assertTrue(panel.canvas().manualWarpCalculationPending());
            assertTrue(cancel.isVisible());
            assertTrue(cancel.isEnabled());
            assertTrue(status.getToolTipText().contains("Calculating"));
            assertFalse(named(panel, "gridControlDensity",
                    javax.swing.JComboBox.class).isEnabled());
            assertFalse(named(panel, "setInteriorGridControls",
                    JButton.class).isEnabled());
            assertFalse(continueButton.isEnabled());
            assertFalse(named(panel, "persistentNext",
                    JButton.class).isEnabled());
            assertTrue(named(panel, "workflowStep0",
                    JButton.class).isEnabled(), "Backtracking remains available and cancels obsolete calculations");
            assertEquals(beforePreparation, session.state());
            assertEquals(1, queued.size());

            for (final Dimension size : List.of(
                    new Dimension(1024, 768),
                    new Dimension(1280, 800))) {
                panel.setSize(size);
                layoutTree(panel);
                final Point location = SwingUtilities.convertPoint(
                        continueButton, 0, 0, panel);
                assertTrue(continueButton.getWidth() > 0
                                && continueButton.getHeight() > 0,
                        "Continue should keep a usable size at " + size);
                assertTrue(location.x >= 0 && location.y >= 0
                                && location.x + continueButton.getWidth()
                                        <= panel.getWidth()
                                && location.y + continueButton.getHeight()
                                        <= panel.getHeight(),
                        "Continue should remain inside the review window at "
                                + size + ", actual=" + location + "+"
                                + continueButton.getSize());
            }

            queued.removeFirst().run();
            assertFalse(controller.manualWarpCalculationRunning());
            assertFalse(cancel.isVisible());
            final var installed = session.state();
            final var warp = installed.content().hemisphereWarp()
                    .orElseThrow();
            final var control = warp.controls().stream()
                    .filter(candidate -> candidate.origin()
                            == org.atlasalign.application.manual
                                    .ManualWarpControlOrigin
                                    .REGULAR_INTERIOR_GRID)
                    .filter(candidate -> !warp.anchored(candidate.id()))
                    .findFirst().orElseThrow();
            final var canvas = panel.canvas();
            final Point2D controlScreen = canvas.sourceScreenMapping()
                    .previewToScreen(control.targetPoint());
            canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_PRESSED,
                    controlScreen, 0, 0, MouseEvent.BUTTON1,
                    InputEvent.BUTTON1_DOWN_MASK));
            canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_RELEASED,
                    controlScreen, 0, 0, MouseEvent.BUTTON1, 0));
            assertEquals(java.util.Optional.of(control.id()),
                    canvas.selectedManualWarpControlId());

            final var advanced = named(panel,
                    "advancedInteriorDisclosure",
                    javax.swing.JToggleButton.class);
            advanced.doClick();
            assertTrue(advanced.isSelected());
            final var pin = named(panel, "pinInteriorPoint", JButton.class);
            final var release = named(panel, "releaseInteriorPoint",
                    JButton.class);
            assertTrue(pin.isEnabled(),
                    "an unanchored selected dot should be pinnable before the solve");
            advanced.doClick();

            controller.moveManualWarpControlAndRefit(control.id(),
                    new Point2D(control.targetPoint().x() + 1,
                            control.targetPoint().y()));
            assertTrue(controller.manualWarpCalculationRunning());
            assertTrue(canvas.manualWarpCalculationPending());
            assertEquals(1, queued.size());
            advanced.doClick();
            assertTrue(advanced.isSelected(),
                    "Advanced can be opened while the calculation is pending");
            final var landmarksMode = named(panel, "landmarksMode",
                    JButton.class);
            assertFalse(landmarksMode.isEnabled());
            assertFalse(pin.isEnabled());
            assertFalse(release.isEnabled());
            assertFalse(named(panel, "landmarkControls",
                    JComponent.class).isEnabled());
            final var toolBefore = canvas.interactionTool();
            landmarksMode.doClick();
            assertEquals(toolBefore, canvas.interactionTool(),
                    "disabled Landmarks mode must not switch canvas tools");
            pin.doClick();
            release.doClick();
            assertEquals(installed, session.state(),
                    "disabled pin/release actions must not supersede the requested edit");
            assertTrue(controller.manualWarpCalculationRunning());

            final Point2D pendingPoint = canvas.sourceScreenMapping()
                    .previewToScreen(control.targetPoint());
            canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_PRESSED,
                    pendingPoint, 0, 0, MouseEvent.BUTTON1,
                    InputEvent.BUTTON1_DOWN_MASK));
            canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_RELEASED,
                    pendingPoint, 0, 0, MouseEvent.BUTTON1, 0));
            assertEquals(installed, session.state(),
                    "canvas clicks must not edit geometry while a solve is pending");

            cancel.doClick();
            assertFalse(controller.manualWarpCalculationRunning());
            assertFalse(canvas.manualWarpCalculationPending());
            assertFalse(cancel.isVisible());
            assertTrue(status.getToolTipText().toLowerCase()
                    .contains("cancelled"));
            assertEquals(installed, session.state());
            queued.removeFirst().run();
            assertEquals(installed, session.state(),
                    "a stale worker completion must not install canceled geometry");
            for (final String action : List.of("fitLandmarksSimilarity",
                    "fitLandmarksAffine", "fitLandmarksLocalWarp", "clearInternalWarp")) {
                assertFalse(named(panel, action, JButton.class).isEnabled(),
                        "canceling a calculation must not unlock the outer border: " + action);
            }
            assertTrue(landmarksMode.isEnabled(),
                    "landmark inspection is available again after cancellation");
            controller.close();
        });
    }

    @Test
    void advancedInteriorStartsClosedAndRestoreReturnsToPointsWithoutDroppingLandmarks()
            throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session,
                ReviewPluginFixtures.segmentedPreview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);

        SwingUtilities.invokeAndWait(() -> {
            final SwingReviewPanel panel = new SwingReviewPanel(controller);
            controller.attach(panel);

            final var reviewBeforeRestore = session.state();
            final ReviewUiState ui = panel.captureProjectUi();
            panel.restoreProjectUi(new ReviewUiState(
                    ReviewWorkflowStage.INTERIOR,
                    ReviewCanvas.InteractionTool.LANDMARKS,
                    ui.comparison(), ui.viewport(), ui.landmarkLabels(),
                    ui.deformationGrid(), ui.displacementLines(),
                    false, ui.selectedGuideArgb(), ui.dimGuideArgb(),
                    ui.regionStrokeWidth(), ui.overlayOpacity(),
                    ui.aspectRatioLocked(), ui.outerBoundariesOnly(),
                    ui.activeSide(), ui.selectedRegionId(),
                    ui.showAtlasAnatomy(), ui.placementTool()));
            assertEquals(reviewBeforeRestore, session.state(),
                    "restoring a saved Interior stage must not seed geometry");
            assertTrue(session.state().content().hemisphereWarp().isEmpty());
            assertEquals(ReviewCanvas.InteractionTool.POINTS,
                    panel.canvas().interactionTool());
            assertTrue(panel.canvas().singleTissuePane());

            named(panel, "workflowStep0", JButton.class).doClick();
            named(panel, "workflowStep3", JButton.class).doClick();

            assertEquals(24, named(panel, "gridControlDensity",
                    javax.swing.JComboBox.class).getSelectedItem());
            assertEquals("Update dots both sides",
                    named(panel, "setInteriorGridControls",
                            JButton.class).getText());
            assertEquals("Add dot", named(panel, "addInteriorPoint",
                    JButton.class).getText());
            assertEquals("Continue to ROIs",
                    named(panel, "applyInteriorStage", JButton.class)
                            .getText());
            final String statusText = named(panel, "interiorDotStatus",
                    javax.swing.JLabel.class).getToolTipText();
            assertTrue(statusText.contains("left 24"));
            assertTrue(statusText.contains("right 24"));
            assertTrue(statusText.contains("Outer border locked")
                    || statusText.contains("Current outer outline locked"));

            final var advanced = named(panel, "advancedInteriorDisclosure",
                    javax.swing.JToggleButton.class);
            assertFalse(advanced.isSelected());
            assertEquals(ReviewCanvas.InteractionTool.POINTS,
                    panel.canvas().interactionTool());
            assertTrue(panel.canvas().singleTissuePane());
            advanced.doClick();
            assertEquals(ReviewCanvas.InteractionTool.POINTS,
                    panel.canvas().interactionTool(),
                    "opening Advanced must not activate Landmarks mode");
            assertTrue(panel.canvas().singleTissuePane());

            named(panel, "landmarksMode", JButton.class).doClick();
            assertEquals(ReviewCanvas.InteractionTool.LANDMARKS,
                    panel.canvas().interactionTool());
            assertFalse(panel.canvas().singleTissuePane());
            controller.addLandmark("Finished pair", new Point2D(40, 40),
                    new Point2D(45, 44));
            final var beforeRestore = session.state();
            final var savedUi = panel.captureProjectUi();
            assertEquals(ReviewCanvas.InteractionTool.LANDMARKS,
                    savedUi.tool());

            panel.restoreProjectUi(savedUi);

            assertEquals(beforeRestore, session.state(),
                    "restoring Step 2 must not seed, clear, or replace geometry");
            assertEquals(1, session.state().content().activeLandmarks().size());
            assertEquals(ReviewCanvas.InteractionTool.POINTS,
                    panel.canvas().interactionTool());
            assertTrue(panel.canvas().singleTissuePane());
            assertFalse(advanced.isSelected());
            assertFalse(named(panel, "landmarkControls", javax.swing.JComponent.class)
                    .isVisible());
            controller.close();
        });
    }

    @Test
    void continuingWithAppliedBorderDiscardsOnlyTheRejectedDraft() throws Exception {
        final boolean[] pixels = new boolean[100 * 80];
        for (int y = 8; y <= 56; y++) {
            for (int x = 12; x <= 80; x++) {
                pixels[y * 100 + x] = true;
            }
        }
        final var basis = ReviewPluginFixtures.scaledAtlasBasisWithMask(
                org.atlasalign.core.BinaryMask.fromBooleans(100, 80, pixels));
        final var session = new AlignmentReviewSession(basis);
        final var controller = new ReviewController(session,
                ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            controller.startBoundaryWarp(
                    org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide.LEFT, 4);
            controller.calculateBoundaryWarpPreview();
            controller.applyBoundaryWarp();
            final var before = session.state();
            controller.startBoundaryWarp(
                    org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide.LEFT, 4);
            final var draft = controller.boundaryWarpState().draft().orElseThrow();
            controller.moveBoundaryWarpMatch(draft.matches().get(1).id(),
                    ReviewController.BoundaryFitEndpoint.ATLAS,
                    draft.matches().get(0).atlasPreviewPoint());
            controller.calculateBoundaryWarpPreview();
            named(panel, "workflowStep2", JButton.class).doClick();
            final var keep = named(panel, "skipBoundaryWarpStage", JButton.class);
            assertEquals("Skip changes & continue", keep.getText());
            assertTrue(keep.isEnabled());
            assertFalse(named(panel, "applyBoundaryWarp", JButton.class).isEnabled());
            assertTrue(named(panel, "boundaryWarpStatus", javax.swing.JLabel.class)
                    .getText().contains("New border changes were not applied"));

            final var status = named(panel, "boundaryWarpStatus", javax.swing.JLabel.class);
            final var measured = new javax.swing.JLabel(status.getText());
            measured.setFont(status.getFont());
            assertEquals(measured.getPreferredSize().height, status.getPreferredSize().height,
                    "dynamic failure text must be remeasured instead of retaining its old short height");
            assertTrue(panel.compactStatusTextForTests().contains("New border changes not applied"));
            keep.doClick();

            assertNotEquals(before, session.state(),
                    "entering Interior installs the missing default dots while retaining the applied Border");
            assertTrue(session.state().content().outerBorderLocked());
            assertTrue(session.state().content().hemisphereWarp()
                    .orElseThrow().controls().stream().anyMatch(control ->
                            control.origin() == org.atlasalign.application.manual
                                    .ManualWarpControlOrigin
                                    .ATLAS_TISSUE_BOUNDARY_PAIR));
            assertEquals(24, session.state().content().hemisphereWarp()
                    .orElseThrow().controls().stream().filter(control ->
                            control.atlasSide()
                                    == org.atlasalign.application.manual
                                            .ManualHemisphereWarp2D.AtlasSide.LEFT
                                    && control.origin()
                                            == org.atlasalign.application.manual
                                                    .ManualWarpControlOrigin
                                                    .REGULAR_INTERIOR_GRID)
                    .count());
            assertEquals(24, session.state().content().hemisphereWarp()
                    .orElseThrow().controls().stream().filter(control ->
                            control.atlasSide()
                                    == org.atlasalign.application.manual
                                            .ManualHemisphereWarp2D.AtlasSide.RIGHT
                                    && control.origin()
                                            == org.atlasalign.application.manual
                                                    .ManualWarpControlOrigin
                                                    .REGULAR_INTERIOR_GRID)
                    .count());
            assertTrue(panel.canvas().visibleManualWarpControls().stream()
                    .allMatch(control -> control.origin()
                            == org.atlasalign.application.manual
                                    .ManualWarpControlOrigin
                                    .REGULAR_INTERIOR_GRID
                            || control.origin()
                            == org.atlasalign.application.manual
                                            .ManualWarpControlOrigin
                                            .USER_PLACED_INTERIOR),
                    "Interior shows only movable Interior dots, not the Border controls");
            final var borderHandle = session.state().content()
                    .hemisphereWarp().orElseThrow().controls().stream()
                    .filter(control -> control.origin()
                            == org.atlasalign.application.manual
                                    .ManualWarpControlOrigin
                                    .ATLAS_TISSUE_BOUNDARY_PAIR)
                    .findFirst().orElseThrow();
            final ReviewCanvas canvas = panel.canvas();
            canvas.setSize(800, 600);
            final Point2D borderHandleScreen = canvas.sourceScreenMapping()
                    .previewToScreen(borderHandle.targetPoint());
            final var beforeBorderHit = session.state();
            canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_PRESSED,
                    borderHandleScreen, 0, 0, MouseEvent.BUTTON1,
                    InputEvent.BUTTON1_DOWN_MASK));
            assertFalse(canvas.selectedManualWarpControlId()
                    .filter(borderHandle.id()::equals).isPresent(),
                    "a retained Border handle must not be hittable in Interior");
            canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_RELEASED,
                    borderHandleScreen, 0, 0, MouseEvent.BUTTON1, 0));
            assertEquals(beforeBorderHit, session.state());
            assertFalse(controller.boundaryWarpState().active());
            assertTrue(panel.canvas().manualWarpEditingEnabled());
            assertFalse(panel.canvas().boundaryWarpPreviewVisibleForTests());
            assertTrue(panel.compactStatusTextForTests()
                    .contains("Outer border locked"));
            final JButton toolbarClear = named(panel, "persistentClearWarp",
                    JButton.class);
            assertEquals("Clear warp", toolbarClear.getText());
            assertFalse(toolbarClear.isEnabled(),
                    "the persistent global clear must not remove Border in Interior");
            final var beforeBlockedToolbarClear = session.state();
            toolbarClear.doClick();
            assertEquals(beforeBlockedToolbarClear, session.state(),
                    "a disabled Interior toolbar clear must not alter alignment geometry");
            final var advanced = named(panel, "advancedInteriorDisclosure",
                    javax.swing.JToggleButton.class);
            advanced.doClick();
            named(panel, "landmarksMode", JButton.class).doClick();
            final JButton internalClear = named(panel, "clearInternalWarp",
                    JButton.class);
            assertFalse(internalClear.isEnabled());
            assertEquals("Outer border locked. Return to Setup and clear or Undo the warp before global fitting.",
                    internalClear.getToolTipText());
            final var beforeBlockedClear = session.state();
            internalClear.doClick();
            assertEquals(beforeBlockedClear, session.state());
            named(panel, "workflowStep0", JButton.class).doClick();
            assertTrue(toolbarClear.isEnabled(),
                    "Setup keeps the explicit global clear available before refitting; stage="
                            + panel.captureProjectUi().stage() + ", warp="
                            + session.state().content().hemisphereWarp().isPresent()
                            + ", mode=" + session.state().content().workflowMode());
        });
    }

    @Test
    void returningFromBorderKeepsTheDraftButHidesBorderInstructionsOutsideThatStage() throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        final ReviewController controller = new ReviewController(
                new AlignmentReviewSession(basis),
                ReviewPluginFixtures.segmentedPreview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);

        SwingUtilities.invokeAndWait(() -> {
            final SwingReviewPanel panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            final JButton setup = named(
                    panel, "workflowStep0", JButton.class);
            final JButton border = named(
                    panel, "workflowStep2", JButton.class);

            border.doClick();
            assertEquals(ReviewCanvas.InteractionTool.BORDER,
                    panel.canvas().interactionTool());
            assertTrue(panel.compactStatusTextForTests()
                    .contains("Border"));

            setup.doClick();

            assertEquals(ReviewCanvas.InteractionTool.TRANSFORM,
                    panel.canvas().interactionTool());
            assertFalse(panel.canvas().manualRoiEditingEnabled());
            assertFalse(panel.compactStatusTextForTests()
                    .contains("Border"));
            assertFalse(panel.compactStatusTextForTests().contains("paused"));
            assertTrue(controller.boundaryWarpState().active());
        });
    }

    @Test
    void halfSetupDispatchesBodyResizeAndRotationThroughPanel()
            throws Exception {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis(
                SectionGeometry.IMAGE_LEFT_HALF);
        final ReviewController controller = new ReviewController(
                new AlignmentReviewSession(basis),
                ReviewPluginFixtures.segmentedPreview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);

        SwingUtilities.invokeAndWait(() -> {
            final SwingReviewPanel panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            panel.setSize(1280, 800);
            layoutTree(panel);
            layoutTree(panel);
            controller.setCoronalLevel(289);
            controller.setOrientation(
                    AtlasOrientation.CONFIRMED_ATLAS_LEFT_TO_IMAGE_LEFT);
            controller.setObservedHemisphere(
                    ObservedAnatomicalHemisphere.LEFT);
            final ReviewCanvas canvas = panel.canvas();
            assertTrue(canvas.getWidth() > 0 && canvas.getHeight() > 0);
            assertEquals(ReviewCanvas.InteractionTool.TRANSFORM,
                    canvas.interactionTool());
            assertFalse(canvas.manualRoiEditingEnabled());

            List<Point2D> handles =
                    canvas.transformResizeHandleScreenPoints();
            assertEquals(8, handles.size());
            Point2D body = mean(handles);
            long revision = controller.state().contentRevision();
            primaryDrag(canvas, body, 12, 6);
            assertEquals(revision + 1,
                    controller.state().contentRevision());

            handles = canvas.transformResizeHandleScreenPoints();
            revision = controller.state().contentRevision();
            primaryDrag(canvas, handles.get(0), -8, -5);
            assertEquals(revision + 1,
                    controller.state().contentRevision());

            revision = controller.state().contentRevision();
            primaryDrag(canvas,
                    canvas.transformRotationHandleScreenPoint()
                            .orElseThrow(),
                    12, 4);
            assertEquals(revision + 1,
                    controller.state().contentRevision());
        });
    }

    @Test
    void stepZeroCanvasCommitsBodyResizeAndRotationWithShearedBaseline()
            throws Exception {
        final var basis = ReviewPluginFixtures
                .segmentedScaledAtlasBasisWithShearedProposal();
        final ReviewController controller = new ReviewController(
                new AlignmentReviewSession(basis),
                ReviewPluginFixtures.segmentedPreview(),
                ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);

        SwingUtilities.invokeAndWait(() -> {
            final SwingReviewPanel panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            panel.setSize(1280, 800);
            layoutTree(panel);
            layoutTree(panel);
            final ReviewCanvas canvas = panel.canvas();
            assertEquals(ReviewCanvas.InteractionTool.TRANSFORM,
                    canvas.interactionTool());
            assertFalse(canvas.manualRoiEditingEnabled());
            final Point2D body = mean(
                    canvas.transformResizeHandleScreenPoints());
            final long revision = controller.state().contentRevision();

            primaryDrag(canvas, body, 12, 6);

            assertEquals(revision + 1,
                    controller.state().contentRevision(),
                    "a Step 0 canvas drag must commit over a sheared registration proposal");

            primaryDrag(canvas,
                    canvas.transformResizeHandleScreenPoints().get(0),
                    -8, -5);
            assertEquals(revision + 2,
                    controller.state().contentRevision(),
                    "the visible resize handle must work over inherited affine shear");

            primaryDrag(canvas,
                    canvas.transformRotationHandleScreenPoint().orElseThrow(),
                    12, 4);
            assertEquals(revision + 3,
                    controller.state().contentRevision(),
                    "the visible rotation handle must work over inherited affine shear");

        });
    }

    private static Point2D mean(final List<Point2D> points) {
        return new Point2D(
                points.stream().mapToDouble(Point2D::x).average()
                        .orElseThrow(),
                points.stream().mapToDouble(Point2D::y).average()
                        .orElseThrow());
    }

    private static void primaryDrag(
            final ReviewCanvas canvas,
            final Point2D start,
            final int dx,
            final int dy) {
        canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_PRESSED,
                start, 0, 0, MouseEvent.BUTTON1,
                InputEvent.BUTTON1_DOWN_MASK));
        canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_DRAGGED,
                start, dx, dy, MouseEvent.NOBUTTON,
                InputEvent.BUTTON1_DOWN_MASK));
        canvas.dispatchEvent(mouse(canvas, MouseEvent.MOUSE_RELEASED,
                start, dx, dy, MouseEvent.BUTTON1, 0));
    }

    private static MouseEvent mouse(
            final ReviewCanvas canvas,
            final int id,
            final Point2D start,
            final int dx,
            final int dy,
            final int button,
            final int modifiers) {
        return new MouseEvent(canvas, id, System.currentTimeMillis(),
                modifiers, (int) Math.round(start.x()) + dx,
                (int) Math.round(start.y()) + dy, 1, false, button);
    }

    private static <T extends Component> T named(
            final Container root,
            final String name,
            final Class<T> type) {
        for (final Component component : root.getComponents()) {
            if (name.equals(component.getName())
                    && type.isInstance(component)) {
                return type.cast(component);
            }
            if (component instanceof Container container) {
                try {
                    return named(container, name, type);
                } catch (final IllegalArgumentException ignored) {
                    // Continue searching sibling containers.
                }
            }
        }
        throw new IllegalArgumentException(
                "Named component was not found: " + name);
    }

    private static void layoutTree(final Container container) {
        container.doLayout();
        for (final Component child : container.getComponents()) {
            if (child instanceof Container nested) {
                layoutTree(nested);
            }
        }
    }

    private static Object field(final Object target, final String name) {
        try {
            final Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(target);
        } catch (final ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private static boolean hasFailureMarkerNear(
            final BufferedImage image, final int centerX, final int centerY) {
        for (int y = Math.max(0, centerY - 3);
                y <= Math.min(image.getHeight() - 1, centerY + 3); y++) {
            for (int x = Math.max(0, centerX - 3);
                    x <= Math.min(image.getWidth() - 1, centerX + 3); x++) {
                final int rgb = image.getRGB(x, y);
                final int red = (rgb >>> 16) & 0xff;
                final int green = (rgb >>> 8) & 0xff;
                final int blue = rgb & 0xff;
                if (red > 150 && green < 100 && blue < 100) return true;
            }
        }
        return false;
    }
}
