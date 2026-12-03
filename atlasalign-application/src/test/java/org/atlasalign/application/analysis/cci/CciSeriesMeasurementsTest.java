package org.atlasalign.application.analysis.cci;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.atlasalign.application.analysis.cci.CciGeometry.Midline;
import org.atlasalign.application.analysis.cci.CciGeometry.Point;
import org.atlasalign.application.analysis.cci.CciGeometry.Polygon;
import org.atlasalign.application.analysis.cci.CciGeometry.Shape;
import org.atlasalign.application.analysis.cci.CciMeasurements.Compartment;
import org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentGeometry;
import org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentResult;
import org.atlasalign.application.analysis.cci.CciMeasurements.CciSection;
import org.atlasalign.application.analysis.cci.CciMeasurements.Side;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.EndpointConvention;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SamplingPlan;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SectionInput;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.SectionState;
import org.atlasalign.application.analysis.cci.CciSeriesMeasurements.Status;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.CalibrationMetadata;
import org.junit.jupiter.api.Test;

class CciSeriesMeasurementsTest {

    private static final Midline MIDLINE = new Midline(point(5, 0),
            point(5, 11));
    private static final CalibrationMetadata CALIBRATION =
            new CalibrationMetadata(1000, 1000, 2, Double.NaN, "um", "");

    @Test
    void equalIntervalVolumesUseFullIntervalForEachKnownSample() {
        for (double interval : new double[] {30, 50, 60}) {
            final List<SectionInput> sections = List.of(
                    measured("s1", 1, 0.0, 1, 0),
                    measured("s2", 2, interval, 2, 0));
            final var summary = CciSeriesMeasurements.summarize(sections,
                    Compartment.HEMISPHERE,
                    SamplingPlan.equalInterval(interval, true));

            assertEquals(Status.COMPLETE_VOLUME, summary.status());
            assertEquals(3.0 * interval / 1_000.0,
                    summary.referenceVolumeMm3(), 1e-12);
            assertEquals(0.0, summary.observedSparedVolumeMm3(), 0.0);
            assertEquals(3.0 * interval / 1_000.0,
                    summary.signedPairedDifferenceVolumeMm3(), 1e-12);
            assertEquals(EndpointConvention.ALL_SAMPLED_SECTIONS_WEIGHTED_BY_FULL_INTERVAL,
                    summary.endpointConvention());
        }
    }

    @Test
    void singleSectionProducesAreaOnlyAndNeverVolume() {
        final var summary = CciSeriesMeasurements.summarize(
                List.of(measured("s1", 1, 0.0, 1, 0)),
                Compartment.HEMISPHERE,
                SamplingPlan.equalInterval(60, true));

        assertEquals(Status.AREA_ONLY, summary.status());
        assertEquals(1.0, summary.singleSectionReferenceAreaMm2(), 1e-12);
        assertEquals(1.0, summary.singleSectionSignedDifferenceMm2(), 1e-12);
        assertNull(summary.referenceVolumeMm3());
        assertNull(summary.signedPairedDifferenceVolumeMm3());
    }

    @Test
    void variablePositionsIntegrateOnlyAdjacentRecordedSamples() {
        final List<SectionInput> sections = List.of(
                measured("s1", 1, 0.0, 1, 0),
                measured("s2", 2, 50.0, 2, 0),
                measured("s3", 3, 150.0, 3, 0));
        final var summary = CciSeriesMeasurements.summarize(sections,
                Compartment.HEMISPHERE,
                SamplingPlan.variablePositions(true));

        assertEquals(Status.COMPLETE_VOLUME, summary.status());
        assertEquals(0.325, summary.referenceVolumeMm3(), 1e-12);
        assertEquals(0.325, summary.missingWithinMirrorVolumeMm3(), 1e-12);
        assertEquals(2, summary.integratedAdjacentPairCount());
    }

    @Test
    void missingPositionCannotTurnPartialIntegrationIntoCompleteVolume() {
        final var summary = CciSeriesMeasurements.summarize(List.of(
                measured("s1", 1, 0.0, 1, 0), measured("s2", 2, 60.0, 2, 0),
                measured("s3", 3, null, 3, 0)), Compartment.HEMISPHERE, SamplingPlan.variablePositions(true));
        assertEquals(Status.PARTIAL_COVERAGE, summary.status());
        assertNull(summary.referenceVolumeMm3());
        assertEquals(0.09, summary.observedSegmentReferenceVolumeMm3(), 1e-12);
        org.junit.jupiter.api.Assertions.assertTrue(summary.warnings().stream().anyMatch(w -> w.contains("position is missing")));
    }

    @Test
    void explicitMissingSectionsBreakIntegrationWithoutZeroOrInterpolation() {
        final List<SectionInput> sections = List.of(
                measured("s1", 1, 0.0, 1, 0),
                measured("s2", 2, 60.0, 2, 0),
                SectionInput.missing("animal", "s3", 3, Side.RIGHT, 90.0),
                measured("s4", 4, 120.0, 3, 0),
                measured("s5", 5, 180.0, 4, 0));
        final var summary = CciSeriesMeasurements.summarize(sections,
                Compartment.HEMISPHERE,
                SamplingPlan.variablePositions(false));

        assertEquals(Status.PARTIAL_COVERAGE, summary.status());
        assertEquals(1, summary.missingSectionCount());
        assertEquals(2, summary.integratedAdjacentPairCount());
        assertNull(summary.referenceVolumeMm3());
        assertEquals(0.30, summary.observedSegmentReferenceVolumeMm3(),
                1e-12);
        assertEquals(0.30,
                summary.observedSegmentMissingWithinMirrorVolumeMm3(),
                1e-12);
        assertEquals(0.30, summary.observedSegmentSignedDifferenceVolumeMm3(),
                1e-12);
    }

    @Test
    void negativePairedDifferencesRemainNegativeInSerialSummary() {
        final List<SectionInput> sections = List.of(
                measured("s1", 1, 0.0, 1, 4),
                measured("s2", 2, 60.0, 1, 4));
        final var summary = CciSeriesMeasurements.summarize(sections,
                Compartment.HEMISPHERE,
                SamplingPlan.equalInterval(60, true));

        assertEquals(-0.36, summary.signedPairedDifferenceVolumeMm3(),
                1e-12);
        assertEquals(0.0, summary.missingWithinMirrorVolumeMm3(), 0.0);
    }

    @Test
    void keepsHemisphereAndCortexIndependentAndDoesNotUseZOrCutThicknessAsSpacing() {
        final CciSection section = section("s1", 1, 0.0,
                Map.of(Compartment.HEMISPHERE,
                                compartment(1, 0),
                        Compartment.CORTEX, compartment(2, 0)));
        final List<CompartmentResult> result = CciMeasurements.measure(section,
                () -> false);
        final SectionInput input = SectionInput.measured(section, result);

        final var hemisphere = CciSeriesMeasurements.summarize(List.of(input),
                Compartment.HEMISPHERE,
                SamplingPlan.equalInterval(30, true));
        final var cortex = CciSeriesMeasurements.summarize(List.of(input),
                Compartment.CORTEX,
                SamplingPlan.equalInterval(30, true));

        assertEquals(1.0, hemisphere.singleSectionReferenceAreaMm2(), 1e-12);
        assertEquals(2.0, cortex.singleSectionReferenceAreaMm2(), 1e-12);
        assertNull(hemisphere.referenceVolumeMm3());
        assertEquals(1.5, section.opticalZStepMicrons(), 0.0);
        assertEquals(30.0, section.cutSectionThicknessMicrons(), 0.0);
        assertEquals(0.0, section.sampledSectionPositionMicrons(), 0.0);
    }

    @Test
    void rejectsDuplicateIDsPositionsAndMixedAnimalsOrSides() {
        final SectionInput first = measured("s1", 1, 0.0, 1, 0);
        assertThrows(IllegalArgumentException.class,
                () -> CciSeriesMeasurements.summarize(
                        List.of(first, measured("s1", 2, 60.0, 1, 0)),
                        Compartment.HEMISPHERE,
                        SamplingPlan.variablePositions(true)));
        assertThrows(IllegalArgumentException.class,
                () -> CciSeriesMeasurements.summarize(
                        List.of(first, measured("s2", 2, 0.0, 1, 0)),
                        Compartment.HEMISPHERE,
                        SamplingPlan.variablePositions(true)));
        assertThrows(IllegalArgumentException.class,
                () -> CciSeriesMeasurements.summarize(List.of(first,
                        new SectionInput("animal-b", "s2", 2, Side.RIGHT,
                                60.0, SectionState.MEASURED,
                                measuredFor("animal-b", "s2", 2, 60.0,
                                        1, 0).measurements())),
                        Compartment.HEMISPHERE,
                        SamplingPlan.variablePositions(true)));
        assertThrows(IllegalArgumentException.class,
                () -> CciSeriesMeasurements.summarize(List.of(first,
                        SectionInput.measured(section("s2", 2, 60.0,
                                Map.of(Compartment.CORTEX,
                                        compartment(1, 0))),
                                CciMeasurements.measure(section("s2", 2,
                                        60.0, Map.of(Compartment.CORTEX,
                                                compartment(1, 0))),
                                        () -> false))),
                        Compartment.HEMISPHERE,
                        SamplingPlan.variablePositions(true)));
    }

    @Test
    void failedAndUnrepresentedSectionsRemainIncomplete() {
        final List<SectionInput> sections = List.of(
                measured("s1", 1, 0.0, 1, 0),
                SectionInput.failed("animal", "s2", 2, Side.RIGHT, 60.0),
                measured("s3", 3, 120.0, 1, 0),
                measured("s5", 5, 240.0, 1, 0));
        final var summary = CciSeriesMeasurements.summarize(sections,
                Compartment.HEMISPHERE,
                SamplingPlan.variablePositions(false));

        assertEquals(Status.PARTIAL_COVERAGE, summary.status());
        assertEquals(1, summary.failedSectionCount());
        assertEquals(1, summary.unrepresentedOrderGapCount());
        assertEquals(0, summary.integratedAdjacentPairCount());
        assertNull(summary.referenceVolumeMm3());
        assertNull(summary.observedSegmentReferenceVolumeMm3());
    }

    private static SectionInput measured(String sectionId, int order,
            Double position, int referencePixels, int observedPixels) {
        return measuredFor("animal", sectionId, order, position,
                referencePixels, observedPixels);
    }

    private static SectionInput measuredFor(String animalId,
            String sectionId, int order, Double position, int referencePixels,
            int observedPixels) {
        final CciSection section = new CciSection(animalId, sectionId, order,
                Side.RIGHT, position, 1.5, 30.0, 12, 12, CALIBRATION,
                Map.of(Compartment.HEMISPHERE,
                        compartment(referencePixels, observedPixels)));
        return SectionInput.measured(section,
                CciMeasurements.measure(section, () -> false));
    }

    private static CciSection section(String sectionId, int order,
            Double position, Map<Compartment, CompartmentGeometry> geometries) {
        return new CciSection("animal", sectionId, order, Side.RIGHT,
                position, 1.5, 30.0, 12, 12, CALIBRATION, geometries);
    }

    private static CompartmentGeometry compartment(int referencePixels,
            int observedPixels) {
        final Shape reference = Shape.include(rect("ref", 1, 1,
                referencePixels, 1));
        final Shape observed = observedPixels == 0 ? Shape.empty()
                : Shape.include(rect("obs", 7, 1,
                        6 + observedPixels, 1));
        final Shape artifacts = Shape.empty();
        return new CompartmentGeometry(
                CciGeometry.mirror(reference, MIDLINE, CALIBRATION), observed,
                CciGeometry.mirror(artifacts, MIDLINE, CALIBRATION),
                Optional.empty());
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
