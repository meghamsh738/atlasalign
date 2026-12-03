package org.atlasalign.plugin.batch;

import java.nio.file.Path;
import java.util.Objects;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.ReviewerRoi;
import org.atlasalign.application.roi.ReviewerRoiSession;

/** Independent review, ROI, checkpoint and export facts; none implies scientific acceptance. */
public record BatchSectionProgress(long alignmentRevision, boolean accepted, long roiRevision,
        String roiContentSha256, int finishedRois, int unfinishedRois, ExportSelection exportSelection,
        String checkpointPath, SaveState saveState, ExportStamp lastExport,
        org.atlasalign.plugin.export.ManualRoiExportIdentity manualOutputIdentity, String batchExportSourceName) {

    /** Old checkpoints lack output options/source identity and remain conservatively stale. */
    public BatchSectionProgress(final long alignmentRevision, final boolean accepted, final long roiRevision,
            final String roiContentSha256, final int finishedRois, final int unfinishedRois,
            final ExportSelection exportSelection, final String checkpointPath, final SaveState saveState,
            final ExportStamp lastExport) {
        this(alignmentRevision, accepted, roiRevision, roiContentSha256, finishedRois, unfinishedRois,
                exportSelection, checkpointPath, saveState, lastExport, null, null);
    }

    public enum SaveState { UNSAVED, SAVED, DIRTY, FAILED }
    public enum ExportState { NOT_EXPORTED, CURRENT, STALE }
    public record ExportStamp(long alignmentRevision, String roiContentSha256,
            ExportSelection selection, String directory,
            org.atlasalign.plugin.export.ManualRoiExportIdentity manualOutputIdentity, boolean fixedBatchUnion) {
        public ExportStamp(final long alignmentRevision, final String roiContentSha256,
                final ExportSelection selection, final String directory) {
            this(alignmentRevision, roiContentSha256, selection, directory, null, false);
        }
        public ExportStamp(final long alignmentRevision, final String roiContentSha256,
                final ExportSelection selection, final String directory,
                final org.atlasalign.plugin.export.ManualRoiExportIdentity identity) {
            this(alignmentRevision, roiContentSha256, selection, directory, identity, false);
        }
        public ExportStamp {
            if (alignmentRevision < -1 || !Objects.requireNonNull(roiContentSha256).matches("[0-9a-f]{64}")) {
                throw new IllegalArgumentException("Invalid batch export evidence");
            }
            Objects.requireNonNull(selection);
            if (Objects.requireNonNull(directory).isBlank()) throw new IllegalArgumentException("Export needs a directory");
            if (manualOutputIdentity != null && (!manualOutputIdentity.roiContentSha256().equals(roiContentSha256)
                    || !manualOutputIdentity.selection().equals(selection))) {
                throw new IllegalArgumentException("Export evidence has a different ROI/channel scope");
            }
            if (fixedBatchUnion && manualOutputIdentity != null && !manualOutputIdentity.combinedUnion()) {
                throw new IllegalArgumentException("Batch export evidence requires its combined union output");
            }
        }
    }

    public BatchSectionProgress {
        if (alignmentRevision < -1 || roiRevision < -1 || finishedRois < 0 || unfinishedRois < 0
                || accepted && alignmentRevision < 0) throw new IllegalArgumentException("Invalid section progress");
        roiContentSha256 = Objects.requireNonNull(roiContentSha256);
        if (!roiContentSha256.isEmpty() && !roiContentSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Invalid saved ROI geometry identity");
        }
        Objects.requireNonNull(saveState);
        if (manualOutputIdentity != null && (!manualOutputIdentity.roiContentSha256().equals(roiContentSha256)
                || !manualOutputIdentity.selection().equals(exportSelection))) {
            throw new IllegalArgumentException("Saved output identity has a different ROI/channel scope");
        }
        if (checkpointPath != null && checkpointPath.isBlank()
                || saveState == SaveState.SAVED && checkpointPath == null) {
            throw new IllegalArgumentException("Saved review progress needs a checkpoint reference");
        }
    }

    public static BatchSectionProgress initial() {
        return new BatchSectionProgress(-1, false, -1, "", 0, 0, null, null, SaveState.UNSAVED, null);
    }

    BatchSectionProgress review(final long revision, final boolean isAccepted, final ReviewerRoiSession.Snapshot rois,
            final ExportSelection selection, final String checkpoint, final SaveState state) {
        if (revision < 0) throw new IllegalArgumentException("A review revision must be non-negative");
        return withSnapshot(revision, isAccepted, rois, selection,
                checkpoint == null ? checkpointPath : checkpoint, state);
    }

    BatchSectionProgress withSnapshot(final long revision, final boolean isAccepted, final ReviewerRoiSession.Snapshot rois,
            final ExportSelection selection, final String checkpoint, final SaveState state) {
        Objects.requireNonNull(rois); Objects.requireNonNull(selection);
        final int finished = (int) rois.rois().stream().filter(ReviewerRoi::finished).count();
        return new BatchSectionProgress(revision, isAccepted, rois.revision(), roiHash(rois), finished,
                rois.rois().size() - finished, selection, checkpoint, state, lastExport, null, batchExportSourceName);
    }

    BatchSectionProgress withManualOutputIdentity(final org.atlasalign.plugin.export.ManualRoiExportIdentity identity) {
        if (identity != null && (!identity.roiContentSha256().equals(roiContentSha256)
                || !identity.selection().equals(exportSelection))) {
            throw new IllegalArgumentException("Export identity does not match the captured ROI/channel scope");
        }
        return new BatchSectionProgress(alignmentRevision, accepted, roiRevision, roiContentSha256,
                finishedRois, unfinishedRois, exportSelection, checkpointPath, saveState, lastExport, identity, batchExportSourceName);
    }

    BatchSectionProgress withBatchSourceName(final String name) {
        return new BatchSectionProgress(alignmentRevision, accepted, roiRevision, roiContentSha256,
                finishedRois, unfinishedRois, exportSelection, checkpointPath, saveState, lastExport,
                manualOutputIdentity, Objects.requireNonNull(name));
    }

    BatchSectionProgress withExport(final ExportStamp stamp) {
        return new BatchSectionProgress(alignmentRevision, accepted, roiRevision, roiContentSha256,
                finishedRois, unfinishedRois, exportSelection, checkpointPath, saveState, Objects.requireNonNull(stamp), manualOutputIdentity, batchExportSourceName);
    }

    BatchSectionProgress reopened(final boolean checkpointFailed) {
        return new BatchSectionProgress(alignmentRevision, false, roiRevision, roiContentSha256,
                finishedRois, unfinishedRois, exportSelection, checkpointPath,
                checkpointFailed ? SaveState.FAILED : saveState, lastExport, manualOutputIdentity, batchExportSourceName);
    }

    void requireSourceIdentity(final org.atlasalign.core.SourceImageSnapshot parent, final BatchSection section) {
        for (final var identity : java.util.stream.Stream.of(manualOutputIdentity,
                lastExport == null ? null : lastExport.manualOutputIdentity()).filter(Objects::nonNull).toList()) {
            final var source = parent.metadata();
            final var expected = new org.atlasalign.core.SourceImageMetadata(section.width(), section.height(),
                    source.channels(), source.slices(), source.frames(), source.bitDepth(),
                    source.channelLabels(), source.stackPlaneLabels(), source.calibration());
            final var crop = identity.parentSource();
            final boolean wholeSource = crop == null && section.minimumX() == 0 && section.minimumY() == 0
                    && section.width() == source.width() && section.height() == source.height()
                    && identity.source().equals(parent);
            final boolean matchingCrop = crop != null && crop.pixelSha256().equals(parent.pixelSha256())
                    && crop.sourceName().equals(section.sourceName()) && crop.sourceWidth() == source.width()
                    && crop.sourceHeight() == source.height() && crop.sectionOffsetX() == section.minimumX()
                    && crop.sectionOffsetY() == section.minimumY();
            if (!identity.sectionId().equals(section.id()) || !identity.source().metadata().equals(expected)
                    || !(wholeSource || matchingCrop)) {
                throw new IllegalArgumentException("Saved export identity belongs to another source, calibration or section crop");
            }
        }
    }

    boolean hasOutputSourceEvidence() {
        return manualOutputIdentity != null || lastExport != null && lastExport.manualOutputIdentity() != null;
    }

    void requireCropPixelIdentity(final org.atlasalign.core.SourceImageSnapshot actualCrop) {
        for (final var identity : java.util.stream.Stream.of(manualOutputIdentity,
                lastExport == null ? null : lastExport.manualOutputIdentity()).filter(Objects::nonNull).toList()) {
            if (!identity.source().equals(actualCrop)) {
                throw new IllegalArgumentException("Saved export identity does not match the actual section pixels or metadata");
            }
        }
    }

    public ExportState exportState() {
        if (lastExport == null) return ExportState.NOT_EXPORTED;
        if (manualOutputIdentity == null || lastExport.manualOutputIdentity() == null) return ExportState.STALE;
        var current = manualOutputIdentity;
        if (lastExport.fixedBatchUnion()) {
            if (batchExportSourceName == null) return ExportState.STALE;
            current = current.withCombinedUnion(true).withSourceContext(batchExportSourceName,
                    java.util.Optional.ofNullable(current.parentSource()));
        }
        return current.equals(lastExport.manualOutputIdentity()) ? ExportState.CURRENT : ExportState.STALE;
    }

    public String summary() {
        return (alignmentRevision < 0 ? "Alignment not started" : accepted ? "Atlas accepted" : "Atlas needs review")
                + " · " + finishedRois + " ROI(s) ready"
                + (unfinishedRois == 0 ? "" : ", " + unfinishedRois + " unfinished")
                + " · " + switch (saveState) {
                    case UNSAVED -> "Review not saved"; case SAVED -> "Review saved";
                    case DIRTY -> "Unsaved edits"; case FAILED -> "Save needs attention";
                }
                + " · " + switch (exportState()) {
                    case NOT_EXPORTED -> "Not exported"; case CURRENT -> "Export current"; case STALE -> "Export stale";
                };
    }

    static String roiHash(final ReviewerRoiSession.Snapshot snapshot) {
        return org.atlasalign.plugin.export.ManualRoiExportIdentity.roiHash(snapshot);
    }

    static String reference(final Path projectDirectory, final Path checkpoint) {
        final Path absolute = checkpoint.toAbsolutePath().normalize();
        return absolute.startsWith(projectDirectory) ? projectDirectory.relativize(absolute).toString() : absolute.toString();
    }
}
