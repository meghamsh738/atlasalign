package org.atlasalign.plugin.analysis;

import static org.junit.jupiter.api.Assertions.*;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.core.CalibrationMetadata;
import org.junit.jupiter.api.Test;

class AnalysisDisplayGuidanceTest {
    @Test void imageSummaryNamesAxesChannelsAndMetadataWithoutClaimingVerification() {
        final var source = new AnalysisFixtures.Source();
        final var job = AnalysisFixtures.job(source, "summary", AnalysisSelection.Mode.PLANE_2D);
        final var summary = ImageInputSummary.from(job);

        assertEquals("80 × 70 px · 3 channels · 40 depth planes (Z) · 2 time points · 16-bit", summary.dimensions());
        assertEquals(summary.dimensions(), ImageInputSummary.dimensions(80, 70, 3, 40, 2, 16));
        assertEquals("C3 [blue] → Marker B · C1 [red] → Marker A", summary.channelMapping());
        assertTrue(summary.physicalScale().startsWith("Physical pixel size from image metadata: X 0.5"));
        assertTrue(summary.physicalScale().contains("µm/px · Y 0.75"));
        assertFalse(summary.physicalScale().contains("Z"));
        assertTrue(summary.zSpacingEvidence().contains("checked against acquisition metadata"));
        assertTrue(summary.calibrationTooltip().contains("X=0.5, Y=0.75, Z=2.0 um"));
        assertTrue(summary.calibrationTooltip().contains("unit=VALID"));
        assertTrue(ImageInputSummary.calibrationTooltip(source.identity.metadata().calibration()).contains("unit=VALID"));

        final var unverified = new AnalysisJob(job.schema(), job.jobId(), job.animalId(), job.sectionId(), job.sourceTitle(),
                job.source(), job.sourceContext(), job.alignmentRevision(), job.roiRevision(), job.alignmentAccepted(),
                job.selection(), job.regions(), job.objectsProvided(), job.objects(), job.objectProvenance(), "", job.planeContext());
        final var unverifiedSummary = ImageInputSummary.from(unverified);
        assertEquals("Z spacing: not verified against acquisition metadata", unverifiedSummary.zSpacingEvidence());
        assertFalse(unverifiedSummary.physicalScale().contains("verified"));
        assertTrue(unverifiedSummary.calibrationTooltip().contains("Z acquisition evidence: not recorded"));
    }

    @Test void pixelDefaultsRemainPhysicallyUnavailable() {
        final var calibration = new CalibrationMetadata(1, 1, 1, 0, "pixel", "");
        final String shown = ImageInputSummary.physicalScale(calibration);
        assertEquals("Physical pixel size: unknown · measurements stay in pixels", shown);
        assertFalse(shown.contains("µm/px"));
        final var tooltip = ImageInputSummary.calibrationTooltip(calibration);
        assertTrue(tooltip.contains("X=1.0, Y=1.0, Z=1.0 pixel"));
        assertTrue(tooltip.contains("X=VALID, Y=VALID, Z=VALID, unit=UNDEFINED"));

        final var missingAxes = new CalibrationMetadata(0, Double.NaN, 1, 0, "um", "");
        assertEquals("Physical pixel size: incomplete · X unavailable · Y unavailable · area measurements unavailable",
                ImageInputSummary.physicalScale(missingAxes));
        final var missingTooltip = ImageInputSummary.calibrationTooltip(missingAxes);
        assertTrue(missingTooltip.contains("X=0.0, Y=NaN"));
        assertTrue(missingTooltip.contains("X=INVALID, Y=UNDEFINED"));
    }

    @Test void modeGuidanceBlocksInventedProjectionAndOnePlaneThreeDButClearsForTwoD() {
        final var source = new AnalysisFixtures.Source().identity.metadata();
        final var projection = AnalysisModeGuidance.newActionIssue(AnalysisSelection.Mode.PROJECTION_2D, source, 3, 3);
        assertTrue(projection.orElseThrow().contains("40 Z planes"));
        assertTrue(projection.orElseThrow().contains("AtlasAlign will not create a projection"));

        final var stack = AnalysisModeGuidance.newActionIssue(AnalysisSelection.Mode.STACK_3D, source, 3, 3);
        assertTrue(stack.orElseThrow().contains("Available source Z range: 1–40"));
        assertTrue(stack.orElseThrow().contains("Z 1–2"));

        assertTrue(AnalysisModeGuidance.newActionIssue(AnalysisSelection.Mode.PLANE_2D, source, 3, 3).isEmpty());
    }
}
