package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.event.*;
import java.awt.image.BufferedImage;
import javax.swing.*;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.SourceImageMetadata;
import org.atlasalign.core.SourceImageSnapshot;
import org.junit.jupiter.api.Test;

class PreviewAreaPanelTest {
    @Test void rectanglePanCancelResetAndSizeLimitAreDisplayOnly() throws Exception {
        var fixture = new AnalysisFixtures.Source();
        var old = AnalysisFixtures.job(fixture, "picker", AnalysisSelection.Mode.PLANE_2D);
        var m = old.source().metadata();
        var source = new SourceImageSnapshot(new SourceImageMetadata(400, 350, m.channels(), m.slices(), m.frames(),
                m.bitDepth(), m.channelLabels(), m.stackPlaneLabels(), m.calibration()), old.source().pixelSha256());
        var job = new AnalysisJob(old.schema(), old.jobId(), old.animalId(), old.sectionId(), old.sourceTitle(), source,
                old.sourceContext(), old.alignmentRevision(), old.roiRevision(), old.alignmentAccepted(), old.selection(), old.regions(),
                old.objectsProvided(), old.objects(), old.objectProvenance(), old.zSpacingEvidence(), old.planeContext());
        SwingUtilities.invokeAndWait(() -> {
            try (var panel = new PreviewAreaPanel(job, new Bounds(100, 120, 50, 60))) {
                assertFalse(panel.selectionReady());
                assertThrows(IllegalArgumentException.class, panel::selection);
                panel.setImage(new BufferedImage(400, 350, BufferedImage.TYPE_BYTE_GRAY));
                assertTrue(panel.selectionReady());
                var canvas = (JPanel) CciWorkspaceTest.find(panel, "detectionPreviewAreaCanvas"); canvas.setSize(824, 735);
                // Exact 2 screen pixels per source pixel; drag in reverse.
                drag(canvas, 193, 166, 113, 106);
                assertEquals(new Bounds(50, 40, 41, 31), panel.selection());
                var selected = panel.selection();
                var pan = (JToggleButton) CciWorkspaceTest.find(panel, "detectionPreviewPan"); pan.doClick();
                drag(canvas, 200, 150, 240, 180); assertEquals(selected, panel.selection()); pan.doClick();
                ((JButton) CciWorkspaceTest.find(panel, "detectionPreviewFit")).doClick();
                canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, 1, 0, 13, 26, 1, false, MouseEvent.BUTTON1));
                canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_DRAGGED, 2, InputEvent.BUTTON1_DOWN_MASK, 811, 724, 0, false, 0));
                assertFalse(panel.selectionReady());
                canvas.getActionMap().get("cancelRectangle").actionPerformed(new ActionEvent(canvas, 0, ""));
                assertEquals(selected, panel.selection()); assertTrue(panel.selectionReady());
                drag(canvas, 13, 26, 811, 724);
                assertFalse(panel.selectionReady()); assertThrows(IllegalArgumentException.class, panel::selection);
                ((JButton) CciWorkspaceTest.find(panel, "detectionPreviewReset")).doClick();
                assertEquals(DetectionService.predictionBounds(job, true, null), panel.selection());
                assertEquals(old.regions(), job.regions()); assertEquals(old.alignmentRevision(), job.alignmentRevision());
                assertEquals(old.source(), fixture.snapshot());
            }
        });
    }
    private static void drag(JPanel canvas, int x, int y, int endX, int endY) {
        canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_PRESSED, 1, 0, x, y, 1, false, MouseEvent.BUTTON1));
        canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_DRAGGED, 2, InputEvent.BUTTON1_DOWN_MASK, endX, endY, 0, false, 0));
        canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_RELEASED, 3, 0, endX, endY, 1, false, MouseEvent.BUTTON1));
    }
}
