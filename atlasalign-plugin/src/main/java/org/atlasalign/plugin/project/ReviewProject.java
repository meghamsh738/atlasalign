package org.atlasalign.plugin.project;

import java.util.Objects;
import java.util.Optional;
import org.atlasalign.application.AlignmentReviewCheckpoint;
import org.atlasalign.application.DisplaySettings;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.application.roi.ReviewerRoiSession;
import org.atlasalign.plugin.export.ManualRoiExportService.ParentSourceContext;

/** Versioned project payload. Sources/caches are referenced; no image/model buffers are embedded. */
public record ReviewProject(SourceReference source, String atlasCacheDirectory,
        AlignmentReviewCheckpoint alignment, RegistrationInput registrationInput,
        DisplaySettings displaySettings, ExportSelection exportSelection,
        ReviewerRoiSession.Snapshot rois, ReviewUiState ui,
        Optional<ParentSourceContext> parentSource,
        Optional<ReviewBorderDraftSnapshot> borderDraft) {
    /** Compatibility overload for projects created before Border drafts were persisted. */
    public ReviewProject(final SourceReference source, final String atlasCacheDirectory,
            final AlignmentReviewCheckpoint alignment, final RegistrationInput registrationInput,
            final DisplaySettings displaySettings, final ExportSelection exportSelection,
            final ReviewerRoiSession.Snapshot rois, final ReviewUiState ui,
            final Optional<ParentSourceContext> parentSource) {
        this(source, atlasCacheDirectory, alignment, registrationInput, displaySettings,
                exportSelection, rois, ui, parentSource, Optional.empty());
    }

    public record SourceReference(String title, Optional<String> path) {
        public SourceReference {
            title = Objects.requireNonNull(title, "title");
            path = Objects.requireNonNull(path, "path");
            if (title.isBlank() || path.filter(String::isBlank).isPresent()) {
                throw new IllegalArgumentException("Source reference must identify an image");
            }
        }
    }
    public ReviewProject {
        Objects.requireNonNull(source, "source");
        atlasCacheDirectory = Objects.requireNonNull(atlasCacheDirectory, "atlasCacheDirectory");
        if (atlasCacheDirectory.isBlank()) throw new IllegalArgumentException("Project needs an atlas cache reference");
        Objects.requireNonNull(alignment, "alignment"); Objects.requireNonNull(registrationInput, "registrationInput");
        Objects.requireNonNull(displaySettings, "displaySettings"); Objects.requireNonNull(exportSelection, "exportSelection");
        Objects.requireNonNull(rois, "rois"); Objects.requireNonNull(ui, "ui");
        final var preview = alignment.basis().previewDimensions();
        for (final var point : ui.sectionOutlineDraft().points()) {
            if (point.x() < 0 || point.y() < 0 || point.x() > preview.width() || point.y() > preview.height())
                throw new IllegalArgumentException("Saved outline draft is outside this section preview");
        }
        parentSource = Objects.requireNonNull(parentSource, "parentSource");
        borderDraft = Objects.requireNonNull(borderDraft, "borderDraft");
        final var metadata = alignment.basis().sourceSnapshot().metadata();
        registrationInput.validateAgainst(metadata); displaySettings.validateAgainst(metadata);
        exportSelection.validateAgainst(metadata);
        if (exportSelection.slice() != registrationInput.slice() || exportSelection.frame() != registrationInput.frame()
                || rois.sourceWidth() != metadata.width() || rois.sourceHeight() != metadata.height()) {
            throw new IllegalArgumentException("Project geometry and image scope do not match");
        }
        // The editor's existing restore gate validates IDs, bounds and active unfinished parts.
        ReviewerRoiSession.restore(rois.sectionId(), rois.sourceWidth(), rois.sourceHeight(),
                rois.rois(), rois.activeRoiId(), rois.activePartId(), rois.revision());
        borderDraft.ifPresent(saved -> validateBorderDraft(saved, alignment));
    }

    private static void validateBorderDraft(final ReviewBorderDraftSnapshot saved,
            final AlignmentReviewCheckpoint checkpoint) {
        final var basis = checkpoint.basis();
        if (saved.checkpointContentRevision() != checkpoint.contentRevision()
                || !saved.sourceHash().equals(basis.sourceSnapshot().pixelSha256())
                || !saved.atlasHash().equals(basis.atlas().identitySha256())) {
            throw new IllegalArgumentException("Saved Border draft identity does not match the project checkpoint");
        }
        saved.active().ifPresent(set -> {
            if (set.contentRevision() != checkpoint.contentRevision()) {
                throw new IllegalArgumentException("Active Border draft revision does not match the project checkpoint");
            }
            java.util.stream.Stream.concat(set.primary().stream(), set.secondary().stream())
                    .map(ReviewBorderDraftSnapshot.SideDraft::request)
                    .forEach(request -> {
                        if (request.previewWidth() != basis.previewDimensions().width()
                                || request.previewHeight() != basis.previewDimensions().height()
                                || request.orientation() != checkpoint.content().orientation()
                                || request.sectionMode() != checkpoint.content().reviewSectionMode()) {
                            throw new IllegalArgumentException("Active Border draft geometry does not match the project checkpoint");
                        }
                        request.precondition().requireMatches(checkpoint.content(), basis);
                    });
        });
    }
}
