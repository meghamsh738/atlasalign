package org.atlasalign.application;

import java.util.Objects;
import org.atlasalign.core.AffineTransform2D;
import org.atlasalign.core.CoordinateSpace2D;

/**
 * Exterior-boundary affine fit proposed by manual Setup, with preview-space
 * residual, mask overlap and a fingerprint of the masks and starting pose.
 */
public record ManualSetupFit(
        AffineTransform2D atlasToPreview,
        double boundaryRmsPixels,
        double overlap,
        String inputHash) {

    public ManualSetupFit {
        atlasToPreview = Objects.requireNonNull(
                atlasToPreview, "atlasToPreview");
        inputHash = Objects.requireNonNull(inputHash, "inputHash");
        if (atlasToPreview.sourceSpace()
                        != CoordinateSpace2D.ATLAS_PLANE_PIXEL
                || atlasToPreview.destinationSpace()
                        != CoordinateSpace2D.PREVIEW_PIXEL) {
            throw new IllegalArgumentException(
                    "Manual Setup fit must map atlas-plane pixels to preview pixels");
        }
        if (!Double.isFinite(boundaryRmsPixels)
                || boundaryRmsPixels < 0
                || !Double.isFinite(overlap)
                || overlap < 0
                || overlap > 1) {
            throw new IllegalArgumentException(
                    "Manual Setup diagnostics must be finite and in range");
        }
        if (!inputHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException(
                    "inputHash must be lowercase SHA-256 hex");
        }
    }
}
