package org.atlasalign.plugin.analysis;

import java.util.List;
import java.util.Objects;
import org.atlasalign.application.analysis.AnalysisRoi;
import org.atlasalign.application.analysis.AnalysisSelection;
import org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre;
import org.atlasalign.core.SourceImageSnapshot;

/** Immutable input contract, saved separately from the alignment project. */
public record AnalysisJob(String schema, String jobId, String animalId, String sectionId,
        String sourceTitle, SourceImageSnapshot source, SourceContext sourceContext,
        long alignmentRevision, long roiRevision, boolean alignmentAccepted,
        AnalysisSelection selection, List<AnalysisRoi> regions,
        boolean objectsProvided, List<ObjectCentre> objects, String objectProvenance,
        String zSpacingEvidence, AlignmentPlaneContext planeContext) {
    public static final String SCHEMA = "atlasalign-analysis-job-v2";
    public static final String LEGACY_SCHEMA = "atlasalign-analysis-job-v1";
    /** Existing jobs did not capture a plane; unknown must never become a reviewed coronal plane. */
    public AnalysisJob(String schema, String jobId, String animalId, String sectionId,
            String sourceTitle, SourceImageSnapshot source, SourceContext sourceContext,
            long alignmentRevision, long roiRevision, boolean alignmentAccepted,
            AnalysisSelection selection, List<AnalysisRoi> regions,
            boolean objectsProvided, List<ObjectCentre> objects, String objectProvenance,
            String zSpacingEvidence) {
        this(schema, jobId, animalId, sectionId, sourceTitle, source, sourceContext,
                alignmentRevision, roiRevision, alignmentAccepted, selection, regions,
                objectsProvided, objects, objectProvenance, zSpacingEvidence, null);
    }
    /** Blank series means unknown; never infer a microscopy series from the displayed title. */
    public record SourceContext(String path, String series, String resolution,
            String parentTitle, String parentPixelSha256, int parentOffsetX, int parentOffsetY) {
        public SourceContext {
            Objects.requireNonNull(path); Objects.requireNonNull(series); Objects.requireNonNull(resolution);
            Objects.requireNonNull(parentTitle); Objects.requireNonNull(parentPixelSha256);
            if (parentOffsetX < 0 || parentOffsetY < 0) throw new IllegalArgumentException("Invalid parent crop offset");
        }
    }
    public AnalysisJob {
        if (!SCHEMA.equals(schema) && !LEGACY_SCHEMA.equals(schema)) throw new IllegalArgumentException("Unsupported analysis job schema");
        schema = SCHEMA;
        if (!Objects.requireNonNull(jobId).matches("[a-zA-Z0-9-]{1,80}")) throw new IllegalArgumentException("Invalid job ID");
        animalId = Objects.requireNonNull(animalId).trim();
        if (Objects.requireNonNull(sectionId).isBlank()) throw new IllegalArgumentException("Section ID is required");
        Objects.requireNonNull(sourceTitle); Objects.requireNonNull(source); Objects.requireNonNull(sourceContext);
        if (alignmentRevision < 0 || roiRevision < 0) throw new IllegalArgumentException("Invalid captured revision");
        if (planeContext != null && (!planeContext.sourcePixelSha256().equals(source.pixelSha256())
                || planeContext.alignmentRevision() != alignmentRevision
                || planeContext.registrationChannel() > source.metadata().channels()
                || planeContext.registrationSlice() > source.metadata().slices()
                || planeContext.registrationFrame() > source.metadata().frames()))
            throw new IllegalArgumentException("Cutting-plane context does not match the captured source and alignment");
        Objects.requireNonNull(selection).validateAgainst(source.metadata());
        regions = List.copyOf(regions); objects = List.copyOf(objects);
        if (regions.stream().map(AnalysisRoi::id).distinct().count() != regions.size())
            throw new IllegalArgumentException("Analysis ROI IDs must be unique");
        if (!objectsProvided && !objects.isEmpty()) throw new IllegalArgumentException("Undeclared object input");
        Objects.requireNonNull(objectProvenance);
        // ImageJ uses depth 1 by default, even after only XY is physically calibrated.
        // A positive numeric depth alone is not evidence of a measured Z interval.
        zSpacingEvidence = Objects.requireNonNullElse(zSpacingEvidence, "").trim();
        if (!zSpacingEvidence.isBlank() && (source.metadata().calibration().pixelDepthStatus()
                != org.atlasalign.core.CalibrationFieldStatus.VALID
                || source.metadata().calibration().spatialUnitStatus() != org.atlasalign.core.CalibrationFieldStatus.VALID))
            throw new IllegalArgumentException("A verified Z spacing requires a valid physical depth and unit");
    }

    public boolean hasVerifiedZSpacing() { return !zSpacingEvidence.isBlank(); }

    /** Analysis-only denominator calibration; never alters source or copied metadata. */
    public org.atlasalign.core.CalibrationMetadata measurementCalibration() {
        final var c = source.metadata().calibration();
        return hasVerifiedZSpacing() ? c : new org.atlasalign.core.CalibrationMetadata(
                c.pixelWidth(), c.pixelHeight(), Double.NaN, c.frameInterval(), c.spatialUnit(), c.timeUnit());
    }
}
