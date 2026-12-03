package org.atlasalign.application.analysis.cci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.atlasalign.application.analysis.cci.CciGeometry.Midline;
import org.atlasalign.application.analysis.cci.CciGeometry.MirroredShape;
import org.atlasalign.application.analysis.cci.CciGeometry.Point;
import org.atlasalign.application.analysis.cci.CciGeometry.Polygon;
import org.atlasalign.application.analysis.cci.CciGeometry.Shape;
import org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentGeometry;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.CalibrationMetadata;
import org.junit.jupiter.api.Test;

class CciMeasurementsTest {

    private static final Bounds IMAGE = new Bounds(0, 0, 12, 12);
    private static final Midline MIDLINE = new Midline(point(5, 0),
            point(5, 11));

    @Test
    void measuresPairedDifferenceAndMissingWithinMirrorSeparately() {
        final Shape reference = Shape.include(rect("reference", 1, 1, 3, 3));
        final Shape observed = Shape.include(rect("observed", 7, 1, 8, 2));
        final Shape artifacts = new Shape(List.of(
                rect("injured-tear", 8.5, 1.5, 9.5, 2.5),
                rect("reference-aligned-fold", 7.5, 0.5, 8.5, 1.5)),
                List.of());
        final MirroredShape mirroredReference = mirror(reference,
                calibration(1000, 1000, "um"));
        final MirroredShape mirroredArtifacts = mirror(artifacts,
                calibration(1000, 1000, "um"));
        final CciMeasurements.CciSection section = section("animal-a",
                "section-1", 1,
                geometry(mirroredReference, observed, mirroredArtifacts,
                        Optional.of(Shape.include(rect("cavity", 8.5, 1.5,
                                9.5, 2.5)))),
                calibration(1000, 1000, "um"));
        final CciMeasurements.CompartmentResult result =
                CciMeasurements.measure(section, () -> false).get(0);

        assertEquals(9, result.referencePixelsBeforeExclusion());
        assertEquals(2, result.referenceExcludedPixels());
        assertEquals(7, result.referencePixels());
        assertEquals(4, result.observedPixelsBeforeExclusion());
        assertEquals(1, result.observedExcludedPixels());
        assertEquals(3, result.observedPixels());
        assertEquals(4, result.signedPairedDifferencePixels());
        assertEquals(4.0, result.signedPairedDifferenceMm2(), 1e-12);
        assertEquals(9, result.reviewedMirrorPixels());
        assertEquals(1, result.missingWithinMirrorExcludedPixels());
        assertEquals(4, result.missingWithinMirrorPixels());
        assertEquals(4.0, result.missingWithinMirrorAreaMm2(), 1e-12);
        assertEquals(1L, result.cavityPixelsBeforeExclusion());
        assertEquals(1L, result.cavityExcludedPixels());
        assertEquals(0L, result.cavityPixels());
        assertEquals(2.0, result.referenceExcludedAreaMm2(), 1e-12);
        assertEquals(1.0, result.observedExcludedAreaMm2(), 1e-12);
        assertEquals(1.0, result.missingWithinMirrorExcludedAreaMm2(),
                1e-12);
        assertFalse(result.warnings().isEmpty());
    }

    @Test
    void preservesNegativeDifferenceAndDoesNotClampOrConflateMissingArea() {
        final CalibrationMetadata calibration = calibration(1000, 1000,
                "um");
        final Shape reference = Shape.include(rect("reference", 1, 1, 3, 3));
        final Shape observed = Shape.include(rect("observed", 7, 0, 9, 3));
        final CompartmentGeometry geometry = geometry(
                mirror(reference, calibration), observed,
                mirror(Shape.empty(), calibration), Optional.empty());
        final CciMeasurements.CompartmentResult result =
                CciMeasurements.measure(section("animal-a", "s1", 1,
                        geometry, calibration), () -> false).get(0);

        assertEquals(-3, result.signedPairedDifferencePixels());
        assertEquals(-3.0, result.signedPairedDifferenceMm2(), 1e-12);
        assertEquals(0, result.missingWithinMirrorPixels());
        assertEquals(0.0, result.missingWithinMirrorAreaMm2(), 0.0);
    }

    @Test
    void retainsHolesAndKeepsArtifactExclusionsDistinctFromCavityGeometry() {
        final Shape observed = new Shape(
                List.of(rect("tissue", 1, 1, 5, 5)),
                List.of(rect("tissue-hole", 2, 2, 3, 3)));
        final Shape empty = Shape.empty();
        final CompartmentGeometry geometry = geometry(
                mirror(Shape.include(rect("reference", 1, 1, 5, 5)),
                        calibration(1000, 1000, "um")),
                observed, mirror(empty, calibration(1000, 1000, "um")),
                Optional.of(Shape.include(rect("cavity", 2, 2, 3, 3))));
        final CciMeasurements.CompartmentResult result =
                CciMeasurements.measure(section("animal-a", "s1", 1,
                        geometry, calibration(1000, 1000, "um")),
                        () -> false).get(0);

        assertEquals(25, result.referencePixelsBeforeExclusion());
        assertEquals(21, result.observedPixelsBeforeExclusion());
        assertEquals(4L, result.cavityPixels());
        assertNotEquals(result.cavityPixels(),
                result.missingWithinMirrorPixels());
    }

    @Test
    void mirrorsArbitraryLinesWithCalibratedAnisotropicXYAndRetainsEdits() {
        final Shape original = Shape.include(new Polygon("poly", List.of(
                point(2, 0), point(4, 1), point(3, 3))));
        final Midline line = new Midline(point(0, 0), point(10, 10));
        final CalibrationMetadata anisotropic = calibration(2, 1, "um");
        final MirroredShape mirrored = CciGeometry.mirror(original, line,
                anisotropic);
        final Shape roundTrip = CciGeometry.reflect(
                mirrored.generatedMirror(), line, 2, 1);

        assertEquals(CciGeometry.MirrorMode.CALIBRATED_XY, mirrored.mode());
        assertEquals("", mirrored.warning());
        for (int index = 0; index < original.additions().get(0).vertices()
                .size(); index++) {
            final Point before = original.additions().get(0).vertices()
                    .get(index);
            final Point after = roundTrip.additions().get(0).vertices()
                    .get(index);
            assertEquals(before.x(), after.x(), 1e-12);
            assertEquals(before.y(), after.y(), 1e-12);
        }
        final Shape edited = Shape.include(rect( "edited", 1, 1, 2, 2));
        final MirroredShape refined = mirrored.withReviewedGeometry(edited);
        assertEquals(mirrored.generatedMirror(), refined.generatedMirror());
        assertEquals(edited, refined.reviewedGeometry());
        assertEquals(original, refined.sourceGeometry());
    }

    @Test
    void pixelSpaceFallbackIsExplicitAndCalibrationDoesNotChangeRawCounts() {
        final CalibrationMetadata unitless = calibration(1, 1, "pixels");
        final Shape reference = Shape.include(rect("reference", 1, 1, 3, 3));
        final Shape observed = Shape.include(rect("observed", 7, 1, 8, 2));
        final CciMeasurements.CciSection section = section("animal-a", "s1",
                1, geometry(mirror(reference, unitless), observed,
                        mirror(Shape.empty(), unitless), Optional.empty()),
                unitless);

        final CciMeasurements.CompartmentResult result =
                CciMeasurements.measure(section, () -> false).get(0);

        assertEquals(CciGeometry.MirrorMode.PIXEL_SPACE_FALLBACK,
                section.compartments().get(
                        CciMeasurements.Compartment.HEMISPHERE)
                        .referenceMirror().mode());
        assertEquals(9, result.referencePixelsBeforeExclusion());
        assertEquals(4, result.observedPixelsBeforeExclusion());
        assertEquals(5, result.signedPairedDifferencePixels());
        assertNull(result.referenceAreaMm2());
        assertNull(result.signedPairedDifferenceMm2());
        assertFalse(result.warnings().isEmpty());
        assertEquals(reference.additions().get(0).vertices().size(), 4);
    }

    @Test
    void nmUmAndMmCalibrationConvertAreaWithoutChangingGeometry() {
        assertEquals(1e-6, physicalArea(calibration(1000, 1000, "nm")),
                1e-18);
        assertEquals(1.0, physicalArea(calibration(1000, 1000, "um")),
                1e-12);
        assertEquals(6.0, physicalArea(calibration(2, 3, "mm")), 1e-12);
    }

    @Test
    void sourceRecordsAreDefensiveAndCancellationIsCheckedDuringRasterScan() {
        final java.util.ArrayList<Point> points = new java.util.ArrayList<>(
                List.of(point(0, 0), point(11, 0), point(11, 11),
                        point(0, 11)));
        final Polygon polygon = new Polygon("p", points);
        points.clear();
        assertEquals(4, polygon.vertices().size());

        final Shape shape = Shape.include(polygon);
        final AtomicInteger calls = new AtomicInteger();
        assertThrows(CancellationException.class,
                () -> CciGeometry.countPixels(shape, IMAGE,
                        () -> calls.incrementAndGet() > 1));
        assertEquals(4, shape.additions().get(0).vertices().size());
    }

    @Test
    void rejectsDuplicatePolygonIdsAndZeroLengthMidlines() {
        final Polygon sameId = rect("same", 0, 0, 1, 1);
        assertThrows(IllegalArgumentException.class,
                () -> new Shape(List.of(sameId), List.of(sameId)));
        assertThrows(IllegalArgumentException.class,
                () -> new Midline(point(1, 1), point(1, 1)));
    }

    private static CciMeasurements.CciSection section(String animalId,
            String sectionId, int order, CompartmentGeometry geometry,
            CalibrationMetadata calibration) {
        return new CciMeasurements.CciSection(animalId, sectionId, order,
                CciMeasurements.Side.RIGHT, (double) order * 60, 1.5, 30.0,
                IMAGE.width(), IMAGE.height(), calibration,
                Map.of(CciMeasurements.Compartment.HEMISPHERE, geometry));
    }

    private static CompartmentGeometry geometry(MirroredShape reference,
            Shape observed, MirroredShape artifact, Optional<Shape> cavity) {
        return new CompartmentGeometry(reference, observed, artifact, cavity);
    }

    private static MirroredShape mirror(Shape source,
            CalibrationMetadata calibration) {
        return CciGeometry.mirror(source, MIDLINE, calibration);
    }

    private static double physicalArea(CalibrationMetadata calibration) {
        final Shape reference = Shape.include(rect("reference", 1, 1, 1, 1));
        final CciMeasurements.CciSection section = section("animal-a", "s1",
                1, geometry(mirror(reference, calibration), Shape.empty(),
                        mirror(Shape.empty(), calibration), Optional.empty()),
                calibration);
        return CciMeasurements.measure(section, () -> false).get(0)
                .referenceAreaMm2();
    }

    private static CalibrationMetadata calibration(double width,
            double height, String unit) {
        return new CalibrationMetadata(width, height, 1, Double.NaN, unit,
                "");
    }

    private static Polygon rect(String id, double minX, double minY,
            double maxX, double maxY) {
        return new Polygon(id, List.of(point(minX, minY), point(maxX, minY),
                point(maxX, maxY), point(minX, maxY)));
    }

    private static Point point(double x, double y) {
        return new Point(x, y);
    }
}
