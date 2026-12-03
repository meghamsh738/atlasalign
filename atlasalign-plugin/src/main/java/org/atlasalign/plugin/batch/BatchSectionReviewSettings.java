package org.atlasalign.plugin.batch;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import org.atlasalign.application.RegistrationInput;
import org.atlasalign.application.export.ExportSelection;

/** Per-section preset metadata; guide/ROI geometry remains section-local. */
public record BatchSectionReviewSettings(
        RegistrationInput registrationInput,
        ExportSelection exportSelection,
        List<BatchRegionTarget> regionTargets,
        String presetName,
        String exceptionReason,
        String replacementOfSectionId) {

    public BatchSectionReviewSettings {
        if ((registrationInput == null) != (exportSelection == null)) {
            throw new IllegalArgumentException(
                    "Section settings need both registration and export scope");
        }
        if (registrationInput != null
                && (registrationInput.slice() != exportSelection.slice()
                || registrationInput.frame() != exportSelection.frame())) {
            throw new IllegalArgumentException(
                    "Registration and export scope must use the same Z/T");
        }
        regionTargets = List.copyOf(Objects.requireNonNull(
                regionTargets, "regionTargets"));
        if (regionTargets.stream().anyMatch(Objects::isNull)
                || new HashSet<>(regionTargets.stream()
                        .map(BatchRegionTarget::regionId).toList()).size()
                        != regionTargets.size()) {
            throw new IllegalArgumentException("Section region targets must be unique");
        }
        presetName = blankToNull(presetName);
        exceptionReason = exceptionReason == null ? "" : exceptionReason.trim();
        replacementOfSectionId = blankToNull(replacementOfSectionId);
    }

    public static BatchSectionReviewSettings empty() {
        return new BatchSectionReviewSettings(null, null, List.of(), null, "", null);
    }

    public BatchSectionReviewSettings withPreset(final BatchReviewPreset preset) {
        final BatchReviewPreset checked = Objects.requireNonNull(preset, "preset");
        return new BatchSectionReviewSettings(checked.registrationInput(),
                checked.exportSelection(), checked.regionTargets(), checked.name(), "",
                replacementOfSectionId);
    }

    public BatchSectionReviewSettings withException(
            final String reason) {
        return new BatchSectionReviewSettings(registrationInput, exportSelection,
                regionTargets, presetName, reason, replacementOfSectionId);
    }

    public BatchSectionReviewSettings asReplacementOf(final String sectionId) {
        return new BatchSectionReviewSettings(registrationInput, exportSelection,
                regionTargets, presetName, exceptionReason, sectionId);
    }

    private static String blankToNull(final String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
