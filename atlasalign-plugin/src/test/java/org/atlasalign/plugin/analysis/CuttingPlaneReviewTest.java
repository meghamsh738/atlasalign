package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.*;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.cci.CciMeasurements;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements;
import org.atlasalign.plugin.analysis.cci.*;
import org.atlasalign.plugin.analysis.cci.CciWorkspaceStore.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class CuttingPlaneReviewTest {
    @TempDir Path temporary;
    private static final ObjectMapper JSON = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
    static AlignmentPlaneContext plane(long revision, double tilt) {
        return new AlignmentPlaneContext("3".repeat(64), "1".repeat(64), revision, 299, tilt, .1, 3, 3, 2);
    }
    static AnalysisJob job(AnalysisFixtures.Source source) {
        var old = AnalysisFixtures.job(source, "plane-check", AnalysisSelection.Mode.PLANE_2D);
        return new AnalysisJob(old.schema(), old.jobId(), old.animalId(), old.sectionId(), old.sourceTitle(), old.source(),
                old.sourceContext(), old.alignmentRevision(), old.roiRevision(), old.alignmentAccepted(), old.selection(),
                old.regions(), old.objectsProvided(), old.objects(), old.objectProvenance(), old.zSpacingEvidence(), plane(2, -4.2));
    }
    static CciPlaneReview reviewed() {
        return new CciPlaneReview(plane(2, -4.2), CciPlaneReview.Assessment.SUITABLE,
                "2026-10-16T12:00:00Z", "Compared intact callosum and hippocampus");
    }
    static void makeLegacy(Path path, String schema, String field) throws Exception {
        ObjectNode envelope = (ObjectNode) JSON.readTree(path.toFile());
        ObjectNode payload = (ObjectNode) envelope.get("payload");
        payload.put("schema", schema);
        if (field.equals("planeContext")) payload.remove(field);
        else { ((ObjectNode) payload.get("currentDraft")).remove(field); envelope.put("schema", schema); }
        envelope.put("payloadSha256", AnalysisJobStore.hash(JSON.writeValueAsBytes(payload)));
        JSON.writeValue(path.toFile(), envelope);
    }
    @Test void analysisMigrationAuthenticatesLegacyBeforeAddingUnknownPlaneAndPreservesCopy() throws Exception {
        var source = new AnalysisFixtures.Source(); var current = job(source);
        var store = new AnalysisJobStore(); Path path = temporary.resolve("analysis.json");
        store.save(path, current); assertEquals(current, store.load(path));
        makeLegacy(path, AnalysisJob.LEGACY_SCHEMA, "planeContext");
        byte[] legacy = Files.readAllBytes(path); var migrated = store.load(path);
        assertNull(migrated.planeContext()); assertEquals(current.regions(), migrated.regions());
        store.save(path, migrated);
        try (var files = Files.list(temporary)) {
            Path backup = files.filter(p -> p.toString().contains("before-v2-")).findFirst().orElseThrow();
            assertArrayEquals(legacy, Files.readAllBytes(backup));
        }
        Files.writeString(path, Files.readString(path).replace("fixture", "changed"));
        assertThrows(java.io.IOException.class, () -> store.load(path));
    }
    @Test void assessmentTracksExactAlignmentAndOpticalPlaneWithoutChangingMeasuredGeometry() throws Exception {
        var source = new AnalysisFixtures.Source(); var draft = CciWorkspaceTest.draft(job(source));
        var checked = draft.withPlaneReview(reviewed());
        assertTrue(reviewed().current(plane(2, -4.2), 3, 2));
        assertFalse(reviewed().current(plane(3, -4.2), 3, 2));
        assertFalse(reviewed().current(plane(2, -4.1), 3, 2));
        assertFalse(reviewed().current(plane(2, -4.2), 4, 2));
        assertTrue(reviewed().warning(plane(3, -4.2), 3, 2).contains("needs review"));
        assertEquals(CciMeasurements.measure(draft.toDomain(), () -> false), CciMeasurements.measure(checked.toDomain(), () -> false));
        var store = new CciWorkspaceStore(); var csv = temporary.resolve("sections.csv");
        store.exportSectionCsv(csv, CciMeasurements.measure(checked.toDomain(), () -> false),
                List.of(PlaneEvidence.capture(checked, plane(3, -4.2), true)));
        String text = Files.readString(csv);
        assertTrue(text.contains("plane_review_status")); assertTrue(text.contains("STALE")); assertTrue(text.contains("-4.2"));
        assertEquals("HISTORICAL_SUITABLE", PlaneEvidence.capture(checked, null, false).status());
        assertTrue(PlaneEvidence.capture(checked, null, false).message().contains("not reopened"));
    }
    @Test void cciMigrationKeepsGeometryAndUnknownAssessmentWithOriginalBackup() throws Exception {
        var d = CciWorkspaceTest.draft(job(new AnalysisFixtures.Source())).withPlaneReview(reviewed());
        var doc = Document.current(d, CciSeriesMeasurements.SamplingPlan.variablePositions(false));
        var store = new CciWorkspaceStore(); var path = temporary.resolve("cci.json");
        store.save(path, doc); assertEquals(doc, store.load(path));
        makeLegacy(path, CciWorkspaceStore.LEGACY_SCHEMA, "planeReview");
        byte[] legacy = Files.readAllBytes(path); var loaded = store.load(path);
        assertEquals(CciPlaneReview.unchecked(), loaded.currentDraft().planeReview());
        assertEquals(d.compartments(), loaded.currentDraft().compartments());
        store.save(path, loaded);
        try (var files = Files.list(temporary)) {
            Path backup = files.filter(p -> p.toString().contains("before-v2-")).findFirst().orElseThrow();
            assertArrayEquals(legacy, Files.readAllBytes(backup));
        }
    }
    @Test void installingReviewedInputClearsPreviouslyDisplayedMeasurements() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = job(source);
        var result = new AnalysisService(source).run(job, temporary, () -> false, (label, fraction) -> { });
        SwingUtilities.invokeAndWait(() -> {
            var panel = new AnalysisWorkspacePanel(() -> job, source);
            panel.restore(job); panel.install(result, job); assertNotNull(panel.lastResult());
            panel.restore(job); assertNull(panel.lastResult());
            assertTrue(Files.exists(result.directory()), "Replacing the visible table must retain saved exports");
            panel.close();
        });
    }
    @Test void changedInputScopeBlocksCciAssessmentAndMeasurementWithoutMovingOutlines() throws Exception {
        var source = new AnalysisFixtures.Source(); var initial = job(source);
        var active = new AtomicReference<>(initial);
        var holder = new AtomicReference<CciWorkspacePanel>();
        SwingUtilities.invokeAndWait(() -> holder.set(new CciWorkspacePanel(active::get, source)));
        CciWorkspaceTest.waitIdle(holder.get());
        SwingUtilities.invokeAndWait(() -> {
            var panel = holder.get();
            panel.restore(Document.current(CciWorkspaceTest.draft(initial).withPlaneReview(reviewed()),
                    CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
            var before = panel.currentDocument().currentDraft();
            active.set(new AnalysisJob(initial.schema(), initial.jobId(), initial.animalId(), initial.sectionId(),
                    initial.sourceTitle(), initial.source(), initial.sourceContext(), initial.alignmentRevision(),
                    initial.roiRevision(), initial.alignmentAccepted(), new AnalysisSelection(AnalysisSelection.Mode.PLANE_2D,
                    initial.selection().channels(), 4, 4, initial.selection().frame()), initial.regions(),
                    initial.objectsProvided(), initial.objects(), initial.objectProvenance(), initial.zSpacingEvidence(), initial.planeContext()));
            panel.refreshPlaneReview();
            assertTrue(((JTextArea) CciWorkspaceTest.find(panel, "cciPlaneWarning")).getText().contains("Input settings changed"));
            ((JButton) CciWorkspaceTest.find(panel, "cciRecordPlaneAssessment")).doClick();
            ((JButton) CciWorkspaceTest.find(panel, "cciMeasureCurrent")).doClick();
            assertFalse(panel.busy());
            assertTrue(((JLabel) CciWorkspaceTest.find(panel, "cciStatus")).getText().contains("blocked"));
            assertEquals(before.compartments(), panel.currentDocument().currentDraft().compartments());
            assertEquals(before.planeReview(), panel.currentDocument().currentDraft().planeReview());
            active.set(initial); panel.refreshPlaneReview();
            assertFalse(((JTextArea) CciWorkspaceTest.find(panel, "cciPlaneWarning")).getText().contains("Input settings changed"));
            panel.close();
        });
    }
    @Test void returningFromPlaneCheckRetainsOutlinesButRequiresNewAssessmentAfterAlignmentChanges() throws Exception {
        var source = new AnalysisFixtures.Source(); var job = job(source); var d = CciWorkspaceTest.draft(job).withPlaneReview(reviewed());
        AtomicReference<AlignmentPlaneContext> current = new AtomicReference<>(job.planeContext());
        AtomicReference<CciWorkspacePanel> holder = new AtomicReference<>(); AtomicInteger navigation = new AtomicInteger();
        SwingUtilities.invokeAndWait(() -> holder.set(new CciWorkspacePanel(() -> job, source, navigation::incrementAndGet, current::get)));
        CciWorkspaceTest.waitIdle(holder.get());
        SwingUtilities.invokeAndWait(() -> {
            var p = holder.get(); p.restore(Document.current(d, CciSeriesMeasurements.SamplingPlan.variablePositions(false)));
            var original = p.currentDocument().currentDraft().compartments();
            ((JButton) CciWorkspaceTest.find(p, "cciCheckCuttingPlane")).doClick(); assertEquals(1, navigation.get());
            current.set(plane(3, -4.1)); p.refreshPlaneReview();
            assertFalse(((JCheckBox) CciWorkspaceTest.find(p, "cciAnatomyReviewed")).isSelected());
            assertTrue(((JTextArea) CciWorkspaceTest.find(p, "cciPlaneWarning")).getText().contains("needs review"));
            assertEquals(original, p.currentDocument().currentDraft().compartments());
            ((JComboBox<?>) CciWorkspaceTest.find(p, "cciPlaneAssessment")).setSelectedItem(CciPlaneReview.Assessment.UNCERTAIN);
            ((JButton) CciWorkspaceTest.find(p, "cciRecordPlaneAssessment")).doClick();
            assertEquals(current.get(), p.currentDocument().currentDraft().planeReview().plane());
            assertEquals(CciPlaneReview.Assessment.UNCERTAIN, p.currentDocument().currentDraft().planeReview().assessment());
            p.setSize(820, 650);
            for (int i = 0; i < 5; i++) CciWorkspaceTest.layout(p);
            assertTrue(CciWorkspaceTest.find(p, "cciCanvas").getHeight() >= 240,
                    "Compact CCI must retain a usable scrollable tracing canvas");
            assertTrue(CciWorkspaceTest.find(p, "cciUseRoiReference").getWidth() >= 250,
                    "Compact CCI tracing controls must remain readable after shrinking a wide window");
            if (System.getProperty("atlasalign.analysis.capture") != null) try {
                CciWorkspaceTest.capture(p, "cci-plane-check-full", 1200, 900);
                CciWorkspaceTest.capture(p, "cci-plane-check-compact", 820, 650);
            } catch (Exception e) { throw new RuntimeException(e); }
            p.close();
        });
    }
}
