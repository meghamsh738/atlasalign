package org.atlasalign.application.manual;

/**
 * Selects the curve used between accepted outer-border endpoints.
 *
 * <p>This is deliberately separate from {@link BoundaryFitMatchOrigin}:
 * provenance records how a target was obtained, while this mode records the
 * fitting behavior requested by the caller.</p>
 */
public enum BoundaryArcFitMode {
    /** Preserve the existing origin-aware manual/detected arc behavior. */
    ORIGIN_AWARE,
    /** Deform the currently installed atlas border between the requested dots. */
    CURRENT_BORDER,
    /**
     * Use the same smooth current-border curve, allowing up to two preview
     * pixels of residual between included dots. Included endpoints remain
     * exact; mesh and locality safety checks are unchanged.
     */
    PRACTICAL_BORDER;

    /** Maximum accepted residual along an arc between included endpoints. */
    public double maximumInterDotResidualPixels() {
        return this == PRACTICAL_BORDER ? 2.0 : 0.5;
    }

    /** Whether this mode always follows the installed atlas-border curve. */
    public boolean usesCurrentBorderCurve() {
        return this == CURRENT_BORDER || this == PRACTICAL_BORDER;
    }

    /** Stable candidate identity, including the practical mode's tolerance. */
    public String algorithmIdentity() {
        return this == PRACTICAL_BORDER
                ? name() + ":max-inter-dot-residual-px="
                        + Double.toString(maximumInterDotResidualPixels())
                : name();
    }
}
