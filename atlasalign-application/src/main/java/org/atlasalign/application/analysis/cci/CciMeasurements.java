package org.atlasalign.application.analysis.cci;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.analysis.cci.CciGeometry.MirroredShape;
import org.atlasalign.application.analysis.cci.CciGeometry.Shape;
import org.atlasalign.application.export.SourcePixelReader.Bounds;
import org.atlasalign.core.CalibrationFieldStatus;
import org.atlasalign.core.CalibrationMetadata;

/** Pure source-space geometry and calibrated area measurements for CCI. */
public final class CciMeasurements {

    private CciMeasurements() {
    }

    public enum Side {
        LEFT,
        RIGHT;

        public Side opposite() {
            return this == LEFT ? RIGHT : LEFT;
        }
    }

    public enum Compartment {
        HEMISPHERE,
        CORTEX
    }

    /** Geometry for one reviewed compartment on one section. */
    public record CompartmentGeometry(MirroredShape referenceMirror,
            Shape observedInjuredFootprint,
            MirroredShape artifactExclusionMirror,
            Optional<Shape> lesionOrCavity) {
        public CompartmentGeometry {
            Objects.requireNonNull(referenceMirror, "referenceMirror");
            Objects.requireNonNull(observedInjuredFootprint,
                    "observedInjuredFootprint");
            Objects.requireNonNull(artifactExclusionMirror,
                    "artifactExclusionMirror");
            lesionOrCavity = Objects.requireNonNull(lesionOrCavity,
                    "lesionOrCavity");
            lesionOrCavity.ifPresent(shape -> Objects.requireNonNull(shape,
                    "lesionOrCavity geometry"));
            if (!referenceMirror.midline().equals(
                    artifactExclusionMirror.midline())) {
                throw new IllegalArgumentException(
                        "Reference and artifact exclusions must use the same source midline");
            }
        }
    }

    /**
     * One section's reviewed measurements. Sampled section position, optical
     * Z step, and cut-section thickness are retained as independent fields.
     */
    public record CciSection(String animalId, String sectionId, int order,
            Side injuredSide, Double sampledSectionPositionMicrons,
            Double opticalZStepMicrons, Double cutSectionThicknessMicrons,
            int sourceWidth, int sourceHeight,
            CalibrationMetadata sourceCalibration,
            Map<Compartment, CompartmentGeometry> compartments) {
        public CciSection {
            requireText(animalId, "animalId");
            requireText(sectionId, "sectionId");
            if (order < 1) {
                throw new IllegalArgumentException(
                        "Section order must be positive");
            }
            Objects.requireNonNull(injuredSide, "injuredSide");
            requireOptionalPositive(sampledSectionPositionMicrons,
                    "sampledSectionPositionMicrons", true);
            requireOptionalPositive(opticalZStepMicrons,
                    "opticalZStepMicrons", false);
            requireOptionalPositive(cutSectionThicknessMicrons,
                    "cutSectionThicknessMicrons", false);
            if (sourceWidth <= 0 || sourceHeight <= 0) {
                throw new IllegalArgumentException(
                        "Source image dimensions must be positive");
            }
            Objects.requireNonNull(sourceCalibration, "sourceCalibration");
            final EnumMap<Compartment, CompartmentGeometry> copy =
                    new EnumMap<>(Compartment.class);
            Objects.requireNonNull(compartments, "compartments")
                    .forEach((compartment, geometry) -> {
                        copy.put(Objects.requireNonNull(compartment,
                                "compartment"), Objects.requireNonNull(
                                        geometry, "compartment geometry"));
                    });
            if (copy.isEmpty()) {
                throw new IllegalArgumentException(
                        "Review at least one CCI compartment");
            }
            compartments = Collections.unmodifiableMap(copy);
        }

        public Side referenceSide() {
            return injuredSide.opposite();
        }
    }

    /**
     * Raw pixel counts and calibrated areas for one compartment. Areas after
     * artifact exclusion are the denominators used by the paired difference.
     * A missing cavity trace has null counts/areas; a reviewed empty trace is
     * represented by zero.
     */
    public record CompartmentResult(String animalId, String sectionId,
            int order, Side injuredSide, Side referenceSide,
            Compartment compartment, Double sampledSectionPositionMicrons,
            Double opticalZStepMicrons, Double cutSectionThicknessMicrons,
            long referencePixelsBeforeExclusion,
            long referenceExcludedPixels, long referencePixels,
            Double referenceAreaMm2, Double referenceExcludedAreaMm2,
            long observedPixelsBeforeExclusion,
            long observedExcludedPixels, long observedPixels,
            Double observedAreaMm2, Double observedExcludedAreaMm2,
            long signedPairedDifferencePixels,
            Double signedPairedDifferenceMm2,
            long reviewedMirrorPixels, long missingWithinMirrorExcludedPixels,
            Double missingWithinMirrorExcludedAreaMm2,
            long missingWithinMirrorPixels, Double missingWithinMirrorAreaMm2,
            Long cavityPixelsBeforeExclusion, Long cavityExcludedPixels,
            Double cavityExcludedAreaMm2, Long cavityPixels,
            Double cavityAreaMm2,
            List<String> warnings) {
        public CompartmentResult {
            Objects.requireNonNull(animalId, "animalId");
            Objects.requireNonNull(sectionId, "sectionId");
            Objects.requireNonNull(injuredSide, "injuredSide");
            Objects.requireNonNull(referenceSide, "referenceSide");
            Objects.requireNonNull(compartment, "compartment");
            warnings = List.copyOf(Objects.requireNonNull(warnings,
                    "warnings"));
        }
    }

    /** Measures every stored compartment in deterministic enum order. */
    public static List<CompartmentResult> measure(CciSection section,
            BooleanSupplier cancelled) {
        Objects.requireNonNull(section, "section");
        Objects.requireNonNull(cancelled, "cancelled");
        final Bounds sourceBounds = new Bounds(0, 0, section.sourceWidth(),
                section.sourceHeight());
        final List<CompartmentResult> results = new ArrayList<>();
        for (Compartment compartment : Compartment.values()) {
            final CompartmentGeometry geometry =
                    section.compartments().get(compartment);
            if (geometry != null) {
                checkCancelled(cancelled);
                results.add(measureCompartment(section, compartment,
                        geometry, sourceBounds, cancelled));
            }
        }
        return List.copyOf(results);
    }

    private static CompartmentResult measureCompartment(CciSection section,
            Compartment compartment, CompartmentGeometry geometry,
            Bounds sourceBounds, BooleanSupplier cancelled) {
        final Shape reference = geometry.referenceMirror().sourceGeometry();
        final Shape observed = geometry.observedInjuredFootprint();
        final Shape mirror = geometry.referenceMirror().reviewedGeometry();
        final Shape artifact = geometry.artifactExclusionMirror()
                .sourceGeometry();
        final Shape mirroredArtifact = geometry.artifactExclusionMirror()
                .generatedMirror();

        final long referenceRaw = CciGeometry.countPixels(reference,
                sourceBounds, cancelled);
        final long referenceExcluded = intersectionWithEither(reference,
                artifact, mirroredArtifact, sourceBounds, cancelled);
        final long referencePixels = referenceRaw - referenceExcluded;
        final long observedRaw = CciGeometry.countPixels(observed,
                sourceBounds, cancelled);
        final long observedExcluded = intersectionWithEither(observed,
                artifact, mirroredArtifact, sourceBounds, cancelled);
        final long observedPixels = observedRaw - observedExcluded;
        final long signedDifference = referencePixels - observedPixels;

        final long mirrorPixels = CciGeometry.countPixels(mirror, sourceBounds,
                cancelled);
        final long missingBeforeExclusion = CciGeometry.differenceCount(mirror,
                observed, sourceBounds, cancelled);
        final long missingArtifact = missingExcludedWithinDifference(mirror,
                observed, artifact, sourceBounds, cancelled);
        final long missingAfterExclusion = missingBeforeExclusion
                - missingArtifact;

        final Long cavityRaw;
        final Long cavityExcluded;
        final Long cavityPixels;
        final Double cavityAreaMm2;
        final Double cavityExcludedAreaMm2;
        if (geometry.lesionOrCavity().isPresent()) {
            final Shape cavity = geometry.lesionOrCavity().orElseThrow();
            cavityRaw = CciGeometry.countPixels(cavity, sourceBounds,
                    cancelled);
            cavityExcluded = CciGeometry.intersectionCount(cavity, artifact,
                    sourceBounds, cancelled);
            cavityPixels = cavityRaw - cavityExcluded;
            cavityExcludedAreaMm2 = physicalAreaMm2(cavityExcluded,
                    section.sourceCalibration());
            cavityAreaMm2 = physicalAreaMm2(cavityPixels,
                    section.sourceCalibration());
        } else {
            cavityRaw = null;
            cavityExcluded = null;
            cavityExcludedAreaMm2 = null;
            cavityPixels = null;
            cavityAreaMm2 = null;
        }

        final CalibrationMetadata calibration = section.sourceCalibration();
        final Double referenceAreaMm2 = physicalAreaMm2(referencePixels,
                calibration);
        final Double observedAreaMm2 = physicalAreaMm2(observedPixels,
                calibration);
        final Double referenceExcludedArea = physicalAreaMm2(
                referenceExcluded, calibration);
        final Double observedExcludedArea = physicalAreaMm2(
                observedExcluded, calibration);
        final Double differenceMm2 = referenceAreaMm2 == null
                || observedAreaMm2 == null ? null
                : referenceAreaMm2 - observedAreaMm2;
        final Double missingAreaMm2 = physicalAreaMm2(missingAfterExclusion,
                calibration);

        final List<String> warnings = new ArrayList<>();
        addIfPresent(warnings, geometry.referenceMirror().warning());
        addIfPresent(warnings, geometry.artifactExclusionMirror().warning());
        if (referenceExcluded > 0 || observedExcluded > 0) {
            warnings.add("Artifact exclusions were removed from both paired footprints; see excluded pixel and area fields.");
        }
        if (missingArtifact > 0) {
            warnings.add("Artifact exclusions were removed from the missing-within-mirror area.");
        }
        if (referenceAreaMm2 == null || observedAreaMm2 == null) {
            warnings.add("Physical area is unavailable because source XY calibration or its unit is not valid.");
        }
        return new CompartmentResult(section.animalId(), section.sectionId(),
                section.order(), section.injuredSide(), section.referenceSide(),
                compartment, section.sampledSectionPositionMicrons(),
                section.opticalZStepMicrons(),
                section.cutSectionThicknessMicrons(), referenceRaw,
                referenceExcluded, referencePixels, referenceAreaMm2,
                referenceExcludedArea, observedRaw, observedExcluded,
                observedPixels, observedAreaMm2, observedExcludedArea,
                signedDifference, differenceMm2, mirrorPixels, missingArtifact,
                physicalAreaMm2(missingArtifact, calibration),
                missingAfterExclusion, missingAreaMm2, cavityRaw,
                cavityExcluded, cavityExcludedAreaMm2, cavityPixels,
                cavityAreaMm2, warnings);
    }

    private static long intersectionWithEither(Shape subject, Shape first,
            Shape second, Bounds bounds, BooleanSupplier cancelled) {
        final Bounds subjectBounds = CciGeometry.clippedBounds(subject, bounds);
        if (subjectBounds == null) {
            return 0;
        }
        long count = 0;
        for (int y = subjectBounds.minimumY();
                y < subjectBounds.maximumYExclusive(); y++) {
            checkCancelled(cancelled);
            for (int x = subjectBounds.minimumX();
                    x < subjectBounds.maximumXExclusive(); x++) {
                if (subject.containsSourcePixel(x, y)
                        && (first.containsSourcePixel(x, y)
                                || second.containsSourcePixel(x, y))) {
                    count = Math.addExact(count, 1L);
                }
            }
        }
        return count;
    }

    private static long missingExcludedWithinDifference(Shape mirror,
            Shape observed, Shape artifact, Bounds bounds,
            BooleanSupplier cancelled) {
        final Bounds mirrorBounds = CciGeometry.clippedBounds(mirror, bounds);
        if (mirrorBounds == null) {
            return 0;
        }
        long count = 0;
        for (int y = mirrorBounds.minimumY();
                y < mirrorBounds.maximumYExclusive(); y++) {
            checkCancelled(cancelled);
            for (int x = mirrorBounds.minimumX();
                    x < mirrorBounds.maximumXExclusive(); x++) {
                if (mirror.containsSourcePixel(x, y)
                        && !observed.containsSourcePixel(x, y)
                        && artifact.containsSourcePixel(x, y)) {
                    count = Math.addExact(count, 1L);
                }
            }
        }
        return count;
    }

    private static Double physicalAreaMm2(long pixels,
            CalibrationMetadata calibration) {
        if (calibration == null
                || calibration.pixelWidthStatus()
                        != CalibrationFieldStatus.VALID
                || calibration.pixelHeightStatus()
                        != CalibrationFieldStatus.VALID
                || calibration.spatialUnitStatus()
                        != CalibrationFieldStatus.VALID) {
            return null;
        }
        final double lengthToMm = lengthToMillimeters(calibration);
        final double area = pixels * calibration.pixelWidth()
                * calibration.pixelHeight() * lengthToMm * lengthToMm;
        return Double.isFinite(area) && area >= 0 ? area : null;
    }

    private static double lengthToMillimeters(
            CalibrationMetadata calibration) {
        final String unit = calibration.canonicalSpatialUnit().orElseThrow();
        return switch (unit) {
            case "m" -> 1_000.0;
            case "cm" -> 10.0;
            case "mm" -> 1.0;
            case "\u00b5m" -> 1e-3;
            case "nm" -> 1e-6;
            case "pm" -> 1e-9;
            case "fm" -> 1e-12;
            case "\u00c5" -> 1e-7;
            case "in" -> 25.4;
            case "ft" -> 304.8;
            default -> throw new IllegalStateException(
                    "Calibration unit status and canonical unit disagree");
        };
    }

    private static void addIfPresent(List<String> warnings, String warning) {
        if (!warning.isBlank() && !warnings.contains(warning)) {
            warnings.add(warning);
        }
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("CCI measurement cancelled");
        }
    }

    private static void requireText(String value, String label) {
        if (Objects.requireNonNull(value, label).isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
    }

    private static void requireOptionalPositive(Double value, String label,
            boolean allowZero) {
        if (value != null && (!Double.isFinite(value)
                || (allowZero ? value < 0 : value <= 0))) {
            throw new IllegalArgumentException(label
                    + (allowZero ? " must be finite and non-negative"
                            : " must be finite and positive"));
        }
    }
}
