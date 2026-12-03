package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.Component;
import java.awt.Container;
import java.util.ArrayDeque;
import javax.swing.*;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.junit.jupiter.api.Test;

class WorkflowFeedbackTest {
    static { System.setProperty("java.awt.headless", "true"); }

    @Test void interiorShowsProgressAndCancellationKeepsGeometryDespiteLateCompletion() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var work = new ArrayDeque<Runnable>();
            final var controller = controller(work::add);
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            final var before = controller.checkpoint();
            controller.replaceInteriorGridControlsForSupportedSides(4);
            assertTrue(controller.manualWarpCalculationRunning());
            final var bar = (JProgressBar) named(panel, "calculationProgress");
            assertTrue(bar.getParent().isVisible());
            assertTrue(bar.getString().startsWith("Interior "));
            assertTrue(bar.getString().contains("%"));
            assertTrue(((JLabel) named(panel, "calculationProgressDetail")).getText().contains(" s"));
            final var cancel = (JButton) named(panel, "cancelCalculation");
            assertTrue(cancel.isVisible());
            cancel.doClick();
            assertFalse(controller.manualWarpCalculationRunning());
            while (!work.isEmpty()) work.remove().run();
            assertEquals(before, controller.checkpoint());
            assertFalse(cancel.isVisible());
            assertTrue(bar.getValue() < 100, "Cancelled work must not be presented as complete");
            controller.close();
        });
    }

    @Test void rejectedEditNoticeSurvivesRepaintAndNavigationWithoutChangingGeometry() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            final var controller = controller(Runnable::run);
            final var panel = new SwingReviewPanel(controller);
            controller.attach(panel);
            final var before = controller.checkpoint();
            panel.showError("Manual warp not applied", "The complete request would fold a triangle.");
            ((AbstractButton) named(panel, "workflowStep4")).doClick();
            assertTrue(named(panel, "workflowNotice").isVisible());
            assertEquals("Manual warp not applied", ((JLabel) named(panel, "workflowNoticeTitle")).getText());
            assertTrue(((JTextArea) named(panel, "workflowNoticeMessage")).getText().contains("unchanged"));
            assertTrue(named(panel, "workflowNoticeDetails").isVisible());
            assertEquals(before, controller.checkpoint());
            controller.close();
        });
    }

    @Test void explicitExportChoiceWinsEvenWhenItIsAllChannels() {
        final var controller = controller(Runnable::run);
        assertFalse(controller.exportSelectionWasExplicitlySet());
        controller.setExportSelection(controller.exportSelection());
        assertTrue(controller.exportSelectionWasExplicitlySet());
        controller.initializeImageScope(controller.registrationInput());
        assertFalse(controller.exportSelectionWasExplicitlySet());
        controller.close();
    }

    private static ReviewController controller(java.util.concurrent.Executor worker) {
        final var basis = ReviewPluginFixtures.segmentedScaledAtlasBasis();
        return new ReviewController(new AlignmentReviewSession(basis), ReviewPluginFixtures.segmentedPreview(),
                ReviewPluginFixtures::plane, () -> new ReviewAcceptanceVerification(basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, worker, Runnable::run, () -> {});
    }

    private static Component named(Container parent, String name) {
        for (Component child : parent.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) {
                Component found = named(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }
}
