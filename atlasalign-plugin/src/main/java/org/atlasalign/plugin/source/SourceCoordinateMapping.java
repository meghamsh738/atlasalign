package org.atlasalign.plugin.source;

import java.util.Locale;
import java.util.Objects;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.Point2D;

/**
 * Verified map from the pixels Fiji reviewed to pixels in the native source
 * series. Pixel coordinates refer to pixel centres; the review and native
 * image edges stay aligned across a Bio-Formats resolution pyramid.
 */
public final class SourceCoordinateMapping {

    public enum Basis {
        /** The reviewed image was verified against native resolution 0. */
        NATIVE_IDENTITY,
        /** The reviewed image was verified as another resolution of the same series. */
        SAME_SERIES_PYRAMID
    }

    private final int reviewedWidth;
    private final int reviewedHeight;
    private final int nativeWidth;
    private final int nativeHeight;
    private final int seriesIndex;
    private final int reviewedResolutionIndex;
    private final int nativeResolutionIndex;
    private final double scaleX;
    private final double scaleY;
    private final double offsetX;
    private final double offsetY;
    private final Basis basis;
    private final String evidence;

    SourceCoordinateMapping(
            final int reviewedWidth,
            final int reviewedHeight,
            final int nativeWidth,
            final int nativeHeight,
            final int seriesIndex,
            final int reviewedResolutionIndex,
            final int nativeResolutionIndex,
            final double scaleX,
            final double scaleY,
            final double offsetX,
            final double offsetY,
            final Basis basis,
            final String evidence) {
        if (reviewedWidth <= 0 || reviewedHeight <= 0
                || nativeWidth <= 0 || nativeHeight <= 0
                || seriesIndex < 0 || reviewedResolutionIndex < 0
                || nativeResolutionIndex < 0) {
            throw new IllegalArgumentException(
                    "Source mapping dimensions and Bio-Formats indices must be positive");
        }
        this.reviewedWidth = reviewedWidth;
        this.reviewedHeight = reviewedHeight;
        this.nativeWidth = nativeWidth;
        this.nativeHeight = nativeHeight;
        this.seriesIndex = seriesIndex;
        this.reviewedResolutionIndex = reviewedResolutionIndex;
        this.nativeResolutionIndex = nativeResolutionIndex;
        this.basis = Objects.requireNonNull(basis, "basis");
        this.evidence = requireText(evidence, "evidence");
        if (!Double.isFinite(scaleX) || scaleX < 1.0
                || !Double.isFinite(scaleY) || scaleY < 1.0
                || !Double.isFinite(offsetX) || !Double.isFinite(offsetY)) {
            throw new IllegalArgumentException(
                    "Verified source scales and offsets must be finite and positive");
        }
        this.scaleX = scaleX;
        this.scaleY = scaleY;
        this.offsetX = offsetX;
        this.offsetY = offsetY;

        if (basis == Basis.NATIVE_IDENTITY) {
            if (reviewedResolutionIndex != nativeResolutionIndex
                    || reviewedWidth != nativeWidth
                    || reviewedHeight != nativeHeight
                    || scaleX != 1.0 || scaleY != 1.0
                    || offsetX != 0.0 || offsetY != 0.0) {
                throw new IllegalArgumentException(
                        "Native identity mapping requires identical dimensions and resolution");
            }
        } else {
            if (reviewedResolutionIndex == nativeResolutionIndex) {
                throw new IllegalArgumentException(
                        "Pyramid mapping must use distinct reviewed and native resolutions");
            }
        }
    }

    public int reviewedWidth() { return reviewedWidth; }
    public int reviewedHeight() { return reviewedHeight; }
    public int nativeWidth() { return nativeWidth; }
    public int nativeHeight() { return nativeHeight; }
    public int seriesIndex() { return seriesIndex; }
    public int reviewedResolutionIndex() { return reviewedResolutionIndex; }
    public int nativeResolutionIndex() { return nativeResolutionIndex; }
    public double scaleX() { return scaleX; }
    public double scaleY() { return scaleY; }
    public double offsetX() { return offsetX; }
    public double offsetY() { return offsetY; }
    public Basis basis() { return basis; }
    public String evidence() { return evidence; }

    public boolean isIdentity() {
        return scaleX == 1.0 && scaleY == 1.0
                && offsetX == 0.0 && offsetY == 0.0;
    }

    /** Stable identity suitable for recording alongside a result. */
    public String identity() {
        return String.format(Locale.ROOT,
                "native-pixel-centre-v1;series=%d;review-resolution=%d;native-resolution=%d;"
                        + "review=%dx%d;native=%dx%d;scale=%.17g,%.17g;offset=%.17g,%.17g;basis=%s",
                seriesIndex, reviewedResolutionIndex, nativeResolutionIndex,
                reviewedWidth, reviewedHeight, nativeWidth, nativeHeight,
                scaleX, scaleY, offsetX, offsetY, basis.name());
    }

    /** Maps one whole-parent Fiji source pixel centre to the native source. */
    public Point2D toNativePixel(final Point2D reviewedParentPixel) {
        final Point2D point = Objects.requireNonNull(
                reviewedParentPixel, "reviewedParentPixel");
        return new Point2D(scaleX * point.x() + offsetX,
                scaleY * point.y() + offsetY);
    }

    /** Maps a source-space crop bound to native pixels, expanding to cover its pixel area. */
    public Bounds toNativeBounds(final Bounds reviewedParentBounds) {
        final Bounds checked = requireReviewedBounds(reviewedParentBounds,
                "reviewed parent crop");
        final double minimumEdgeX = mapX(checked.minimumX() - 0.5);
        final double maximumEdgeX = mapX(checked.maximumXExclusive() - 0.5);
        final double minimumEdgeY = mapY(checked.minimumY() - 0.5);
        final double maximumEdgeY = mapY(checked.maximumYExclusive() - 0.5);
        int minimumX = floorNearInteger(minimumEdgeX + 0.5);
        int maximumXExclusive = ceilNearInteger(maximumEdgeX + 0.5);
        int minimumY = floorNearInteger(minimumEdgeY + 0.5);
        int maximumYExclusive = ceilNearInteger(maximumEdgeY + 0.5);
        minimumX = clamp(minimumX, 0, nativeWidth);
        maximumXExclusive = clamp(maximumXExclusive, 0, nativeWidth);
        minimumY = clamp(minimumY, 0, nativeHeight);
        maximumYExclusive = clamp(maximumYExclusive, 0, nativeHeight);
        if (maximumXExclusive <= minimumX || maximumYExclusive <= minimumY) {
            throw new IllegalArgumentException(
                    "Mapped source crop contains no native pixels");
        }
        return new Bounds(minimumX, minimumY,
                maximumXExclusive - minimumX,
                maximumYExclusive - minimumY);
    }

    /**
     * Maps bounds expressed in a section crop back to native whole-parent
     * coordinates using the section's original parent-image offset.
     */
    public Bounds toNativeSectionBounds(
            final Bounds sectionLocalBounds,
            final int sectionMinimumX,
            final int sectionMinimumY) {
        if (sectionMinimumX < 0 || sectionMinimumY < 0) {
            throw new IllegalArgumentException(
                    "Section source offsets must be non-negative");
        }
        final Bounds local = Objects.requireNonNull(
                sectionLocalBounds, "sectionLocalBounds");
        return toNativeBounds(new Bounds(
                Math.addExact(sectionMinimumX, local.minimumX()),
                Math.addExact(sectionMinimumY, local.minimumY()),
                local.width(), local.height()));
    }

    /** Maps a section-local pixel centre to a native whole-parent pixel centre. */
    public Point2D toNativeSectionPixel(
            final Point2D sectionLocalPixel,
            final int sectionMinimumX,
            final int sectionMinimumY) {
        if (sectionMinimumX < 0 || sectionMinimumY < 0) {
            throw new IllegalArgumentException(
                    "Section source offsets must be non-negative");
        }
        final Point2D local = Objects.requireNonNull(
                sectionLocalPixel, "sectionLocalPixel");
        return toNativePixel(new Point2D(
                local.x() + sectionMinimumX,
                local.y() + sectionMinimumY));
    }

    private Bounds requireReviewedBounds(final Bounds value, final String name) {
        final Bounds checked = Objects.requireNonNull(value, name);
        if (checked.maximumXExclusive() > reviewedWidth
                || checked.maximumYExclusive() > reviewedHeight) {
            throw new IllegalArgumentException(
                    "Source crop is outside the reviewed parent image");
        }
        return checked;
    }

    private double mapX(final double x) { return scaleX * x + offsetX; }
    private double mapY(final double y) { return scaleY * y + offsetY; }

    private static int floorNearInteger(final double value) {
        return (int) Math.floor(value + tolerance(value));
    }

    private static int ceilNearInteger(final double value) {
        return (int) Math.ceil(value - tolerance(value));
    }

    private static double tolerance(final double value) {
        return Math.max(1.0e-12, 4.0 * Math.ulp(value));
    }

    private static int clamp(final int value, final int minimum, final int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    private static String requireText(final String value, final String name) {
        final String checked = Objects.requireNonNull(value, name).trim();
        if (checked.isEmpty()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return checked;
    }
}
