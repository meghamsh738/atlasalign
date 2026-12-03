package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import java.awt.Component;
import java.awt.Container;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.*;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AnalysisWorkspacePanelTest {
    @TempDir Path temporary;
    @Test void sourceScopeRestoresAndCalculationProducesResultsWithoutChangingRois() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "ui", AnalysisSelection.Mode.PLANE_2D);
        final AtomicReference<AnalysisJob> captured = new AtomicReference<>(original);
        final AtomicReference<AnalysisWorkspacePanel> holder = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(captured::get, source); holder.set(panel);
            assertFalse(panel.currentJob().hasVerifiedZSpacing());
            panel.restore(AnalysisFixtures.job(source, "restored", AnalysisSelection.Mode.STACK_3D));
            assertTrue(panel.currentJob().hasVerifiedZSpacing());
            assertEquals(32, panel.currentJob().selection().slices());
            assertEquals(3, panel.currentJob().selection().channels().get(0).sourceChannel());
            assertEquals(original.regions(), panel.currentJob().regions());
            panel.start(temporary); assertTrue(panel.busy());
            assertFalse(find(panel, "analysisMode").isEnabled()); assertTrue(find(panel, "analysisCancel").isEnabled());
        });
        waitFor(holder.get());
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get(); assertNotNull(panel.lastResult());
            final JTable table = (JTable) find(panel, "analysisResults"); assertEquals(1, table.getRowCount());
            assertEquals(1L, table.getValueAt(0, 3)); assertEquals(original, captured.get());
            assertTrue(find(panel, "analysisMode").isEnabled());
            if (System.getProperty("atlasalign.analysis.capture") != null) {
                try { capture(panel, "analysis-results-full", 1080, 740); capture(panel, "analysis-results-compact", 820, 600);
                    ((JTabbedPane)find(panel,"analysisMeasurementTabs")).setSelectedIndex(0); capture(panel, "analysis-setup-full", 1080, 740); capture(panel, "analysis-setup-compact", 820, 600);
                    ((JTabbedPane)find(panel,"analysisTasks")).setSelectedIndex(3); capture(panel, "analysis-series-full", 1080, 740); capture(panel, "analysis-series-compact", 820, 600);
                } catch (Exception e) { throw new RuntimeException(e); }
            }
            panel.close();
        });
    }
    @Test void cancelledAndStaleRequestsNeverInstallOverPreviousResults() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "ui-cancel", AnalysisSelection.Mode.PLANE_2D);
        final AtomicReference<AnalysisJob> captured = new AtomicReference<>(original);
        final AtomicReference<AnalysisWorkspacePanel> holder = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(captured::get, source); holder.set(panel);
            panel.start(temporary); panel.cancelCalculation();
        });
        waitFor(holder.get()); assertNull(holder.get().lastResult());
        SwingUtilities.invokeAndWait(() -> {
            final var panel = holder.get(); panel.start(temporary);
            captured.set(new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(), original.sourceTitle(),
                    original.source(), original.sourceContext(), original.alignmentRevision() + 1, original.roiRevision(), original.alignmentAccepted(),
                    original.selection(), original.regions(), original.objectsProvided(), original.objects(), original.objectProvenance(), original.zSpacingEvidence()));
        });
        waitFor(holder.get());
        SwingUtilities.invokeAndWait(() -> { assertNull(holder.get().lastResult()); assertFalse(holder.get().isCurrent(original)); holder.get().close(); });
    }
    @Test void inputChangesLabelCapturedResultsAsEarlierAndPreserveTheirRows() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "captured-current", AnalysisSelection.Mode.PLANE_2D);
        final var result = new AnalysisService(source).run(original, temporary, () -> false, (s, p) -> { });
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(() -> original, source);
            panel.restore(original);
            panel.install(result, original);
            final var freshness = (JTextArea) find(panel, "analysisResultFreshness");
            final var table = (JTable) find(panel, "analysisResults");
            assertEquals("Displayed results match the current input setup.", freshness.getText());
            assertEquals(1, table.getRowCount());

            final JTable channels = (JTable) find(panel, "analysisChannels");
            assertTrue(channels.editCellAt(0, 2));
            final JTextField markerEditor = (JTextField) channels.getEditorComponent();
            markerEditor.setText("Updated marker");
            assertTrue(freshness.getText().contains("Earlier captured results are shown below."));
            assertTrue(freshness.getText().contains("Captured channels: C3 [blue] → Marker B"));
            assertTrue(freshness.getText().contains("Current channels: C3 [blue] → Updated marker"));
            assertTrue(channels.isEditing(), "Freshness checks must not stop the live marker edit");
            assertTrue(channels.getCellEditor().stopCellEditing());

            final JSpinner firstZ = (JSpinner) find(panel, "analysisFirstZ");
            final JFormattedTextField firstZEditor = ((JSpinner.DefaultEditor) firstZ.getEditor()).getTextField();
            firstZEditor.setText("4");
            assertTrue(freshness.getText().contains("Earlier captured results are shown below."));
            assertTrue(freshness.getText().contains("Captured input: Single plane (2D) · source Z 3–3"));
            assertTrue(freshness.getText().contains("Current input: Single plane (2D) · source Z 4–4"));
            assertEquals(3, firstZ.getValue(), "Freshness checks must not commit a typed spinner value");
            assertSame(result, panel.lastResult());
            assertEquals(1, table.getRowCount(), "The earlier captured measurements remain available for comparison");
            panel.setSize(820, 600); layout(panel); assertTextFullyVisible(freshness);
            if (System.getProperty("atlasalign.analysis.capture") != null) {
                try { capture(panel, "analysis-results-stale-compact", 820, 600); }
                catch (Exception error) { throw new RuntimeException(error); }
            }

            try { firstZ.commitEdit(); } catch (java.text.ParseException error) { throw new AssertionError(error); }
            assertEquals(4, firstZ.getValue());
            firstZ.setValue(3);
            channels.setValueAt("Marker B", 0, 2);
            assertEquals("Displayed results match the current input setup.", freshness.getText());
            panel.close();
        });
    }
    @Test void countExportRechecksAfterFolderChoiceAndNeverReplacesSetupOnRejection() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "count-export-dialog", AnalysisSelection.Mode.PLANE_2D);
        final var captured = new AtomicReference<>(original);
        final var chosen = new java.util.concurrent.atomic.AtomicInteger();
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(captured::get, source);
            panel.restore(original);
            try {
                final var before = panel.currentJob();
                final var changed = new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(), original.sourceTitle(),
                        original.source(), original.sourceContext(), original.alignmentRevision() + 1, original.roiRevision(), original.alignmentAccepted(),
                        original.selection(), original.regions(), original.objectsProvided(), original.objects(), original.objectProvenance(), original.zSpacingEvidence(), original.planeContext());
                assertThrows(IllegalArgumentException.class, () -> panel.exportReviewedCounts(original, () -> {
                    chosen.incrementAndGet(); captured.set(changed); return temporary;
                }));
                assertEquals(1, chosen.get()); assertFalse(panel.busy()); assertNull(panel.lastResult());
                assertEquals(before.objects(), panel.currentJob().objects()); assertEquals(before.regions(), panel.currentJob().regions());
                assertEquals(before.alignmentRevision(), panel.currentJob().alignmentRevision());
                captured.set(original);
                ((JSpinner) find(panel, "analysisFirstZ")).setValue(4);
                assertThrows(IllegalArgumentException.class, () -> panel.exportReviewedCounts(original, () -> { chosen.incrementAndGet(); return temporary; }));
                assertEquals(1, chosen.get(), "stale selection must fail before showing a folder dialog");
                assertFalse(panel.busy()); assertEquals(original.source(), source.snapshot());
            } finally { panel.close(); }
            assertThrows(IllegalStateException.class, () -> panel.exportReviewedCounts(original, () -> temporary));
        });
    }
    @Test void liveModeGuidanceClearsAndHistoricalProjectionSetupStillOpens() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var captured = AnalysisFixtures.job(source, "mode-guidance", AnalysisSelection.Mode.PLANE_2D);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(() -> captured, source);
            final var mode = (JComboBox<?>) find(panel, "analysisMode");
            final var first = (JSpinner) find(panel, "analysisFirstZ");
            final var last = (JSpinner) find(panel, "analysisLastZ");
            final var run = (JButton) find(panel, "analysisRun");

            assertNull(find(panel, "analysisModeGuidanceRow"), "valid mode should not reserve a blank guidance row");
            mode.setSelectedItem(AnalysisSelection.Mode.STACK_3D);
            first.setValue(5); last.setValue(5);
            final var guidance = (JTextArea) find(panel, "analysisModeGuidance");
            assertTrue(guidance.getText().contains("Available source Z range: 1–40"));
            assertNotNull(find(panel, "analysisModeGuidanceRow"));
            assertFalse(run.isEnabled());

            mode.setSelectedItem(AnalysisSelection.Mode.PLANE_2D);
            assertEquals("", guidance.getText());
            assertNull(find(panel, "analysisModeGuidanceRow"), "cleared mode warning should remove its row");
            assertTrue(run.isEnabled());

            mode.setSelectedItem(AnalysisSelection.Mode.PROJECTION_2D);
            assertTrue(guidance.getText().contains("projection has not been made"));
            assertFalse(run.isEnabled());

            final var historical = AnalysisFixtures.job(source, "historical-projection", AnalysisSelection.Mode.PROJECTION_2D);
            assertDoesNotThrow(() -> panel.restore(historical));
            assertEquals(historical.selection(), panel.currentJob().selection());
            assertEquals(historical.source(), panel.currentJob().source());
            assertTrue(guidance.getText().contains("Historical setup preserved"));
            assertFalse(run.isEnabled());
            assertTrue(((JLabel)find(panel,"analysisStatus")).getText().contains("Choose a valid input mode"));
            panel.close();
        });
    }
    @Test void calibrationAndModeWarningsFitAtCompactWidth() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "compact-guidance", AnalysisSelection.Mode.PLANE_2D);
        final var captured = new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(), original.sourceTitle(),
                original.source(), original.sourceContext(), original.alignmentRevision(), original.roiRevision(), original.alignmentAccepted(),
                original.selection(), original.regions(), original.objectsProvided(), original.objects(), original.objectProvenance(), "", original.planeContext());
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(() -> captured, source);
            panel.setSize(820, 600); layout(panel);
            final var calibration = (JTextArea) find(panel, "analysisCalibrationSummary");
            assertTrue(calibration.getText().contains("Physical pixel size from image metadata"));
            assertTrue(calibration.getText().contains("Z spacing is used only for 3D measurements."));
            assertTextFullyVisible(calibration);

            final var mode = (JComboBox<?>) find(panel, "analysisMode");
            final var first = (JSpinner) find(panel, "analysisFirstZ");
            final var last = (JSpinner) find(panel, "analysisLastZ");
            mode.setSelectedItem(AnalysisSelection.Mode.STACK_3D);
            first.setValue(5); last.setValue(5);
            layout(panel);
            assertTrue(calibration.getText().contains("Z spacing for 3D volume: not verified"));
            assertTextFullyVisible(calibration);

            final var guidance = (JTextArea) find(panel, "analysisModeGuidance");
            assertTrue(guidance.getLineWrap());
            assertTrue(guidance.getText().contains("Available source Z range: 1–40"));
            assertTextFullyVisible(guidance);
            panel.close();
        });
    }
    @Test void fixedReturnButtonInvokesOwningSectionCallback() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var captured = AnalysisFixtures.job(source, "return-to-section", AnalysisSelection.Mode.PLANE_2D);
        final var calls = new java.util.concurrent.atomic.AtomicInteger();
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(() -> captured, source);
            final var back = (JButton) find(panel, "analysisReturnToSection");
            assertFalse(back.isEnabled());
            panel.setReturnToSection(calls::incrementAndGet);
            assertTrue(back.isEnabled());
            back.doClick();
            assertEquals(1, calls.get());
            panel.close();
        });
    }
    @Test void wrongSectionCannotReplaceSavedSetupAndModeCannotMasqueradeAs3d() throws Exception {
        final var source = new AnalysisFixtures.Source(); final var original = AnalysisFixtures.job(source, "bad", AnalysisSelection.Mode.PLANE_2D);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(() -> original, source);
            final var wrong = new AnalysisJob(original.schema(), original.jobId(), original.animalId(), "other-section", original.sourceTitle(), original.source(),
                    original.sourceContext(), original.alignmentRevision(), original.roiRevision(), original.alignmentAccepted(), original.selection(), original.regions(), false, java.util.List.of(), "", "");
            assertThrows(IllegalArgumentException.class, () -> panel.restore(wrong));
            ((JComboBox<?>) find(panel, "analysisMode")).setSelectedItem(AnalysisSelection.Mode.STACK_3D);
            assertThrows(IllegalArgumentException.class, panel::currentJob); panel.close();
        });
    }
    @Test void rejectedObjectCentreImportLeavesPreviouslyCapturedObjectsUntouched() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "object-import-atomic", AnalysisSelection.Mode.PLANE_2D);
        final Path invalid = temporary.resolve("foreign-centres.csv");
        Files.writeString(invalid, "object_id,source_x,source_y,source_z\nforeign,80,40,2\n");
        final AtomicReference<AnalysisWorkspacePanel> panelRef = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(() -> original, source); panelRef.set(panel);
            final var before = panel.currentJob();
            final var error = assertThrows(java.io.IOException.class, () -> panel.importObjectCentres(invalid));
            assertTrue(error.getMessage().contains("outside the current source image"));
            final var after = panel.currentJob();
            assertEquals(before.objects(), after.objects());
            assertEquals(before.objectsProvided(), after.objectsProvided());
            assertEquals(before.objectProvenance(), after.objectProvenance());
            panel.close();
        });
    }
    @Test void refreshingRoisCannotTransferConfirmedSpacingToAnotherSourceCalibration() throws Exception {
        final var source = new AnalysisFixtures.Source(); final var original = AnalysisFixtures.job(source, "refresh", AnalysisSelection.Mode.STACK_3D);
        final AtomicReference<AnalysisJob> captured = new AtomicReference<>(original);
        SwingUtilities.invokeAndWait(() -> {
            final var panel = new AnalysisWorkspacePanel(captured::get, source); panel.restore(original);
            final var m = original.source().metadata();
            final var changed = new org.atlasalign.core.SourceImageSnapshot(new org.atlasalign.core.SourceImageMetadata(
                    m.width(), m.height(), m.channels(), m.slices(), m.frames(), m.bitDepth(), m.channelLabels(), m.stackPlaneLabels(),
                    new org.atlasalign.core.CalibrationMetadata(.5, .75, 5, 3, "um", "s")), original.source().pixelSha256());
            captured.set(new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(), original.sourceTitle(), changed,
                    original.sourceContext(), original.alignmentRevision(), original.roiRevision(), original.alignmentAccepted(),
                    original.selection(), original.regions(), false, java.util.List.of(), "", ""));
            ((JButton) find(panel, "analysisRefresh")).doClick();
            assertEquals(original.source(), panel.currentJob().source());
            assertEquals("Known fixture Z spacing", panel.currentJob().zSpacingEvidence());
            assertFalse(panel.isCurrent(panel.currentJob()));
            panel.close();
        });
    }
    private static void waitFor(final AnalysisWorkspacePanel panel) throws Exception {
        final long deadline = System.nanoTime() + 15_000_000_000L;
        while (true) {
            final java.util.concurrent.atomic.AtomicBoolean busy = new java.util.concurrent.atomic.AtomicBoolean();
            SwingUtilities.invokeAndWait(() -> busy.set(panel.busy()));
            if (!busy.get()) return;
            if (System.nanoTime() > deadline) fail("Analysis did not complete");
            Thread.sleep(30);
        }
    }
    private static Component find(final Container root, final String name) {
        for (final Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) { final Component found = find(nested, name); if (found != null) return found; }
        }
        return null;
    }
    private static JTabbedPane tabs(final Container root) {
        for (final Component child : root.getComponents()) { if (child instanceof JTabbedPane tab) return tab; if (child instanceof Container c) { final var found = tabs(c); if (found != null) return found; } }
        return null;
    }
    private static void layout(final Container c) { c.doLayout(); for (final var child : c.getComponents()) if (child instanceof Container nested) layout(nested); }
    private static void assertTextFullyVisible(final JTextArea text) {
        assertTrue(text.getWidth() > 0 && text.getHeight() > 0, "wrapped text must receive visible bounds");
        final java.awt.geom.Rectangle2D end;
        try { end = text.modelToView2D(text.getDocument().getLength()); }
        catch (javax.swing.text.BadLocationException error) { throw new AssertionError(error); }
        assertNotNull(end, "wrapped text end should have a visible location");
        assertTrue(end.getMaxY() <= text.getHeight() + 1,
                () -> "text is clipped: end y=" + end.getMaxY() + ", component height=" + text.getHeight() + ", text=" + text.getText());
    }
    private static void capture(final AnalysisWorkspacePanel panel, final String name, final int width, final int height) throws Exception {
        panel.setSize(width, height); layout(panel);
        final var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB); final var graphics = image.createGraphics(); panel.printAll(graphics); graphics.dispose();
        final Path folder = Path.of(System.getProperty("atlasalign.analysis.capture")); Files.createDirectories(folder); ImageIO.write(image, "png", folder.resolve(name + ".png").toFile());
    }
}
