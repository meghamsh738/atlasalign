package org.atlasalign.plugin.source;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.Point2D;
import org.junit.jupiter.api.Test;

class SourceCoordinateMappingTest {

    @Test
    void nativeIdentityKeepsPixelCentresAndBoundsExact() {
        final SourceCoordinateMapping mapping = new SourceCoordinateMapping(
                17, 13, 17, 13, 0, 0, 0,
                1.0, 1.0, 0.0, 0.0,
                SourceCoordinateMapping.Basis.NATIVE_IDENTITY,
                "native image");

        assertEquals(new Point2D(4, 7), mapping.toNativePixel(
                new Point2D(4, 7)));
        assertEquals(new Bounds(3, 2, 8, 6), mapping.toNativeBounds(
                new Bounds(3, 2, 8, 6)));
        assertEquals(0, mapping.offsetX());
        assertEquals(0, mapping.offsetY());
    }

    @Test
    void powerOfTwoPyramidMapsCentresAndKeepsPixelEdgesAligned() {
        final double scale = 4.0;
        final SourceCoordinateMapping mapping = new SourceCoordinateMapping(
                5, 4, 17, 13, 0, 2, 0,
                scale, scale, (scale - 1) / 2, (scale - 1) / 2,
                SourceCoordinateMapping.Basis.SAME_SERIES_PYRAMID,
                "verified CellSens pyramid");

        assertEquals(new Point2D(1.5, 1.5), mapping.toNativePixel(
                new Point2D(0, 0)));
        assertEquals(new Bounds(4, 4, 12, 9), mapping.toNativeBounds(
                new Bounds(1, 1, 3, 3)));
    }

    @Test
    void paddedFarEdgeClipsToNativePixels() {
        final SourceCoordinateMapping mapping = new SourceCoordinateMapping(
                3, 2, 5, 3, 0, 1, 0,
                2.0, 2.0, 0.5, 0.5,
                SourceCoordinateMapping.Basis.SAME_SERIES_PYRAMID,
                "verified CellSens pyramid");

        assertEquals(new Bounds(4, 2, 1, 1), mapping.toNativeBounds(
                new Bounds(2, 1, 1, 1)));
        assertEquals(new Bounds(0, 0, 5, 3), mapping.toNativeBounds(
                new Bounds(0, 0, 3, 2)));
    }

    @Test
    void sectionLocalBoundsUseTheReviewedParentOffset() {
        final SourceCoordinateMapping mapping = new SourceCoordinateMapping(
                12, 10, 24, 20, 0, 1, 0,
                2.0, 2.0, 0.5, 0.5,
                SourceCoordinateMapping.Basis.SAME_SERIES_PYRAMID,
                "verified CellSens pyramid");

        assertEquals(new Bounds(8, 6, 2, 4),
                mapping.toNativeSectionBounds(new Bounds(0, 0, 1, 2), 4, 3));
        assertEquals(new Point2D(10.5, 8.5),
                mapping.toNativeSectionPixel(new Point2D(1, 1), 4, 3));
    }

    @Test
    void nativeIdentityRejectsAFalseTransform() {
        assertThrows(IllegalArgumentException.class, () ->
                new SourceCoordinateMapping(10, 10, 10, 10, 0, 0, 0,
                        2.0, 2.0, 0.5, 0.5,
                        SourceCoordinateMapping.Basis.NATIVE_IDENTITY,
                        "invalid"));
    }
}
