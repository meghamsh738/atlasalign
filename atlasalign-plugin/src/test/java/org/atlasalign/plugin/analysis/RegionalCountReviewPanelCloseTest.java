package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Component;
import java.awt.Container;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.swing.JButton;
import javax.swing.SwingUtilities;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.plugin.source.RegionalCountMappingFixtures;
import org.atlasalign.plugin.source.SourceCoordinateMapping;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

final class RegionalCountReviewPanelCloseTest {
    @TempDir Path temporary;

    @Test
    void cleanCloseDoesNotAskForAChoice() throws Exception {
        final Fixture fixture = fixture(temporary.resolve("clean"), false, false);
        final AtomicInteger prompts = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        final RegionalCountReviewPanel panel = panel(fixture, () -> true, closed,
                owner -> { prompts.incrementAndGet(); return RegionalCountReviewPanel.CloseChoice.KEEP_EDITING; });

        onEdt(panel::close);
        awaitClosed(closed);

        assertEquals(0, prompts.get());
    }

    @Test
    void keepEditingPreservesCellDecisionsAndOutlineDraftUntilExplicitDiscard() throws Exception {
        final Fixture fixture = fixture(temporary.resolve("keep"), true, false);
        final DetectionReview review = fixture.job().openReview(fixture.runId());
        final DetectionReview.Snapshot saved = review.snapshot();
        review.decide("1", DetectionReview.Decision.ACCEPTED);
        final AtomicReference<RegionalCountReviewPanel.CloseChoice> choice =
                new AtomicReference<>(RegionalCountReviewPanel.CloseChoice.KEEP_EDITING);
        final AtomicInteger prompts = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        final RegionalCountReviewPanel panel = panel(fixture, () -> true, closed,
                owner -> { prompts.incrementAndGet(); return choice.get(); });
        final List<org.atlasalign.application.analysis.AnalysisRoi> draft = changedOutline(fixture);
        set(panel, "outlineDraft", draft);
        set(panel, "review", review);
        set(panel, "savedReviewSnapshot", saved);

        onEdt(panel::close);
        assertEquals(1, prompts.get());
        assertEquals(0, closed.get());
        assertEquals(draft, get(panel, "outlineDraft"));
        assertEquals(DetectionReview.Decision.ACCEPTED,
                ((DetectionReview) get(panel, "review")).snapshot().objects().get(0).decision());

        choice.set(RegionalCountReviewPanel.CloseChoice.DISCARD);
        onEdt(panel::close);
        awaitClosed(closed);
        assertEquals(2, prompts.get());
        assertFalse(Files.exists(fixture.directory().resolve(RegionalCountJob.FILE_NAME)),
                "explicit discard does not write the unsaved outline or cell decision");
    }

    @Test
    void savePersistsReviewBeforeSavingAnOutlineThatMakesItsPredictionStale() throws Exception {
        final Fixture fixture = fixture(temporary.resolve("save-both"), true, false);
        final DetectionReview review = fixture.job().openReview(fixture.runId());
        final DetectionReview.Snapshot saved = review.snapshot();
        review.decide("1", DetectionReview.Decision.ACCEPTED);
        final AtomicInteger closed = new AtomicInteger();
        final RegionalCountReviewPanel panel = panel(fixture, () -> true,
                closed, owner -> RegionalCountReviewPanel.CloseChoice.SAVE);
        set(panel, "outlineDraft", changedOutline(fixture));
        set(panel, "review", review);
        set(panel, "savedReviewSnapshot", saved);

        onEdt(panel::close);
        awaitClosed(closed);

        final RegionalCountJob.Snapshot persisted = RegionalCountJob.loadSnapshot(
                fixture.directory().resolve(RegionalCountJob.FILE_NAME));
        assertEquals(changedOutline(fixture), persisted.analysisJob().regions());
        assertTrue(persisted.runs().stream().filter(run -> run.runId().equals(fixture.runId()))
                .flatMap(run -> run.review().stream())
                .flatMap(snapshot -> snapshot.objects().stream())
                .anyMatch(object -> object.id().equals("1")
                        && object.decision() == DetectionReview.Decision.ACCEPTED),
                "review decisions remain saved on the prediction that produced them");
    }

    @Test
    void failedOrStaleSaveLeavesDirtyReviewOpen() throws Exception {
        final Fixture failedFixture = fixture(temporary.resolve("failed"), true, true);
        final DetectionReview failedReview = failedFixture.job().openReview(failedFixture.runId());
        final DetectionReview.Snapshot saved = failedReview.snapshot();
        failedReview.decide("1", DetectionReview.Decision.ACCEPTED);
        final AtomicInteger failedClosed = new AtomicInteger();
        final AtomicReference<RegionalCountReviewPanel.CloseChoice> failedChoice =
                new AtomicReference<>(RegionalCountReviewPanel.CloseChoice.SAVE);
        final RegionalCountReviewPanel failedPanel = panel(failedFixture, () -> true,
                failedClosed, owner -> failedChoice.get());
        set(failedPanel, "review", failedReview);
        set(failedPanel, "savedReviewSnapshot", saved);

        onEdt(failedPanel::close);
        awaitIdle(failedPanel);
        assertEquals(0, failedClosed.get());
        assertTrue(failedFixture.job().savePending());
        assertTrue(((javax.swing.JLabel) get(failedPanel, "status")).getText().length() > 0);

        final Fixture staleFixture = fixture(temporary.resolve("stale"), true, false);
        final DetectionReview staleReview = staleFixture.job().openReview(staleFixture.runId());
        final DetectionReview.Snapshot staleSaved = staleReview.snapshot();
        staleReview.decide("1", DetectionReview.Decision.ACCEPTED);
        final AtomicInteger staleClosed = new AtomicInteger();
        final AtomicReference<RegionalCountReviewPanel.CloseChoice> staleChoice =
                new AtomicReference<>(RegionalCountReviewPanel.CloseChoice.SAVE);
        final RegionalCountReviewPanel stalePanel = panel(staleFixture, () -> false,
                staleClosed, owner -> staleChoice.get());
        set(stalePanel, "review", staleReview);
        set(stalePanel, "savedReviewSnapshot", staleSaved);

        onEdt(stalePanel::close);
        assertEquals(0, staleClosed.get());
        assertFalse(Files.exists(staleFixture.directory().resolve(RegionalCountJob.FILE_NAME)));

        staleChoice.set(RegionalCountReviewPanel.CloseChoice.DISCARD);
        onEdt(stalePanel::close);
        awaitClosed(staleClosed);
        // The failed-save fixture is explicitly discarded after confirming its in-memory edits remain available.
        failedChoice.set(RegionalCountReviewPanel.CloseChoice.DISCARD);
        onEdt(failedPanel::close);
        awaitClosed(failedClosed);
    }

    @Test
    void closeWaitsForAnInFlightActionAndKeepsEditsWhenThatActionIsCancelled() throws Exception {
        final BlockingSource source = new BlockingSource();
        final Fixture fixture = fixture(temporary.resolve("cancel"), false, false, source);
        final AtomicReference<RegionalCountReviewPanel.CloseChoice> choice =
                new AtomicReference<>(RegionalCountReviewPanel.CloseChoice.KEEP_EDITING);
        final AtomicInteger prompts = new AtomicInteger();
        final AtomicInteger closed = new AtomicInteger();
        final RegionalCountReviewPanel panel = panel(fixture, () -> true, closed,
                owner -> { prompts.incrementAndGet(); return choice.get(); });
        assertTrue(source.entered.await(5, TimeUnit.SECONDS), "canvas render should be in flight");
        final List<org.atlasalign.application.analysis.AnalysisRoi> draft = changedOutline(fixture);
        set(panel, "outlineDraft", draft);
        onEdt(() -> {
            invoke(panel, "refreshControls");
            ((JButton) find(panel, "regionalCountApplyOutline")).doClick();
            panel.close();
            ((JButton) find(panel, "regionalCountCancel")).doClick();
        });
        assertEquals(0, prompts.get(), "the close choice waits until the active action stops");
        source.release.countDown();
        await(() -> prompts.get() == 1);
        assertEquals(0, closed.get());
        assertEquals(draft, get(panel, "outlineDraft"));

        choice.set(RegionalCountReviewPanel.CloseChoice.DISCARD);
        onEdt(panel::close);
        awaitClosed(closed);
    }

    private RegionalCountReviewPanel panel(final Fixture fixture,
            final java.util.function.BooleanSupplier current,
            final AtomicInteger closed,
            final RegionalCountReviewPanel.ClosePrompt prompt) throws Exception {
        final AtomicReference<RegionalCountReviewPanel> panel = new AtomicReference<>();
        onEdt(() -> panel.set(new RegionalCountReviewPanel(fixture.job(), fixture.source(),
                fixture.directory(), current, closed::incrementAndGet, prompt)));
        return panel.get();
    }

    private Fixture fixture(final Path root, final boolean withRun,
            final boolean blockSectionDirectory) throws Exception {
        return fixture(root, withRun, blockSectionDirectory,
                new AnalysisFixtures.Source());
    }

    private Fixture fixture(final Path root, final boolean withRun,
            final boolean blockSectionDirectory, final SourcePixelReader source) throws Exception {
        Files.createDirectories(root);
        final Path directory = root.resolve("section");
        if (blockSectionDirectory) Files.writeString(directory, "not a directory");
        final AnalysisJob analysis = analysisJob(source, "close-review-" + root.getFileName());
        final SourceCoordinateMapping mapping = RegionalCountMappingFixtures.scaleTwoPyramid();
        final SourcePixelReader.Bounds nativeBounds = new SourcePixelReader.Bounds(0, 0, 80, 70);
        final AnalysisJob.SourceContext reviewedContext = new AnalysisJob.SourceContext(
                "reviewed.ome.tif", "0", "1", "reviewed source", "d".repeat(64), 0, 0);
        final RegionalCountJob.CaptureProvenance provenance =
                new RegionalCountJob.CaptureProvenance("a".repeat(64), "b".repeat(64),
                        source.snapshot().pixelSha256(), 100, 90, reviewedContext,
                        mapping.identity(), mapping.evidence(), 0, 0, nativeBounds,
                        2, false, 240, 0, 0, "HIP", 1009,
                        RegionalCountJob.ScaleSupport.UNCERTAIN,
                        List.of("Fixture scale is intentionally uncertain."));
        final List<RegionalCountSide> sides = List.of(new RegionalCountSide("dg",
                RegionalCountSide.VisibleSide.IMAGE_LEFT, AtlasSide.LEFT,
                ReviewerRoiSide.LEFT, 1009, "HIP", "Hippocampus"));
        final DetectionPreset.Model pixelModel = new DetectionPreset.Model(
                "/unused/pixel.ilp", "e".repeat(64));
        final DetectionPreset.Model objectModel = new DetectionPreset.Model(
                "/unused/object.ilp", "f".repeat(64));
        final DetectionPreset preset = new DetectionPreset(DetectionPreset.SCHEMA,
                "close-test", "/unused/ilastik", pixelModel, objectModel,
                analysis.selection().mode(), analysis.selection().channels(),
                analysis.source().metadata().calibration(),
                analysis.source().metadata().bitDepth(), 1, .5, 1, 1024, 10, 64,
                "Synthetic close-test preset");
        final Path prediction = Files.createDirectories(root.resolve("prediction-run"));
        final String runId = "close-test-run";
        final List<RegionalCountJob.Run> runs;
        if (withRun) {
            new AnalysisJobStore().save(prediction.resolve("job.atlasalign-analysis.json"), analysis);
            final Map<String, String> artifacts = writePredictionArtifacts(prediction);
            final DetectionService.Record record = new DetectionService.Record(
                    "atlasalign-detection-v1", analysis, preset,
                    new SourcePixelReader.Bounds(0, 0, 80, 70), false,
                    List.of(new DetectionService.Instance(1, 0, 2, 31, 41, 2, false)),
                    List.of(), List.of(), Map.of(), artifacts, List.of());
            AnalysisFiles.save(prediction.resolve("detection.json"),
                    "atlasalign-detection-envelope-v1", record);
            final String predictionHash = AnalysisFiles.sha256(prediction.resolve("detection.json"));
            runs = List.of(new RegionalCountJob.Run(runId, analysis.jobId(),
                    analysis.roiRevision(), RegionalCountJob.outlineSha256(analysis.regions()),
                    prediction.toAbsolutePath().toString(), predictionHash,
                    Optional.empty(), Optional.empty(), Optional.empty()));
        } else {
            runs = List.of();
        }
        final RegionalCountJob job = new RegionalCountJob(analysis, preset, sides,
                provenance, runs, source, mapping, directory);
        return new Fixture(job, source, directory, runId);
    }

    private static Map<String, String> writePredictionArtifacts(final Path prediction)
            throws IOException {
        final Map<String, String> artifacts = new java.util.LinkedHashMap<>();
        for (final String name : List.of("job.atlasalign-analysis.json", "input.npy",
                "probabilities.npy", "pixel.ilp", "identities.npy", "objects.ilp")) {
            final Path path = prediction.resolve(name);
            if (!name.equals("job.atlasalign-analysis.json")) Files.writeString(path, "fixture:" + name);
            artifacts.put(name, AnalysisFiles.sha256(path));
        }
        return Map.copyOf(artifacts);
    }

    private static List<org.atlasalign.application.analysis.AnalysisRoi> changedOutline(
            final Fixture fixture) {
        return RegionalCountOutlineEditor.moveVertex(fixture.job().analysisJob().regions(),
                "dg", 3, "outer", "b", 35, 40, 80, 70);
    }

    private static AnalysisJob analysisJob(final SourcePixelReader source, final String id) {
        final AnalysisRoi region = new AnalysisRoi("dg", "DG example",
                ReviewerRoiSide.LEFT,
                List.of(AnalysisFixtures.rectangle("outer",
                        org.atlasalign.application.roi.RoiPartOperation.ADD, 30, 40, 34, 44),
                        AnalysisFixtures.rectangle("hole",
                                org.atlasalign.application.roi.RoiPartOperation.SUBTRACT, 31, 41, 33, 43)),
                Map.of(), List.of(), "Synthetic close-test polygon");
        final AnalysisSelection selection = new AnalysisSelection(
                AnalysisSelection.Mode.PLANE_2D,
                List.of(new AnalysisSelection.Channel(3, "Marker B"),
                        new AnalysisSelection.Channel(1, "Marker A")),
                3, 3, 2);
        return new AnalysisJob(AnalysisJob.SCHEMA, id, "fixture", "section-1",
                "Synthetic source", source.snapshot(),
                new AnalysisJob.SourceContext("", "0", "0", "", "", 0, 0),
                2, 4, false, selection, List.of(region), false, List.of(), "", "");
    }

    private static void set(final Object target, final String fieldName,
            final Object value) throws Exception {
        final var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static Object get(final Object target, final String fieldName) throws Exception {
        final var field = target.getClass().getDeclaredField(fieldName);
        field.setAccessible(true);
        return field.get(target);
    }

    private static void invoke(final Object target, final String methodName) throws Exception {
        final var method = target.getClass().getDeclaredMethod(methodName);
        method.setAccessible(true);
        method.invoke(target);
    }

    private static Component find(final Container root, final String name) {
        for (final Component child : root.getComponents()) {
            if (name.equals(child.getName())) return child;
            if (child instanceof Container nested) {
                final Component found = find(nested, name);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static void awaitClosed(final AtomicInteger closed) throws Exception {
        await(() -> closed.get() == 1);
    }

    private static void awaitIdle(final RegionalCountReviewPanel panel) throws Exception {
        await(() -> {
            try {
                final AtomicReference<Boolean> idle = new AtomicReference<>();
                SwingUtilities.invokeAndWait(() -> {
                    try {
                        idle.set(get(panel, "worker") == null
                                && !(boolean) get(panel, "taskStarting"));
                    } catch (Exception error) { throw new RuntimeException(error); }
                });
                return Boolean.TRUE.equals(idle.get());
            } catch (Exception error) { throw new RuntimeException(error); }
        });
    }

    private static void await(final java.util.function.BooleanSupplier condition)
            throws Exception {
        final long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (!condition.getAsBoolean()) {
            if (System.nanoTime() >= deadline) throw new AssertionError("Timed out waiting for panel close/save state.");
            Thread.sleep(20);
        }
    }

    private static void onEdt(final ThrowingRunnable action) throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            try { action.run(); }
            catch (Exception error) { throw new RuntimeException(error); }
        });
    }

    @FunctionalInterface
    private interface ThrowingRunnable { void run() throws Exception; }

    private record Fixture(RegionalCountJob job, SourcePixelReader source,
            Path directory, String runId) { }

    private static final class BlockingSource implements SourcePixelReader {
        private final AnalysisFixtures.Source delegate = new AnalysisFixtures.Source();
        private final CountDownLatch entered = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);
        private final AtomicInteger reads = new AtomicInteger();

        @Override public org.atlasalign.core.SourceImageSnapshot snapshot() {
            return delegate.snapshot();
        }

        @Override public PixelBlock readPlane(final int channel, final int slice,
                final int frame, final Bounds bounds) {
            if (reads.getAndIncrement() == 0) {
                entered.countDown();
                try { release.await(8, TimeUnit.SECONDS); }
                catch (InterruptedException error) { Thread.currentThread().interrupt(); }
            }
            return delegate.readPlane(channel, slice, frame, bounds);
        }
    }
}
