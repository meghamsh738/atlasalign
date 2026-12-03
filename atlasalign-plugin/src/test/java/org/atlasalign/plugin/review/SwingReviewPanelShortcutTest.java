package org.atlasalign.plugin.review;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import javax.swing.JButton;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;
import org.atlasalign.application.AlignmentReviewSession;
import org.atlasalign.application.ReviewAcceptanceVerification;
import org.atlasalign.application.roi.RoiPartOperation;
import org.junit.jupiter.api.Test;

class SwingReviewPanelShortcutTest {

    @Test
    void keyboardHistoryFollowsDrawRoiStageWithoutCrossingAtlasHistory()
            throws Exception {
        final var basis = ReviewPluginFixtures.basis();
        final var controller = new ReviewController(
                new AlignmentReviewSession(basis),
                ReviewPluginFixtures.preview(), ReviewPluginFixtures::plane,
                () -> new ReviewAcceptanceVerification(
                        basis.sourceSnapshot(), basis.atlas()),
                Runnable::run, Runnable::run);
        try {
            SwingUtilities.invokeAndWait(() -> {
                final var panel = new SwingReviewPanel(controller);
                controller.attach(panel);
                final var originalContent = controller.state().content();
                controller.translate(1, 0);
                final long atlasRevision = controller.state()
                        .contentRevision();
                final var rois = panel.manualRoiSessionForTests();
                final String roiId = rois.newPolygon("DG", 
                        org.atlasalign.application.roi.ReviewerRoiSide.LEFT,
                        RoiPartOperation.ADD);
                rois.addVertices(java.util.List.of(
                        new org.atlasalign.core.Point2D(10, 10),
                        new org.atlasalign.core.Point2D(25, 10),
                        new org.atlasalign.core.Point2D(25, 25),
                        new org.atlasalign.core.Point2D(10, 25)));
                rois.finishActivePart();
                assertTrue(rois.canUndo());

                named(panel, "workflowStep4", JButton.class).doClick();
                assertTrue(panel.undoForShortcut(new JButton()));
                assertEquals(atlasRevision, controller.state()
                        .contentRevision(),
                        "Draw ROIs undo must not consume atlas history");
                assertEquals(1, rois.snapshot().rois().size());
                assertFalse(rois.snapshot().rois().get(0).finished(),
                        "ROI Undo reverses the most recent finish edit");
                assertTrue(panel.redoForShortcut(new JButton()));
                assertEquals(1, rois.snapshot().rois().size());
                assertEquals(roiId, rois.snapshot().rois().get(0).id());
                assertEquals(atlasRevision, controller.state()
                        .contentRevision());

                assertFalse(panel.undoForShortcut(new JTextField()),
                        "Editable text must retain its native undo history");
                assertEquals(1, rois.snapshot().rois().size());

                named(panel, "workflowStep0", JButton.class).doClick();
                assertTrue(panel.undoForShortcut(new JButton()));
                assertEquals(originalContent, controller.state()
                        .content(),
                        "Other stages must use atlas history");
                assertEquals(1, rois.snapshot().rois().size(),
                        "Atlas undo must not consume ROI history");
            });
        } finally {
            SwingUtilities.invokeAndWait(controller::close);
        }
    }

    private static <T extends Component> T named(final Container parent,
            final String name, final Class<T> type) {
        final T found = findNamed(parent, name, type);
        if (found == null) {
            throw new AssertionError("Missing component " + name);
        }
        return found;
    }

    private static <T extends Component> T findNamed(final Container parent,
            final String name, final Class<T> type) {
        if (name.equals(parent.getName()) && type.isInstance(parent)) {
            return type.cast(parent);
        }
        for (final Component child : parent.getComponents()) {
            if (name.equals(child.getName()) && type.isInstance(child)) {
                return type.cast(child);
            }
            if (child instanceof Container nested) {
                final T found = findNamed(nested, name, type);
                if (found != null) return found;
            }
        }
        return null;
    }
}
