package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.util.Optional;
import java.util.Set;
import javax.swing.AbstractButton;
import javax.swing.SwingUtilities;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.atlas.AtlasCoronalPlane;
import org.junit.jupiter.api.Test;

/** Navigation labels must not introduce an extra edit or reactivate a draft. */
class SwingReviewPanelWorkflowClarityTest {

    static {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void currentStepIsExplicitAndClickingItKeepsTheActiveToolAndReview() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var controller = controller();
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            final AbstractButton current = button(panel, "workflowStep0");
            assertTrue(current.isEnabled());
            assertTrue(current.isSelected());
            assertTrue(current.getText().contains("(current)"));
            assertEquals("Current workflow step", current.getAccessibleContext().getAccessibleDescription());

            button(panel, "temporaryPanTool").doClick();
            final var before = controller.checkpoint();
            current.doClick();
            assertEquals(ReviewCanvas.InteractionTool.PAN, panel.canvas().interactionTool());
            assertEquals(before, controller.checkpoint());

            button(panel, "workflowStep2").doClick();
            final var draft = controller.snapshotBoundaryWarpDraft();
            final var borderReview = controller.checkpoint();
            button(panel, "workflowStep2").doClick();
            assertEquals(draft, controller.snapshotBoundaryWarpDraft(), "Current Border must not prepare a new draft");
            assertEquals(borderReview, controller.checkpoint());
            assertFalse(current.isSelected());
            assertFalse(current.getText().contains("(current)"));
            assertTrue(button(panel, "workflowStep2").isSelected());
            assertFalse(button(panel, "workflowStep1").isVisible(), "Advanced Match stays outside the normal rail");

            panel.setDisplayGeometryBlocked(true);
            assertFalse(button(panel, "workflowStep2").isEnabled(), "Current-step styling must preserve display-plane gating");
            panel.setDisplayGeometryBlocked(false);
            assertTrue(button(panel, "workflowStep2").isEnabled());
            controller.close();
        });
    }

    @Test
    void singleForwardActionStillNavigatesSetupAndDrawRois() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var controller = controller();
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            assertFalse(button(panel, "persistentNext").isVisible());
            final AbstractButton primary = button(panel, "persistentStagePrimary");
            assertEquals("Continue to Border", primary.getText());
            primary.doClick();
            assertEquals(ReviewWorkflowStage.BORDER, panel.captureProjectUi().stage());
            assertFalse(button(panel, "persistentNext").isVisible(), "The primary action replaces duplicate Next navigation");

            button(panel, "workflowStep4").doClick();
            assertFalse(button(panel, "persistentNext").isVisible());
            assertEquals("Review ROIs", primary.getText());
            primary.doClick();
            assertEquals(ReviewWorkflowStage.ACCEPT_EXPORT, panel.captureProjectUi().stage());
            assertFalse(button(panel, "persistentNext").isVisible());
            assertFalse(primary.isEnabled(), "An empty ROI session cannot export");
            controller.close();
        });
    }

    @Test
    void guideInstructionsFollowRoiEditingWhileTheBorderDraftIsRetained() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var controller = controller();
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            controller.selectAtlasRegionExactAcronym("DG");
            assertTrue(panel.canvas().selectedGuideInstructionText().orElseThrow().contains("reference outline"));
            button(panel, "workflowStep2").doClick();
            assertTrue(controller.boundaryWarpState().draft().isPresent());

            button(panel, "workflowStep3").doClick();
            assertTrue(panel.compactStatusTextForTests().startsWith("Interior dots"),
                    "Resuming Interior must refresh the footer even when no alignment edit occurs");
            button(panel, "workflowStep4").doClick();
            assertTrue(panel.canvas().manualRoiEditingEnabled());
            assertFalse(panel.canvas().boundaryWarpPreviewVisibleForTests());
            assertTrue(panel.canvas().selectedGuideInstructionText().orElseThrow().contains("draw ROIs"));
            button(panel, "workflowStep5").doClick();
            assertFalse(panel.canvas().manualRoiEditingEnabled());
            assertTrue(panel.canvas().selectedGuideInstructionText().orElseThrow().contains("reference outline"));
            assertTrue(controller.boundaryWarpState().draft().isPresent(), "Navigation keeps the saved draft for later review");
            controller.close();
        });
    }

    @Test
    void clearGuideAndBoundaryVisibilityPreserveExactRoisAndAlignmentHistory() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var controller = controller();
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            final var rois = panel.manualRoiSessionForTests();
            rois.newPolygon("DG",org.atlasalign.application.roi.ReviewerRoiSide.LEFT,
                    org.atlasalign.application.roi.RoiPartOperation.ADD);
            rois.addVertex(new org.atlasalign.core.Point2D(2.25,2.75));
            rois.addVertex(new org.atlasalign.core.Point2D(12.5,2.75));
            rois.addVertex(new org.atlasalign.core.Point2D(2.25,14.5));
            rois.finishActivePart();
            final var before = rois.snapshot();
            final var mask = org.atlasalign.application.roi.ManualRoiFootprint.rasterize(
                    before.rois().get(0),100,80).maskBytes();
            final var alignment = controller.state();
            controller.selectAtlasRegionExactAcronym("DG");
            assertTrue(panel.selectedGuideContourPresentForTests());
            button(panel,"inspectRegionsTool").doClick();
            button(panel,"inspectRegionsTool").doClick();
            assertTrue(panel.selectedGuideContourPresentForTests(),"Identify mode and the selected guide have different scopes");
            button(panel,"clearAtlasGuide").doClick();
            assertTrue(panel.selectedGuideAcronymForTests().isEmpty());
            assertFalse(panel.selectedGuideContourPresentForTests());
            assertTrue(panel.canvas().atlasBoundariesVisible(),"new windows retain full atlas boundaries");
            panel.canvas().setAtlasBoundariesVisible(false);
            assertFalse(panel.canvas().atlasBoundariesVisible());
            panel.canvas().setAtlasBoundariesVisible(true);
            assertEquals(alignment,controller.state());
            assertEquals(before,rois.snapshot());
            assertArrayEquals(mask,org.atlasalign.application.roi.ManualRoiFootprint.rasterize(
                    rois.snapshot().rois().get(0),100,80).maskBytes());
            controller.close();
        });
    }

    private static ReviewController controller() {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        return new ReviewController(new AlignmentReviewSession(basis), ReviewPluginFixtures.segmentedPreview(),
                new GuidePlanes(), () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
    }

    private static AbstractButton button(final Container parent, final String name) {
        for (Component child : parent.getComponents()) {
            if (name.equals(child.getName())) return (AbstractButton) child;
            if (child instanceof Container nested) {
                final AbstractButton found = button(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static final class GuidePlanes implements AtlasPlaneSource, AtlasRegionCatalog {
        @Override public AtlasCoronalPlane load(final int level) { return ReviewPluginFixtures.plane(level); }
        @Override public Optional<SelectedAtlasRegion> resolveExactAcronym(final String acronym) {
            return "DG".equals(acronym) ? Optional.of(new SelectedAtlasRegion(1, "DG", "Dentate gyrus", Set.of(1)))
                    : Optional.empty();
        }
    }
}
