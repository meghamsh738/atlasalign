package org.atlasalign.application;

import java.util.Objects;
import java.util.Optional;
import org.atlasalign.application.manual.ManualHemisphereWarp2D;

/**
 * Resolves the atlas half used for fitting without claiming anatomical
 * laterality when the reviewer has not chosen it.
 *
 * <p>An explicit LEFT or RIGHT choice always wins. If laterality remains
 * UNSURE, the image-side geometry and the current Direct/Reflected mapping
 * provide a reversible fit-side suggestion only. The suggestion never changes
 * {@link ObservedAnatomicalHemisphere} or acceptance evidence.</p>
 */
public final class HalfFitSideSuggestion {

    private HalfFitSideSuggestion() {
    }

    /**
     * Returns the atlas side to use for a Half operation, if one is supported.
     *
     * @param geometry observed image-side geometry
     * @param orientation current explicit atlas-to-image orientation
     * @param observed reviewer-selected anatomical side, or UNSURE
     * @return an explicit or suggested atlas side; empty when ambiguous
     */
    public static Optional<ManualHemisphereWarp2D.AtlasSide> atlasSideFor(
            final SectionGeometry geometry,
            final AtlasOrientation orientation,
            final ObservedAnatomicalHemisphere observed) {
        Objects.requireNonNull(geometry, "geometry");
        Objects.requireNonNull(orientation, "orientation");
        Objects.requireNonNull(observed, "observed");
        if (observed == ObservedAnatomicalHemisphere.LEFT) {
            return Optional.of(ManualHemisphereWarp2D.AtlasSide.LEFT);
        }
        if (observed == ObservedAnatomicalHemisphere.RIGHT) {
            return Optional.of(ManualHemisphereWarp2D.AtlasSide.RIGHT);
        }
        if (observed != ObservedAnatomicalHemisphere.UNSURE
                || !orientation.confirmed()) {
            return Optional.empty();
        }
        final boolean atlasLeftAppearsOnImageLeft =
                !orientation.reflected();
        return switch (geometry) {
            case IMAGE_LEFT_HALF -> Optional.of(
                    atlasLeftAppearsOnImageLeft
                            ? ManualHemisphereWarp2D.AtlasSide.LEFT
                            : ManualHemisphereWarp2D.AtlasSide.RIGHT);
            case IMAGE_RIGHT_HALF -> Optional.of(
                    atlasLeftAppearsOnImageLeft
                            ? ManualHemisphereWarp2D.AtlasSide.RIGHT
                            : ManualHemisphereWarp2D.AtlasSide.LEFT);
            case FULL, BILATERAL_REVIEW_REQUIRED, PARTIAL_OR_DAMAGED,
                    MANUAL_UNCLASSIFIED ->
                    Optional.empty();
        };
    }

    /**
     * Returns true when a Half fit side comes only from the image geometry and
     * orientation rather than an explicit anatomical LEFT or RIGHT choice.
     */
    public static boolean isSuggested(
            final SectionGeometry geometry,
            final AtlasOrientation orientation,
            final ObservedAnatomicalHemisphere observed) {
        return observed == ObservedAnatomicalHemisphere.UNSURE
                && atlasSideFor(geometry, orientation, observed).isPresent();
    }
}
