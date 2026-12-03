package org.atlasalign.application;

import java.util.ArrayList;
import java.util.Objects;
import java.util.List;
import org.atlasalign.core.BinaryMask;

/**
 * Auditable preview-only segmentation output.
 */
public record TissueSegmentationResult(
        BinaryMask mask,
        TissuePolarity polarity,
        float threshold,
        double foregroundFraction,
        double largestComponentFraction,
        double borderForegroundFraction,
        TissueSegmentationMethod method,
        float histogramLowerBound,
        float histogramUpperBound,
        boolean percentileWindowFallback,
        double candidateScore,
        List<TissueSegmentationCandidateDiagnostic> candidates,
        List<String> auditNotes,
        BinaryMask supportMask,
        TissueSupportDetectionMethod supportDetectionMethod) {

    private static final String UNCERTAIN_HALF_GEOMETRY =
            "The section outline was classified as partial or damaged before atlas matching. Inspect the tissue extent and any tears.";
    private static final String PROVISIONAL_HALF_GEOMETRY =
            "The primary stain shape was uncertain. The recovered fluorescence outline suggests one image half. Review the supplied atlas level and the visible tissue extent.";

    public TissueSegmentationResult(
            final BinaryMask mask,
            final TissuePolarity polarity,
            final float threshold,
            final double foregroundFraction,
            final double largestComponentFraction,
            final double borderForegroundFraction,
            final TissueSegmentationMethod method,
            final float histogramLowerBound,
            final float histogramUpperBound,
            final boolean percentileWindowFallback,
            final double candidateScore,
            final List<TissueSegmentationCandidateDiagnostic> candidates,
            final List<String> auditNotes) {
        this(mask, polarity, threshold, foregroundFraction,
                largestComponentFraction, borderForegroundFraction,
                method, histogramLowerBound, histogramUpperBound,
                percentileWindowFallback, candidateScore, candidates,
                auditNotes, mask,
                TissueSupportDetectionMethod.SEGMENTATION_MASK);
    }

    /** A display and placement outline. Primary stain measurements keep their original identity. */
    public TissueSegmentationResult withPaleSectionOutline(final BinaryMask outline) {
        return new TissueSegmentationResult(mask, polarity, threshold, foregroundFraction,
                largestComponentFraction, borderForegroundFraction, method, histogramLowerBound,
                histogramUpperBound, percentileWindowFallback, candidateScore, candidates, auditNotes,
                outline, TissueSupportDetectionMethod.PALE_BRIGHTFIELD_OUTLINE);
    }

    /** Replaces only the editable placement outline; the evidence-bearing segmentation stays fixed. */
    public TissueSegmentationResult withRecoveredSupportMask(final BinaryMask outline) {
        return new TissueSegmentationResult(mask, polarity, threshold, foregroundFraction,
                largestComponentFraction, borderForegroundFraction, method, histogramLowerBound,
                histogramUpperBound, percentileWindowFallback, candidateScore, candidates, auditNotes,
                outline, TissueSupportDetectionMethod.BACKGROUND_NOISE_ENVELOPE);
    }

    /** Stores a fluorescence outline used by a draft half-section match. */
    public TissueSegmentationResult withLowSignalSectionEnvelope(final BinaryMask outline) {
        return new TissueSegmentationResult(mask, polarity, threshold, foregroundFraction,
                largestComponentFraction, borderForegroundFraction, method, histogramLowerBound,
                histogramUpperBound, percentileWindowFallback, candidateScore, candidates, auditNotes,
                outline, TissueSupportDetectionMethod.FLUORESCENCE_LOW_SIGNAL_OUTLINE);
    }

    /** Retains the pre-match geometry caution when the atlas draft proposes one image side. */
    public TissueSegmentationResult withHalfAtlasGeometryAudit(final SectionGeometry observedGeometry) {
        if (observedGeometry != SectionGeometry.PARTIAL_OR_DAMAGED || halfAtlasGeometryWasUncertain()) {
            return this;
        }
        return withAuditNote(UNCERTAIN_HALF_GEOMETRY);
    }

    public TissueSegmentationResult withProvisionalHalfOutlineAudit() {
        return auditNotes.contains(PROVISIONAL_HALF_GEOMETRY) ? this : withAuditNote(PROVISIONAL_HALF_GEOMETRY);
    }

    private TissueSegmentationResult withAuditNote(final String note) {
        final var notes = new ArrayList<>(auditNotes);
        notes.add(note);
        return new TissueSegmentationResult(mask, polarity, threshold, foregroundFraction,
                largestComponentFraction, borderForegroundFraction, method, histogramLowerBound,
                histogramUpperBound, percentileWindowFallback, candidateScore, candidates, notes,
                supportMask, supportDetectionMethod);
    }

    public boolean halfAtlasGeometryWasUncertain() {
        return auditNotes.contains(UNCERTAIN_HALF_GEOMETRY) || auditNotes.contains(PROVISIONAL_HALF_GEOMETRY);
    }

    public TissueSegmentationResult {
        mask = Objects.requireNonNull(mask, "mask");
        polarity = Objects.requireNonNull(polarity, "polarity");
        method = Objects.requireNonNull(method, "method");
        candidates = List.copyOf(
                Objects.requireNonNull(candidates, "candidates"));
        auditNotes = List.copyOf(
                Objects.requireNonNull(auditNotes, "auditNotes"));
        supportMask = Objects.requireNonNull(supportMask, "supportMask");
        supportDetectionMethod = Objects.requireNonNull(
                supportDetectionMethod, "supportDetectionMethod");
        if (!Float.isFinite(threshold)
                || !Float.isFinite(histogramLowerBound)
                || !Float.isFinite(histogramUpperBound)
                || histogramUpperBound <= histogramLowerBound
                || !unitInterval(foregroundFraction)
                || !unitInterval(largestComponentFraction)
                || !unitInterval(borderForegroundFraction)
                || !Double.isFinite(candidateScore)
                || candidates.size() < 4
                || candidates.size() > 8
                || supportMask.width() != mask.width()
                || supportMask.height() != mask.height()
                || supportMask.isEmpty()
                || auditNotes.stream().anyMatch(
                        note -> note == null || note.isBlank())) {
            throw new IllegalArgumentException(
                    "Segmentation diagnostics are invalid");
        }
    }

    private static boolean unitInterval(final double value) {
        return Double.isFinite(value) && value >= 0 && value <= 1;
    }
}
