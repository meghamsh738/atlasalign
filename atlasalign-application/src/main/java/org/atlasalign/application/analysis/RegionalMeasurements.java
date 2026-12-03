package org.atlasalign.application.analysis;

import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;
import org.atlasalign.application.export.SourcePixelReader;
import org.atlasalign.core.CalibrationFieldStatus;
import org.atlasalign.core.CalibrationMetadata;

/**
 * Pure source-coordinate sample, object-centre, and physical regional
 * measurements for reviewed masks.
 *
 * <p>Object centres use source pixel-centre coordinates.  A centre belongs to
 * the nearest source pixel and, for a stack, the nearest source slice using
 * {@code floor(coordinate + 0.5)}.  Each region is measured independently, so
 * an object in overlapping regions may be included in each region's count.</p>
 */
public final class RegionalMeasurements {

    private RegionalMeasurements() {
    }

    /** A unique object centre in source pixel space; Z is zero-based. */
    public record ObjectCentre(String id, double sourceX, double sourceY,
            double sourceZ) {
        public ObjectCentre {
            requireText(id, "id");
            if (!Double.isFinite(sourceX) || !Double.isFinite(sourceY)
                    || !Double.isFinite(sourceZ)) {
                throw new IllegalArgumentException(
                        "Object centre coordinates must be finite");
            }
        }
    }

    /**
     * A source-space ROI with one local XY mask per contiguous source slice.
     * {@code firstSlice} is one-based; each mask is indexed from the top-left
     * pixel of {@code bounds} in row-major order.
     */
    public record Region(String id, String name, String side,
            SourcePixelReader.Bounds bounds, int firstSlice,
            List<BitSet> masks) {
        public Region {
            requireText(id, "id");
            requireText(name, "name");
            requireText(side, "side");
            Objects.requireNonNull(bounds, "bounds");
            if (firstSlice < 1) {
                throw new IllegalArgumentException(
                        "firstSlice must be a one-based source slice");
            }
            Objects.requireNonNull(masks, "masks");
            if (masks.isEmpty()) {
                throw new IllegalArgumentException(
                        "A region must contain at least one slice mask");
            }
            final int pixelCount = bounds.pixelCount();
            final List<BitSet> copies = new ArrayList<>(masks.size());
            for (BitSet mask : masks) {
                final BitSet copy = (BitSet) Objects.requireNonNull(mask,
                        "mask").clone();
                if (copy.length() > pixelCount) {
                    throw new IllegalArgumentException(
                            "Mask contains pixels outside the region bounds");
                }
                copies.add(copy);
            }
            masks = List.copyOf(copies);
        }

        /** Returns fresh masks so callers cannot mutate the region. */
        @Override
        public List<BitSet> masks() {
            return masks.stream()
                    .map(mask -> (BitSet) mask.clone())
                    .toList();
        }
    }

    /** One result row; unavailable measurements are represented by null. */
    public record Result(String regionId, String regionName, String side,
            long sampleCount, Long objectCount, Double areaMm2,
            Double volumeMm3, Double objectsPerMm2, Double objectsPerMm3,
            List<String> overlappingRegionIds, String measurementStatus) {
        public Result {
            overlappingRegionIds = List.copyOf(Objects.requireNonNull(
                    overlappingRegionIds, "overlappingRegionIds"));
        }
    }

    /**
     * Measures exact mask samples, imported object centres, and physical
     * denominators without altering calibration or extrapolating counts.
     *
     * @param stack3d true for a contiguous selected source-Z stack; false for
     *        a single plane or a 2D projection treated as its own source plane
     * @param calibration original source calibration, or null when unavailable
     * @param objects empty means not measured; a present empty list is measured
     */
    public static List<Result> measure(List<Region> regions,
            boolean stack3d, CalibrationMetadata calibration,
            Optional<List<ObjectCentre>> objects,
            BooleanSupplier cancelled) {
        final List<Region> input = List.copyOf(Objects.requireNonNull(
                regions, "regions"));
        Objects.requireNonNull(objects, "objects");
        Objects.requireNonNull(cancelled, "cancelled");
        checkCancelled(cancelled);

        final Set<String> regionIds = new HashSet<>();
        for (Region region : input) {
            Objects.requireNonNull(region, "region");
            if (!regionIds.add(region.id())) {
                throw new IllegalArgumentException(
                        "Duplicate region ID: " + region.id());
            }
            final int sliceCount = region.masks.size();
            if (stack3d ? sliceCount < 2 : sliceCount != 1) {
                throw new IllegalArgumentException(stack3d
                        ? "A 3D region must contain at least two slice masks"
                        : "A 2D region must contain exactly one slice mask");
            }
        }

        final List<ObjectCentre> centres;
        if (objects.isPresent()) {
            centres = List.copyOf(Objects.requireNonNull(objects.orElseThrow(),
                    "object centres"));
            final Set<String> objectIds = new HashSet<>();
            for (ObjectCentre centre : centres) {
                Objects.requireNonNull(centre, "object centre");
                if (!objectIds.add(centre.id())) {
                    throw new IllegalArgumentException(
                            "Duplicate object ID: " + centre.id());
                }
            }
        } else {
            centres = List.of();
        }

        final long[] sampleCounts = new long[input.size()];
        for (int index = 0; index < input.size(); index++) {
            checkCancelled(cancelled);
            long sampleCount = 0;
            for (BitSet mask : input.get(index).masks) {
                checkCancelled(cancelled);
                sampleCount = Math.addExact(sampleCount, mask.cardinality());
            }
            sampleCounts[index] = sampleCount;
        }

        final List<Set<String>> overlappingIds = new ArrayList<>(input.size());
        for (int index = 0; index < input.size(); index++) {
            overlappingIds.add(new java.util.LinkedHashSet<>());
        }
        for (int leftIndex = 0; leftIndex < input.size(); leftIndex++) {
            for (int rightIndex = leftIndex + 1;
                    rightIndex < input.size(); rightIndex++) {
                checkCancelled(cancelled);
                if (overlaps(input.get(leftIndex), input.get(rightIndex),
                        cancelled)) {
                    overlappingIds.get(leftIndex).add(
                            input.get(rightIndex).id());
                    overlappingIds.get(rightIndex).add(
                            input.get(leftIndex).id());
                }
            }
        }

        final List<Result> results = new ArrayList<>(input.size());
        for (int index = 0; index < input.size(); index++) {
            checkCancelled(cancelled);
            final Region region = input.get(index);
            final long samples = sampleCounts[index];
            final Long objectCount = objects.isPresent()
                    ? countCentres(region, centres, cancelled)
                    : null;
            final Double areaMm2 = stack3d
                    ? null : physicalAreaMm2(samples, calibration);
            final Double volumeMm3 = stack3d
                    ? physicalVolumeMm3(samples, calibration) : null;
            final Double objectsPerMm2 = stack3d
                    ? null : density(objectCount, areaMm2);
            final Double objectsPerMm3 = stack3d
                    ? density(objectCount, volumeMm3) : null;
            final String status = objectCount == null
                    ? "OBJECTS_NOT_MEASURED"
                    : samples == 0 ? "EMPTY_MASK" : "MEASURED";
            results.add(new Result(region.id(), region.name(), region.side(),
                    samples, objectCount, areaMm2, volumeMm3,
                    objectsPerMm2, objectsPerMm3,
                    List.copyOf(overlappingIds.get(index)), status));
        }
        return List.copyOf(results);
    }

    private static long countCentres(Region region,
            List<ObjectCentre> centres, BooleanSupplier cancelled) {
        long count = 0;
        final SourcePixelReader.Bounds bounds = region.bounds;
        final double minimumX = bounds.minimumX();
        final double minimumY = bounds.minimumY();
        final double maximumX = bounds.maximumXExclusive();
        final double maximumY = bounds.maximumYExclusive();
        final long firstZ = region.firstSlice - 1L;
        final long endZExclusive = firstZ + region.masks.size();
        for (ObjectCentre centre : centres) {
            checkCancelled(cancelled);
            final double nearestZ = Math.floor(centre.sourceZ() + 0.5);
            if (nearestZ < firstZ || nearestZ >= endZExclusive) {
                continue;
            }
            final double nearestX = Math.floor(centre.sourceX() + 0.5);
            final double nearestY = Math.floor(centre.sourceY() + 0.5);
            if (nearestX < minimumX || nearestX >= maximumX
                    || nearestY < minimumY || nearestY >= maximumY) {
                continue;
            }
            final int x = (int) nearestX;
            final int y = (int) nearestY;
            final int localX = x - bounds.minimumX();
            final int localY = y - bounds.minimumY();
            final int maskIndex = (int) (nearestZ - firstZ);
            final int localIndex = localY * bounds.width() + localX;
            if (region.masks.get(maskIndex).get(localIndex)) {
                count = Math.addExact(count, 1L);
            }
        }
        return count;
    }

    private static boolean overlaps(Region left, Region right,
            BooleanSupplier cancelled) {
        final long firstZ = Math.max(left.firstSlice, right.firstSlice);
        final long endZ = Math.min(
                (long) left.firstSlice + left.masks.size(),
                (long) right.firstSlice + right.masks.size());
        final int firstX = Math.max(left.bounds.minimumX(),
                right.bounds.minimumX());
        final int endX = Math.min(left.bounds.maximumXExclusive(),
                right.bounds.maximumXExclusive());
        final int firstY = Math.max(left.bounds.minimumY(),
                right.bounds.minimumY());
        final int endY = Math.min(left.bounds.maximumYExclusive(),
                right.bounds.maximumYExclusive());
        if (firstZ >= endZ || firstX >= endX || firstY >= endY) {
            return false;
        }

        final int overlapWidth = endX - firstX;
        for (long sourceSlice = firstZ; sourceSlice < endZ; sourceSlice++) {
            checkCancelled(cancelled);
            final BitSet leftMask = left.masks.get(
                    (int) (sourceSlice - left.firstSlice));
            final BitSet rightMask = right.masks.get(
                    (int) (sourceSlice - right.firstSlice));
            for (int sourceY = firstY; sourceY < endY; sourceY++) {
                checkCancelled(cancelled);
                final int leftStart = (sourceY - left.bounds.minimumY())
                        * left.bounds.width()
                        + firstX - left.bounds.minimumX();
                final int rightStart = (sourceY - right.bounds.minimumY())
                        * right.bounds.width()
                        + firstX - right.bounds.minimumX();
                final int leftEnd = leftStart + overlapWidth;
                final int rightEnd = rightStart + overlapWidth;
                int leftBit = leftMask.nextSetBit(leftStart);
                int rightBit = rightMask.nextSetBit(rightStart);
                while (leftBit >= 0 && leftBit < leftEnd
                        && rightBit >= 0 && rightBit < rightEnd) {
                    final int leftX = left.bounds.minimumX()
                            + leftBit % left.bounds.width();
                    final int rightX = right.bounds.minimumX()
                            + rightBit % right.bounds.width();
                    if (leftX == rightX) {
                        return true;
                    }
                    if (leftX < rightX) {
                        leftBit = leftMask.nextSetBit(leftBit + 1);
                    } else {
                        rightBit = rightMask.nextSetBit(rightBit + 1);
                    }
                }
            }
        }
        return false;
    }

    private static Double physicalAreaMm2(long sampleCount,
            CalibrationMetadata calibration) {
        final Double factor = lengthToMillimeters(calibration);
        if (factor == null || calibration.pixelWidthStatus()
                        != CalibrationFieldStatus.VALID
                || calibration.pixelHeightStatus()
                        != CalibrationFieldStatus.VALID) {
            return null;
        }
        if (sampleCount == 0) {
            return 0.0;
        }
        final double widthMm = calibration.pixelWidth() * factor;
        final double heightMm = calibration.pixelHeight() * factor;
        return finitePositive(sampleCount * widthMm * heightMm);
    }

    private static Double physicalVolumeMm3(long sampleCount,
            CalibrationMetadata calibration) {
        final Double factor = lengthToMillimeters(calibration);
        if (factor == null || calibration.pixelWidthStatus()
                        != CalibrationFieldStatus.VALID
                || calibration.pixelHeightStatus()
                        != CalibrationFieldStatus.VALID
                || calibration.pixelDepthStatus()
                        != CalibrationFieldStatus.VALID) {
            return null;
        }
        if (sampleCount == 0) {
            return 0.0;
        }
        final double widthMm = calibration.pixelWidth() * factor;
        final double heightMm = calibration.pixelHeight() * factor;
        final double depthMm = calibration.pixelDepth() * factor;
        return finitePositive(sampleCount * widthMm * heightMm * depthMm);
    }

    private static Double finitePositive(double value) {
        return Double.isFinite(value) && value > 0 ? value : null;
    }

    private static Double density(Long objectCount, Double volume) {
        if (objectCount == null || volume == null || volume <= 0) {
            return null;
        }
        final double value = objectCount / volume;
        return Double.isFinite(value) ? value : null;
    }

    private static Double lengthToMillimeters(
            CalibrationMetadata calibration) {
        if (calibration == null
                || calibration.spatialUnitStatus()
                        != CalibrationFieldStatus.VALID) {
            return null;
        }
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
            default -> null;
        };
    }

    private static void checkCancelled(BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean()) {
            throw new CancellationException("Regional measurement cancelled");
        }
    }

    private static void requireText(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " must not be blank");
        }
    }
}
