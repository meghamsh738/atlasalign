package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import java.util.Optional;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.roi.ReviewerRoiSide;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.junit.jupiter.api.Test;

final class RegionalCountMeasurementsTest {
    @Test
    void displayCountsUseTheSameExactMaskAndAcceptedCentreRuleAsExport() {
        final var source = new AnalysisFixtures.Source();
        final AnalysisJob job = AnalysisFixtures.job(source, "display-counts",
                AnalysisSelection.Mode.PLANE_2D);
        final var side = new RegionalCountSide("dg",
                RegionalCountSide.VisibleSide.IMAGE_LEFT, AtlasSide.LEFT,
                ReviewerRoiSide.UNKNOWN, 632, "DG", "Dentate gyrus");
        final var review = new DetectionReview.Snapshot("a".repeat(64), List.of(
                new DetectionReview.ObjectEdit("accepted", 30, 40, 2,
                        DetectionReview.Decision.ACCEPTED, false, false),
                new DetectionReview.ObjectEdit("accepted-hole", 32, 42, 2,
                        DetectionReview.Decision.ACCEPTED, false, false),
                new DetectionReview.ObjectEdit("rejected", 31, 40, 2,
                        DetectionReview.Decision.REJECTED, false, false),
                new DetectionReview.ObjectEdit("unreviewed", 33, 40, 2,
                        DetectionReview.Decision.UNREVIEWED, false, false)),
                false, List.of());

        final var masks = RegionalCountMeasurements.rasterize(job, () -> false);
        final var displayed = RegionalCountMeasurements.acceptedCounts(
                List.of(side), masks, review, () -> false);
        final var acceptedCentres = review.objects().stream()
                .filter(object -> object.decision()
                        == DetectionReview.Decision.ACCEPTED)
                .map(object -> new RegionalMeasurements.ObjectCentre(
                        object.id(), object.x(), object.y(), object.z()))
                .toList();
        final long exportedCount = RegionalMeasurements.measure(masks.regions(),
                false, job.measurementCalibration(), Optional.of(acceptedCentres),
                () -> false).get(0).objectCount();

        assertEquals(exportedCount, displayed.get(
                RegionalCountSide.VisibleSide.IMAGE_LEFT));
        assertEquals(1, exportedCount, "The hole, rejected cell, and unreviewed cell are excluded.");
    }

    @Test
    void noPredictionHasNoDisplayedCountRatherThanAZeroCount() {
        assertEquals(java.util.Map.of(), RegionalCountMeasurements.acceptedCounts(
                List.of(), new RegionalCountMeasurements.Masks(List.of()), null,
                () -> false));
    }
}
