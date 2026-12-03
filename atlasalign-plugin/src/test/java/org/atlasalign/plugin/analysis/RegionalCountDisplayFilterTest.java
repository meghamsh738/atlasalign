package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.export.SourcePixelReader;
import org.junit.jupiter.api.Test;

final class RegionalCountDisplayFilterTest {
    @Test
    void minimumFootprintOnlyChangesWhichDotsAreShown() {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "display-filter", AnalysisSelection.Mode.PLANE_2D);
        final var model = new DetectionPreset.Model("/unused.ilp", "a".repeat(64));
        final var preset = new DetectionPreset(DetectionPreset.SCHEMA, "fixture", "/unused/ilastik",
                model, model, job.selection().mode(), job.selection().channels(),
                job.source().metadata().calibration(), job.source().metadata().bitDepth(),
                1, .5, 1, 1024, 10, 64, "Synthetic display-filter fixture");
        final var bounds = new SourcePixelReader.Bounds(28, 38, 10, 10);
        final var prediction = new DetectionService.Result(Path.of("."),
                new DetectionService.Record("atlasalign-detection-v1", job, preset,
                        bounds, false, List.of(
                                new DetectionService.Instance(1, 0, 1, 30, 40, 2, false),
                                new DetectionService.Instance(2, 0, 8, 31, 40, 2, false)),
                        List.of(), List.of(), Map.of(), Map.of(), List.of()));
        final var review = new DetectionReview(prediction, "b".repeat(64));
        final String manualId = review.add(32, 40, 2);
        review.decide("1", DetectionReview.Decision.REJECTED);
        final var before = review.snapshot();
        final var small = before.objects().stream().filter(object -> object.id().equals("1"))
                .findFirst().orElseThrow();
        final var large = before.objects().stream().filter(object -> object.id().equals("2"))
                .findFirst().orElseThrow();
        final var manual = before.objects().stream().filter(object -> object.id().equals(manualId))
                .findFirst().orElseThrow();

        assertTrue(RegionalCountDisplayFilter.includes(review, small, 1), "One sample shows every detection by default.");
        assertFalse(RegionalCountDisplayFilter.includes(review, small, 2));
        assertTrue(RegionalCountDisplayFilter.includes(review, large, 2));
        assertTrue(RegionalCountDisplayFilter.includes(review, manual, Long.MAX_VALUE),
                "Manually added centres remain visible under every filter.");
        assertTrue(RegionalCountDisplayFilter.includes(review, small, 1),
                "Returning the minimum to one restores all automated dots.");
        assertEquals(before, review.snapshot(), "Display filtering must not alter saved decisions or identities.");
        assertThrows(IllegalArgumentException.class,
                () -> RegionalCountDisplayFilter.includes(review, small, 0));
    }

    @Test
    void headlessReviewCanvasShowsFilteredDotsAndRestoresAllWithoutChangingReview() throws Exception {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "headless-display-filter",
                AnalysisSelection.Mode.PLANE_2D);
        final var model = new DetectionPreset.Model("/unused.ilp", "a".repeat(64));
        final var preset = new DetectionPreset(DetectionPreset.SCHEMA, "fixture", "/unused/ilastik",
                model, model, job.selection().mode(), job.selection().channels(),
                job.source().metadata().calibration(), job.source().metadata().bitDepth(),
                1, .5, 1, 1024, 10, 64, "Synthetic display-filter fixture");
        final var prediction = new DetectionService.Result(Path.of("."),
                new DetectionService.Record("atlasalign-detection-v1", job, preset,
                        new SourcePixelReader.Bounds(28, 38, 10, 10), false,
                        List.of(new DetectionService.Instance(1, 0, 1, 30, 40, 2, false),
                                new DetectionService.Instance(2, 0, 8, 31, 40, 2, false)),
                        List.of(), List.of(), Map.of(), Map.of(), List.of()));
        final var review = new DetectionReview(prediction, "c".repeat(64));
        final String manualId = review.add(32, 40, 2);
        final var before = review.snapshot();
        final var canvasRef = new java.util.concurrent.atomic.AtomicReference<RegionalCountReviewCanvas>();

        javax.swing.SwingUtilities.invokeAndWait(() -> {
            final var canvas = new RegionalCountReviewCanvas(source,
                    new RegionalCountReviewCanvas.Listener() {
                        public void reviewChanged() { }
                        public void outlineChanged(final List<org.atlasalign.application.analysis.AnalysisRoi> regions) { }
                        public void selectedCellChanged(final String id) { }
                        public void problem(final String message) { }
                    }, job, job.regions(), review);
            canvasRef.set(canvas);
            assertEquals(List.of("1", "2", manualId), canvas.visibleObjects().stream()
                    .map(DetectionReview.ObjectEdit::id).toList());
            canvas.setMinimumFootprintSamples(2);
            assertEquals(List.of("2", manualId), canvas.visibleObjects().stream()
                    .map(DetectionReview.ObjectEdit::id).toList());
            canvas.setMinimumFootprintSamples(Long.MAX_VALUE);
            assertEquals(List.of(manualId), canvas.visibleObjects().stream()
                    .map(DetectionReview.ObjectEdit::id).toList());
            canvas.setMinimumFootprintSamples(1);
            assertEquals(List.of("1", "2", manualId), canvas.visibleObjects().stream()
                    .map(DetectionReview.ObjectEdit::id).toList());
            assertEquals(before, review.snapshot());
            canvas.close();
        });
        assertTrue(java.awt.GraphicsEnvironment.isHeadless());
    }
}
