package org.atlasalign.plugin.analysis;

import java.util.Objects;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.application.roi.ReviewerRoiSide;

/** One HIP region tied to a visible image half and its known/unknown biology side. */
public record RegionalCountSide(String roiId, VisibleSide visibleSide,
        AtlasSide atlasSide, ReviewerRoiSide biologicalSide,
        int atlasRegionId, String acronym, String name) {
    public enum VisibleSide { IMAGE_LEFT, IMAGE_RIGHT }

    public RegionalCountSide {
        if (Objects.requireNonNull(roiId, "roiId").isBlank()
                || Objects.requireNonNull(acronym, "acronym").isBlank()
                || Objects.requireNonNull(name, "name").isBlank()
                || atlasRegionId <= 0) {
            throw new IllegalArgumentException("Regional count side identity is invalid");
        }
        Objects.requireNonNull(visibleSide, "visibleSide");
        Objects.requireNonNull(atlasSide, "atlasSide");
        Objects.requireNonNull(biologicalSide, "biologicalSide");
        if (biologicalSide == ReviewerRoiSide.BILATERAL) {
            throw new IllegalArgumentException("A per-visible-hemisphere region cannot be bilateral");
        }
    }
}
