package org.atlasalign.application.analysis;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.BitSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre;
import org.atlasalign.application.analysis.RegionalMeasurements.Region;
import org.atlasalign.application.analysis.RegionalMeasurements.Result;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.CalibrationMetadata;
import org.junit.jupiter.api.Test;

class RegionalMeasurementsTest {

    @Test
    void countsExactMaskPixelsAndObjectCentresWithoutFillingHoles() {
        final Region region = region("r1", "DG", "left",
                bounds(5, 4, 3, 2), 7,
                bits(0, 1, 3, 5));
        final CalibrationMetadata calibration = calibration(
                500, 250, 1000, "um");
        final List<ObjectCentre> objects = List.of(
                centre("inside-a", 5, 4, 6),
                centre("inside-b", 6, 4, 6),
                centre("hole", 6, 5, 6),
                centre("inside-c", 7, 5, 6),
                centre("outside", 8, 4, 6),
                centre("other-slice", 5, 4, 5));

        final Result result = measure2d(region, calibration,
                Optional.of(objects)).get(0);

        assertEquals(4, result.sampleCount());
        assertEquals(3L, result.objectCount());
        assertEquals(0.5, result.areaMm2(), 1e-12);
        assertNull(result.volumeMm3());
        assertEquals(6.0, result.objectsPerMm2(), 1e-12);
        assertNull(result.objectsPerMm3());
        assertEquals("MEASURED", result.measurementStatus());
    }

    @Test
    void findsOverlapOnlyAtSharedSourcePixelsAndSlicesAcrossShiftedBounds() {
        final Region first = region("a", "A", "left",
                bounds(0, 0, 4, 2), 5,
                bits(1), bits(6));
        final Region second = region("b", "B", "right",
                bounds(1, 0, 3, 2), 6,
                bits(4), bits());
        final Region third = region("c", "C", "left",
                bounds(2, 1, 1, 1), 7,
                bits(0), bits());
        final List<ObjectCentre> objects = List.of(
                centre("slice-five", 1, 0, 4),
                centre("shared", 2, 1, 5),
                centre("slice-seven", 2, 1, 6));

        final List<Result> results = RegionalMeasurements.measure(
                List.of(first, second, third), true,
                calibration(1, 1, 2, "mm"), Optional.of(objects),
                () -> false);

        assertEquals(2, results.get(0).sampleCount());
        assertEquals(2L, results.get(0).objectCount());
        assertEquals(List.of("b"), results.get(0).overlappingRegionIds());
        assertEquals(1L, results.get(1).objectCount());
        assertEquals(List.of("a"), results.get(1).overlappingRegionIds());
        assertEquals(1L, results.get(2).objectCount());
        assertEquals(List.of(), results.get(2).overlappingRegionIds());
        assertNull(results.get(0).areaMm2());
        assertEquals(4.0, results.get(0).volumeMm3(), 1e-12);
        assertEquals(0.5, results.get(0).objectsPerMm3(), 1e-12);
    }

    @Test
    void treatsAProjectionAsOneSelectedTwoDimensionalSourceSlice() {
        final Region projection = region("projection", "Projection", "midline",
                bounds(10, 20, 3, 2), 11,
                bits(0, 1, 3, 5));
        final List<ObjectCentre> objects = List.of(
                centre("negative-half-rounds-in", 9.5, 19.5, 10.49),
                centre("positive-half-rounds-up", 10.5, 19.5, 10.49),
                centre("hole", 10.5, 20.5, 10.49),
                centre("inside-far-corner", 11.5, 20.5, 10.49),
                centre("wrong-rounded-z", 11.5, 20.5, 10.5));

        final Result result = measure2d(projection, null,
                Optional.of(objects)).get(0);

        assertEquals(3L, result.objectCount());
        assertEquals("MEASURED", result.measurementStatus());
    }

    @Test
    void convertsRecognizedSpatialUnitsAndLeavesUnknownCalibrationUnavailable() {
        assertEquals(1.0, areaFor(calibration(
                1_000_000, 1_000_000, 1, "nm")), 1e-12);
        assertEquals(1.0, areaFor(calibration(
                1000, 1000, 1, "um")), 1e-12);
        assertEquals(6.0, areaFor(calibration(
                2, 3, 1, "mm")), 1e-12);
        assertNull(areaFor(calibration(2, 3, 1, "")));
        assertNull(areaFor(calibration(2, 3, 1, "pixels")));
        assertNull(areaFor(calibration(2, 3, 1, "parsec")));
        assertNull(areaFor(calibration(0, 3, 1, "mm")));
    }

    @Test
    void distinguishesUnmeasuredObjectsFromMeasuredZeroAndEmptyMasks() {
        final Region occupied = region("occupied", "Occupied", "left",
                bounds(0, 0, 1, 1), 1, bits(0));
        final Region empty = region("empty", "Empty", "right",
                bounds(0, 0, 2, 1), 1, bits());
        final CalibrationMetadata calibration = calibration(2, 3, 4, "mm");

        final Result unmeasured = measure2d(occupied, calibration,
                Optional.empty()).get(0);
        assertNull(unmeasured.objectCount());
        assertNull(unmeasured.objectsPerMm2());
        assertEquals(6.0, unmeasured.areaMm2(), 1e-12);
        assertEquals("OBJECTS_NOT_MEASURED", unmeasured.measurementStatus());

        final Result measuredZero = measure2d(occupied, calibration,
                Optional.of(List.of())).get(0);
        assertEquals(0L, measuredZero.objectCount());
        assertEquals(0.0, measuredZero.objectsPerMm2(), 0.0);
        assertEquals("MEASURED", measuredZero.measurementStatus());

        final Result emptyMeasured = measure2d(empty, calibration,
                Optional.of(List.of())).get(0);
        assertEquals(0, emptyMeasured.sampleCount());
        assertEquals(0L, emptyMeasured.objectCount());
        assertEquals(0.0, emptyMeasured.areaMm2(), 0.0);
        assertNull(emptyMeasured.objectsPerMm2());
        assertEquals("EMPTY_MASK", emptyMeasured.measurementStatus());

        final Result emptyUnmeasured = measure2d(empty, calibration,
                Optional.empty()).get(0);
        assertNull(emptyUnmeasured.objectCount());
        assertNull(emptyUnmeasured.objectsPerMm2());
        assertEquals("OBJECTS_NOT_MEASURED",
                emptyUnmeasured.measurementStatus());
    }

    @Test
    void rejectsDuplicateRegionAndObjectIdsAndInvalidMaskShape() {
        final Region region = region("same", "One", "left",
                bounds(0, 0, 1, 1), 1, bits(0));
        final Region duplicateRegion = region("same", "Two", "right",
                bounds(2, 0, 1, 1), 1, bits(0));
        assertThrows(IllegalArgumentException.class,
                () -> measure2d(List.of(region, duplicateRegion),
                        Optional.empty()));

        final List<ObjectCentre> duplicateObjects = List.of(
                centre("same-object", 0, 0, 0),
                centre("same-object", 0, 0, 0));
        assertThrows(IllegalArgumentException.class,
                () -> measure2d(region, null,
                        Optional.of(duplicateObjects)));

        assertThrows(IllegalArgumentException.class,
                () -> new Region("bad", "Bad", "left",
                        bounds(0, 0, 1, 1), 1, List.of(bits(1))));
        assertThrows(IllegalArgumentException.class,
                () -> measure2d(region("two-planes", "2D", "left",
                        bounds(0, 0, 1, 1), 1, bits(0), bits(0)),
                        Optional.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> RegionalMeasurements.measure(List.of(
                        region("one-plane", "3D", "left",
                                bounds(0, 0, 1, 1), 1, bits(0))), true,
                        null, Optional.empty(), () -> false));
        assertThrows(IllegalArgumentException.class,
                () -> new ObjectCentre("bad", Double.NaN, 0, 0));
    }

    @Test
    void regionClonesInputMasksAndMasksReturnedByItsAccessor() {
        final BitSet source = bits(0);
        final Region region = new Region("r", "R", "left",
                bounds(0, 0, 2, 1), 1, List.of(source));
        source.set(1);
        region.masks().get(0).clear(0);

        final Result result = measure2d(region, null, Optional.empty()).get(0);
        assertEquals(1, result.sampleCount());
    }

    @Test
    void checksCancellationBeforeAndDuringMeasurement() {
        final Region region = region("r", "R", "left",
                bounds(0, 0, 1, 1), 1, bits(0));
        assertThrows(CancellationException.class,
                () -> RegionalMeasurements.measure(List.of(region), false,
                        null, Optional.empty(), () -> true));

        final AtomicInteger calls = new AtomicInteger();
        assertThrows(CancellationException.class,
                () -> RegionalMeasurements.measure(List.of(region), false,
                        null, Optional.empty(),
                        () -> calls.incrementAndGet() >= 2));
    }

    @Test
    void volumeUsesSourceVoxelCountAndAllThreeCalibratedAxes() {
        final Region region = region("stack", "Stack", "left",
                bounds(0, 0, 1, 1), 3, bits(0), bits(0));
        final Result result = RegionalMeasurements.measure(List.of(region), true,
                calibration(1000, 2000, 3000, "um"), Optional.of(List.of()),
                () -> false).get(0);

        assertEquals(2, result.sampleCount());
        assertEquals(12.0, result.volumeMm3(), 1e-12);
        assertEquals(0.0, result.objectsPerMm3(), 0.0);
        assertNull(result.areaMm2());
    }

    private static Region region(String id, String name, String side,
            Bounds bounds, int firstSlice, BitSet... masks) {
        return new Region(id, name, side, bounds, firstSlice, List.of(masks));
    }

    private static Bounds bounds(int x, int y, int width, int height) {
        return new Bounds(x, y, width, height);
    }

    private static BitSet bits(int... indices) {
        final BitSet result = new BitSet();
        for (int index : indices) {
            result.set(index);
        }
        return result;
    }

    private static ObjectCentre centre(String id, double x, double y,
            double z) {
        return new ObjectCentre(id, x, y, z);
    }

    private static CalibrationMetadata calibration(double width,
            double height, double depth, String unit) {
        return new CalibrationMetadata(width, height, depth, Double.NaN,
                unit, "");
    }

    private static List<Result> measure2d(Region region,
            CalibrationMetadata calibration,
            Optional<List<ObjectCentre>> objects) {
        return RegionalMeasurements.measure(List.of(region), false,
                calibration, objects, () -> false);
    }

    private static List<Result> measure2d(Region region,
            Optional<List<ObjectCentre>> objects) {
        return measure2d(region, null, objects);
    }

    private static List<Result> measure2d(List<Region> regions,
            Optional<List<ObjectCentre>> objects) {
        return RegionalMeasurements.measure(regions, false, null, objects,
                () -> false);
    }

    private static Double areaFor(CalibrationMetadata calibration) {
        return measure2d(region("r", "R", "left",
                bounds(0, 0, 1, 1), 1, bits(0)), calibration,
                Optional.empty()).get(0).areaMm2();
    }
}
