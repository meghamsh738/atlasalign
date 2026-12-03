package org.atlasalign.plugin.batch;

import java.util.Objects;
import org.atlasalign.application.roi.ReviewerRoiGuideLink;

/** Verified atlas target metadata reusable across sections without ROI geometry. */
public record BatchRegionTarget(
        int regionId,
        String acronym,
        String name,
        boolean includesDescendants) {

    public BatchRegionTarget {
        if (regionId <= 0) {
            throw new IllegalArgumentException("Region target ID must be positive");
        }
        acronym = requireText(acronym, "acronym");
        name = requireText(name, "name");
    }

    static BatchRegionTarget from(final ReviewerRoiGuideLink link) {
        final ReviewerRoiGuideLink checked = Objects.requireNonNull(link, "link");
        return new BatchRegionTarget(checked.regionId(), checked.acronym(),
                checked.name(), checked.includesDescendants());
    }

    private static String requireText(final String value, final String field) {
        final String checked = Objects.requireNonNull(value, field).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return checked;
    }
}
