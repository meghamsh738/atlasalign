package org.atlasalign.application.manual;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.atlasalign.application.manual.ManualHemisphereWarp2D.AtlasSide;
import org.atlasalign.core.Point2D;

/**
 * Dense correspondences along accepted, ordered Border arcs. Sources are in
 * preview coordinates before the installed hemisphere warp; targets are in
 * tissue preview coordinates. No image pixels are read or changed.
 */
public final class BoundaryArcConstraints {

    public static final int MAXIMUM_SAMPLES = 3_000;
    public static final double OUTLINE_TOLERANCE = 0.5;
    // Leave room for intersection merging and floating-point interpolation.
    static final double AUDIT_TOLERANCE = OUTLINE_TOLERANCE - 1e-6;
    private static final double SIMPLIFICATION_TOLERANCE = 0.2;
    private static final double MAXIMUM_ANCHOR_DISTANCE_FROM_AVAILABLE_ARC = 2.0;
    private static final double EPSILON = 1e-8;

    private BoundaryArcConstraints() {}

    /** Complete-curve audit limit for the selected arc-fitting policy. */
    public static double auditTolerance(final BoundaryArcFitMode mode) {
        return Objects.requireNonNull(mode, "mode").maximumInterDotResidualPixels() - 1e-6;
    }

    /** Updates only soft boundary targets during a constrained mesh recovery sweep. */
    @FunctionalInterface
    public interface TargetProjector {
        void project(
                AtlasSide side,
                List<Point2D> source,
                double[] x,
                double[] y,
                boolean[] soft,
                Map<Integer, Point2D> targets,
                double tolerance);
    }

    private static final TargetProjector NO_PROJECTION =
            (side, source, x, y, soft, targets, tolerance) -> {};

    public static TargetProjector none() {
        return NO_PROJECTION;
    }

    /** One desired source-to-tissue correspondence; independent of editable dot count. */
    public record Sample(Point2D source, Point2D target) {
        public Sample {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(target, "target");
        }
    }

    /**
     * Samples only arcs between adjacent included matches. An excluded match
     * releases both neighboring arcs. Deleted points must remain excluded
     * tombstones in the request so their intervals cannot be inferred anew.
     *
     * <p>An atlas contour repeating its first point is closed. Otherwise it is
     * an open exposed arc, and the two ends are never connected across a seam.
     * The tissue boundary is one closed detector polygon in traversal order.
     * Manual endpoints override detection; their displacement from that polygon
     * is blended along the adjoining accepted arcs. The actual atlas contour
     * is fitted independently of off-contour manual endpoint anchors.</p>
     *
     * <p>Legacy controls on other disconnected exterior pieces are still exact
     * endpoints. If they lie more than two preview pixels from the available
     * ordered arc, no detector correspondence is invented beside them.</p>
     */
    public static List<Sample> sample(final BoundaryWarpRequest request) {
        return sample(request, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Samples using an explicit curve-fitting behavior independent of provenance. */
    public static List<Sample> sample(
            final BoundaryWarpRequest request, final BoundaryArcFitMode mode) {
        return generate(request, true, Optional.empty(), Optional.empty(), null, false, mode);
    }

    /** Initial correspondence follows an independently safe endpoint-only guide. */
    public static List<Sample> sample(
            final BoundaryWarpRequest request, final ManualHemisphereWarp2D guide) {
        return sample(request, guide, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Initial correspondence with an explicit curve-fitting behavior. */
    public static List<Sample> sample(
            final BoundaryWarpRequest request,
            final ManualHemisphereWarp2D guide,
            final BoundaryArcFitMode mode) {
        return generate(request, true, Optional.empty(), Optional.of(guide), null, false, mode);
    }

    /** Complete samples with the uniform initial correspondence, for diagnostics. */
    public static List<Sample> auditSamples(final BoundaryWarpRequest request) {
        return auditSamples(request, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Complete samples using an explicit curve-fitting behavior. */
    public static List<Sample> auditSamples(
            final BoundaryWarpRequest request, final BoundaryArcFitMode mode) {
        return generate(request, false, Optional.empty(), Optional.empty(), null, false, mode);
    }

    /**
     * Audits the complete ordered curves, allowing nonuniform tangential stretch.
     * The correspondence is recomputed from the candidate, without fitting it.
     * Source corners, both meshes' crossings, and preimages of target corners split
     * each interval into two linear paths. Their endpoint residual therefore bounds
     * the entire interval. If the initial correspondence misses a corner, a
     * continuous monotone free-space witness can establish the same full-curve bound. The continuous monotone correspondence covers the whole
     * accepted target arc, so it cannot silently skip a concavity or detour.
     */
    public static List<Sample> auditSamples(
            final BoundaryWarpRequest request, final ManualHemisphereWarp2D candidate) {
        return auditSamples(request, candidate, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Audits complete curves using an explicit curve-fitting behavior. */
    public static List<Sample> auditSamples(
            final BoundaryWarpRequest request,
            final ManualHemisphereWarp2D candidate,
            final BoundaryArcFitMode mode) {
        final var checked = Optional.of(Objects.requireNonNull(candidate, "candidate"));
        return generate(request, false, checked, checked, null, false, mode);
    }

    /**
     * Achieved contour vertices needed to preserve the curve during Interior edits.
     * Target-corner preimages are audit knots, not bends of the achieved curve,
     * and do not need extra permanent vertices.
     */
    public static List<Sample> retentionSamples(
            final BoundaryWarpRequest request, final ManualHemisphereWarp2D candidate) {
        return retentionSamples(request, candidate, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Achieved contour samples using an explicit curve-fitting behavior. */
    public static List<Sample> retentionSamples(
            final BoundaryWarpRequest request,
            final ManualHemisphereWarp2D candidate,
            final BoundaryArcFitMode mode) {
        return generate(
                request,
                false,
                Optional.of(Objects.requireNonNull(candidate, "candidate")),
                Optional.empty(),
                null,
                true,
                mode);
    }

    /** Separate accepted arc chains, split at every bend of the installed affine field. */
    public static List<List<Point2D>> retentionChains(
            final BoundaryWarpRequest request, final ManualHemisphereWarp2D candidate) {
        return retentionChains(request, candidate, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Separate accepted arc chains using an explicit curve-fitting behavior. */
    public static List<List<Point2D>> retentionChains(
            final BoundaryWarpRequest request,
            final ManualHemisphereWarp2D candidate,
            final BoundaryArcFitMode mode) {
        final List<SlidingArc> arcs = new ArrayList<>();
        generate(request, false, Optional.of(candidate), Optional.empty(), arcs, true, mode);
        return arcs.stream().map(arc -> arc.nodes().stream().map(SlidingNode::source).toList()).toList();
    }

    public static double maximumResidual(
            final BoundaryWarpRequest request, final ManualHemisphereWarp2D candidate) {
        return maximumResidual(request, candidate, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** Maximum residual using an explicit curve-fitting behavior. */
    public static double maximumResidual(
            final BoundaryWarpRequest request,
            final ManualHemisphereWarp2D candidate,
            final BoundaryArcFitMode mode) {
        return auditSamples(request, candidate, mode).stream()
                .mapToDouble(
                        sample ->
                                distance(
                                        candidate.apply(request.targetSide(), sample.source()),
                                        sample.target()))
                .max()
                .orElse(0);
    }

    /** A fresh task-scoped projector; no state is shared between requests or sides. */
    public static TargetProjector targetProjector(
            final BoundaryWarpRequest request, final ManualHemisphereWarp2D guide) {
        return targetProjector(request, guide, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** A projector using an explicit curve-fitting behavior. */
    public static TargetProjector targetProjector(
            final BoundaryWarpRequest request,
            final ManualHemisphereWarp2D guide,
            final BoundaryArcFitMode mode) {
        return targetProjector(request, Optional.of(Objects.requireNonNull(guide, "guide")), mode);
    }

    /** Uniform initialization when an endpoint-only guide is not available. */
    public static TargetProjector targetProjector(final BoundaryWarpRequest request) {
        return targetProjector(request, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    /** A uniform-initialization projector using an explicit curve-fitting behavior. */
    public static TargetProjector targetProjector(
            final BoundaryWarpRequest request, final BoundaryArcFitMode mode) {
        return targetProjector(request, Optional.empty(), mode);
    }

    private static TargetProjector targetProjector(
            final BoundaryWarpRequest request, final Optional<ManualHemisphereWarp2D> guide) {
        return targetProjector(request, guide, BoundaryArcFitMode.ORIGIN_AWARE);
    }

    private static TargetProjector targetProjector(
            final BoundaryWarpRequest request,
            final Optional<ManualHemisphereWarp2D> guide,
            final BoundaryArcFitMode mode) {
        final List<SlidingArc> arcs = new ArrayList<>();
        // Collect raw sources, including every crossing of the latest candidate.
        // Simplified samples alone omit vertices inserted during a later refinement.
        generate(request, false, guide, guide, arcs, false, mode);
        return arcs.isEmpty() ? none() : new OrderedTargetProjector(request.targetSide(), arcs);
    }

    private static List<Sample> generate(
            final BoundaryWarpRequest request,
            final boolean simplified,
            final Optional<ManualHemisphereWarp2D> auditWarp,
            final Optional<ManualHemisphereWarp2D> guideWarp,
            final List<SlidingArc> collectedArcs) {
        return generate(request, simplified, auditWarp, guideWarp, collectedArcs, false,
                BoundaryArcFitMode.ORIGIN_AWARE);
    }

    private static List<Sample> generate(
            final BoundaryWarpRequest request,
            final boolean simplified,
            final Optional<ManualHemisphereWarp2D> auditWarp,
            final Optional<ManualHemisphereWarp2D> guideWarp,
            final List<SlidingArc> collectedArcs,
            final boolean retention) {
        return generate(request, simplified, auditWarp, guideWarp, collectedArcs, retention,
                BoundaryArcFitMode.ORIGIN_AWARE);
    }

    private static List<Sample> generate(
            final BoundaryWarpRequest request,
            final boolean simplified,
            final Optional<ManualHemisphereWarp2D> auditWarp,
            final Optional<ManualHemisphereWarp2D> guideWarp,
            final List<SlidingArc> collectedArcs,
            final boolean retention,
            final BoundaryArcFitMode mode) {
        final BoundaryWarpRequest checked = Objects.requireNonNull(request, "request");
        final Path tissue =
                new Path(
                        checked.tissueBoundary().stream().map(BoundaryFitSample::point).toList(),
                        true);
        final Map<String, Path> atlasPaths = new HashMap<>();
        checked.exteriorArcs().forEach(arc -> atlasPaths.put(
                arc.id(), new Path(
                        arc.samples().stream().map(BoundaryFitSample::point).toList(),
                        arc.closed())));
        final List<Anchor> anchors =
                checked.matches().stream()
                        .map(
                                match -> {
                                    final BoundaryWarpBaselinePoint baseline =
                                            checked.baselineFor(match.id());
                                    final String arcId = checked.matchArcIds()
                                            .get(match.id());
                                    final Path atlas = Objects.requireNonNull(
                                            atlasPaths.get(arcId),
                                            "Missing assigned exterior arc: " + arcId);
                                    return new Anchor(
                                            match,
                                            baseline,
                                            arcId,
                                            atlas.project(baseline.targetPoint()),
                                            tissue.project(match.tissuePreviewPoint()));
                                })
                        .toList();
        final List<Anchor> included =
                anchors.stream().filter(anchor -> anchor.match().included()).toList();
        if (included.isEmpty()) {
            return List.of();
        }
        final List<Sample> result = new ArrayList<>();
        // Retain every assigned endpoint even if both neighboring arcs are free.
        for (final Anchor anchor : included) {
            append(
                    result,
                    new Sample(
                            anchor.baseline().sourcePoint(), anchor.match().tissuePreviewPoint()),
                    simplified);
        }
        final List<MeshEdge> priorEdges =
                checked.priorWarp()
                        .map(warp -> meshEdges(warp, checked.targetSide(), true))
                        .orElse(List.of());
        final List<MeshEdge> candidateEdges =
                auditWarp
                        .map(warp -> meshEdges(warp, checked.targetSide(), false))
                        .orElse(List.of());
        final List<MeshEdge> guideEdges =
                guideWarp
                        .map(warp -> meshEdges(warp, checked.targetSide(), false))
                        .orElse(List.of());
        for (final BoundaryExteriorArc exteriorArc : checked.exteriorArcs()) {
            final Path atlas = atlasPaths.get(exteriorArc.id());
            final List<Anchor> arcAnchors = anchors.stream()
                    .filter(anchor -> anchor.arcId().equals(exteriorArc.id()))
                    .sorted(Comparator.comparingDouble(
                            anchor -> anchor.atlas().position()))
                    .toList();
            if (arcAnchors.isEmpty()) {
                continue;
            }
            final List<Anchor> includedArcAnchors = arcAnchors.stream()
                    .filter(anchor -> anchor.match().included()).toList();
            final int direction = mode.usesCurrentBorderCurve()
                    ? 1
                    : tissueDirection(
                            includedArcAnchors.stream()
                                    .filter(anchor -> anchor.match().origin()
                                            != BoundaryFitMatchOrigin.CURRENT_BORDER)
                                    .toList(),
                            tissue,
                            atlas);
            final int arcCount = atlas.closed()
                    ? arcAnchors.size() : arcAnchors.size() - 1;
            for (int index = 0; index < arcCount; index++) {
                final Anchor first = arcAnchors.get(index);
                final Anchor second = arcAnchors.get((index + 1) % arcAnchors.size());
                if (!first.match().included()
                        || !second.match().included()
                        || !onAvailableArc(first)
                        || !onAvailableArc(second)) {
                    continue;
                }
                final Arc sourceArc = new Arc(atlas,
                        first.atlas().position(), second.atlas().position(), 1);
                final Arc targetArc = new Arc(tissue,
                        first.tissue().position(), second.tissue().position(), direction);
                final boolean currentBorder = mode.usesCurrentBorderCurve()
                        || (first.match().origin() == BoundaryFitMatchOrigin.CURRENT_BORDER
                                && second.match().origin() == BoundaryFitMatchOrigin.CURRENT_BORDER);
                if (sourceArc.length() <= EPSILON) {
                    continue; // Exact off-contour endpoints do not invent a detector arc.
                }
            final TreeSet<Double> targetCorners = new TreeSet<>(List.of(0.0, 1.0));
            if (currentBorder) sourceArc.addVertices(targetCorners);
            else targetArc.addVertices(targetCorners);
            final TargetCurve targetCurve =
                    new TargetCurve(
                            List.copyOf(targetCorners),
                            targetCorners.stream()
                                    .map(
                                            fraction ->
                                                    currentBorder
                                                            ? corrected(
                                                                    sourceArc.at(fraction),
                                                                    first.match().tissuePreviewPoint(),
                                                                    first.baseline().targetPoint(),
                                                                    second.match().tissuePreviewPoint(),
                                                                    second.baseline().targetPoint(),
                                                                    fraction)
                                                            : corrected(
                                                                    targetArc.at(fraction),
                                                                    first.match().tissuePreviewPoint(),
                                                                    first.tissue().point(),
                                                                    second.match().tissuePreviewPoint(),
                                                                    second.tissue().point(),
                                                                    fraction))
                                    .toList());
            final TreeSet<Double> seeds = new TreeSet<>(List.of(0.0, 1.0));
            sourceArc.addVertices(seeds);
            addMeshCrossings(seeds, priorEdges, sourceArc::at);
            final ArcParameter parameter;
            if (guideWarp.isPresent()) {
                final int subdivisions = (int) Math.ceil(sourceArc.length() / 4.0);
                for (int position = 1; position < subdivisions; position++) {
                    seeds.add(position / (double) subdivisions);
                }
                addMeshCrossings(
                        seeds,
                        guideEdges,
                        fraction -> originalSource(checked, sourceArc.at(fraction)));
                parameter =
                        slidingParameter(
                                checked, sourceArc, guideWarp.orElseThrow(), seeds, targetCurve);
            } else {
                parameter = new ArcParameter(List.of(0.0, 1.0), List.of(0.0, 1.0));
            }
            final TreeSet<Double> fractions = new TreeSet<>(seeds);
            fractions.addAll(parameter.source());
            if (!retention) parameter.addPreimages(fractions, targetCorners);
            addMeshCrossings(fractions, priorEdges, sourceArc::at);
            addMeshCrossings(
                    fractions,
                    candidateEdges,
                    fraction -> originalSource(checked, sourceArc.at(fraction)));
            final List<PositionedSample> dense = new ArrayList<>();
            final List<SlidingNode> nodes = new ArrayList<>();
            for (final double fraction : fractions) {
                // Literal visible contour and off-contour endpoint pins are independent.
                final Point2D source = originalSource(checked, sourceArc.at(fraction));
                final double targetParameter = parameter.at(fraction);
                final Point2D target =
                        retention
                                ? auditWarp.orElseThrow().apply(checked.targetSide(), source)
                                : targetCurve.at(targetParameter);
                dense.add(new PositionedSample(fraction, new Sample(source, target)));
                if (collectedArcs != null) {
                    nodes.add(new SlidingNode(source, fraction, targetParameter));
                }
            }
            if (collectedArcs != null) {
                collectedArcs.add(new SlidingArc(List.copyOf(nodes), targetCurve));
            }
            if (!simplified && !retention && collectedArcs == null && auditWarp.isPresent()) {
                final var candidate = auditWarp.orElseThrow();
                final var actual = dense.stream().map(value ->
                        candidate.apply(checked.targetSide(), value.sample().source())).toList();
                double heuristicResidual = 0;
                for (int position = 0; position < dense.size(); position++)
                    heuristicResidual = Math.max(heuristicResidual,
                            distance(actual.get(position), dense.get(position).sample().target()));
                // Nearest-point parameterization can overestimate distance at
                // corners. A continuous monotone free-space witness supplies a
                // complete alternative correspondence, with no curve simplification.
                final long cells = (long) (actual.size() - 1) * (targetCurve.points().size() - 1);
                final double auditTolerance = auditTolerance(mode);
                if (heuristicResidual > auditTolerance && cells <= 4_000_000L) {
                    final var witness = OrderedCurveAudit.match(
                            actual, targetCurve.points(), auditTolerance - 1e-7);
                    if (witness.isPresent()) {
                        for (var match : witness.orElseThrow()) {
                            final var sourcePosition = match.first();
                            final var targetPosition = match.second();
                            final var source = interpolate(
                                    dense.get(sourcePosition.segment()).sample().source(),
                                    dense.get(sourcePosition.segment() + 1).sample().source(),
                                    sourcePosition.fraction());
                            final var target = interpolate(
                                    targetCurve.points().get(targetPosition.segment()),
                                    targetCurve.points().get(targetPosition.segment() + 1),
                                    targetPosition.fraction());
                            append(result, new Sample(source, target), false);
                        }
                        continue;
                    }
                }
            }
            final boolean[] keep = new boolean[dense.size()];
            keep[0] = true;
            keep[keep.length - 1] = true;
            if (simplified) {
                simplify(dense, 0, dense.size() - 1, keep);
            } else {
                java.util.Arrays.fill(keep, true);
            }
            for (int position = 0; position < dense.size(); position++) {
                if (keep[position]) {
                    append(result, dense.get(position).sample(), simplified);
                }
            }
            }
        }
        return List.copyOf(result);
    }

    private record ArcParameter(List<Double> source, List<Double> target) {
        double at(final double fraction) {
            final int found = Collections.binarySearch(source, fraction);
            if (found >= 0) return target.get(found);
            final int before = -found - 2;
            if (before < 0) return target.get(0);
            if (before >= source.size() - 1) return target.get(target.size() - 1);
            final double mix =
                    (fraction - source.get(before)) / (source.get(before + 1) - source.get(before));
            return target.get(before) + mix * (target.get(before + 1) - target.get(before));
        }

        void addPreimages(final TreeSet<Double> result, final TreeSet<Double> corners) {
            for (int index = 1; index < source.size(); index++) {
                final double first = target.get(index - 1);
                final double second = target.get(index);
                if (second - first <= EPSILON) continue;
                for (final double corner : corners.subSet(first, false, second, false)) {
                    result.add(
                            source.get(index - 1)
                                    + (corner - first)
                                            / (second - first)
                                            * (source.get(index) - source.get(index - 1)));
                }
            }
        }
    }

    private record TargetCurve(List<Double> parameters, List<Point2D> points) {
        Point2D at(final double parameter) {
            final int found = Collections.binarySearch(parameters, parameter);
            if (found >= 0) return points.get(found);
            final int before = -found - 2;
            if (before < 0) return points.get(0);
            if (before >= points.size() - 1) return points.get(points.size() - 1);
            return interpolate(
                    points.get(before),
                    points.get(before + 1),
                    (parameter - parameters.get(before))
                            / (parameters.get(before + 1) - parameters.get(before)));
        }

        double project(final Point2D point, final double preferred) {
            double bestDistance = Double.POSITIVE_INFINITY;
            double bestParameter = preferred;
            for (int index = 1; index < points.size(); index++) {
                final Point2D first = points.get(index - 1);
                final Point2D second = points.get(index);
                final double dx = second.x() - first.x();
                final double dy = second.y() - first.y();
                final double squaredLength = dx * dx + dy * dy;
                final double fraction =
                        squaredLength <= 1e-24
                                ? 0
                                : Math.max(
                                        0,
                                        Math.min(
                                                1,
                                                ((point.x() - first.x()) * dx
                                                                + (point.y() - first.y()) * dy)
                                                        / squaredLength));
                final double residual = distance(point, interpolate(first, second, fraction));
                final double parameter =
                        parameters.get(index - 1)
                                + fraction * (parameters.get(index) - parameters.get(index - 1));
                if (residual < bestDistance - 1e-10
                        || (Math.abs(residual - bestDistance) <= 1e-10
                                && Math.abs(parameter - preferred)
                                        < Math.abs(bestParameter - preferred))) {
                    bestDistance = residual;
                    bestParameter = parameter;
                }
            }
            return bestParameter;
        }
    }

    private static ArcParameter slidingParameter(
            final BoundaryWarpRequest request,
            final Arc sourceArc,
            final ManualHemisphereWarp2D guide,
            final TreeSet<Double> seeds,
            final TargetCurve curve) {
        final List<Double> source = List.copyOf(seeds);
        final double[] desired = new double[source.size()];
        desired[desired.length - 1] = 1;
        for (int index = 1; index < desired.length - 1; index++) {
            final Point2D mapped =
                    guide.apply(
                            request.targetSide(), originalSource(request, sourceArc.at(source.get(index))));
            desired[index] = curve.project(mapped, source.get(index));
        }
        monotone(desired, 1, desired.length - 1, 0, 1);
        final List<Double> target = new ArrayList<>();
        for (final double value : desired) target.add(value);
        return new ArcParameter(source, List.copyOf(target));
    }

    /** Least-squares isotonic projection within fixed endpoint bounds. */
    private static void monotone(
            final double[] values,
            final int start,
            final int end,
            final double lower,
            final double upper) {
        if (lower > upper + EPSILON) {
            throw invalid("Pinned border points conflict with the accepted curve order");
        }
        final double[] means = new double[end - start];
        final int[] counts = new int[end - start];
        final int[] starts = new int[end - start];
        int blocks = 0;
        for (int index = start; index < end; index++) {
            means[blocks] = Math.max(lower, Math.min(upper, values[index]));
            counts[blocks] = 1;
            starts[blocks] = index;
            blocks++;
            while (blocks >= 2 && means[blocks - 2] > means[blocks - 1]) {
                final int first = blocks - 2;
                final int second = blocks - 1;
                means[first] =
                        (means[first] * counts[first] + means[second] * counts[second])
                                / (counts[first] + counts[second]);
                counts[first] += counts[second];
                blocks--;
            }
        }
        for (int block = 0; block < blocks; block++) {
            for (int index = starts[block]; index < starts[block] + counts[block]; index++) {
                values[index] = means[block];
            }
        }
    }

    private record SlidingNode(Point2D source, double sourceParameter, double targetParameter) {}

    private record SlidingArc(List<SlidingNode> nodes, TargetCurve curve) {}

    private record BoundNode(int vertex, SlidingNode node) {}

    private static final class OrderedTargetProjector implements TargetProjector {
        private final AtlasSide side;
        private final List<SlidingArc> arcs;
        private List<Point2D> boundSource;
        private List<List<BoundNode>> boundArcs;

        private OrderedTargetProjector(final AtlasSide side, final List<SlidingArc> arcs) {
            this.side = side;
            this.arcs = List.copyOf(arcs);
        }

        private void bind(final List<Point2D> source, final Map<Integer, Point2D> targets) {
            if (boundSource == source) return;
            final VertexIndex vertices = new VertexIndex(source);
            final List<List<BoundNode>> bindings = new ArrayList<>();
            for (final SlidingArc arc : arcs) {
                final List<BoundNode> nodes = new ArrayList<>();
                final HashSet<Integer> used = new HashSet<>();
                for (final SlidingNode node : arc.nodes()) {
                    final int vertex = vertices.find(node.source());
                    if (vertex >= 0 && used.add(vertex)) nodes.add(new BoundNode(vertex, node));
                }
                // Refinement adds real mesh anchors between the samples used to
                // construct this projector. Bind those anchors to the literal
                // source arc too, so their centers cannot drift off an old target.
                for (int vertex : targets.keySet()) {
                    if (used.contains(vertex)) continue;
                    final Point2D point = source.get(vertex);
                    for (int index = 1; index < arc.nodes().size(); index++) {
                        final SlidingNode left = arc.nodes().get(index - 1);
                        final SlidingNode right = arc.nodes().get(index);
                        final double dx = right.source().x() - left.source().x();
                        final double dy = right.source().y() - left.source().y();
                        final double lengthSquared = dx * dx + dy * dy;
                        if (lengthSquared <= 1e-20) continue;
                        final double fraction = ((point.x() - left.source().x()) * dx
                                + (point.y() - left.source().y()) * dy) / lengthSquared;
                        if (fraction < -1e-9 || fraction > 1 + 1e-9) continue;
                        final double f = Math.max(0, Math.min(1, fraction));
                        if (Math.hypot(point.x() - left.source().x() - f * dx,
                                point.y() - left.source().y() - f * dy) > 1e-7) continue;
                        nodes.add(new BoundNode(vertex, new SlidingNode(point,
                                left.sourceParameter() + f * (right.sourceParameter() - left.sourceParameter()),
                                left.targetParameter() + f * (right.targetParameter() - left.targetParameter()))));
                        used.add(vertex);
                        break;
                    }
                }
                nodes.sort(Comparator.comparingDouble(node -> node.node().sourceParameter()));
                bindings.add(List.copyOf(nodes));
            }
            boundArcs = List.copyOf(bindings);
            boundSource = source;
        }

        @Override
        public void project(
                final AtlasSide requestedSide,
                final List<Point2D> source,
                final double[] x,
                final double[] y,
                final boolean[] soft,
                final Map<Integer, Point2D> targets,
                final double tolerance) {
            if (requestedSide != side || tolerance <= 0) return;
            bind(source, targets);
            for (int arcIndex = 0; arcIndex < arcs.size(); arcIndex++) {
                final TargetCurve curve = arcs.get(arcIndex).curve();
                final List<BoundNode> nodes =
                        boundArcs.get(arcIndex).stream()
                                .filter(node -> targets.containsKey(node.vertex()))
                                .toList();
                final double[] parameters = new double[nodes.size()];
                final boolean[] fixed = new boolean[nodes.size()];
                for (int index = 0; index < nodes.size(); index++) {
                    final BoundNode bound = nodes.get(index);
                    final int vertex = bound.vertex();
                    final double position = bound.node().sourceParameter();
                    fixed[index] = !soft[vertex] || position <= EPSILON || position >= 1 - EPSILON;
                    parameters[index] =
                            position <= EPSILON
                                    ? 0
                                    : position >= 1 - EPSILON
                                            ? 1
                                            : curve.project(
                                                    new Point2D(x[vertex], y[vertex]),
                                                    bound.node().targetParameter());
                }
                int intervalStart = 0;
                double lower = 0;
                for (int index = 0; index <= nodes.size(); index++) {
                    if (index < nodes.size() && !fixed[index]) continue;
                    final double upper = index == nodes.size() ? 1 : parameters[index];
                    monotone(parameters, intervalStart, index, lower, upper);
                    lower = upper;
                    intervalStart = index + 1;
                }
                for (int index = 0; index < nodes.size(); index++) {
                    final int vertex = nodes.get(index).vertex();
                    if (!soft[vertex]) continue;
                    final Point2D target = curve.at(parameters[index]);
                    targets.put(vertex, target);
                    final double dx = x[vertex] - target.x();
                    final double dy = y[vertex] - target.y();
                    final double residual = Math.hypot(dx, dy);
                    if (residual > tolerance) {
                        x[vertex] = target.x() + dx * tolerance / residual;
                        y[vertex] = target.y() + dy * tolerance / residual;
                    }
                }
            }
        }
    }

    /** Tolerant lookup without a quadratic scan through every mesh vertex. */
    private static final class VertexIndex {
        private static final double RESOLUTION = 1e-7;
        private final List<Point2D> source;
        private final Map<Point2D, Integer> exact = new HashMap<>();
        private final Map<Cell, List<Integer>> cells = new HashMap<>();

        private VertexIndex(final List<Point2D> source) {
            this.source = source;
            for (int index = 0; index < source.size(); index++) {
                final Point2D point = source.get(index);
                exact.put(point, index);
                cells.computeIfAbsent(cell(point), ignored -> new ArrayList<>()).add(index);
            }
        }

        private int find(final Point2D point) {
            final Integer found = exact.get(point);
            if (found != null) return found;
            final Cell cell = cell(point);
            for (long dx = -1; dx <= 1; dx++) {
                for (long dy = -1; dy <= 1; dy++) {
                    for (final int index : cells.getOrDefault(new Cell(cell.x() + dx, cell.y() + dy), List.of())) {
                        if (distance(point, source.get(index)) < RESOLUTION) return index;
                    }
                }
            }
            return -1;
        }

        private static Cell cell(final Point2D point) {
            return new Cell(Math.round(point.x() / RESOLUTION), Math.round(point.y() / RESOLUTION));
        }

        private record Cell(long x, long y) {}
    }

    private static boolean onAvailableArc(final Anchor anchor) {
        return distance(anchor.baseline().targetPoint(), anchor.atlas().point())
                <= MAXIMUM_ANCHOR_DISTANCE_FROM_AVAILABLE_ARC;
    }

    private static Point2D originalSource(
            final BoundaryWarpRequest request, final Point2D current) {
        return request.priorWarp()
                .filter(warp -> warp.hasControls(request.targetSide()))
                .map(warp -> warp.inverse(request.targetSide(), current))
                .orElse(current);
    }

    private static void append(
            final List<Sample> samples, final Sample sample, final boolean simplified) {
        if (simplified) {
            addUnique(samples, sample);
        } else {
            samples.add(sample);
        }
    }

    private record MeshEdge(Point2D first, Point2D second) {}

    private static List<MeshEdge> meshEdges(
            final ManualHemisphereWarp2D warp,
            final ManualHemisphereWarp2D.AtlasSide side,
            final boolean targetSpace) {
        final var selected =
                warp.snapshot().sides().stream()
                        .filter(value -> value.atlasSide() == side)
                        .findFirst();
        if (selected.isEmpty()) {
            return List.of();
        }
        final var mesh = selected.orElseThrow();
        final List<Point2D> vertices =
                mesh.vertices().stream()
                        .map(
                                vertex ->
                                        targetSpace
                                                ? new Point2D(
                                                        vertex.source().x()
                                                                + vertex.displacementX(),
                                                        vertex.source().y()
                                                                + vertex.displacementY())
                                                : vertex.source())
                        .toList();
        final HashSet<Long> used = new HashSet<>();
        final List<MeshEdge> edges = new ArrayList<>();
        for (final var triangle : mesh.triangles()) {
            for (final int[] pair :
                    new int[][] {
                        {triangle.a(), triangle.b()},
                        {triangle.b(), triangle.c()},
                        {triangle.c(), triangle.a()}
                    }) {
                final long key =
                        ((long) Math.min(pair[0], pair[1]) << 32)
                                | Integer.toUnsignedLong(Math.max(pair[0], pair[1]));
                if (used.add(key)) {
                    edges.add(new MeshEdge(vertices.get(pair[0]), vertices.get(pair[1])));
                }
            }
        }
        return List.copyOf(edges);
    }

    private static void addMeshCrossings(
            final TreeSet<Double> fractions,
            final List<MeshEdge> edges,
            final java.util.function.DoubleFunction<Point2D> pointAt) {
        if (edges.isEmpty()) {
            return;
        }
        final List<Double> existing = List.copyOf(fractions);
        for (int index = 1; index < existing.size(); index++) {
            final double start = existing.get(index - 1);
            final double end = existing.get(index);
            final Point2D first = pointAt.apply(start);
            final Point2D second = pointAt.apply(end);
            final double rx = second.x() - first.x();
            final double ry = second.y() - first.y();
            for (final MeshEdge edge : edges) {
                final double sx = edge.second().x() - edge.first().x();
                final double sy = edge.second().y() - edge.first().y();
                final double cross = rx * sy - ry * sx;
                if (Math.abs(cross) < 1e-12) {
                    continue; // Collinear mesh edges have the same affine map on both sides.
                }
                final double qx = edge.first().x() - first.x();
                final double qy = edge.first().y() - first.y();
                final double along = (qx * sy - qy * sx) / cross;
                final double across = (qx * ry - qy * rx) / cross;
                if (along > EPSILON
                        && along < 1 - EPSILON
                        && across >= -EPSILON
                        && across <= 1 + EPSILON) {
                    fractions.add(start + along * (end - start));
                }
            }
        }
    }

    private static int tissueDirection(
            final List<Anchor> anchors, final Path tissue, final Path atlas) {
        if (anchors.size() < 2) {
            return 1;
        }
        double forward = 0;
        double reverse = 0;
        final int count = atlas.closed() ? anchors.size() : anchors.size() - 1;
        for (int index = 0; index < count; index++) {
            final double first = anchors.get(index).tissue().position();
            final double second = anchors.get((index + 1) % anchors.size()).tissue().position();
            forward += tissue.alongDistance(first, second, 1);
            reverse += tissue.alongDistance(first, second, -1);
        }
        if (Math.min(forward, reverse) > tissue.length() + OUTLINE_TOLERANCE) {
            throw invalid(
                    "Assigned border points cross along the tissue outline. Move or release the conflicting points.");
        }
        if (forward > tissue.length() + OUTLINE_TOLERANCE) {
            return -1;
        }
        if (reverse > tissue.length() + OUTLINE_TOLERANCE) {
            return 1;
        }
        // The shortest tissue route can be a cut edge rather than the matching
        // concave exterior. Compare actual arc geometry when both orders fit.
        return directionCost(anchors, atlas, tissue, 1) <= directionCost(anchors, atlas, tissue, -1)
                ? 1
                : -1;
    }

    private static double directionCost(
            final List<Anchor> anchors, final Path atlas, final Path tissue, final int direction) {
        double cost = 0;
        final int count = atlas.closed() ? anchors.size() : anchors.size() - 1;
        for (int index = 0; index < count; index++) {
            final Anchor first = anchors.get(index);
            final Anchor second = anchors.get((index + 1) % anchors.size());
            final Arc source =
                    new Arc(atlas, first.atlas().position(), second.atlas().position(), 1);
            final Arc target =
                    new Arc(
                            tissue,
                            first.tissue().position(),
                            second.tissue().position(),
                            direction);
            cost += Math.abs(source.length() - target.length());
            for (int probe = 1; probe < 8; probe++) {
                final double fraction = probe / 8.0;
                final Point2D expected =
                        corrected(
                                source.at(fraction),
                                first.match().tissuePreviewPoint(),
                                first.atlas().point(),
                                second.match().tissuePreviewPoint(),
                                second.atlas().point(),
                                fraction);
                final Point2D detected =
                        corrected(
                                target.at(fraction),
                                first.match().tissuePreviewPoint(),
                                first.tissue().point(),
                                second.match().tissuePreviewPoint(),
                                second.tissue().point(),
                                fraction);
                cost += distance(expected, detected);
            }
        }
        return cost;
    }

    private static Point2D corrected(
            final Point2D detected,
            final Point2D firstTarget,
            final Point2D firstDetected,
            final Point2D secondTarget,
            final Point2D secondDetected,
            final double fraction) {
        return new Point2D(
                detected.x()
                        + (1 - fraction) * (firstTarget.x() - firstDetected.x())
                        + fraction * (secondTarget.x() - secondDetected.x()),
                detected.y()
                        + (1 - fraction) * (firstTarget.y() - firstDetected.y())
                        + fraction * (secondTarget.y() - secondDetected.y()));
    }

    private static void simplify(
            final List<PositionedSample> samples,
            final int first,
            final int last,
            final boolean[] keep) {
        if (last <= first + 1) {
            return;
        }
        final PositionedSample start = samples.get(first);
        final PositionedSample end = samples.get(last);
        double maximum = SIMPLIFICATION_TOLERANCE;
        int split = -1;
        for (int index = first + 1; index < last; index++) {
            final PositionedSample current = samples.get(index);
            final double fraction =
                    (current.fraction() - start.fraction()) / (end.fraction() - start.fraction());
            final double error =
                    Math.max(
                            distance(
                                    current.sample().source(),
                                    interpolate(
                                            start.sample().source(),
                                            end.sample().source(),
                                            fraction)),
                            distance(
                                    current.sample().target(),
                                    interpolate(
                                            start.sample().target(),
                                            end.sample().target(),
                                            fraction)));
            if (error > maximum) {
                maximum = error;
                split = index;
            }
        }
        if (split >= 0) {
            keep[split] = true;
            simplify(samples, first, split, keep);
            simplify(samples, split, last, keep);
        }
    }

    private static void addUnique(final List<Sample> values, final Sample next) {
        for (final Sample previous : values) {
            if (distance(previous.source(), next.source()) < EPSILON) {
                if (distance(previous.target(), next.target()) > EPSILON) {
                    throw invalid(
                            "One atlas border location has conflicting requested destinations.");
                }
                return;
            }
        }
        if (values.size() >= MAXIMUM_SAMPLES) {
            throw invalid(
                    "The accepted border is too detailed for an exact fit. Simplify the tissue crop or release an irregular arc.");
        }
        values.add(next);
    }

    private static ManualWarpException invalid(final String message) {
        return new ManualWarpException(
                ManualWarpFailureKind.INVALID_CONTROL,
                message,
                "Invalid ordered strict Border correspondence");
    }

    private static double distance(final Point2D first, final Point2D second) {
        return Math.hypot(first.x() - second.x(), first.y() - second.y());
    }

    private static Point2D interpolate(
            final Point2D first, final Point2D second, final double fraction) {
        return new Point2D(
                first.x() + fraction * (second.x() - first.x()),
                first.y() + fraction * (second.y() - first.y()));
    }

    private record Anchor(
            BoundaryFitMatch match,
            BoundaryWarpBaselinePoint baseline,
            String arcId,
            Projection atlas,
            Projection tissue) {}

    private record PositionedSample(double fraction, Sample sample) {}

    private record Projection(double position, Point2D point) {}

    private record Arc(Path path, double start, double end, int direction) {
        double length() {
            return path.alongDistance(start, end, direction);
        }

        Point2D at(final double fraction) {
            return path.at(start + direction * fraction * length());
        }

        void addVertices(final TreeSet<Double> fractions) {
            if (length() < EPSILON) {
                return;
            }
            for (final double vertex : path.positions) {
                final double along = path.alongDistance(start, vertex, direction);
                if (along > EPSILON && along < length() - EPSILON) {
                    fractions.add(along / length());
                }
            }
        }
    }

    private static final class Path {
        private final List<Point2D> points;
        private final double[] positions;
        private final boolean closed;

        Path(final List<Point2D> values, final boolean close) {
            final List<Point2D> unique = new ArrayList<>();
            for (final Point2D value : values) {
                if (unique.isEmpty() || distance(unique.get(unique.size() - 1), value) > EPSILON) {
                    unique.add(value);
                }
            }
            if (unique.size() < 2) {
                throw invalid("The atlas and tissue need usable ordered borders.");
            }
            closed = close || distance(unique.get(0), unique.get(unique.size() - 1)) < EPSILON;
            if (closed && distance(unique.get(0), unique.get(unique.size() - 1)) > EPSILON) {
                unique.add(unique.get(0));
            }
            points = List.copyOf(unique);
            positions = new double[points.size()];
            for (int index = 1; index < positions.length; index++) {
                positions[index] =
                        positions[index - 1] + distance(points.get(index - 1), points.get(index));
            }
        }

        boolean closed() {
            return closed;
        }

        double length() {
            return positions[positions.length - 1];
        }

        double alongDistance(final double from, final double to, final int direction) {
            final double delta = direction * (to - from);
            if (!closed) {
                return delta;
            }
            final double wrapped = delta % length();
            return wrapped < -EPSILON ? wrapped + length() : Math.max(0, wrapped);
        }

        Point2D at(final double position) {
            double bounded = position;
            if (closed) {
                bounded = ((position % length()) + length()) % length();
            } else {
                bounded = Math.max(0, Math.min(length(), position));
            }
            for (int index = 1; index < positions.length; index++) {
                if (bounded <= positions[index]) {
                    return interpolate(
                            points.get(index - 1),
                            points.get(index),
                            (bounded - positions[index - 1])
                                    / (positions[index] - positions[index - 1]));
                }
            }
            return points.get(points.size() - 1);
        }

        Projection project(final Point2D point) {
            double nearest = Double.POSITIVE_INFINITY;
            Projection projection = null;
            for (int index = 1; index < points.size(); index++) {
                final Point2D first = points.get(index - 1);
                final Point2D second = points.get(index);
                final double dx = second.x() - first.x();
                final double dy = second.y() - first.y();
                final double fraction =
                        Math.max(
                                0,
                                Math.min(
                                        1,
                                        ((point.x() - first.x()) * dx
                                                        + (point.y() - first.y()) * dy)
                                                / (dx * dx + dy * dy)));
                final Point2D closest = interpolate(first, second, fraction);
                final double error = distance(point, closest);
                if (error < nearest) {
                    nearest = error;
                    projection =
                            new Projection(
                                    positions[index - 1]
                                            + fraction * (positions[index] - positions[index - 1]),
                                    closest);
                }
            }
            return Objects.requireNonNull(projection);
        }
    }
}
