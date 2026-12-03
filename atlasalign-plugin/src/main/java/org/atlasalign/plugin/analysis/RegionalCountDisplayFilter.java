package org.atlasalign.plugin.analysis;

import java.util.Objects;

/** Reversible display-only filter for small automated instance proposals. */
final class RegionalCountDisplayFilter {
    private RegionalCountDisplayFilter() { }

    static boolean includes(final DetectionReview review,
            final DetectionReview.ObjectEdit object,
            final long minimumFootprintSamples) {
        Objects.requireNonNull(review, "review");
        Objects.requireNonNull(object, "object");
        if (minimumFootprintSamples < 1) {
            throw new IllegalArgumentException("The minimum footprint must be at least one native sample.");
        }
        if (object.manual()) return true;
        return review.originalFootprintSamples(object.id())
                .orElse(0L) >= minimumFootprintSamples;
    }
}
