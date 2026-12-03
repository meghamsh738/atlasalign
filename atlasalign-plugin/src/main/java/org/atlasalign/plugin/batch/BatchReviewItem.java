package org.atlasalign.plugin.batch;

import ij.ImagePlus;
import java.util.Objects;
import org.atlasalign.core.SourceImageSnapshot;

/** Runtime link between a persisted section descriptor and its open source. */
public record BatchReviewItem(
        ImagePlus source,
        SourceImageSnapshot verifiedSource,
        BatchSection section,
        BatchSectionProgress progress,
        BatchSectionReviewSettings reviewSettings) {

    public BatchReviewItem(final ImagePlus source, final SourceImageSnapshot verifiedSource, final BatchSection section) {
        this(source, verifiedSource, section, BatchSectionProgress.initial(),
                BatchSectionReviewSettings.empty());
    }

    public BatchReviewItem(final ImagePlus source, final SourceImageSnapshot verifiedSource,
            final BatchSection section, final BatchSectionProgress progress) {
        this(source, verifiedSource, section, progress,
                BatchSectionReviewSettings.empty());
    }

    public BatchReviewItem {
        source = Objects.requireNonNull(source, "source");
        verifiedSource = Objects.requireNonNull(
                verifiedSource, "verifiedSource");
        section = Objects.requireNonNull(section, "section");
        progress = Objects.requireNonNull(progress, "progress");
        reviewSettings = Objects.requireNonNull(reviewSettings, "reviewSettings");
        if (!verifiedSource.pixelSha256().equals(
                section.sourcePixelSha256())
                || verifiedSource.metadata().width()
                != section.sourceWidth()
                || verifiedSource.metadata().height()
                != section.sourceHeight()) {
            throw new IllegalArgumentException(
                    "Batch item source does not match its section descriptor");
        }
    }

    BatchReviewItem withSection(final BatchSection value) {
        return new BatchReviewItem(source, verifiedSource, value, progress,
                reviewSettings);
    }

    BatchReviewItem withProgress(final BatchSectionProgress value) {
        return new BatchReviewItem(source, verifiedSource, section, value,
                reviewSettings);
    }

    BatchReviewItem withReviewSettings(final BatchSectionReviewSettings value) {
        return new BatchReviewItem(source, verifiedSource, section, progress,
                value);
    }
}
