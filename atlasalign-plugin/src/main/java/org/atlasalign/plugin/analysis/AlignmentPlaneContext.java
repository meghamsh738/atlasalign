package org.atlasalign.plugin.analysis;

import java.util.Locale;
import java.util.Objects;
import org.atlasalign.application.AllenCoronalLevel;
import org.atlasalign.application.AtlasPlaneTilt;

/** Captured atlas plane, never a correction to the measured tissue or its pixels. */
public record AlignmentPlaneContext(String atlasIdentitySha256, String sourcePixelSha256,
        long alignmentRevision, int atlasLevel, double leftRightTiltDegrees,
        double topBottomTiltDegrees, int registrationChannel, int registrationSlice,
        int registrationFrame) {
    public AlignmentPlaneContext {
        if (Objects.requireNonNull(atlasIdentitySha256).isBlank()
                || Objects.requireNonNull(sourcePixelSha256).isBlank())
            throw new IllegalArgumentException("Atlas and source identity are required for a plane check");
        if (alignmentRevision < 0 || atlasLevel < 0 || atlasLevel >= AllenCoronalLevel.PLANE_COUNT
                || registrationChannel < 1 || registrationSlice < 1 || registrationFrame < 1)
            throw new IllegalArgumentException("Invalid cutting-plane context");
        new AtlasPlaneTilt(leftRightTiltDegrees, topBottomTiltDegrees);
    }

    public String description() {
        return String.format(Locale.ROOT,
                "Atlas level %d · left–right %.1f° · top–bottom %.1f° · registration C%d/Z%d/T%d",
                atlasLevel, leftRightTiltDegrees, topBottomTiltDegrees,
                registrationChannel, registrationSlice, registrationFrame);
    }
}
