package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.export.SourcePixelReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DetectionWorkflowTest {
    @TempDir Path temporary;
    private Path model(String filename, String workflow) {
        final Path path = temporary.resolve(filename);
        if (!Files.exists(path)) try (var hdf = ch.systemsx.cisd.hdf5.HDF5Factory.open(path.toFile())) {
            hdf.string().write("/workflowName", workflow);
        }
        return path;
    }
    private Path configuredObjectModel(String filename) throws Exception {
        final Path path = model(filename, IlastikModelChecks.OBJECTS);
        try (var hdf = ch.systemsx.cisd.hdf5.HDF5Factory.open(path.toFile())) {
            if (hdf.object().exists("/ObjectClassification/ExportSettings")) hdf.object().delete("/ObjectClassification/ExportSettings");
            hdf.opaque().writeArray("/ObjectClassification/ExportSettings", "", "configured GUI table export settings".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        }
        return path;
    }
    private DetectionPreset preset(AnalysisJob job, boolean objects) throws Exception {
        return preset(job, objects, 2);
    }
    private DetectionPreset preset(AnalysisJob job, boolean objects, int timeoutSeconds) throws Exception {
        return new DetectionPreset(DetectionPreset.SCHEMA, "known fixture", IlastikProcessFixture.javaExecutable(), DetectionPreset.Model.capture(model("pixel.ilp", IlastikModelChecks.PIXEL)),
                objects ? DetectionPreset.Model.capture(model("objects.ilp", IlastikModelChecks.OBJECTS)) : null, job.selection().mode(), job.selection().channels(),
                job.source().metadata().calibration(), job.source().metadata().bitDepth(), 1, .5, 1, 1024, timeoutSeconds, 64, "Synthetic acquisition fixture");
    }
    private DetectionPreset classFilteringPreset(AnalysisJob job) throws Exception {
        return new DetectionPreset(DetectionPreset.SCHEMA, "known class-table fixture", IlastikProcessFixture.javaExecutable(),
                DetectionPreset.Model.capture(model("pixel.ilp", IlastikModelChecks.PIXEL)),
                DetectionPreset.Model.capture(configuredObjectModel("objects-with-table.ilp")), job.selection().mode(), job.selection().channels(),
                job.source().metadata().calibration(), job.source().metadata().bitDepth(), 1, .5, 1, 1024, 2, 64,
                "Synthetic acquisition fixture", true);
    }
    @Test void incompatibleWorkflowIsRejectedBeforeProcessOrAnySavedExportCanRun() throws Exception {
        var job = AnalysisFixtures.job(new AnalysisFixtures.Source(), "wrong-workflow", AnalysisSelection.Mode.PLANE_2D);
        var p = preset(job, false); var density = model("density.ilp", "Cell Density Counting");
        var log = temporary.resolve("must-not-run.log");
        var error = assertThrows(IOException.class, () -> LocalIlastik.run(
                LocalIlastik.command(p, density, temporary.resolve("input.npy"), null, temporary.resolve("probabilities.npy")),
                p, log, () -> false));
        assertTrue(error.getMessage().contains("Cell Density Counting"));
        assertFalse(Files.exists(log)); assertFalse(Files.exists(temporary.resolve("probabilities.npy")));
        IlastikModelChecks.requireWorkflow(Path.of(p.pixelModel().path()), false);
        assertThrows(IOException.class, () -> IlastikModelChecks.requireWorkflow(Path.of(p.pixelModel().path()), true));
    }
    private LocalIlastik.Runner fixtureRunner() {
        return fixtureRunner("timestep,labelimage_oid,Predicted Class,Probability of Cell A,Probability of Cell B\n"
                + "0,70000,Cell B,0.1,0.9\n0,900,Cell A,0.95,0.05\n");
    }
    private LocalIlastik.Runner fixtureRunner(String classTableContents) {
        return (args, settings, log, cancel) -> {
            final Path input = Path.of(args.stream().filter(a -> a.startsWith("--raw_data=")).findFirst().orElseThrow().split("=", 2)[1]);
            final var array = NumericNpy.read(input, 1024 * 1024 * 8); final int[] shape = array.shape();
            final boolean labels = args.contains("--export_source=Object Identities");
            final int width = shape[shape.length - 2], height = shape[shape.length - 3];
            final int planes = shape.length == 4 ? shape[0] : 1;
            final int center = ((planes / 2 * height + height / 2) * width + width / 2);
            shape[shape.length - 1] = labels ? 1 : 2;
            final Path output = Path.of(args.stream().filter(a -> a.startsWith("--output_filename_format=")).findFirst().orElseThrow().split("=", 2)[1]);
            final int n = Math.toIntExact(array.size() / settings.channels().size());
            try (var out = Files.newOutputStream(output)) {
                NumericNpy.header(out, labels ? "<u4" : "<f4", shape);
                final var bytes = ByteBuffer.allocate(n * (labels ? 4 : 8)).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < n; i++) {
                    if (labels) bytes.putInt(i == 0 ? 900 : i == center ? 70000 : i == n - 1 ? 900 : 0);
                    else { bytes.putFloat(i % 2 == 0 ? .75f : .25f); bytes.putFloat(i % 2 == 0 ? .25f : .75f); }
                }
                out.write(bytes.array());
            }
            Files.writeString(log, "Known numeric fixture outputs; no ilastik was invoked");
            final Optional<String> table = args.stream().filter(a -> a.startsWith("--table_filename=")).findFirst();
            if (labels && table.isPresent()) Files.writeString(
                    Path.of(table.get().substring("--table_filename=".length())), classTableContents);
        };
    }
    @Test void embeddedCompactReviewKeepsAcceptedDecisionsAndGeometryWhileResizing() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "compact-review-layout", AnalysisSelection.Mode.PLANE_2D);
        final var prediction = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary,
                false, () -> false, (stage, fraction) -> { });
        final var workspaceRef = new java.util.concurrent.atomic.AtomicReference<AnalysisWorkspacePanel>();
        final var splitRef = new java.util.concurrent.atomic.AtomicReference<javax.swing.JSplitPane>();
        final var tableRef = new java.util.concurrent.atomic.AtomicReference<javax.swing.JTable>();
        final var scrollRef = new java.util.concurrent.atomic.AtomicReference<javax.swing.JScrollPane>();

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var workspace = new AnalysisWorkspacePanel(() -> job, source);
            workspaceRef.set(workspace);
            workspace.setSize(820, 650);
            final var analysisTabs = (javax.swing.JTabbedPane) CciWorkspaceTest.find(workspace, "analysisTasks");
            analysisTabs.setSelectedIndex(1);
            final var detection = (DetectionPanel) analysisTabs.getComponentAt(1);
            try { detection.install(prediction); }
            catch (Exception error) { throw new RuntimeException(error); }
            detection.navigateStep(3);
            CciWorkspaceTest.layout(workspace);
            splitRef.set((javax.swing.JSplitPane) CciWorkspaceTest.find(workspace, "detectionReviewSplit"));
            tableRef.set((javax.swing.JTable) CciWorkspaceTest.find(workspace, "detectionObjects"));
            scrollRef.set((javax.swing.JScrollPane) CciWorkspaceTest.find(workspace, "detectionObjectScroll"));
            final var table = tableRef.get();
            assertNotNull(table); assertTrue(table.getRowCount() >= 1);
            table.setRowSelectionInterval(0, 0);
            final var acceptInterior = (javax.swing.JButton) CciWorkspaceTest.find(workspace, "detectionAcceptAll");
            assertTrue(acceptInterior.isEnabled());
            acceptInterior.doClick();
            assertTrue(java.util.stream.IntStream.range(0, table.getRowCount())
                    .anyMatch(row -> DetectionReview.Decision.ACCEPTED.equals(table.getValueAt(row, 1))));
        });

        // Let the one-time initial divider calculation run after the component
        // has received its compact embedded size.
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var workspace = workspaceRef.get();
            final var split = splitRef.get();
            final var table = tableRef.get();
            final var objectScroll = scrollRef.get();
            CciWorkspaceTest.layout(workspace);
            if (split.getDividerLocation() == 360 && split.getHeight() > 0)
                split.dispatchEvent(new java.awt.event.ComponentEvent(split, java.awt.event.ComponentEvent.COMPONENT_RESIZED));
            CciWorkspaceTest.layout(workspace);
            assertTrue(split.getHeight() > 0);
            assertTrue(split.getDividerLocation() >= 112 && split.getDividerLocation() < 360,
                    "initial divider should reserve useful space for both preview and objects");
            assertTrue(CciWorkspaceTest.find(workspace, "detectionCanvas").getHeight() >= 112);
            assertTrue(objectScroll.getHeight() >= 120, "objects=" + objectScroll.getHeight() + ", split=" + split.getHeight()
                    + ", canvas=" + CciWorkspaceTest.find(workspace, "detectionCanvas").getHeight() + ", divider=" + split.getDividerLocation());
            assertTrue(objectScroll.getViewport().getExtentSize().height >= 3 * table.getRowHeight(),
                    "object table should show at least three complete rows");

            final AnalysisJob before = workspace.currentJob();
            final var reviewBefore = tableRows(table);
            assertTrue(reviewBefore.stream().anyMatch(row -> DetectionReview.Decision.ACCEPTED.equals(row.get(1))));
            final int selectedBefore = table.getSelectedRow();
            final int priorDivider = split.getDividerLocation();
            final int availableForCanvas = split.getHeight() - split.getDividerSize() - 120;
            final int userDivider = Math.min(priorDivider + 8, availableForCanvas);
            assertTrue(userDivider >= 112);
            split.setDividerLocation(userDivider);
            CciWorkspaceTest.layout(workspace);
            assertEquals(userDivider, split.getDividerLocation(), "same-size layout must preserve the user's divider position");
            assertEquals(before.source(), workspace.currentJob().source());
            assertEquals(before.regions(), workspace.currentJob().regions());
            assertEquals(reviewBefore, tableRows(table), "layout must not change prediction rows or accepted review decisions");
            assertEquals(selectedBefore, table.getSelectedRow());
            workspace.close();
        });
    }

    private static List<List<Object>> tableRows(javax.swing.JTable table) {
        final var rows = new ArrayList<List<Object>>();
        for (int row = 0; row < table.getRowCount(); row++) {
            final var values = new ArrayList<Object>();
            for (int column = 0; column < table.getColumnCount(); column++) values.add(table.getValueAt(row, column));
            rows.add(List.copyOf(values));
        }
        return List.copyOf(rows);
    }

    @Test void savedQueueRequiresExactSourceReconnectionAndCanRetryFailures() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source, "queue", AnalysisSelection.Mode.PLANE_2D);
        var p = preset(job, true); var batch = new DetectionBatch(); batch.add(job, p, source);
        var file = temporary.resolve("queue.json"); batch.save(file);
        var reopened = new DetectionBatch(); reopened.restore(file);
        assertEquals(DetectionBatch.State.WAITING_FOR_SOURCE, reopened.entries().get(0).state());
        reopened.add(job, p, source); assertEquals(1, reopened.entries().size());
        reopened.run(temporary, () -> false, (s, f) -> {}); // Java is deliberately not an ilastik executable
        assertEquals(DetectionBatch.State.FAILED, reopened.entries().get(0).state());
        assertTrue(reopened.entries().get(0).output().isEmpty());
        reopened.retry(0); assertEquals(DetectionBatch.State.QUEUED, reopened.entries().get(0).state());
    }
    @Test void resourceEditsCannotRebindLoadedPresetToDifferentAcquisitionOrChangedModel() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source,"binding",AnalysisSelection.Mode.PLANE_2D);
        var preset = preset(job, false); final DetectionPanel[] p = {null};
        javax.swing.SwingUtilities.invokeAndWait(() -> { p[0] = new DetectionPanel(() -> job, j -> true, source, j -> {}); p[0].usePreset(preset); });
        final DetectionPreset[] checked = {null};
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            try { checked[0] = p[0].settings(job); } catch (Exception e) { throw new RuntimeException(e); }
            p[0].close();
        });
        assertEquals(preset.calibration(),checked[0].calibration()); assertEquals(preset.channels(),checked[0].channels());
        Files.writeString(Path.of(preset.pixelModel().path()),"changed model bytes");
        assertThrows(IOException.class,()->checked[0].verify(job));
    }
    @Test void countGoalExplainsRequiredModelsWithoutChangingPresetBindingsOrPixels() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "count-readiness", AnalysisSelection.Mode.PLANE_2D);
        final var signalOnly = preset(job, false);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var panel = new DetectionPanel(() -> job, ignored -> true, source, ignored -> { });
            try {
                final var goal = (javax.swing.JComboBox<?>) CciWorkspaceTest.find(panel, "detectionGoal");
                final var preview = (javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionPreview");
                final var full = (javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionRun");
                final var readiness = (javax.swing.JTextArea) CciWorkspaceTest.find(panel, "detectionReadiness");
                assertEquals(DetectionPanel.Goal.CELL_COUNTS, goal.getSelectedItem());
                assertFalse(preview.isEnabled()); assertFalse(full.isEnabled());
                assertTrue(readiness.getText().contains("Choose cell model 2"));
                panel.usePreset(signalOnly); // Older pixel-only presets retain their area workflow.
                assertEquals(DetectionPanel.Goal.MARKER_AREA, goal.getSelectedItem());
                assertTrue(preview.isEnabled()); assertTrue(full.isEnabled());
                goal.setSelectedItem(DetectionPanel.Goal.CELL_COUNTS);
                assertFalse(preview.isEnabled()); assertFalse(full.isEnabled());
                assertTrue(assertThrows(IllegalArgumentException.class, () -> panel.settings(job)).getMessage().contains("Individual cell counts need"));
                goal.setSelectedItem(DetectionPanel.Goal.MARKER_AREA);
                final var retained = panel.settings(job);
                assertEquals(signalOnly.pixelModel(), retained.pixelModel()); assertNull(retained.objectModel());
                assertEquals(signalOnly.channels(), retained.channels()); assertEquals(signalOnly.calibration(), retained.calibration());
                assertEquals(signalOnly.mode(), retained.mode()); assertEquals(job.source(), source.snapshot());
                assertEquals(0, source.reads, "typing and setup checks must not load source planes or model files");
                assertTrue(readiness.getText().contains("will be verified when you run"));
            } catch (Exception error) { throw new RuntimeException(error); }
            finally { panel.close(); }
        });
    }
    @Test void noRoiSetupAllowsOnlyPreviewAndModelActionsStayVisibleInCompactWorkspace() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var original = AnalysisFixtures.job(source, "no-roi-readiness", AnalysisSelection.Mode.PLANE_2D);
        final var job = new AnalysisJob(original.schema(), original.jobId(), original.animalId(), original.sectionId(), original.sourceTitle(),
                original.source(), original.sourceContext(), original.alignmentRevision(), original.roiRevision(), original.alignmentAccepted(),
                original.selection(), List.of(), false, List.of(), "", original.zSpacingEvidence(), original.planeContext());
        final var models = preset(job, true);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var workspace = new AnalysisWorkspacePanel(() -> job, source);
            final var tasks = (javax.swing.JTabbedPane) CciWorkspaceTest.find(workspace, "analysisTasks"); tasks.setSelectedIndex(1);
            final var panel = (DetectionPanel) tasks.getSelectedComponent(); panel.usePreset(models); panel.navigateStep(1);
            try {
                assertTrue(CciWorkspaceTest.find(panel, "detectionPreview").isEnabled());
                assertFalse(CciWorkspaceTest.find(panel, "detectionRun").isEnabled());
                assertTrue(((javax.swing.JTextArea) CciWorkspaceTest.find(panel, "detectionReadiness")).getText().contains("Use current ROIs"));
                final var advanced = CciWorkspaceTest.find(panel, "detectionAdvancedSettings"); assertFalse(advanced.isVisible());
                for (final int width : List.of(820, 1020, 1280)) {
                    workspace.setSize(width, width == 820 ? 650 : 900); CciWorkspaceTest.layout(workspace);
                    for (final String action : List.of("detectionOpenPreset", "detectionSavePreset", "detectionTrainingHandoff", "detectionHelp")) {
                        final var control = CciWorkspaceTest.find(panel, action);
                        final var bounds = javax.swing.SwingUtilities.convertRectangle(control.getParent(), control.getBounds(), workspace);
                        assertTrue(bounds.width > 0 && bounds.height > 0 && workspace.contains(bounds.x, bounds.y)
                                && bounds.x + bounds.width <= workspace.getWidth() && bounds.y + bounds.height <= workspace.getHeight(), action + " clipped at " + width);
                    }
                    panel.navigateStep(4); CciWorkspaceTest.layout(workspace);
                    for (final String action : List.of("detectionExportCounts", "detectionBackToReview", "detectionUse", "detectionOpenResults")) {
                        final var control = CciWorkspaceTest.find(panel, action);
                        final var bounds = javax.swing.SwingUtilities.convertRectangle(control.getParent(), control.getBounds(), workspace);
                        assertTrue(bounds.x >= 0 && bounds.y >= 0 && bounds.x + bounds.width <= workspace.getWidth()
                                && bounds.y + bounds.height <= workspace.getHeight(), action + " clipped at " + width);
                    }
                    assertTrue(((javax.swing.JTextArea) CciWorkspaceTest.find(panel, "detectionResultSummary")).getLineWrap());
                    panel.navigateStep(1);
                }
                ((javax.swing.JToggleButton) CciWorkspaceTest.find(panel, "detectionAdvancedToggle")).doClick(); assertTrue(advanced.isVisible());
                panel.navigateStep(2); panel.navigateStep(1); assertTrue(advanced.isVisible());
                assertEquals(models.pixelModel(), panel.settings(job).pixelModel()); assertEquals(original.source(), source.snapshot());
            } catch (Exception error) { throw new RuntimeException(error); }
            finally { workspace.close(); }
        });
    }
    @Test void directCountExportRequiresFullCurrentFinishedIdentityReviewAndKeepsUndo() throws Exception {
        final var source = new AnalysisFixtures.Source(); final var job = AnalysisFixtures.job(source, "count-export-guards", AnalysisSelection.Mode.PLANE_2D);
        final var models = preset(job, true);
        final var full = new DetectionService(source, fixtureRunner()).run(job, models, temporary, false, () -> false, (s, f) -> { });
        final var preview = new DetectionService(source, fixtureRunner()).run(job, models, Files.createDirectory(temporary.resolve("preview")), true, () -> false, (s, f) -> { });
        final var area = new DetectionService(source, fixtureRunner()).run(job, preset(job, false), Files.createDirectory(temporary.resolve("area")), false, () -> false, (s, f) -> { });
        final var live = new AtomicBoolean(true); final var exported = new java.util.concurrent.atomic.AtomicReference<AnalysisJob>();
        final var transferred = new java.util.concurrent.atomic.AtomicReference<AnalysisJob>();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var panel = new DetectionPanel(() -> job, ignored -> live.get(), source, transferred::set);
            panel.setCountExporter(reviewed -> { exported.set(reviewed); return true; });
            try {
                final var export = (javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionExportCounts");
                panel.install(full); assertFalse(export.isEnabled());
                assertFalse(CciWorkspaceTest.find(panel, "detectionSignalDetails").isVisible());
                ((javax.swing.JToggleButton) CciWorkspaceTest.find(panel, "detectionSignalToggle")).doClick();
                panel.navigateStep(1); panel.navigateStep(4);
                assertTrue(CciWorkspaceTest.find(panel, "detectionSignalDetails").isVisible(), "navigation must retain the user's optional area-table choice");
                finishEveryObject(panel);
                assertTrue(export.isEnabled());
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUndo")).doClick(); assertFalse(export.isEnabled());
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionRedo")).doClick(); assertTrue(export.isEnabled());
                export.doClick(); final var counts = exported.get(); assertNotNull(counts);
                assertEquals(2, counts.objects().size()); assertTrue(counts.objectsProvided());
                assertEquals(job.regions(), counts.regions()); assertEquals(job.selection(), counts.selection());
                assertEquals(job.source(), counts.source()); assertEquals(job.planeContext(), counts.planeContext());
                assertTrue(counts.objectProvenance().contains("corrections_sha256="));
                exported.set(null); live.set(false); panel.refreshSharedInput(); assertFalse(export.isEnabled());
                export.setEnabled(true); export.doClick(); assertNull(exported.get(), "forced event still must recheck the revision");
                live.set(true); panel.install(preview); finishEveryObject(panel); assertFalse(export.isEnabled());
                export.setEnabled(true); export.doClick(); assertNull(exported.get());
                panel.install(area); finishEveryObject(panel); assertFalse(export.isEnabled());
                assertTrue(CciWorkspaceTest.find(panel, "detectionSignalDetails").isVisible(), "signal-only output keeps its area measurements visible");
                export.setEnabled(true); export.doClick(); assertNull(exported.get());
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUse")).doClick();
                assertNotNull(transferred.get()); assertFalse(transferred.get().objectsProvided(), "pixel-only output must stay unmeasured, not zero");
                assertEquals(job.regions(), transferred.get().regions()); assertEquals(job.source(), source.snapshot());
            } catch (Exception error) { throw new RuntimeException(error); }
            finally { panel.close(); }
        });
    }
    @Test void reviewedCountButtonRunsExactRegionalExportAndCancelKeepsExistingResults() throws Exception {
        final var source = new AnalysisFixtures.Source(); final var job = AnalysisFixtures.job(source, "count-export-service", AnalysisSelection.Mode.PLANE_2D);
        final var prediction = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary, false, () -> false, (s, f) -> { });
        final var workspaceRef = new java.util.concurrent.atomic.AtomicReference<AnalysisWorkspacePanel>();
        final var reviewedRef = new java.util.concurrent.atomic.AtomicReference<AnalysisJob>();
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var workspace = new AnalysisWorkspacePanel(() -> job, source); workspaceRef.set(workspace); workspace.restore(job);
            final var tasks = (javax.swing.JTabbedPane) CciWorkspaceTest.find(workspace, "analysisTasks"); tasks.setSelectedIndex(1);
            final var panel = (DetectionPanel) tasks.getSelectedComponent();
            panel.setCountExporter(reviewed -> { reviewedRef.set(reviewed); return workspace.exportReviewedCounts(reviewed, () -> temporary); });
            try { panel.install(prediction); finishEveryObject(panel); }
            catch (Exception error) { throw new RuntimeException(error); }
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionExportCounts")).doClick();
            assertTrue(workspace.busy());
        });
        final long deadline = System.nanoTime() + 15_000_000_000L;
        while (true) {
            final var busy = new AtomicBoolean(); javax.swing.SwingUtilities.invokeAndWait(() -> busy.set(workspaceRef.get().busy()));
            if (!busy.get()) break;
            assertTrue(System.nanoTime() < deadline, "regional export timed out"); Thread.sleep(30);
        }
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var workspace = workspaceRef.get();
            try {
                final var saved = workspace.lastResult(); assertNotNull(saved);
                final var reopened = new AnalysisJobStore().load(saved.directory().resolve("job.atlasalign-analysis.json"));
                assertEquals(job.regions(), reopened.regions()); assertEquals(job.selection(), reopened.selection());
                assertEquals(reviewedRef.get().objects(), reopened.objects()); assertTrue(reopened.objectsProvided());
                assertEquals(job.source(), reopened.source()); assertEquals(job.source(), source.snapshot());
                final var bounds = AnalysisService.bounds(job);
                assertEquals(job.regions().get(0).rasterize(80, 70, job.selection(), bounds, () -> false), saved.masks().get(0));
                assertEquals(0L, saved.regions().get(0).objectCount(), "accepted fixture centres lie in the excluded hole; preserve its exact mask");
                try (var reader = new loci.formats.ImageReader()) {
                    reader.setId(saved.directory().resolve("roi-001-mask.ome.tif").toString());
                    final var pixels = reader.openBytes(0); final var expected = saved.masks().get(0).masks().get(0);
                    for (int i = 0; i < pixels.length; i++) assertEquals(expected.get(i) ? 255 : 0, pixels[i] & 255);
                }
                try (var reader = new loci.formats.ImageReader()) {
                    reader.setId(saved.directory().resolve("input.ome.tif").toString());
                    assertEquals(2, reader.getSizeC());
                    for (int c = 0; c < 2; c++) {
                        final var pixels = reader.openBytes(reader.getIndex(0, c, 0));
                        for (int y = 0; y < reader.getSizeY(); y++) for (int x = 0; x < reader.getSizeX(); x++) {
                            final int i = (y * reader.getSizeX() + x) * 2;
                            assertEquals(AnalysisFixtures.Source.value(c == 0 ? 3 : 1, 3, 2, bounds.minimumX() + x, bounds.minimumY() + y) & 65535,
                                    (pixels[i] & 255) | (pixels[i + 1] & 255) << 8);
                        }
                    }
                }
                assertTrue(Files.readString(saved.directory().resolve("regions.csv")).contains("DG example"));
                final var beforeCancel = workspace.currentJob();
                assertFalse(workspace.exportReviewedCounts(reviewedRef.get(), () -> null));
                assertSame(saved, workspace.lastResult()); assertEquals(beforeCancel.objects(), workspace.currentJob().objects());
                assertEquals(beforeCancel.regions(), workspace.currentJob().regions());
            } catch (Exception error) { throw new RuntimeException(error); }
            finally { workspace.close(); }
        });
    }
    private static void finishEveryObject(final DetectionPanel panel) {
        final var table = (javax.swing.JTable) CciWorkspaceTest.find(panel, "detectionObjects");
        for (int row = 0; row < table.getRowCount(); row++) {
            table.setRowSelectionInterval(row, row);
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionAccept")).doClick();
        }
        ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionFinish")).doClick();
    }
    @Test void npyRetainsRawChannelsAxesAndUnsignedValuesAcrossThirtyTwoPlanes() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "exact", AnalysisSelection.Mode.STACK_3D);
        final var b = new SourcePixelReader.Bounds(20, 31, 9, 7); final var file = temporary.resolve("raw.npy");
        NumericNpy.writeSource(file, job, source, b, () -> false);
        final var array = NumericNpy.read(file, 1024 * 1024);
        assertArrayEquals(new int[]{32, 7, 9, 2}, array.shape());
        for (int z = 0; z < 32; z++) for (int y = 0; y < 7; y++) for (int x = 0; x < 9; x++) for (int c = 0; c < 2; c++)
            assertEquals(AnalysisFixtures.Source.value(c == 0 ? 3 : 1, z + 3, 2, x + 20, y + 31) & 65535,
                    array.value(((z * 7 + y) * 9 + x) * 2 + c));
        assertEquals(64, source.reads);
        assertThrows(IOException.class, () -> NumericNpy.read(file, 20));
        Files.writeString(temporary.resolve("fake.npy"), "pickle");
        assertThrows(IOException.class, () -> NumericNpy.read(temporary.resolve("fake.npy"), 100));
    }
    @Test void npyArrayRemainsReadableWhenItsContainingDirectoryIsPublished() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "move-npy", AnalysisSelection.Mode.PLANE_2D);
        final var bounds = new SourcePixelReader.Bounds(20, 31, 9, 7);
        final Path pending = Files.createDirectory(temporary.resolve("pending"));
        NumericNpy.writeSource(pending.resolve("input.npy"), job, source, bounds, () -> false);
        final var array = NumericNpy.read(pending.resolve("input.npy"), 1024 * 1024);
        final double firstValue = array.value(0);

        final Path published = temporary.resolve("published");
        Files.move(pending, published, StandardCopyOption.ATOMIC_MOVE);
        assertTrue(Files.isRegularFile(published.resolve("input.npy")));
        assertEquals(firstValue, array.value(0), "the live array must remain usable after the directory move");
    }
    @Test void npyReadsBigEndianUnsignedValuesExactly() throws Exception {
        final var encoded = new ByteArrayOutputStream();
        NumericNpy.header(encoded, "<u2", 1, 2);
        final byte[] header = encoded.toByteArray();
        final byte[] dtype = "<u2".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        boolean found = false;
        for (int i = 0; i <= header.length - dtype.length; i++) {
            if (header[i] == dtype[0] && header[i + 1] == dtype[1] && header[i + 2] == dtype[2]) {
                header[i] = '>';
                found = true;
                break;
            }
        }
        assertTrue(found);
        final Path file = temporary.resolve("big-endian.npy");
        try (var output = Files.newOutputStream(file)) {
            output.write(header);
            output.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN)
                    .putShort((short) 0x1234).putShort((short) 0xabcd).array());
        }
        final var array = NumericNpy.read(file, 4);
        assertEquals(0x1234, array.value(0));
        assertEquals(0xabcd, array.value(1));
    }
    @Test void instancesStayUniqueInThreeDimensionsAndPredictionRoundTripsExactly() throws Exception {
        final var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source, "roundtrip", AnalysisSelection.Mode.STACK_3D);
        final var result = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary, false, () -> false, (s, p) -> { });
        assertEquals(2, result.record().instances().size()); // two far-apart pieces with one ID remain one instance
        assertEquals(2, result.record().instances().get(0).samples());
        assertEquals(900, result.record().instances().get(0).id()); assertEquals(70000, result.record().instances().get(1).id());
        assertEquals(512, result.record().signals().get(0).validSamples());
        assertTrue(result.record().signals().get(0).positiveSamples() > 0);
        assertTrue(result.record().classPredictions().isEmpty());
        assertEquals(result.record(), DetectionService.load(result.directory()).record());
        assertEquals(job.source(), source.snapshot());
        Files.writeString(result.directory().resolve("pixel.log"), "modified");
        assertThrows(IOException.class, () -> DetectionService.load(result.directory()));
    }
    @Test void savedPredictionMustMatchItsChecksummedCapturedJobAndPresetAxes() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "checkpoint-identity", AnalysisSelection.Mode.PLANE_2D);
        final var result = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary,
                false, () -> false, (stage, fraction) -> { });
        final var changedSource = new org.atlasalign.core.SourceImageSnapshot(job.source().metadata(), "2".repeat(64));
        final var mismatched = new AnalysisJob(job.schema(), job.jobId(), job.animalId(), job.sectionId(), job.sourceTitle(), changedSource,
                job.sourceContext(), job.alignmentRevision(), job.roiRevision(), job.alignmentAccepted(), job.selection(), job.regions(),
                job.objectsProvided(), job.objects(), job.objectProvenance(), job.zSpacingEvidence(), job.planeContext());
        final Path checkpoint = result.directory().resolve("job.atlasalign-analysis.json");
        new AnalysisJobStore().save(checkpoint, mismatched);
        final Map<String, String> artifacts = new TreeMap<>(result.record().artifacts());
        artifacts.put(checkpoint.getFileName().toString(), AnalysisFiles.sha256(checkpoint));
        final var altered = new DetectionService.Record(result.record().schema(), result.record().job(), result.record().preset(),
                result.record().bounds(), result.record().previewOnly(), result.record().instances(), result.record().classPredictions(),
                result.record().signals(), result.record().seconds(), artifacts, result.record().warnings());
        AnalysisFiles.save(result.directory().resolve("detection.json"), "atlasalign-detection-envelope-v1", altered);

        final IOException error = assertThrows(IOException.class, () -> DetectionService.load(result.directory()));
        assertTrue(error.getMessage().contains("checkpoint does not match"));
        assertEquals(job.source(), source.snapshot(), "loading and rejecting a mismatched result must not change source pixels or metadata");

        new AnalysisJobStore().save(checkpoint, job);
        artifacts.put(checkpoint.getFileName().toString(), AnalysisFiles.sha256(checkpoint));
        final var originalPreset = result.record().preset();
        final var c = job.source().metadata().calibration();
        final var changedCalibration = new org.atlasalign.core.CalibrationMetadata(
                c.pixelWidth() * 2, c.pixelHeight(), c.pixelDepth(), c.frameInterval(), c.spatialUnit(), c.timeUnit());
        final var mismatchedPreset = new DetectionPreset(originalPreset.schema(), originalPreset.name(), originalPreset.executable(),
                originalPreset.pixelModel(), originalPreset.objectModel(), originalPreset.mode(), originalPreset.channels(), changedCalibration,
                originalPreset.bitDepth(), originalPreset.positiveClass(), originalPreset.probabilityThreshold(), originalPreset.threads(),
                originalPreset.memoryMb(), originalPreset.timeoutSeconds(), originalPreset.maximumInputMiB(),
                originalPreset.acquisitionNotes(), originalPreset.classFilteringEnabled());
        final var incompatible = new DetectionService.Record(result.record().schema(), result.record().job(), mismatchedPreset,
                result.record().bounds(), result.record().previewOnly(), result.record().instances(), result.record().classPredictions(),
                result.record().signals(), result.record().seconds(), artifacts, result.record().warnings());
        AnalysisFiles.save(result.directory().resolve("detection.json"), "atlasalign-detection-envelope-v1", incompatible);
        final IOException scale = assertThrows(IOException.class, () -> DetectionService.load(result.directory()));
        assertTrue(scale.getMessage().contains("Acquisition scale differs"));
        assertEquals(job.source(), source.snapshot());
    }
    @Test void classTableJoinsByTimeAndObjectIdentityAndCategoryProposalsKeepHumanDecisions() throws Exception {
        final Path table = temporary.resolve("class-table.csv");
        Files.writeString(table, "timestep,labelimage_oid,Predicted Class,Probability of Cell A,Probability of Cell B\n"
                + "1,99,Cell B,0.2,0.8\n0,99,Cell A,0.95,0.05\n");
        final var parsed = DetectionClassTable.read(table);
        assertEquals(2, parsed.size()); assertEquals(new DetectionClassTable.Key(0, 99), parsed.get(0).key());
        assertEquals("Cell A", parsed.get(0).predictedClass()); assertEquals(.95, parsed.get(0).probabilities().get("Cell A"));
        final var matchingIdentity = new DetectionService.Instance(99, 0, 1, 0, 0, 0, false);
        final var wrongTime = assertThrows(IOException.class, () -> DetectionClassTable.requireMatchingObjectIdentities(parsed, List.of(matchingIdentity)));
        assertTrue(wrongTime.getMessage().contains("time=1, objectId=99"));
        final var unknownIdentity = new DetectionClassTable.Prediction(new DetectionClassTable.Key(0, 100), "Cell A", Map.of("Cell A", .9, "Cell B", .1));
        final var unknownId = assertThrows(IOException.class, () -> DetectionClassTable.requireMatchingObjectIdentities(List.of(unknownIdentity), List.of(matchingIdentity)));
        assertTrue(unknownId.getMessage().contains("time=0, objectId=100"));
        final var duplicate = temporary.resolve("duplicate-class-table.csv");
        Files.writeString(duplicate, "time,object_id,Predicted Class,Probability of A\n0,2,A,1\n0,2,A,1\n");
        assertThrows(IOException.class, () -> DetectionClassTable.read(duplicate));

        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "class-filter", AnalysisSelection.Mode.PLANE_2D);
        final var p = classFilteringPreset(job);
        final var generated = new DetectionService(source, fixtureRunner()).run(job, p, temporary, false, () -> false, (s, f) -> { });
        assertEquals(2, generated.record().classPredictions().size());
        assertEquals("Cell A", generated.record().classPredictions().get(0).predictedClass());
        assertTrue(generated.record().artifacts().containsKey("object-features.csv"));
        assertEquals(generated.record(), DetectionService.load(generated.directory()).record());

        final var original = generated.record();
        final var crop = original.bounds();
        final int sourceZ = original.job().selection().firstSlice() - 1;
        final var instances = new ArrayList<>(original.instances());
        instances.add(new DetectionService.Instance(80000, 0, 1, crop.minimumX() + 6, crop.minimumY() + 6, sourceZ, false));
        instances.add(new DetectionService.Instance(90000, 0, 1, crop.minimumX() + 7, crop.minimumY() + 6, sourceZ, false));
        instances.add(new DetectionService.Instance(91000, 0, 1, crop.minimumX() + 8, crop.minimumY() + 6, sourceZ, false));
        final var predictions = new ArrayList<>(original.classPredictions());
        predictions.add(new DetectionClassTable.Prediction(new DetectionClassTable.Key(0, 80000), "Cell A", Map.of("Cell A", .9, "Cell B", .1)));
        predictions.add(new DetectionClassTable.Prediction(new DetectionClassTable.Key(0, 90000), "Cell B", Map.of("Cell A", .1, "Cell B", .9)));
        predictions.add(new DetectionClassTable.Prediction(new DetectionClassTable.Key(0, 92000), "Cell B", Map.of("Cell A", .1, "Cell B", .9)));
        instances.add(new DetectionService.Instance(92000, 0, 1, crop.minimumX() + 10, crop.minimumY() + 6, sourceZ, false));
        final var enriched = new DetectionService.Record(original.schema(), original.job(), original.preset(), original.bounds(), false,
                instances, predictions, original.signals(), original.seconds(), original.artifacts(), original.warnings());
        final var review = new DetectionReview(new DetectionService.Result(generated.directory(), enriched), "c".repeat(64));
        final var mismatchedPredictions = new ArrayList<>(predictions);
        mismatchedPredictions.add(new DetectionClassTable.Prediction(new DetectionClassTable.Key(1, 80000), "Cell B", Map.of("Cell A", .1, "Cell B", .9)));
        final var mismatchedRecord = new DetectionService.Record(original.schema(), original.job(), original.preset(), original.bounds(), false,
                instances, mismatchedPredictions, original.signals(), original.seconds(), original.artifacts(), original.warnings());
        assertThrows(IllegalArgumentException.class,
                () -> new DetectionReview(new DetectionService.Result(generated.directory(), mismatchedRecord), "d".repeat(64)));
        final String manual = review.add(crop.minimumX() + 19, crop.minimumY() + 19, sourceZ);
        review.decide(manual, DetectionReview.Decision.REJECTED);
        review.decide("70000", DetectionReview.Decision.ACCEPTED); // human decision must stay accepted despite a Cell B classification
        assertThrows(IllegalArgumentException.class, () -> review.applyClassCategories(Set.of()));
        final int changed = review.applyClassCategories(Set.of("Cell A"));
        assertEquals(3, changed); // only still-unreviewed, non-boundary objects with known classes
        assertEquals(DetectionReview.Decision.UNREVIEWED, byId(review, "900").decision()); // boundary
        assertEquals(DetectionReview.Decision.ACCEPTED, byId(review, "70000").decision()); // prior human decision
        assertEquals(DetectionReview.Decision.ACCEPTED, byId(review, "80000").decision());
        assertEquals(DetectionReview.Decision.REJECTED, byId(review, "90000").decision());
        assertEquals(DetectionReview.Decision.REJECTED, byId(review, "92000").decision());
        assertEquals(DetectionReview.Decision.UNREVIEWED, byId(review, "91000").decision()); // unknown class
        assertEquals(DetectionReview.Decision.REJECTED, byId(review, manual).decision());
        assertEquals(DetectionReview.Decision.ACCEPTED, byId(review, "70000").decision());
        assertThrows(IllegalArgumentException.class, review::finish); // boundary and unknown object remain explicit review items
        review.undo(); assertEquals(DetectionReview.Decision.UNREVIEWED, byId(review, "80000").decision());
        assertEquals(DetectionReview.Decision.ACCEPTED, byId(review, "70000").decision());
        review.redo(); assertEquals(DetectionReview.Decision.ACCEPTED, byId(review, "80000").decision());
        assertTrue(generated.record().warnings().stream().anyMatch(w -> w.contains("not calibrated confidence")));
        final String savedObjects = Files.readString(generated.directory().resolve("automated-objects.csv"));
        assertTrue(savedObjects.contains("Cell B")); assertTrue(savedObjects.contains("raw_class_probabilities"));

        final var categoryPreset = DetectionCategoryPreset.forModel(p, List.of("Cell A"));
        categoryPreset.verify(p);
        final var changedModel = new DetectionPreset(p.schema(), p.name(), p.executable(), p.pixelModel(),
                new DetectionPreset.Model(p.objectModel().path(), "f".repeat(64)), p.mode(), p.channels(), p.calibration(), p.bitDepth(),
                p.positiveClass(), p.probabilityThreshold(), p.threads(), p.memoryMb(), p.timeoutSeconds(), p.maximumInputMiB(), p.acquisitionNotes(), true);
        assertThrows(IOException.class, () -> categoryPreset.verify(changedModel));
    }

    @Test void orphanClassRowsKeepRawPredictionsForManualReviewButNeverPublishCategories() throws Exception {
        final List<String> orphanRows = List.of(
                "0,999999,Cell A,0.9,0.1\n", // unknown object ID
                "1,70000,Cell B,0.1,0.9\n"); // known ID at the wrong ilastik time
        for (int i = 0; i < orphanRows.size(); i++) {
            final var source = new AnalysisFixtures.Source();
            final var job = AnalysisFixtures.job(source, "orphan-class-row-" + i, AnalysisSelection.Mode.PLANE_2D);
            final var csv = "timestep,labelimage_oid,Predicted Class,Probability of Cell A,Probability of Cell B\n" + orphanRows.get(i);
            final var result = new DetectionService(source, fixtureRunner(csv))
                    .run(job, classFilteringPreset(job), temporary, false, () -> false, (s, f) -> { });
            assertEquals(2, result.record().instances().size());
            assertTrue(result.record().classPredictions().isEmpty());
            assertTrue(result.record().warnings().stream().anyMatch(w -> w.startsWith("Object class table rejected:")));
            assertTrue(result.record().artifacts().containsKey("probabilities.npy"));
            assertTrue(result.record().artifacts().containsKey("identities.npy"));
            assertTrue(result.record().artifacts().containsKey("object-features.csv"));
            assertTrue(Files.readString(result.directory().resolve("object-features.csv")).contains(orphanRows.get(i).strip()));
            final String objectCsv = Files.readString(result.directory().resolve("automated-objects.csv"));
            assertTrue(objectCsv.contains("900,")); assertTrue(objectCsv.contains("70000,"));
            assertFalse(objectCsv.contains("Cell A")); assertFalse(objectCsv.contains("Cell B"));
            final var review = new DetectionReview(result, AnalysisFiles.sha256(result.directory().resolve("detection.json")));
            assertTrue(review.categories().isEmpty());
            review.decide("70000", DetectionReview.Decision.ACCEPTED);
            assertEquals(DetectionReview.Decision.ACCEPTED, byId(review, "70000").decision());
        }
    }

    @Test void categoryFilteringRequiresSavedGuiTableConfigurationAndLegacyModelsStayManualOnly() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "class-table-required", AnalysisSelection.Mode.PLANE_2D);
        final var legacyObjectModel = DetectionPreset.Model.capture(model("legacy-objects.ilp", IlastikModelChecks.OBJECTS));
        final var filtering = new DetectionPreset(DetectionPreset.SCHEMA, "requires configured class table", IlastikProcessFixture.javaExecutable(),
                DetectionPreset.Model.capture(model("pixel.ilp", IlastikModelChecks.PIXEL)), legacyObjectModel,
                job.selection().mode(), job.selection().channels(), job.source().metadata().calibration(), job.source().metadata().bitDepth(),
                1, .5, 1, 1024, 2, 64, "Synthetic acquisition fixture", true);
        final var failure = assertThrows(IOException.class, () -> filtering.verify(job));
        assertTrue(failure.getMessage().contains("GUI"));
        assertFalse(IlastikModelChecks.hasConfiguredTableExport(Path.of(legacyObjectModel.path())));
        final var manualOnly = preset(job, true);
        manualOnly.verify(job);
        assertFalse(manualOnly.classFilteringEnabled());
    }

    @Test void trainingHandoffCopiesExactSelectedPixelsAndLaunchesInstalledGuiWithoutImageArgument() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "training-handoff", AnalysisSelection.Mode.STACK_3D);
        final Path parent = Files.createDirectory(temporary.resolve("training parent with spaces"));
        final String initialHash = source.snapshot().pixelSha256();
        final var prepared = DetectionTrainingHandoff.prepare(job, source, parent, () -> false);
        assertTrue(Files.isRegularFile(prepared.input())); assertTrue(Files.isRegularFile(prepared.manifest()));
        assertTrue(Files.isRegularFile(prepared.instructions())); assertEquals(32, NumericNpy.read(prepared.input(), 1024 * 1024).shape()[0]);
        assertTrue(Files.readString(prepared.instructions()).contains(prepared.input().toAbsolutePath().toString()));
        assertTrue(Files.readString(prepared.instructions()).contains("NPY channel 1 → source channel C3 · Marker B"));
        assertTrue(Files.readString(prepared.instructions()).contains("select the file above in the GUI"));
        assertTrue(Files.readString(prepared.instructions()).contains("configure the object-table CSV export once before saving"));
        assertTrue(Files.readString(prepared.instructions()).contains("https://www.ilastik.org/documentation/objects/objects"));
        assertEquals(initialHash, source.snapshot().pixelSha256());
        final Path marker = prepared.directory().resolve("launched-arguments.txt");
        final Path executable = IlastikProcessFixture.shellExecutable();
        final Process process = DetectionTrainingHandoff.launchIlastik(executable.toString());
        try {
            IlastikProcessFixture.requestLaunchArguments(process, marker);
            assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(0, process.exitValue());
            final String arguments = Files.readString(marker).strip();
            if (IlastikProcessFixture.windows()) {
                // cmd.exe reports its original command line, including its executable.
                final String command = arguments.startsWith("\"") && arguments.endsWith("\"")
                        ? arguments.substring(1, arguments.length() - 1) : arguments;
                assertTrue(Files.isSameFile(executable, Path.of(command)), "no image argument should be supplied");
            } else assertEquals("0", arguments);
        } finally {
            if (process.isAlive()) process.destroyForcibly();
        }
        assertThrows(IOException.class, () -> DetectionTrainingHandoff.launchIlastik(temporary.resolve("missing-ilastik").toString()));
    }
    private static DetectionReview.ObjectEdit byId(DetectionReview review, String id) {
        return review.snapshot().objects().stream().filter(o -> o.id().equals(id)).findFirst().orElseThrow();
    }
    @Test void correctionsUndoRoundTripAndPreviewCannotBecomeFullRoiCounts() throws Exception {
        final var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source, "review", AnalysisSelection.Mode.PLANE_2D);
        final var result = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary, false, () -> false, (s, p) -> { });
        final var review = new DetectionReview(result, "a".repeat(64));
        assertThrows(IllegalArgumentException.class, review::finish); review.acceptInterior();
        assertTrue(review.snapshot().objects().stream().filter(o -> o.touchesCropBoundary()).allMatch(o -> o.decision() == DetectionReview.Decision.UNREVIEWED));
        for (var o : review.snapshot().objects()) review.decide(o.id(), DetectionReview.Decision.REJECTED);
        final String manual = review.add(30, 40, 2); final var added = review.snapshot();
        review.move(manual, 33, 40, 2); review.undo(); assertEquals(added, review.snapshot()); review.redo(); assertNotEquals(added, review.snapshot());
        review.finish(); final var measured = review.measurementJob(); assertEquals(1, measured.objects().size()); assertEquals(job.regions(), measured.regions());
        final var file = temporary.resolve("review.json"); AnalysisFiles.save(file, "review", review.snapshot());
        final var reopened = new DetectionReview(result, "a".repeat(64)); reopened.restore(AnalysisFiles.load(file, "review", DetectionReview.Snapshot.class));
        assertEquals(review.snapshot(), reopened.snapshot());
        final var beforeForeignCorrection = reopened.snapshot();
        final var foreign = new DetectionReview.Snapshot("c".repeat(64), beforeForeignCorrection.objects(),
                beforeForeignCorrection.complete(), beforeForeignCorrection.changes());
        final var foreignError = assertThrows(IllegalArgumentException.class, () -> reopened.restore(foreign));
        assertTrue(foreignError.getMessage().contains("another prediction"));
        assertEquals(beforeForeignCorrection, reopened.snapshot(), "a foreign correction file must not replace the current review");
        assertThrows(IllegalArgumentException.class, () -> reopened.move(manual, -1, 0, 0));
        var previewJob = AnalysisFixtures.job(source, "preview", AnalysisSelection.Mode.PLANE_2D);
        final var preview = new DetectionReview(new DetectionService(source, fixtureRunner()).run(previewJob, preset(previewJob, false), temporary, true, () -> false, (s, p) -> { }), "b".repeat(64));
        preview.finish(); assertThrows(IllegalArgumentException.class, preview::measurementJob);
    }
    @Test void modelMismatchAndCancelledOrChangedSourceNeverPublishPrediction() throws Exception {
        final var source = new AnalysisFixtures.Source(); final var job = AnalysisFixtures.job(source, "fail", AnalysisSelection.Mode.PLANE_2D);
        final var p = preset(job, false); final var stop = new AtomicBoolean();
        assertThrows(java.util.concurrent.CancellationException.class, () -> new DetectionService(source, fixtureRunner()).run(job, p, temporary, false, stop::get,
                (s, f) -> { if (f > .05) stop.set(true); }));
        assertFalse(Files.exists(temporary.resolve("detection-fail")));
        stop.set(false);
        assertThrows(IOException.class, () -> new DetectionService(source, fixtureRunner()).run(job, p, temporary, false, stop::get,
                (s, f) -> { if (f >= .93) source.changed = true; }));
        assertFalse(Files.exists(temporary.resolve("detection-fail")));
        try (var files = Files.list(temporary)) { assertTrue(files.noneMatch(f -> f.getFileName().toString().startsWith(".detection-pending"))); }
        Files.writeString(Path.of(p.pixelModel().path()), "modified classifier");
        assertThrows(IOException.class, () -> p.verify(job));
    }
    @Test void commandRequestsIdentityNotClassLabelsAndNeverUsesShellStringInterpolation() throws Exception {
        var job = AnalysisFixtures.job(new AnalysisFixtures.Source(), "commands", AnalysisSelection.Mode.STACK_3D);
        var p = preset(job, true); var model = model("model with spaces.ilp", IlastikModelChecks.OBJECTS);
        final Path inputDirectory = temporary.resolve("input with spaces");
        final Path raw = inputDirectory.resolve("raw.npy"), probabilities = inputDirectory.resolve("prob.npy");
        final Path objects = inputDirectory.resolve("objects.npy");
        final String expectedTable = "--table_filename=" + objects.resolveSibling("object-features.csv");
        var args = LocalIlastik.command(p, model, raw, probabilities, objects);
        assertEquals(p.executable(), args.get(0));
        assertTrue(args.contains("--export_source=Object Identities")); assertTrue(args.contains("--input_axes=zyxc"));
        assertTrue(args.contains("--readonly")); assertTrue(args.contains("--project=" + model));
        assertTrue(args.contains("--raw_data=" + raw)); assertTrue(args.contains("--prediction_maps=" + probabilities));
        assertTrue(args.contains("--output_filename_format=" + objects));
        assertFalse(args.stream().anyMatch(a -> a.startsWith("--table_filename=")));
        assertFalse(args.contains("--export_source=Object Predictions"));
        // Exact unset serialization must not trigger ilastik's unconfigured-table
        // exception; all other settings must override any saved external path.
        for (String value : List.of("N.", "(NNtp0\n.", "configured or unfamiliar export settings")) {
            try (var hdf = ch.systemsx.cisd.hdf5.HDF5Factory.open(model.toFile())) {
                if (hdf.object().exists("/ObjectClassification/ExportSettings")) hdf.object().delete("/ObjectClassification/ExportSettings");
                hdf.opaque().writeArray("/ObjectClassification/ExportSettings", "", value.getBytes(java.nio.charset.StandardCharsets.US_ASCII));
            }
            args = LocalIlastik.command(p, model, raw, probabilities, objects);
            assertEquals(value.startsWith("configured"), args.contains(expectedTable));
        }
        // Real ilastik models use a scalar opaque dataset, whose bytes JHDF5's
        // array reader does not return. Exercise that exact on-disk shape too.
        try (var hdf = ch.systemsx.cisd.hdf5.HDF5Factory.open(model.toFile())) {
            hdf.object().delete("/ObjectClassification/ExportSettings");
        }
        final byte[] empty = "(NNtp0\n.".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        final long file = hdf.hdf5lib.H5.H5Fopen(model.toString(), hdf.hdf5lib.HDF5Constants.H5F_ACC_RDWR, 0);
        try {
            final long type = hdf.hdf5lib.H5.H5Tcreate(hdf.hdf5lib.HDF5Constants.H5T_OPAQUE, empty.length);
            final long space = hdf.hdf5lib.H5.H5Screate(hdf.hdf5lib.HDF5Constants.H5S_SCALAR);
            try {
                final long data = hdf.hdf5lib.H5.H5Dcreate(file, "/ObjectClassification/ExportSettings", type, space, 0, 0, 0);
                try { hdf.hdf5lib.H5.H5Dwrite(data, type, 0, 0, 0, empty); }
                finally { hdf.hdf5lib.H5.H5Dclose(data); }
            } finally { hdf.hdf5lib.H5.H5Sclose(space); hdf.hdf5lib.H5.H5Tclose(type); }
        } finally { hdf.hdf5lib.H5.H5Fclose(file); }
        assertFalse(IlastikModelChecks.needsTablePathOverride(model));
    }

    @Test void draggingAStackCentreInXyPreservesItsFractionalZAndUndo() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "drag-3d-centre", AnalysisSelection.Mode.STACK_3D);
        final var prediction = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary,
                false, () -> false, (s, p) -> { });
        final var original = prediction.record().instances().get(0);
        assertEquals(17.5, original.z()); // One identity spans first/last planes.
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var panel = new DetectionPanel(() -> job, j -> true, source, j -> { });
            try {
                panel.install(prediction);
                final var canvas = (javax.swing.JPanel) CciWorkspaceTest.find(panel, "detectionCanvas");
                canvas.setSize(600, 400);
                ((javax.swing.JSpinner) CciWorkspaceTest.find(panel, "detectionReviewZ")).setValue(19);
                final var bounds = prediction.record().bounds();
                final double scale = Math.min(576.0 / bounds.width(), 365.0 / bounds.height());
                final int x = (int) Math.round(12 + (576 - bounds.width() * scale) / 2 + (original.x() - bounds.minimumX() + .5) * scale);
                final int y = (int) Math.round(25 + (365 - bounds.height() * scale) / 2 + (original.y() - bounds.minimumY() + .5) * scale);
                canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_PRESSED,
                        1, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
                canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_DRAGGED,
                        2, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, x + 10, y, 0, false, java.awt.event.MouseEvent.NOBUTTON));
                canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_RELEASED,
                        3, 0, x + 10, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
                final var table = (javax.swing.JTable) CciWorkspaceTest.find(panel, "detectionObjects");
                assertEquals(original.z(), Double.parseDouble(table.getValueAt(0, 6).toString()),
                        "An XY drag must not snap a 3D centroid to the displayed optical plane");
                assertNotEquals(original.x(), Double.parseDouble(table.getValueAt(0, 4).toString()));
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUndo")).doClick();
                assertEquals(original.x(), Double.parseDouble(table.getValueAt(0, 4).toString()));
                assertEquals(original.z(), Double.parseDouble(table.getValueAt(0, 6).toString()));
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionRedo")).doClick();
                assertEquals(original.z(), Double.parseDouble(table.getValueAt(0, 6).toString()));
                assertEquals(job.regions(), prediction.record().job().regions());
            } catch (Exception error) { throw new RuntimeException(error); }
            finally { panel.close(); }
        });
    }

    @Test void zoomAndPanPreserveReviewAndZoomedDragHasExactSourceDisplacement() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source, "zoom-drag", AnalysisSelection.Mode.STACK_3D);
        var before = source.snapshot();
        var result = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary, false, () -> false, (s, f) -> {});
        var original = result.record().instances().get(0);
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new DetectionPanel(() -> job, j -> true, source, j -> {});
            try {
                panel.install(result);
                var canvas = (javax.swing.JPanel) CciWorkspaceTest.find(panel, "detectionCanvas"); canvas.setSize(600, 400);
                ((javax.swing.JSpinner) CciWorkspaceTest.find(panel, "detectionReviewZ")).setValue(19);
                var table = (javax.swing.JTable) CciWorkspaceTest.find(panel, "detectionObjects");
                var b = result.record().bounds(); double scale = Math.min(576.0 / b.width(), 365.0 / b.height());
                int x = (int)Math.round(12 + (576 - b.width() * scale) / 2 + (original.x() - b.minimumX() + .5) * scale), y = (int)Math.round(25 + (365 - b.height() * scale) / 2 + (original.y() - b.minimumY() + .5) * scale);
                canvas.dispatchEvent(new java.awt.event.MouseWheelEvent(canvas, java.awt.event.MouseEvent.MOUSE_WHEEL, 0, 0, x, y, 0, false, java.awt.event.MouseWheelEvent.WHEEL_UNIT_SCROLL, 1, -2));
                var pan = (javax.swing.JToggleButton) CciWorkspaceTest.find(panel, "detectionPan"); pan.doClick();
                drag(canvas, x, y, x + 20, y + 15);
                assertEquals(original.x(), Double.parseDouble(table.getValueAt(0, 4).toString()));
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUndo")).doClick();
                assertEquals(original.x(), Double.parseDouble(table.getValueAt(0, 4).toString()), "View gestures must not add a review edit");
                pan.doClick(); drag(canvas, x + 20, y + 15, x + 34, y + 15);
                assertEquals(original.x() + 14 / (scale * 1.44), Double.parseDouble(table.getValueAt(0, 4).toString()), .051);
                assertEquals(original.z(), Double.parseDouble(table.getValueAt(0, 6).toString()));
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUndo")).doClick();
                assertEquals(original.x(), Double.parseDouble(table.getValueAt(0, 4).toString()));
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionRedo")).doClick();
                assertEquals(original.z(), Double.parseDouble(table.getValueAt(0, 6).toString()));
                ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionFit")).doClick();
                assertEquals(original.x() + 14 / (scale * 1.44), Double.parseDouble(table.getValueAt(0, 4).toString()), .051);
            } catch (Exception e) { throw new RuntimeException(e); } finally { panel.close(); }
        });
        assertEquals(before, source.snapshot()); assertEquals(job.regions(), result.record().job().regions());
    }

    private static void drag(javax.swing.JPanel canvas, int x, int y, int endX, int endY) {
        canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_PRESSED, 1, 0, x, y, 1, false, java.awt.event.MouseEvent.BUTTON1));
        canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_DRAGGED, 2, java.awt.event.InputEvent.BUTTON1_DOWN_MASK, endX, endY, 0, false, 0));
        canvas.dispatchEvent(new java.awt.event.MouseEvent(canvas, java.awt.event.MouseEvent.MOUSE_RELEASED, 3, 0, endX, endY, 1, false, java.awt.event.MouseEvent.BUTTON1));
    }

    @Test void chosenPreviewCopiesExactPixelsAndNeverChangesFullRoiScope() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source, "selected-preview", AnalysisSelection.Mode.PLANE_2D);
        var before = source.snapshot(); var full = DetectionService.predictionBounds(job, false, null);
        var area = new SourcePixelReader.Bounds(31, 22, 11, 9);
        var result = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary, true, area, () -> false, (s, f) -> {});
        assertEquals(area, result.record().bounds()); assertTrue(result.record().previewOnly());
        assertEquals(area, DetectionService.load(result.directory()).record().bounds());
        var input = NumericNpy.read(result.directory().resolve("input.npy"), 1024 * 1024);
        for (int c = 0; c < job.selection().channels().size(); c++) {
            var block = source.readPlane(job.selection().channels().get(c).sourceChannel(), job.selection().firstSlice(), job.selection().frame(), area);
            var values = ((SourcePixelReader.UnsignedShortBlock) block).pixels();
            for (int i = 0; i < values.length; i++) assertEquals(values[i] & 65535, input.value(i * job.selection().channels().size() + c));
        }
        assertEquals(full, DetectionService.predictionBounds(job, false, null));
        var probabilities = NumericNpy.read(result.directory().resolve("probabilities.npy"), 8 * 1024 * 1024);
        var identities = NumericNpy.read(result.directory().resolve("identities.npy"), 8 * 1024 * 1024);
        var fullDisplay = DetectionDisplay.render(input, identities, probabilities, result.record(), 0, area, 1, () -> false);
        var tileBounds = new SourcePixelReader.Bounds(area.minimumX() + 2, area.minimumY() + 1, 5, 4);
        var zoomed = DetectionDisplay.render(input, identities, probabilities, result.record(), 0, tileBounds, 4, () -> false);
        assertEquals(5, zoomed.getWidth()); assertEquals(4, zoomed.getHeight());
        for (int y = 0; y < 4; y++) for (int x = 0; x < 5; x++)
            assertEquals(fullDisplay.getRGB(x + 2, y + 1), zoomed.getRGB(x, y), "Zoom retains native pixels and fixed contrast");
        assertThrows(java.util.concurrent.CancellationException.class, () -> DetectionDisplay.render(input, identities, probabilities,
                result.record(), 0, tileBounds, 4, () -> true));
        assertThrows(IllegalArgumentException.class, () -> DetectionService.predictionBounds(job, false, area));
        assertThrows(IllegalArgumentException.class, () -> DetectionService.predictionBounds(job, true, new SourcePixelReader.Bounds(70, 60, 20, 20)));
        assertEquals(before, source.snapshot()); assertEquals(job.regions(), result.record().job().regions());
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new DetectionPanel(() -> job, j -> true, source, j -> {});
            try {
                panel.setPreviewArea(job, area); assertEquals(area, panel.previewAreaFor(job));
                var changed = new AnalysisJob(job.schema(), "changed-input", job.animalId(), job.sectionId(), job.sourceTitle(), job.source(), job.sourceContext(),
                        job.alignmentRevision(), job.roiRevision() + 1, job.alignmentAccepted(), job.selection(), job.regions(), job.objectsProvided(), job.objects(), job.objectProvenance(), job.zSpacingEvidence(), job.planeContext());
                assertThrows(IllegalArgumentException.class, () -> panel.previewAreaFor(changed));
            } finally { panel.close(); }
        });
    }

    @Test void reviewControlsRetainDecisionsThroughNavigationAndUndo() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source, "review-ui", AnalysisSelection.Mode.STACK_3D);
        var preset = preset(job, true);
        var result = new DetectionService(source, fixtureRunner()).run(job, preset, temporary, false, () -> false, (s, p) -> {});
        final DetectionPanel[] holder = {null};
        final AnalysisJob[] installed = {null}; final int[] inputOpened = {0}; final int[] resultsOpened = {0};
        javax.swing.SwingUtilities.invokeAndWait(() -> {
            var panel = new DetectionPanel(() -> job, j -> true, source, j -> installed[0] = j); holder[0] = panel; panel.usePreset(preset);
            panel.setWorkflowNavigation(() -> inputOpened[0]++, () -> resultsOpened[0]++);
            try { panel.install(result); } catch (Exception e) { throw new RuntimeException(e); }
            var table = (javax.swing.JTable) CciWorkspaceTest.find(panel, "detectionObjects"); table.setRowSelectionInterval(0, 0);
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionAccept")).doClick();
            assertEquals(DetectionReview.Decision.ACCEPTED, table.getValueAt(0, 1));
            var tabs = (javax.swing.JTabbedPane) CciWorkspaceTest.find(panel, "detectionTabs"); tabs.setSelectedIndex(0); tabs.setSelectedIndex(1);
            assertEquals(DetectionReview.Decision.ACCEPTED, table.getValueAt(0, 1));
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUndo")).doClick();
            assertEquals(DetectionReview.Decision.UNREVIEWED, table.getValueAt(0, 1));
            ((javax.swing.JSpinner) CciWorkspaceTest.find(panel, "detectionReviewZ")).setValue((int) Math.round(result.record().instances().get(0).z()) + 1);
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionAcceptAll")).doClick();
            table.setRowSelectionInterval(0, 0); ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionAccept")).doClick();
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionFinish")).doClick();
            assertEquals(4, tabs.getSelectedIndex());
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUse")).doClick();
        });
        assertNotNull(installed[0]); assertTrue(installed[0].objectsProvided()); assertEquals(2, installed[0].objects().size());
        assertEquals(1, inputOpened[0]); assertEquals(0, resultsOpened[0]);
        if (System.getProperty("atlasalign.analysis.capture") != null) {
            Thread.sleep(200); // let the bounded preview worker publish on the event queue
            javax.swing.SwingUtilities.invokeAndWait(() -> {
                try {
                    var panel = holder[0]; var tabs = (javax.swing.JTabbedPane) CciWorkspaceTest.find(panel, "detectionTabs");
                    CciWorkspaceTest.capture(panel, "ilastik-review-full", 1100, 800); CciWorkspaceTest.capture(panel, "ilastik-review-compact", 820, 650);
                    tabs.setSelectedIndex(1); CciWorkspaceTest.capture(panel, "ilastik-model-full", 1100, 800); CciWorkspaceTest.capture(panel, "ilastik-model-compact", 820, 650);
                    tabs.setSelectedIndex(5); CciWorkspaceTest.capture(panel, "ilastik-batch-full", 1100, 800); CciWorkspaceTest.capture(panel, "ilastik-batch-compact", 820, 650);
                } catch (Exception e) { throw new RuntimeException(e); }
            });
        }
        javax.swing.SwingUtilities.invokeAndWait(() -> holder[0].close());
    }
    @Test void failedSavedPredictionInstallPreservesCurrentReviewPlaneAndUndoHistory() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "install-atomic", AnalysisSelection.Mode.STACK_3D);
        final var result = new DetectionService(source, fixtureRunner()).run(job, preset(job, true), temporary,
                false, () -> false, (stage, fraction) -> { });
        final Path damaged = temporary.resolve("damaged-install"); Files.createDirectory(damaged);
        try (var files = Files.list(result.directory())) {
            for (final Path file : files.toList()) Files.copy(file, damaged.resolve(file.getFileName()));
        }
        Files.delete(damaged.resolve("identities.npy"));

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var panel = new DetectionPanel(() -> job, ignored -> true, source, ignored -> { });
            try { panel.install(result); } catch (Exception error) { throw new RuntimeException(error); }
            final var table = (javax.swing.JTable) CciWorkspaceTest.find(panel, "detectionObjects");
            table.setRowSelectionInterval(0, 0);
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionAccept")).doClick();
            assertEquals(DetectionReview.Decision.ACCEPTED, table.getValueAt(0, 1));
            ((javax.swing.JSpinner) CciWorkspaceTest.find(panel, "detectionReviewZ")).setValue(10);
            final String previousSummary = ((javax.swing.JTextArea) CciWorkspaceTest.find(panel, "detectionResultSummary")).getText();

            assertThrows(IOException.class, () -> panel.install(new DetectionService.Result(damaged, result.record())));
            final var wrongSource = new org.atlasalign.core.SourceImageSnapshot(job.source().metadata(), "f".repeat(64));
            final var wrongJob = new AnalysisJob(job.schema(), job.jobId(), job.animalId(), job.sectionId(), job.sourceTitle(), wrongSource,
                    job.sourceContext(), job.alignmentRevision(), job.roiRevision(), job.alignmentAccepted(), job.selection(), job.regions(),
                    job.objectsProvided(), job.objects(), job.objectProvenance(), job.zSpacingEvidence(), job.planeContext());
            final var wrongSourceRecord = new DetectionService.Record(result.record().schema(), wrongJob, result.record().preset(),
                    result.record().bounds(), result.record().previewOnly(), result.record().instances(), result.record().classPredictions(),
                    result.record().signals(), result.record().seconds(), result.record().artifacts(), result.record().warnings());
            assertThrows(IllegalArgumentException.class,
                    () -> panel.install(new DetectionService.Result(result.directory(), wrongSourceRecord)));
            assertEquals(10, ((javax.swing.JSpinner) CciWorkspaceTest.find(panel, "detectionReviewZ")).getValue());
            assertEquals(previousSummary, ((javax.swing.JTextArea) CciWorkspaceTest.find(panel, "detectionResultSummary")).getText());
            assertEquals(DetectionReview.Decision.ACCEPTED, table.getValueAt(0, 1));
            ((javax.swing.JButton) CciWorkspaceTest.find(panel, "detectionUndo")).doClick();
            assertEquals(DetectionReview.Decision.UNREVIEWED, table.getValueAt(0, 1));
            panel.close();
        });
    }
    @Test void childProcessTimeoutAndCancellationAreBounded() throws Exception {
        var job = AnalysisFixtures.job(new AnalysisFixtures.Source(), "cancelprocess", AnalysisSelection.Mode.PLANE_2D);
        var p = preset(job, false); var stop = new AtomicBoolean(true);
        assertThrows(java.util.concurrent.CancellationException.class, () -> LocalIlastik.run(IlastikProcessFixture.command("sleep"), p, temporary.resolve("cancel.log"), stop::get));
        long start = System.nanoTime();
        var timeout = assertThrows(IOException.class, () -> LocalIlastik.run(IlastikProcessFixture.command("sleep"), p, temporary.resolve("timeout.log"), () -> false));
        assertTrue(timeout.getMessage().contains("timed out"));
        assertTrue((System.nanoTime() - start) / 1e9 < 10);
        var launchPreset = preset(job, false, 15);
        start = System.nanoTime();
        var failure = assertThrows(IOException.class, () -> LocalIlastik.run(IlastikProcessFixture.command("launch-error"), launchPreset, temporary.resolve("launch-error.log"), () -> false));
        assertTrue(failure.getMessage().contains("could not start"));
        assertTrue((System.nanoTime() - start) / 1e9 < 10);
    }
    @Test void presetAndEmptyCciCapturePersistButRegionalMeasurementsRequireRois() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source, "empty", AnalysisSelection.Mode.PLANE_2D);
        var empty = new AnalysisJob(job.schema(), job.jobId(), job.animalId(), job.sectionId(), job.sourceTitle(), job.source(), job.sourceContext(),
                0, 0, false, job.selection(), List.of(), false, List.of(), "", "");
        final var file = temporary.resolve("empty.json"); new AnalysisJobStore().save(file, empty);
        assertEquals(empty, new AnalysisJobStore().load(file));
        assertThrows(IllegalArgumentException.class, () -> new AnalysisService(source).run(empty, temporary, () -> false, (s, f) -> { }));
        final var p = preset(job, false); final var presetFile = temporary.resolve("preset.json");
        AnalysisFiles.save(presetFile, "preset", p); assertEquals(p, AnalysisFiles.load(presetFile, "preset", DetectionPreset.class));
    }
}
