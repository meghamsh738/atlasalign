package org.atlasalign.plugin.batch;

import java.util.List;
import java.util.Objects;
import org.atlasalign.core.Point2D;

/** Pending source-space marker awaiting explicit reviewer acceptance. */
public record SlideSectionProposal(
        String id,
        String sourceId,
        String name,
        List<Point2D> markerVertices,
        Origin origin,
        int threshold,
        int previewWidth,
        int previewHeight,
        int componentPixels,
        double approximateSourceArea,
        String replacementOfSectionId) {

    public enum Origin {
        AUTOMATIC,
        MANUAL,
        SPLIT
    }

    public SlideSectionProposal {
        id = requireText(id, "id");
        sourceId = requireText(sourceId, "sourceId");
        name = requireText(name, "name");
        markerVertices = List.copyOf(Objects.requireNonNull(
                markerVertices, "markerVertices"));
        if (markerVertices.size() < 3) {
            throw new IllegalArgumentException(
                    "A section proposal needs at least three vertices");
        }
        origin = Objects.requireNonNull(origin, "origin");
        if (origin == Origin.AUTOMATIC) {
            if (threshold < 0 || threshold > 255 || previewWidth <= 0
                    || previewHeight <= 0
                    || previewWidth > org.atlasalign.application.SlideSectionSuggester.MAX_PREVIEW_DIMENSION
                    || previewHeight > org.atlasalign.application.SlideSectionSuggester.MAX_PREVIEW_DIMENSION
                    || componentPixels < 1
                    || !Double.isFinite(approximateSourceArea)
                    || approximateSourceArea <= 0) {
                throw new IllegalArgumentException(
                        "Automatic proposal evidence is incomplete");
            }
        } else if (threshold < -1 || previewWidth < 0 || previewHeight < 0
                || componentPixels < 0 || !Double.isFinite(approximateSourceArea)
                || approximateSourceArea < 0) {
            throw new IllegalArgumentException(
                    "Manual proposal metadata is invalid");
        }
        replacementOfSectionId = blankToNull(replacementOfSectionId);
    }

    public SlideSectionProposal withVertices(
            final List<Point2D> vertices) {
        return new SlideSectionProposal(id, sourceId, name, vertices,
                origin == Origin.AUTOMATIC ? Origin.MANUAL : origin,
                origin == Origin.AUTOMATIC ? -1 : threshold,
                origin == Origin.AUTOMATIC ? 0 : previewWidth,
                origin == Origin.AUTOMATIC ? 0 : previewHeight,
                origin == Origin.AUTOMATIC ? 0 : componentPixels,
                origin == Origin.AUTOMATIC ? 0 : approximateSourceArea,
                replacementOfSectionId);
    }

    public SlideSectionProposal withName(final String value) {
        return new SlideSectionProposal(id, sourceId, value,
                markerVertices, origin, threshold, previewWidth,
                previewHeight, componentPixels, approximateSourceArea,
                replacementOfSectionId);
    }

    private static String requireText(final String value, final String field) {
        final String checked = Objects.requireNonNull(value, field).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return checked;
    }

    private static String blankToNull(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
