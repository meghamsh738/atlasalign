package org.atlasalign.application.analysis.cci;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.atlasalign.application.analysis.cci.CciMeasurements.Compartment;
import org.atlasalign.application.analysis.cci.CciMeasurements.CompartmentResult;
import org.atlasalign.application.analysis.cci.CciMeasurements.Side;

/** Transparent animal-level integration of reviewed section CCI measurements. */
public final class CciSeriesMeasurements {

    private CciSeriesMeasurements() {
    }

    public enum SectionState {
        MEASURED,
        MISSING,
        FAILED
    }

    public enum Method {
        EQUAL_INTERVAL_SUM,
        VARIABLE_POSITION_TRAPEZOID
    }

    public enum EndpointConvention {
        /** Every sampled section contributes one full sampling interval. */
        ALL_SAMPLED_SECTIONS_WEIGHTED_BY_FULL_INTERVAL,
        /** Integrate only between adjacent recorded sample positions. */
        TRAPEZOID_BETWEEN_ADJACENT_SAMPLES
    }

    public enum Status {
        NO_MEASURED_SECTIONS,
        AREA_ONLY,
        COMPLETE_VOLUME,
        PARTIAL_COVERAGE
    }

    /** Sampling design; cut thickness and optical Z-step are not inputs here. */
    public record SamplingPlan(Method method, Double intervalMicrons,
            EndpointConvention endpointConvention, boolean completeCoverage) {
        public SamplingPlan {
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(endpointConvention, "endpointConvention");
            if (method == Method.EQUAL_INTERVAL_SUM) {
                if (intervalMicrons == null
                        || !Double.isFinite(intervalMicrons)
                        || intervalMicrons <= 0) {
                    throw new IllegalArgumentException(
                            "Equal-interval sampling requires a positive known interval");
                }
                if (endpointConvention
                        != EndpointConvention.ALL_SAMPLED_SECTIONS_WEIGHTED_BY_FULL_INTERVAL) {
                    throw new IllegalArgumentException(
                            "Equal-interval volumes require the all-sampled-sections endpoint convention");
                }
            } else {
                if (intervalMicrons != null) {
                    throw new IllegalArgumentException(
                            "Variable-position sampling does not use a fixed interval");
                }
                if (endpointConvention
                        != EndpointConvention.TRAPEZOID_BETWEEN_ADJACENT_SAMPLES) {
                    throw new IllegalArgumentException(
                            "Variable positions require adjacent-sample trapezoids");
                }
            }
        }

        public static SamplingPlan equalInterval(double intervalMicrons,
                boolean completeCoverage) {
            return new SamplingPlan(Method.EQUAL_INTERVAL_SUM,
                    intervalMicrons,
                    EndpointConvention.ALL_SAMPLED_SECTIONS_WEIGHTED_BY_FULL_INTERVAL,
                    completeCoverage);
        }

        public static SamplingPlan variablePositions(
                boolean completeCoverage) {
            return new SamplingPlan(Method.VARIABLE_POSITION_TRAPEZOID, null,
                    EndpointConvention.TRAPEZOID_BETWEEN_ADJACENT_SAMPLES,
                    completeCoverage);
        }
    }

    /** A measured, missing, or failed expected sample in one animal's series. */
    public record SectionInput(String animalId, String sectionId, int order,
            Side injuredSide, Double sectionPositionMicrons,
            SectionState state, List<CompartmentResult> measurements) {
        public SectionInput {
            requireText(animalId, "animalId");
            requireText(sectionId, "sectionId");
            if (order < 1) {
                throw new IllegalArgumentException(
                        "Section order must be positive");
            }
            Objects.requireNonNull(injuredSide, "injuredSide");
            if (sectionPositionMicrons != null
                    && (!Double.isFinite(sectionPositionMicrons)
                            || sectionPositionMicrons < 0)) {
                throw new IllegalArgumentException(
                        "Section position must be finite and non-negative");
            }
            if (sectionPositionMicrons != null
                    && sectionPositionMicrons == 0.0) {
                sectionPositionMicrons = 0.0;
            }
            Objects.requireNonNull(state, "state");
            measurements = List.copyOf(Objects.requireNonNull(measurements,
                    "measurements"));
            if (state == SectionState.MEASURED && measurements.isEmpty()) {
                throw new IllegalArgumentException(
                        "A measured section needs compartment measurements");
            }
            if (state != SectionState.MEASURED && !measurements.isEmpty()) {
                throw new IllegalArgumentException(
                        "Missing or failed sections must not carry measurements");
            }
            final Set<Compartment> compartments = new HashSet<>();
            for (CompartmentResult result : measurements) {
                Objects.requireNonNull(result, "compartment measurement");
                if (!result.animalId().equals(animalId)
                        || !result.sectionId().equals(sectionId)
                        || result.order() != order
                        || result.injuredSide() != injuredSide) {
                    throw new IllegalArgumentException(
                            "Section and compartment animal, section, order, and side identities must agree");
                }
                if (!compartments.add(result.compartment())) {
                    throw new IllegalArgumentException(
                            "A section may contain only one result per compartment");
                }
                if (!Objects.equals(sectionPositionMicrons,
                        result.sampledSectionPositionMicrons())) {
                    throw new IllegalArgumentException(
                            "Section and measurement positions must agree");
                }
            }
        }

        public static SectionInput measured(
                CciMeasurements.CciSection section,
                List<CompartmentResult> measurements) {
            Objects.requireNonNull(section, "section");
            return new SectionInput(section.animalId(), section.sectionId(),
                    section.order(), section.injuredSide(),
                    section.sampledSectionPositionMicrons(),
                    SectionState.MEASURED, measurements);
        }

        public static SectionInput missing(String animalId, String sectionId,
                int order, Side injuredSide, Double positionMicrons) {
            return new SectionInput(animalId, sectionId, order, injuredSide,
                    positionMicrons, SectionState.MISSING, List.of());
        }

        public static SectionInput failed(String animalId, String sectionId,
                int order, Side injuredSide, Double positionMicrons) {
            return new SectionInput(animalId, sectionId, order, injuredSide,
                    positionMicrons, SectionState.FAILED, List.of());
        }
    }

    /** Volume fields are null unless the coverage supports that estimate. */
    public record Summary(String animalId, Side injuredSide,
            Side referenceSide, Compartment compartment, Method method,
            EndpointConvention endpointConvention,
            int expectedSectionCount, int measuredSectionCount,
            int missingSectionCount, int failedSectionCount,
            int unrepresentedOrderGapCount, int integratedAdjacentPairCount,
            Status status, Double singleSectionReferenceAreaMm2,
            Double singleSectionObservedAreaMm2,
            Double singleSectionSignedDifferenceMm2,
            Double singleSectionMissingWithinMirrorAreaMm2,
            Double referenceVolumeMm3, Double observedSparedVolumeMm3,
            Double signedPairedDifferenceVolumeMm3,
            Double missingWithinMirrorVolumeMm3,
            Double observedSegmentReferenceVolumeMm3,
            Double observedSegmentSparedVolumeMm3,
            Double observedSegmentSignedDifferenceVolumeMm3,
            Double observedSegmentMissingWithinMirrorVolumeMm3,
            List<String> warnings) {
        public Summary {
            Objects.requireNonNull(animalId, "animalId");
            Objects.requireNonNull(injuredSide, "injuredSide");
            Objects.requireNonNull(referenceSide, "referenceSide");
            Objects.requireNonNull(compartment, "compartment");
            Objects.requireNonNull(method, "method");
            Objects.requireNonNull(endpointConvention, "endpointConvention");
            Objects.requireNonNull(status, "status");
            warnings = List.copyOf(Objects.requireNonNull(warnings,
                    "warnings"));
        }
    }

    /** Summarizes one animal and one compartment without pooling identities. */
    public static Summary summarize(List<SectionInput> input,
            Compartment compartment, SamplingPlan plan) {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(compartment, "compartment");
        Objects.requireNonNull(plan, "plan");
        if (input.isEmpty()) {
            throw new IllegalArgumentException(
                    "A serial summary needs expected section records");
        }
        final List<SectionInput> sections = new ArrayList<>(input.size());
        for (SectionInput section : input) {
            sections.add(Objects.requireNonNull(section, "section"));
        }
        sections.sort(Comparator.comparingInt(SectionInput::order));
        validateIdentityAndOrder(sections);

        final String animalId = sections.get(0).animalId();
        final Side injuredSide = sections.get(0).injuredSide();
        final List<CompartmentResult> selected = new ArrayList<>(sections.size());
        int measuredCount = 0;
        int missingCount = 0;
        int failedCount = 0;
        boolean allMeasured = true;
        for (SectionInput section : sections) {
            if (!section.animalId().equals(animalId)) {
                throw new IllegalArgumentException(
                        "An animal summary cannot mix animal IDs");
            }
            if (section.injuredSide() != injuredSide) {
                throw new IllegalArgumentException(
                        "Injured side must agree across the animal's sections");
            }
            if (section.state() == SectionState.MISSING) {
                missingCount++;
                allMeasured = false;
                selected.add(null);
            } else if (section.state() == SectionState.FAILED) {
                failedCount++;
                allMeasured = false;
                selected.add(null);
            } else {
                measuredCount++;
                final CompartmentResult result = section.measurements().stream()
                        .filter(value -> value.compartment() == compartment)
                        .findFirst()
                        .orElseThrow(() -> new IllegalArgumentException(
                                "Every measured section must include the selected compartment"));
                selected.add(result);
            }
        }
        final int orderGaps = countUnrepresentedOrders(sections);
        final int expectedCount = Math.addExact(sections.size(), orderGaps);
        final boolean contiguous = orderGaps == 0;
        final boolean positionsKnown = plan.method() != Method.VARIABLE_POSITION_TRAPEZOID
                || sections.stream().allMatch(section -> section.sectionPositionMicrons() != null);
        final boolean declaredComplete = plan.completeCoverage()
                && allMeasured && contiguous && positionsKnown;
        final List<String> warnings = new ArrayList<>();
        if (!positionsKnown) warnings.add("A sampled section position is missing; only adjacent pairs with recorded positions can contribute observed-segment volumes.");
        if (!declaredComplete) {
            warnings.add("Serial coverage is incomplete; missing and failed sections are not treated as zero or interpolated.");
        }
        if (orderGaps > 0) {
            warnings.add("Section order contains " + orderGaps
                    + " unrepresented position(s); integration stops across each gap.");
        }

        if (measuredCount == 0) {
            return emptySummary(animalId, injuredSide, compartment, plan,
                    expectedCount, missingCount, failedCount, orderGaps,
                    warnings);
        }
        final CompartmentResult only = measuredCount == 1
                ? selected.stream().filter(Objects::nonNull).findFirst()
                        .orElseThrow()
                : null;
        if (measuredCount == 1) {
            warnings.add("One measured section reports area only; no volume was calculated.");
            return areaOnlySummary(animalId, injuredSide, compartment, plan,
                    expectedCount, measuredCount, missingCount, failedCount,
                    orderGaps, only, warnings);
        }

        if (plan.method() == Method.EQUAL_INTERVAL_SUM) {
            if (!declaredComplete) {
                return incompleteSummary(animalId, injuredSide, compartment,
                        plan, expectedCount, measuredCount, missingCount,
                        failedCount, orderGaps, 0, warnings);
            }
            final VolumeTuple full = equalIntervalIntegrals(selected,
                    plan.intervalMicrons());
            if (full.anyUnavailable()) {
                warnings.add("One or more physical areas are unavailable; affected volume values are omitted.");
            }
            return completeSummary(animalId, injuredSide, compartment, plan,
                    expectedCount, measuredCount, missingCount, failedCount,
                    orderGaps, selected.size() - 1, full, full, warnings);
        }

        final VolumeTuple observedSegments = trapezoidalIntegrals(sections,
                selected);
        if (declaredComplete) {
            if (observedSegments.anyUnavailable()) {
                warnings.add("One or more physical areas or positions are unavailable; affected volume values are omitted.");
            }
            return completeSummary(animalId, injuredSide, compartment, plan,
                    expectedCount, measuredCount, missingCount, failedCount,
                    orderGaps, observedSegments.pairCount(), observedSegments,
                    observedSegments, warnings);
        }
        if (observedSegments.pairCount() == 0) {
            warnings.add("No explicitly adjacent measured section pair was available for trapezoidal integration.");
        }
        if (observedSegments.anyUnavailable()) {
            warnings.add("Some adjacent segments lack calibrated areas or recorded positions.");
        }
        return incompleteSummary(animalId, injuredSide, compartment, plan,
                expectedCount, measuredCount, missingCount, failedCount,
                orderGaps, observedSegments.pairCount(), observedSegments,
                warnings);
    }

    private static void validateIdentityAndOrder(List<SectionInput> sections) {
        final Set<String> ids = new HashSet<>();
        final Set<Integer> orders = new HashSet<>();
        final Set<Double> positions = new HashSet<>();
        String animalId = null;
        Side injuredSide = null;
        Double previousPosition = null;
        for (SectionInput section : sections) {
            if (animalId == null) {
                animalId = section.animalId();
                injuredSide = section.injuredSide();
            }
            if (!animalId.equals(section.animalId())) {
                throw new IllegalArgumentException(
                        "A serial summary cannot mix animal IDs");
            }
            if (injuredSide != section.injuredSide()) {
                throw new IllegalArgumentException(
                        "Injured side must agree across the animal's sections");
            }
            if (!ids.add(section.sectionId())) {
                throw new IllegalArgumentException(
                        "Duplicate section ID: " + section.sectionId());
            }
            if (!orders.add(section.order())) {
                throw new IllegalArgumentException(
                        "Duplicate section order: " + section.order());
            }
            if (section.sectionPositionMicrons() != null
                    && !positions.add(section.sectionPositionMicrons())) {
                throw new IllegalArgumentException(
                        "Duplicate section position: "
                                + section.sectionPositionMicrons());
            }
            if (section.sectionPositionMicrons() != null) {
                if (previousPosition != null
                        && section.sectionPositionMicrons() <= previousPosition) {
                    throw new IllegalArgumentException(
                            "Section positions must increase in section order");
                }
                previousPosition = section.sectionPositionMicrons();
            }
        }
    }

    private static int countUnrepresentedOrders(List<SectionInput> sections) {
        int gaps = 0;
        for (int index = 1; index < sections.size(); index++) {
            final int distance = sections.get(index).order()
                    - sections.get(index - 1).order();
            if (distance > 1) {
                gaps = Math.addExact(gaps, distance - 1);
            }
        }
        return gaps;
    }

    private static VolumeTuple equalIntervalIntegrals(
            List<CompartmentResult> results, double intervalMicrons) {
        final double intervalMm = intervalMicrons / 1_000.0;
        double reference = 0;
        double observed = 0;
        double paired = 0;
        double missing = 0;
        boolean hasReference = true;
        boolean hasObserved = true;
        boolean hasPaired = true;
        boolean hasMissing = true;
        for (CompartmentResult result : results) {
            if (result.referenceAreaMm2() == null) {
                hasReference = false;
            } else {
                reference += result.referenceAreaMm2();
            }
            if (result.observedAreaMm2() == null) {
                hasObserved = false;
            } else {
                observed += result.observedAreaMm2();
            }
            if (result.signedPairedDifferenceMm2() == null) {
                hasPaired = false;
            } else {
                paired += result.signedPairedDifferenceMm2();
            }
            if (result.missingWithinMirrorAreaMm2() == null) {
                hasMissing = false;
            } else {
                missing += result.missingWithinMirrorAreaMm2();
            }
        }
        return new VolumeTuple(
                hasReference ? finite(reference * intervalMm) : null,
                hasObserved ? finite(observed * intervalMm) : null,
                hasPaired ? finite(paired * intervalMm) : null,
                hasMissing ? finite(missing * intervalMm) : null,
                Math.max(0, results.size() - 1),
                !(hasReference && hasObserved && hasPaired && hasMissing));
    }

    private static VolumeTuple trapezoidalIntegrals(
            List<SectionInput> sections, List<CompartmentResult> results) {
        double reference = 0;
        double observed = 0;
        double paired = 0;
        double missing = 0;
        boolean hasReference = true;
        boolean hasObserved = true;
        boolean hasPaired = true;
        boolean hasMissing = true;
        boolean sawReference = false;
        boolean sawObserved = false;
        boolean sawPaired = false;
        boolean sawMissing = false;
        int pairCount = 0;
        for (int index = 1; index < sections.size(); index++) {
            final SectionInput previousSection = sections.get(index - 1);
            final SectionInput currentSection = sections.get(index);
            if (currentSection.order() != previousSection.order() + 1
                    || previousSection.state() != SectionState.MEASURED
                    || currentSection.state() != SectionState.MEASURED) {
                continue;
            }
            final Double start = previousSection.sectionPositionMicrons();
            final Double end = currentSection.sectionPositionMicrons();
            if (start == null || end == null) {
                continue;
            }
            if (end <= start) {
                throw new IllegalArgumentException(
                        "Variable section positions must increase in section order");
            }
            final double distanceMm = (end - start) / 1_000.0;
            final CompartmentResult left = results.get(index - 1);
            final CompartmentResult right = results.get(index);
            pairCount++;
            final Double referenceSegment = trapezoid(
                    left.referenceAreaMm2(), right.referenceAreaMm2(),
                    distanceMm);
            if (referenceSegment == null) {
                hasReference = false;
            } else {
                reference += referenceSegment;
                sawReference = true;
            }
            final Double observedSegment = trapezoid(
                    left.observedAreaMm2(), right.observedAreaMm2(),
                    distanceMm);
            if (observedSegment == null) {
                hasObserved = false;
            } else {
                observed += observedSegment;
                sawObserved = true;
            }
            final Double pairedSegment = trapezoid(
                    left.signedPairedDifferenceMm2(),
                    right.signedPairedDifferenceMm2(), distanceMm);
            if (pairedSegment == null) {
                hasPaired = false;
            } else {
                paired += pairedSegment;
                sawPaired = true;
            }
            final Double missingSegment = trapezoid(
                    left.missingWithinMirrorAreaMm2(),
                    right.missingWithinMirrorAreaMm2(), distanceMm);
            if (missingSegment == null) {
                hasMissing = false;
            } else {
                missing += missingSegment;
                sawMissing = true;
            }
        }
        return new VolumeTuple(
                hasReference && sawReference ? finite(reference) : null,
                hasObserved && sawObserved ? finite(observed) : null,
                hasPaired && sawPaired ? finite(paired) : null,
                hasMissing && sawMissing ? finite(missing) : null,
                pairCount,
                !(hasReference && hasObserved && hasPaired && hasMissing));
    }

    private static Double trapezoid(Double startArea, Double endArea,
            double distanceMm) {
        if (startArea == null || endArea == null) {
            return null;
        }
        return finite((startArea + endArea) * 0.5 * distanceMm);
    }

    private static Summary emptySummary(String animalId, Side side,
            Compartment compartment, SamplingPlan plan, int expected,
            int missing, int failed, int gaps, List<String> warnings) {
        return new Summary(animalId, side, side.opposite(), compartment,
                plan.method(), plan.endpointConvention(), expected, 0,
                missing, failed, gaps, 0, Status.NO_MEASURED_SECTIONS,
                null, null, null, null, null, null, null, null, null, null,
                null, null, warnings);
    }

    private static Summary areaOnlySummary(String animalId, Side side,
            Compartment compartment, SamplingPlan plan, int expected,
            int measured, int missing, int failed, int gaps,
            CompartmentResult result, List<String> warnings) {
        return new Summary(animalId, side, side.opposite(), compartment,
                plan.method(), plan.endpointConvention(), expected, measured,
                missing, failed, gaps, 0, Status.AREA_ONLY,
                result.referenceAreaMm2(), result.observedAreaMm2(),
                result.signedPairedDifferenceMm2(),
                result.missingWithinMirrorAreaMm2(), null, null, null, null,
                null, null, null, null, warnings);
    }

    private static Summary completeSummary(String animalId, Side side,
            Compartment compartment, SamplingPlan plan, int expected,
            int measured, int missing, int failed, int gaps, int pairCount,
            VolumeTuple complete, VolumeTuple observedSegments,
            List<String> warnings) {
        return new Summary(animalId, side, side.opposite(), compartment,
                plan.method(), plan.endpointConvention(), expected, measured,
                missing, failed, gaps, pairCount, Status.COMPLETE_VOLUME,
                null, null, null, null, complete.referenceMm3(),
                complete.observedMm3(), complete.pairedMm3(),
                complete.missingMm3(), observedSegments.referenceMm3(),
                observedSegments.observedMm3(), observedSegments.pairedMm3(),
                observedSegments.missingMm3(), warnings);
    }

    private static Summary incompleteSummary(String animalId, Side side,
            Compartment compartment, SamplingPlan plan, int expected,
            int measured, int missing, int failed, int gaps, int pairCount,
            List<String> warnings) {
        return incompleteSummary(animalId, side, compartment, plan, expected,
                measured, missing, failed, gaps, pairCount, null, warnings);
    }

    private static Summary incompleteSummary(String animalId, Side side,
            Compartment compartment, SamplingPlan plan, int expected,
            int measured, int missing, int failed, int gaps, int pairCount,
            VolumeTuple observedSegments, List<String> warnings) {
        return new Summary(animalId, side, side.opposite(), compartment,
                plan.method(), plan.endpointConvention(), expected, measured,
                missing, failed, gaps, pairCount,
                Status.PARTIAL_COVERAGE, null, null, null, null, null, null,
                null, null,
                observedSegments == null ? null
                        : observedSegments.referenceMm3(),
                observedSegments == null ? null
                        : observedSegments.observedMm3(),
                observedSegments == null ? null
                        : observedSegments.pairedMm3(),
                observedSegments == null ? null
                        : observedSegments.missingMm3(), warnings);
    }

    private record VolumeTuple(Double referenceMm3, Double observedMm3,
            Double pairedMm3, Double missingMm3, int pairCount,
            boolean unavailable) {
        boolean anyUnavailable() {
            return unavailable || referenceMm3 == null || observedMm3 == null
                    || pairedMm3 == null || missingMm3 == null;
        }
    }

    private static Double finite(double value) {
        return Double.isFinite(value) ? value : null;
    }

    private static void requireText(String value, String label) {
        if (Objects.requireNonNull(value, label).isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
    }
}
