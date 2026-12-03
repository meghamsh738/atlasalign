package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.awt.Component;
import java.awt.Container;
import java.awt.event.MouseEvent;
import java.awt.image.BufferedImage;
import java.nio.file.*;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import javax.imageio.ImageIO;
import javax.swing.*;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.cci.*;
import org.atlasalign.application.analysis.cci.CciGeometry.*;
import org.atlasalign.application.analysis.cci.CciMeasurements.*;
import org.atlasalign.plugin.analysis.cci.*;
import org.atlasalign.plugin.analysis.cci.CciWorkspaceStore.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CciWorkspaceTest {
    @TempDir Path temporary;
    static Shape rectangle(String id, double x, double y, double w, double h) {
        return Shape.include(new Polygon(id, List.of(new CciGeometry.Point(x, y), new CciGeometry.Point(x+w,y),
                new CciGeometry.Point(x+w,y+h), new CciGeometry.Point(x,y+h))));
    }
    static Draft draft(AnalysisJob job) {
        var reference = rectangle("reference", 3, 8, 24, 48);
        var line = new Midline(new CciGeometry.Point(39, 0), new CciGeometry.Point(39, 69));
        var mirror = CciGeometry.mirror(reference, line, job.source().metadata().calibration());
        var edited = mirror.withReviewedGeometry(rectangle("edited", 49, 8, 27, 48));
        var artifact = CciGeometry.mirror(rectangle("tear", 68, 25, 3, 5), line, job.source().metadata().calibration());
        var geometry = new CompartmentGeometry(edited, rectangle("observed", 54, 8, 19, 48), artifact, java.util.Optional.empty());
        var section = new CciSection("fixture", "section-1", 1, Side.RIGHT, 0., 2., 30., 80,70,
                job.source().metadata().calibration(), Map.of(Compartment.HEMISPHERE, geometry));
        return Draft.from(section, job.source().pixelSha256(), new SourcePlane(3,3,2,job.sourceContext()), true, AnatomyStatus.VISIBLE_BOUNDARY);
    }
    @Test void exactDraftAndMirrorRoundTripPreservesPlanePendingStrokeAndUnknownSpacing() throws Exception {
        var src = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(src,"cci-store",AnalysisSelection.Mode.PLANE_2D);
        var d = draft(job); var pending = new TraceDraft(Compartment.CORTEX,"REFERENCE","POLYGON","ADD",
                List.of(new CciGeometry.Point(1.125,2.75), new CciGeometry.Point(3,4)),null,null);
        var doc = new Document(CciWorkspaceStore.SCHEMA,d,CciSeriesMeasurements.SamplingPlan.variablePositions(false),
                List.of(SerialSection.measured(d),SerialSection.missing("fixture","s2",2,Side.RIGHT,null,AnatomyStatus.NOT_ASSESSED)),
                new EditingState(pending,List.of(pending)));
        var store = new CciWorkspaceStore(); var path=temporary.resolve("cci.json"); store.save(path,doc);
        assertEquals(doc,store.load(path)); assertNull(store.load(path).samplingPlan().intervalMicrons());
        var result=CciMeasurements.measure(d.toDomain(),()->false);
        var csv=temporary.resolve("cci.csv"); store.exportSectionCsv(csv,result);
        assertTrue(Files.readString(csv).contains("signed_paired_difference"));
        var changed=Files.readString(path).replace("fixture","edited"); Files.writeString(path,changed);
        assertThrows(java.io.IOException.class,()->store.load(path));
    }

    @Test void unfinishedRecoveryRoundTripsExactGeometryAndStrokesAndRejectsSourceMismatchAtomically() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-recovery", AnalysisSelection.Mode.PLANE_2D);
        var valid = draft(job);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        var store = new CciWorkspaceStore();
        var path = temporary.resolve("unfinished.json");
        var recoveryHolder = new AtomicReference<Document>();
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            panel.restore(Document.current(valid,
                    CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
            ((JTextField) find(panel, "cciAnimalId")).setText("");
            ((JTextField) find(panel, "cciSectionPositionUm")).setText("position pending");
            ((JTextField) find(panel, "cciOpticalZStepUm")).setText("unknown z step");
            ((JComboBox<?>) find(panel, "cciEntryState"))
                    .setSelectedItem(CciSeriesMeasurements.SectionState.FAILED);
            ((JComboBox<?>) find(panel, "cciSamplingMethod"))
                    .setSelectedItem(CciSeriesMeasurements.Method.EQUAL_INTERVAL_SUM);
            ((JTextField) find(panel, "cciIntervalUm")).setText("interval pending");
            panel.setSize(1100, 840);
            layout(panel);
            ((JComboBox<?>) find(panel, "cciDrawRole")).setSelectedIndex(1);
            var canvas = find(panel, "cciCanvas");
            canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_PRESSED,
                    System.currentTimeMillis(), 0, canvas.getWidth() / 2,
                    canvas.getHeight() / 2, 1, false, MouseEvent.BUTTON1));

            var recovery = panel.currentDocument();
            assertNull(recovery.currentDraft());
            assertNull(recovery.samplingPlan());
            assertNotNull(recovery.recoveryDraft());
            assertEquals("", recovery.recoveryDraft().animalIdText());
            assertEquals("position pending", recovery.recoveryDraft().sampledPositionText());
            assertEquals("unknown z step", recovery.recoveryDraft().opticalZStepText());
            assertEquals(CciSeriesMeasurements.SectionState.FAILED,
                    recovery.recoveryDraft().entryState());
            assertEquals("interval pending", recovery.recoveryDraft().intervalText());
            assertEquals(valid.compartments().get(Compartment.HEMISPHERE),
                    recovery.recoveryDraft().compartments().get(Compartment.HEMISPHERE));
            assertEquals(1, recovery.editingState().active().points().size());
            recoveryHolder.set(recovery);
        });
        var recovery = recoveryHolder.get();
        store.save(path, recovery);
        var loaded = store.load(path);
        assertEquals(recovery, loaded,
                "recovery serialization must preserve raw form, exact shapes, and pending stroke");
        var blockedPath = temporary.resolve("is-a-directory.json");
        Files.createDirectory(blockedPath);
        assertThrows(java.io.IOException.class, () -> store.save(blockedPath, loaded));
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                panel.restore(loaded);
                assertEquals(loaded, panel.currentDocument());
                var bound = loaded.recoveryDraft().source();
                var mismatched = new UnfinishedRecoveryDraft(
                        UnfinishedRecoveryDraft.CURRENT_FORMAT_VERSION,
                        new SourceBinding("different-source", bound.width(), bound.height(),
                                bound.calibration(), bound.sourcePlane()),
                        loaded.recoveryDraft().animalIdText(), loaded.recoveryDraft().sectionIdText(),
                        loaded.recoveryDraft().order(), loaded.recoveryDraft().injuredSide(),
                        loaded.recoveryDraft().entryState(),
                        loaded.recoveryDraft().sampledPositionText(), loaded.recoveryDraft().opticalZStepText(),
                        loaded.recoveryDraft().cutThicknessText(), loaded.recoveryDraft().anatomyReviewed(),
                        loaded.recoveryDraft().anatomyStatus(), loaded.recoveryDraft().samplingMethod(),
                        loaded.recoveryDraft().intervalText(), loaded.recoveryDraft().completeCoverage(),
                        loaded.recoveryDraft().compartments(), loaded.recoveryDraft().planeReview());
                var beforeMismatch = panel.currentDocument();
                var badImport = Document.unfinished(mismatched,
                        List.of(SerialSection.missing("fixture", "external", 1, Side.RIGHT,
                                null, AnatomyStatus.NOT_ASSESSED)), loaded.editingState());
                assertThrows(IllegalArgumentException.class, () -> panel.restore(badImport));
                assertEquals(beforeMismatch, panel.currentDocument(),
                        "a source mismatch must be rejected before changing the open recovery");
                assertThrows(IllegalArgumentException.class, () -> panel.importSections(badImport));
                assertEquals(beforeMismatch, panel.currentDocument(),
                        "a source mismatch must not partially merge its section records");
                assertEquals(beforeMismatch, panel.currentDocument(),
                        "a failed file write must leave recovery geometry and strokes intact");
                var restoredGeometry = panel.currentDocument().recoveryDraft()
                        .compartments().get(Compartment.HEMISPHERE);
                assertSamePixelMask(valid.compartments().get(Compartment.HEMISPHERE)
                                .referenceMirror().generatedMirror(),
                        restoredGeometry.referenceMirror().generatedMirror(), 80, 70);
                assertSamePixelMask(valid.compartments().get(Compartment.HEMISPHERE)
                                .referenceMirror().reviewedGeometry(),
                        restoredGeometry.referenceMirror().reviewedGeometry(), 80, 70);
            } finally {
                panel.close();
            }
        });
    }

    @Test void savedBaselineTracksMetadataRecoveryStrokesAndSerialRecords() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-dirty-baseline",
                AnalysisSelection.Mode.PLANE_2D);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] =
                new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                var saved = Document.current(draft(job),
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false));
                panel.restore(saved);
                assertFalse(panel.hasUnsavedChanges());

                ((JTextField) find(panel, "cciAnimalId")).setText("fixture-edited");
                assertTrue(panel.hasUnsavedChanges(), "metadata edits must mark the current workspace dirty");
                panel.restore(panel.currentDocument());
                assertFalse(panel.hasUnsavedChanges(), "restore establishes the normalized saved baseline");

                ((JTextField) find(panel, "cciSectionPositionUm")).setText("position pending");
                var recovery = panel.currentDocument();
                assertNotNull(recovery.recoveryDraft(), "raw incomplete metadata is part of the dirty snapshot");
                assertTrue(panel.hasUnsavedChanges());
                panel.restore(recovery);
                assertFalse(panel.hasUnsavedChanges());

                panel.setSize(1000, 760);
                layout(panel);
                ((JComboBox<?>) find(panel, "cciDrawRole")).setSelectedIndex(1);
                var canvas = find(panel, "cciCanvas");
                canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_PRESSED,
                        System.currentTimeMillis(), 0, canvas.getWidth() / 2,
                        canvas.getHeight() / 2, 1, false, MouseEvent.BUTTON1));
                assertTrue(panel.hasUnsavedChanges(), "unfinished strokes are part of the dirty snapshot");
                panel.restore(panel.currentDocument());
                assertFalse(panel.hasUnsavedChanges());

                ((JTextField) find(panel, "cciSectionId")).setText("section-2");
                ((JSpinner) find(panel, "cciSectionOrder")).setValue(2);
                ((JTextField) find(panel, "cciSectionPositionUm")).setText("200");
                ((JComboBox<?>) find(panel, "cciEntryState"))
                        .setSelectedItem(CciSeriesMeasurements.SectionState.FAILED);
                panel.restore(panel.currentDocument());
                assertFalse(panel.hasUnsavedChanges(), "establish a valid baseline before isolating the series edit");
                ((JButton) find(panel, "cciAddSection")).doClick();
                assertEquals(1, panel.currentDocument().serialSections().size());
                assertTrue(panel.hasUnsavedChanges(), "serial-list edits are part of the dirty snapshot");
            } finally {
                panel.close();
            }
        });
    }

    @Test void restoreRejectsOutOfBoundsRecoveryTraceBeforeChangingWorkspaceAndHistory() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-invalid-recovery-trace",
                AnalysisSelection.Mode.PLANE_2D);
        var valid = draft(job);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] =
                new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                panel.restore(Document.current(valid,
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
                panel.setSize(1000, 760);
                layout(panel);
                ((JComboBox<?>) find(panel, "cciDrawRole")).setSelectedIndex(5);
                var canvas = find(panel, "cciCanvas");
                for (int[] offset : List.of(new int[] {-35, 0}, new int[] {35, 15})) {
                    canvas.dispatchEvent(new MouseEvent(canvas, MouseEvent.MOUSE_PRESSED,
                            System.currentTimeMillis(), 0,
                            canvas.getWidth() / 2 + offset[0],
                            canvas.getHeight() / 2 + offset[1], 1, false,
                            MouseEvent.BUTTON1));
                }
                assertTrue(((JButton) find(panel, "cciUndo")).isEnabled(),
                        "fixture needs geometry history to prove atomic rejection");

                ((JTextField) find(panel, "cciSectionId")).setText("section-2");
                ((JSpinner) find(panel, "cciSectionOrder")).setValue(2);
                ((JComboBox<?>) find(panel, "cciEntryState"))
                        .setSelectedItem(CciSeriesMeasurements.SectionState.FAILED);
                ((JButton) find(panel, "cciAddSection")).doClick();
                assertTrue(((JButton) find(panel, "cciUndoSeries")).isEnabled(),
                        "fixture needs series history to prove atomic rejection");
                var before = panel.currentDocument();
                assertTrue(panel.hasUnsavedChanges());

                var binding = new SourceBinding(valid.sourcePixelSha256(),
                        valid.sourceWidth(), valid.sourceHeight(),
                        valid.sourceCalibration(), valid.sourcePlane());
                var recovery = new UnfinishedRecoveryDraft(
                        UnfinishedRecoveryDraft.CURRENT_FORMAT_VERSION, binding,
                        "fixture", "recovery", 1, Side.RIGHT,
                        CciSeriesMeasurements.SectionState.FAILED, "", "", "",
                        false, AnatomyStatus.NOT_ASSESSED,
                        CciSeriesMeasurements.Method.VARIABLE_POSITION_TRAPEZOID,
                        "", false, before.currentDraft().compartments(),
                        before.currentDraft().planeReview());
                final int width = valid.sourceWidth();
                final int height = valid.sourceHeight();
                var malformed = List.of(
                        new TraceDraft(Compartment.HEMISPHERE, "REFERENCE", "POLYGON", "ADD",
                                List.of(new CciGeometry.Point(width, 10)), null, null),
                        new TraceDraft(Compartment.HEMISPHERE, "REFERENCE", "RECTANGLE", "ADD",
                                List.of(), new CciGeometry.Point(10, height), null),
                        new TraceDraft(Compartment.HEMISPHERE, "MIDLINE", "POLYGON", "ADD",
                                List.of(), null, new CciGeometry.Point(-1, 10)));
                for (int i = 0; i < malformed.size(); i++) {
                    var retained = i == 2 ? List.of(malformed.get(i)) : List.<TraceDraft>of();
                    var active = i == 2
                            ? new TraceDraft(Compartment.HEMISPHERE, "NONE", "POLYGON", "ADD",
                                    List.of(), null, null)
                            : malformed.get(i);
                    var invalid = Document.unfinished(recovery, before.serialSections(),
                            new EditingState(active, retained));
                    assertThrows(IllegalArgumentException.class, () -> panel.restore(invalid));
                    assertEquals(before, panel.currentDocument(),
                            "bad active/retained source points must not mutate forms or geometry");
                    assertTrue(((JButton) find(panel, "cciUndo")).isEnabled(),
                            "geometry history must survive a rejected recovery");
                    assertTrue(((JButton) find(panel, "cciUndoSeries")).isEnabled(),
                            "series history must survive a rejected recovery");
                    assertTrue(panel.hasUnsavedChanges(),
                            "the original saved baseline must survive a rejected recovery");
                }
            } finally {
                panel.close();
            }
        });
    }

    @Test void v2WorkspaceLoadsAndUpgradesWithoutChangingSavedGeometry() throws Exception {
        var job = AnalysisFixtures.job(new AnalysisFixtures.Source(),
                "cci-v2-migration", AnalysisSelection.Mode.PLANE_2D);
        var expected = draft(job);
        var original = new Document(CciWorkspaceStore.SCHEMA, expected,
                CciSeriesMeasurements.SamplingPlan.variablePositions(false),
                List.of(SerialSection.measured(expected)), null);
        var store = new CciWorkspaceStore();
        var path = temporary.resolve("workspace-v2.json");
        store.save(path, original);

        var mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        ObjectNode envelope = (ObjectNode) mapper.readTree(Files.readAllBytes(path));
        envelope.put("schema", CciWorkspaceStore.V2_SCHEMA);
        ObjectNode payload = (ObjectNode) envelope.get("payload");
        payload.put("schema", CciWorkspaceStore.V2_SCHEMA);
        payload.remove("recoveryDraft");
        byte[] oldPayload = mapper.writeValueAsBytes(payload);
        envelope.put("payloadSha256", java.util.HexFormat.of().formatHex(
                java.security.MessageDigest.getInstance("SHA-256").digest(oldPayload)));
        Files.write(path, mapper.writeValueAsBytes(envelope));

        var loaded = store.load(path);
        assertEquals(CciWorkspaceStore.SCHEMA, loaded.schema());
        assertEquals(expected, loaded.currentDraft());
        assertEquals(original.serialSections(), loaded.serialSections());
        assertEquals(original.samplingPlan(), loaded.samplingPlan());
        store.save(path, loaded);
        assertEquals(CciWorkspaceStore.SCHEMA,
                mapper.readTree(Files.readAllBytes(path)).path("schema").asText());
        try (var backups = Files.list(temporary)) {
            assertTrue(backups.anyMatch(candidate -> candidate.getFileName().toString()
                    .startsWith("workspace-v2.json.before-v3-")),
                    "the original v2 bytes remain in the migration backup");
        }
    }
    @Test void navigationRetainsDraftsAndGeometryEditsRequireNewReview() throws Exception {
        var source = new AnalysisFixtures.Source(); var job=AnalysisFixtures.job(source,"cci-ui",AnalysisSelection.Mode.PLANE_2D);
        AtomicReference<CciWorkspacePanel> holder=new AtomicReference<>();
        SwingUtilities.invokeAndWait(()->holder.set(new CciWorkspacePanel(()->job,source)));
        waitIdle(holder.get());
        SwingUtilities.invokeAndWait(()-> {
            var p=holder.get(); p.restore(Document.current(draft(job),CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
            p.setSize(1100,840); layout(p); p.paint(new BufferedImage(1100,840,BufferedImage.TYPE_INT_RGB).getGraphics());
            for (var name : List.of("cciDrawRole", "cciFinishPolygon",
                    "cciCancelDrawing", "cciUndo", "cciRedo", "cciCanvas")) {
                var component = find(p, name);
                assertNotNull(component, name + " must be present in the current-section view");
                assertFalse(insideScrollPane(component), name + " must stay outside a long scroller");
            }
            p.setSize(820, 650);
            layout(p);
            var compactCanvas = find(p, "cciCanvas");
            assertTrue(compactCanvas.getWidth() >= 240,
                    "the compact current-section layout must retain a useful canvas");
            for (var name : List.of("cciDrawRole", "cciFinishPolygon",
                    "cciCancelDrawing", "cciUndo", "cciRedo", "cciCanvas")) {
                assertContained(p, find(p, name), name + " must remain inside the compact workspace");
            }
            var roles=(JComboBox<?>)find(p,"cciDrawRole"); roles.setSelectedIndex(1);
            var canvas=find(p,"cciCanvas");
            canvas.dispatchEvent(new MouseEvent(canvas,MouseEvent.MOUSE_PRESSED,System.currentTimeMillis(),0,canvas.getWidth()/2,canvas.getHeight()/2,1,false,MouseEvent.BUTTON1));
            var before=p.currentDocument().editingState().active(); assertEquals(1,before.points().size());
            roles.setSelectedIndex(2); roles.setSelectedIndex(1); assertEquals(before,p.currentDocument().editingState().active());
            // Cancelling a draft changes no installed outline.
            ((JButton)find(p,"cciCancelDrawing")).doClick(); assertEquals(draft(job).compartments(),p.currentDocument().currentDraft().compartments().entrySet().stream()
                    .filter(e->e.getValue().referenceMirror()!=null).collect(java.util.stream.Collectors.toMap(Map.Entry::getKey,Map.Entry::getValue)));
            ((JButton)find(p,"cciGenerateMirror")).doClick();
            assertTrue(((JCheckBox)find(p,"cciAnatomyReviewed")).isSelected(),
                    "a no-op mirror refresh must not reset reviewed boundary state");
            assertFalse(((JButton)find(p,"cciUndo")).isEnabled(),
                    "a no-op mirror refresh must not add an undo step");
            ((JButton)find(p,"cciUndo")).doClick();
            assertEquals(draft(job).compartments().get(Compartment.HEMISPHERE).referenceMirror(),p.currentDocument().currentDraft().compartments().get(Compartment.HEMISPHERE).referenceMirror());
            ((JCheckBox)find(p,"cciAnatomyReviewed")).setSelected(true);
            ((JButton)find(p,"cciMeasureCurrent")).doClick(); assertTrue(p.busy());
        });
        waitIdle(holder.get());
        SwingUtilities.invokeAndWait(()-> {
            var p=holder.get(); assertEquals(1,((JTable)find(p,"cciSectionResults")).getRowCount());
            if(System.getProperty("atlasalign.analysis.capture")!=null) try {
                capture(p,"cci-section-full",1100,840); capture(p,"cci-section-compact",820,650);
            }catch(Exception e){throw new RuntimeException(e);}
            p.close();
        });
    }

    @Test void embeddedCciKeepsCanvasAndFixedActionsUsableAtAnalyzeSizes() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-embedded-compact",
                AnalysisSelection.Mode.PLANE_2D);
        AtomicReference<AnalysisWorkspacePanel> holder = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            var workspace = new AnalysisWorkspacePanel(() -> job, source);
            workspace.setSize(820, 650);
            holder.set(workspace);
            ((JTabbedPane) find(workspace, "analysisTasks")).setSelectedIndex(2);
        });
        var cci = findCci(holder.get());
        assertNotNull(cci, "selecting the CCI task tab must create its workspace");
        waitIdle(cci);
        SwingUtilities.invokeAndWait(() -> {
            var workspace = holder.get();
            try {
                var canvas = find(workspace, "cciCanvas");
                var caution = (JLabel) find(workspace, "cciPlaneCaution");
                var details = find(workspace, "cciPlaneDetails");
                var areaResults = find(workspace, "cciSectionResultPanel");
                assertNotNull(canvas);
                assertTrue(caution.getText().contains("CAUTION"),
                        "the plane warning must remain visible while details are collapsed");
                assertFalse(details.isVisible(),
                        "comparability controls must start collapsed in the embedded workspace");
                assertFalse(areaResults.isVisible(),
                        "the empty area table must not consume canvas height before results exist");
                for (int[] size : new int[][] {{820, 650}, {1020, 760}}) {
                    workspace.setSize(size[0], size[1]);
                    layout(workspace);
                    assertTrue(canvas.getWidth() >= 240,
                            "embedded CCI must retain the minimum useful canvas width");
                    assertTrue(canvas.getHeight() >= (size[0] == 820 ? 140 : 200),
                            "embedded CCI canvas must not collapse at " + size[0] + "x" + size[1]);
                    for (var name : List.of("cciDrawRole", "cciFinishPolygon",
                            "cciCancelDrawing", "cciUndo", "cciRedo", "cciCanvas")) {
                        var component = find(workspace, name);
                        assertFalse(insideScrollPane(component),
                                name + " must stay outside a long scroller");
                        assertContained(workspace, component,
                                name + " must fit in the embedded workspace");
                    }
                }
                ((JButton) find(workspace, "cciPlaneDetailsToggle")).doClick();
                assertTrue(details.isVisible(), "the full comparability controls must remain available");
                ((JButton) find(workspace, "cciPlaneDetailsToggle")).doClick();
                assertFalse(details.isVisible());
            } finally {
                workspace.close();
            }
        });
    }

    @Test void embeddedSerialViewKeepsRecordsAndHistoryVisibleBeforeAndAfterSummary() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-serial-compact",
                AnalysisSelection.Mode.PLANE_2D);
        var d = draft(job);
        var doc = new Document(CciWorkspaceStore.SCHEMA, d,
                CciSeriesMeasurements.SamplingPlan.equalInterval(60, true),
                List.of(SerialSection.measured(d),
                        SerialSection.missing("fixture", "s2", 2, Side.RIGHT, 60., AnatomyStatus.NOT_ASSESSED),
                        SerialSection.missing("fixture", "s3", 3, Side.RIGHT, 120., AnatomyStatus.NOT_ASSESSED),
                        SerialSection.missing("fixture", "s4", 4, Side.RIGHT, 180., AnatomyStatus.NOT_ASSESSED)), null);
        AtomicReference<AnalysisWorkspacePanel> holder = new AtomicReference<>();
        SwingUtilities.invokeAndWait(() -> {
            var workspace = new AnalysisWorkspacePanel(() -> job, source);
            // Windows supplies taller native controls; model that extra chrome on other systems.
            if (!System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).startsWith("windows"))
                workspace.setBorder(BorderFactory.createCompoundBorder(workspace.getBorder(),
                        BorderFactory.createEmptyBorder(0, 0, 20, 0)));
            workspace.restore(job);
            holder.set(workspace);
            ((JTabbedPane) find(workspace, "analysisTasks")).setSelectedIndex(2);
        });
        var cci = findCci(holder.get());
        waitIdle(cci);
        try {
            SwingUtilities.invokeAndWait(() -> {
                cci.restore(doc);
                ((JTabbedPane) find(cci, "cciTabs")).setSelectedIndex(1);
                assertSerialControlsFit(holder.get(), false);
                ((JButton) find(cci, "cciMeasureSeries")).doClick();
            });
            waitIdle(cci);
            SwingUtilities.invokeAndWait(() -> {
                assertSerialControlsFit(holder.get(), true);
                assertEquals(doc.serialSections(), cci.currentDocument().serialSections(),
                        "resizing and viewing results must retain exact section records");
                assertEquals(doc.samplingPlan(), cci.currentDocument().samplingPlan(),
                        "layout must preserve the reviewed sampling plan");
            });
        } finally {
            SwingUtilities.invokeAndWait(() -> holder.get().close());
        }
    }

    private static void assertSerialControlsFit(AnalysisWorkspacePanel workspace,
            boolean summaryPresent) {
        // Exercise a platform with taller scrollbars than the local default.
        var recordsForSizing = (JTable) find(workspace, "cciSerialSections");
        enlargeTableChrome(recordsForSizing);
        var summaryForSizing = (JTable) find(workspace, "cciSeriesResults");
        if (summaryForSizing != null) enlargeTableChrome(summaryForSizing);
        for (int[] size : new int[][] {{820, 650}, {1020, 760}, {1280, 900}}) {
            workspace.setSize(size[0], size[1]);
            layout(workspace);
            var records = (JTable) find(workspace, "cciSerialSections");
            var viewport = (JViewport) records.getParent();
            assertTrue(viewport.getExtentSize().height >= records.getRowHeight() * 2,
                    "at least two section rows must remain visible at " + size[0] + "x" + size[1]
                            + "; viewport=" + viewport.getExtentSize()
                            + "; scroll=" + viewport.getParent().getBounds()
                            + "; split=" + viewport.getParent().getParent().getBounds());
            for (var name : List.of("cciAddSection", "cciReplaceSection", "cciImportSections",
                    "cciRemoveSection", "cciUndoSeries", "cciRedoSeries", "cciMeasureSeries",
                    "cciCompleteCoverage", "cciSamplingMethod", "cciIntervalUm")) {
                var action = find(workspace, name);
                assertTrue(action.isVisible(), name + " must remain visible");
                assertContained(workspace, action, name + " must fit beside the serial tables");
            }
            var coverage = find(workspace, "cciCompleteCoverage");
            assertTrue(coverage.getWidth() >= coverage.getPreferredSize().width,
                    "the complete-coverage label must remain readable");
            assertTrue(find(workspace, "cciIntervalUm").getWidth() >= 60,
                    "the section interval field must remain usable");
            assertTrue(find(workspace, "cciSamplingMethod").getWidth() >= 140,
                    "the sampling method must remain usable");
            var summary = (JTable) find(workspace, "cciSeriesResults");
            if (summaryPresent) {
                assertNotNull(summary);
                assertTrue(((JViewport) summary.getParent()).getExtentSize().height
                        >= summary.getRowHeight(), "the calculated summary needs a visible row at "
                                + size[0] + "x" + size[1] + "; viewport="
                                + ((JViewport) summary.getParent()).getExtentSize()
                                + "; scroll=" + summary.getParent().getParent().getBounds()
                                + "; split=" + summary.getParent().getParent().getParent().getBounds());
            } else {
                assertNull(summary, "an empty summary must not take space from section records");
            }
        }
    }

    private static void enlargeTableChrome(JTable table) {
        var header = table.getTableHeader();
        var headerSize = header.getPreferredSize();
        header.setPreferredSize(new java.awt.Dimension(headerSize.width, Math.max(23, headerSize.height)));
        var scroll = (JScrollPane) table.getParent().getParent();
        var bar = scroll.getHorizontalScrollBar();
        var barSize = bar.getPreferredSize();
        bar.setPreferredSize(new java.awt.Dimension(barSize.width, Math.max(26, barSize.height)));
    }

    @Test void artifactRefreshKeepsExactGeneratedAndEditedReferenceAndUndoRestoresRoles() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source,"cci-artifact-refresh",AnalysisSelection.Mode.PLANE_2D);
        var original = draft(job);
        var before = original.compartments().get(Compartment.HEMISPHERE);
        var changedArtifacts = rectangle("new-tear", 65, 23, 5, 7);
        var preparedGeometry = new GeometryData(before.originalReferenceGeometry(),
                before.referenceMirror(), before.observedInjuredFootprint(),
                changedArtifacts, null,
                before.artifactExclusionMirror(), before.lesionOrCavity());
        var prepared = withGeometry(original, Compartment.HEMISPHERE, preparedGeometry);
        var exactReference = preparedGeometry.referenceMirror();
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                panel.restore(Document.current(prepared,
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
                var beforeRefresh = panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE);
                assertSame(exactReference, beforeRefresh.referenceMirror());
                ((JButton)find(panel,"cciGenerateMirror")).doClick();
                var refreshed = panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE);
                assertSame(exactReference, refreshed.referenceMirror(),
                        "artifact-only refresh must retain the exact reference mirror instance");
                assertEquals(exactReference.generatedMirror(), refreshed.referenceMirror().generatedMirror());
                assertEquals(exactReference.reviewedGeometry(), refreshed.referenceMirror().reviewedGeometry());
                assertSamePixelMask(exactReference.generatedMirror(),
                        refreshed.referenceMirror().generatedMirror(), 80, 70);
                assertSamePixelMask(exactReference.reviewedGeometry(),
                        refreshed.referenceMirror().reviewedGeometry(), 80, 70);
                assertEquals(changedArtifacts,
                        refreshed.artifactExclusionMirror().sourceGeometry());
                var expectedArtifact = CciGeometry.mirror(changedArtifacts,
                        before.referenceMirror().midline(), job.source().metadata().calibration());
                assertEquals(expectedArtifact, refreshed.artifactExclusionMirror());
                assertNull(refreshed.currentMidline(),
                        "refreshing an authenticated saved mirror must not invent a draft midline");
                assertSamePixelMask(expectedArtifact.reviewedGeometry(),
                        refreshed.artifactExclusionMirror().reviewedGeometry(), 80, 70);
                assertFalse(((JCheckBox)find(panel,"cciAnatomyReviewed")).isSelected(),
                        "a committed artifact change still requires boundary review");
                assertTrue(((JButton)find(panel,"cciUndo")).isEnabled());
                ((JButton)find(panel,"cciUndo")).doClick();
                var undone = panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE);
                assertEquals(preparedGeometry, undone);
                assertSamePixelMask(before.referenceMirror().generatedMirror(),
                        undone.referenceMirror().generatedMirror(), 80, 70);
                assertSamePixelMask(before.referenceMirror().reviewedGeometry(),
                        undone.referenceMirror().reviewedGeometry(), 80, 70);
            } finally { panel.close(); }
        });
    }

    @Test void referenceOrMidlineRebuildWaitsForApplyAndCancelIsGeometryNeutral() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source,"cci-explicit-rebuild",AnalysisSelection.Mode.PLANE_2D);
        var original = draft(job);
        var installed = original.compartments().get(Compartment.HEMISPHERE);
        var changedReference = rectangle("replacement-reference", 7, 6, 22, 47);
        var staleGeometry = new GeometryData(changedReference,
                installed.referenceMirror(), installed.observedInjuredFootprint(),
                installed.artifactExclusions(), installed.currentMidline(),
                installed.artifactExclusionMirror(), installed.lesionOrCavity());
        var prepared = withGeometry(original, Compartment.HEMISPHERE, staleGeometry);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                panel.restore(Document.current(prepared,
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
                var beforePreview = panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE);
                ((JButton)find(panel,"cciGenerateMirror")).doClick();
                assertEquals(beforePreview, panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE),
                        "preview must not replace the installed geometry");
                assertTrue(((JButton)find(panel,"cciApplyMirrorRebuild")).isEnabled());
                assertTrue(((JLabel)find(panel,"cciStatus")).getText().contains("Preview"));
                ((JButton)find(panel,"cciCancelMirrorRebuild")).doClick();
                assertEquals(beforePreview, panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE),
                        "cancel must retain every installed role exactly");

                ((JButton)find(panel,"cciGenerateMirror")).doClick();
                ((JButton)find(panel,"cciApplyMirrorRebuild")).doClick();
                var rebuilt = panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE);
                var expectedReference = CciGeometry.mirror(changedReference,
                        installed.currentMidline(), job.source().metadata().calibration());
                var expectedArtifact = CciGeometry.mirror(installed.artifactExclusions(),
                        installed.currentMidline(), job.source().metadata().calibration());
                assertEquals(expectedReference, rebuilt.referenceMirror());
                assertEquals(expectedArtifact, rebuilt.artifactExclusionMirror());
                assertSamePixelMask(expectedArtifact.reviewedGeometry(),
                        rebuilt.artifactExclusionMirror().reviewedGeometry(), 80, 70);
                assertSamePixelMask(expectedReference.generatedMirror(),
                        rebuilt.referenceMirror().generatedMirror(), 80, 70);
                assertSamePixelMask(expectedReference.reviewedGeometry(),
                        rebuilt.referenceMirror().reviewedGeometry(), 80, 70);
                assertTrue(((JButton)find(panel,"cciUndo")).isEnabled());
                ((JButton)find(panel,"cciUndo")).doClick();
                var restored = panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE);
                assertEquals(beforePreview, restored,
                        "one Undo must restore all pre-rebuild roles and their exact vertices");
                assertSamePixelMask(beforePreview.referenceMirror().generatedMirror(),
                        restored.referenceMirror().generatedMirror(), 80, 70);
                assertSamePixelMask(beforePreview.referenceMirror().reviewedGeometry(),
                        restored.referenceMirror().reviewedGeometry(), 80, 70);
                assertSamePixelMask(beforePreview.artifactExclusionMirror().reviewedGeometry(),
                        restored.artifactExclusionMirror().reviewedGeometry(), 80, 70);
            } finally { panel.close(); }
        });
    }

    @Test void changedMidlineRequiresAnExplicitRebuildAndUndoRestoresPriorMirror() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-midline-rebuild",
                AnalysisSelection.Mode.PLANE_2D);
        var original = draft(job);
        var installed = original.compartments().get(Compartment.HEMISPHERE);
        var changedMidline = new Midline(new CciGeometry.Point(37, 0),
                new CciGeometry.Point(37, 69));
        var changedGeometry = new GeometryData(installed.originalReferenceGeometry(),
                installed.referenceMirror(), installed.observedInjuredFootprint(),
                installed.artifactExclusions(), changedMidline,
                installed.artifactExclusionMirror(), installed.lesionOrCavity());
        var prepared = withGeometry(original, Compartment.HEMISPHERE,
                changedGeometry);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] =
                new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                panel.restore(Document.current(prepared,
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
                var before = panel.currentDocument().currentDraft().compartments()
                        .get(Compartment.HEMISPHERE);
                ((JButton) find(panel, "cciGenerateMirror")).doClick();
                assertEquals(before, panel.currentDocument().currentDraft()
                        .compartments().get(Compartment.HEMISPHERE),
                        "changing the midline must leave the installed mirror untouched during preview");
                assertTrue(((JButton) find(panel,
                        "cciApplyMirrorRebuild")).isEnabled());
                ((JButton) find(panel, "cciApplyMirrorRebuild")).doClick();
                var rebuilt = panel.currentDocument().currentDraft().compartments()
                        .get(Compartment.HEMISPHERE);
                var expectedReference = CciGeometry.mirror(
                        installed.originalReferenceGeometry(), changedMidline,
                        job.source().metadata().calibration());
                var expectedArtifact = CciGeometry.mirror(
                        installed.artifactExclusions(), changedMidline,
                        job.source().metadata().calibration());
                assertEquals(changedMidline, rebuilt.currentMidline());
                assertEquals(expectedReference, rebuilt.referenceMirror());
                assertEquals(expectedArtifact, rebuilt.artifactExclusionMirror());
                assertSamePixelMask(expectedReference.generatedMirror(),
                        rebuilt.referenceMirror().generatedMirror(), 80, 70);
                assertSamePixelMask(expectedReference.reviewedGeometry(),
                        rebuilt.referenceMirror().reviewedGeometry(), 80, 70);
                ((JButton) find(panel, "cciUndo")).doClick();
                var undone = panel.currentDocument().currentDraft().compartments()
                        .get(Compartment.HEMISPHERE);
                assertEquals(before, undone,
                        "one Undo restores the prior midline and mirror roles");
                assertSamePixelMask(before.referenceMirror().reviewedGeometry(),
                        undone.referenceMirror().reviewedGeometry(), 80, 70);
            } finally {
                panel.close();
            }
        });
    }

    @Test void saveReadinessNamesMissingIdentityAndEqualIntervalBeforeChoosingAFile() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source,"cci-save-readiness",AnalysisSelection.Mode.PLANE_2D);
        var savedGeometry = draft(job);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                var readiness = (JLabel)find(panel,"cciSaveReadiness");
                var animal = (JTextField)find(panel,"cciAnimalId");
                var method = (JComboBox<?>)find(panel,"cciSamplingMethod");
                var interval = (JTextField)find(panel,"cciIntervalUm");
            panel.restore(Document.current(savedGeometry,
                    CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
            var exactGeometry = panel.currentDocument().currentDraft().compartments();
                animal.setText("");
                assertTrue(readiness.getText().contains("Animal ID is required"));
                var unfinishedIdentity = panel.currentDocument();
                assertNotNull(unfinishedIdentity.recoveryDraft());
                assertNull(unfinishedIdentity.currentDraft());
                assertNull(unfinishedIdentity.samplingPlan());
                assertEquals("", unfinishedIdentity.recoveryDraft().animalIdText());
                animal.setText("fixture");
            assertEquals(exactGeometry, panel.currentDocument().currentDraft().compartments());
                method.setSelectedItem(CciSeriesMeasurements.Method.EQUAL_INTERVAL_SUM);
                interval.setText("");
                assertTrue(readiness.getText().contains("positive section interval"));
                var unfinishedPlan = panel.currentDocument();
                assertNotNull(unfinishedPlan.recoveryDraft());
                assertNull(unfinishedPlan.samplingPlan());
                assertEquals("", unfinishedPlan.recoveryDraft().intervalText());
            interval.setText("60");
            assertEquals(exactGeometry, panel.currentDocument().currentDraft().compartments(),
                    "a failed save prerequisite must retain every CCI role");
            } finally { panel.close(); }
        });
    }
    @Test void calibrationOrPlaneMismatchCannotRestoreAndMissingIsNotMeasured() throws Exception {
        var source=new AnalysisFixtures.Source(); var job=AnalysisFixtures.job(source,"cci-plane",AnalysisSelection.Mode.PLANE_2D);
        var d=draft(job); var wrong=new Draft(d.animalId(),d.sectionId(),d.order(),d.injuredSide(),null,null,null,80,70,
                d.sourceCalibration(),d.sourcePixelSha256(),new SourcePlane(1,3,2,job.sourceContext()),true,d.anatomyStatus(),d.compartments());
        AtomicReference<CciWorkspacePanel> holder=new AtomicReference<>();
        SwingUtilities.invokeAndWait(()->holder.set(new CciWorkspacePanel(()->job,source))); waitIdle(holder.get());
        SwingUtilities.invokeAndWait(()-> {
            assertThrows(IllegalArgumentException.class,()->holder.get().restore(Document.current(wrong,CciSeriesMeasurements.SamplingPlan.variablePositions(false))));
            holder.get().close();
        });
        assertThrows(IllegalArgumentException.class,()->new SerialSection("fixture","s",1,Side.RIGHT,null,
                CciSeriesMeasurements.SectionState.MEASURED,null,false,AnatomyStatus.NOT_ASSESSED));
    }
    @Test void serialViewRetainsMissingSectionsAndShowsPartialCoverage() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = AnalysisFixtures.job(source,"cci-series-ui",AnalysisSelection.Mode.PLANE_2D);
        var d = draft(job); var doc = new Document(CciWorkspaceStore.SCHEMA, d,
                CciSeriesMeasurements.SamplingPlan.equalInterval(60, true),
                List.of(SerialSection.measured(d), SerialSection.missing("fixture","section-2",2,Side.RIGHT,60.,AnatomyStatus.NOT_ASSESSED)), null);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job, source)); waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            holder[0].restore(doc); ((JTabbedPane)find(holder[0],"cciTabs")).setSelectedIndex(1);
            assertEquals(2, ((JTable)find(holder[0],"cciSerialSections")).getRowCount());
            ((JButton)find(holder[0],"cciMeasureSeries")).doClick();
        });
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var seriesResults = (JTable)find(holder[0],"cciSeriesResults");
            var areaResults = (JTable)find(holder[0],"cciSectionResults");
            assertTrue(seriesResults.getRowCount() > 0);
            assertEquals("Animal", areaResults.getColumnName(0));
            assertEquals("Section", areaResults.getColumnName(1));
            assertEquals("Order", areaResults.getColumnName(2));
            assertEquals("fixture", areaResults.getValueAt(0, 0));
            assertEquals("section-1", areaResults.getValueAt(0, 1));
            assertEquals(1, areaResults.getValueAt(0, 2));
            assertTrue(((JLabel)find(holder[0],"cciSeriesResultState")).getText()
                    .contains("animal fixture"));
            assertEquals(doc.serialSections(), holder[0].currentDocument().serialSections());
            if(System.getProperty("atlasalign.analysis.capture")!=null) try {
                capture(holder[0],"cci-serial-full",1100,840); capture(holder[0],"cci-serial-compact",820,650);
            }catch(Exception e){throw new RuntimeException(e);}
            var tabs = (JTabbedPane)find(holder[0],"cciTabs");
            tabs.setSelectedIndex(0);
            assertTrue(((JLabel)find(holder[0],"cciSectionResultState")).getText()
                    .contains("Serial section area detail"));
            tabs.setSelectedIndex(1);
            ((JTable)find(holder[0],"cciSerialSections")).setRowSelectionInterval(0, 0);
            ((JButton)find(holder[0],"cciRemoveSection")).doClick();
            assertEquals(1, ((JTable)find(holder[0],"cciSerialSections")).getRowCount());
            assertEquals(1, seriesResults.getRowCount(),
                    "the last calculated serial result remains visible as historical");
            assertTrue(((JLabel)find(holder[0],"cciSeriesResultState")).getText()
                    .startsWith("Historical serial result"));
            assertTrue(((JLabel)find(holder[0],"cciSectionResultState")).getText()
                    .startsWith("Historical serial area detail"));
            assertTrue(((JButton)find(holder[0], "cciUndoSeries")).isEnabled());
            assertFalse(((JButton)find(holder[0], "cciUndo")).isEnabled(),
                    "series history must not enable geometry Undo");
            ((JButton)find(holder[0], "cciUndoSeries")).doClick();
            assertEquals(doc.serialSections(), holder[0].currentDocument().serialSections(),
                    "Undo series restores exact record identities and order");
            assertTrue(((JLabel)find(holder[0], "cciSeriesResultState")).getText()
                    .startsWith("Calculation finished"),
                    "restoring the measured input revision makes its saved result current again");
            assertTrue(((JLabel)find(holder[0], "cciSectionResultState")).getText()
                    .startsWith("Serial section area detail"));
            ((JButton)find(holder[0], "cciRedoSeries")).doClick();
            assertEquals(1, ((JTable)find(holder[0], "cciSerialSections")).getRowCount());
            assertTrue(((JLabel)find(holder[0], "cciSeriesResultState")).getText()
                    .startsWith("Historical serial result"));
            holder[0].close();
        });
    }

    @Test void addReplaceAndRemoveUseIndependentExactSeriesUndoRedo() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-series-history", AnalysisSelection.Mode.PLANE_2D);
        var measured = draft(job);
        var first = SerialSection.missing("fixture", "section-1", 1,
                Side.RIGHT, null, AnatomyStatus.NOT_ASSESSED);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                panel.restore(new Document(CciWorkspaceStore.SCHEMA, measured,
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false),
                        List.of(first), null));
                var initial = panel.currentDocument().serialSections();
                ((JComboBox<?>) find(panel, "cciEntryState"))
                        .setSelectedItem(CciSeriesMeasurements.SectionState.MISSING);
                ((JTextField) find(panel, "cciSectionId")).setText("section-2");
                ((JSpinner) find(panel, "cciSectionOrder")).setValue(2);
                ((JTextField) find(panel, "cciSectionPositionUm")).setText("60");
                ((JButton) find(panel, "cciAddSection")).doClick();
                var added = panel.currentDocument().serialSections();
                assertEquals(2, added.size());
                assertTrue(((JButton) find(panel, "cciUndoSeries")).isEnabled());
                assertFalse(((JButton) find(panel, "cciUndo")).isEnabled());
                ((JButton) find(panel, "cciUndoSeries")).doClick();
                assertEquals(initial, panel.currentDocument().serialSections());
                ((JButton) find(panel, "cciRedoSeries")).doClick();
                assertEquals(added, panel.currentDocument().serialSections());

                ((JTable) find(panel, "cciSerialSections")).setRowSelectionInterval(1, 1);
                ((JTextField) find(panel, "cciSectionId")).setText("section-3");
                ((JSpinner) find(panel, "cciSectionOrder")).setValue(3);
                ((JTextField) find(panel, "cciSectionPositionUm")).setText("120");
                ((JButton) find(panel, "cciReplaceSection")).doClick();
                var replaced = panel.currentDocument().serialSections();
                assertEquals(List.of("section-1", "section-3"),
                        replaced.stream().map(SerialSection::sectionId).toList());
                ((JButton) find(panel, "cciUndoSeries")).doClick();
                assertEquals(added, panel.currentDocument().serialSections());
                ((JButton) find(panel, "cciRedoSeries")).doClick();
                assertEquals(replaced, panel.currentDocument().serialSections());

                ((JTable) find(panel, "cciSerialSections")).setRowSelectionInterval(0, 0);
                ((JButton) find(panel, "cciRemoveSection")).doClick();
                var removed = panel.currentDocument().serialSections();
                assertEquals(1, removed.size());
                ((JButton) find(panel, "cciUndoSeries")).doClick();
                assertEquals(replaced, panel.currentDocument().serialSections());
                ((JButton) find(panel, "cciRedoSeries")).doClick();
                assertEquals(removed, panel.currentDocument().serialSections());

                ((JComboBox<?>) find(panel, "cciInjuredSide")).setSelectedItem(Side.LEFT);
                ((JTextField) find(panel, "cciSectionId")).setText("wrong-side");
                ((JSpinner) find(panel, "cciSectionOrder")).setValue(4);
                ((JButton) find(panel, "cciAddSection")).doClick();
                assertEquals(removed, panel.currentDocument().serialSections(),
                        "side-conflicting add must fail before committing or entering history");
                ((JButton) find(panel, "cciUndoSeries")).doClick();
                assertEquals(replaced, panel.currentDocument().serialSections(),
                        "the rejected side conflict must not add an Undo transaction");
            } finally {
                panel.close();
            }
        });
    }

    @Test void serialAreaOnlyShowsMeasuredSectionAreasAndLeavesVolumesUncalculated() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source, "cci-area-only-ui",
                AnalysisSelection.Mode.PLANE_2D);
        var measured = draft(job);
        var document = new Document(CciWorkspaceStore.SCHEMA, measured,
                CciSeriesMeasurements.SamplingPlan.variablePositions(false),
                List.of(SerialSection.measured(measured)), null);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] =
                new CciWorkspacePanel(() -> job, source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            holder[0].restore(document);
            ((JTabbedPane) find(holder[0], "cciTabs")).setSelectedIndex(1);
            ((JButton) find(holder[0], "cciMeasureSeries")).doClick();
        });
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder[0];
            try {
                var series = (JTable) find(panel, "cciSeriesResults");
                var areas = (JTable) find(panel, "cciSectionResults");
                assertEquals(1, series.getRowCount());
                assertEquals(CciSeriesMeasurements.Status.AREA_ONLY,
                        series.getValueAt(0, series.getColumnModel().getColumnIndex("Status")));
                assertEquals("fixture", areas.getValueAt(0,
                        areas.getColumnModel().getColumnIndex("Animal")));
                assertEquals("section-1", areas.getValueAt(0,
                        areas.getColumnModel().getColumnIndex("Section")));
                assertTrue(series.getValueAt(0,
                        series.getColumnModel().getColumnIndex("Reference area mm²")) instanceof Number);
                assertTrue(String.valueOf(series.getValueAt(0,
                        series.getColumnModel().getColumnIndex("Reference mm³")))
                        .contains("Not calculated — one measured section"));
                assertTrue(String.valueOf(((JLabel) find(panel,
                        "cciSeriesResultState")).getText()).contains("one measured section · area only"));
            } finally {
                panel.close();
            }
        });
    }

    @Test void savedSectionIgnoresOnlyUntouchedOtherCompartmentWhenImported() {
        var d = draft(AnalysisFixtures.job(new AnalysisFixtures.Source(),"cci-import",AnalysisSelection.Mode.PLANE_2D));
        var compartments = new java.util.EnumMap<Compartment,GeometryData>(Compartment.class);
        compartments.putAll(d.compartments());
        compartments.put(Compartment.CORTEX, new GeometryData(null,null,null,null,null,null,null));
        var withEmpty = new Draft(d.animalId(),d.sectionId(),d.order(),d.injuredSide(),d.sampledSectionPositionMicrons(),
                d.opticalZStepMicrons(),d.cutSectionThicknessMicrons(),d.sourceWidth(),d.sourceHeight(),d.sourceCalibration(),
                d.sourcePixelSha256(),d.sourcePlane(),d.anatomyReviewed(),d.anatomyStatus(),compartments);
        assertEquals(d.toDomain(),withEmpty.toDomain());
        compartments.put(Compartment.CORTEX,new GeometryData(rectangle("unfinished",1,1,2,2),null,null,null,null,null,null));
        var unfinished = new Draft(d.animalId(),d.sectionId(),d.order(),d.injuredSide(),d.sampledSectionPositionMicrons(),
                d.opticalZStepMicrons(),d.cutSectionThicknessMicrons(),d.sourceWidth(),d.sourceHeight(),d.sourceCalibration(),
                d.sourcePixelSha256(),d.sourcePlane(),d.anatomyReviewed(),d.anatomyStatus(),compartments);
        assertThrows(IllegalArgumentException.class,unfinished::toDomain);
    }

    @Test void importConflictsLeaveEveryExistingSectionAndDraftUnchanged() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source,"cci-atomic-import",AnalysisSelection.Mode.PLANE_2D);
        var d = draft(job);
        var existing = SerialSection.missing("fixture","existing",9,Side.RIGHT,900.,AnatomyStatus.NOT_ASSESSED);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job,source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var p = holder[0];
            try {
                p.restore(new Document(CciWorkspaceStore.SCHEMA,d,
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false),List.of(existing),null));
                var before = p.currentDocument();
                var first = SerialSection.missing("fixture","first",2,Side.RIGHT,60.,AnatomyStatus.NOT_ASSESSED);
                for (var conflict : List.of(
                        SerialSection.missing("other-animal","second",3,Side.RIGHT,90.,AnatomyStatus.NOT_ASSESSED),
                        SerialSection.missing("fixture","existing",3,Side.RIGHT,90.,AnatomyStatus.NOT_ASSESSED),
                        SerialSection.missing("fixture","second",2,Side.RIGHT,90.,AnatomyStatus.NOT_ASSESSED),
                        SerialSection.missing("fixture","second",3,Side.RIGHT,900.,AnatomyStatus.NOT_ASSESSED))) {
                    var imported = new Document(CciWorkspaceStore.SCHEMA,d,before.samplingPlan(),List.of(first,conflict),null);
                    assertThrows(IllegalArgumentException.class,() -> p.importSections(imported));
                    assertEquals(before,p.currentDocument());
                    assertEquals(1,((JTable)find(p,"cciSerialSections")).getRowCount());
                }
                var other = reidentify(d,"other-animal","current",1,0.);
                assertThrows(IllegalArgumentException.class,() -> p.importSections(
                        new Document(CciWorkspaceStore.SCHEMA,other,before.samplingPlan(),List.of(first),null)));
                assertEquals(before,p.currentDocument());
            } finally { p.close(); }
        });
    }

    @Test void importKeepsExactMeasuredGeometryAndSkipsOnlyRedundantCurrentRecord() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source,"cci-exact-import",AnalysisSelection.Mode.PLANE_2D);
        var d = draft(job);
        var measured = SerialSection.measured(d);
        var missing = SerialSection.missing("fixture","second",2,Side.RIGHT,60.,AnatomyStatus.NOT_ASSESSED);
        var document = new Document(CciWorkspaceStore.SCHEMA,d,
                CciSeriesMeasurements.SamplingPlan.variablePositions(false),List.of(missing,measured),null);
        var store = new CciWorkspaceStore();
        var path = temporary.resolve("import.json"); store.save(path,document);
        var loaded = store.load(path);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job,source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var p = holder[0];
            try {
                var before = p.currentDocument().currentDraft();
                p.importSections(loaded);
                assertEquals(List.of(measured,missing),p.currentDocument().serialSections());
                assertEquals(d.compartments(),p.currentDocument().serialSections().get(0).measuredDraft().compartments());
                assertEquals(before,p.currentDocument().currentDraft());
                assertTrue(((JLabel)find(p,"cciStatus")).getText().startsWith("Loaded 2"));
                var after = p.currentDocument();
                assertThrows(IllegalArgumentException.class,() -> p.importSections(loaded));
                assertEquals(after,p.currentDocument());
                assertTrue(((JButton) find(p, "cciUndoSeries")).isEnabled());
                assertFalse(((JButton) find(p, "cciUndo")).isEnabled());
                ((JButton) find(p, "cciUndoSeries")).doClick();
                assertTrue(p.currentDocument().serialSections().isEmpty());
                ((JButton) find(p, "cciRedoSeries")).doClick();
                assertEquals(after.serialSections(), p.currentDocument().serialSections(),
                        "one series transaction restores exact imported identities and order");
                // The real editor snapshot adds untouched cortex controls to
                // the current draft, while its measured serial row stays exact.
                p.restore(loaded);
                var editorSaved = p.currentDocument();
                p.restore(Document.current(d,loaded.samplingPlan()));
                p.importSections(editorSaved);
                assertEquals(List.of(measured,missing),p.currentDocument().serialSections());
            } finally { p.close(); }
        });
    }

    @Test void unfinishedImportDraftIsReportedWhileValidListedSectionsAreKept() throws Exception {
        var source = new AnalysisFixtures.Source();
        var job = AnalysisFixtures.job(source,"cci-draft-import",AnalysisSelection.Mode.PLANE_2D);
        var d = draft(job);
        var unfinished = new Draft(d.animalId(),d.sectionId(),d.order(),d.injuredSide(),0.,null,null,
                d.sourceWidth(),d.sourceHeight(),d.sourceCalibration(),d.sourcePixelSha256(),d.sourcePlane(),
                false,AnatomyStatus.NOT_ASSESSED,Map.of());
        var missing = SerialSection.missing("fixture","second",2,Side.RIGHT,60.,AnatomyStatus.NOT_ASSESSED);
        final CciWorkspacePanel[] holder = {null};
        SwingUtilities.invokeAndWait(() -> holder[0] = new CciWorkspacePanel(() -> job,source));
        waitIdle(holder[0]);
        SwingUtilities.invokeAndWait(() -> {
            var p = holder[0];
            try {
                p.importSections(new Document(CciWorkspaceStore.SCHEMA,unfinished,
                        CciSeriesMeasurements.SamplingPlan.variablePositions(false),List.of(missing),null));
                assertEquals(List.of(missing),p.currentDocument().serialSections());
                assertTrue(((JLabel)find(p,"cciStatus")).getText().contains("Current draft was not imported"));
            } finally { p.close(); }
        });
    }

    private static Draft withGeometry(Draft d, Compartment compartment,
            GeometryData replacement) {
        var compartments = new EnumMap<Compartment, GeometryData>(Compartment.class);
        compartments.putAll(d.compartments());
        compartments.put(compartment, replacement);
        return new Draft(d.animalId(), d.sectionId(), d.order(), d.injuredSide(),
                d.sampledSectionPositionMicrons(), d.opticalZStepMicrons(),
                d.cutSectionThicknessMicrons(), d.sourceWidth(), d.sourceHeight(),
                d.sourceCalibration(), d.sourcePixelSha256(), d.sourcePlane(),
                d.anatomyReviewed(), d.anatomyStatus(), compartments, d.planeReview());
    }
    private static void assertSamePixelMask(Shape expected, Shape actual,
            int width, int height) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                assertEquals(expected.containsSourcePixel(x, y),
                        actual.containsSourcePixel(x, y),
                        "pixel membership differs at (" + x + ", " + y + ")");
            }
        }
    }

    private static Draft reidentify(Draft d,String animal,String section,int order,Double position) {
        return new Draft(animal,section,order,d.injuredSide(),position,d.opticalZStepMicrons(),
                d.cutSectionThicknessMicrons(),d.sourceWidth(),d.sourceHeight(),d.sourceCalibration(),
                d.sourcePixelSha256(),d.sourcePlane(),d.anatomyReviewed(),d.anatomyStatus(),d.compartments(),d.planeReview());
    }
    static Component find(Container c,String name) {
        for(var child:c.getComponents()){if(name.equals(child.getName()))return child; if(child instanceof Container nest){var f=find(nest,name);if(f!=null)return f;}} return null;
    }
    private static boolean insideScrollPane(Component component) {
        for (Component current = component; current != null; current = current.getParent()) {
            if (current instanceof JScrollPane) return true;
        }
        return false;
    }
    private static CciWorkspacePanel findCci(Component component) {
        if (component instanceof CciWorkspacePanel cci) return cci;
        if (component instanceof Container container) {
            for (var child : container.getComponents()) {
                var match = findCci(child);
                if (match != null) return match;
            }
        }
        return null;
    }
    private static void assertContained(Container ancestor, Component component,
            String message) {
        var bounds = SwingUtilities.convertRectangle(component.getParent(),
                component.getBounds(), ancestor);
        assertTrue(bounds.x >= 0 && bounds.y >= 0
                && bounds.x + bounds.width <= ancestor.getWidth()
                && bounds.y + bounds.height <= ancestor.getHeight(), message);
    }
    static void layout(Container c){c.doLayout();for(var x:c.getComponents())if(x instanceof Container child)layout(child);}
    static void capture(JPanel panel,String name,int width,int height)throws Exception {
        panel.setSize(width,height); layout(panel); var image=new BufferedImage(width,height,BufferedImage.TYPE_INT_RGB);var g=image.createGraphics(); panel.printAll(g);g.dispose();
        Path folder=Path.of(System.getProperty("atlasalign.analysis.capture"));Files.createDirectories(folder);ImageIO.write(image,"PNG",folder.resolve(name+".png").toFile());
    }
    static void waitIdle(CciWorkspacePanel p)throws Exception {
        for(int i=0;i<500;i++){final boolean[] b={false};SwingUtilities.invokeAndWait(()->b[0]=p.busy());if(!b[0])return;Thread.sleep(20);}fail("CCI worker timeout");
    }
}
