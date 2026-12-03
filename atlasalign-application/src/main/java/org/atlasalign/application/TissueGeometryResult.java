package org.atlasalign.application;

import java.util.Objects;
import java.util.OptionalDouble;
import org.atlasalign.core.MaskBounds;

/**
 * Geometry classification with the measurements used to reach it.
 */
public record TissueGeometryResult(
        SectionGeometry geometry,
        MaskBounds bounds,
        double widthToHeightRatio,
        double foregroundToBoundsFraction,
        double imageLeftEdgeDispersion,
        double imageRightEdgeDispersion,
        double bilateralMirroredOverlap,
        double hemisphereBalance,
        int connectedComponentCount,
        int substantialComponentCount,
        OptionalDouble medialEdgeX) {

    public TissueGeometryResult {
        geometry = Objects.requireNonNull(geometry, "geometry");
        bounds = Objects.requireNonNull(bounds, "bounds");
        medialEdgeX = Objects.requireNonNull(medialEdgeX, "medialEdgeX");
        if (!positiveFinite(widthToHeightRatio)
                || !unitInterval(foregroundToBoundsFraction)
                || !unitInterval(imageLeftEdgeDispersion)
                || !unitInterval(imageRightEdgeDispersion)
                || !unitInterval(bilateralMirroredOverlap)
                || !unitInterval(hemisphereBalance)
                || connectedComponentCount < (geometry == SectionGeometry.MANUAL_UNCLASSIFIED ? 0 : 1)
                || substantialComponentCount < 0
                || substantialComponentCount > connectedComponentCount
                || medialEdgeX.isPresent()
                && !Double.isFinite(medialEdgeX.getAsDouble())) {
            throw new IllegalArgumentException(
                    "Tissue geometry diagnostics are invalid");
        }
        if (geometry == SectionGeometry.MANUAL_UNCLASSIFIED
                && (foregroundToBoundsFraction != 0
                || imageLeftEdgeDispersion != 0
                || imageRightEdgeDispersion != 0
                || bilateralMirroredOverlap != 0
                || hemisphereBalance != 0
                || connectedComponentCount != 0
                || substantialComponentCount != 0
                || medialEdgeX.isPresent())) {
            throw new IllegalArgumentException(
                    "Manual unclassified geometry must use zero-evidence sentinels");
        }
    }

    /**
     * Creates a non-evidence geometry placeholder for manual region placement.
     * Bounds describe the preview canvas only; no image pixels are classified.
     */
    public static TissueGeometryResult manualUnclassified(final int width, final int height) {
        if (width <= 0 || height <= 0) {
            throw new IllegalArgumentException("Preview dimensions must be positive");
        }
        return new TissueGeometryResult(
                SectionGeometry.MANUAL_UNCLASSIFIED,
                new org.atlasalign.core.MaskBounds(0, 0, width - 1, height - 1),
                width / (double) height,
                0, 0, 0, 0, 0, 0, 0,
                OptionalDouble.empty());
    }

    public boolean anatomicalLateralityRequiresConfirmation() {
        return geometry != SectionGeometry.FULL;
    }

    private static boolean positiveFinite(final double value) {
        return Double.isFinite(value) && value > 0;
    }

    private static boolean unitInterval(final double value) {
        return Double.isFinite(value) && value >= 0 && value <= 1;
    }
}
