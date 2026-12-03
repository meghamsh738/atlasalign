package org.atlasalign.plugin.analysis.cci;

import java.time.Instant;
import java.util.Objects;
import org.atlasalign.plugin.analysis.AlignmentPlaneContext;

/** The researcher's comparability assessment. It does not alter CCI geometry or confidence. */
public record CciPlaneReview(AlignmentPlaneContext plane, Assessment assessment,
        String reviewedAt, String notes) {
    public enum Assessment {
        NOT_CHECKED("Not checked"), SUITABLE("Suitable for comparison"), UNCERTAIN("Uncertain");
        private final String label;
        Assessment(String label) { this.label = label; }
        @Override public String toString() { return label; }
    }
    public CciPlaneReview {
        Objects.requireNonNull(assessment);
        reviewedAt = Objects.requireNonNullElse(reviewedAt, "");
        notes = Objects.requireNonNullElse(notes, "").trim();
        if (assessment != Assessment.NOT_CHECKED && (plane == null || reviewedAt.isBlank()))
            throw new IllegalArgumentException("A plane assessment requires a captured plane and review time");
        if (!reviewedAt.isBlank()) Instant.parse(reviewedAt);
    }
    public static CciPlaneReview unchecked() { return new CciPlaneReview(null, Assessment.NOT_CHECKED, "", ""); }
    public boolean current(AlignmentPlaneContext latest, int slice, int frame) {
        return plane != null && plane.equals(latest)
                && plane.registrationSlice() == slice && plane.registrationFrame() == frame;
    }
    public String warning(AlignmentPlaneContext latest, int slice, int frame) {
        if (assessment == Assessment.NOT_CHECKED) return "Cutting plane not checked. Compare intact landmarks on both sides before interpreting mirrored tissue loss.";
        if (!current(latest, slice, frame)) return "Plane check needs review: the alignment or optical plane has changed. CCI outlines are retained.";
        if (assessment == Assessment.UNCERTAIN) return "Cutting-plane comparability is uncertain. Mirrored areas are geometric estimates and may compare different anatomy.";
        return "Plane comparison marked suitable by the reviewer. CCI areas remain measurements on the original section.";
    }
}
