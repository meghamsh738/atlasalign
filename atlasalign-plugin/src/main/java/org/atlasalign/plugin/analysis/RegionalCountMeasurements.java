package org.atlasalign.plugin.analysis;

import java.util.BitSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.function.BooleanSupplier;

import org.atlasalign.application.analysis.RegionalMeasurements;
import org.atlasalign.application.analysis.RegionalMeasurements.ObjectCentre;
import org.atlasalign.application.analysis.RegionalMeasurements.Region;

/** Cached exact-mask counts for the live review display. */
final class RegionalCountMeasurements {
    record Masks(List<Region> regions) {
        Masks { regions = List.copyOf(regions); }
    }

    private RegionalCountMeasurements() {}

    static Masks rasterize(final AnalysisJob job,
            final BooleanSupplier cancelled) {
        final var metadata = job.source().metadata();
        final var bounds = AnalysisService.bounds(job);
        final List<Region> regions = job.regions().stream()
                .map(roi -> roi.rasterize(metadata.width(), metadata.height(),
                        job.selection(), bounds, cancelled))
                .toList();
        return new Masks(regions);
    }

    static Map<RegionalCountSide.VisibleSide, Long> acceptedCounts(
            final List<RegionalCountSide> sides, final Masks masks,
            final DetectionReview.Snapshot review,
            final BooleanSupplier cancelled) {
        if (review == null) return Map.of();
        return counts(sides, masks, review.objects().stream()
                .filter(o -> o.decision() == DetectionReview.Decision.ACCEPTED)
                .map(o -> new ObjectCentre(o.id(), o.x(), o.y(), o.z())).toList(), cancelled);
    }

    static Map<RegionalCountSide.VisibleSide, Long> counts(
            final List<RegionalCountSide> sides, final Masks masks,
            final List<ObjectCentre> centres, final BooleanSupplier cancelled) {
        final Map<String, Region> regionById = new HashMap<>();
        masks.regions().forEach(region -> regionById.put(region.id(), region));
        final Map<RegionalCountSide.VisibleSide, Long> counts =
                new LinkedHashMap<>();
        for (final RegionalCountSide side : sides) {
            check(cancelled);
            final Region region = regionById.get(side.roiId());
            if (region == null) throw new IllegalArgumentException(
                    "A visible side has no matching HIP mask: " + side.roiId());
            final List<BitSet> regionMasks = region.masks();
            long count = 0;
            for (final ObjectCentre object : centres) {
                check(cancelled);
                if (contains(region, regionMasks, object.sourceX(), object.sourceY(),
                        object.sourceZ())) count = Math.addExact(count, 1);
            }
            counts.merge(side.visibleSide(), count, Math::addExact);
        }
        return Map.copyOf(counts);
    }

    private static boolean contains(final Region region,
            final List<BitSet> masks, final double sourceX,
            final double sourceY, final double sourceZ) {
        final var bounds = region.bounds();
        final double nearestX = Math.floor(sourceX + 0.5);
        final double nearestY = Math.floor(sourceY + 0.5);
        final double firstZ = region.firstSlice() - 1.0;
        final double nearestZ = Math.floor(sourceZ + 0.5);
        if (nearestX < bounds.minimumX()
                || nearestX >= bounds.maximumXExclusive()
                || nearestY < bounds.minimumY()
                || nearestY >= bounds.maximumYExclusive()
                || nearestZ < firstZ
                || nearestZ >= firstZ + masks.size()) return false;
        final int localX = (int) nearestX - bounds.minimumX();
        final int localY = (int) nearestY - bounds.minimumY();
        final int slice = (int) (nearestZ - firstZ);
        return masks.get(slice).get(localY * bounds.width() + localX);
    }

    private static void check(final BooleanSupplier cancelled) {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Regional count display calculation cancelled");
        }
    }
}
