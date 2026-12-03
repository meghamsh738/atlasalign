package org.atlasalign.plugin.review;

import java.util.Collection;
import java.util.Locale;
import java.util.Objects;
import org.atlasalign.application.roi.ReviewerRoiSide;

/** Names new manual ROIs from the current section, registration channel, guide, and side. */
final class ManualRoiNaming {

    private ManualRoiNaming() { }

    static String suggestion(
            final String sectionId,
            final int registrationChannel,
            final String regionAcronym,
            final ReviewerRoiSide side) {
        final String section = requireText(sectionId, "sectionId");
        final String region = requireText(regionAcronym, "regionAcronym");
        if (registrationChannel <= 0) {
            throw new IllegalArgumentException(
                    "registrationChannel must be positive");
        }
        return section + " · C" + registrationChannel + " · " + region
                + " · " + sideLabel(Objects.requireNonNull(side, "side"));
    }

    static String uniqueSuggestion(
            final String suggestion,
            final Collection<String> existingNames) {
        final String base = requireText(suggestion, "suggestion");
        final Collection<String> checkedNames = Objects.requireNonNull(
                existingNames, "existingNames");
        if (!containsIgnoreCase(checkedNames, base)) {
            return base;
        }
        for (int suffix = 2; ; suffix++) {
            final String candidate = base + " " + suffix;
            if (!containsIgnoreCase(checkedNames, candidate)) {
                return candidate;
            }
        }
    }

    static String forNewRoi(
            final boolean automatic,
            final String customName,
            final String suggestion) {
        return automatic ? requireText(suggestion, "suggestion")
                : requireText(customName, "customName");
    }

    private static boolean containsIgnoreCase(
            final Collection<String> names,
            final String candidate) {
        return names.stream().anyMatch(name -> name != null
                && name.toLowerCase(Locale.ROOT).equals(
                        candidate.toLowerCase(Locale.ROOT)));
    }

    private static String sideLabel(final ReviewerRoiSide side) {
        return switch (side) {
            case LEFT -> "Left";
            case RIGHT -> "Right";
            case BILATERAL -> "Bilateral";
            case UNKNOWN -> "Unknown";
        };
    }

    private static String requireText(final String value, final String field) {
        final String checked = Objects.requireNonNull(value, field).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return checked;
    }
}
