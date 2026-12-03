package org.atlasalign.application.manual;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.atlasalign.core.Point2D;
import org.atlasalign.application.AtlasOrientation;
import org.atlasalign.application.ReviewSectionMode;

/** Complete installed exterior paths used by Interior, independent of editable Border dots. */
public final class RetainedExterior {
    public static final double MAXIMUM_MOVEMENT = 1e-6;
    private static final double MERGE_TOLERANCE = 1e-8;

    private RetainedExterior() { }

    public record Path(ManualHemisphereWarp2D.AtlasSide side, List<Point2D> sources,
            boolean closed) {
        public Path {
            Objects.requireNonNull(side);
            sources = List.copyOf(sources);
            if (sources.size() < (closed ? 3 : 2))
                throw new IllegalArgumentException("The retained exterior contains a short path");
        }
    }

    /** Recover each exterior arc as installed mesh edges before moving Interior dots. */
    public static ManualHemisphereWarp2D fit(final Optional<ManualHemisphereWarp2D> prior,
            final List<ManualWarpControl> controls, final ManualWarpConstraints requested,
            final AtlasOrientation orientation, final ReviewSectionMode mode,
            final ManualHemisphereWarp2D.MidlineSegment midline, final int width, final int height,
            final List<Path> paths, final java.util.function.BooleanSupplier cancelled) {
        try (var progress = ManualWarpProgress.childRange(0, 100)) {
            progress.report(0, "Preparing the complete manual warp");
            final ManualHemisphereWarp2D result = fitWithRetainedExterior(prior, controls, requested,
                    orientation, mode, midline, width, height, paths, cancelled);
            progress.report(100, "Manual warp and retained exterior validated");
            return result;
        }
    }

    private static ManualHemisphereWarp2D fitWithRetainedExterior(
            final Optional<ManualHemisphereWarp2D> prior,
            final List<ManualWarpControl> controls,
            final ManualWarpConstraints requested,
            final AtlasOrientation orientation,
            final ReviewSectionMode mode,
            final ManualHemisphereWarp2D.MidlineSegment midline,
            final int width,
            final int height,
            final List<Path> paths,
            final java.util.function.BooleanSupplier cancelled) {
        if (paths.isEmpty()) {
            try (var fitProgress = ManualWarpProgress.childRange(0, 95)) {
                fitProgress.report(0, "Solving the complete requested movement");
                final var result = ManualHemisphereWarp2D.fitConstrained(prior, controls, requested,
                        orientation, mode, midline, width, height, 0,
                        BoundaryArcConstraints.none(), cancelled);
                fitProgress.report(100, "Requested movement passed mesh validation");
                return result;
            }
        }
        final var starting = controls.stream().map(c -> new ManualWarpControl(c.id(), c.atlasSide(),
                c.origin(), c.groupId(), c.structureAcronym(), c.sourcePoint(),
                prior.map(w -> w.apply(c.atlasSide(), c.sourcePoint())).orElse(c.sourcePoint()))).toList();
        final var anchors = requested.boundaryAnchors().stream().map(a ->
                new ManualWarpConstraints.BoundaryAnchor(a.side(), a.source(),
                        prior.map(w -> w.apply(a.side(), a.source())).orElse(a.source()))).toList();
        ManualHemisphereWarp2D baseline;
        try (var baselineProgress = ManualWarpProgress.childRange(0, 35)) {
            baselineProgress.report(0, "Fitting the installed exterior baseline");
            baseline = ManualHemisphereWarp2D.fitConstrained(prior, starting,
                    new ManualWarpConstraints(requested.anchoredControlIds(), anchors,
                            requested.releasedBorderControlIds()), orientation, mode, midline, width, height,
                    0, BoundaryArcConstraints.none(), cancelled);
            baselineProgress.report(100, "Exterior baseline fitted");
        }
        final var sides = ManualHemisphereWarp2D.AtlasSide.values();
        for (int sideIndex = 0; sideIndex < sides.length; sideIndex++) {
            final var side = sides[sideIndex];
            final List<List<Point2D>> chains = new ArrayList<>();
            for (Path path : paths) if (path.side() == side) {
                final List<Point2D> chain = new ArrayList<>(path.sources());
                if (path.closed()) chain.add(chain.get(0));
                chains.add(List.copyOf(chain));
            }
            final int start = 35 + sideIndex * 10;
            try (var retainedProgress = ManualWarpProgress.childRange(start, start + 10)) {
                if (!chains.isEmpty()) {
                    retainedProgress.report(0, "Retaining the " + side.name().toLowerCase() + " exterior edges");
                    baseline = ManualHemisphereWarp2D.retainBoundary(baseline, side, chains, cancelled);
                }
                retainedProgress.report(100, chains.isEmpty()
                        ? "No retained edges on the " + side.name().toLowerCase() + " side"
                        : "Retained exterior edges on the " + side.name().toLowerCase() + " side");
            }
        }
        ManualWarpProgress.report(55, "Freezing the complete retained exterior");
        final var frozen = constraints(Optional.of(baseline), requested, paths);
        final ManualHemisphereWarp2D fitted;
        try (var fitProgress = ManualWarpProgress.childRange(55, 90)) {
            fitProgress.report(0, "Fitting the requested Interior movement");
            fitted = ManualHemisphereWarp2D.fitConstrained(Optional.of(baseline), controls,
                    frozen, orientation, mode, midline, width, height, 0,
                    BoundaryArcConstraints.none(), cancelled);
            fitProgress.report(100, "Interior mesh passed fold and overlap checks");
        }
        ManualWarpProgress.report(92, "Auditing every retained exterior path");
        audit(prior, fitted, paths);
        return fitted;
    }

    /** Store exact targets using the existing v3 boundary-constraint format. */
    public static ManualWarpConstraints constraints(
            final Optional<ManualHemisphereWarp2D> prior,
            final ManualWarpConstraints requested, final List<Path> paths) {
        final List<ManualWarpConstraints.BoundaryAnchor> anchors = new ArrayList<>(
                requested.boundaryAnchors());
        final Map<Key, List<ManualWarpConstraints.BoundaryAnchor>> indexed = new HashMap<>();
        anchors.forEach(anchor -> indexed.computeIfAbsent(Key.of(anchor.side(), anchor.source()),
                ignored -> new ArrayList<>()).add(anchor));
        for (Path path : paths) {
            final List<Point2D> sources = prior
                    .map(warp -> warp.sourcePathAtMeshCrossings(path.side(), path.sources(), path.closed()))
                    .orElse(path.sources());
            for (Point2D source : sources) {
                if (contains(indexed, path.side(), source)) continue;
                final Point2D target = prior.map(warp -> warp.apply(path.side(), source)).orElse(source);
                final var anchor = new ManualWarpConstraints.BoundaryAnchor(path.side(), source, target);
                anchors.add(anchor);
                indexed.computeIfAbsent(Key.of(path.side(), source), ignored -> new ArrayList<>()).add(anchor);
            }
        }
        return new ManualWarpConstraints(requested.anchoredControlIds(), anchors,
                requested.releasedBorderControlIds());
    }

    /** Compare at crossings of BOTH fields: affine differences cannot peak between them. */
    public static void audit(final Optional<ManualHemisphereWarp2D> prior,
            final ManualHemisphereWarp2D candidate, final List<Path> paths) {
        for (Path path : paths) {
            final List<Point2D> baselineSplits = prior
                    .map(warp -> warp.sourcePathAtMeshCrossings(path.side(), path.sources(), path.closed()))
                    .orElse(path.sources());
            for (Point2D source : candidate.sourcePathAtMeshCrossings(
                    path.side(), baselineSplits, path.closed())) {
                final Point2D before = prior.map(warp -> warp.apply(path.side(), source)).orElse(source);
                final Point2D after = candidate.apply(path.side(), source);
                if (distance(before, after) > MAXIMUM_MOVEMENT)
                    throw new IllegalArgumentException(
                            "The Interior request would move the locked outer outline. Requested move kept unapplied.");
            }
        }
    }

    private static boolean contains(Map<Key, List<ManualWarpConstraints.BoundaryAnchor>> indexed,
            ManualHemisphereWarp2D.AtlasSide side, Point2D point) {
        final Key key = Key.of(side, point);
        for (long dx = -1; dx <= 1; dx++) for (long dy = -1; dy <= 1; dy++)
            for (var anchor : indexed.getOrDefault(new Key(side, key.x() + dx, key.y() + dy), List.of()))
                if (distance(anchor.source(), point) <= MERGE_TOLERANCE) return true;
        return false;
    }

    private record Key(ManualHemisphereWarp2D.AtlasSide side, long x, long y) {
        static Key of(ManualHemisphereWarp2D.AtlasSide side, Point2D point) {
            return new Key(side, Math.round(point.x() / MERGE_TOLERANCE),
                    Math.round(point.y() / MERGE_TOLERANCE));
        }
    }

    private static double distance(Point2D a, Point2D b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }
}
