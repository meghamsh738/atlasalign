package org.atlasalign.application.manual;

/** Closest orientation-preserving stretch pair for a triangle recovery step. */
final class ConstrainedSingularValues {
    private ConstrainedSingularValues() {}

    record Pair(double major, double minor) {}

    /**
     * Minimize squared Frobenius distance in the measured SVD frame. The minor
     * value is signed so a reflected triangle is projected to positive area.
     * For a fixed major value, the optimal minor is its measured value clamped
     * to the feasible interval. The resulting one-dimensional convex objective
     * has a monotone derivative, including at changes in the active bound.
     */
    static Pair nearest(
            double major,
            double signedMinor,
            double determinantFloor,
            double minimum,
            double maximum,
            double anisotropy) {
        double low = Math.max(minimum, Math.sqrt(determinantFloor));
        double high = maximum;
        for (int iteration = 0; iteration < 48; iteration++) {
            final double s = (low + high) / 2;
            double lower = minimum;
            double slope = 0;
            if (determinantFloor / s > lower) {
                lower = determinantFloor / s;
                slope = -determinantFloor / (s * s);
            }
            if (s / anisotropy > lower) {
                lower = s / anisotropy;
                slope = 1 / anisotropy;
            }
            double t = signedMinor;
            double derivativeOfMinor = 0;
            if (t < lower) {
                t = lower;
                derivativeOfMinor = slope;
            }
            if (t > s) {
                t = s;
                derivativeOfMinor = 1;
            }
            final double derivative = s - major + (t - signedMinor) * derivativeOfMinor;
            if (derivative < 0) low = s;
            else high = s;
        }
        final double s = (low + high) / 2;
        return new Pair(
                s,
                Math.max(
                        Math.max(minimum, Math.max(determinantFloor / s, s / anisotropy)),
                        Math.min(s, signedMinor)));
    }
}
