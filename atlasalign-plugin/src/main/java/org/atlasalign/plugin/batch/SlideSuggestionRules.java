package org.atlasalign.plugin.batch;

import java.util.Objects;
import org.atlasalign.application.SlideSectionSuggester;

/** Per-slide settings for review-only section proposals. */
public record SlideSuggestionRules(
        int channel,
        SlideSectionSuggester.Polarity polarity,
        long minimumSourceArea) {

    public SlideSuggestionRules {
        if (channel < 1) {
            throw new IllegalArgumentException(
                    "Suggestion channel must be 1-based and positive");
        }
        polarity = Objects.requireNonNull(polarity, "polarity");
        if (minimumSourceArea < 1) {
            throw new IllegalArgumentException(
                    "Minimum component area must be at least one source pixel");
        }
    }

    public static SlideSuggestionRules defaults(final int channel) {
        return new SlideSuggestionRules(channel,
                SlideSectionSuggester.Polarity.AUTO, 10_000);
    }
}
