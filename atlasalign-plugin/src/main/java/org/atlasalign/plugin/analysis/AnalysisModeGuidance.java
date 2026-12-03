package org.atlasalign.plugin.analysis;

import java.util.Optional;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.core.SourceImageMetadata;

/** Validation used by new analysis/training actions; it does not block opening saved work. */
public final class AnalysisModeGuidance {
    private AnalysisModeGuidance() { }

    public static Optional<String> newActionIssue(final AnalysisSelection.Mode mode,
            final SourceImageMetadata source, final int firstSlice, final int lastSlice) {
        if (mode == AnalysisSelection.Mode.PROJECTION_2D && source.slices() > 1) {
            return Optional.of("This source has " + source.slices() + " Z planes, so a 2D projection has not been made. Create or open the projection in Fiji first, then choose its one-plane image. AtlasAlign will not create a projection.");
        }
        if (mode == AnalysisSelection.Mode.STACK_3D && lastSlice <= firstSlice) {
            final String range = source.slices() == 1
                    ? "This source has only Z 1; 3D analysis needs at least two source planes. Open a raw Z stack or choose Single plane (2D)."
                    : "Available source Z range: 1–" + source.slices() + ". Choose at least two planes, such as Z 1–2, or choose Single plane (2D).";
            return Optional.of(range);
        }
        if (firstSlice < 1 || lastSlice < firstSlice || lastSlice > source.slices()) {
            return Optional.of("Choose a source Z range from 1 to " + source.slices() + ".");
        }
        return Optional.empty();
    }

    public static Optional<String> newActionIssue(final AnalysisJob job) {
        return newActionIssue(job.selection().mode(), job.source().metadata(),
                job.selection().firstSlice(), job.selection().lastSlice());
    }

    public static void requireNewActionAllowed(final AnalysisJob job) {
        newActionIssue(job).ifPresent(message -> { throw new IllegalArgumentException(message); });
    }
}
