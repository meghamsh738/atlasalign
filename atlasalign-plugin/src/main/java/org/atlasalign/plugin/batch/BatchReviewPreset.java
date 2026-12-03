package org.atlasalign.plugin.batch;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.export.ExportSelection;
import org.atlasalign.core.SourceImageMetadata;

/** Reusable image scope and verified target metadata; it never contains ROI geometry. */
public record BatchReviewPreset(
        String name,
        RegistrationInput registrationInput,
        List<Integer> exportChannels,
        List<BatchRegionTarget> regionTargets) {

    public BatchReviewPreset {
        name = requireText(name, "name");
        Objects.requireNonNull(registrationInput, "registrationInput");
        exportChannels = List.copyOf(Objects.requireNonNull(
                exportChannels, "exportChannels"));
        if (exportChannels.isEmpty()
                || exportChannels.stream().anyMatch(channel -> channel == null || channel < 1)
                || new HashSet<>(exportChannels).size() != exportChannels.size()) {
            throw new IllegalArgumentException(
                    "Preset export channels must be unique positive indices");
        }
        regionTargets = List.copyOf(Objects.requireNonNull(
                regionTargets, "regionTargets"));
        final Set<Integer> ids = new HashSet<>();
        final Set<String> acronyms = new HashSet<>();
        for (final BatchRegionTarget target : regionTargets) {
            Objects.requireNonNull(target, "region target");
            if (!ids.add(target.regionId())
                    || !acronyms.add(target.acronym().toLowerCase(java.util.Locale.ROOT))) {
                throw new IllegalArgumentException("Preset region targets must be unique");
            }
        }
        final List<Integer> sorted = exportChannels.stream().sorted().toList();
        if (!sorted.equals(exportChannels)) {
            throw new IllegalArgumentException(
                    "Preset export channels must be in ascending source order");
        }
    }

    public ExportSelection exportSelection() {
        return new ExportSelection(exportChannels,
                registrationInput.slice(), registrationInput.frame());
    }

    public void validateAgainst(final SourceImageMetadata metadata) {
        final SourceImageMetadata checked = Objects.requireNonNull(metadata, "metadata");
        registrationInput.validateAgainst(checked);
        exportSelection().validateAgainst(checked);
    }

    private static String requireText(final String value, final String field) {
        final String checked = Objects.requireNonNull(value, field).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return checked;
    }
}
